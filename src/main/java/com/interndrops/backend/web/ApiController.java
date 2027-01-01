package com.interndrops.backend.web;

import java.util.Arrays;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.server.ResponseStatusException;

// Errors that the controllers answer the same way.
public abstract class ApiController {

	@ExceptionHandler
	ProblemDetail invalid(ResponseStatusException exception) {
		return exception.getBody();
	}

	protected static ResponseStatusException badRequest(String detail) {
		return new ResponseStatusException(HttpStatus.BAD_REQUEST, detail);
	}

	protected static String listOf(String field, Enum<?>[] values) {
		String names = Arrays.stream(values).map(Enum::name).collect(Collectors.joining(", "));
		return field + " must be a list of: " + names;
	}
}
