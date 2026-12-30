package com.interndrops.backend.job;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.json.JsonMapper;

@RestController
public class JobController {

	private static final Pattern TERM = Pattern.compile("(Spring|Summer|Fall|Winter) \\d{4}");

	private static final Map<String, String> ACCEPTED = Map.of(
			"categories", listOf("categories", Category.values()),
			"areas", listOf("areas", Area.values()),
			"degrees", listOf("degrees", Degree.values()),
			"terms", "terms must be a list like [\"Summer 2027\"], with Spring, Summer, Fall or Winter and a year");

	private final JobRepository jobRepository;
	private final ObjectReader filterReader;

	public JobController(JobRepository jobRepository, JsonMapper jsonMapper) {
		this.jobRepository = jobRepository;
		// Strict for this request only: the feed parser needs the shared mapper to ignore unknown fields.
		this.filterReader = jsonMapper.readerFor(JobFilter.class)
				.with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
				.with(EnumFeature.FAIL_ON_NUMBERS_FOR_ENUMS);
	}

	@RequestMapping(path = "/jobs", method = RequestMethod.QUERY, consumes = MediaType.APPLICATION_JSON_VALUE)
	public List<JobView> query(@RequestBody(required = false) String body) {
		return jobRepository.findRecent(parse(body));
	}

	@ExceptionHandler
	ProblemDetail invalid(ResponseStatusException exception) {
		return exception.getBody();
	}

	private JobFilter parse(String body) {
		if (body == null || body.isBlank()) {
			throw badRequest("A JSON body is required. Send {} for no filters");
		}
		JobFilter filter;
		try {
			filter = filterReader.readValue(body);
		} catch (StreamReadException exception) {
			throw badRequest("Malformed JSON");
		} catch (JacksonException exception) {
			throw badRequest(describe(exception));
		}
		if (filter == null) {
			throw badRequest("The body must be a JSON object");
		}
		if (!filter.terms().stream().allMatch(term -> TERM.matcher(term).matches())) {
			throw badRequest(ACCEPTED.get("terms"));
		}
		return filter;
	}

	private static String describe(JacksonException exception) {
		String field = exception.getPath().isEmpty() ? null : exception.getPath().getFirst().getPropertyName();
		if (field == null) {
			return "The body must be one JSON object";
		}
		return ACCEPTED.getOrDefault(field,
				"Unknown field \"" + field + "\". Accepted fields: categories, areas, degrees, terms");
	}

	private static String listOf(String field, Enum<?>[] values) {
		String names = Arrays.stream(values).map(Enum::name).collect(Collectors.joining(", "));
		return field + " must be a list of: " + names;
	}

	private static ResponseStatusException badRequest(String detail) {
		return new ResponseStatusException(HttpStatus.BAD_REQUEST, detail);
	}
}
