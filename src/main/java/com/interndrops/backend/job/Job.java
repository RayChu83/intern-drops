package com.interndrops.backend.job;

import java.time.Instant;
import java.util.List;

public record Job(
		String applyUrl,
		String company,
		String title,
		Category category,
		List<String> locations,
		String sponsorship,
		List<String> terms,
		List<Degree> degrees,
		Instant postedAt,
		boolean open) {
}
