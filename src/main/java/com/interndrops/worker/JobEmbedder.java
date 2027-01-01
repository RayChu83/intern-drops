package com.interndrops.worker;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Gives a vector to each job that came through the queue. Apart from the queue, so an outage uses up no retries. */
@Component
public class JobEmbedder {

	private static final Logger log = LoggerFactory.getLogger(JobEmbedder.class);

	private final EnrichmentRepository repository;
	private final Embedder embedder;

	public JobEmbedder(EnrichmentRepository repository, Embedder embedder) {
		this.repository = repository;
		this.embedder = embedder;
	}

	@Scheduled(fixedDelayString = "${worker.embedding.interval}")
	public void run() {
		List<EnrichmentRepository.JobText> waiting = repository.findWithoutEmbedding();
		int saved = 0;
		for (EnrichmentRepository.JobText job : waiting) {
			switch (embedder.embed(job.text())) {
				case Embedder.Embedded(float[] vector) -> {
					if (repository.saveEmbedding(job, vector, embedder.model())) {
						saved++;
					}
				}
				case Embedder.TextFailed(String reason) -> {
					if (repository.markEmbeddingFailed(job)) {
						log.error("Gave up on a vector for job {}: {}", job.id(), reason);
					}
					else {
						log.warn("Job {} got no vector: {}", job.id(), reason);
					}
				}
				case Embedder.Unavailable(String reason) -> {
					log.warn("No more vectors until the next run: {}", reason);
					return;
				}
			}
		}
		if (saved > 0) {
			log.info("Saved {} vectors", saved);
		}
	}
}
