package com.interndrops.backend.user;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

// Codes and passes are stored only as hashes.
@Repository
public class EmailCodeRepository {

	public sealed interface Check {

		record Correct(String email) implements Check {
		}

		record Wrong(int triesLeft) implements Check {
		}

		record Dead() implements Check {
		}
	}

	private record Attempt(boolean correct, int tries, String email) {
	}

	private static final int MAX_TRIES = 5;

	private static final String INSERT_CODE = "INSERT INTO email_codes (id, email, code_hash) VALUES (?, ?, ?)";

	// Counts and checks in one statement, so that simultaneous guesses cannot share a try.
	private static final String TRY_CODE = """
			UPDATE email_codes SET tries = tries + 1, used = (code_hash = ?)
			WHERE id = ? AND NOT used AND tries < ? AND created_at > now() - interval '10 minutes'
			RETURNING used, tries, email
			""";

	private static final String INSERT_PASS = """
			INSERT INTO edit_passes (token_hash, email, expires_at) VALUES (?, ?, now() + interval '30 minutes')
			""";

	private static final String SELECT_PASS = """
			SELECT email FROM edit_passes WHERE token_hash = ? AND expires_at > now()
			""";

	private final JdbcTemplate jdbcTemplate;

	// Kept only in memory. Without it, a copy of the table would give away every 6-digit code.
	private final SecretKeySpec secret;

	public EmailCodeRepository(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
		byte[] key = new byte[32];
		new SecureRandom().nextBytes(key);
		this.secret = new SecretKeySpec(key, "HmacSHA256");
		// Codes hashed with the previous key can never be right again.
		jdbcTemplate.update("DELETE FROM email_codes");
	}

	public void save(UUID id, String email, String code) {
		jdbcTemplate.update(INSERT_CODE, id, email, hash(id, code));
	}

	// Returns a wrong guess instead of throwing, because an exception would roll back the counted try.
	@Transactional
	public Check check(UUID id, String code, String pass) {
		List<Attempt> attempts = jdbcTemplate.query(TRY_CODE,
				(row, index) -> new Attempt(row.getBoolean("used"), row.getInt("tries"), row.getString("email")),
				hash(id, code), id, MAX_TRIES);
		if (attempts.isEmpty()) {
			return new Check.Dead();
		}
		Attempt attempt = attempts.getFirst();
		if (attempt.correct()) {
			jdbcTemplate.update(INSERT_PASS, hash(pass), attempt.email());
			return new Check.Correct(attempt.email());
		}
		return attempt.tries() == MAX_TRIES ? new Check.Dead() : new Check.Wrong(MAX_TRIES - attempt.tries());
	}

	// Empty if the pass is unknown or expired.
	public Optional<String> emailFor(String pass) {
		return jdbcTemplate.queryForList(SELECT_PASS, String.class, hash(pass)).stream().findFirst();
	}

	@Scheduled(fixedDelay = 24, timeUnit = TimeUnit.HOURS)
	public void deleteExpired() {
		jdbcTemplate.update("DELETE FROM email_codes WHERE created_at <= now() - interval '10 minutes'");
		jdbcTemplate.update("DELETE FROM edit_passes WHERE expires_at <= now()");
	}

	private byte[] hash(UUID id, String code) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(secret);
			return mac.doFinal((id + code).getBytes(UTF_8));
		} catch (GeneralSecurityException exception) {
			throw new IllegalStateException(exception);
		}
	}

	private static byte[] hash(String pass) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(pass.getBytes(UTF_8));
		} catch (GeneralSecurityException exception) {
			throw new IllegalStateException(exception);
		}
	}
}
