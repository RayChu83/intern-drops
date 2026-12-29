package com.interndrops.worker;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PageTextTest {

	@Test
	void keepsTheJobAndDropsTheSiteAroundIt() {
		assertThat(PageText.description(SavedPages.document("page-text"))).get().asString()
				.contains("Software Engineer Intern on the Telemetry team", "\nDesign, test and ship")
				.doesNotContain("Our teams", "Copyright", "tracking code", "Similar jobs", "talent community");
	}

	@Test
	void readsAPageWrappedInOneForm() {
		assertThat(PageText.description(SavedPages.document("page-text-aspnet-form"))).get().asString()
				.startsWith("As a Software Engineer Intern")
				.doesNotContain("Send to a friend", "English");
	}

	@Test
	void usesTheMainPartAloneWhenItHoldsTheJob() {
		assertThat(PageText.description(SavedPages.document("jsonld-invalid"))).get().asString()
				.startsWith("Software Engineer Intern")
				.endsWith("ask good questions.");
	}

	@Test
	void readsTheJobInsideAnUnrenderedTemplateWithoutItsMessages() {
		assertThat(PageText.description(SavedPages.document("unrendered-template"))).get().asString()
				.startsWith("As a Software Engineer Intern")
				.endsWith("ask good questions.");
	}

	@ParameterizedTest
	@ValueSource(strings = { "short", "not-found", "error", "login", "application-form", "job-list", "javascript",
			"unrendered-template-empty" })
	void refusesPagesWithoutAJobDescription(String page) {
		assertThat(PageText.description(SavedPages.document(page))).isEmpty();
	}
}
