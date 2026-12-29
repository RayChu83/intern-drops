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
	private final CompanyBoardSearch boardSearch;

	public JobEnricher(EnrichmentRepository repository, DescriptionScraper scraper, CompanyBoardSearch boardSearch) {
		this.repository = repository;
		this.scraper = scraper;
		this.boardSearch = boardSearch;
	}

	/** Returning means the job is finished and its message can be deleted. Throwing means retry. */
	public void enrich(long jobId, boolean lastAttempt) {
		// A missing row may mean the worker points at the wrong database, so keep the message.
		JobPosting job = repository.find(jobId)
				.orElseThrow(() -> new IllegalStateException("No job " + jobId));
		if (job.enriched()) {
			return;
		}
		Optional<String> description = Optional.empty();
		TransientFailureException directFailure = null;
		try {
			description = scraper.scrape(job.applyUrl());
		}
		catch (TransientFailureException e) {
			if (!lastAttempt) {
				throw e;
			}
			directFailure = e;
		}
		if (description.isEmpty()) {
			description = boardSearch.findPostingUrl(job).flatMap(scraper::scrape);
		}
		if (description.isEmpty() && directFailure != null) {
			throw directFailure;
		}
		if (repository.save(jobId, description.orElse(null))) {
			log.info("Job {} finished {}", jobId, description.isPresent() ? "with a description" : "without one");
		}
	}
}
