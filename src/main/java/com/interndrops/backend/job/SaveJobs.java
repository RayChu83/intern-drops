package com.interndrops.backend.job;

import java.util.List;
import java.util.concurrent.TimeUnit;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class SaveJobs {

	private final List<JobSource> jobSources;
	private final JobRepository jobRepository;
	private final JobQueue jobQueue;
	private boolean areasRefreshed;

	public SaveJobs(List<JobSource> jobSources, JobRepository jobRepository, JobQueue jobQueue) {
		this.jobSources = jobSources;
		this.jobRepository = jobRepository;
		this.jobQueue = jobQueue;
	}

	@Scheduled(fixedDelay = 15, timeUnit = TimeUnit.MINUTES)
	public void run() {
		if (!areasRefreshed) {
			System.out.println("Updated areas for " + jobRepository.refreshAreas() + " jobs");
			areasRefreshed = true;
		}
		RuntimeException failure = null;
		for (JobSource source : jobSources) {
			try {
				source.fetch(jobs -> System.out.println("Saved " + jobRepository.saveNew(source.name(), jobs) + " new jobs"));
			} catch (RuntimeException e) {
				if (failure == null) {
					failure = e;
				} else {
					failure.addSuppressed(e);
				}
			}
		}
		queueJobs();
		// Thrown last, so that one broken source does not hold back jobs from the others.
		if (failure != null) {
			throw failure;
		}
	}

	@Scheduled(fixedDelay = 24, timeUnit = TimeUnit.HOURS)
	public void evictOldJobs() {
		System.out.println("Evicted " + jobRepository.evictOld() + " jobs");
	}

	private void queueJobs() {
		List<Long> ids = jobRepository.findUnqueuedIds();
		for (long id : ids) {
			jobQueue.send(id);
			jobRepository.markQueued(id);
		}
		System.out.println("Queued " + ids.size() + " jobs");
	}
}
