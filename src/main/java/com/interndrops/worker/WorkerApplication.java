package com.interndrops.worker;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class WorkerApplication {

	public static void main(String[] args) {
		new SpringApplicationBuilder(WorkerApplication.class)
				.web(WebApplicationType.NONE)
				.profiles("worker")
				.run(args);
	}

	@Bean
	SqsClient sqsClient(@Value("${jobs.queue.region}") String region) {
		return SqsClient.builder().region(Region.of(region)).build();
	}
}
