package com.interndrops.backend.job;

import java.sql.Timestamp;
import java.util.Arrays;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JobRepository {

	private static final String INSERT = """
			INSERT INTO jobs (apply_url, company, title, category, locations, sponsorship, terms, posted_at, source)
			VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
			ON CONFLICT (apply_url) DO NOTHING
			""";

	private static final String ADD_SOURCE = "INSERT INTO sources (source) VALUES (?) ON CONFLICT (source) DO NOTHING";

	private static final String MARK_SOURCE_QUEUED = "UPDATE jobs SET queued_at = now() WHERE source = ? AND queued_at IS NULL";

	private static final String SELECT_UNQUEUED = "SELECT id FROM jobs WHERE queued_at IS NULL ORDER BY id";

	private static final String MARK_QUEUED = "UPDATE jobs SET queued_at = now() WHERE id = ?";

	private final JdbcTemplate jdbcTemplate;

	public JobRepository(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
	}

	@Transactional
	public int saveNew(String source, List<Job> jobs) {
		boolean firstFetch = jdbcTemplate.update(ADD_SOURCE, source) == 1;
		int[][] counts = jdbcTemplate.batchUpdate(INSERT, jobs, 500, (statement, job) -> {
			statement.setString(1, ApplyUrls.stripTracking(job.applyUrl()));
			statement.setString(2, job.company());
			statement.setString(3, job.title());
			statement.setString(4, job.category().name());
			statement.setArray(5, statement.getConnection().createArrayOf("text", job.locations().toArray()));
			statement.setString(6, job.sponsorship());
			statement.setArray(7, statement.getConnection().createArrayOf("text", job.terms().toArray()));
			statement.setTimestamp(8, Timestamp.from(job.postedAt()));
			statement.setString(9, source);
		});
		if (firstFetch) {
			jdbcTemplate.update(MARK_SOURCE_QUEUED, source);
		}
		return Arrays.stream(counts).flatMapToInt(Arrays::stream).sum();
	}

	public List<Long> findUnqueuedIds() {
		return jdbcTemplate.queryForList(SELECT_UNQUEUED, Long.class);
	}

	public void markQueued(long id) {
		jdbcTemplate.update(MARK_QUEUED, id);
	}
}
