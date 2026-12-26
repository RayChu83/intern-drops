package com.interndrops.backend.job;

import java.util.List;

import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

@Component
public class PrintJobs implements CommandLineRunner {

	private final JobSource jobSource;

	public PrintJobs(JobSource jobSource) {
		this.jobSource = jobSource;
	}

	@Override
	public void run(String... args) {
		List<Job> jobs = jobSource.fetch();
		jobs.forEach(System.out::println);
		System.out.println("Fetched " + jobs.size() + " jobs");
	}
}
