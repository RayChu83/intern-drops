package com.interndrops.worker;

import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;
import org.jsoup.select.NodeTraversor;
import org.jsoup.select.NodeVisitor;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.json.JsonReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class DescriptionScraper {

	private static final Pattern GREENHOUSE_PATH = Pattern.compile("/([^/]+)/jobs/(\\d+)/?");

	private static final Pattern LEVER_APPLY = Pattern.compile("^([^?#]+?)/apply/?(?=$|[?#])");

	private static final Set<String> BLOCKS = Set.of(
			"p", "li", "div", "ul", "ol", "h1", "h2", "h3", "h4", "h5", "h6");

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
		return pageFetcher.fetch(url).flatMap(this::fromJsonLd);
	}

	private Optional<String> scrapeGreenhouse(String board, String id) {
		return pageFetcher.fetch("https://boards-api.greenhouse.io/v1/boards/" + board + "/jobs/" + id)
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
		// Greenhouse and some company sites escape the whole description; others send plain text.
		String decoded = source.contains("<") ? source : Parser.unescapeEntities(source, false);
		String html = decoded.contains("<") ? decoded : decoded.replace("\n", "<br>");
		StringBuilder text = new StringBuilder();
		NodeTraversor.traverse(new NodeVisitor() {
			@Override
			public void head(Node node, int depth) {
				if (node instanceof TextNode textNode) {
					text.append(textNode.text());
				}
				else if (node instanceof Element element && element.normalName().equals("br")) {
					text.append('\n');
				}
				else {
					breakLine(node);
				}
			}

			@Override
			public void tail(Node node, int depth) {
				breakLine(node);
			}

			private void breakLine(Node node) {
				if (node instanceof Element element && BLOCKS.contains(element.normalName())) {
					text.append('\n');
				}
			}
		}, Jsoup.parseBodyFragment(html).body());
		String plain = text.toString()
				.replace('\u00a0', ' ')
				// Postgres TEXT rejects NUL, which would fail the same way on every retry.
				.replace("\0", "")
				.replaceAll(" *\n *", "\n")
				.replaceAll("\n{3,}", "\n\n")
				.strip();
		return plain.isEmpty() ? Optional.empty() : Optional.of(plain);
	}
}
