package com.interndrops.worker;

import java.net.URI;

/** What a URL answered. Failures worth retrying are thrown as {@link TransientFailureException} instead. */
public sealed interface FetchResult {

	record Page(String body, URI finalUrl) implements FetchResult {
	}

	/** 404 or 410. */
	record Gone() implements FetchResult {
	}

	/** Any other answer that a retry will not change, such as 403 or a blocked address. */
	record Refused() implements FetchResult {
	}
}
