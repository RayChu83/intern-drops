package com.interndrops.backend.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@DirtiesContext
class JobsIntegrationTest {

	private static final String SOURCE = "test";

	@Container
	@ServiceConnection
	static final PostgreSQLContainer postgres = new PostgreSQLContainer(
			DockerImageName.parse("pgvector/pgvector:1.0.0-pg19-trixie").asCompatibleSubstituteFor("postgres"));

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
		jdbc.update("DELETE FROM seen_links");
	}

	@Test
	void returnsEverySavedFieldAndNoDescription() throws Exception {
		insert("a", "SOFTWARE", "{NY}", "{BACHELORS}", "{Summer 2027}", 100);
		jdbc.update("UPDATE jobs SET description = 'long text', locations = '{NY}'");

		JsonNode job = ok("").get(0);

		assertThat(job.propertyNames()).containsExactly("id", "applyUrl", "company", "title", "category",
				"locations", "areas", "degrees", "terms", "postedAt");
		assertThat(job.get("applyUrl").asString()).isEqualTo("a");
		assertThat(job.get("areas").get(0).asString()).isEqualTo("NY");
		assertThat(job.get("degrees").get(0).asString()).isEqualTo("BACHELORS");
		assertThat(job.get("postedAt").asString()).isEqualTo("1970-01-01T00:01:40Z");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			categories=SOFTWARE                                     | match unstated
			categories=SOFTWARE,QUANT                               | match unstated other
			areas=NY                                                | match unstated
			areas=NY&areas=WA                                       | match unstated other
			degrees=BACHELORS                                       | match unstated
			degrees=BACHELORS,PHD                                   | match unstated other
			terms=Summer 2027                                       | match unstated
			terms=Summer 2027,Fall 2026                             | match unstated other
			categories=SOFTWARE&areas=WA                            | unstated
			categories=QUANT&areas=WA&degrees=PHD&terms=Fall 2026   | unstated other
			''                                                      | match unstated other
			areas=&terms=                                           | match unstated other
			""")
	void filters(String filter, String expected) throws Exception {
		insert("match", "SOFTWARE", "{NY}", "{BACHELORS}", "{Summer 2027}", 3);
		insert("unstated", null, null, "{}", "{}", 2);
		insert("other", "QUANT", "{WA}", "{PHD}", "{Fall 2026}", 1);

		assertThat(urls(filter)).containsExactly(expected.split(" "));
	}

	@Test
	void treatsOtherCategoryEmptyAreasAndNotApplicableTermAsUnstated() throws Exception {
		insert("a", "OTHER", "{}", "{}", "{N/A}", 1);

		assertThat(urls("categories=QUANT&areas=NY&degrees=MBA&terms=Fall 2030"))
				.containsExactly("a");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			CA           | ca us
			NY           | ny us
			DC           | dc us
			PR           | pr us
			VI           | vi us
			REMOTE       | us remote
			US           | ca ny dc pr vi us remote
			OTHER        | other
			OTHER,REMOTE | us remote other
			CA,NY        | ca ny us
			""")
	void widensThePickedAreas(String picked, String expected) throws Exception {
		List<String> saved = List.of("ca", "ny", "dc", "pr", "vi", "us", "remote", "other");
		for (int i = 0; i < saved.size(); i++) {
			String url = saved.get(i);
			insert(url, null, "{" + url.toUpperCase(Locale.ROOT) + "}", "{}", "{}", saved.size() - i);
		}
		assertThat(urls("areas=" + picked)).containsExactly(expected.split(" "));
	}

	@Test
	@ExtendWith(OutputCaptureExtension.class)
	void logsUnreadableLocationsOnlyWhenTheJobIsFirstSaved(CapturedOutput output) {
		List<Job> feed = parse(listing("a", true, "Narnia", ""));

		repository.saveNew(SOURCE, feed);
		repository.saveNew(SOURCE, feed);

		assertThat(output.getOut()).containsOnlyOnce("Unreadable location: Narnia");
	}

	@Test
	void returnsAnEmptyArrayWhenNothingMatches() throws Exception {
		insert("a", "SOFTWARE", "{NY}", "{}", "{}", 1);

		assertThat(urls("areas=MA")).isEmpty();
	}

	@Test
	void returnsTheNewest25WithUndatedJobsLast() throws Exception {
		insert("undated", null, null, "{}", "{}", null);
		IntStream.range(0, 20).forEach(i -> insert("job" + i, null, null, "{}", "{}", i));
		insert("tie-first", null, null, "{}", "{}", 100);
		insert("tie-second", null, null, "{}", "{}", 100);

		List<String> all = urls("");
		assertThat(all).startsWith("tie-second", "tie-first", "job19").endsWith("job0", "undated");

		IntStream.range(20, 30).forEach(i -> insert("job" + i, null, null, "{}", "{}", i));

		assertThat(urls("")).hasSize(25).startsWith("tie-second", "tie-first", "job29").endsWith("job7");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			areas=NYC             | areas must be a list of: AK, AL, AR
			categories=software   | categories must be a list of: SOFTWARE
			degrees=BS            | degrees must be a list of: ASSOCIATES
			areas=0               | areas must be a list of
			terms=summer 2027     | terms must be like
			terms=N/A             | terms must be like
			after=x               | after must be the id
			after=1,2             | after must be the id
			category=SOFTWARE     | Unknown parameter "category". Accepted parameters: categories
			""")
	void rejectsBadInput(String query, String detail) throws Exception {
		HttpResponse<String> response = send("GET", query);

		assertThat(response.statusCode()).isEqualTo(400);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(jsonMapper.readTree(response.body()).get("detail").asString()).startsWith(detail);
		assertThat(response.body()).doesNotContain("com.interndrops", "java.");
	}

	@Test
	void answersOnlyTheGetMethod() throws Exception {
		assertThat(send("QUERY", "").statusCode()).isEqualTo(405);
		assertThat(send("POST", "").statusCode()).isEqualTo(405);
	}

	@Test
	void pagesThroughEveryJobWithoutRepeating() throws Exception {
		IntStream.range(0, 30).forEach(i -> insert("dated" + i, null, null, "{}", "{}", i / 2));
		IntStream.range(0, 30).forEach(i -> insert("undated" + i, null, null, "{}", "{}", null));
		List<String> seen = new ArrayList<>();

		JsonNode page = ok("");
		while (!page.isEmpty()) {
			page.forEach(job -> seen.add(job.get("applyUrl").asString()));
			page = ok("after=" + page.get(page.size() - 1).get("id").asLong());
		}

		assertThat(seen).hasSize(60).doesNotHaveDuplicates();
		assertThat(seen.subList(30, 60)).allMatch(url -> url.startsWith("undated"));
	}

	@Test
	void hidesAJobWhileItsSourceSaysItIsClosed() throws Exception {
		repository.saveNew("owner", parse(listing("a", true, "NYC", "")));

		repository.saveNew("other", parse(listing("a", false, "NYC", "")));
		assertThat(urls("")).containsExactly("a");

		assertThat(repository.saveNew("owner", parse(listing("a", false, "NYC", "")))).isZero();
		assertThat(urls("")).isEmpty();

		repository.saveNew("owner", parse(listing("a", true, "NYC", "")));
		assertThat(urls("")).containsExactly("a");
	}

	@Test
	void keepsALinkOpenWhenOneOfItsListingsIsOpen() throws Exception {
		List<Job> feed = parse(listing("a", true, "NYC", ""), listing("a?utm_source=x", false, "NYC", ""));

		assertThat(repository.saveNew(SOURCE, feed)).isEqualTo(1);
		repository.saveNew(SOURCE, feed.reversed());

		assertThat(urls("")).containsExactly("a");
	}

	@Test
	void rereadsAreasThatNoLongerMatchTheRules() {
		insert("a", null, "{CA}", "{}", "{}", 1);
		jdbc.update("UPDATE jobs SET locations = '{NYC}'");

		assertThat(repository.refreshAreas()).isEqualTo(1);
		assertThat(repository.refreshAreas()).isZero();
		assertThat(jdbc.queryForObject("SELECT areas::text FROM jobs", String.class)).isEqualTo("{NY}");
	}

	@Test
	void savesAreasAndDegreesAndNeverAddsAClosedListing() {
		int added = repository.saveNew(SOURCE, parse(
				listing("open", true, "NYC", "\"Bachelor's\",\"JD\",\"MD\""),
				listing("closed", false, "NYC", "\"PhD\"")));

		assertThat(added).isEqualTo(1);
		assertThat(jdbc.queryForList("SELECT apply_url, areas::text, degrees::text FROM jobs"))
				.containsExactly(Map.of("apply_url", "open", "areas", "{NY}", "degrees", "{BACHELORS,OTHER}"));
	}

	@Test
	void queuesNothingOnTheFirstFetch() {
		fetchAndQueue(listing("a", true, "NYC", ""), listing("b", true, "NYC", ""));

		assertThat(savedUrls()).containsExactlyInAnyOrder("a", "b");
		verifyNoInteractions(jobQueue);
	}

	@Test
	void savesAndQueuesANewOpenLinkOnce() {
		fetchAndQueue(listing("old", true, "NYC", ""));

		fetchAndQueue(listing("old", true, "NYC", ""), listing("new", true, "NYC", ""));
		fetchAndQueue(listing("old", true, "NYC", ""), listing("new?utm_source=x", true, "NYC", ""));

		assertThat(savedUrls()).containsExactlyInAnyOrder("old", "new");
		verify(jobQueue).send(anyLong());
		verify(jobQueue).send(id("new"));
	}

	@Test
	void neverSavesOrQueuesAnEvictedJobAgain() {
		fetchAndQueue(listing("start", true, "NYC", ""));
		fetchAndQueue(listing("start", true, "NYC", ""), listing("a", true, "NYC", ""));
		verify(jobQueue).send(id("a"));
		queuedDaysAgo("a", 31);

		assertThat(repository.evictOld()).isEqualTo(1);
		fetchAndQueue(listing("start", true, "NYC", ""), listing("a", true, "NYC", ""));

		assertThat(savedUrls()).containsExactly("start");
		verify(jobQueue).send(anyLong());
	}

	@Test
	void evictsOnlyJobsQueuedOver30DaysAgoAndRemembersTheirLinks() {
		repository.saveNew(SOURCE, parse(listing("seen", true, "NYC", "")));
		insert("unseen", null, null, "{}", "{}", 1);
		insert("recent", null, null, "{}", "{}", 1);
		insert("unqueued", null, null, "{}", "{}", 1);
		jdbc.update("UPDATE jobs SET first_seen_at = now() - interval '90 days'");
		queuedDaysAgo("seen", 31);
		queuedDaysAgo("unseen", 31);
		queuedDaysAgo("recent", 29);
		jdbc.update("UPDATE jobs SET queued_at = NULL WHERE apply_url = 'unqueued'");

		assertThat(repository.evictOld()).isEqualTo(2);
		assertThat(repository.evictOld()).isZero();

		assertThat(savedUrls()).containsExactlyInAnyOrder("recent", "unqueued");
		assertThat(jdbc.queryForList("SELECT apply_url FROM seen_links", String.class))
				.containsExactlyInAnyOrder("seen", "unseen");
	}

	@Test
	void alertsOnAnOpenedLinkOnlyIfItWasPostedRecentlyWhenSeenClosed() {
		Instant now = Instant.now();
		Instant old = now.minus(Duration.ofDays(31));
		Instant recent = now.minus(Duration.ofDays(29));
		fetchAndQueue(listing("start", true, "NYC", ""));

		fetchAndQueue(listing("old", false, old), listing("recent", false, recent));
		fetchAndQueue(listing("old", true, old), listing("recent", true, recent));

		assertThat(savedUrls()).containsExactlyInAnyOrder("start", "recent");
		verify(jobQueue).send(anyLong());
		verify(jobQueue).send(id("recent"));
	}

	@Test
	void remembersTheLinksOfJobsSavedBeforeSeenLinks() {
		Flyway before = Flyway.configure().configuration(flyway.getConfiguration()).cleanDisabled(false)
				.target("12").load();
		before.clean();
		before.migrate();
		insert("open", null, null, "{}", "{}", 1);
		insert("closed", null, null, "{}", "{}", 1);
		jdbc.update("UPDATE jobs SET open = false WHERE apply_url = 'closed'");

		flyway.migrate();

		assertThat(jdbc.queryForList("SELECT apply_url FROM seen_links", String.class))
				.containsExactlyInAnyOrder("open", "closed");
	}

	@Test
	void treatsAnIncompleteDegreeAsUnstated() throws Exception {
		repository.saveNew(SOURCE, parse(
				listing("unknown", true, "NYC", "\"Incomplete\""),
				listing("partly", true, "NYC", "\"Incomplete\",\"PhD\"")));

		assertThat(urls("degrees=BACHELORS")).containsExactly("unknown");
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

		assertThat(repository.refreshAreas()).isEqualTo(3);
		assertThat(repository.saveNew(SOURCE, feed)).isZero();

		List<Map<String, Object>> filled = filledColumns();
		assertThat(filled).extracting(row -> row.get("apply_url") + " " + row.get("areas") + " " + row.get("degrees"))
				.containsExactly("closed {CA} {PHD}", "open {CA} {MASTERS}", "silent {CA} {}");
		assertThat(jdbc.queryForList("SELECT apply_url FROM jobs WHERE NOT open", String.class))
				.containsExactly("closed");
		assertThat(otherColumns()).isEqualTo(untouched);
		assertThat(repository.findUnqueuedIds()).isEmpty();

		assertThat(repository.refreshAreas()).isZero();
		assertThat(repository.saveNew(SOURCE, parse(listing("open", true, "NYC", "\"MBA\"")))).isZero();
		assertThat(filledColumns()).isEqualTo(filled);
		assertThat(otherColumns()).isEqualTo(untouched);
		verifyNoInteractions(jobQueue);
	}

	@Test
	void refreshesAreasEvenWhenTheFeedFails() {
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

		assertThatThrownBy(() -> new SaveJobs(List.of(failing), repository, jobQueue).run())
				.hasMessage("feed down");

		assertThat(jdbc.queryForObject("SELECT areas::text FROM jobs", String.class)).isEqualTo("{}");
	}

	@Test
	void savesOtherSourcesWhenOneFails() {
		assertThatThrownBy(() -> new SaveJobs(List.of(source("broken", save -> {
			throw new IllegalStateException("feed down");
		}), source("working", save -> save.accept(parse(listing("a", true, "NYC", ""))))), repository, jobQueue).run())
				.hasMessage("feed down");

		assertThat(jdbc.queryForList("SELECT source FROM jobs", String.class)).containsExactly("working");
	}

	@Test
	void takesAReadableLocationFromALaterListing() {
		repository.saveNew("first", parse(listing("a", true, "Narnia", "")));
		repository.saveNew("second", parse(listing("a", true, "NYC", "")));
		repository.saveNew("third", parse(listing("a", true, "SF", "")));
		repository.saveNew("fourth", parse(listing("a", true, "Narnia", "")));

		assertThat(jdbc.queryForList("SELECT locations::text, areas::text, source FROM jobs"))
				.containsExactly(Map.of("locations", "{NYC}", "areas", "{NY}", "source", "first"));
	}

	private static JobSource source(String name, Consumer<Consumer<List<Job>>> fetch) {
		return new JobSource() {
			@Override
			public String name() {
				return name;
			}

			@Override
			public void fetch(Consumer<List<Job>> save) {
				fetch.accept(save);
			}
		};
	}

	private List<Map<String, Object>> filledColumns() {
		return jdbc.queryForList("SELECT apply_url, areas::text, degrees::text FROM jobs ORDER BY apply_url");
	}

	private List<Map<String, Object>> otherColumns() {
		return jdbc.queryForList("SELECT (to_jsonb(jobs) - 'areas' - 'degrees' - 'open')::text AS rest FROM jobs ORDER BY id");
	}

	private List<Job> parse(String... listings) {
		return new SimplifyJobSource(jsonMapper).parse("[" + String.join(",", listings) + "]");
	}

	private static String listing(String url, boolean active, Instant postedAt) {
		return listing(url, active, "NYC", "")
				.replace("\"date_posted\":1,", "\"date_posted\":" + postedAt.getEpochSecond() + ",");
	}

	private static String listing(String url, boolean active, String location, String degrees) {
		return """
				{"url":"%s","company_name":"c","title":"t","category":"Software","locations":["%s"],
				"sponsorship":"Other","terms":["Summer 2027"],"degrees":[%s],"date_posted":1,
				"active":%s,"is_visible":true}""".formatted(url, location, degrees, active);
	}

	// One scheduled run: saves the listings, then queues what is waiting.
	private void fetchAndQueue(String... listings) {
		JobSource source = new JobSource() {
			@Override
			public String name() {
				return SOURCE;
			}

			@Override
			public void fetch(Consumer<List<Job>> save) {
				save.accept(parse(listings));
			}
		};
		new SaveJobs(List.of(source), repository, jobQueue).run();
	}

	private List<String> savedUrls() {
		return jdbc.queryForList("SELECT apply_url FROM jobs", String.class);
	}

	private long id(String url) {
		return jdbc.queryForObject("SELECT id FROM jobs WHERE apply_url = ?", Long.class, url);
	}

	private void queuedDaysAgo(String url, int days) {
		jdbc.update("UPDATE jobs SET queued_at = now() - make_interval(days => ?) WHERE apply_url = ?", days, url);
	}

	private void insert(String url, String category, String areas, String degrees, String terms, Integer postedAt) {
		jdbc.update("""
				INSERT INTO jobs (apply_url, company, title, category, areas, degrees, terms, posted_at, source)
				VALUES (?, 'c', 't', ?, ?::text[], ?::text[], ?::text[], ?, 'test')""",
				url, category, areas, degrees, terms,
				postedAt == null ? null : Timestamp.from(Instant.ofEpochSecond(postedAt)));
	}

	private HttpResponse<String> send(String method, String query) throws IOException, InterruptedException {
		URI uri = URI.create("http://localhost:" + port + "/jobs?" + query.replace(" ", "%20").replace("\"", "%22"));
		HttpRequest request = HttpRequest.newBuilder(uri).method(method, HttpRequest.BodyPublishers.noBody()).build();
		return http.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private JsonNode ok(String query) throws Exception {
		HttpResponse<String> response = send("GET", query);
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return jsonMapper.readTree(response.body());
	}

	private List<String> urls(String query) throws Exception {
		List<String> urls = new ArrayList<>();
		ok(query).forEach(job -> urls.add(job.get("applyUrl").asString()));
		return urls;
	}
}
