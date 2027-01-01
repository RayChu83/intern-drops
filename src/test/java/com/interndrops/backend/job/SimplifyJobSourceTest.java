package com.interndrops.backend.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class SimplifyJobSourceTest {

	private static final String GOOD = """
			{"url":"good","company_name":"c","title":"t","category":"Software","locations":[],"terms":[],
			"date_posted":1,"active":true,"is_visible":true}""";

	private final SimplifyJobSource source = new SimplifyJobSource(JsonMapper.builder().build());

	@ParameterizedTest
	@ValueSource(strings = {
			"null",
			"\"text\"",
			"{}",
	})
	void skipsAnEntryThatIsNotAListing(String bad) {
		assertThat(parse(bad, GOOD)).extracting(Job::applyUrl).containsExactly("good");
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"\"url\":\"good\"|\"url\":null",
			"\"url\":\"good\"|\"url\":\" \"",
			"\"company_name\":\"c\"|\"company_name\":7",
			"\"title\":\"t\",|",
			"\"locations\":[]|\"locations\":\"Remote\"",
			"\"locations\":[]|\"locations\":[null]",
			"\"terms\":[],|",
			"\"date_posted\":1|\"date_posted\":\"1\"",
			"\"date_posted\":1|\"date_posted\":null",
			"\"active\":true|\"active\":[]",
	})
	void skipsOnlyTheEntryWithABadField(String change) {
		String[] replacement = change.split("\\|", -1);
		String bad = GOOD.replace(replacement[0], replacement[1]);

		assertThat(bad).isNotEqualTo(GOOD);
		assertThat(parse(bad, GOOD)).extracting(Job::applyUrl).containsExactly("good");
	}

	@Test
	void failsWhenEveryEntryIsBad() {
		assertThatThrownBy(() -> parse("{}", "{}")).isInstanceOf(IllegalStateException.class);
	}

	@Test
	void acceptsAnEmptyFile() {
		assertThat(parse()).isEmpty();
	}

	@Test
	void failsWhenTheFileIsNotAnArray() {
		assertThatThrownBy(() -> source.parse(GOOD)).isInstanceOf(IllegalStateException.class);
	}

	private List<Job> parse(String... entries) {
		return source.parse("[" + String.join(",", entries) + "]");
	}
}
