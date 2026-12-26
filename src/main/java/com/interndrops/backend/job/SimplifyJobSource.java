package com.interndrops.backend.job;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Component
public class SimplifyJobSource implements JobSource {

	private static final String SOURCE = "SimplifyJobs/Summer2027-Internships";
	private static final String URL =
			"https://raw.githubusercontent.com/" + SOURCE + "/dev/.github/scripts/listings.json";

	private final RestClient restClient = RestClient.create();
	private final JsonMapper jsonMapper;

	public SimplifyJobSource(JsonMapper jsonMapper) {
		this.jsonMapper = jsonMapper;
	}

	@Override
	public List<Job> fetch() {
		String json = restClient.get().uri(URL).retrieve().body(String.class);
		List<Listing> listings = jsonMapper.readValue(json, new TypeReference<List<Listing>>() {
		});
		return listings.stream()
				.filter(listing -> listing.active() && listing.isVisible())
				.map(SimplifyJobSource::toJob)
				.toList();
	}

	private static Job toJob(Listing listing) {
		return new Job(
				listing.url(),
				listing.companyName(),
				listing.title(),
				toCategory(listing.category()),
				listing.locations(),
				"Other".equals(listing.sponsorship()) ? null : listing.sponsorship(),
				listing.terms(),
				Instant.ofEpochSecond(listing.datePosted()),
				SOURCE);
	}

	private static Category toCategory(String category) {
		return switch (category) {
			case "Software", "Software Engineering" -> Category.SOFTWARE;
			case "AI/ML/Data", "Data Science, AI & Machine Learning" -> Category.AI_ML_DATA;
			case "Hardware" -> Category.HARDWARE;
			case "Product", "Product Management" -> Category.PRODUCT;
			case "Quant" -> Category.QUANT;
			case null, default -> Category.OTHER;
		};
	}

	private record Listing(
			String url,
			@JsonProperty("company_name") String companyName,
			String title,
			String category,
			List<String> locations,
			String sponsorship,
			List<String> terms,
			@JsonProperty("date_posted") long datePosted,
			boolean active,
			@JsonProperty("is_visible") boolean isVisible) {
	}
}