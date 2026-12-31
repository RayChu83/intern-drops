package com.interndrops.worker;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Turns a text into a vector with a model run by Ollama. */
@Component
public class Embedder {

	/** The length of the database column. */
	public static final int DIMENSIONS = 1024;

	public sealed interface Result {
	}

	public record Embedded(float[] vector) implements Result {
	}

	/** Ollama cannot serve any text now: not reachable, too slow, busy, or without the model. */
	public record Unavailable(String reason) implements Result {
	}

	/** Ollama is there, but this text got no usable vector. Other texts may still work. */
	public record TextFailed(String reason) implements Result {
	}

	private record Response(List<float[]> embeddings) {
	}

	private final RestClient http;
	private final JsonMapper jsonMapper;
	private final String model;

	public Embedder(EmbeddingSettings settings, JsonMapper jsonMapper) {
		JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
				.version(HttpClient.Version.HTTP_1_1)
				.connectTimeout(settings.timeout())
				.build());
		requests.setReadTimeout(settings.timeout());
		this.http = RestClient.builder().requestFactory(requests).baseUrl(settings.url()).build();
		this.jsonMapper = jsonMapper;
		this.model = settings.model();
	}

	/** The exact Ollama name of the model behind every vector. */
	public String model() {
		return model;
	}

	public Result embed(String text) {
		try {
			return http.post()
					.uri("/api/embed")
					.contentType(MediaType.APPLICATION_JSON)
					.body(Map.of("model", model, "input", text))
					.exchange((request, response) -> read(response.getStatusCode(), response.getBody().readAllBytes()));
		}
		catch (ResourceAccessException e) {
			return new Unavailable("Cannot reach Ollama: " + e.getMostSpecificCause());
		}
	}

	private Result read(HttpStatusCode status, byte[] body) throws IOException {
		if (!status.is2xxSuccessful()) {
			String reason = "Ollama answered " + status.value() + ": " + new String(body, StandardCharsets.UTF_8);
			// Only these blame the request. Ollama answers 404 for a missing model and 503 when busy.
			return switch (status.value()) {
				case 400, 413, 500 -> new TextFailed(reason);
				default -> new Unavailable(reason);
			};
		}
		List<float[]> embeddings;
		try {
			embeddings = jsonMapper.readValue(body, Response.class).embeddings();
		}
		catch (JacksonException e) {
			return new TextFailed("Unreadable answer from Ollama: " + e.getOriginalMessage());
		}
		if (embeddings == null || embeddings.size() != 1 || embeddings.getFirst() == null
				|| embeddings.getFirst().length != DIMENSIONS) {
			return new TextFailed("Ollama did not answer with one vector of " + DIMENSIONS + " numbers");
		}
		return new Embedded(embeddings.getFirst());
	}
}
