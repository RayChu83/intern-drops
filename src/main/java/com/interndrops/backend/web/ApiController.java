package com.interndrops.backend.web;

import java.util.Arrays;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;

// Errors that the controllers answer the same way.
public abstract class ApiController {

	@ExceptionHandler
	ProblemDetail invalid(ResponseStatusException exception) {
		return exception.getBody();
	}

	@ExceptionHandler
	ProblemDetail unreadable(HttpMessageNotReadableException exception) {
		return badRequest("body", "The body must be JSON").getBody();
	}

	protected static ResponseStatusException badRequest(String detail) {
		return new ResponseStatusException(HttpStatus.BAD_REQUEST, detail);
	}

	protected static void requireObject(JsonNode node, String field) {
		if (!node.isObject()) {
			throw badRequest(field, field + " must be a JSON object");
		}
	}

	protected static ResponseStatusException badRequest(String field, String detail) {
		ResponseStatusException exception = badRequest(detail);
		exception.getBody().setProperty("field", field);
		return exception;
	}

	protected static String listOf(String field, Enum<?>[] values) {
		String names = Arrays.stream(values).map(Enum::name).collect(Collectors.joining(", "));
		return field + " must be a list of: " + names;
	}
}
