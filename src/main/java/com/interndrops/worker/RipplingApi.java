package com.interndrops.worker;

import java.net.URI;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Step 0: job pages hosted by Rippling, which block automated visitors but have a job board API. */
@Component
public class RipplingApi {

	private static final Pattern JOB_PATH = Pattern.compile("/([^/]+)/jobs/(\\p{XDigit}{8}(?:-\\p{XDigit}{4}){3}-\\p{XDigit}{12})/?");

	private final PageFetcher pageFetcher;
	private final JsonMapper jsonMapper;

	public RipplingApi(PageFetcher pageFetcher, JsonMapper jsonMapper) {
		this.pageFetcher = pageFetcher;
		this.jsonMapper = jsonMapper;
	}

	/** Empty means keep looking. {@link Description#NONE} means the API refused, so no description is saved. */
	public Optional<Description> describe(URI url) {
		Matcher path = JOB_PATH.matcher(url.getRawPath());
		if (!isRippling(url) || !path.matches()) {
			return Optional.empty();
		}
		URI api = URI.create("https://api.rippling.com/platform/api/ats/v1/board/" + path.group(1) + "/jobs/"
				+ path.group(2));
		return switch (pageFetcher.fetch(api)) {
			case FetchResult.Gone gone -> Optional.empty();
			case FetchResult.Blocked blocked -> Optional.of(Description.NONE);
			case FetchResult.Refused refused -> Optional.of(Description.NONE);
			case FetchResult.Page page -> Optional.of(role(page.body()))
					.filter(MeaningfulText::isMeaningful)
					.map(text -> new Description(text, DescriptionSource.RIPPLING));
		};
	}

	private static boolean isRippling(URI url) {
		return url.getHost() != null && ("." + url.getHost().toLowerCase(Locale.ROOT)).endsWith(".rippling.com");
	}

	private String role(String json) {
		try {
			return HtmlText.of(jsonMapper.readTree(json).path("description").path("role").asString(""));
		}
		catch (JacksonException e) {
			return "";
		}
	}
}
