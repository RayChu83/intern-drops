package com.interndrops.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.InstanceOfAssertFactories.type;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Uses the real Chromium, against a site on this machine only. */
class PageRendererTest {

	private final TestSite site = new TestSite();
	private final PublicOnlyProxy proxy = TestSettings.localProxy();
	private final PageRenderer renderer = renderer(Duration.ofSeconds(20));

	@AfterEach
	void stop() throws IOException {
		site.close();
		proxy.close();
	}

	@Test
	void startsWithTheInstalledBrowser() {
		renderer.requireBrowser();
	}

	@Test
	void returnsThePageAfterItsScriptsRan() {
		URI url = site.page("/job", SavedPages.html("javascript"));

		assertThat(renderer.render(url)).asInstanceOf(type(FetchResult.Page.class)).satisfies(page -> {
			assertThat(page.body()).contains("<h3>Responsibilities</h3>");
			assertThat(page.finalUrl()).isEqualTo(url);
		});
	}

	@Test
	void readsAPageWhosePolicyForbidsEval() {
		URI url = site.on("/strict", exchange -> {
			exchange.getResponseHeaders().add("Content-Security-Policy", "default-src 'none'; script-src 'self'");
			TestSite.answer(exchange, 200, "text/html", "<p>Job</p>");
		});

		assertThat(renderer.render(url)).asInstanceOf(type(FetchResult.Page.class))
				.satisfies(page -> assertThat(page.body()).contains("<p>Job</p>"));
	}

	@Test
	void rendersOnSeveralThreadsAtOnce() throws Exception {
		List<URI> urls = IntStream.range(0, 4)
				.mapToObj(i -> site.page("/job" + i, "<script>document.write('page ' + " + i + ")</script>"))
				.toList();
		try (ExecutorService threads = Executors.newFixedThreadPool(4)) {
			List<Future<FetchResult>> results = urls.stream()
					.map(url -> threads.submit(() -> renderer.render(url)))
					.toList();
			for (int i = 0; i < 4; i++) {
				assertThat(((FetchResult.Page) results.get(i).get()).body()).contains("page " + i + "</body>");
			}
		}
	}

	@ParameterizedTest
	@ValueSource(ints = { 404, 410 })
	void aMissingPageIsGone(int status) {
		assertThat(renderer.render(site.status("/x", status))).isInstanceOf(FetchResult.Gone.class);
	}

	@ParameterizedTest
	@ValueSource(ints = { 408, 429, 503 })
	void aTemporaryStatusIsTransient(int status) {
		failure(renderer, site.status("/x", status));
	}

	@Test
	void aTemporaryStatusAfterAScriptMovedThePageIsTransient() {
		site.status("/busy", 503);

		failure(renderer, site.page("/start", "<script>location.href = '/busy'</script>"));
	}

	@Test
	void aPageThatNeverAnswersIsTransient() {
		failure(renderer(Duration.ofSeconds(3)), site.on("/slow", exchange -> Thread.sleep(30_000)));
	}

	@Test
	void aPageWhoseScriptNeverEndsIsTransient() {
		URI url = site.page("/hang", "<p>Job</p><script>setTimeout(() => { for (;;) {} }, 200)</script>");
		long start = System.nanoTime();

		failure(renderer(Duration.ofSeconds(3)), url);

		assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
	}

	@Test
	void aBrowserCrashIsTransient() {
		failure(renderer, site.on("/crash", exchange -> {
			ProcessHandle.current().descendants()
					.filter(process -> process.info().command().orElse("").contains("chrom"))
					.forEach(ProcessHandle::destroyForcibly);
			Thread.sleep(1000);
		}));
	}

	@Test
	void aDownloadIsRefused() {
		assertThat(renderer.render(site.on("/pdf",
				exchange -> TestSite.answer(exchange, 200, "application/pdf", "%PDF-1.4"))))
				.isInstanceOf(FetchResult.Refused.class);
	}

	@ParameterizedTest
	@ValueSource(strings = { "https://10.0.0.1/", "https://127.0.0.2/" })
	void anInternalAddressIsBlockedDirectlyByRedirectAndByScript(String url) {
		assertThat(renderer.render(URI.create(url))).isInstanceOf(FetchResult.Blocked.class);
		assertThat(renderer.render(site.redirect("/redirect", url))).isInstanceOf(FetchResult.Blocked.class);
		assertThat(renderer.render(site.page("/script", "<script>location.href = '" + url + "'</script>")))
				.isInstanceOf(FetchResult.Blocked.class);
	}

	@Test
	void anUnreachableHostIsTransient() {
		failure(renderer, URI.create("https://nowhere.invalid/"));
	}

	@Test
	void theResourcesOfAPageCannotComeFromInternalAddresses() {
		site.page("/allowed", "allowed");
		try (TestSite internal = new TestSite("::1")) {
			URI secret = internal.page("/secret", "secret");

			renderer.render(site.page("/page", """
					<iframe src="%1$s"></iframe><img src="%1$s"><script>fetch("%1$s", { mode: "no-cors" })</script>
					<iframe src="/allowed"></iframe>
					""".formatted(secret)));

			assertThat(internal.requests()).isEmpty();
			assertThat(site.requests()).contains("/allowed");
		}
	}

	private static void failure(PageRenderer renderer, URI url) {
		assertThat(catchThrowableOfType(TransientFailureException.class, () -> renderer.render(url))).isNotNull();
	}

	private PageRenderer renderer(Duration timeout) {
		return new PageRenderer(TestSettings.timeouts(Duration.ofSeconds(5), timeout), proxy);
	}
}
