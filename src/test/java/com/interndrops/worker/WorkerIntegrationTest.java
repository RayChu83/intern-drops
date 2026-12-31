package com.interndrops.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

@SpringBootTest(classes = WorkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
		properties = { "worker.request-timeout=1s", "worker.browser-timeout=10s", "worker.visibility-timeout=30s",
				"worker.backoff-base=1s", "worker.backoff-max=1s" })
@ActiveProfiles("worker")
@Import(WorkerIntegrationTest.LocalSqs.class)
@DirtiesContext
class WorkerIntegrationTest {

	@ServiceConnection
	static final PostgreSQLContainer postgres = new PostgreSQLContainer(
			DockerImageName.parse("pgvector/pgvector:1.0.0-pg19-trixie").asCompatibleSubstituteFor("postgres"));

	static final GenericContainer<?> elasticmq = new GenericContainer<>("softwaremill/elasticmq-native:latest")
			.withExposedPorts(9324)
			.waitingFor(Wait.forListeningPort());

	private static final TestSite site = new TestSite();

	private static String queueUrl;
	private static String deadLetterUrl;

	static {
		postgres.start();
		elasticmq.start();
		try (SqsClient client = localClient()) {
			deadLetterUrl = client.createQueue(request -> request.queueName("jobs-dlq")).queueUrl();
			String arn = client.getQueueAttributes(request -> request.queueUrl(deadLetterUrl)
					.attributeNames(QueueAttributeName.QUEUE_ARN)).attributes().get(QueueAttributeName.QUEUE_ARN);
			queueUrl = client.createQueue(request -> request.queueName("jobs").attributes(Map.of(
					QueueAttributeName.REDRIVE_POLICY,
					"{\"deadLetterTargetArn\":\"" + arn + "\",\"maxReceiveCount\":3}"))).queueUrl();
		}
	}

	@TestConfiguration
	static class LocalSqs {

		@Bean
		@Primary
		SqsClient localSqsClient() {
			return localClient();
		}

		@Bean
		@Primary
		PublicOnlyProxy localProxy() {
			return TestSettings.localProxy();
		}
	}

	@DynamicPropertySource
	static void queue(DynamicPropertyRegistry registry) {
		registry.add("jobs.queue.url", () -> queueUrl);
	}

	@AfterAll
	static void stop(@Autowired QueueWorker worker, @Autowired SqsClient sqs) throws InterruptedException {
		Thread stopping = new Thread(worker::stop);
		stopping.start();
		Thread.sleep(200);
		// One message per worker ends its 20s long poll, so the suite does not wait it out.
		for (int i = 0; i < 2; i++) {
			sqs.sendMessage(request -> request.queueUrl(queueUrl).messageBody("stop"));
		}
		stopping.join();
		site.close();
	}

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	SqsClient sqs;

	@Test
	void savesTheDescriptionOnceAndEmptiesTheQueue() {
		long id = insert(site.page("/ok", SavedPages.html("jsonld")));

		send(id);
		awaitEmptyQueue();
		Map<String, Object> first = row(id);
		send(id);
		awaitEmptyQueue();

		assertThat(first.get("description")).asString().contains("Telemetry team");
		assertThat(first.get("description_source")).isEqualTo("labeled");
		assertThat(row(id)).isEqualTo(first);
		assertThat(hits("/ok")).isEqualTo(1);
	}

	@Test
	void retriesARateLimitedPage() {
		AtomicInteger visits = new AtomicInteger();
		long id = insert(site.on("/busy-once", exchange -> TestSite.answer(exchange,
				visits.incrementAndGet() == 1 ? 429 : 200, "text/html", SavedPages.html("page-text"))));

		send(id);
		awaitEmptyQueue();

		assertThat(row(id).get("description_source")).isEqualTo("page_text");
		assertThat(visits).hasValue(2);
		assertThat(row(id).get("failed_at")).isNull();
	}

	@Test
	void rendersSeveralPagesAtOnce() {
		List<Long> ids = IntStream.range(0, 4)
				.mapToObj(i -> insert(site.page("/script" + i, SavedPages.html("javascript"))))
				.toList();

		ids.forEach(this::send);
		awaitEmptyQueue();

		assertThat(ids).allSatisfy(id -> {
			assertThat(row(id).get("description")).asString().contains("Telemetry team");
			assertThat(row(id).get("description_source")).isEqualTo("browser");
		});
	}

