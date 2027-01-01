package com.interndrops.backend.user;

import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.interndrops.backend.job.Area;
import com.interndrops.backend.job.Category;
import com.interndrops.backend.job.Degree;
import com.interndrops.backend.job.JobController;

import tools.jackson.databind.JsonNode;

// Bodies are read as JsonNode so that every bad value can be reported under its own field name.
@RestController
public class UserController {

	// ASCII only, so that Java and the database agree on the lowercase form.
	private static final Pattern EMAIL = Pattern.compile("[!-~&&[^@]]+@[!-~&&[^@]]+\\.[!-~&&[^@]]+");

	private static final Pattern MONTH = Pattern.compile("[1-9]\\d{3}-(0[1-9]|1[0-2])");

	private static final String CATEGORIES = "categories must list at least one of: "
			+ Arrays.stream(Category.values()).filter(category -> category != Category.OTHER)
					.map(Category::name).collect(Collectors.joining(", "));

	private static final String COMPANY_SIZES = "companySizes must be a list of: "
			+ Arrays.stream(CompanySize.values()).map(CompanySize::name).collect(Collectors.joining(", "));

	private final UserRepository userRepository;

	public UserController(UserRepository userRepository) {
		this.userRepository = userRepository;
	}

	@GetMapping("/users")
	public User find(@RequestParam(required = false) String email) {
		return userRepository.find(email(email)).orElseThrow(UserController::unknown);
	}

	@PostMapping("/users")
	@ResponseStatus(HttpStatus.CREATED)
	public User create(@RequestBody JsonNode body) {
		requireObject(body, "body");
		JsonNode email = body.path("email");
		User user = new User(
				email(email.isString() ? email.stringValue() : null),
				Boolean.TRUE.equals(flag(body, "paused")),
				Boolean.TRUE.equals(flag(body, "instantAlerts")),
				preferences(body.path("preferences")));
		if (!userRepository.create(user)) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "This email is already registered");
		}
		return user;
	}

	@PatchMapping("/users")
	public User update(@RequestParam(required = false) String email, @RequestBody JsonNode body) {
		String address = email(email);
		requireObject(body, "body");
		Boolean paused = flag(body, "paused");
		Boolean instantAlerts = flag(body, "instantAlerts");
		Preferences preferences = body.hasNonNull("preferences") ? preferences(body.get("preferences")) : null;
		if (paused == null && instantAlerts == null && preferences == null) {
			throw badRequest("body", "Send at least one of paused, instantAlerts and preferences");
		}
		return userRepository.update(address, paused, instantAlerts, preferences)
				.orElseThrow(UserController::unknown);
	}

	@ExceptionHandler
	ProblemDetail invalid(ResponseStatusException exception) {
		return exception.getBody();
	}

	@ExceptionHandler
	ProblemDetail unreadable(HttpMessageNotReadableException exception) {
		return badRequest("body", "The body must be JSON").getBody();
	}

	private static String email(String value) {
		String email = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
		if (email.length() > 254 || !EMAIL.matcher(email).matches()) {
			throw badRequest("email", "email must be an address like name@example.com");
		}
		return email;
	}

	private static Preferences preferences(JsonNode node) {
		requireObject(node, "preferences");
		List<Category> categories = list(node, "categories", Category::valueOf, CATEGORIES);
		if (categories.isEmpty() || categories.contains(Category.OTHER)) {
			throw badRequest("categories", CATEGORIES);
		}
		return new Preferences(
				categories,
				list(node, "areas", Area::valueOf, JobController.accepted("areas")),
				list(node, "terms", JobController::term, JobController.accepted("terms")),
				list(node, "degrees", Degree::valueOf, JobController.accepted("degrees")),
				list(node, "companySizes", CompanySize::valueOf, COMPANY_SIZES),
				graduationDate(node.path("graduationDate")));
	}

	// Drops repeats.
	private static <T> List<T> list(JsonNode node, String field, Function<String, T> parse, String detail) {
		JsonNode array = node.path(field);
		if (!array.isArray()) {
			throw badRequest(field, detail);
		}
		List<T> values = new ArrayList<>();
		for (JsonNode item : array) {
			if (!item.isString()) {
				throw badRequest(field, detail);
			}
			try {
				values.add(parse.apply(item.stringValue()));
			} catch (IllegalArgumentException exception) {
				throw badRequest(field, detail);
			}
		}
		return values.stream().distinct().toList();
	}

	private static YearMonth graduationDate(JsonNode node) {
		if (node.isMissingNode() || node.isNull()) {
			return null;
		}
		if (!node.isString() || !MONTH.matcher(node.stringValue()).matches()) {
			throw badRequest("graduationDate", "graduationDate must be like 2028-05, or null");
		}
		return YearMonth.parse(node.stringValue());
	}

	// Null when the field is left out.
	private static Boolean flag(JsonNode body, String field) {
		JsonNode node = body.path(field);
		if (node.isMissingNode() || node.isNull()) {
			return null;
		}
		if (!node.isBoolean()) {
			throw badRequest(field, field + " must be true or false");
		}
		return node.booleanValue();
	}

	private static void requireObject(JsonNode node, String field) {
		if (!node.isObject()) {
			throw badRequest(field, field + " must be a JSON object");
		}
	}

	private static ResponseStatusException badRequest(String field, String detail) {
		ResponseStatusException exception = new ResponseStatusException(HttpStatus.BAD_REQUEST, detail);
		exception.getBody().setProperty("field", field);
		return exception;
	}

	private static ResponseStatusException unknown() {
		return new ResponseStatusException(HttpStatus.NOT_FOUND, "No user has this email");
	}
}
