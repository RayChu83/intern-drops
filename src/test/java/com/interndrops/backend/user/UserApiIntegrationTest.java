package com.interndrops.backend.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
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
import org.testcontainers.utility.DockerImageName;

import com.interndrops.backend.job.JobFilter;
import com.interndrops.backend.job.JobQueue;
import com.interndrops.backend.job.JobRepository;
import com.interndrops.backend.job.JobSource;
import com.interndrops.backend.job.JobView;
import com.interndrops.backend.job.SaveJobs;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@DirtiesContext
class UserApiIntegrationTest {

	private static final String PREFERENCES = """
			{"categories":["SOFTWARE"],"areas":["NY","REMOTE"],"terms":["Summer 2027"],
			"degrees":["BACHELORS"],"companySizes":["LARGE","MID","EARLY"],"graduationDate":"2028-05"}""";

	private static final String USER = """
			{"email":"a@b.com","paused":false,"instantAlerts":false,"preferences":%s}""".formatted(PREFERENCES);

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
	UserRepository users;

	@Autowired
	JobRepository jobs;

	@Autowired
	JsonMapper jsonMapper;

	@LocalServerPort
	int port;

	private final HttpClient http = HttpClient.newHttpClient();

	@BeforeEach
	void empty() {
		jdbc.update("DELETE FROM users");
		jdbc.update("DELETE FROM jobs");
	}

	@Test
	void storesAUserAndReturnsTheSameOne() throws Exception {
		HttpResponse<String> created = post(USER);

		assertThat(created.statusCode()).isEqualTo(201);
		assertThat(json(created.body())).isEqualTo(json(USER));
		assertThat(json(get("a@b.com").body())).isEqualTo(json(USER));
		assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE taste IS NULL", Integer.class)).isOne();
	}

	@Test
	void defaultsFlagsNormalizesTheEmailAndDropsRepeats() throws Exception {
		HttpResponse<String> created = post("""
				{"email":"  A@B.com ","preferences":{"categories":["QUANT","QUANT"],"areas":[],"terms":[],
				"degrees":[],"companySizes":[],"graduationDate":null}}""");

		assertThat(json(created.body())).isEqualTo(json("""
				{"email":"a@b.com","paused":false,"instantAlerts":false,"preferences":{"categories":["QUANT"],
				"areas":[],"terms":[],"degrees":[],"companySizes":[],"graduationDate":null}}"""));
		assertThat(get("%20A@B.COM").statusCode()).isEqualTo(200);
	}

	@Test
	void refusesATakenEmailWithoutChangingOrRevealingTheUser() throws Exception {
		post(USER);

		HttpResponse<String> second = post(USER.replace("a@b.com", " A@B.COM").replace("SOFTWARE", "QUANT"));

		assertThat(second.statusCode()).isEqualTo(409);
		assertThat(second.body()).doesNotContain("SOFTWARE", "preferences");
		assertThat(json(get("a@b.com").body())).isEqualTo(json(USER));
	}

	@Test
	void letsOneOfTwoSimultaneousSignUpsWin() {
		HttpRequest request = request("/users", "POST", USER);
		List<CompletableFuture<HttpResponse<String>>> responses = List.of(
				http.sendAsync(request, HttpResponse.BodyHandlers.ofString()),
				http.sendAsync(request, HttpResponse.BodyHandlers.ofString()));

		assertThat(responses).extracting(response -> response.join().statusCode()).containsExactlyInAnyOrder(201, 409);
	}

	@Test
	void patchChangesOnlyWhatIsSent() throws Exception {
		post(USER);

		JsonNode paused = json(patch("a@b.com", "{\"paused\":true}").body());
		assertThat(paused).isEqualTo(json(USER.replace("\"paused\":false", "\"paused\":true")));

		patch("a@b.com", "{\"instantAlerts\":true}");
		HttpResponse<String> replaced = patch("a@b.com", "{\"preferences\":%s}".formatted("""
				{"categories":["HARDWARE"],"areas":[],"terms":[],"degrees":[],"companySizes":["MID"],
				"graduationDate":null}"""));

		assertThat(replaced.statusCode()).isEqualTo(200);
		assertThat(json(replaced.body())).isEqualTo(json("""
				{"email":"a@b.com","paused":true,"instantAlerts":true,"preferences":{"categories":["HARDWARE"],
				"areas":[],"terms":[],"degrees":[],"companySizes":["MID"],"graduationDate":null}}"""));
		assertThat(json(get("a@b.com").body())).isEqualTo(json(replaced.body()));
	}

	@Test
	void handlesUnknownEmailsAndPlusSigns() throws Exception {
		assertThat(get("a@b.com").statusCode()).isEqualTo(404);
		assertThat(patch("a@b.com", "{\"paused\":true}").statusCode()).isEqualTo(404);

		post(USER.replace("a@b.com", "a+x@b.com"));

		assertThat(get("a%2Bx@b.com").statusCode()).isEqualTo(200);
		assertThat(patch("a%2Bx@b.com", "{\"paused\":true}").statusCode()).isEqualTo(200);
	}

