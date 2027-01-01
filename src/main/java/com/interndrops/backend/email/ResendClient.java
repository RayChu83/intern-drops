package com.interndrops.backend.email;

import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class ResendClient {

	public enum Result {
		SENT, BAD_ADDRESS, FAILED
	}

	private static final Logger log = LoggerFactory.getLogger(ResendClient.class);

	private final RestClient http;
	private final JsonMapper jsonMapper;
	private final String from;

	public ResendClient(@Value("${resend.url}") String url, @Value("${resend.api-key}") String apiKey,
			@Value("${resend.from}") String from, JsonMapper jsonMapper) {
		JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
				.version(HttpClient.Version.HTTP_1_1)
				.connectTimeout(Duration.ofSeconds(2))
				.build());
		requests.setReadTimeout(Duration.ofSeconds(5));
		this.http = RestClient.builder().requestFactory(requests).baseUrl(url)
				.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
				.build();
		this.jsonMapper = jsonMapper;
		this.from = from;
		if (apiKey.isBlank()) {
			log.warn("RESEND_API_KEY is not set, so no codes can be emailed");
		}
	}

	public Result send(String to, String subject, String text) {
		try {
			return http.post()
					.uri("/emails")
					.contentType(MediaType.APPLICATION_JSON)
					.body(Map.of("from", from, "to", to, "subject", subject, "text", text))
					.exchange((request, response) -> result(response));
		} catch (ResourceAccessException exception) {
			log.warn("Cannot reach Resend: {}", exception.getMostSpecificCause().getClass().getSimpleName());
			return Result.FAILED;
		}
	}

	private Result result(ClientHttpResponse response) throws IOException {
		if (response.getStatusCode().is2xxSuccessful()) {
			return Result.SENT;
		}
		// The rest of the answer can contain an email address, so only the error name is logged.
		JsonNode error = json(response.getBody().readAllBytes());
		String name = error.path("name").asString("");
		log.warn("Resend answered {} {}", response.getStatusCode().value(), name);
		// The same name covers a bad sender, which is our fault, so the message has to name the recipient.
		return name.equals("validation_error") && error.path("message").asString("").startsWith("Invalid `to`")
				? Result.BAD_ADDRESS
				: Result.FAILED;
	}

	private JsonNode json(byte[] body) {
		try {
			return jsonMapper.readTree(body);
		} catch (JacksonException exception) {
			return jsonMapper.nullNode();
		}
	}
}
