package com.interndrops.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class DescriptionScraperTest {

	private final PageFetcher fetcher = mock(PageFetcher.class);
	private final DescriptionScraper scraper = new DescriptionScraper(fetcher, JsonMapper.builder().build());

	@ParameterizedTest
	@ValueSource(strings = { "https://boards.greenhouse.io/acme/jobs/42",
			"https://job-boards.greenhouse.io/acme/jobs/42?t=1" })
	void readsGreenhouseThroughItsApi(String url) {
		page("https://boards-api.greenhouse.io/v1/boards/acme/jobs/42",
				"{\"content\":\"&lt;h2&gt;Role&lt;/h2&gt;&lt;p&gt;Build R&amp;amp;D&amp;nbsp;tools&lt;/p&gt;\"}");

		assertThat(scraper.scrape(url)).contains("Role\n\nBuild R&D tools");
	}

	@ParameterizedTest
	@ValueSource(strings = { "https://jobs.lever.co/acme/abc/apply", "https://jobs.lever.co/acme/abc/apply/",
			"https://jobs.lever.co/acme/abc" })
	void readsTheLeverPostingRatherThanItsApplyForm(String url) {
		page("https://jobs.lever.co/acme/abc", jsonLd("""
				{"@type":"JobPosting","description":"<div>First</div><ul><li>One</li><li>Two<br>Three</li></ul>"}"""));

		assertThat(scraper.scrape(url)).contains("First\n\nOne\n\nTwo\nThree");
	}

	@Test
	void findsAPostingNestedInAGraphAfterABrokenScript() {
		page("https://example.com/job", jsonLd("{not json") + jsonLd("""
				{"@graph":[{"@type":"Organization","description":"About us"},
				{"@type":["Thing","JobPosting"],"description":"Line one
				continues"}]}"""));

		assertThat(scraper.scrape("https://example.com/job")).contains("Line one\ncontinues");
	}

	@Test
	void decodesADescriptionWhoseHtmlIsEscaped() {
		page("https://example.com/job", jsonLd("""
				{"@type":"JobPosting","description":"&lt;p&gt;Build R&amp;amp;D tools&lt;/p&gt;&lt;p&gt;Ship&lt;/p&gt;"}"""));

		assertThat(scraper.scrape("https://example.com/job")).contains("Build R&D tools\n\nShip");
	}

	@Test
	void refusesACareersPageListingSeveralJobs() {
		page("https://example.com/job", jsonLd("{\"@type\":\"JobPosting\",\"description\":\"One\"}")
				+ jsonLd("{\"@type\":\"JobPosting\",\"description\":\"Two\"}"));

		assertThat(scraper.scrape("https://example.com/job")).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = { "<p>No structured data</p>",
			"<script type=\"application/ld+json\">{\"@type\":\"JobPosting\",\"description\":\"<p> </p>\"}</script>",
			"<script type=\"application/ld+json\">{\"@type\":\"Organization\",\"description\":\"x\"}</script>" })
	void isEmptyWithoutAJobDescription(String html) {
		page("https://example.com/job", html);

		assertThat(scraper.scrape("https://example.com/job")).isEmpty();
	}

	private void page(String url, String body) {
		when(fetcher.fetch(URI.create(url))).thenReturn(new FetchResult.Page(body, URI.create(url)));
	}

	private static String jsonLd(String json) {
		return "<script type=\"application/ld+json\">" + json + "</script>";
	}
}
