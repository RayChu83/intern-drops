package com.interndrops.worker;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.Test;

class JobEnricherTest {

	private static final String APPLY = "https://example.com/apply";

	private final EnrichmentRepository repository = mock(EnrichmentRepository.class);
	private final DescriptionScraper scraper = mock(DescriptionScraper.class);
	private final JobEnricher enricher = new JobEnricher(repository, scraper);

	@Test
	void savesTheDescription() {
		job(false);
		Description description = new Description("text", DescriptionSource.LABELED);
		when(scraper.scrape(APPLY)).thenReturn(description);

		enricher.enrich(1);

		verify(repository).save(1, description);
	}

	@Test
	void finishesAJobWithoutADescription() {
		job(false);
		when(scraper.scrape(APPLY)).thenReturn(Description.NONE);

		enricher.enrich(1);

		verify(repository).save(1, Description.NONE);
	}

	@Test
	void keepsAMissingJobForTheDeadLetterQueue() {
		when(repository.find(1)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> enricher.enrich(1)).isInstanceOf(IllegalStateException.class);
		verifyNoInteractions(scraper);
	}

	@Test
	void doesNothingForAFinishedJob() {
		job(true);

		enricher.enrich(1);

		verifyNoInteractions(scraper);
		verify(repository, never()).save(anyLong(), any());
	}

	@Test
	void savesNothingAfterATemporaryFailure() {
		job(false);
		TransientFailureException busy = new TransientFailureException("429", null);
		when(scraper.scrape(APPLY)).thenThrow(busy);

		assertThatThrownBy(() -> enricher.enrich(1)).isSameAs(busy);
		verify(repository, never()).save(anyLong(), any());
		verify(repository).markFailed(1);
	}

	@Test
	void reportsTheOriginalFailureWhenItCannotBeRecorded() {
		job(false);
		TransientFailureException busy = new TransientFailureException("429", null);
		when(scraper.scrape(APPLY)).thenThrow(busy);
		doThrow(new IllegalStateException("database down")).when(repository).markFailed(1);

		assertThatThrownBy(() -> enricher.enrich(1)).isSameAs(busy);
	}

	private void job(boolean enriched) {
		when(repository.find(1)).thenReturn(Optional.of(new JobPosting(1, APPLY, enriched)));
	}
}
