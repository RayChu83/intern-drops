package com.interndrops.worker;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

@Component
public class PageFetcher {

	private static final int MAX_BYTES = 20 * 1024 * 1024;

	private static final Logger log = LoggerFactory.getLogger(PageFetcher.class);

	private final RestClient restClient;

	public PageFetcher(WorkerSettings settings) {
		HttpClient httpClient = HttpClient.newBuilder()
				.followRedirects(HttpClient.Redirect.NORMAL)
				.connectTimeout(settings.requestTimeout())
				.build();
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
		requestFactory.setReadTimeout(settings.requestTimeout());
		this.restClient = RestClient.builder()
				.requestFactory(requestFactory)
				.defaultHeader(HttpHeaders.USER_AGENT, "Mozilla/5.0 (compatible; job-description-worker)")
				.build();
	}

	/** Empty means this URL will never work. A failure worth retrying is thrown. */
	public Optional<String> fetch(String url) {
		Optional<URI> uri = httpUri(url);
		if (uri.isEmpty()) {
			log.warn("Not a web URL: {}", url);
			return Optional.empty();
		}
		try {
			return restClient.get().uri(uri.get()).exchange((request, response) -> {
				int status = response.getStatusCode().value();
				if (status == 408 || status == 425 || status == 429 || status >= 500) {
					throw new TransientFailureException(url + " answered " + status,
							retryAfter(response.getHeaders()));
				}
				if (status < 200 || status >= 300) {
					log.warn("{} answered {}", url, status);
					return Optional.empty();
				}
				byte[] body = response.getBody().readNBytes(MAX_BYTES);
				return Optional.of(new String(body, charset(response.getHeaders())));
			});
		}
		catch (ResourceAccessException e) {
			throw new TransientFailureException(url + " failed: " + e.getMessage(), null);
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

	private static Duration retryAfter(HttpHeaders headers) {
		String value = headers.getFirst(HttpHeaders.RETRY_AFTER);
		return value != null && value.matches("\\d{1,9}") ? Duration.ofSeconds(Long.parseLong(value)) : null;
	}

	private static Charset charset(HttpHeaders headers) {
		try {
			MediaType type = headers.getContentType();
			if (type != null && type.getCharset() != null) {
				return type.getCharset();
			}
		}
		catch (IllegalArgumentException e) {
			log.debug("Unreadable Content-Type, assuming UTF-8", e);
		}
		return StandardCharsets.UTF_8;
	}
}
