package com.interndrops.worker;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("worker")
public record WorkerSettings(
		int concurrency,
		Duration requestTimeout,
		Duration browserTimeout,
		Duration visibilityTimeout,
		Duration backoffBase,
		Duration backoffMax) {

	public WorkerSettings {
		if (concurrency < 1) {
			throw new IllegalArgumentException("worker.concurrency must be at least 1");
		}
		// One message makes at most two requests (Greenhouse API, page), then a browser launch and a render.
		Duration longestJob = requestTimeout.plus(browserTimeout).multipliedBy(2);
		if (visibilityTimeout.compareTo(longestJob) <= 0) {
			throw new IllegalArgumentException("worker.visibility-timeout must be greater than "
					+ "2 x worker.request-timeout + 2 x worker.browser-timeout");
		}
		// SQS caps a message's visibility at 12 hours, counted from when it was received.
		if (backoffMax.compareTo(Duration.ofHours(11)) > 0 || backoffMax.compareTo(backoffBase) < 0) {
			throw new IllegalArgumentException("worker.backoff-max must be between worker.backoff-base and 11h");
		}
	}
}
