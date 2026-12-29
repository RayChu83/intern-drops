package com.interndrops.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

@SpringBootTest(classes = WorkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
		properties = { "worker.request-timeout=1s", "worker.visibility-timeout=10s", "worker.backoff-base=1s",
				"worker.backoff-max=1s" })
@ActiveProfiles("worker")
@Import(WorkerIntegrationTest.LocalSqs.class)
@DirtiesContext
class WorkerIntegrationTest {

	@ServiceConnection
	static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:latest");

	static final GenericContainer<?> elasticmq = new GenericContainer<>("softwaremill/elasticmq-native:latest")
			.withExposedPorts(9324)
			.waitingFor(Wait.forListeningPort());

	private static final Map<String, AtomicInteger> hits = new ConcurrentHashMap<>();

	private static HttpServer pages;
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
		startPages();
	}

	@TestConfiguration
	static class LocalSqs {

		@Bean
		@Primary
		SqsClient localSqsClient() {
			return localClient();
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
		pages.stop(0);
	}

	// The real fallback would call public job boards.
	@MockitoBean
	CompanyBoardSearch boardSearch;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	SqsClient sqs;

	@BeforeEach
	void noBoardMatch() {
		when(boardSearch.findPostingUrl(any())).thenReturn(Optional.empty());
	}

	@Test
	void savesTheDescriptionOnceAndEmptiesTheQueue() {
		long id = insert("/ok");

		send(id);
		awaitEmptyQueue();
		Map<String, Object> first = row(id);
		send(id);
		awaitEmptyQueue();

		assertThat(first.get("description")).isEqualTo("Build things");
		assertThat(row(id)).isEqualTo(first);
		assertThat(hits.get("/ok")).hasValue(1);
	}

	@Test
	void retriesARateLimitedPage() {
		long id = insert("/busy-once");

		send(id);
		awaitEmptyQueue();

		assertThat(row(id).get("description")).isEqualTo("Build things");
		assertThat(hits.get("/busy-once")).hasValue(2);
	}

	@Test
	void finishesAPageWithoutDataWithNoDescription() {
		long id = insert("/plain");

		send(id);
		awaitEmptyQueue();

		assertThat(row(id).get("description")).isNull();
		assertThat(row(id).get("enriched_at")).isNotNull();
	}

	@Test
	void deadLettersAnAlwaysFailingPageAndAMissingJobOnce() {
		long id = insert("/down");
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
		assertThat(row(id).get("enriched_at")).isNull();
		assertThat(hits.get("/down")).hasValue(3);
	}

	private long insert(String path) {
		return jdbc.queryForObject("""
				INSERT INTO jobs (apply_url, company, title, source) VALUES (?, 'Acme', 'Intern', 'test') RETURNING id
				""", Long.class, "http://127.0.0.1:" + pages.getAddress().getPort() + path);
	}

	private Map<String, Object> row(long id) {
		return jdbc.queryForMap("SELECT description, enriched_at FROM jobs WHERE id = ?", id);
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
		long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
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

	private static void startPages() {
		try {
			pages = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		}
		catch (IOException e) {
			throw new IllegalStateException(e);
		}
		pages.createContext("/", exchange -> {
			String path = exchange.getRequestURI().getPath();
			int hit = hits.computeIfAbsent(path, key -> new AtomicInteger()).incrementAndGet();
			int status = path.equals("/down") ? 503 : path.equals("/busy-once") && hit == 1 ? 429 : 200;
			byte[] body = (path.equals("/plain") ? "<p>Apply here</p>" : """
					<script type="application/ld+json">{"@type":"JobPosting","description":"<p>Build things</p>"}</script>
					""").getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(status, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		pages.start();
	}
}
