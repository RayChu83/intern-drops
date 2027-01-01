package com.interndrops.backend.job;

import static com.interndrops.backend.sql.TextArrays.names;
import static com.interndrops.backend.sql.TextArrays.strings;
import static com.interndrops.backend.sql.TextArrays.textArray;

import java.sql.Array;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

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

	private static final String REMEMBER_LINKS = """
			INSERT INTO seen_links (apply_url)
			SELECT unnest(?::text[])
			ON CONFLICT (apply_url) DO NOTHING
			RETURNING apply_url
			""";

	private static final Duration MAX_CLOSED_AGE = Duration.ofDays(30);

	private static final String ADD_SOURCE = "INSERT INTO sources (source) VALUES (?) ON CONFLICT (source) DO NOTHING";

	private static final String MARK_SOURCE_QUEUED = "UPDATE jobs SET queued_at = now() WHERE source = ? AND queued_at IS NULL";

	// One statement, so that a job is never deleted without its link being remembered.
	private static final String EVICT = """
			WITH evicted AS (
				DELETE FROM jobs WHERE queued_at < now() - interval '30 days' RETURNING apply_url
			), remembered AS (
				INSERT INTO seen_links (apply_url) SELECT apply_url FROM evicted ON CONFLICT (apply_url) DO NOTHING
			)
			SELECT count(*) FROM evicted
			""";

	private static final String SELECT_UNQUEUED = "SELECT id FROM jobs WHERE queued_at IS NULL ORDER BY id";

	private static final String MARK_QUEUED = "UPDATE jobs SET queued_at = now() WHERE id = ?";

	private static final String SELECT_SAVED = """
			SELECT id, apply_url, source, open, locations, areas, degrees FROM jobs WHERE apply_url = ANY (?)
			""";

	private static final String UPDATE_SAVED = """
			UPDATE jobs SET open = ?, locations = ?, areas = ?, degrees = ? WHERE id = ?
			""";

	private static final String SELECT_AREAS = "SELECT id, locations, areas FROM jobs";

	private static final String UPDATE_AREAS = "UPDATE jobs SET areas = ? WHERE id = ?";

	// A job that does not state a field passes the filter on it.
	private static final String SELECT_RECENT = """
			SELECT id, apply_url, company, title, category, locations, areas, degrees, terms, posted_at
			FROM jobs
			WHERE open
				AND (cardinality(?::text[]) = 0 OR category IS NULL OR category = 'OTHER' OR category = ANY (?::text[]))
				AND (cardinality(?::text[]) = 0 OR areas IS NULL OR areas = '{}' OR areas && ?::text[])
				AND (cardinality(?::text[]) = 0 OR degrees = '{}' OR degrees && ?::text[])
				AND (cardinality(?::text[]) = 0 OR terms <@ '{N/A}' OR terms && ?::text[])
				AND (?::bigint IS NULL OR (coalesce(posted_at, '-infinity'), id)
					< (SELECT coalesce(posted_at, '-infinity'), id FROM jobs WHERE id = ?))
			ORDER BY coalesce(posted_at, '-infinity') DESC, id DESC
			LIMIT 25
			""";

	private final JdbcTemplate jdbcTemplate;

	public JobRepository(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
	}

	// Returns how many jobs were new.
	@Transactional
	public int saveNew(String source, List<Job> jobs) {
		boolean firstFetch = jdbcTemplate.update(ADD_SOURCE, source) == 1;
		// Two listings can share a link. An open one speaks for it.
		Map<String, Job> listings = jobs.stream().collect(Collectors.toMap(
				job -> ApplyUrls.stripTracking(job.applyUrl()),
				job -> job,
				(first, second) -> first.open() ? first : second,
				LinkedHashMap::new));
		Map<String, SavedJob> saved = findSaved(listings.keySet());
		Set<String> unseen = remember(listings, saved.keySet());
		List<Map.Entry<String, Job>> added = listings.entrySet().stream()
				.filter(listing -> listing.getValue().open() && unseen.contains(listing.getKey()))
				.toList();
		insert(source, added);
		List<SavedJob> changed = new ArrayList<>();
		saved.forEach((applyUrl, job) -> {
			SavedJob updated = job.updatedBy(source, listings.get(applyUrl));
			if (!updated.equals(job)) {
				changed.add(updated);
			}
		});
		update(changed);
		if (firstFetch) {
			jdbcTemplate.update(MARK_SOURCE_QUEUED, source);
		}
		return added.size();
	}

	// Reads every job's locations again, so that a change to the rules in Areas reaches jobs saved earlier.
	@Transactional
	public int refreshAreas() {
		List<Object[]> updates = new ArrayList<>();
		jdbcTemplate.query(SELECT_AREAS, row -> {
			Areas.Reading reading = Areas.read(strings(row, "locations"));
			List<String> areas = names(reading.areas());
			if (row.getArray("areas") == null || !areas.equals(strings(row, "areas"))) {
				logUnreadable(reading);
				updates.add(new Object[] { areas.toArray(String[]::new), row.getLong("id") });
			}
		});
		jdbcTemplate.batchUpdate(UPDATE_AREAS, updates);
		return updates.size();
	}

	// Returns how many jobs were removed.
	public int evictOld() {
		return jdbcTemplate.queryForObject(EVICT, Integer.class);
	}

	public List<JobView> findRecent(JobFilter filter, Long after) {
		return jdbcTemplate.query(SELECT_RECENT, statement -> {
			int parameter = 1;
			Set<Area> areas = Areas.matching(filter.areas());
			for (Collection<?> values : List.of(filter.categories(), areas, filter.degrees(), filter.terms())) {
				Array array = textArray(statement.getConnection(), values);
				statement.setArray(parameter++, array);
				statement.setArray(parameter++, array);
			}
			statement.setObject(parameter++, after, Types.BIGINT);
			statement.setObject(parameter, after, Types.BIGINT);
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

	private Map<String, SavedJob> findSaved(Set<String> applyUrls) {
		Map<String, SavedJob> saved = new HashMap<>();
		jdbcTemplate.query(SELECT_SAVED,
				statement -> statement.setArray(1, textArray(statement.getConnection(), applyUrls)),
				row -> {
					saved.put(row.getString("apply_url"), new SavedJob(row.getLong("id"), row.getString("source"),
							row.getBoolean("open"), strings(row, "locations"), strings(row, "areas"),
							strings(row, "degrees")));
				});
		return saved;
	}

	// Returns the links that were not seen before. A recently closed link is not remembered, so that it is still new
	// if it opens. The links of saved jobs were remembered when they were added.
	private Set<String> remember(Map<String, Job> listings, Set<String> savedLinks) {
		Instant cutoff = Instant.now().minus(MAX_CLOSED_AGE);
		List<String> links = listings.entrySet().stream()
				.filter(listing -> !savedLinks.contains(listing.getKey()))
				.filter(listing -> listing.getValue().open() || listing.getValue().postedAt().isBefore(cutoff))
				.map(Map.Entry::getKey)
				.toList();
		return new HashSet<>(jdbcTemplate.query(REMEMBER_LINKS,
				statement -> statement.setArray(1, textArray(statement.getConnection(), links)),
				(row, index) -> row.getString("apply_url")));
	}

	private void insert(String source, List<Map.Entry<String, Job>> listings) {
		jdbcTemplate.batchUpdate(INSERT, listings, 500, (statement, listing) -> {
			Job job = listing.getValue();
			Areas.Reading reading = Areas.read(job.locations());
			logUnreadable(reading);
			statement.setString(1, listing.getKey());
			statement.setString(2, job.company());
			statement.setString(3, job.title());
			statement.setString(4, job.category().name());
			statement.setArray(5, textArray(statement.getConnection(), job.locations()));
			statement.setString(6, job.sponsorship());
			statement.setArray(7, textArray(statement.getConnection(), job.terms()));
			statement.setTimestamp(8, Timestamp.from(job.postedAt()));
			statement.setString(9, source);
			statement.setArray(10, textArray(statement.getConnection(), reading.areas()));
			statement.setArray(11, textArray(statement.getConnection(), job.degrees()));
		});
	}

	private void update(List<SavedJob> jobs) {
		jdbcTemplate.batchUpdate(UPDATE_SAVED, jobs, 500, (statement, job) -> {
			statement.setBoolean(1, job.open());
			statement.setArray(2, textArray(statement.getConnection(), job.locations()));
			statement.setArray(3, textArray(statement.getConnection(), job.areas()));
			statement.setArray(4, textArray(statement.getConnection(), job.degrees()));
			statement.setLong(5, job.id());
		});
	}

	private static void logUnreadable(Areas.Reading reading) {
		reading.unreadable().forEach(location -> System.out.println("Unreadable location: " + location));
	}

	private record SavedJob(long id, String source, boolean open, List<String> locations, List<String> areas,
			List<String> degrees) {

		// Only the source that saved a job can close or reopen it. Any source can fill in what is missing.
		SavedJob updatedBy(String listingSource, Job listing) {
			boolean nowOpen = source.equals(listingSource) ? listing.open() : open;
			List<String> nowDegrees = degrees.isEmpty() ? names(listing.degrees()) : degrees;
			List<String> nowLocations = locations;
			List<String> nowAreas = areas;
			if (areas.isEmpty() && listing.open()) {
				Set<Area> readable = Areas.read(listing.locations()).areas();
				if (!readable.isEmpty()) {
					nowLocations = listing.locations();
					nowAreas = names(readable);
				}
			}
			return new SavedJob(id, source, nowOpen, nowLocations, nowAreas, nowDegrees);
		}
	}
}
