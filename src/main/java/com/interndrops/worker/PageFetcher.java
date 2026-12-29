package com.interndrops.worker;

import java.io.IOException;
import java.io.InputStream;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

@Component
public class PageFetcher {

	private static final int MAX_BYTES = 20 * 1024 * 1024;

	private static final Logger log = LoggerFactory.getLogger(PageFetcher.class);

	private final HttpClient httpClient;
	private final ExecutorService downloads = Executors.newVirtualThreadPerTaskExecutor();
	private final Duration timeout;
	private final PublicOnlyProxy proxy;

	public PageFetcher(WorkerSettings settings, PublicOnlyProxy proxy) {
		this.timeout = settings.requestTimeout();
		this.proxy = proxy;
		this.httpClient = HttpClient.newBuilder()
				.proxy(ProxySelector.of(proxy.address()))
				.followRedirects(HttpClient.Redirect.NORMAL)
				.connectTimeout(timeout)
				.build();
	}

	public FetchResult fetch(URI url) {
		// HttpClient's own timeout stops at the headers; this one also covers a stalled body.
		Future<FetchResult> download = downloads.submit(() -> download(url));
		try {
			return download.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
		}
		catch (TimeoutException e) {
			throw new DownloadFailedException(url + " timed out");
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new TransientFailureException(url + " was interrupted", null);
		}
		catch (ExecutionException e) {
			if (e.getCause() instanceof TransientFailureException failure) {
				throw failure;
			}
			if (blockedByProxy(e.getCause())) {
				log.warn("{} leads to an internal address", url);
				return new FetchResult.Blocked();
			}
			// HttpClient cannot request some valid URLs, such as an https one with an IPv6 address.
			if (e.getCause() instanceof IllegalArgumentException) {
				log.warn("{} cannot be downloaded: {}", url, e.getCause().getMessage());
				return new FetchResult.Refused();
			}
			throw new TransientFailureException(url + " failed: " + e.getCause(), null);
		}
		finally {
			download.cancel(true);
		}
	}

	private FetchResult download(URI url) throws IOException, InterruptedException {
		HttpRequest request = HttpRequest.newBuilder(url)
				.header("User-Agent", "Mozilla/5.0 (compatible; job-description-worker)")
				.build();
		HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
		try (InputStream body = response.body()) {
			int status = response.statusCode();
			throwIfTemporary(url, status, response.headers().firstValue("Retry-After").orElse(null));
			if (status == 404 || status == 410) {
				return new FetchResult.Gone();
			}
			// Over plain http the proxy's own 403 looks like one from the site.
			if (status == 403 && proxy.blocks(response.uri().getHost())) {
				log.warn("{} leads to an internal address", url);
				return new FetchResult.Blocked();
			}
			if (status < 200 || status >= 300) {
				log.warn("{} answered {}", url, status);
				return new FetchResult.Refused();
			}
			return new FetchResult.Page(new String(body.readNBytes(MAX_BYTES), charset(response.headers())),
					response.uri());
		}
	}

	/** HttpClient reports a tunnel the proxy refused only as an exception message. */
	private static boolean blockedByProxy(Throwable failure) {
		return failure instanceof IOException && "Tunnel failed, got: 403".equals(failure.getMessage());
	}

	static void throwIfTemporary(URI url, int status, String retryAfter) {
		if (status >= 500 && retryAfter == null) {
			throw new DownloadFailedException(url + " answered " + status);
		}
		if (status == 408 || status == 425 || status == 429 || status >= 500) {
			Duration wait = retryAfter != null && retryAfter.matches("\\d{1,9}")
					? Duration.ofSeconds(Long.parseLong(retryAfter))
					: null;
			throw new TransientFailureException(url + " answered " + status, wait);
		}
	}

	static Optional<URI> httpUri(String url) {
		try {
			URI uri = URI.create(url);
			boolean web = "http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme());
			return web && uri.getHost() != null ? Optional.of(uri) : Optional.empty();
		}
		catch (IllegalArgumentException e) {
			return Optional.empty();
		}
	}

	private static Charset charset(HttpHeaders headers) {
		try {
			return headers.firstValue("Content-Type")
					.map(MediaType::parseMediaType)
					.map(MediaType::getCharset)
					.orElse(StandardCharsets.UTF_8);
		}
		catch (IllegalArgumentException e) {
			log.debug("Unreadable Content-Type, assuming UTF-8", e);
			return StandardCharsets.UTF_8;
		}
	}
}
