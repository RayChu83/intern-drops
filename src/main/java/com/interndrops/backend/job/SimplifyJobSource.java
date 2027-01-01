package com.interndrops.backend.job;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class SimplifyJobSource implements JobSource {

	private static final String SOURCE = "SimplifyJobs/Summer2027-Internships";
	private static final String URL =
			"https://raw.githubusercontent.com/" + SOURCE + "/dev/.github/scripts/listings.json";

	private static final int MAX_LOGGED_BAD_ENTRIES = 10;

	private static final Logger log = LoggerFactory.getLogger(SimplifyJobSource.class);

	private final RestClient restClient;
	private final JsonMapper jsonMapper;

	private String etag;

	public SimplifyJobSource(JsonMapper jsonMapper) {
		this.jsonMapper = jsonMapper;
		// Checks share one scheduler thread, so a request that hangs would stop all later checks.
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory();
		requestFactory.setReadTimeout(Duration.ofMinutes(1));
		this.restClient = RestClient.builder().requestFactory(requestFactory).build();
	}

	@Override
	public String name() {
		return SOURCE;
	}

	@Override
	public void fetch(Consumer<List<Job>> save) {
		ResponseEntity<String> response = restClient.get()
				.uri(URL)
				.headers(headers -> {
					if (etag != null) {
						headers.setIfNoneMatch(etag);
					}
				})
				.retrieve()
				.toEntity(String.class);
		log.info("{} answered {} with ETag {}", SOURCE, response.getStatusCode(), response.getHeaders().getETag());
		if (response.getStatusCode().isSameCodeAs(HttpStatus.NOT_MODIFIED)) {
			return;
		}
		save.accept(parse(response.getBody()));
		etag = response.getHeaders().getETag();
	}

	// Closed listings are kept so that jobs saved earlier can be closed and learn their degrees.
	List<Job> parse(String json) {
		JsonNode entries = jsonMapper.readTree(json);
		if (!entries.isArray()) {
			throw new IllegalStateException(SOURCE + " listings are not a JSON array");
		}
		List<Job> jobs = new ArrayList<>();
		int skipped = 0;
		for (JsonNode entry : entries) {
			try {
				jobs.add(toJob(toListing(entry)));
			}
			catch (RuntimeException e) {
				if (++skipped <= MAX_LOGGED_BAD_ENTRIES) {
					log.warn("Skipped a bad entry from {} with url {}, company_name {}, title {}: {}", SOURCE,
							entry.path("url"), entry.path("company_name"), entry.path("title"), e.getMessage());
				}
			}
		}
		if (skipped > 0) {
			log.warn("Skipped {} of {} entries from {}", skipped, entries.size(), SOURCE);
			// Every entry failing suggests a new format. Throwing keeps the ETag unsaved, so the next check retries.
			if (jobs.isEmpty()) {
				throw new IllegalStateException("Every entry from " + SOURCE + " is bad");
			}
		}
		return jobs;
	}

	private Listing toListing(JsonNode entry) {
		for (String field : List.of("url", "company_name", "title")) {
			JsonNode value = entry.path(field);
			require(value.isString() && !value.stringValue().isBlank(), field);
		}
		for (String field : List.of("locations", "terms")) {
			JsonNode value = entry.path(field);
			require(value.isArray() && value.valueStream().allMatch(JsonNode::isString), field);
		}
		require(entry.path("date_posted").isIntegralNumber(), "date_posted");
		return jsonMapper.treeToValue(entry, Listing.class);
	}

	private static void require(boolean valid, String field) {
		if (!valid) {
			throw new IllegalArgumentException("missing or invalid " + field);
		}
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
				toDegrees(listing.degrees()),
				Instant.ofEpochSecond(listing.datePosted()),
				listing.active() && listing.isVisible());
	}

	private static List<Degree> toDegrees(List<String> degrees) {
		if (degrees == null) {
			return List.of();
		}
		return degrees.stream()
				// "Incomplete" means the degree is not known, so it is not a requirement.
				.filter(degree -> degree != null && !degree.equals("Incomplete"))
				.map(SimplifyJobSource::toDegree)
				.distinct()
				.toList();
	}

	private static Degree toDegree(String degree) {
		return switch (degree) {
			case "Associate's" -> Degree.ASSOCIATES;
			case "Bachelor's" -> Degree.BACHELORS;
			case "Master's" -> Degree.MASTERS;
			case "MBA" -> Degree.MBA;
			case "PhD" -> Degree.PHD;
			default -> Degree.OTHER;
		};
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
			List<String> degrees,
			@JsonProperty("date_posted") long datePosted,
			boolean active,
			@JsonProperty("is_visible") boolean isVisible) {
	}
}