package com.interndrops.worker;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityRequest;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueAttributesRequest;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import tools.jackson.databind.json.JsonMapper;

/** Consumes job ids. It only deletes or delays messages; SQS moves exhausted ones to the DLQ. */
@Component
public class QueueWorker implements SmartLifecycle {

	private static final Duration PAUSE_AFTER_FAILED_RECEIVE = Duration.ofSeconds(5);

	private static final Logger log = LoggerFactory.getLogger(QueueWorker.class);

	private final SqsClient sqsClient;
	private final JobEnricher enricher;
	private final WorkerSettings settings;
	private final JsonMapper jsonMapper;
	private final String queueUrl;

	private final List<Thread> threads = new ArrayList<>();
	private CountDownLatch stopping;

	public QueueWorker(SqsClient sqsClient, JobEnricher enricher, WorkerSettings settings, JsonMapper jsonMapper,
			@Value("${jobs.queue.url}") String queueUrl) {
		this.sqsClient = sqsClient;
		this.enricher = enricher;
		this.settings = settings;
		this.jsonMapper = jsonMapper;
		this.queueUrl = queueUrl;
	}

	@Override
	public void start() {
		int maxReceiveCount = maxReceiveCount();
		CountDownLatch stop = new CountDownLatch(1);
		stopping = stop;
		for (int i = 1; i <= settings.concurrency(); i++) {
			Thread thread = new Thread(() -> poll(stop, maxReceiveCount), "queue-worker-" + i);
			thread.setDaemon(false);
			thread.start();
			threads.add(thread);
		}
	}

	@Override
	public void stop() {
		if (stopping == null) {
			return;
		}
		stopping.countDown();
		try {
			for (Thread thread : threads) {
				thread.join();
			}
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		threads.clear();
	}

	@Override
	public boolean isRunning() {
		return !threads.isEmpty();
	}

	private int maxReceiveCount() {
		String policy = sqsClient.getQueueAttributes(GetQueueAttributesRequest.builder()
						.queueUrl(queueUrl)
						.attributeNames(QueueAttributeName.REDRIVE_POLICY)
						.build())
				.attributes()
				.get(QueueAttributeName.REDRIVE_POLICY);
		if (policy == null) {
			throw new IllegalStateException(queueUrl + " has no redrive policy: configure a dead-letter queue");
		}
		// AWS returns the number either bare or as a string.
		return Integer.parseInt(jsonMapper.readTree(policy).path("maxReceiveCount").asString());
	}

	private void poll(CountDownLatch stop, int maxReceiveCount) {
		ReceiveMessageRequest receive = ReceiveMessageRequest.builder()
				.queueUrl(queueUrl)
				.maxNumberOfMessages(1)
				.waitTimeSeconds(20)
				.visibilityTimeout(Math.toIntExact(settings.visibilityTimeout().toSeconds()))
				.messageSystemAttributeNames(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT)
				.build();
		while (stop.getCount() > 0) {
			try {
				sqsClient.receiveMessage(receive).messages().forEach(message -> process(message, maxReceiveCount));
			}
			catch (RuntimeException | Error e) {
				// Errors too: one oversized page must not silently end this thread.
				log.error("Polling failed, pausing", e);
				try {
					stop.await(PAUSE_AFTER_FAILED_RECEIVE.toMillis(), TimeUnit.MILLISECONDS);
				}
				catch (InterruptedException interrupted) {
					return;
				}
			}
		}
	}

	private void process(Message message, int maxReceiveCount) {
		int attempt = Integer.parseInt(
				message.attributes().get(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT));
		try {
			enricher.enrich(Long.parseLong(message.body()), attempt >= maxReceiveCount);
		}
		catch (RuntimeException e) {
			retryLater(message, attempt, e);
			return;
		}
		try {
			sqsClient.deleteMessage(DeleteMessageRequest.builder()
					.queueUrl(queueUrl)
					.receiptHandle(message.receiptHandle())
					.build());
		}
		catch (RuntimeException e) {
			log.warn("Could not delete message {}; its redelivery will find the job finished", message.body(), e);
		}
	}

	private void retryLater(Message message, int attempt, RuntimeException failure) {
		Duration retryAfter = failure instanceof TransientFailureException transientFailure
				? transientFailure.retryAfter()
				: null;
		Duration delay = backoff(settings.backoffBase(), settings.backoffMax(), attempt, retryAfter);
		log.warn("Message {} failed on attempt {}, hidden for {}", message.body(), attempt, delay, failure);
		try {
			sqsClient.changeMessageVisibility(ChangeMessageVisibilityRequest.builder()
					.queueUrl(queueUrl)
					.receiptHandle(message.receiptHandle())
					// SQS takes whole seconds; round up so Retry-After is never cut short.
					.visibilityTimeout(Math.toIntExact(Math.ceilDiv(delay.toMillis(), 1000)))
					.build());
		}
		catch (RuntimeException e) {
			log.warn("Could not delay message {}; it returns after the visibility timeout", message.body(), e);
		}
	}

	/** Exponential with jitter: between half the ceiling and the ceiling, honouring Retry-After up to max. */
	static Duration backoff(Duration base, Duration max, int attempt, Duration retryAfter) {
		Duration ceiling = base;
		for (int i = 1; i < attempt && ceiling.compareTo(max) < 0; i++) {
			ceiling = ceiling.multipliedBy(2);
		}
		long half = Math.min(ceiling.toMillis(), max.toMillis()) / 2;
		Duration delay = Duration.ofMillis(half + ThreadLocalRandom.current().nextLong(half + 1));
		if (retryAfter != null && retryAfter.compareTo(delay) > 0) {
			delay = retryAfter;
		}
		return delay.compareTo(max) > 0 ? max : delay;
	}
}