	@Test
	void rendersAPageThatOnlyFailsPlainDownloads() {
		long id = insert(site.on("/browsers-only", exchange -> {
			boolean browser = exchange.getRequestHeaders().getFirst("User-Agent").contains("Chrome");
			TestSite.answer(exchange, browser ? 200 : 503, "text/html", SavedPages.html("page-text"));
		}));

		send(id);
		awaitEmptyQueue();

		assertThat(row(id).get("description_source")).isEqualTo("browser");
	}

	@Test
	void finishesAPageWithoutADescription() {
		long id = insert(site.page("/empty", SavedPages.html("javascript-empty")));

		send(id);
		awaitEmptyQueue();

		assertThat(row(id).get("description")).isNull();
		assertThat(row(id).get("description_source")).isEqualTo("none");
		assertThat(row(id).get("enriched_at")).isNotNull();
	}

	@Test
	void deadLettersAnAlwaysFailingPageAndAMissingJobOnce() {
		long id = insert(site.status("/down", 503));
		long missing = 999_999;

		send(id);
		send(missing);
		awaitEmptyQueue();
		List<String> dead = new ArrayList<>();
		await(() -> {
			sqs.receiveMessage(request -> request.queueUrl(deadLetterUrl).maxNumberOfMessages(10)
					.visibilityTimeout(60)).messages().stream().map(Message::body).forEach(dead::add);
			return dead.size() >= 2;
		});

		assertThat(dead).containsExactlyInAnyOrder(Long.toString(id), Long.toString(missing));
		assertThat(row(id)).containsEntry("enriched_at", null).containsEntry("description_source", null);
		assertThat(row(id).get("failed_at")).isNotNull();
		// Three attempts, each a download and then the browser.
		assertThat(hits("/down")).isEqualTo(6);
	}

	@Test
	void theMigrationLeavesExistingRowsUnchanged() {
		FluentConfiguration oldSchema = Flyway.configure().dataSource(jdbc.getDataSource()).schemas("old");
		oldSchema.target("4").load().migrate();
		jdbc.update("""
				INSERT INTO old.jobs (apply_url, company, title, source, description, enriched_at)
				VALUES ('a', 'Acme', 'Intern', 'test', 'text', now()), ('b', 'Acme', 'Intern', 'test', NULL, now())
				""");
		String select = "SELECT id, apply_url, description, enriched_at, queued_at FROM old.jobs ORDER BY id";
		List<Map<String, Object>> before = jdbc.queryForList(select);

		oldSchema.target("5").load().migrate();

		assertThat(jdbc.queryForList(select)).isEqualTo(before);
		assertThat(jdbc.queryForList("SELECT description_source FROM old.jobs", String.class))
				.containsExactly(null, null);
		assertThatThrownBy(() -> jdbc.update("UPDATE old.jobs SET description_source = 'guess'"))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	private static long hits(String path) {
		return site.requests().stream().filter(path::equals).count();
	}

	private long insert(URI url) {
		return jdbc.queryForObject("""
				INSERT INTO jobs (apply_url, company, title, source) VALUES (?, 'Acme', 'Intern', 'test') RETURNING id
				""", Long.class, url.toString());
	}

	private Map<String, Object> row(long id) {
		return jdbc.queryForMap("SELECT description, description_source, enriched_at, failed_at FROM jobs WHERE id = ?", id);
	}

	private void send(long id) {
		sqs.sendMessage(request -> request.queueUrl(queueUrl).messageBody(Long.toString(id)));
	}

	private void awaitEmptyQueue() {
		await(() -> sqs.getQueueAttributes(request -> request.queueUrl(queueUrl).attributeNames(
						QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES,
						QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE,
						QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_DELAYED))
				.attributes().values().stream().allMatch("0"::equals));
	}

	private static void await(BooleanSupplier condition) {
		long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
		while (!condition.getAsBoolean()) {
			assertThat(System.nanoTime()).as("timed out").isLessThan(deadline);
			try {
				Thread.sleep(100);
			}
			catch (InterruptedException e) {
				throw new IllegalStateException(e);
			}
		}
	}

	private static SqsClient localClient() {
		return SqsClient.builder()
				.endpointOverride(URI.create("http://" + elasticmq.getHost() + ":" + elasticmq.getMappedPort(9324)))
				.region(Region.US_EAST_2)
				.credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("fake", "fake")))
				.build();
	}
}
