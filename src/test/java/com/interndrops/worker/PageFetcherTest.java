package com.interndrops.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PageFetcherTest {

	private final TestSite site = new TestSite();
	private final PublicOnlyProxy proxy = TestSettings.localProxy();
	private final PageFetcher fetcher = fetcher(Duration.ofSeconds(5));

	@AfterEach
	void stop() throws IOException {
		site.close();
		proxy.close();
	}

	@Test
	void returnsTheBodyDecodedWithItsCharsetAndTheUrlAfterRedirects() {
		URI latin1 = site.on("/latin1", exchange -> {
			byte[] body = "café".getBytes(StandardCharsets.ISO_8859_1);
			exchange.getResponseHeaders().add("Content-Type", "text/html; charset=ISO-8859-1");
			exchange.sendResponseHeaders(200, body.length);
			exchange.getResponseBody().write(body);
		});

		assertThat(fetcher.fetch(site.redirect("/redirect", "/latin1"))).isEqualTo(new FetchResult.Page("café", latin1));
	}

	@Test
	void identifiesItselfGenerically() {
		URI url = site.on("/agent", exchange -> TestSite.answer(exchange, 200, "text/plain",
				exchange.getRequestHeaders().getFirst("User-Agent")));

		assertThat(fetcher.fetch(url))
				.isEqualTo(new FetchResult.Page("Mozilla/5.0 (compatible; job-description-worker)", url));
	}

	@ParameterizedTest
	@ValueSource(ints = { 404, 410 })
	void aMissingPageIsGone(int status) {
		assertThat(fetcher.fetch(site.status("/x", status))).isInstanceOf(FetchResult.Gone.class);
	}

	@ParameterizedTest
	@ValueSource(ints = { 400, 401, 403 })
	void otherPermanentStatusesAreRefused(int status) {
		assertThat(fetcher.fetch(site.status("/x", status))).isInstanceOf(FetchResult.Refused.class);
	}

	@ParameterizedTest
	@ValueSource(ints = { 408, 425, 429, 500, 502, 503 })
	void temporaryStatusesAreTransient(int status) {
		assertThat(failure(fetcher, site.status("/x", status)).retryAfter()).isNull();
	}

	@Test
	void onlyAServerErrorWithoutRetryAfterIsWorthTryingInABrowser() {
		assertThat(failure(fetcher, site.status("/x", 503))).isInstanceOf(DownloadFailedException.class);
		assertThat(failure(fetcher, site.status("/x", 429))).isNotInstanceOf(DownloadFailedException.class);
		assertThat(failure(fetcher, site.on("/later", exchange -> {
			exchange.getResponseHeaders().add("Retry-After", "60");
			exchange.sendResponseHeaders(503, -1);
		}))).isNotInstanceOf(DownloadFailedException.class);
	}

	@Test
	void carriesANumericRetryAfter() {
		assertThat(failure(fetcher, busy("120")).retryAfter()).isEqualTo(Duration.ofSeconds(120));
		assertThat(failure(fetcher, busy("tomorrow")).retryAfter()).isNull();
	}

	@Test
	void timesOutAsTransientBeforeTheHeadersOrInTheBody() {
		PageFetcher impatient = fetcher(Duration.ofMillis(300));
		URI noHeaders = site.on("/no-headers", exchange -> Thread.sleep(5000));
		URI stalledBody = site.on("/stalled-body", exchange -> {
			exchange.sendResponseHeaders(200, 100);
			exchange.getResponseBody().write('a');
			exchange.getResponseBody().flush();
			Thread.sleep(5000);
		});
		long start = System.nanoTime();

		failure(impatient, noHeaders);
		failure(impatient, stalledBody);

		assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
	}

	@ParameterizedTest
	@ValueSource(strings = { "http://127.0.0.1:1/", "https://127.0.0.1:1/", "http://nowhere.invalid/",
			"https://nowhere.invalid/" })
	void anUnreachableHostIsTransient(String url) {
		failure(fetcher, URI.create(url));
	}

	@ParameterizedTest
	@ValueSource(strings = { "http://10.0.0.1/", "https://10.0.0.1/", "http://169.254.169.254/latest/meta-data",
			"http://[::1]/", "http://127.0.0.2/" })
	void anInternalAddressIsBlockedDirectlyAndByRedirect(String url) {
		assertThat(fetcher.fetch(URI.create(url))).isInstanceOf(FetchResult.Blocked.class);
		assertThat(fetcher.fetch(site.redirect("/redirect", url))).isInstanceOf(FetchResult.Blocked.class);
	}

	@Test
	void anHttpsIpv6AddressIsLeftToTheBrowser() {
		assertThat(fetcher.fetch(URI.create("https://[::1]/"))).isInstanceOf(FetchResult.Refused.class);
	}

	private URI busy(String retryAfter) {
		return site.on("/busy", exchange -> {
			exchange.getResponseHeaders().add("Retry-After", retryAfter);
			exchange.sendResponseHeaders(429, -1);
		});
	}

	private static TransientFailureException failure(PageFetcher fetcher, URI url) {
		TransientFailureException failure = catchThrowableOfType(TransientFailureException.class,
				() -> fetcher.fetch(url));
		assertThat(failure).isNotNull();
		return failure;
	}

	private PageFetcher fetcher(Duration timeout) {
		return new PageFetcher(TestSettings.timeouts(timeout, timeout), proxy);
	}
}
