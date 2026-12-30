package com.interndrops.backend.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@Testcontainers
@DirtiesContext
class JobsIntegrationTest {

	private static final String SOURCE = "test";

	@Container
	@ServiceConnection
	static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:latest");

	// Mocked so that no test can reach the real queue or the live feed, and no scheduled run changes rows.
	@MockitoBean
	JobQueue jobQueue;

	@MockitoBean
	JobSource jobSource;

	@MockitoBean
	SaveJobs saveJobs;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	JobRepository repository;

	@Autowired
	JsonMapper jsonMapper;

	@Autowired
	Flyway flyway;

	@BeforeEach
	void empty() {
		jdbc.update("DELETE FROM jobs");
		jdbc.update("DELETE FROM sources");
	}

	@Test
	void savesAreasAndDegreesAndNeverAddsAClosedListing() {
		int added = repository.saveNew(SOURCE, parse(
				listing("open", true, "NYC", "\"Bachelor's\",\"JD\",\"MD\""),
				listing("closed", false, "NYC", "\"PhD\"")));

		assertThat(added).isEqualTo(1);
		assertThat(jdbc.queryForList("SELECT apply_url, areas::text, degrees::text FROM jobs"))
				.containsExactly(Map.of("apply_url", "open", "areas", "{NYC}", "degrees", "{BACHELORS,OTHER}"));
	}

	@Test
	void fillsJobsSavedBeforeTheColumnsExisted() {
		Flyway before = Flyway.configure().configuration(flyway.getConfiguration()).cleanDisabled(false)
				.target("7").load();
		before.clean();
		before.migrate();
		for (String url : List.of("open", "closed", "silent")) {
			jdbc.update("""
					INSERT INTO jobs (apply_url, company, title, locations, source, queued_at)
					VALUES (?, 'c', 't', '{SF}', 'test', '2026-01-01T00:00:00Z')""", url);
		}
		jdbc.update("INSERT INTO sources (source) VALUES (?)", SOURCE);
		flyway.migrate();
		List<Map<String, Object>> untouched = otherColumns();
		List<Job> feed = parse(
				listing("open?utm_source=x", true, "NYC", "\"Master's\""),
				listing("closed", false, "NYC", "\"PhD\""),
				listing("silent", true, "NYC", ""),
				listing("never-saved", false, "NYC", "\"PhD\""));

		assertThat(repository.fillAreas()).isEqualTo(3);
		assertThat(repository.saveNew(SOURCE, feed)).isZero();

		List<Map<String, Object>> filled = filledColumns();
		assertThat(filled).extracting(row -> row.get("apply_url") + " " + row.get("areas") + " " + row.get("degrees"))
				.containsExactly("closed {SF_BAY} {PHD}", "open {SF_BAY} {MASTERS}", "silent {SF_BAY} {}");
		assertThat(otherColumns()).isEqualTo(untouched);
		assertThat(repository.findUnqueuedIds()).isEmpty();

		assertThat(repository.fillAreas()).isZero();
		assertThat(repository.saveNew(SOURCE, parse(listing("open", true, "NYC", "\"MBA\"")))).isZero();
		assertThat(filledColumns()).isEqualTo(filled);
		assertThat(otherColumns()).isEqualTo(untouched);
		verifyNoInteractions(jobQueue);
	}

	@Test
	void fillsAreasEvenWhenTheFeedFails() {
		insert("a", null, null, "{}", "{}", 1);
		JobSource failing = new JobSource() {
			@Override
			public String name() {
				return SOURCE;
			}

			@Override
			public void fetch(Consumer<List<Job>> save) {
				throw new IllegalStateException("feed down");
			}
		};

		assertThatThrownBy(() -> new SaveJobs(failing, repository, jobQueue).run())
				.hasMessage("feed down");

		assertThat(jdbc.queryForObject("SELECT areas::text FROM jobs", String.class)).isEqualTo("{}");
	}

	private List<Map<String, Object>> filledColumns() {
		return jdbc.queryForList("SELECT apply_url, areas::text, degrees::text FROM jobs ORDER BY apply_url");
	}

	private List<Map<String, Object>> otherColumns() {
		return jdbc.queryForList("SELECT (to_jsonb(jobs) - 'areas' - 'degrees')::text AS rest FROM jobs ORDER BY id");
	}

	private List<Job> parse(String... listings) {
		return new SimplifyJobSource(jsonMapper).parse("[" + String.join(",", listings) + "]");
	}

	private static String listing(String url, boolean active, String location, String degrees) {
		return """
				{"url":"%s","company_name":"c","title":"t","category":"Software","locations":["%s"],
				"sponsorship":"Other","terms":["Summer 2027"],"degrees":[%s],"date_posted":1,
				"active":%s,"is_visible":true}""".formatted(url, location, degrees, active);
	}

	private void insert(String url, String category, String areas, String degrees, String terms, Integer postedAt) {
		jdbc.update("""
				INSERT INTO jobs (apply_url, company, title, category, areas, degrees, terms, posted_at, source)
				VALUES (?, 'c', 't', ?, ?::text[], ?::text[], ?::text[], ?, 'test')""",
				url, category, areas, degrees, terms,
				postedAt == null ? null : Timestamp.from(Instant.ofEpochSecond(postedAt)));
	}
}
