package com.interndrops.backend.job;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

public final class ApplyUrls {

	// Only names that never identify a posting: stripping one that does would merge different jobs.
	private static final Set<String> TRACKING_PARAMS = Set.of(
			"gclid", "fbclid", "msclkid", "gh_src", "lever-source", "lever-origin", "source");

	private ApplyUrls() {
	}

	public static String stripTracking(String url) {
		int hash = url.indexOf('#');
		String fragment = hash < 0 ? "" : url.substring(hash);
		String beforeFragment = hash < 0 ? url : url.substring(0, hash);
		int question = beforeFragment.indexOf('?');
		if (question < 0) {
			return url;
		}
		String query = Arrays.stream(beforeFragment.substring(question + 1).split("&"))
				.filter(param -> !isTracking(param))
				.collect(Collectors.joining("&"));
		return beforeFragment.substring(0, question) + (query.isEmpty() ? "" : "?" + query) + fragment;
	}

	private static boolean isTracking(String param) {
		String name = param.split("=", 2)[0].toLowerCase(Locale.ROOT);
		return name.startsWith("utm_") || TRACKING_PARAMS.contains(name);
	}
}
