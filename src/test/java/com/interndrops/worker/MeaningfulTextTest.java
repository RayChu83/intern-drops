package com.interndrops.worker;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MeaningfulTextTest {

	private static final String JOB = "You will build tools for our field teams and learn from a mentor. ".repeat(12);

	@Test
	void needs500Characters() {
		assertThat(MeaningfulText.isMeaningful("a".repeat(499))).isFalse();
		assertThat(MeaningfulText.isMeaningful("a".repeat(500))).isTrue();
	}

	@ParameterizedTest
	@ValueSource(strings = { "The job listing no longer exists.", "Page not found", "This position has been filled.",
			"The job you are looking for could not be found", "We can't find that page", "This page can’t be found",
			"This posting is no longer accepting applications", "Something went wrong", "An error occurred",
			"Access denied", "Verify you are human", "Please enable JavaScript to continue",
			"JavaScript is required", "You need to enable JavaScript to run this app.",
			"Enable JavaScript and cookies to continue", "JavaScript is disabled in your browser",
			"This site requires JavaScript", "Sign in to your account. Forgot password?",
			"First name Last name Phone number Upload resume" })
	void refusesAPageThatOpensWithAFailureLoginOrForm(String opening) {
		assertThat(MeaningfulText.isMeaningful(opening + "\n" + JOB)).isFalse();
	}

	@ParameterizedTest
	@ValueSource(strings = { "This role requires JavaScript and React.", "Experience with JavaScript is required.",
			"You will enable JavaScript developers to ship faster." })
	void acceptsADescriptionThatOpensWithJavaScriptAsASkill(String opening) {
		assertThat(MeaningfulText.isMeaningful(opening + "\n" + JOB)).isTrue();
	}

	@ParameterizedTest
	@ValueSource(strings = { "Sign in to your account. Forgot password?", "Page not found errors are yours to fix.",
			"Applications close when the position has been filled.", "Enable JavaScript developers to ship faster." })
	void acceptsADescriptionThatMentionsTheSameWordsLater(String mention) {
		assertThat(MeaningfulText.isMeaningful(JOB + mention)).isTrue();
	}
}
