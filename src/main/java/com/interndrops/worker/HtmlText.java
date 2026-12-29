package com.interndrops.worker;

import java.util.Set;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;
import org.jsoup.select.NodeTraversor;
import org.jsoup.select.NodeVisitor;

final class HtmlText {

	private static final Set<String> BLOCKS = Set.of(
			"p", "li", "div", "ul", "ol", "h1", "h2", "h3", "h4", "h5", "h6",
			"section", "article", "main", "table", "tr", "td", "th", "dt", "dd", "pre", "blockquote");

	private HtmlText() {
	}

	static String of(String source) {
		// Greenhouse and some company sites escape the whole description; others send plain text.
		String decoded = source.contains("<") ? source : Parser.unescapeEntities(source, false);
		String html = decoded.contains("<") ? decoded : decoded.replace("\n", "<br>");
		return of(Jsoup.parseBodyFragment(html).body());
	}

	static String of(Element root) {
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
		}, root);
		return text.toString()
				.replace('\u00a0', ' ')
				// Postgres TEXT rejects NUL, which would fail the same way on every retry.
				.replace("\0", "")
				.replaceAll(" *\n *", "\n")
				.replaceAll("\n{3,}", "\n\n")
				.strip();
	}
}
