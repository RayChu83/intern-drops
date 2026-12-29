package com.interndrops.worker;

import java.util.Locale;
import java.util.regex.Pattern;

/** Decides whether text can be a job description rather than an error, login or form page. */
final class MeaningfulText {

	static final int MIN_LENGTH = 500;

	// These pages say what they are at the top. A real description may use the same words further down.
	private static final int OPENING_LENGTH = 400;

	// A form spreads its fields over more text. One that follows a real description starts further down.
	private static final int FORM_OPENING_LENGTH = 1000;

	private static final Pattern JOB_GONE = ignoreCase(
			"\\b(job|position|posting|page|requisition|opening|vacancy|role|opportunity)\\b[^.!?\\n]{0,60}"
					+ "\\b(not found|no longer|(can ?not|can't|could not|couldn't) be found|does(n't| not) exist"
					+ "|(has|have) (already )?(been )?(filled|closed|expired|removed|deleted)|(is|are) (closed|unavailable))"
					+ "|\\bno longer accepting applications|(can't|cannot|couldn't|could not) find (the|that|this) (page|job)"
					+ "|\\berror 404|\\b404\\b.{0,20}(error|not found)");

	private static final Pattern ERROR_OR_CHALLENGE = ignoreCase(
			"something went wrong|\\berror (has )?occurred|access (is |has been )?denied|request (has been |was )?blocked"
					+ "|are you (a )?(human|robot)|you are (a )?human|not a robot"
					// Only as an instruction to the visitor: a job may ask for JavaScript skills in its first line.
					+ "|please (enable|turn on) javascript|(enable|turn on) javascript (to|and cookies|in your)\\b"
					+ "|\\b(page|site|website|app|application|browser) requires javascript"
					+ "|javascript (is|must be) (\\w+ )?(disabled|enabled)"
					+ "|(^|[.!?\\n]\\s{0,9})javascript (is|must be) (\\w+ )?required");

	private static final Pattern LOGIN = ignoreCase(
			"forgot (your )?password|(sign|log) ?in (to (your|continue|view|access|apply)|with your)"
					+ "|already have an account|enter your (email|password|username)");

	private static final Pattern APPLICATION_FIELD = ignoreCase(
			"(first|last|full) name|(upload|attach) (your |a )?(resume|cv)|phone number|email address|cover letter"
					+ "|submit (your )?application");

	private static final Pattern JOB_WORDS = ignoreCase(
			"\\b(responsibilit|qualification|requirement|experience|skills|duties|degree|you will|you'll|the role)");

	private MeaningfulText() {
	}

	static boolean isMeaningful(String text) {
		if (text.length() < MIN_LENGTH) {
			return false;
		}
		String opening = opening(text, OPENING_LENGTH);
		return !JOB_GONE.matcher(opening).find()
				&& !ERROR_OR_CHALLENGE.matcher(opening).find()
				// One alone may be a "sign in" link left over above a real description.
				&& distinctMatches(LOGIN, opening) < 2
				&& distinctMatches(APPLICATION_FIELD, opening(text, FORM_OPENING_LENGTH)) < 3;
	}

	/** For text of unknown origin: a career-site landing page or job list rarely uses several of these words. */
	static boolean readsLikeAJob(String text) {
		return distinctMatches(JOB_WORDS, straightQuotes(text)) >= 2;
	}

	private static String opening(String text, int length) {
		return straightQuotes(text.substring(0, Math.min(text.length(), length)));
	}

	private static String straightQuotes(String text) {
		return text.replace('’', '\'');
	}

	private static long distinctMatches(Pattern pattern, String text) {
		return pattern.matcher(text).results().map(match -> match.group().toLowerCase(Locale.ROOT)).distinct().count();
	}

	private static Pattern ignoreCase(String regex) {
		return Pattern.compile(regex, Pattern.CASE_INSENSITIVE);
	}
}
