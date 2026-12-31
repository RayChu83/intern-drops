package com.interndrops.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class EmbedderTest {

	private static final String MODEL = "test-model";

	private final JsonMapper jsonMapper = JsonMapper.builder().build();
	private final TestSite ollama = new TestSite();
	private final CountDownLatch testOver = new CountDownLatch(1);

	@AfterEach
	void stop() {
		testOver.countDown();
		ollama.close();
	}

	@Test
	void sendsTheModelAndTextAndReturnsTheVector() {
		AtomicReference<String> sent = new AtomicReference<>();
		ollama.on("/api/embed", exchange -> {
			sent.set(exchange.getRequestMethod() + " "
					+ new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			TestSite.answer(exchange, 200, "application/json", vectors(Embedder.DIMENSIONS));
		});

		Embedder.Result result = embedder().embed("Software \"Intern\"\nBerlin");

		assertThat(result).isInstanceOfSatisfying(Embedder.Embedded.class, embedded -> {
			assertThat(embedded.vector()).hasSize(Embedder.DIMENSIONS);
			assertThat(embedded.vector()[0]).isEqualTo(0.25f);
		});
		assertThat(sent.get()).startsWith("POST ");
		assertThat(jsonMapper.readTree(sent.get().substring(5)))
				.isEqualTo(jsonMapper.readTree("{\"model\":\"test-model\",\"input\":\"Software \\\"Intern\\\"\\nBerlin\"}"));
	}

	@Test
	void reportsNoConnectionAsUnavailable() {
		URI closed = ollama.url("");
		ollama.close();

		assertThat(embedder(closed).embed("text")).isInstanceOf(Embedder.Unavailable.class);
	}

	@Test
	void reportsASlowAnswerAsUnavailable() {
		ollama.on("/api/embed", exchange -> holdOpen());

		assertGivesUp();
	}

	@Test
	void reportsAnAnswerThatStallsHalfwayAsUnavailable() {
		ollama.on("/api/embed", exchange -> {
			exchange.sendResponseHeaders(200, 100);
			exchange.getResponseBody().write('{');
			exchange.getResponseBody().flush();
			holdOpen();
		});

		assertGivesUp();
	}

	@ParameterizedTest
	@ValueSource(ints = { 404, 502, 503 })
	void reportsAnAnswerAboutTheServerAsUnavailable(int status) {
		answer(status, "{\"error\":\"model \\\"test-model\\\" not found\"}");

		assertThat(embedder().embed("text")).isInstanceOfSatisfying(Embedder.Unavailable.class,
				unavailable -> assertThat(unavailable.reason()).contains(String.valueOf(status), "not found"));
	}

	@ParameterizedTest
	@ValueSource(ints = { 400, 500 })
	void reportsAnErrorAboutTheRequestAsThisTextFailing(int status) {
		answer(status, "{\"error\":\"broken\"}");

		assertThat(embedder().embed("text")).isInstanceOfSatisfying(Embedder.TextFailed.class,
				failed -> assertThat(failed.reason()).contains(String.valueOf(status), "broken"));
	}

	@ParameterizedTest
	@ValueSource(ints = { 3, Embedder.DIMENSIONS + 1 })
	void rejectsAVectorOfTheWrongLength(int length) {
		answer(200, vectors(length));

		assertThat(embedder().embed("text")).isInstanceOf(Embedder.TextFailed.class);
	}

	@ParameterizedTest
	@ValueSource(strings = { "{}", "{\"embeddings\":[]}", "{\"embeddings\":[null]}", "<html>" })
	void rejectsAnAnswerWithoutAVector(String body) {
		answer(200, body);

		assertThat(embedder().embed("text")).isInstanceOf(Embedder.TextFailed.class);
	}

	/** Returning from a handler closes the connection, which would also end the wait for an answer. */
	private void holdOpen() throws InterruptedException {
		testOver.await(30, TimeUnit.SECONDS);
	}

	private void assertGivesUp() {
		Embedder.Result result = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> embedder().embed("text"));

		assertThat(result).isInstanceOf(Embedder.Unavailable.class);
	}

	private void answer(int status, String body) {
		ollama.on("/api/embed", exchange -> TestSite.answer(exchange, status, "application/json", body));
	}

	private static String vectors(int length) {
		float[] vector = new float[length];
		Arrays.fill(vector, 0.25f);
		return "{\"model\":\"test-model\",\"embeddings\":[" + Arrays.toString(vector) + "]}";
	}

	private Embedder embedder() {
		return embedder(ollama.url(""));
	}

	private Embedder embedder(URI url) {
		return new Embedder(new EmbeddingSettings(url, MODEL, Duration.ofSeconds(1), Duration.ofMinutes(1)),
				jsonMapper);
	}
}
