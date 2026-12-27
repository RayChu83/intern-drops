package com.interndrops.backend.job;

import java.util.concurrent.TimeUnit;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class SaveJobs {

	private final JobSource jobSource;
	private final JobRepository jobRepository;

	public SaveJobs(JobSource jobSource, JobRepository jobRepository) {
		this.jobSource = jobSource;
		this.jobRepository = jobRepository;
	}

	@Scheduled(fixedDelay = 15, timeUnit = TimeUnit.MINUTES)
	public void run() {
		jobSource.fetch(jobs -> System.out.println("Saved " + jobRepository.saveNew(jobs) + " new jobs"));
	}
}
