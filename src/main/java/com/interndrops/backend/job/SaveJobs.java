package com.interndrops.backend.job;

import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

@Component
public class SaveJobs implements CommandLineRunner {

	private final JobSource jobSource;
	private final JobRepository jobRepository;

	public SaveJobs(JobSource jobSource, JobRepository jobRepository) {
		this.jobSource = jobSource;
		this.jobRepository = jobRepository;
	}

	@Override
	public void run(String... args) {
		jobSource.fetch(jobs -> System.out.println("Saved " + jobRepository.saveNew(jobs) + " new jobs"));
	}
}
