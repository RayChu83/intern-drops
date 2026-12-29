package com.interndrops.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PageFetcherTest {

	private static HttpServer server;
	private static String base;

	private final PageFetcher fetcher = fetcher(Duration.ofSeconds(5));

	@BeforeAll
	static void startServer() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.setExecutor(Executors.newCachedThreadPool(task -> {
			Thread thread = new Thread(task);
			thread.setDaemon(true);
			return thread;
		}));
		server.createContext("/status/", exchange -> {
			String path = exchange.getRequestURI().getPath();
			String retryAfter = exchange.getRequestURI().getQuery();
			if (retryAfter != null) {
				exchange.getResponseHeaders().add("Retry-After", retryAfter);
			}
			exchange.sendResponseHeaders(Integer.parseInt(path.substring("/status/".length())), -1);
			exchange.close();
		});
		server.createContext("/latin1", exchange -> {
			byte[] body = "café".getBytes(StandardCharsets.ISO_8859_1);
			exchange.getResponseHeaders().add("Content-Type", "text/html; charset=ISO-8859-1");
			exchange.sendResponseHeaders(200, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		server.createContext("/agent", exchange -> {
			byte[] body = exchange.getRequestHeaders().getFirst("User-Agent").getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		server.createContext("/redirect", exchange -> {
			exchange.getResponseHeaders().add("Location", "/latin1");
			exchange.sendResponseHeaders(302, -1);
			exchange.close();
		});
		server.createContext("/no-headers", exchange -> sleep());
		server.createContext("/stalled-body", exchange -> {
			exchange.sendResponseHeaders(200, 100);
			OutputStream body = exchange.getResponseBody();
			body.write('a');
			body.flush();
			sleep();
		});
		server.start();
		base = "http://127.0.0.1:" + server.getAddress().getPort();
	}

	@AfterAll
	static void stopServer() {
		server.stop(0);
	}

	@Test
	void returnsTheBodyDecodedWithItsCharsetAfterRedirects() {
		assertThat(fetcher.fetch(base + "/redirect")).contains("café");
	}

	@Test
	void identifiesItselfGenerically() {
		assertThat(fetcher.fetch(base + "/agent")).contains("Mozilla/5.0 (compatible; job-description-worker)");
	}

	@ParameterizedTest
	@ValueSource(ints = { 400, 401, 403, 404, 410 })
	void permanentStatusesAreEmpty(int status) {
		assertThat(fetcher.fetch(base + "/status/" + status)).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(ints = { 408, 425, 429, 500, 502, 503 })
	void temporaryStatusesAreTransient(int status) {
		assertThat(failure(fetcher, base + "/status/" + status).retryAfter()).isNull();
	}

	@Test
	void carriesANumericRetryAfter() {
		assertThat(failure(fetcher, base + "/status/429?120").retryAfter()).isEqualTo(Duration.ofSeconds(120));
		assertThat(failure(fetcher, base + "/status/429?tomorrow").retryAfter()).isNull();
	}

	@ParameterizedTest
	@ValueSource(strings = { "/no-headers", "/stalled-body" })
	void timesOutAsTransient(String path) {
		PageFetcher impatient = fetcher(Duration.ofMillis(300));
		long start = System.nanoTime();

		failure(impatient, base + path);

		assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
	}

	@Test
	void refusedConnectionIsTransient() {
		failure(fetcher, "http://127.0.0.1:1/");
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "not a url", "ftp://example.com/x", "mailto:jobs@example.com", "/relative",
			"https:///nohost" })
	void invalidUrlsAreEmpty(String url) {
		assertThat(fetcher.fetch(url)).isEmpty();
	}

	private static TransientFailureException failure(PageFetcher fetcher, String url) {
		TransientFailureException failure = catchThrowableOfType(TransientFailureException.class,
				() -> fetcher.fetch(url));
		assertThat(failure).isNotNull();
		return failure;
	}

	private static PageFetcher fetcher(Duration timeout) {
		return new PageFetcher(new WorkerSettings(1, timeout, timeout, timeout.multipliedBy(6), Duration.ofSeconds(1),
				Duration.ofSeconds(1)));
	}

	private static void sleep() {
		try {
			Thread.sleep(5000);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
}
