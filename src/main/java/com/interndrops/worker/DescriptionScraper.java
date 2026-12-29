package com.interndrops.worker;

import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.jsoup.Jsoup;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.json.JsonReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class DescriptionScraper {

	private static final Pattern GREENHOUSE_PATH = Pattern.compile("/([^/]+)/jobs/(\\d+)/?");

	private static final Pattern LEVER_APPLY = Pattern.compile("^([^?#]+?)/apply/?(?=$|[?#])");

	private final PageFetcher pageFetcher;
	private final JsonMapper jsonMapper;

	public DescriptionScraper(PageFetcher pageFetcher, JsonMapper jsonMapper) {
		this.pageFetcher = pageFetcher;
		this.jsonMapper = jsonMapper;
	}

	public Optional<String> scrape(String url) {
		URI uri = PageFetcher.httpUri(url).orElse(null);
		if (uri != null && uri.getHost().endsWith(".greenhouse.io")) {
			Matcher path = GREENHOUSE_PATH.matcher(uri.getPath());
			if (path.matches()) {
				return scrapeGreenhouse(path.group(1), path.group(2));
			}
		}
		if (uri != null && uri.getHost().equals("jobs.lever.co")) {
			url = LEVER_APPLY.matcher(url).replaceFirst("$1");
		}
		return download(url).flatMap(this::fromJsonLd);
	}

	private Optional<String> download(String url) {
		return PageFetcher.httpUri(url)
				.map(pageFetcher::fetch)
				.flatMap(result -> result instanceof FetchResult.Page page ? Optional.of(page.body()) : Optional.empty());
	}

	private Optional<String> scrapeGreenhouse(String board, String id) {
		return download("https://boards-api.greenhouse.io/v1/boards/" + board + "/jobs/" + id)
				.map(json -> jsonMapper.readTree(json).path("content").asString(""))
				.flatMap(DescriptionScraper::toText);
	}

	private Optional<String> fromJsonLd(String html) {
		List<String> descriptions = Jsoup.parse(html).select("script[type=application/ld+json]").stream()
				.map(script -> parse(script.data()))
				.flatMap(Optional::stream)
				.flatMap(this::descriptions)
				.distinct()
				.toList();
		// Several different postings mean a careers page, such as the redirect of a closed job.
		return descriptions.size() == 1 ? Optional.of(descriptions.getFirst()) : Optional.empty();
	}

	private Optional<JsonNode> parse(String json) {
		try {
			return Optional.of(jsonMapper.reader().with(JsonReadFeature.ALLOW_UNESCAPED_CONTROL_CHARS).readTree(json));
		}
		catch (JacksonException e) {
			return Optional.empty();
		}
	}

	private Stream<String> descriptions(JsonNode node) {
		Stream<String> own = isJobPosting(node.path("@type"))
				? toText(node.path("description").asString("")).stream()
				: Stream.empty();
		return Stream.concat(own, node.valueStream().flatMap(this::descriptions));
	}

	private static boolean isJobPosting(JsonNode type) {
		if (type.isArray()) {
			return type.valueStream().anyMatch(DescriptionScraper::isJobPosting);
		}
		return "JobPosting".equals(type.asString(""));
	}

	private static Optional<String> toText(String source) {
		return Optional.of(HtmlText.of(source)).filter(text -> !text.isEmpty());
	}
}
