package com.interndrops.worker;

import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class EnrichmentRepository {

	private static final String SELECT = "SELECT id, apply_url, enriched_at FROM jobs WHERE id = ?";

	private static final String SAVE = """
			UPDATE jobs SET description = ?, description_source = ?, enriched_at = now(), failed_at = NULL
			WHERE id = ? AND enriched_at IS NULL
			""";

	private static final String MARK_FAILED = "UPDATE jobs SET failed_at = now() WHERE id = ? AND enriched_at IS NULL";

	private final JdbcTemplate jdbcTemplate;

	public EnrichmentRepository(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
	}

	public Optional<JobPosting> find(long id) {
		return jdbcTemplate.query(SELECT, (row, index) -> new JobPosting(
				row.getLong("id"),
				row.getString("apply_url"),
				row.getTimestamp("enriched_at") != null), id)
				.stream()
				.findFirst();
	}

	/** False when the job was already finished, so the first write wins. */
	public boolean save(long id, Description description) {
		return jdbcTemplate.update(SAVE, description.text(), description.source().dbValue(), id) == 1;
	}

	/** Outlives the message, which SQS drops from the dead-letter queue after its retention period. */
	public void markFailed(long id) {
		jdbcTemplate.update(MARK_FAILED, id);
	}
}
