package com.interndrops.worker;

import java.net.URI;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Step 0: job pages hosted by Greenhouse, which has a public API for them. */
@Component
public class GreenhouseApi {

	private static final Pattern JOB_PATH = Pattern.compile("/([^/]+)/jobs/(\\d+)/?");

	private final PageFetcher pageFetcher;
	private final JsonMapper jsonMapper;

	public GreenhouseApi(PageFetcher pageFetcher, JsonMapper jsonMapper) {
		this.pageFetcher = pageFetcher;
		this.jsonMapper = jsonMapper;
	}

	/** Empty means the API settled nothing. {@link Description#NONE} means it says the job is gone. */
	public Optional<Description> describe(URI url) {
		Matcher path = JOB_PATH.matcher(url.getRawPath());
		if (!JobBoardApis.isOnDomain(url, "greenhouse.io") || !path.matches()) {
			return Optional.empty();
		}
		URI api = URI.create("https://boards-api.greenhouse.io/v1/boards/" + path.group(1) + "/jobs/" + path.group(2));
		return switch (pageFetcher.fetch(api)) {
			case FetchResult.Gone gone -> Optional.of(Description.NONE);
			case FetchResult.Blocked blocked -> Optional.empty();
			case FetchResult.Refused refused -> Optional.empty();
			case FetchResult.Page page -> Optional.of(JobBoardApis.fieldText(jsonMapper, page.body(), "content"))
					.filter(MeaningfulText::isMeaningful)
					.map(text -> new Description(text, DescriptionSource.GREENHOUSE));
		};
	}

	/** Greenhouse redirects a closed job to the company's job list instead of answering 404. */
	static boolean isClosedJob(URI finalUrl) {
		return JobBoardApis.isOnDomain(finalUrl, "greenhouse.io") && ("&" + finalUrl.getRawQuery() + "&").contains("&error=true&");
	}
}
