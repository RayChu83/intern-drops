package com.interndrops.worker;

import java.net.URI;
import java.util.Locale;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What the job board APIs of step 0 have in common. */
final class JobBoardApis {

	private JobBoardApis() {
	}

	/** True for the domain itself and any subdomain of it. */
	static boolean isOnDomain(URI url, String domain) {
		return url.getHost() != null && ("." + url.getHost().toLowerCase(Locale.ROOT)).endsWith("." + domain);
	}

	/** The HTML in one field, as text. Empty if the JSON is unreadable or has no such field. */
	static String fieldText(JsonMapper jsonMapper, String json, String... fieldPath) {
		try {
			JsonNode node = jsonMapper.readTree(json);
			for (String field : fieldPath) {
				node = node.path(field);
			}
			return HtmlText.of(node.asString(""));
		}
		catch (JacksonException e) {
			return "";
		}
	}
}