	// Each row replaces one piece of a valid body with a bad one.
	@ParameterizedTest
	@CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
			"a@b.com"              | "ab.com"           | email
			"a@b.com"              | null               | email
			"paused":false         | "paused":"yes"     | paused
			"instantAlerts":false  | "instantAlerts":1  | instantAlerts
			["SOFTWARE"]           | []                 | categories
			["SOFTWARE"]           | ["OTHER"]          | categories
			["SOFTWARE"]           | [null]             | categories
			["NY","REMOTE"]        | [0]                | areas
			["NY","REMOTE"]        | null               | areas
			["Summer 2027"]        | ["2027"]           | terms
			["BACHELORS"]          | ["BS"]             | degrees
			["LARGE","MID","EARLY"] | ["HUGE"]          | companySizes
			"2028-05"              | "2028-13"          | graduationDate
			"2028-05"              | "0000-01"          | graduationDate
			""")
	void rejectsBadInputAndSavesNothing(String good, String bad, String field) throws Exception {
		assertBadRequest(post(USER.replace(good, bad)), field);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM users", Integer.class)).isZero();
	}

	@ParameterizedTest
	@ValueSource(strings = { "{", "", "[]", "{}", "{\"email\":\"c@d.com\"}", "{\"pause\":true}" })
	void rejectsBrokenOrEmptyPatches(String body) throws Exception {
		post(USER);

		assertBadRequest(patch("a@b.com", body), "body");
		assertThat(json(get("a@b.com").body())).isEqualTo(json(USER));
	}

	@Test
	void reportsBrokenJsonAndBadEmailParameters() throws Exception {
		assertBadRequest(post("{"), "body");
		assertBadRequest(send(request("/users", "GET", null)), "email");
		assertBadRequest(get("nobody"), "email");
		assertBadRequest(patch("nobody", "{\"paused\":true}"), "email");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			NY     | ny us
			REMOTE | us remote
			US     | ny wa us remote
			OTHER  | abroad
			""")
	void savedAreasFilterJobs(String area, String expected) throws Exception {
		for (String job : List.of("ny NY", "wa WA", "us US", "remote REMOTE", "abroad OTHER")) {
			String[] parts = job.split(" ");
			jdbc.update("""
					INSERT INTO jobs (apply_url, company, title, category, areas, source)
					VALUES (?, 'c', 't', 'SOFTWARE', ARRAY[?], 'test')""", parts[0], parts[1]);
		}
		post(USER.replace("[\"NY\",\"REMOTE\"]", "[\"" + area + "\"]"));
		Preferences saved = users.find("a@b.com").orElseThrow().preferences();

		JobFilter filter = new JobFilter(saved.categories(), saved.areas(), saved.degrees(), saved.terms());

		assertThat(jobs.findRecent(filter, null)).extracting(JobView::applyUrl)
				.containsExactlyInAnyOrder(expected.split(" "));
	}

	@Test
	void databaseKeepsOneLowercaseEmailAndOneSetOfPreferences() throws Exception {
		post(USER);

		assertThatThrownBy(() -> jdbc.update("INSERT INTO preferences (user_id) SELECT id FROM users"))
				.hasMessageContaining("preferences_pkey");
		assertThatThrownBy(() -> jdbc.update("INSERT INTO users (email) VALUES ('a@b.com')"))
				.hasMessageContaining("users_email_key");
		assertThatThrownBy(() -> jdbc.update("INSERT INTO users (email) VALUES ('C@d.com')"))
				.hasMessageContaining("users_email_check");
	}

	private void assertBadRequest(HttpResponse<String> response, String field) {
		assertThat(response.statusCode()).isEqualTo(400);
		assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
		assertThat(json(response.body()).get("field").asString()).isEqualTo(field);
	}

	private JsonNode json(String text) {
		return jsonMapper.readTree(text);
	}

	private HttpResponse<String> get(String email) throws Exception {
		return send(request("/users?email=" + email, "GET", null));
	}

	private HttpResponse<String> post(String body) throws Exception {
		return send(request("/users", "POST", body));
	}

	private HttpResponse<String> patch(String email, String body) throws Exception {
		return send(request("/users?email=" + email, "PATCH", body));
	}

	private HttpRequest request(String path, String method, String body) {
		return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
				.header("Content-Type", "application/json")
				.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
						: HttpRequest.BodyPublishers.ofString(body))
				.build();
	}

	private HttpResponse<String> send(HttpRequest request) throws Exception {
		return http.send(request, HttpResponse.BodyHandlers.ofString());
	}
}
