package com.interndrops.worker;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.PlaywrightException;
import com.microsoft.playwright.Request;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.TimeoutError;
import com.microsoft.playwright.options.LoadState;
import com.microsoft.playwright.options.Proxy;
import com.microsoft.playwright.options.ServiceWorkerPolicy;
import com.microsoft.playwright.options.WaitUntilState;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Step 3: loads a page in headless Chromium. Playwright objects are not thread safe, so every render has a browser
 * of its own.
 */
@Component
public class PageRenderer {

	// Otherwise Playwright downloads every browser it supports on first use.
	private static final Playwright.CreateOptions NO_DOWNLOAD = new Playwright.CreateOptions()
			.setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1"));

	private static final Set<String> UNREAD_RESOURCES = Set.of("image", "font", "media");

	private static final Duration TIME_BETWEEN_READS = Duration.ofSeconds(1);

	private static final Logger log = LoggerFactory.getLogger(PageRenderer.class);

	private final Duration timeout;
	private final PublicOnlyProxy proxy;

	public PageRenderer(WorkerSettings settings, PublicOnlyProxy proxy) {
		this.timeout = settings.browserTimeout();
		this.proxy = proxy;
	}

	@PostConstruct
	void requireBrowser() {
		try (Playwright playwright = Playwright.create(NO_DOWNLOAD)) {
			launch(playwright).close();
		}
		catch (PlaywrightException e) {
			throw new IllegalStateException("Chromium does not start. The README says how to install it.", e);
		}
	}

	/** Stops waiting for the page early once {@code reader} finds the same text in it twice in a row. */
	public FetchResult render(URI url, Function<FetchResult.Page, Optional<String>> reader) {
		try (Playwright playwright = Playwright.create(NO_DOWNLOAD); Browser browser = launch(playwright)) {
			return render(url, reader, browser);
		}
		catch (PlaywrightException e) {
			throw new TransientFailureException("Rendering " + url + " failed: " + e.getMessage(), null);
		}
	}

	private Browser launch(Playwright playwright) {
		return playwright.chromium().launch(new BrowserType.LaunchOptions()
				.setTimeout(timeout.toMillis())
				// Chromium skips the proxy for loopback addresses unless told not to.
				.setProxy(new Proxy("http://127.0.0.1:" + proxy.address().getPort()).setBypass("<-loopback>"))
				.setArgs(List.of("--force-webrtc-ip-handling-policy=disable_non_proxied_udp")));
	}

	private FetchResult render(URI url, Function<FetchResult.Page, Optional<String>> reader, Browser browser) {
		long deadline = System.nanoTime() + timeout.toNanos();
		Page page = browser.newPage(new Browser.NewPageOptions()
				.setAcceptDownloads(false)
				.setServiceWorkers(ServiceWorkerPolicy.BLOCK));
		page.route("**/*", route -> {
			if (UNREAD_RESOURCES.contains(route.request().resourceType())) {
				route.abort();
			}
			else {
				route.resume();
			}
		});
		MainDocument document = new MainDocument(page);
		try {
			page.navigate(url.toString(), new Page.NavigateOptions()
					.setWaitUntil(WaitUntilState.DOMCONTENTLOADED)
					.setTimeout(millisUntil(deadline)));
		}
		catch (PlaywrightException e) {
			if (document.failedOnBlockedHost()) {
				return new FetchResult.Blocked();
			}
			if (e.getMessage().contains("Download is starting")) {
				return new FetchResult.Refused();
			}
			throw e;
		}
		waitUntilReadable(page, url, reader, deadline);
		return document.result(url, html(page, deadline));
	}

	private static void waitUntilReadable(Page page, URI url, Function<FetchResult.Page, Optional<String>> reader,
			long deadline) {
		long quietDeadline = deadline - (deadline - System.nanoTime()) / 2;
		Optional<String> previous = Optional.empty();
		while (System.nanoTime() < quietDeadline) {
			try {
				page.waitForLoadState(LoadState.NETWORKIDLE, new Page.WaitForLoadStateOptions()
						.setTimeout(Math.min(TIME_BETWEEN_READS.toMillis(), millisUntil(quietDeadline))));
				return;
			}
			catch (TimeoutError e) {
				Optional<String> text = reader.apply(new FetchResult.Page(html(page, deadline), finalUrl(page, url)));
				if (text.isPresent() && text.equals(previous)) {
					return;
				}
				previous = text;
			}
		}
		log.debug("{} never went quiet, reading it as it is", url);
	}

	/** Unlike page.content(), this gives up on a page whose script never ends. */
	private static String html(Page page, long deadline) {
		return (String) page.waitForFunction("() => document.documentElement.outerHTML", null,
				new Page.WaitForFunctionOptions().setTimeout(millisUntil(deadline))).jsonValue();
	}

	private static URI finalUrl(Page page, URI url) {
		return PageFetcher.httpUri(page.url()).orElse(url);
	}

	/** At least 1, because Playwright takes 0 as no limit. */
	private static double millisUntil(long deadline) {
		return Math.max(1, Duration.ofNanos(deadline - System.nanoTime()).toMillis());
	}

	/** How the latest navigation of the page ended. A script may have moved it on from the first URL. */
	private final class MainDocument {

		private final Page page;
		private Response answer;
		private Request failed;

		private MainDocument(Page page) {
			this.page = page;
			page.onResponse(response -> {
				if (isMine(response.request())) {
					answer = response;
					failed = null;
				}
			});
			page.onRequestFailed(request -> {
				// Aborted means replaced by another navigation, so the page is still the previous one.
				if (isMine(request) && !"net::ERR_ABORTED".equals(request.failure())) {
					failed = request;
				}
			});
		}

		private boolean isMine(Request request) {
			return request.isNavigationRequest() && request.frame() == page.mainFrame();
		}

		private boolean failedOnBlockedHost() {
			return failed != null
					&& PageFetcher.httpUri(failed.url()).map(URI::getHost).filter(proxy::blocks).isPresent();
		}

		private FetchResult result(URI url, String html) {
			if (failedOnBlockedHost()) {
				return new FetchResult.Blocked();
			}
			if (failed != null) {
				throw new TransientFailureException(failed.url() + " failed: " + failed.failure(), null);
			}
			PageFetcher.throwIfTemporary(url, answer.status(), answer.headers().get("retry-after"));
			if (answer.status() == 404 || answer.status() == 410) {
				return new FetchResult.Gone();
			}
			return new FetchResult.Page(html, finalUrl(page, url));
		}
	}
}
