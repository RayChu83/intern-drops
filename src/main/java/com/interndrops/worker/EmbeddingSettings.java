package com.interndrops.worker;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Where Ollama is, which model it runs, and how often the worker looks for jobs without a vector. */
@ConfigurationProperties("worker.embedding")
public record EmbeddingSettings(URI url, String model, Duration timeout, Duration interval) {
}
