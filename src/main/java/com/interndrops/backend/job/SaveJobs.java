package com.interndrops.backend.job;

import java.util.List;
import java.util.concurrent.TimeUnit;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class SaveJobs {

	private final JobSource jobSource;
	private final JobRepository jobRepository;
	private final JobQueue jobQueue;

	public SaveJobs(JobSource jobSource, JobRepository jobRepository, JobQueue jobQueue) {
		this.jobSource = jobSource;
		this.jobRepository = jobRepository;
		this.jobQueue = jobQueue;
	}

	@Scheduled(fixedDelay = 15, timeUnit = TimeUnit.MINUTES)
	public void run() {
		System.out.println("Filled areas for " + jobRepository.fillAreas() + " jobs");
		jobSource.fetch(jobs -> System.out.println("Saved " + jobRepository.saveNew(jobSource.name(), jobs) + " new jobs"));
		queueJobs();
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
