package com.interndrops.worker;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import tools.jackson.core.JacksonException;
import tools.jackson.core.json.JsonReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Step 1: the schema.org JobPosting data a page publishes for search engines. */
final class LabeledData {

	private static final JsonMapper JSON = JsonMapper.builder()
			.enable(JsonReadFeature.ALLOW_UNESCAPED_CONTROL_CHARS)
			.build();

	private LabeledData() {
	}

	/** One entry per different posting: more than one means the page is a job list, not a job. */
	static List<String> descriptions(Document page) {
		List<String> jsonLd = distinctTexts(page.select("script[type=application/ld+json]").stream()
				.map(script -> parse(script.data()))
				.flatMap(Optional::stream)
				.flatMap(LabeledData::jsonLdDescriptions));
		return jsonLd.isEmpty()
				? distinctTexts(page.select("[itemtype~=(?i)schema\\.org/JobPosting/?$]").stream()
						.map(LabeledData::microdataDescription))
				: jsonLd;
	}

	private static List<String> distinctTexts(Stream<String> htmls) {
		return htmls.map(HtmlText::of).filter(text -> !text.isEmpty()).distinct().toList();
	}

	private static Optional<JsonNode> parse(String json) {
		try {
			return Optional.of(JSON.readTree(json));
		}
		catch (JacksonException e) {
			return Optional.empty();
		}
	}

	private static Stream<String> jsonLdDescriptions(JsonNode node) {
		Stream<String> own = isJobPosting(node.path("@type"))
				? Stream.of(node.path("description").asString(""))
				: Stream.empty();
		return Stream.concat(own, node.valueStream().flatMap(LabeledData::jsonLdDescriptions));
	}

	private static boolean isJobPosting(JsonNode type) {
		if (type.isArray()) {
			return type.valueStream().anyMatch(LabeledData::isJobPosting);
		}
		return "JobPosting".equals(type.asString(""));
	}

	private static String microdataDescription(Element posting) {
		return posting.select("[itemprop=description]").stream()
				// A nested item, such as the hiring organization, has a description of its own.
				.filter(property -> property.parent() != null && property.parent().closest("[itemscope]") == posting)
				.map(property -> property.hasAttr("content") ? property.attr("content") : property.html())
				.collect(Collectors.joining("<br><br>"));
	}
}
