package com.interndrops.backend.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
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

import com.interndrops.backend.email.ResendClient;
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
			{"paused":false,"instantAlerts":false,"preferences":%s}""".formatted(PREFERENCES);

	private static final String STORED = USER.replaceFirst("\\{", "{\"email\":\"a@b.com\",");

	private static final Pattern CODE = Pattern.compile("\\b\\d{6}\\b");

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

	// Mocked so that no test can send a real email.
	@MockitoBean
	ResendClient resend;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	UserRepository users;

	@Autowired
	EmailCodeRepository emailCodes;

	@Autowired
	JobRepository jobs;

	@Autowired
	JsonMapper jsonMapper;

	@LocalServerPort
	int port;

	private final HttpClient http = HttpClient.newHttpClient();

	@BeforeEach
	void empty() {
		when(resend.send(any(), any(), any())).thenReturn(ResendClient.Result.SENT);
		jdbc.update("DELETE FROM email_codes");
		jdbc.update("DELETE FROM edit_passes");
		jdbc.update("DELETE FROM users");
		jdbc.update("DELETE FROM jobs");
	}

	@Test
	void aRightCodeGivesAPassThatCreatesTheUser() throws Exception {
		JsonNode checked = confirm("a@b.com");
		assertThat(checked.get("user").isNull()).isTrue();

		HttpResponse<String> created = post(checked.get("pass").asString(), USER);

		assertThat(created.statusCode()).isEqualTo(201);
		assertThat(json(created.body())).isEqualTo(json(STORED));
		assertThat(confirm("a@b.com").get("user")).isEqualTo(json(STORED));
		assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE taste IS NULL", Integer.class)).isOne();
	}

	@Test
	void storesOnlyTheHashOfAPassAndEndsItAfter30Minutes() throws Exception {
		String pass = pass("a@b.com");

		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM edit_passes WHERE token_hash = sha256(convert_to(?, 'UTF8'))
				AND expires_at BETWEEN now() + interval '29 minutes' AND now() + interval '30 minutes'""",
				Integer.class, pass)).isOne();

		jdbc.update("UPDATE edit_passes SET expires_at = now()");

		assertThat(post(pass, USER).statusCode()).isEqualTo(401);
		assertThat(countUsers()).isZero();
	}

	@Test
	void countsWrongCodesAndRefusesTheRightOneAfterFive() throws Exception {
		String id = requestCode("a@b.com");
		String code = sentCode();

		for (int triesLeft = 4; triesLeft > 0; triesLeft--) {
			HttpResponse<String> wrong = check(id, wrong(code));
			assertBadRequest(wrong, "code");
			assertThat(json(wrong.body()).get("triesLeft").asInt()).isEqualTo(triesLeft);
		}
		HttpResponse<String> fifth = check(id, wrong(code));
		HttpResponse<String> right = check(id, code);

		assertThat(fifth.statusCode()).isEqualTo(410);
		assertThat(right.statusCode()).isEqualTo(410);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM edit_passes", Integer.class)).isZero();
	}

	@Test
	void acceptsTheRightCodeOnTheLastTry() throws Exception {
		String id = requestCode("a@b.com");
		String code = sentCode();
		for (int i = 0; i < 4; i++) {
			check(id, wrong(code));
		}

		assertThat(check(id, code).statusCode()).isEqualTo(200);
	}

	@Test
	void countsSimultaneousWrongCodesOneByOne() throws Exception {
		String id = requestCode("a@b.com");
		HttpRequest request = checkRequest(id, wrong(sentCode()));

		List<CompletableFuture<HttpResponse<String>>> responses = IntStream.range(0, 10)
				.mapToObj(i -> http.sendAsync(request, HttpResponse.BodyHandlers.ofString())).toList();

		assertThat(responses).extracting(response -> response.join().statusCode())
				.containsExactlyInAnyOrder(400, 400, 400, 400, 410, 410, 410, 410, 410, 410);
		assertThat(tries()).isEqualTo(5);
	}

	@Test
	void givesOneAnswerForExpiredUsedAndUnknownCodes() throws Exception {
		String used = requestCode("a@b.com");
		String usedCode = sentCode();
		assertThat(check(used, usedCode).statusCode()).isEqualTo(200);
		HttpResponse<String> usedTwice = check(used, usedCode);

		String expired = requestCode("c@d.com");
		jdbc.update("UPDATE email_codes SET created_at = now() - interval '10 minutes' WHERE email = 'c@d.com'");
		HttpResponse<String> late = check(expired, sentCode());

		HttpResponse<String> unknown = check("00000000-0000-0000-0000-000000000000", "012345");

		assertThat(List.of(usedTwice, late, unknown)).extracting(HttpResponse::statusCode).containsOnly(410);
		assertThat(List.of(usedTwice, late, unknown))
				.extracting(response -> json(response.body()).get("detail").asString())
				.doesNotContainNull().containsOnly(json(unknown.body()).get("detail").asString());
		assertThat(jdbc.queryForObject("SELECT count(*) FROM edit_passes", Integer.class)).isOne();
	}

	@Test
	void aCodeWorksOnlyForItsOwnRequest() throws Exception {
		String first = requestCode("a@b.com");
		String firstCode = sentCode();
		String second = requestCode("c@d.com");
		if (firstCode.equals(sentCode())) {
			return;
		}

		assertBadRequest(check(second, firstCode), "code");
		assertThat(check(first, firstCode).statusCode()).isEqualTo(200);
	}

	@ParameterizedTest
	@ValueSource(strings = { "{\"code\":\"12345\"}", "{\"code\":\"1234567\"}", "{\"code\":\"12345a\"}", "{\"code\":123456}",
			"{}" })
	void aCodeThatIsNotSixDigitsUsesNoTry(String body) throws Exception {
		String id = requestCode("a@b.com");

		assertBadRequest(send(request("/email-codes/" + id + "/check", "POST", null, body)), "code");
		assertThat(tries()).isZero();
	}

	@Test
	void answersNewAndExistingEmailsTheSame() throws Exception {
		post(pass("a@b.com"), USER);

		HttpResponse<String> existing = postEmail("a@b.com");
		HttpResponse<String> unused = postEmail("c@d.com");

		assertThat(List.of(existing, unused)).allSatisfy(response -> {
			assertThat(response.statusCode()).isEqualTo(201);
			assertThat(json(response.body()).propertyNames()).containsExactly("id");
		});
	}

	@Test
	void aFailedSendLeavesNoCodeBehind() throws Exception {
		when(resend.send(any(), any(), any())).thenReturn(ResendClient.Result.FAILED);

		assertThat(postEmail("a@b.com").statusCode()).isEqualTo(502);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM email_codes", Integer.class)).isZero();
	}

	@Test
	void anAddressThatResendRejectsIsABadRequest() throws Exception {
		when(resend.send(any(), any(), any())).thenReturn(ResendClient.Result.BAD_ADDRESS);

		assertBadRequest(postEmail("a@b..com"), "email");
		assertThat(jdbc.queryForObject("SELECT count(*) FROM email_codes", Integer.class)).isZero();
	}

	@Test
	void aRestartEndsOpenCodesButNotPasses() throws Exception {
		String pass = pass("a@b.com");
		String id = requestCode("a@b.com");

		EmailCodeRepository restarted = new EmailCodeRepository(jdbc);

		assertThat(restarted.check(UUID.fromString(id), sentCode(), "unused"))
				.isEqualTo(new EmailCodeRepository.Check.Dead());
		assertThat(restarted.emailFor(pass)).hasValue("a@b.com");
	}

	@Test
	void deletesOnlyExpiredCodesAndPasses() throws Exception {
		String livePass = pass("a@b.com");
		String liveCode = requestCode("a@b.com");
		String code = sentCode();
		pass("old@b.com");
		jdbc.update("UPDATE email_codes SET created_at = now() - interval '10 minutes' WHERE email = 'old@b.com'");
		jdbc.update("UPDATE edit_passes SET expires_at = now() WHERE email = 'old@b.com'");

		emailCodes.deleteExpired();

		assertThat(jdbc.queryForList("SELECT email FROM email_codes UNION SELECT email FROM edit_passes", String.class))
				.containsExactly("a@b.com");
		assertThat(check(liveCode, code).statusCode()).isEqualTo(200);
		assertThat(post(livePass, USER).statusCode()).isEqualTo(201);
	}

	@ParameterizedTest
	@ValueSource(strings = { "ab.com", "nobody", "", "a@b.com,c@d.com", "a@b.com;c", "<a@b.com>", "a:b@c.com",
			"(a)@b.com", "[a]@b.com", "a\\\\b@c.com", "\\\"a\\\"@b.com", "a b@c.com", "a@b.com\\nc" })
	void refusesBadEmailsAndSendsNothing(String email) throws Exception {
		assertBadRequest(postEmail(email), "email");
		verify(resend, never()).send(any(), any(), any());
	}

	@Test
	void normalizesTheEmailDefaultsFlagsAndDropsRepeats() throws Exception {
		HttpResponse<String> created = post(pass("  A+x@B.com "), """
				{"preferences":{"categories":["QUANT","QUANT"],"areas":[],"terms":[],
				"degrees":[],"companySizes":[],"graduationDate":null}}""");

		verify(resend).send(eq("a+x@b.com"), any(), any());
		assertThat(json(created.body())).isEqualTo(json("""
				{"email":"a+x@b.com","paused":false,"instantAlerts":false,"preferences":{"categories":["QUANT"],
				"areas":[],"terms":[],"degrees":[],"companySizes":[],"graduationDate":null}}"""));
	}

	@Test
	void refusesATakenEmailWithoutChangingOrRevealingTheUser() throws Exception {
		String pass = pass("a@b.com");
		post(pass, USER);

		HttpResponse<String> second = post(pass, USER.replace("SOFTWARE", "QUANT"));

		assertThat(second.statusCode()).isEqualTo(409);
		assertThat(second.body()).doesNotContain("SOFTWARE", "preferences");
		assertThat(stored()).isEqualTo(json(STORED));
	}

	@Test
	void letsOneOfTwoSimultaneousSignUpsWin() throws Exception {
		HttpRequest request = request("/users", "POST", pass("a@b.com"), USER);
		List<CompletableFuture<HttpResponse<String>>> responses = List.of(
				http.sendAsync(request, HttpResponse.BodyHandlers.ofString()),
				http.sendAsync(request, HttpResponse.BodyHandlers.ofString()));

		assertThat(responses).extracting(response -> response.join().statusCode()).containsExactlyInAnyOrder(201, 409);
	}

	@Test
	void patchChangesOnlyWhatIsSent() throws Exception {
		String pass = pass("a@b.com");
		post(pass, USER);

		JsonNode paused = json(patch(pass, "{\"paused\":true}").body());
		assertThat(paused).isEqualTo(json(STORED.replace("\"paused\":false", "\"paused\":true")));

		patch(pass, "{\"instantAlerts\":true}");
		HttpResponse<String> replaced = patch(pass, "{\"preferences\":%s}".formatted("""
				{"categories":["HARDWARE"],"areas":[],"terms":[],"degrees":[],"companySizes":["MID"],
				"graduationDate":null}"""));

		assertThat(replaced.statusCode()).isEqualTo(200);
		assertThat(json(replaced.body())).isEqualTo(json("""
				{"email":"a@b.com","paused":true,"instantAlerts":true,"preferences":{"categories":["HARDWARE"],
				"areas":[],"terms":[],"degrees":[],"companySizes":["MID"],"graduationDate":null}}"""));
		assertThat(stored()).isEqualTo(json(replaced.body()));
	}

	@Test
	void patchNeedsAnExistingUser() throws Exception {
		assertThat(patch(pass("a@b.com"), "{\"paused\":true}").statusCode()).isEqualTo(404);
	}

	@Test
	void aPassForOneEmailCannotChangeAnother() throws Exception {
		post(pass("a@b.com"), USER);
		String other = pass("c@d.com");

		HttpResponse<String> patched = send(request("/users?email=a@b.com", "PATCH", other,
				"{\"email\":\"a@b.com\",\"paused\":true}"));
		HttpResponse<String> created = post(other, STORED);

		assertThat(patched.statusCode()).isEqualTo(404);
		assertThat(json(created.body()).get("email").asString()).isEqualTo("c@d.com");
		assertThat(stored()).isEqualTo(json(STORED));
	}

	@Test
	void refusesRequestsWithoutAValidPassAndChangesNothing() throws Exception {
		post(pass("a@b.com"), USER);

		for (String pass : Arrays.asList(null, "", "wrong")) {
			assertThat(post(pass, STORED.replace("a@b.com", "c@d.com")).statusCode()).isEqualTo(401);
			assertThat(patch(pass, "{\"paused\":true}").statusCode()).isEqualTo(401);
		}

		assertThat(countUsers()).isOne();
		assertThat(stored()).isEqualTo(json(STORED));
	}

	@Test
	void usersCannotBeRead() throws Exception {
		assertThat(send(request("/users?email=a@b.com", "GET", pass("a@b.com"), null)).statusCode()).isEqualTo(405);
	}

	// Each row replaces one piece of a valid body with a bad one.
	@ParameterizedTest
	@CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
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
		assertBadRequest(post(pass("a@b.com"), USER.replace(good, bad)), field);
		assertThat(countUsers()).isZero();
	}

	@ParameterizedTest
	@ValueSource(strings = { "{", "", "[]", "{}", "{\"email\":\"c@d.com\"}", "{\"pause\":true}" })
	void rejectsBrokenOrEmptyPatches(String body) throws Exception {
		String pass = pass("a@b.com");
		post(pass, USER);

		assertBadRequest(patch(pass, body), "body");
		assertThat(stored()).isEqualTo(json(STORED));
	}

	@Test
	void reportsBrokenJson() throws Exception {
		assertBadRequest(post(pass("a@b.com"), "{"), "body");
		assertBadRequest(send(request("/email-codes", "POST", null, "{")), "body");
		assertBadRequest(send(request("/email-codes", "POST", null, "[]")), "body");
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
		post(pass("a@b.com"), USER.replace("[\"NY\",\"REMOTE\"]", "[\"" + area + "\"]"));
		Preferences saved = users.find("a@b.com").orElseThrow().preferences();

		JobFilter filter = new JobFilter(saved.categories(), saved.areas(), saved.degrees(), saved.terms());

		assertThat(jobs.findRecent(filter, null)).extracting(JobView::applyUrl)
				.containsExactlyInAnyOrder(expected.split(" "));
	}

	@Test
	void databaseKeepsOneLowercaseEmailAndOneSetOfPreferences() throws Exception {
		post(pass("a@b.com"), USER);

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

	private String requestCode(String email) throws Exception {
		return json(postEmail(email).body()).get("id").asString();
	}

	private String sentCode() {
		ArgumentCaptor<String> text = ArgumentCaptor.captor();
		verify(resend, atLeastOnce()).send(any(), any(), text.capture());
		Matcher code = CODE.matcher(text.getValue());
		assertThat(code.find()).isTrue();
		return code.group();
	}

	private static String wrong(String code) {
		return code.equals("000000") ? "000001" : "000000";
	}

	private JsonNode confirm(String email) throws Exception {
		return json(check(requestCode(email), sentCode()).body());
	}

	private String pass(String email) throws Exception {
		return confirm(email).get("pass").asString();
	}

	private JsonNode stored() throws Exception {
		return confirm("a@b.com").get("user");
	}

	private int tries() {
		return jdbc.queryForObject("SELECT tries FROM email_codes", Integer.class);
	}

	private int countUsers() {
		return jdbc.queryForObject("SELECT count(*) FROM users", Integer.class);
	}

	private HttpResponse<String> postEmail(String email) throws Exception {
		return send(request("/email-codes", "POST", null, "{\"email\":\"" + email + "\"}"));
	}

	private HttpResponse<String> check(String id, String code) throws Exception {
		return send(checkRequest(id, code));
	}

	private HttpRequest checkRequest(String id, String code) {
		return request("/email-codes/" + id + "/check", "POST", null, "{\"code\":\"" + code + "\"}");
	}

	private HttpResponse<String> post(String pass, String body) throws Exception {
		return send(request("/users", "POST", pass, body));
	}

	private HttpResponse<String> patch(String pass, String body) throws Exception {
		return send(request("/users", "PATCH", pass, body));
	}

	private HttpRequest request(String path, String method, String pass, String body) {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
				.header("Content-Type", "application/json")
				.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
						: HttpRequest.BodyPublishers.ofString(body));
		if (pass != null) {
			request.header("Authorization", "Bearer " + pass);
		}
		return request.build();
	}

	private HttpResponse<String> send(HttpRequest request) throws Exception {
		return http.send(request, HttpResponse.BodyHandlers.ofString());
	}
}
