package com.interndrops.backend.job;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ApplyUrlsTest {

	@ParameterizedTest
	@CsvSource({
			"https://a.test/job?utm_source=x,                  https://a.test/job",
			"https://a.test/job?UTM_Medium=x&gh_src=y,         https://a.test/job",
			"https://a.test/job?gh_jid=1&utm_source=x&lang=en, https://a.test/job?gh_jid=1&lang=en",
			"https://a.test/job?source=x&jobId=2#apply,        https://a.test/job?jobId=2#apply",
			"https://a.test/job?lever-source=x#/a?utm_id=1,    https://a.test/job#/a?utm_id=1",
			"https://a.test/job?gh_jid=1,                      https://a.test/job?gh_jid=1",
			"https://a.test/job?q=a%20b&flag,                  https://a.test/job?q=a%20b&flag",
			"https://a.test/job/,                              https://a.test/job/",
	})
	void stripsOnlyTrackingParameters(String url, String expected) {
		assertEquals(expected, ApplyUrls.stripTracking(url));
	}
}
