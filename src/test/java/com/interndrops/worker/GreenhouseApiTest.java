package com.interndrops.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.net.URI;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class GreenhouseApiTest {

	private static final URI JOB = URI.create("https://boards.greenhouse.io/acme/jobs/42");
	private static final URI API = URI.create("https://boards-api.greenhouse.io/v1/boards/acme/jobs/42");
	private static final String LONG_TEXT = "Build turbines. ".repeat(40).strip();

	private final PageFetcher fetcher = mock(PageFetcher.class);
	private final GreenhouseApi greenhouse = new GreenhouseApi(fetcher, JsonMapper.builder().build());

	@ParameterizedTest
	@ValueSource(strings = { "https://boards.greenhouse.io/acme/jobs/42", "https://greenhouse.io/acme/jobs/42/",
			"https://job-boards.greenhouse.io/acme/jobs/42?t=1" })
	void readsTheDescription(String url) {
		answer("{\"content\":\"&lt;h2&gt;R&amp;amp;D&lt;/h2&gt;&lt;p&gt;" + LONG_TEXT + "&lt;/p&gt;\"}");

		assertThat(greenhouse.describe(URI.create(url)))
				.contains(new Description("R&D\n\n" + LONG_TEXT, DescriptionSource.GREENHOUSE));
	}

	@Test
	void settlesAJobThatIsGone() {
		when(fetcher.fetch(API)).thenReturn(new FetchResult.Gone());

		assertThat(greenhouse.describe(JOB)).contains(Description.NONE);
	}

	@ParameterizedTest
	@ValueSource(strings = { "{\"content\":\"&lt;p&gt;Too short&lt;/p&gt;\"}", "{\"content\":\"\"}", "{}", "<html>" })
	void leavesAnUnusableAnswerToTheNextStep(String body) {
		answer(body);

		assertThat(greenhouse.describe(JOB)).isEmpty();
	}

	@Test
	void leavesARefusalToTheNextStep() {
		when(fetcher.fetch(API)).thenReturn(new FetchResult.Refused());

		assertThat(greenhouse.describe(JOB)).isEmpty();
	}

	@Test
	void passesOnATemporaryFailure() {
		TransientFailureException busy = new TransientFailureException("429", null);
		when(fetcher.fetch(API)).thenThrow(busy);

		assertThatThrownBy(() -> greenhouse.describe(JOB)).isSameAs(busy);
	}

	@ParameterizedTest
	@ValueSource(strings = { "https://example.com/acme/jobs/42", "https://notgreenhouse.io/acme/jobs/42",
			"https://boards.greenhouse.io/acme", "https://greenhouse.io.example.com/acme/jobs/42" })
	void ignoresOtherUrls(String url) {
		assertThat(greenhouse.describe(URI.create(url))).isEmpty();
		verifyNoInteractions(fetcher);
	}

	@ParameterizedTest
	@CsvSource({ "https://job-boards.greenhouse.io/acme?error=true, true",
			"https://job-boards.greenhouse.io/acme?a=b&error=true, true",
			"https://job-boards.greenhouse.io/acme/jobs/42, false", "https://example.com/?error=true, false" })
	void recognisesTheRedirectOfAClosedJob(String url, boolean closed) {
		assertThat(GreenhouseApi.isClosedJob(URI.create(url))).isEqualTo(closed);
	}

	private void answer(String body) {
		when(fetcher.fetch(API)).thenReturn(new FetchResult.Page(body, API));
	}
}
