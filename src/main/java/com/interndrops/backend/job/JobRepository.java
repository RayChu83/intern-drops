package com.interndrops.backend.job;

import java.sql.Array;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JobRepository {

	private static final String INSERT = """
			INSERT INTO jobs (apply_url, company, title, category, locations, sponsorship, terms, posted_at, source,
				areas, degrees)
			VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
			ON CONFLICT (apply_url) DO NOTHING
			""";

	private static final String ADD_SOURCE = "INSERT INTO sources (source) VALUES (?) ON CONFLICT (source) DO NOTHING";

	private static final String MARK_SOURCE_QUEUED = "UPDATE jobs SET queued_at = now() WHERE source = ? AND queued_at IS NULL";

	private static final String SELECT_UNQUEUED = "SELECT id FROM jobs WHERE queued_at IS NULL ORDER BY id";

	private static final String MARK_QUEUED = "UPDATE jobs SET queued_at = now() WHERE id = ?";

	private static final String FILL_DEGREES = "UPDATE jobs SET degrees = ? WHERE apply_url = ? AND degrees = '{}'";

	private static final String SELECT_WITHOUT_AREAS = "SELECT id, locations FROM jobs WHERE areas IS NULL";

	private static final String FILL_AREAS = "UPDATE jobs SET areas = ? WHERE id = ?";

	// A job that does not state a field passes the filter on it.
	private static final String SELECT_RECENT = """
			SELECT id, apply_url, company, title, category, locations, areas, degrees, terms, posted_at
			FROM jobs
			WHERE (cardinality(?::text[]) = 0 OR category IS NULL OR category = 'OTHER' OR category = ANY (?::text[]))
				AND (cardinality(?::text[]) = 0 OR areas IS NULL OR areas = '{}' OR areas && ?::text[])
				AND (cardinality(?::text[]) = 0 OR degrees = '{}' OR degrees && ?::text[])
				AND (cardinality(?::text[]) = 0 OR terms <@ '{N/A}' OR terms && ?::text[])
			ORDER BY posted_at DESC NULLS LAST, id DESC
			LIMIT 25
			""";

	private final JdbcTemplate jdbcTemplate;

	public JobRepository(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
	}

	@Transactional
	public int saveNew(String source, List<Job> jobs) {
		boolean firstFetch = jdbcTemplate.update(ADD_SOURCE, source) == 1;
		List<Job> open = jobs.stream().filter(Job::open).toList();
		int[][] counts = jdbcTemplate.batchUpdate(INSERT, open, 500, (statement, job) -> {
			statement.setString(1, ApplyUrls.stripTracking(job.applyUrl()));
			statement.setString(2, job.company());
			statement.setString(3, job.title());
			statement.setString(4, job.category().name());
			statement.setArray(5, textArray(statement.getConnection(), job.locations()));
			statement.setString(6, job.sponsorship());
			statement.setArray(7, textArray(statement.getConnection(), job.terms()));
			statement.setTimestamp(8, Timestamp.from(job.postedAt()));
			statement.setString(9, source);
			statement.setArray(10, textArray(statement.getConnection(), Areas.of(job.locations())));
			statement.setArray(11, textArray(statement.getConnection(), job.degrees()));
		});
		List<Job> withDegrees = jobs.stream().filter(job -> !job.degrees().isEmpty()).toList();
		jdbcTemplate.batchUpdate(FILL_DEGREES, withDegrees, 500, (statement, job) -> {
			statement.setArray(1, textArray(statement.getConnection(), job.degrees()));
			statement.setString(2, ApplyUrls.stripTracking(job.applyUrl()));
		});
		if (firstFetch) {
			jdbcTemplate.update(MARK_SOURCE_QUEUED, source);
		}
		return Arrays.stream(counts).flatMapToInt(Arrays::stream).sum();
	}

	public int fillAreas() {
		List<Object[]> updates = jdbcTemplate.query(SELECT_WITHOUT_AREAS, (row, index) -> new Object[] {
				Areas.of(strings(row, "locations")).stream().map(Area::name).toArray(String[]::new),
				row.getLong("id") });
		jdbcTemplate.batchUpdate(FILL_AREAS, updates);
		return updates.size();
	}

	public List<JobView> findRecent(JobFilter filter) {
		return jdbcTemplate.query(SELECT_RECENT, statement -> {
			int parameter = 1;
			for (List<?> values : List.of(filter.categories(), filter.areas(), filter.degrees(), filter.terms())) {
				Array array = textArray(statement.getConnection(), values);
				statement.setArray(parameter++, array);
				statement.setArray(parameter++, array);
			}
		}, (row, index) -> {
			Timestamp postedAt = row.getTimestamp("posted_at");
			return new JobView(
					row.getLong("id"),
					row.getString("apply_url"),
					row.getString("company"),
					row.getString("title"),
					row.getString("category"),
					strings(row, "locations"),
					strings(row, "areas"),
					strings(row, "degrees"),
					strings(row, "terms"),
					postedAt == null ? null : postedAt.toInstant());
		});
	}

	public List<Long> findUnqueuedIds() {
		return jdbcTemplate.queryForList(SELECT_UNQUEUED, Long.class);
	}

	public void markQueued(long id) {
		jdbcTemplate.update(MARK_QUEUED, id);
	}

	// Enums are stored by name, which is what their toString returns.
	private static Array textArray(Connection connection, Collection<?> values) throws SQLException {
		return connection.createArrayOf("text", values.stream().map(Object::toString).toArray());
	}

	private static List<String> strings(ResultSet row, String column) throws SQLException {
		Array array = row.getArray(column);
		return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
	}
}
