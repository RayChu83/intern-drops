package com.interndrops.worker;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** Step 2: the visible text of a page, without its site navigation and forms. */
final class PageText {

	private static final String NOT_CONTENT = "script, style, noscript, template, svg, nav, header, footer, aside, "
			+ "[role=navigation], [role=contentinfo], [role=dialog]";

	private static final String FORM_CONTROLS = "select, option, button, input, textarea, label";

	private static final String PLACEHOLDER = "{{";

	private static final String CONDITIONAL = "[ng-if], [ng-show]";

	private static final int LONGEST_MESSAGE = 200;

	private PageText() {
	}

	static Optional<String> description(Document source) {
		Document page = source.clone();
		List<Element> personalForms = page.select("form:has(input[type=file], input[type=password], input[type=email])");
		page.select(NOT_CONTENT).remove();
		// Some ASP.NET sites wrap the whole page in one form.
		int half = page.body().text().length() / 2;
		personalForms.stream().filter(form -> form.text().length() <= half).forEach(Element::remove);
		page.select(FORM_CONTROLS).remove();
		return Stream.of(page.select("main, [role=main]"), page.select("article"), List.of(page.body()))
				.flatMap(List::stream)
				.map(PageText::renderedPart)
				.map(HtmlText::of)
				.filter(text -> MeaningfulText.isMeaningful(text) && MeaningfulText.readsLikeAJob(text))
				.findFirst();
	}

	/**
	 * An unrendered template holds every message the site can show, so only its largest finished part counts,
	 * without the short messages a script would decide whether to show. Long conditional blocks can be the job itself.
	 */
	private static Element renderedPart(Element element) {
		if (!element.text().contains(PLACEHOLDER)) {
			return element;
		}
		Element finished = element.select("div, section, article, td").stream()
				.filter(part -> !part.text().contains(PLACEHOLDER))
				.max(Comparator.comparingInt(part -> part.text().length()))
				.orElseGet(() -> new Element("div"))
				.clone();
		finished.select(CONDITIONAL).stream()
				.filter(block -> block != finished && block.text().length() < LONGEST_MESSAGE)
				.forEach(Element::remove);
		return finished;
	}
}
