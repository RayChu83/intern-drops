package com.interndrops.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.net.URI;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class RipplingApiTest {

	private static final String ID = "7acccfe9-1876-46a5-b8d3-c83fd0451cbe";
	private static final URI JOB = URI.create("https://ats.rippling.com/acme/jobs/" + ID);
	private static final URI API = URI.create("https://api.rippling.com/platform/api/ats/v1/board/acme/jobs/" + ID);
	private static final String LONG_TEXT = "Build turbines. ".repeat(40).strip();

	private final PageFetcher fetcher = mock(PageFetcher.class);
	private final RipplingApi rippling = new RipplingApi(fetcher, JsonMapper.builder().build());

	@ParameterizedTest
	@ValueSource(strings = { "https://ats.rippling.com/acme/jobs/" + ID, "https://ATS.Rippling.com/acme/jobs/" + ID + "/",
			"https://ats.rippling.com/acme/jobs/" + ID + "?source=list" })
	void readsTheRoleWithoutTheCompanyBlurb(String url) {
		answer("{\"description\":{\"company\":\"<p>About us</p>\",\"role\":\"<p>" + LONG_TEXT + "</p>\"}}");

		assertThat(rippling.describe(URI.create(url)))
				.contains(new Description(LONG_TEXT, DescriptionSource.RIPPLING));
	}

	@ParameterizedTest
	@ValueSource(strings = { "{\"description\":{\"role\":\"<p>Too short</p>\"}}", "{\"description\":{}}", "{}", "<html>" })
	void leavesAnUnusableAnswerToTheNextStep(String body) {
		answer(body);

		assertThat(rippling.describe(JOB)).isEmpty();
	}

	@Test
	void leavesAJobTheApiDoesNotHaveToTheNextStep() {
		when(fetcher.fetch(API)).thenReturn(new FetchResult.Gone());

		assertThat(rippling.describe(JOB)).isEmpty();
	}

	@Test
	void settlesARefusalWithoutADescription() {
		when(fetcher.fetch(API)).thenReturn(new FetchResult.Refused());

		assertThat(rippling.describe(JOB)).contains(Description.NONE);
	}

	@Test
	void passesOnATemporaryFailure() {
		TransientFailureException busy = new TransientFailureException("429", null);
		when(fetcher.fetch(API)).thenThrow(busy);

		assertThatThrownBy(() -> rippling.describe(JOB)).isSameAs(busy);
	}

	@ParameterizedTest
	@ValueSource(strings = { "https://example.com/acme/jobs/" + ID, "https://notrippling.com/acme/jobs/" + ID,
			"https://rippling.com.example.com/acme/jobs/" + ID, "https://ats.rippling.com/acme/jobs",
			"https://www.rippling.com/careers/jobs/engineer" })
	void ignoresOtherUrls(String url) {
		assertThat(rippling.describe(URI.create(url))).isEmpty();
		verifyNoInteractions(fetcher);
	}

	private void answer(String body) {
		when(fetcher.fetch(API)).thenReturn(new FetchResult.Page(body, API));
	}
}
