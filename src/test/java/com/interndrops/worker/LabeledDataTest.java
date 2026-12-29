package com.interndrops.worker;

import static org.assertj.core.api.Assertions.assertThat;

import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LabeledDataTest {

	@ParameterizedTest
	@ValueSource(strings = { "jsonld", "microdata" })
	void readsOnlyThePostingAndNotTheCompany(String page) {
		assertThat(LabeledData.descriptions(SavedPages.document(page))).singleElement().asString()
				.startsWith("As a Software Engineer Intern on the Telemetry team")
				.contains("\nResponsibilities\n\nDesign, test and ship")
				.endsWith("ask good questions.");
	}

	@ParameterizedTest
	@ValueSource(strings = { "jsonld-several", "microdata-several" })
	void listsEveryDifferentPosting(String page) {
		assertThat(LabeledData.descriptions(SavedPages.document(page))).hasSize(2);
	}

	@Test
	void countsARepeatedPostingOnce() {
		String posting = jsonLd("{\"@type\":\"JobPosting\",\"description\":\"Same\"}");

		assertThat(LabeledData.descriptions(Jsoup.parse(posting + posting))).containsExactly("Same");
	}

	@Test
	void readsAListOfTypesAndRawLineBreaks() {
		assertThat(LabeledData.descriptions(Jsoup.parse(jsonLd("""
				{"@type":["Thing","JobPosting"],"description":"Line one
				continues"}""")))).containsExactly("Line one\ncontinues");
	}

	@Test
	void decodesADescriptionWhoseHtmlIsEscaped() {
		assertThat(LabeledData.descriptions(Jsoup.parse(jsonLd("""
				{"@type":"JobPosting","description":"&lt;p&gt;Build R&amp;amp;D tools&lt;/p&gt;&lt;p&gt;Ship&lt;/p&gt;"}"""))))
				.containsExactly("Build R&D tools\n\nShip");
	}

	@ParameterizedTest
	@ValueSource(strings = { "<p>No structured data</p>",
			"<script type=\"application/ld+json\">{not json</script>",
			"<script type=\"application/ld+json\">{\"@type\":\"JobPosting\",\"description\":\"<p> </p>\"}</script>",
			"<script type=\"application/ld+json\">{\"@type\":\"JobPosting\",\"title\":\"Intern\"}</script>",
			"<script type=\"application/ld+json\">{\"@type\":\"Organization\",\"description\":\"x\"}</script>",
			"<div itemscope itemtype=\"http://schema.org/JobPosting\"><b itemprop=\"title\">Intern</b></div>" })
	void isEmptyWithoutAJobDescription(String html) {
		assertThat(LabeledData.descriptions(Jsoup.parse(html))).isEmpty();
	}

	private static String jsonLd(String json) {
		return "<script type=\"application/ld+json\">" + json + "</script>";
	}
}
