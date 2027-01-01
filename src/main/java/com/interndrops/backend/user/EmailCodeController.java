package com.interndrops.backend.user;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.interndrops.backend.email.ResendClient;
import com.interndrops.backend.web.ApiController;

import tools.jackson.databind.JsonNode;

@RestController
public class EmailCodeController extends ApiController {

	public record Requested(UUID id) {
	}

	public record Verified(String pass, User user) {
	}

	// ASCII only, so that Java and the database agree on the lowercase form.
	private static final Pattern EMAIL = Pattern.compile("[!-~&&[^@]]+@[!-~&&[^@]]+\\.[!-~&&[^@]]+");

	// These could turn one address into a list of them or into a name with an address.
	private static final Pattern FORBIDDEN = Pattern.compile("[<>,;:\"()\\[\\]\\\\]");

	private static final Pattern CODE = Pattern.compile("\\d{6}");

	private final SecureRandom random = new SecureRandom();
	private final EmailCodeRepository emailCodes;
	private final UserRepository users;
	private final ResendClient resend;

	public EmailCodeController(EmailCodeRepository emailCodes, UserRepository users, ResendClient resend) {
		this.emailCodes = emailCodes;
		this.users = users;
		this.resend = resend;
	}

	@PostMapping("/email-codes")
	@ResponseStatus(HttpStatus.CREATED)
	public Requested request(@RequestBody JsonNode body) {
		requireObject(body, "body");
		String email = email(body.path("email"));
		String code = "%06d".formatted(random.nextInt(1_000_000));
		// Saved only after the email is sent, so a failed send leaves no code behind.
		switch (resend.send(email, "Your Intern Drops code",
				"Your code is " + code + ". It works for 10 minutes.\n\nIf you did not ask for it, ignore this email.")) {
			case SENT -> {
			}
			case BAD_ADDRESS -> throw badRequest("email", "This email address cannot get email");
			case FAILED -> throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The code could not be emailed");
		}
		UUID id = UUID.randomUUID();
		emailCodes.save(id, email, code);
		return new Requested(id);
	}

	@PostMapping("/email-codes/{id}/check")
	public Verified check(@PathVariable UUID id, @RequestBody JsonNode body) {
		requireObject(body, "body");
		JsonNode code = body.path("code");
		if (!code.isString() || !CODE.matcher(code.stringValue()).matches()) {
			throw badRequest("code", "code must be 6 digits");
		}
		byte[] token = new byte[32];
		random.nextBytes(token);
		String pass = Base64.getUrlEncoder().withoutPadding().encodeToString(token);
		return switch (emailCodes.check(id, code.stringValue(), pass)) {
			case EmailCodeRepository.Check.Correct(String email) ->
				new Verified(pass, users.find(email).orElse(null));
			case EmailCodeRepository.Check.Wrong(int triesLeft) -> {
				ResponseStatusException wrong = badRequest("code", "This code is not right");
				wrong.getBody().setProperty("triesLeft", triesLeft);
				throw wrong;
			}
			case EmailCodeRepository.Check.Dead() ->
				throw new ResponseStatusException(HttpStatus.GONE, "This code no longer works");
		};
	}

	private static String email(JsonNode node) {
		String email = node.isString() ? node.stringValue().strip().toLowerCase(Locale.ROOT) : "";
		if (email.length() > 254 || !EMAIL.matcher(email).matches() || FORBIDDEN.matcher(email).find()) {
			throw badRequest("email", "email must be an address like name@example.com");
		}
		return email;
	}
}
