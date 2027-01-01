package com.interndrops.backend.email;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import com.interndrops.backend.email.ResendClient.Result;

import tools.jackson.databind.json.JsonMapper;

@ExtendWith(OutputCaptureExtension.class)
class ResendClientTest {

	private final JsonMapper jsonMapper = JsonMapper.builder().build();
	private final CountDownLatch testOver = new CountDownLatch(1);
	private HttpServer server;

	@BeforeEach
	void start() throws Exception {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
		server.start();
	}

	@AfterEach
	void stop() {
		testOver.countDown();
		server.stop(0);
	}

	@Test
	void sendsTheEmailWithTheKey() {
		AtomicReference<String> key = new AtomicReference<>();
		AtomicReference<String> body = new AtomicReference<>();
		server.createContext("/emails", exchange -> {
			key.set(exchange.getRequestHeaders().getFirst("Authorization"));
			body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			answer(200, "{\"id\":\"1\"}").handle(exchange);
		});

		assertThat(send()).isEqualTo(Result.SENT);
		assertThat(key.get()).isEqualTo("Bearer test-key");
		assertThat(jsonMapper.readTree(body.get())).isEqualTo(jsonMapper.readTree("""
				{"from":"from@test.dev","to":"a@b.com","subject":"Subject","text":"Text"}"""));
	}

	@ParameterizedTest
	@ValueSource(ints = { 403, 429, 500 })
	void reportsARefusalAndLogsOnlyItsStatusAndName(int status, CapturedOutput output) {
		server.createContext("/emails", answer(status, """
				{"statusCode":%d,"name":"some_error","message":"Not allowed to send to a@b.com"}""".formatted(status)));

		assertThat(send()).isEqualTo(Result.FAILED);
		assertThat(output).contains("Resend answered " + status + " some_error").doesNotContain("a@b.com");
	}

	@ParameterizedTest
	@CsvSource({ "Invalid `to` field, BAD_ADDRESS", "Invalid `from` field, FAILED" })
	void blamesTheAddressOnlyForItsOwnError(String message, Result expected) {
		server.createContext("/emails", answer(422, """
				{"statusCode":422,"name":"validation_error","message":"%s"}""".formatted(message)));

		assertThat(send()).isEqualTo(expected);
	}

	@Test
	void warnsAtStartupWithoutAKey(CapturedOutput output) {
		new ResendClient("http://127.0.0.1", "", "from@test.dev", jsonMapper);

		assertThat(output).contains("RESEND_API_KEY is not set");
	}

	@Test
	void reportsAnAnswerThatIsNotJson() {
		server.createContext("/emails", answer(502, "<html>"));

		assertThat(send()).isEqualTo(Result.FAILED);
	}

	@Test
	void reportsNoConnection() {
		server.stop(0);

		assertThat(send()).isEqualTo(Result.FAILED);
	}

	@Test
	void givesUpOnASlowAnswer() {
		server.createContext("/emails", exchange -> {
			try {
				testOver.await();
			} catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
			}
		});

		assertTimeoutPreemptively(Duration.ofSeconds(8), () -> assertThat(send()).isEqualTo(Result.FAILED));
	}

	private Result send() {
		return new ResendClient("http://127.0.0.1:" + server.getAddress().getPort(), "test-key", "from@test.dev",
				jsonMapper).send("a@b.com", "Subject", "Text");
	}

	private static HttpHandler answer(int status, String text) {
		return exchange -> {
			byte[] body = text.getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(status, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		};
	}
}
