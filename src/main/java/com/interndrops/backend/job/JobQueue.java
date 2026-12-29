package com.interndrops.backend.job;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;

@Component
public class JobQueue implements AutoCloseable {

	private final SqsClient sqsClient;
	private final String url;

	public JobQueue(@Value("${jobs.queue.url}") String url, @Value("${jobs.queue.region}") String region) {
		this.sqsClient = SqsClient.builder().region(Region.of(region)).build();
		this.url = url;
	}

	public void send(long jobId) {
		sqsClient.sendMessage(request -> request.queueUrl(url).messageBody(Long.toString(jobId)));
	}

	@Override
	public void close() {
		sqsClient.close();
	}
}
