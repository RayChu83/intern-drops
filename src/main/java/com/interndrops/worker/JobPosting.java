package com.interndrops.worker;

import java.util.List;

public record JobPosting(
		long id,
		String applyUrl,
		String company,
		String title,
		List<String> locations,
		List<String> terms,
		boolean enriched) {
}
