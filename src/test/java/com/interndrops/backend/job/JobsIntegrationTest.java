package com.interndrops.backend.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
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

	@LocalServerPort
	int port;

	private final HttpClient http = HttpClient.newHttpClient();

	@BeforeEach
	void empty() {
		jdbc.update("DELETE FROM jobs");
		jdbc.update("DELETE FROM sources");
	}

	@Test
	void returnsEverySavedFieldAndNoDescription() throws Exception {
		insert("a", "SOFTWARE", "{NYC}", "{BACHELORS}", "{Summer 2027}", 100);
		jdbc.update("UPDATE jobs SET description = 'long text', locations = '{NYC}'");

		JsonNode job = ok("{}").get(0);

		assertThat(job.propertyNames()).containsExactly("id", "applyUrl", "company", "title", "category",
				"locations", "areas", "degrees", "terms", "postedAt");
		assertThat(job.get("applyUrl").asString()).isEqualTo("a");
		assertThat(job.get("areas").get(0).asString()).isEqualTo("NYC");
		assertThat(job.get("degrees").get(0).asString()).isEqualTo("BACHELORS");
		assertThat(job.get("postedAt").asString()).isEqualTo("1970-01-01T00:01:40Z");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			{"categories":["SOFTWARE"]}                                   | match unstated
			{"categories":["SOFTWARE","QUANT"]}                           | match unstated other
			{"areas":["NYC"]}                                             | match unstated
			{"areas":["NYC","SEATTLE"]}                                   | match unstated other
			{"degrees":["BACHELORS"]}                                     | match unstated
			{"degrees":["BACHELORS","PHD"]}                               | match unstated other
			{"terms":["Summer 2027"]}                                     | match unstated
			{"terms":["Summer 2027","Fall 2026"]}                         | match unstated other
			{"categories":["SOFTWARE"],"areas":["SEATTLE"]}               | unstated
			{"categories":["QUANT"],"areas":["SEATTLE"],"degrees":["PHD"],"terms":["Fall 2026"]} | unstated other
			{}                                                            | match unstated other
			{"areas":[],"terms":null}                                     | match unstated other
			""")
	void filters(String filter, String expected) throws Exception {
		insert("match", "SOFTWARE", "{NYC}", "{BACHELORS}", "{Summer 2027}", 3);
		insert("unstated", null, null, "{}", "{}", 2);
		insert("other", "QUANT", "{SEATTLE}", "{PHD}", "{Fall 2026}", 1);

		assertThat(urls(filter)).containsExactly(expected.split(" "));
	}

	@Test
	void treatsOtherCategoryEmptyAreasAndNotApplicableTermAsUnstated() throws Exception {
		insert("a", "OTHER", "{}", "{}", "{N/A}", 1);

		assertThat(urls("""
				{"categories":["QUANT"],"areas":["NYC"],"degrees":["MBA"],"terms":["Fall 2030"]}"""))
				.containsExactly("a");
	}

	@Test
	void returnsAnEmptyArrayWhenNothingMatches() throws Exception {
		insert("a", "SOFTWARE", "{NYC}", "{}", "{}", 1);

		assertThat(urls("{\"areas\":[\"BOSTON\"]}")).isEmpty();
	}

	@Test
	void returnsTheNewest25WithUndatedJobsLast() throws Exception {
		insert("undated", null, null, "{}", "{}", null);
		IntStream.range(0, 20).forEach(i -> insert("job" + i, null, null, "{}", "{}", i));
		insert("tie-first", null, null, "{}", "{}", 100);
		insert("tie-second", null, null, "{}", "{}", 100);

		List<String> all = urls("{}");
		assertThat(all).startsWith("tie-second", "tie-first", "job19").endsWith("job0", "undated");

		IntStream.range(20, 30).forEach(i -> insert("job" + i, null, null, "{}", "{}", i));

		assertThat(urls("{}")).hasSize(25).startsWith("tie-second", "tie-first", "job29").endsWith("job7");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			{"areas":["NY"]}             | areas must be a list of: NYC, SF_BAY
			{"categories":["software"]}  | categories must be a list of: SOFTWARE
			{"degrees":["BS"]}           | degrees must be a list of: ASSOCIATES
			{"areas":[0]}                | areas must be a list of
			{"areas":["0"]}              | areas must be a list of
			{"areas":[null]}             | areas must be a list of
			{"areas":"NYC"}              | areas must be a list of
			{"terms":[null]}             | terms must be a list like
			{"terms":["summer 2027"]}    | terms must be a list like
			{"terms":["N/A"]}            | terms must be a list like
			{"terms":[2027]}             | terms must be a list like
			{"category":["SOFTWARE"]}    | Unknown field "category". Accepted fields: categories
			{"areas":                    | Malformed JSON
			{"areas":[NYC]}              | Malformed JSON
			{} {}                        | The body must be one JSON object
			[]                           | The body must be one JSON object
			null                         | The body must be a JSON object
			''                           | A JSON body is required
			""")
	void rejectsBadInput(String body, String detail) throws Exception {
		insert("a", "SOFTWARE", "{NYC}", "{}", "{}", 1);

		HttpResponse<String> response = send("QUERY", body);

		assertThat(response.statusCode()).isEqualTo(400);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(jsonMapper.readTree(response.body()).get("detail").asString()).startsWith(detail);
		assertThat(response.body()).doesNotContain("com.interndrops", "java.");
	}

	@Test
	void answersOnlyTheQueryMethod() throws Exception {
		assertThat(send("GET", "").statusCode()).isEqualTo(405);
		assertThat(send("POST", "{}").statusCode()).isEqualTo(405);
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
	void treatsAnIncompleteDegreeAsUnstated() throws Exception {
		repository.saveNew(SOURCE, parse(
				listing("unknown", true, "NYC", "\"Incomplete\""),
				listing("partly", true, "NYC", "\"Incomplete\",\"PhD\"")));

		assertThat(urls("{\"degrees\":[\"BACHELORS\"]}")).containsExactly("unknown");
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

	private HttpResponse<String> send(String method, String body) throws IOException, InterruptedException {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/jobs"))
				.header("Content-Type", "application/json")
				.method(method, HttpRequest.BodyPublishers.ofString(body))
				.build();
		return http.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private JsonNode ok(String body) throws Exception {
		HttpResponse<String> response = send("QUERY", body);
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return jsonMapper.readTree(response.body());
	}

	private List<String> urls(String filter) throws Exception {
		List<String> urls = new ArrayList<>();
		ok(filter).forEach(job -> urls.add(job.get("applyUrl").asString()));
		return urls;
	}
}
