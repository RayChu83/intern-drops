package com.interndrops.worker;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Fallback: finds the same job on the company's public job board. Only an unambiguous match counts. */
@Component
public class CompanyBoardSearch {

	private static final Set<String> SEASONS = Set.of("spring", "summer", "fall", "winter");

	private static final Set<String> FILLER_WORDS = Set.of("the", "and", "of", "a", "for", "in", "at");

	private static final Map<String, String> CITY_NICKNAMES = Map.of(
			"nyc", "new york",
			"sf", "san francisco",
			"south sf", "south san francisco",
			"la", "los angeles");

	private final PageFetcher pageFetcher;
	private final JsonMapper jsonMapper;

	public CompanyBoardSearch(PageFetcher pageFetcher, JsonMapper jsonMapper) {
		this.pageFetcher = pageFetcher;
		this.jsonMapper = jsonMapper;
	}

	public Optional<String> findPostingUrl(JobPosting job) {
		Set<String> title = titleWords(job.title());
		Set<String> term = words(job.title() + " " + String.join(" ", job.terms()));
		List<String> matches = boardsToSearch(job)
				.flatMap(ref -> postings(ref).stream())
				.filter(posting -> !title.isEmpty() && titleWords(posting.title()).equals(title))
				.filter(posting -> !termsConflict(term, words(posting.title())))
				.filter(posting -> sharesLocation(job.locations(), posting.locations()))
				.map(Posting::url)
				.distinct()
				.toList();
		return matches.size() == 1 ? Optional.of(matches.getFirst()) : Optional.empty();
	}

	private Stream<BoardRef> boardsToSearch(JobPosting job) {
		Optional<BoardRef> named = PageFetcher.httpUri(job.applyUrl()).flatMap(CompanyBoardSearch::boardIn);
		if (named.isPresent()) {
			return named.stream();
		}
		String guess = job.company().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
		return guess.isEmpty() ? Stream.empty() : Arrays.stream(Board.values()).map(board -> new BoardRef(board, guess));
	}

	private static Optional<BoardRef> boardIn(URI uri) {
		String[] path = uri.getRawPath().split("/");
		if (path.length < 2 || path[1].isEmpty() || path[1].equals("embed")) {
			return Optional.empty();
		}
		return Arrays.stream(Board.values())
				.filter(board -> board.servesHost.test(uri.getHost().toLowerCase(Locale.ROOT)))
				.map(board -> new BoardRef(board, path[1]))
				.findFirst();
	}

	private List<Posting> postings(BoardRef ref) {
		return pageFetcher.fetch(ref.board().listUrl.formatted(ref.name()))
				.map(json -> ref.board().read(ref.name(), jsonMapper.readTree(json)))
				.orElse(List.of());
	}

	private static Set<String> titleWords(String title) {
		return words(title).stream()
				.filter(word -> !SEASONS.contains(word) && !isYear(word) && !FILLER_WORDS.contains(word))
				.collect(Collectors.toSet());
	}

	private static Set<String> words(String text) {
		return Arrays.stream(text.toLowerCase(Locale.ROOT).replace("co-op", "coop").split("[^a-z0-9+#]+"))
				.filter(word -> !word.isEmpty())
				.map(word -> switch (word) {
					case "internship" -> "intern";
					case "autumn" -> "fall";
					default -> word;
				})
				.collect(Collectors.toSet());
	}

	private static boolean isYear(String word) {
		return word.matches("20\\d\\d");
	}

	/** A season or year counts only when both sides name one. */
	private static boolean termsConflict(Set<String> job, Set<String> posting) {
		return conflict(job, posting, SEASONS::contains) || conflict(job, posting, CompanyBoardSearch::isYear);
	}

	private static boolean conflict(Set<String> job, Set<String> posting, Predicate<String> kind) {
		return job.stream().anyMatch(kind)
				&& posting.stream().anyMatch(kind)
				&& posting.stream().filter(kind).noneMatch(job::contains);
	}

	private static boolean sharesLocation(List<String> jobLocations, List<String> postingLocations) {
		return postingLocations.stream()
				.flatMap(location -> Arrays.stream(location.split("[;|/]")))
				.anyMatch(posting -> jobLocations.stream().anyMatch(job -> sameLocation(job, posting)));
	}

	private static boolean sameLocation(String job, String posting) {
		String jobPlace = plain(job);
		if (jobPlace.startsWith("remote")) {
			String country = jobPlace.replaceFirst("^remote( in)? ?", "");
			return containsWords(plain(posting), "remote") && containsWords(plain(posting), country);
		}
		// Only the city part: "Rochester, New York" is not New York City.
		String city = city(job);
		return !city.isEmpty() && containsWords(city(posting), city);
	}

	private static String city(String location) {
		String city = plain(location.split(",", 2)[0]);
		return CITY_NICKNAMES.getOrDefault(city, city);
	}

	private static String plain(String location) {
		return location.toLowerCase(Locale.ROOT)
				.replaceAll("[^\\p{L}\\p{N}]+", " ")
				.replaceAll("\\b(us|usa)\\b", "united states")
				.strip();
	}

	private static boolean containsWords(String text, String words) {
		return words.isEmpty() || (" " + text + " ").contains(" " + words + " ");
	}

	private record Posting(String title, List<String> locations, String url) {
	}

	private record BoardRef(Board board, String name) {
	}

	private enum Board {
		GREENHOUSE("https://boards-api.greenhouse.io/v1/boards/%s/jobs", host -> host.endsWith(".greenhouse.io")) {
			@Override
			List<Posting> read(String board, JsonNode root) {
				// absolute_url may point to the company's own site, so build the board URL instead.
				return root.path("jobs").valueStream()
						.map(job -> new Posting(
								job.path("title").asString(""),
								List.of(job.path("location").path("name").asString("")),
								"https://boards.greenhouse.io/" + board + "/jobs/" + job.path("id").asLong()))
						.toList();
			}
		},
		LEVER("https://api.lever.co/v0/postings/%s?mode=json", "jobs.lever.co"::equals) {
			@Override
			List<Posting> read(String board, JsonNode root) {
				return root.valueStream()
						.map(job -> {
							List<String> locations = new ArrayList<>();
							locations.add(job.path("categories").path("location").asString(""));
							job.path("categories").path("allLocations")
									.forEach(location -> locations.add(location.asString("")));
							return new Posting(job.path("text").asString(""), locations,
									job.path("hostedUrl").asString(""));
						})
						.toList();
			}
		},
		ASHBY("https://api.ashbyhq.com/posting-api/job-board/%s", "jobs.ashbyhq.com"::equals) {
			@Override
			List<Posting> read(String board, JsonNode root) {
				return root.path("jobs").valueStream()
						.map(job -> {
							List<String> locations = new ArrayList<>();
							locations.add(job.path("location").asString(""));
							job.path("secondaryLocations")
									.forEach(other -> locations.add(other.path("location").asString("")));
							return new Posting(job.path("title").asString(""), locations,
									job.path("jobUrl").asString(""));
						})
						.toList();
			}
		};

		private final String listUrl;
		private final Predicate<String> servesHost;

		Board(String listUrl, Predicate<String> servesHost) {
			this.listUrl = listUrl;
			this.servesHost = servesHost;
		}

		abstract List<Posting> read(String board, JsonNode root);
	}
}
