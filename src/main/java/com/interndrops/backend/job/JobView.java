package com.interndrops.backend.job;

import java.time.Instant;
import java.util.List;

public record JobView(
		long id,
		String applyUrl,
		String company,
		String title,
		String category,
		List<String> locations,
		List<String> areas,
		List<String> degrees,
		List<String> terms,
		Instant postedAt) {
}
