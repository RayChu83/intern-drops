package com.interndrops.worker;

import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class EnrichmentRepository {

	private static final String SELECT =
			"SELECT id, apply_url, company, title, locations, terms, enriched_at FROM jobs WHERE id = ?";

	private static final String SAVE =
			"UPDATE jobs SET description = ?, enriched_at = now() WHERE id = ? AND enriched_at IS NULL";

	private final JdbcTemplate jdbcTemplate;

	public EnrichmentRepository(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
	}

	public Optional<JobPosting> find(long id) {
		return jdbcTemplate.query(SELECT, (row, index) -> new JobPosting(
				row.getLong("id"),
				row.getString("apply_url"),
				row.getString("company"),
				row.getString("title"),
				List.of((String[]) row.getArray("locations").getArray()),
				List.of((String[]) row.getArray("terms").getArray()),
				row.getTimestamp("enriched_at") != null), id)
				.stream()
				.findFirst();
	}

	/** False when the job was already finished, so the first write wins. */
	public boolean save(long id, String description) {
		return jdbcTemplate.update(SAVE, description, id) == 1;
	}
}
