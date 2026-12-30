package com.interndrops.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.net.URI;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class DescriptionScraperTest {

	private static final String JOB = "https://example.com/job";
	private static final String GREENHOUSE_JOB = "https://boards.greenhouse.io/acme/jobs/42";
	private static final String GREENHOUSE_API = "https://boards-api.greenhouse.io/v1/boards/acme/jobs/42";
	private static final TransientFailureException BUSY = new TransientFailureException("busy", null);

	private final PageFetcher fetcher = mock(PageFetcher.class);
	private final PageRenderer renderer = mock(PageRenderer.class);
	private final DescriptionScraper scraper = new DescriptionScraper(
			new GreenhouseApi(fetcher, JsonMapper.builder().build()),
			new RipplingApi(fetcher, JsonMapper.builder().build()), fetcher, renderer);

	@BeforeEach
	void nothingRendered() {
		when(renderer.render(any(), any())).thenReturn(new FetchResult.Refused());
	}

	@Test
	void triesThePageWhenRipplingDoesNotHaveTheJob() {
		String job = "https://ats.rippling.com/acme/jobs/7acccfe9-1876-46a5-b8d3-c83fd0451cbe";
		when(fetcher.fetch(URI.create(
				"https://api.rippling.com/platform/api/ats/v1/board/acme/jobs/7acccfe9-1876-46a5-b8d3-c83fd0451cbe")))
				.thenReturn(new FetchResult.Gone());
		downloaded(job, SavedPages.html("jsonld"));

		assertThat(scraper.scrape(job).source()).isEqualTo(DescriptionSource.LABELED);
	}

	@Test
	void stopsAfterTheGreenhouseApi() {
		downloaded(GREENHOUSE_API, "{\"content\":\"" + "Build turbines. ".repeat(40) + "\"}");

		assertThat(scraper.scrape(GREENHOUSE_JOB).source()).isEqualTo(DescriptionSource.GREENHOUSE);
		verify(fetcher, never()).fetch(URI.create(GREENHOUSE_JOB));
		verifyNoInteractions(renderer);
	}

	@Test
	void stopsWhenGreenhouseSaysTheJobIsGone() {
		when(fetcher.fetch(URI.create(GREENHOUSE_API))).thenReturn(new FetchResult.Gone());

		assertThat(scraper.scrape(GREENHOUSE_JOB)).isEqualTo(Description.NONE);
		verify(fetcher, never()).fetch(URI.create(GREENHOUSE_JOB));
		verifyNoInteractions(renderer);
	}

	@Test
	void readsTheGreenhousePageWhenTheApiHasNoDescription() {
		downloaded(GREENHOUSE_API, "{}");
		downloaded(GREENHOUSE_JOB, SavedPages.html("jsonld"));

		assertThat(scraper.scrape(GREENHOUSE_JOB).source()).isEqualTo(DescriptionSource.LABELED);
	}

	@Test
	void treatsTheRedirectOfAClosedGreenhouseJobAsGone() {
		downloaded(GREENHOUSE_API, "{}");
		when(fetcher.fetch(URI.create(GREENHOUSE_JOB))).thenReturn(new FetchResult.Page(
				SavedPages.html("page-text"), URI.create("https://job-boards.greenhouse.io/acme?error=true")));

		assertThat(scraper.scrape(GREENHOUSE_JOB)).isEqualTo(Description.NONE);
		verifyNoInteractions(renderer);
	}

	@ParameterizedTest
	@CsvSource({ "jsonld, LABELED", "microdata, LABELED", "page-text, PAGE_TEXT", "jsonld-invalid, PAGE_TEXT" })
	void doesNotStartTheBrowserAfterASuccess(String page, DescriptionSource source) {
		downloaded(JOB, SavedPages.html(page));

		Description description = scraper.scrape(JOB);

		assertThat(description.source()).isEqualTo(source);
		assertThat(description.text()).contains("Telemetry team");
		verifyNoInteractions(renderer);
	}

	@ParameterizedTest
	@ValueSource(strings = { "jsonld-several", "microdata-several" })
	void givesUpOnAPageOfSeveralJobs(String page) {
		downloaded(JOB, SavedPages.html(page));

		assertThat(scraper.scrape(JOB)).isEqualTo(Description.NONE);
		verifyNoInteractions(renderer);
	}

	@ParameterizedTest
	@ValueSource(strings = { "jsonld", "microdata", "page-text" })
	void rendersAPageThatNeedsJavaScript(String rendered) {
		downloaded(JOB, SavedPages.html("javascript"));
		rendered(SavedPages.html(rendered));

		Description description = scraper.scrape(JOB);

		assertThat(description.source()).isEqualTo(DescriptionSource.BROWSER);
		assertThat(description.text()).contains("Telemetry team");
	}

	@Test
	void rendersAPageThatRefusesDownloads() {
		when(fetcher.fetch(URI.create(JOB))).thenReturn(new FetchResult.Refused());
		rendered(SavedPages.html("page-text"));

		assertThat(scraper.scrape(JOB).source()).isEqualTo(DescriptionSource.BROWSER);
	}

	@Test
	void rendersAPageWhoseDownloadFails() {
		when(fetcher.fetch(URI.create(JOB))).thenThrow(new DownloadFailedException("503"));
		rendered(SavedPages.html("page-text"));

		assertThat(scraper.scrape(JOB).source()).isEqualTo(DescriptionSource.BROWSER);
	}

	@Test
	void doesNotStartTheBrowserForAnInternalAddress() {
		when(fetcher.fetch(URI.create(JOB))).thenReturn(new FetchResult.Blocked());

		assertThat(scraper.scrape(JOB)).isEqualTo(Description.NONE);
		verifyNoInteractions(renderer);
	}

	@ParameterizedTest
	@ValueSource(strings = { "javascript-empty", "jsonld-several", "not-found", "login", "application-form", "short" })
	void findsNothingWhenTheRenderedPageHasNoDescription(String rendered) {
		downloaded(JOB, SavedPages.html("javascript"));
		rendered(SavedPages.html(rendered));

		assertThat(scraper.scrape(JOB)).isEqualTo(Description.NONE);
	}

	@Test
	void doesNotStartTheBrowserForAPageThatIsGone() {
		when(fetcher.fetch(URI.create(JOB))).thenReturn(new FetchResult.Gone());

		assertThat(scraper.scrape(JOB)).isEqualTo(Description.NONE);
		verifyNoInteractions(renderer);
	}

	@Test
	void passesOnATemporaryDownloadFailure() {
		when(fetcher.fetch(URI.create(JOB))).thenThrow(BUSY);

		assertThatThrownBy(() -> scraper.scrape(JOB)).isSameAs(BUSY);
		verifyNoInteractions(renderer);
	}

	@Test
	void passesOnATemporaryBrowserFailure() {
		downloaded(JOB, SavedPages.html("javascript"));
		when(renderer.render(eq(URI.create(JOB)), any())).thenThrow(BUSY);

		assertThatThrownBy(() -> scraper.scrape(JOB)).isSameAs(BUSY);
	}

	@ParameterizedTest
	@ValueSource(strings = { "https://jobs.lever.co/acme/abc/apply", "https://jobs.lever.co/acme/abc/apply/",
			"https://jobs.lever.co/acme/abc" })
	void readsTheLeverPostingRatherThanItsApplyForm(String url) {
		downloaded("https://jobs.lever.co/acme/abc", SavedPages.html("jsonld"));

		assertThat(scraper.scrape(url).source()).isEqualTo(DescriptionSource.LABELED);
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "not a url", "ftp://example.com/x", "mailto:jobs@example.com", "/relative",
			"https:///nohost" })
	void findsNothingAtAnInvalidUrl(String url) {
		assertThat(scraper.scrape(url)).isEqualTo(Description.NONE);
		verifyNoInteractions(fetcher, renderer);
	}

	private void downloaded(String url, String body) {
		when(fetcher.fetch(URI.create(url))).thenReturn(new FetchResult.Page(body, URI.create(url)));
	}

	private void rendered(String html) {
		when(renderer.render(eq(URI.create(JOB)), any())).thenReturn(new FetchResult.Page(html, URI.create(JOB)));
	}
}
