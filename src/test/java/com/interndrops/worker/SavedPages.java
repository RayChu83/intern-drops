package com.interndrops.worker;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

final class SavedPages {

	private SavedPages() {
	}

	static String html(String name) {
		try (InputStream page = SavedPages.class.getResourceAsStream("/pages/" + name + ".html")) {
			return new String(page.readAllBytes(), StandardCharsets.UTF_8);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	static Document document(String name) {
		return Jsoup.parse(html(name));
	}
}
