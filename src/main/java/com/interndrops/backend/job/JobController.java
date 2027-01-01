package com.interndrops.backend.job;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class JobController {

	private static final Pattern TERM = Pattern.compile("(Spring|Summer|Fall|Winter) \\d{4}");

	private static final Map<String, String> ACCEPTED = Map.of(
			"categories", listOf("categories", Category.values()),
			"areas", listOf("areas", Area.values()),
			"degrees", listOf("degrees", Degree.values()),
			"terms", "terms must be like Summer 2027, with Spring, Summer, Fall or Winter and a year",
			"after", "after must be the id of one job");

	private final JobRepository jobRepository;

	public JobController(JobRepository jobRepository) {
		this.jobRepository = jobRepository;
	}

	@GetMapping("/jobs")
	public List<JobView> list(@RequestParam MultiValueMap<String, String> parameters) {
		for (String name : parameters.keySet()) {
			if (!ACCEPTED.containsKey(name)) {
				throw badRequest("Unknown parameter \"" + name
						+ "\". Accepted parameters: categories, areas, degrees, terms, after");
			}
		}
		JobFilter filter = new JobFilter(
				values(parameters, "categories", Category::valueOf),
				values(parameters, "areas", Area::valueOf),
				values(parameters, "degrees", Degree::valueOf),
				values(parameters, "terms", JobController::term));
		List<Long> after = values(parameters, "after", Long::valueOf);
		if (after.size() > 1) {
			throw badRequest(ACCEPTED.get("after"));
		}
		return jobRepository.findRecent(filter, after.isEmpty() ? null : after.getFirst());
	}

	@ExceptionHandler
	ProblemDetail invalid(ResponseStatusException exception) {
		return exception.getBody();
	}

	// Takes both areas=NY&areas=CA and areas=NY,CA.
	private static <T> List<T> values(MultiValueMap<String, String> parameters, String name,
			Function<String, T> parse) {
		try {
			return parameters.getOrDefault(name, List.of()).stream()
					.flatMap(value -> Arrays.stream(value.split(",")))
					.filter(value -> !value.isEmpty())
					.map(parse)
					.toList();
		} catch (IllegalArgumentException exception) {
			throw badRequest(ACCEPTED.get(name));
		}
	}

	public static String term(String value) {
		if (!TERM.matcher(value).matches()) {
			throw new IllegalArgumentException(value);
		}
		return value;
	}

	// What /jobs tells a caller who sends a bad value, so that other endpoints say the same.
	public static String accepted(String parameter) {
		return ACCEPTED.get(parameter);
	}

	private static String listOf(String field, Enum<?>[] values) {
		String names = Arrays.stream(values).map(Enum::name).collect(Collectors.joining(", "));
		return field + " must be a list of: " + names;
	}

	private static ResponseStatusException badRequest(String detail) {
		return new ResponseStatusException(HttpStatus.BAD_REQUEST, detail);
	}
}
