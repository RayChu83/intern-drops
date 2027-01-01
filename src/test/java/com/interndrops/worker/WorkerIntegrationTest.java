package com.interndrops.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import com.sun.net.httpserver.HttpExchange;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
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
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(classes = WorkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
		properties = { "worker.request-timeout=1s", "worker.browser-timeout=10s", "worker.visibility-timeout=30s",
				"worker.backoff-base=1s", "worker.backoff-max=1s",
				"worker.embedding.interval=100ms", "worker.embedding.model=test-model" })
@ActiveProfiles("worker")
@Import(WorkerIntegrationTest.LocalSqs.class)
@DirtiesContext
@ExtendWith(OutputCaptureExtension.class)
class WorkerIntegrationTest {

	@ServiceConnection
	static final PostgreSQLContainer postgres = new PostgreSQLContainer(
			DockerImageName.parse("pgvector/pgvector:1.0.0-pg19-trixie").asCompatibleSubstituteFor("postgres"));

	static final GenericContainer<?> elasticmq = new GenericContainer<>("softwaremill/elasticmq-native:latest")
			.withExposedPorts(9324)
			.waitingFor(Wait.forListeningPort());

	private static final TestSite site = new TestSite();
	private static final TestSite ollama = new TestSite();

	/** Every text the fake Ollama was asked about. */
	private static final Queue<String> asked = new ConcurrentLinkedQueue<>();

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
		registry.add("worker.embedding.url", () -> ollama.url(""));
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
		ollama.close();
	}

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	SqsClient sqs;

	@Autowired
	EnrichmentRepository repository;

	@BeforeEach
	void ollamaWorks() {
		ollama(WorkerIntegrationTest::answerVector);
	}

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
		awaitVectorOf(id, "Intern\nAcme");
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

	@Test
	void givesAQueuedJobAVectorOnce() {
		long id = insert(site.page("/queued", SavedPages.html("jsonld")), "Queued");
		jdbc.update("UPDATE jobs SET locations = '{Berlin,NYC}' WHERE id = ?", id);

		send(id);
		awaitEmptyQueue();
		await(() -> vectorLength(id) != null);
		Map<String, Object> first = embedding(id);
		send(id);
		awaitEmptyQueue();

		String text = asked("Queued").getLast();
		assertThat(text).startsWith("Queued\nAcme\nBerlin, NYC\n").contains("Telemetry team");
		assertThat(vectorLength(id)).isEqualTo(text.length());
		assertThat(first).containsEntry("embedding_model", "test-model");
		assertThat(first.get("embedding_requested_at")).isNotNull();
		assertThat(embedding(id)).isEqualTo(first);
	}

	@Test
	void leavesAJobThatNeverCameThroughTheQueueAlone() {
		long old = insert(URI.create("old"), "Old");
		makeNewest(old);

		// The loop goes newest first, so it would reach the old job before this one.
		awaitVectorOf(insertWaiting("After old").getFirst(), "After old\nAcme");

		assertThat(asked("Old")).isEmpty();
		assertThat(embedding(old)).containsEntry("embedding", null).containsEntry("embedding_requested_at", null);
	}

	@Test
	void usesTheTitleCompanyAndLocationsOfAJobWithoutADescription() {
		long id = insert(site.page("/no-description", SavedPages.html("javascript-empty")), "Undescribed");
		jdbc.update("UPDATE jobs SET locations = '{Berlin,NYC}' WHERE id = ?", id);

		send(id);
		awaitEmptyQueue();

		awaitVectorOf(id, "Undescribed\nAcme\nBerlin, NYC");
	}

	@Test
	void cutsALongTextWithoutSplittingACharacter() {
		long id = insert(URI.create("long"), "Long");

		jdbc.update("UPDATE jobs SET description = repeat('😀', 9000), embedding_requested_at = now() WHERE id = ?", id);

		awaitVectorOf(id, "Long\nAcme\n" + "😀".repeat(8000 - "Long\nAcme\n".length()));
	}

	@Test
	void savesDescriptionsDuringAnOutageAndVectorsAfterIt() {
		ollama(WorkerIntegrationTest::answerBusy);
		long id = insert(site.page("/outage", SavedPages.html("jsonld")), "Outage");

		send(id);
		awaitEmptyQueue();
		await(() -> asked("Outage").stream().filter(text -> text.contains("Telemetry team")).count() >= 2);

		assertThat(row(id).get("description")).asString().contains("Telemetry team");
		assertThat(embedding(id)).containsEntry("embedding", null);
		ollama(WorkerIntegrationTest::answerVector);
		awaitVectorOf(id, asked("Outage").getLast());
	}

	@Test
	void stopsAPassWhenOllamaIsUnavailable() {
		ollama(WorkerIntegrationTest::answerBusy);
		List<Long> ids = insertWaiting("Second in line", "First in line");

		await(() -> asked("First in line").size() >= 2);

		assertThat(asked("Second in line")).isEmpty();
		assertThat(attempts(ids.getLast())).isZero();
		ollama(WorkerIntegrationTest::answerVector);
		awaitVectorOf(ids.getFirst(), "Second in line\nAcme");
	}

	@Test
	void skipsABadJobAndTriesItAgainLater() {
		ollamaFailsOn("Bad");
		List<Long> ids = insertWaiting("Good behind", "Bad", "Good ahead");

		awaitVectorOf(ids.get(0), "Good behind\nAcme");
		awaitVectorOf(ids.get(2), "Good ahead\nAcme");

		assertThat(embedding(ids.get(1))).containsEntry("embedding", null);
		ollama(WorkerIntegrationTest::answerVector);
		makeDue(ids.get(1));
		awaitVectorOf(ids.get(1), "Bad\nAcme");
		assertThat(attempts(ids.get(1))).isZero();
	}

	@Test
	void waitsLongerAfterEachFailureAndGivesUpAfterTheFifth(CapturedOutput output) {
		ollamaFailsOn("Hopeless");
		long id = insertWaiting("Hopeless").getFirst();

		List<Integer> waits = new ArrayList<>();
		for (int i = 1; i <= 4; i++) {
			int failures = i;
			await(() -> attempts(id) == failures);
			waits.add(minutesToRetry(id));
			assertThat(output).doesNotContain("Gave up on a vector for job " + id);
			makeDue(id);
		}
		await(() -> output.getOut().contains("Gave up on a vector for job " + id));
		makeNewest(id);
		// The loop goes newest first, so it would reach the hopeless job before this one.
		awaitVectorOf(insertWaiting("After hopeless").getFirst(), "After hopeless\nAcme");

		assertThat(waits).containsExactly(1, 2, 4, 8);
		assertThat(asked("Hopeless")).hasSize(5);
		assertThat(attempts(id)).isEqualTo(5);
		assertThat(minutesToRetry(id)).isNull();
	}

	@Test
	void takesTheNewestHundredJobsPerRun() {
		ollama(WorkerIntegrationTest::answerBusy);
		List<Long> ids = insertWaiting(titles("Crowd", 101));

		List<Long> batch = repository.findWithoutEmbedding().stream().map(EnrichmentRepository.JobText::id).toList();

		assertThat(batch).containsExactlyElementsOf(ids.subList(1, 101).reversed());
		ollama(WorkerIntegrationTest::answerVector);
		ids.forEach(id -> await(() -> vectorLength(id) != null));
	}

	@Test
	void jobsThatAreNotDueOrGivenUpDoNotBlockOthers() {
		jdbc.update("""
				INSERT INTO jobs (apply_url, company, title, source, posted_at, embedding_requested_at,
					embedding_attempts, embedding_retry_at)
				SELECT 'blocker' || i, 'Acme', 'Blocker', 'test', now(), now(),
					CASE WHEN i <= 100 THEN 1 ELSE 5 END, CASE WHEN i <= 100 THEN now() + interval '1 hour' END
				FROM generate_series(1, 200) i
				""");

		awaitVectorOf(insertWaiting("Behind blockers").getFirst(), "Behind blockers\nAcme");

		assertThat(asked("Blocker")).isEmpty();
	}

	@Test
	void aNewDescriptionGivesAFailedJobAFreshStart() {
		long id = insert(site.page("/fresh", SavedPages.html("jsonld")), "Fresh");
		jdbc.update("""
				UPDATE jobs SET embedding_requested_at = now(), embedding_attempts = 5,
					embedding_retry_at = now() + interval '1 hour' WHERE id = ?
				""", id);

		send(id);
		awaitEmptyQueue();
		await(() -> vectorLength(id) != null);

		assertThat(asked("Fresh")).singleElement().asString().contains("Telemetry team");
	}

	@Test
	void dropsAVectorWhenTheDescriptionArrivesDuringEmbedding() {
		CountDownLatch embedding = new CountDownLatch(1);
		long id = insert(site.on("/during", exchange -> {
			embedding.await(10, TimeUnit.SECONDS);
			TestSite.answer(exchange, 200, "text/html", SavedPages.html("jsonld"));
		}), "During");
		ollama((exchange, text) -> {
			if (text.equals("During\nAcme")) {
				embedding.countDown();
				await(() -> row(id).get("enriched_at") != null);
			}
			answerVector(exchange, text);
		});

		send(id);
		awaitEmptyQueue();
		await(() -> vectorLength(id) != null);

		assertThat(asked("During").getFirst()).isEqualTo("During\nAcme");
		assertThat(asked("During").getLast()).contains("Telemetry team");
		assertThat(vectorLength(id)).isEqualTo(asked("During").getLast().length());
	}

	@Test
	void replacesTheVectorWhenTheDescriptionArrivesLater() {
		long id = insertWaiting("Later").getFirst();
		awaitVectorOf(id, "Later\nAcme");
		String page = site.page("/later", SavedPages.html("jsonld")).toString();
		jdbc.update("UPDATE jobs SET apply_url = ? WHERE id = ?", page, id);

		send(id);
		awaitEmptyQueue();
		await(() -> vectorLength(id) != null);

		assertThat(asked("Later").getLast()).contains("Telemetry team");
		assertThat(vectorLength(id)).isEqualTo(asked("Later").getLast().length());
	}

	@Test
	void aSecondPassChangesNothing() {
		long id = insertWaiting("Settled").getFirst();
		awaitVectorOf(id, "Settled\nAcme");
		Map<String, Object> first = embedding(id);
		makeNewest(id);

		// The loop goes newest first, so it would reach the settled job before this one.
		awaitVectorOf(insertWaiting("After settled").getFirst(), "After settled\nAcme");

		assertThat(asked("Settled")).hasSize(1);
		assertThat(embedding(id)).isEqualTo(first);
	}

	private interface Answer {
		void to(HttpExchange exchange, String text) throws IOException, InterruptedException;
	}

	private static void ollama(Answer answer) {
		ollama.on("/api/embed", exchange -> {
			String text = JsonMapper.shared().readTree(exchange.getRequestBody().readAllBytes()).get("input").asString();
			asked.add(text);
			answer.to(exchange, text);
		});
	}

	/** Starts with the length of the text, so that a test can tell which text a saved vector came from. */
	private static void answerVector(HttpExchange exchange, String text) throws IOException {
		float[] vector = new float[1024];
		vector[0] = text.length();
		TestSite.answer(exchange, 200, "application/json", "{\"embeddings\":[" + Arrays.toString(vector) + "]}");
	}

	private static void answerBusy(HttpExchange exchange, String text) throws IOException {
		TestSite.answer(exchange, 503, "application/json", "{\"error\":\"busy\"}");
	}

	private static void ollamaFailsOn(String title) {
		ollama((exchange, text) -> {
			if (text.startsWith(title + "\n")) {
				TestSite.answer(exchange, 500, "application/json", "{\"error\":\"bad text\"}");
			}
			else {
				answerVector(exchange, text);
			}
		});
	}

	private static String[] titles(String prefix, int count) {
		return IntStream.range(0, count).mapToObj(i -> prefix + " " + i).toArray(String[]::new);
	}

	private static List<String> asked(String title) {
		return asked.stream().filter(text -> text.startsWith(title + "\n")).toList();
	}

	/** One statement, so that no pass sees only some of the jobs. The last one is the newest. */
	private List<Long> insertWaiting(String... titles) {
		String rows = String.join(", ", Collections.nCopies(titles.length, "(?, 'Acme', ?, 'test', now())"));
		Object[] values = Arrays.stream(titles).flatMap(title -> Stream.of(title, title)).toArray();
		return jdbc.queryForList("INSERT INTO jobs (apply_url, company, title, source, embedding_requested_at) VALUES "
				+ rows + " RETURNING id", Long.class, values);
	}

	private void makeNewest(long id) {
		jdbc.update("UPDATE jobs SET posted_at = now() WHERE id = ?", id);
	}

	private void makeDue(long id) {
		await(() -> minutesToRetry(id) != null);
		jdbc.update("UPDATE jobs SET embedding_retry_at = now() WHERE id = ?", id);
	}

	private int attempts(long id) {
		return jdbc.queryForObject("SELECT embedding_attempts FROM jobs WHERE id = ?", Integer.class, id);
	}

	/** Rounded up, or null without a retry time. */
	private Integer minutesToRetry(long id) {
		return jdbc.queryForObject("""
				SELECT ceil(extract(epoch FROM embedding_retry_at - now()) / 60)::int FROM jobs WHERE id = ?
				""", Integer.class, id);
	}

	private Map<String, Object> embedding(long id) {
		return jdbc.queryForMap("""
				SELECT embedding::text AS embedding, embedding_model, embedding_requested_at FROM jobs WHERE id = ?
				""", id);
	}

	/** The length of the text that the saved vector came from, or null without a vector. */
	private Integer vectorLength(long id) {
		return jdbc.queryForObject("SELECT (embedding::real[])[1]::int FROM jobs WHERE id = ?", Integer.class, id);
	}

	private void awaitVectorOf(long id, String text) {
		await(() -> vectorLength(id) != null);
		assertThat(asked).contains(text);
		assertThat(vectorLength(id)).isEqualTo(text.length());
	}

	private static long hits(String path) {
		return site.requests().stream().filter(path::equals).count();
	}

	private long insert(URI url) {
		return insert(url, "Intern");
	}

	private long insert(URI url, String title) {
		return jdbc.queryForObject("""
				INSERT INTO jobs (apply_url, company, title, source) VALUES (?, 'Acme', ?, 'test') RETURNING id
				""", Long.class, url.toString(), title);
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
