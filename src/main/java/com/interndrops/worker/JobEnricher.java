package com.interndrops.worker;

import java.util.Optional;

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
	public void enrich(long jobId, boolean lastAttempt) {
		// A missing row may mean the worker points at the wrong database, so keep the message.
		JobPosting job = repository.find(jobId)
				.orElseThrow(() -> new IllegalStateException("No job " + jobId));
		if (job.enriched()) {
			return;
		}
		Optional<String> description = scraper.scrape(job.applyUrl());
		if (repository.save(jobId, description.orElse(null))) {
			log.info("Job {} finished {}", jobId, description.isPresent() ? "with a description" : "without one");
		}
	}
}
