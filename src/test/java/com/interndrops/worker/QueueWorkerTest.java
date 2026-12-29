package com.interndrops.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.stubbing.Answer;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityRequest;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueAttributesRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueAttributesResponse;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageResponse;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;
import tools.jackson.databind.json.JsonMapper;

class QueueWorkerTest {

	private final SqsClient sqs = mock(SqsClient.class);
	private final JobEnricher enricher = mock(JobEnricher.class);
	private final WorkerSettings settings = new WorkerSettings(1, Duration.ofSeconds(15), Duration.ofMinutes(3),
			Duration.ofMinutes(1), Duration.ofHours(1));
	private final QueueWorker worker = new QueueWorker(sqs, enricher, settings, JsonMapper.builder().build(), "queue");

	@AfterEach
	void stop() {
		worker.stop();
	}

	@Test
	void deletesOnlyAfterTheJobIsFinished() {
		start("7", 1);

		verify(sqs, timeout(2000)).deleteMessage(any(DeleteMessageRequest.class));
		InOrder order = inOrder(enricher, sqs);
		order.verify(enricher).enrich(7, false);
		order.verify(sqs).deleteMessage(DeleteMessageRequest.builder().queueUrl("queue").receiptHandle("r").build());
	}

	@Test
	void takesOneMessageAndHidesItForTheVisibilityTimeout() {
		start("7", 1);

		verify(sqs, timeout(2000).atLeastOnce()).receiveMessage(ReceiveMessageRequest.builder()
				.queueUrl("queue")
				.maxNumberOfMessages(1)
				.waitTimeSeconds(20)
				.visibilityTimeout(180)
				.messageSystemAttributeNames(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT)
				.build());
	}

	@ParameterizedTest
	@ValueSource(strings = { "{\"maxReceiveCount\":3}", "{\"maxReceiveCount\":\"3\"}" })
	void marksTheLastAttemptFromTheRedrivePolicy(String policy) {
		start(policy, "7", 3);

		verify(enricher, timeout(2000)).enrich(7, true);
	}

	@Test
	void delaysAFailedMessageWithoutDeletingOrResending() {
		doThrow(new RuntimeException("database down")).when(enricher).enrich(7, false);

		start("7", 2);

		assertThat(delaySeconds()).isBetween(60, 120);
		verify(sqs, never()).deleteMessage(any(DeleteMessageRequest.class));
		verify(sqs, never()).sendMessage(any(SendMessageRequest.class));
	}

	@Test
	void waitsAtLeastAsLongAsRetryAfter() {
		doThrow(new TransientFailureException("429", Duration.ofMinutes(10))).when(enricher).enrich(7, false);

		start("7", 1);

		assertThat(delaySeconds()).isEqualTo(600);
	}

	@Test
	void delaysAMessageThatIsNotAJobId() {
		start("seven", 1);

		assertThat(delaySeconds()).isBetween(30, 60);
		verify(sqs, never()).deleteMessage(any(DeleteMessageRequest.class));
	}

	@Test
	void keepsPollingAfterADeleteFails() {
		when(sqs.deleteMessage(any(DeleteMessageRequest.class))).thenThrow(new RuntimeException("sqs down"));

		start("7", 1);

		verify(sqs, timeout(2000).atLeast(2)).receiveMessage(any(ReceiveMessageRequest.class));
		verify(sqs, after(100).never()).changeMessageVisibility(any(ChangeMessageVisibilityRequest.class));
	}

	@Test
	void refusesToStartWithoutADeadLetterQueue() {
		when(sqs.getQueueAttributes(any(GetQueueAttributesRequest.class)))
				.thenReturn(GetQueueAttributesResponse.builder().build());

		assertThatThrownBy(worker::start).isInstanceOf(IllegalStateException.class);
		assertThat(worker.isRunning()).isFalse();
	}

	@ParameterizedTest
	@CsvSource({ "1, 30, 60", "2, 60, 120", "4, 240, 480", "7, 1800, 3600", "2000000000, 1800, 3600" })
	void backsOffExponentiallyWithJitterUpToTheMaximum(int attempt, long low, long high) {
		for (int i = 0; i < 100; i++) {
			assertThat(QueueWorker.backoff(Duration.ofMinutes(1), Duration.ofHours(1), attempt, null))
					.isBetween(Duration.ofSeconds(low), Duration.ofSeconds(high));
		}
	}

	@Test
	void capsRetryAfterAtTheMaximum() {
		assertThat(QueueWorker.backoff(Duration.ofMinutes(1), Duration.ofHours(1), 1, Duration.ofDays(2)))
				.isEqualTo(Duration.ofHours(1));
	}

	@ParameterizedTest
	@CsvSource({ "0, PT15S, PT3M, PT1M, PT1H", "2, PT15S, PT75S, PT1M, PT1H", "2, PT15S, PT3M, PT1M, PT12H",
			"2, PT15S, PT3M, PT2H, PT1H" })
	void rejectsUnsafeSettings(int concurrency, Duration request, Duration visibility, Duration base, Duration max) {
		assertThatThrownBy(() -> new WorkerSettings(concurrency, request, visibility, base, max))
				.isInstanceOf(IllegalArgumentException.class);
	}

	private void start(String body, int receiveCount) {
		start("{\"maxReceiveCount\":5}", body, receiveCount);
	}

	private void start(String redrivePolicy, String body, int receiveCount) {
		when(sqs.getQueueAttributes(any(GetQueueAttributesRequest.class))).thenReturn(GetQueueAttributesResponse
				.builder()
				.attributes(Map.of(QueueAttributeName.REDRIVE_POLICY, redrivePolicy))
				.build());
		Message message = Message.builder()
				.body(body)
				.receiptHandle("r")
				.attributes(Map.of(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT,
						Integer.toString(receiveCount)))
				.build();
		Answer<ReceiveMessageResponse> empty = invocation -> {
			Thread.sleep(10);
			return ReceiveMessageResponse.builder().build();
		};
		when(sqs.receiveMessage(any(ReceiveMessageRequest.class)))
				.thenReturn(ReceiveMessageResponse.builder().messages(message).build())
				.thenAnswer(empty);
		worker.start();
	}

	private int delaySeconds() {
		ArgumentCaptor<ChangeMessageVisibilityRequest> request =
				ArgumentCaptor.forClass(ChangeMessageVisibilityRequest.class);
		verify(sqs, timeout(2000)).changeMessageVisibility(request.capture());
		return request.getValue().visibilityTimeout();
	}
}
