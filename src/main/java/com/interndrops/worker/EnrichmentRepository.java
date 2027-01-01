package com.interndrops.worker;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class EnrichmentRepository {

	private static final int MAX_EMBEDDING_ATTEMPTS = 5;
	private static final int EMBEDDING_BATCH = 100;

	private static final String SELECT = "SELECT id, apply_url, enriched_at FROM jobs WHERE id = ?";

	// The old vector and its failures came from a text without this description, so they go.
	private static final String SAVE = """
			UPDATE jobs SET description = ?, description_source = ?, enriched_at = now(), failed_at = NULL,
				embedding = NULL, embedding_model = NULL, embedding_attempts = 0, embedding_retry_at = NULL
			WHERE id = ? AND enriched_at IS NULL
			""";

	private static final String MARK_FAILED = "UPDATE jobs SET failed_at = now() WHERE id = ? AND enriched_at IS NULL";

	private static final String REQUEST_EMBEDDING = """
			UPDATE jobs SET embedding_requested_at = now() WHERE id = ? AND embedding_requested_at IS NULL
			""";

	// Cut because descriptions reach 96,099 characters and the start holds the useful part.
	private static final String EMBEDDING_TEXT = """
			left(concat_ws(E'\\n', title, company, nullif(array_to_string(locations, ', '), ''), description), 8000)
			""";

	private static final String SELECT_WITHOUT_EMBEDDING = """
			SELECT id, %s AS text FROM jobs
			WHERE embedding_requested_at IS NOT NULL AND embedding IS NULL
				AND embedding_attempts < %d AND (embedding_retry_at IS NULL OR embedding_retry_at <= now())
			ORDER BY coalesce(posted_at, '-infinity') DESC, id DESC
			LIMIT %d
			""".formatted(EMBEDDING_TEXT, MAX_EMBEDDING_ATTEMPTS, EMBEDDING_BATCH);

	private static final String SAVE_EMBEDDING = """
			UPDATE jobs SET embedding = ?::vector, embedding_model = ?, embedding_attempts = 0, embedding_retry_at = NULL
			WHERE id = ? AND %s = ?
			""".formatted(EMBEDDING_TEXT);

	// Waits 1, 2, 4, then 8 minutes. The last failure leaves no retry time.
	private static final String MARK_EMBEDDING_FAILED = """
			UPDATE jobs SET embedding_attempts = embedding_attempts + 1,
				embedding_retry_at = CASE WHEN embedding_attempts + 1 < %d
					THEN now() + interval '1 minute' * power(2, embedding_attempts) END
			WHERE id = ? AND %s = ?
			RETURNING embedding_attempts
			""".formatted(MAX_EMBEDDING_ATTEMPTS, EMBEDDING_TEXT);

	/** The text is what the vector of this job must be made from. */
	public record JobText(long id, String text) {
	}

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

	/** Only jobs marked here get a vector. Marking one again changes nothing. */
	public void requestEmbedding(long id) {
		jdbcTemplate.update(REQUEST_EMBEDDING, id);
	}

	/** One batch of the jobs that are due, newest first. */
	public List<JobText> findWithoutEmbedding() {
		return jdbcTemplate.query(SELECT_WITHOUT_EMBEDDING,
				(row, index) -> new JobText(row.getLong("id"), row.getString("text")));
	}

	/** False when the job's text changed after it was read, because the vector would describe the old text. */
	public boolean saveEmbedding(JobText job, float[] vector, String model) {
		return jdbcTemplate.update(SAVE_EMBEDDING, Arrays.toString(vector), model, job.id(), job.text()) == 1;
	}

	/** True when this was the last attempt. A failure of an old text does not count against the new one. */
	public boolean markEmbeddingFailed(JobText job) {
		return jdbcTemplate.queryForList(MARK_EMBEDDING_FAILED, Integer.class, job.id(), job.text())
				.contains(MAX_EMBEDDING_ATTEMPTS);
	}
}
