package com.interndrops.worker;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("worker")
public record WorkerSettings(
		int concurrency,
		Duration requestTimeout,
		Duration visibilityTimeout,
		Duration backoffBase,
		Duration backoffMax) {

	// One message makes at most: the apply page, three board lists and the matched posting.
	private static final int MAX_REQUESTS_PER_MESSAGE = 5;

	public WorkerSettings {
		if (concurrency < 1) {
			throw new IllegalArgumentException("worker.concurrency must be at least 1");
		}
		if (visibilityTimeout.compareTo(requestTimeout.multipliedBy(MAX_REQUESTS_PER_MESSAGE)) <= 0) {
			throw new IllegalArgumentException("worker.visibility-timeout must be greater than "
					+ MAX_REQUESTS_PER_MESSAGE + " x worker.request-timeout");
		}
		// SQS caps a message's visibility at 12 hours, counted from when it was received.
		if (backoffMax.compareTo(Duration.ofHours(11)) > 0 || backoffMax.compareTo(backoffBase) < 0) {
			throw new IllegalArgumentException("worker.backoff-max must be between worker.backoff-base and 11h");
		}
	}
}
