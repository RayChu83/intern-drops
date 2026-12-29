package com.interndrops.worker;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

class JobEnricherTest {

	private static final String APPLY = "https://example.com/apply";

	private final EnrichmentRepository repository = mock(EnrichmentRepository.class);
	private final DescriptionScraper scraper = mock(DescriptionScraper.class);
	private final JobEnricher enricher = new JobEnricher(repository, scraper);

	private final TransientFailureException busy = new TransientFailureException("429", null);

	@Test
	void savesTheDescriptionFromTheApplyUrl() {
		job(false);
		when(scraper.scrape(APPLY)).thenReturn(Optional.of("text"));

		enricher.enrich(1, false);

		verify(repository).save(1, "text");
	}

	@Test
	void keepsAMissingJobForTheDeadLetterQueue() {
		when(repository.find(1)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> enricher.enrich(1, true)).isInstanceOf(IllegalStateException.class);
		verifyNoInteractions(scraper);
	}

	@Test
	void doesNothingForAFinishedJob() {
		job(true);

		enricher.enrich(1, false);

		verifyNoInteractions(scraper);
		verify(repository, never()).save(anyLong(), any());
	}

	@Test
	void retriesATransientFailureBeforeTheLastAttempt() {
		job(false);
		when(scraper.scrape(APPLY)).thenThrow(busy);

		assertThatThrownBy(() -> enricher.enrich(1, false)).isSameAs(busy);
		verify(repository, never()).save(anyLong(), any());
	}

	@Test
	void keepsFailingTransientlyOnTheLastAttempt() {
		job(false);
		when(scraper.scrape(APPLY)).thenThrow(busy);

		assertThatThrownBy(() -> enricher.enrich(1, true)).isSameAs(busy);
		verify(repository, never()).save(anyLong(), any());
	}

	@Test
	void finishesWithoutADescriptionWhenNothingMatches() {
		job(false);

		enricher.enrich(1, false);

		verify(repository).save(1, null);
	}

	private JobPosting job(boolean enriched) {
		JobPosting job = new JobPosting(1, APPLY, "Acme", "Intern", List.of("Austin"), List.of(), enriched);
		when(repository.find(1)).thenReturn(Optional.of(job));
		when(scraper.scrape(any())).thenReturn(Optional.empty());
		return job;
	}
}
