package com.interndrops.worker;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class JobEnricher {

	private static final Logger log = LoggerFactory.getLogger(JobEnricher.class);

	private final EnrichmentRepository repository;
	private final DescriptionScraper scraper;

	public JobEnricher(EnrichmentRepository repository, DescriptionScraper scraper) {
		this.repository = repository;
		this.scraper = scraper;
	}

	/** Returning means the job is finished and its message can be deleted. Throwing means retry. */
	public void enrich(long jobId) {
		repository.requestEmbedding(jobId);
		// A missing row may mean the worker points at the wrong database, so keep the message.
		JobPosting job = repository.find(jobId)
				.orElseThrow(() -> new IllegalStateException("No job " + jobId));
		if (job.enriched()) {
			return;
		}
		try {
			Description description = scraper.scrape(job.applyUrl());
			if (repository.save(jobId, description)) {
				log.info("Job {} finished, description source: {}", jobId, description.source().dbValue());
			}
		}
		catch (RuntimeException | Error e) {
			markFailed(jobId, e);
			throw e;
		}
	}

	private void markFailed(long jobId, Throwable failure) {
		try {
			repository.markFailed(jobId);
		}
		catch (RuntimeException e) {
			failure.addSuppressed(e);
		}
	}
}
