package com.interndrops.worker;

import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Tries each way to read a description, cheapest first, and stops at the first that finds one. */
@Component
public class DescriptionScraper {

	private static final Pattern LEVER_APPLY = Pattern.compile("^([^?#]+?)/apply/?(?=$|[?#])");

	private static final Logger log = LoggerFactory.getLogger(DescriptionScraper.class);

	private final GreenhouseApi greenhouseApi;
	private final RipplingApi ripplingApi;
	private final PageFetcher pageFetcher;
	private final PageRenderer pageRenderer;

	public DescriptionScraper(GreenhouseApi greenhouseApi, RipplingApi ripplingApi, PageFetcher pageFetcher,
			PageRenderer pageRenderer) {
		this.greenhouseApi = greenhouseApi;
		this.ripplingApi = ripplingApi;
		this.pageFetcher = pageFetcher;
		this.pageRenderer = pageRenderer;
	}

	public Description scrape(String applyUrl) {
		return PageFetcher.httpUri(applyUrl)
				.map(DescriptionScraper::withoutLeverApply)
				.map(url -> greenhouseApi.describe(url)
						.or(() -> ripplingApi.describe(url))
						.orElseGet(() -> scrapePage(url)))
				.orElse(Description.NONE);
	}

	private Description scrapePage(URI url) {
		FetchResult download;
		try {
			download = pageFetcher.fetch(url);
		}
		catch (DownloadFailedException e) {
			log.info("{}, trying the browser", e.getMessage());
			return scrapeRendered(url);
		}
		return switch (download) {
			case FetchResult.Gone gone -> Description.NONE;
			case FetchResult.Blocked blocked -> Description.NONE;
			case FetchResult.Refused refused -> scrapeRendered(url);
			case FetchResult.Page page -> read(page).orElseGet(() -> scrapeRendered(url));
		};
	}

	private Description scrapeRendered(URI url) {
		return pageRenderer.render(url, page -> read(page).map(Description::text)) instanceof FetchResult.Page page
				? read(page).filter(found -> found.text() != null)
						.map(found -> new Description(found.text(), DescriptionSource.BROWSER))
						.orElse(Description.NONE)
				: Description.NONE;
	}

	/** Empty means nothing here, keep looking. {@link Description#NONE} means looking further would be wrong. */
	private static Optional<Description> read(FetchResult.Page page) {
		if (GreenhouseApi.isClosedJob(page.finalUrl())) {
			return Optional.of(Description.NONE);
		}
		Document document = Jsoup.parse(page.body());
		List<String> labeled = LabeledData.descriptions(document);
		if (labeled.size() > 1) {
			return Optional.of(Description.NONE);
		}
		return labeled.stream()
				.filter(MeaningfulText::isMeaningful)
				.findFirst()
				.map(text -> new Description(text, DescriptionSource.LABELED))
				.or(() -> PageText.description(document)
						.map(text -> new Description(text, DescriptionSource.PAGE_TEXT)));
	}

	private static URI withoutLeverApply(URI url) {
		return url.getHost().equalsIgnoreCase("jobs.lever.co")
				? URI.create(LEVER_APPLY.matcher(url.toString()).replaceFirst("$1"))
				: url;
	}
}
