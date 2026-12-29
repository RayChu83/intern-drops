package com.interndrops.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

class CompanyBoardSearchTest {

	private static final String GREENHOUSE = "https://boards-api.greenhouse.io/v1/boards/acmeco/jobs";
	private static final String LEVER = "https://api.lever.co/v0/postings/acmeco?mode=json";
	private static final String ASHBY = "https://api.ashbyhq.com/posting-api/job-board/acmeco";

	private final PageFetcher fetcher = mock(PageFetcher.class);
	private final CompanyBoardSearch search = new CompanyBoardSearch(fetcher, JsonMapper.builder().build());

	@BeforeEach
	void unknownBoardsByDefault() {
		when(fetcher.fetch(anyString())).thenReturn(Optional.empty());
	}

	@Test
	void findsTheOnePostingWithTheSameTitleAndCity() {
		page(GREENHOUSE, """
				{"jobs":[
				{"id":1,"title":"Software Engineering Internship (Summer 2027)","location":{"name":"New York, NY"},
				 "absolute_url":"https://acme.example/careers/1"},
				{"id":2,"title":"Software Engineering Intern","location":{"name":"London"}},
				{"id":3,"title":"Senior Software Engineering Intern","location":{"name":"New York"}}]}""");

		assertThat(search.findPostingUrl(job("Software Engineering Intern", "NYC")))
				.contains("https://boards.greenhouse.io/acmeco/jobs/1");
	}

	@Test
	void matchesASecondaryLocationOnLever() {
		page(LEVER, """
				[{"text":"Data Co-op","categories":{"location":"Boston","allLocations":["Boston","San Francisco"]},
				"hostedUrl":"https://jobs.lever.co/acmeco/x"}]""");

		assertThat(search.findPostingUrl(job("Data Coop", "SF")))
				.contains("https://jobs.lever.co/acmeco/x");
	}

	@Test
	void matchesRemoteOnAshby() {
		page(ASHBY, """
				{"jobs":[{"title":"ML Intern","location":"Austin","secondaryLocations":[{"location":"Remote - US"}],
				"jobUrl":"https://jobs.ashbyhq.com/acmeco/y"}]}""");

		assertThat(search.findPostingUrl(job("ML Intern", "Remote in USA")))
				.contains("https://jobs.ashbyhq.com/acmeco/y");
	}

	@Test
	void refusesToChooseBetweenTwoMatches() {
		page(GREENHOUSE, "{\"jobs\":[{\"id\":1,\"title\":\"ML Intern\",\"location\":{\"name\":\"Austin\"}}]}");
		page(ASHBY, "{\"jobs\":[{\"title\":\"ML Intern\",\"location\":\"Austin\",\"jobUrl\":\"https://a.example\"}]}");

		assertThat(search.findPostingUrl(job("ML Intern", "Austin, TX"))).isEmpty();
	}

	@Test
	void rejectsTheWrongCityOrNoCity() {
		page(GREENHOUSE, "{\"jobs\":[{\"id\":1,\"title\":\"ML Intern\",\"location\":{\"name\":\"Austin\"}}]}");

		assertThat(search.findPostingUrl(job("ML Intern", "Seattle, WA"))).isEmpty();
		assertThat(search.findPostingUrl(job("ML Intern", ""))).isEmpty();
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = {
			"LA               | Los Angeles, CA                      | true",
			"LA               | Atlanta, GA                          | false",
			"South SF         | South San Francisco, CA              | true",
			"New York, NY     | NYC                                  | true",
			"NYC              | Rochester, New York                  | false",
			"SF               | Austin, Texas; San Francisco, CA     | true",
			"Remote in USA    | Remote, United States                | true",
			"Remote in Canada | Remote - US                          | false",
	})
	void comparesCitiesNotSubstrings(String jobLocation, String postingLocation, boolean same) {
		page(GREENHOUSE, "{\"jobs\":[{\"id\":1,\"title\":\"ML Intern\",\"location\":{\"name\":\"" + postingLocation + "\"}}]}");

		assertThat(search.findPostingUrl(job("ML Intern", jobLocation)).isPresent()).isEqualTo(same);
	}

	@ParameterizedTest
	@CsvSource({ "ML Intern, true", "ML Intern - Summer 2027, true", "ML Intern - Summer, true",
			"ML Intern - Winter 2027, false", "ML Intern - Summer 2026, false" })
	void rejectsAPostingForAnotherTerm(String postingTitle, boolean same) {
		page(GREENHOUSE, "{\"jobs\":[{\"id\":1,\"title\":\"" + postingTitle + "\",\"location\":{\"name\":\"Austin\"}}]}");

		assertThat(search.findPostingUrl(job("ML Intern", "Austin, TX")).isPresent()).isEqualTo(same);
	}

	@Test
	void searchesOnlyTheBoardTheApplyUrlNames() {
		search.findPostingUrl(job("https://jobs.lever.co/other-name/abc", "Acme Co", "ML Intern", "Austin"));

		verify(fetcher).fetch("https://api.lever.co/v0/postings/other-name?mode=json");
		verifyNoMoreInteractions(fetcher);
	}

	@Test
	void guessesFromTheCompanyNameForAnEmbeddedBoard() {
		search.findPostingUrl(job("https://boards.greenhouse.io/embed/job_app?token=1", "Acme, Co.", "ML Intern",
				"Austin"));

		verify(fetcher).fetch(GREENHOUSE);
		verify(fetcher).fetch(LEVER);
		verify(fetcher).fetch(ASHBY);
	}

	@Test
	void searchesNothingWhenTheCompanyNameGivesNoGuess() {
		assertThat(search.findPostingUrl(job("https://example.com", "???", "ML Intern", "Austin"))).isEmpty();

		verifyNoInteractions(fetcher);
	}

	private void page(String url, String body) {
		when(fetcher.fetch(url)).thenReturn(Optional.of(body));
	}

	private static JobPosting job(String title, String location) {
		return job("https://acme.example/job", "Acme Co", title, location);
	}

	private static JobPosting job(String applyUrl, String company, String title, String location) {
		return new JobPosting(1, applyUrl, company, title, List.of(location), List.of("Summer 2027"), false);
	}
}
