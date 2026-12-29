package com.interndrops.worker;

import java.time.Duration;

public class TransientFailureException extends RuntimeException {

	private final Duration retryAfter;

	public TransientFailureException(String message, Duration retryAfter) {
		super(message);
		this.retryAfter = retryAfter;
	}

	public Duration retryAfter() {
		return retryAfter;
	}
}
