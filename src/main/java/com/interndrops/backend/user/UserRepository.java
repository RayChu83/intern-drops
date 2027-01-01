package com.interndrops.backend.user;

import static com.interndrops.backend.job.JobRepository.strings;
import static com.interndrops.backend.job.JobRepository.textArray;

import java.sql.Array;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import com.interndrops.backend.job.Area;
import com.interndrops.backend.job.Category;
import com.interndrops.backend.job.Degree;

@Repository
public class UserRepository {

	private static final String SELECT = """
			SELECT email, paused, instant_alerts, categories, areas, terms, degrees, company_sizes, graduation_date
			FROM users JOIN preferences ON user_id = id
			WHERE email = ?
			""";

	private static final String INSERT_USER = """
			INSERT INTO users (email, paused, instant_alerts) VALUES (?, ?, ?)
			ON CONFLICT (email) DO NOTHING
			RETURNING id
			""";

	private static final String INSERT_PREFERENCES = """
			INSERT INTO preferences (categories, areas, terms, degrees, company_sizes, graduation_date, user_id)
			VALUES (?, ?, ?, ?, ?, ?, ?)
			""";

	private static final String UPDATE_USER = """
			UPDATE users SET paused = coalesce(?, paused), instant_alerts = coalesce(?, instant_alerts)
			WHERE email = ?
			RETURNING id
			""";

	private static final String UPDATE_PREFERENCES = """
			UPDATE preferences
			SET categories = ?, areas = ?, terms = ?, degrees = ?, company_sizes = ?, graduation_date = ?
			WHERE user_id = ?
			""";

	private final JdbcTemplate jdbcTemplate;

	public UserRepository(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
	}

	public Optional<User> find(String email) {
		return jdbcTemplate.query(SELECT, (row, index) -> {
			Date graduation = row.getDate("graduation_date");
			return new User(
					row.getString("email"),
					row.getBoolean("paused"),
					row.getBoolean("instant_alerts"),
					new Preferences(
							codes(strings(row, "categories"), Category::valueOf),
							codes(strings(row, "areas"), Area::valueOf),
							strings(row, "terms"),
							codes(strings(row, "degrees"), Degree::valueOf),
							codes(strings(row, "company_sizes"), CompanySize::valueOf),
							graduation == null ? null : YearMonth.from(graduation.toLocalDate())));
		}, email).stream().findFirst();
	}

	// False, and nothing is written, if the email is taken.
	@Transactional
	public boolean create(User user) {
		List<Long> id = jdbcTemplate.queryForList(INSERT_USER, Long.class, user.email(), user.paused(),
				user.instantAlerts());
		if (id.isEmpty()) {
			return false;
		}
		write(INSERT_PREFERENCES, user.preferences(), id.getFirst());
		return true;
	}

	// A null argument leaves that part as it is. Empty if no user has the email.
	@Transactional
	public Optional<User> update(String email, Boolean paused, Boolean instantAlerts, Preferences preferences) {
		List<Long> id = jdbcTemplate.queryForList(UPDATE_USER, Long.class, paused, instantAlerts, email);
		if (id.isEmpty()) {
			return Optional.empty();
		}
		if (preferences != null) {
			write(UPDATE_PREFERENCES, preferences, id.getFirst());
		}
		return find(email);
	}

	private void write(String sql, Preferences preferences, long userId) {
		jdbcTemplate.update(connection -> {
			PreparedStatement statement = connection.prepareStatement(sql);
			int parameter = 1;
			for (Array array : arrays(connection, preferences)) {
				statement.setArray(parameter++, array);
			}
			YearMonth graduation = preferences.graduationDate();
			statement.setDate(parameter++, graduation == null ? null : Date.valueOf(graduation.atDay(1)));
			statement.setLong(parameter, userId);
			return statement;
		});
	}

	private static List<Array> arrays(Connection connection, Preferences preferences) throws SQLException {
		return List.of(
				textArray(connection, preferences.categories()),
				textArray(connection, preferences.areas()),
				textArray(connection, preferences.terms()),
				textArray(connection, preferences.degrees()),
				textArray(connection, preferences.companySizes()));
	}

	private static <T> List<T> codes(List<String> names, Function<String, T> parse) {
		return names.stream().map(parse).toList();
	}
}
