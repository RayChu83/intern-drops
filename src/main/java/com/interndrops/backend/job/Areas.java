package com.interndrops.backend.job;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class Areas {

	// Every key below, and every location before it is looked up, is in the form normalize() returns.

	private static final Map<String, Area> SHORTHAND = Map.of(
			"nyc", Area.NY,
			"manhattan, nyc", Area.NY,
			"sf", Area.CA,
			"south sf", Area.CA,
			// Los Angeles. Louisiana only appears as "City, LA".
			"la", Area.CA,
			"remote", Area.REMOTE);

	private static final Set<String> UNITED_STATES = Set.of("us", "usa", "united states", "united states of america");

	private static final Map<String, Area> STATE_NAMES = stateNames("""
			Alabama=AL, Alaska=AK, Arizona=AZ, Arkansas=AR, California=CA, Colorado=CO, Connecticut=CT,
			Delaware=DE, District of Columbia=DC, Florida=FL, Georgia=GA, Hawaii=HI, Idaho=ID, Illinois=IL,
			Indiana=IN, Iowa=IA, Kansas=KS, Kentucky=KY, Louisiana=LA, Maine=ME, Maryland=MD, Massachusetts=MA,
			Michigan=MI, Minnesota=MN, Mississippi=MS, Missouri=MO, Montana=MT, Nebraska=NE, Nevada=NV,
			New Hampshire=NH, New Jersey=NJ, New Mexico=NM, New York=NY, North Carolina=NC, North Dakota=ND,
			Ohio=OH, Oklahoma=OK, Oregon=OR, Pennsylvania=PA, Puerto Rico=PR, Rhode Island=RI,
			South Carolina=SC, South Dakota=SD, Tennessee=TN, Texas=TX, Utah=UT, Vermont=VT, Virginia=VA,
			Washington=WA, West Virginia=WV, Wisconsin=WI, Wyoming=WY, U.S. Virgin Islands=VI""");

	private static final Map<String, Area> STATE_CODES = STATE_NAMES.values().stream()
			.collect(Collectors.toUnmodifiableMap(state -> normalize(state.name()), state -> state));

	private static final Map<String, String> COUNTRY_CODES = countryCodes();

	private static final Set<String> COUNTRY_NAMES = countryNames();

	private static final Set<String> CANADIAN_PROVINCES = Set.of(
			"on", "bc", "qc", "ab", "mb", "sk", "ns", "nb", "nl", "pe", "yt", "nt", "nu",
			"ontario", "british columbia", "quebec", "alberta", "manitoba", "saskatchewan", "nova scotia",
			"new brunswick", "newfoundland and labrador", "prince edward island", "yukon",
			"northwest territories", "nunavut");

	// Cities in the countries that share a code or name with a state, keyed like "berlin, de".
	// True when that state has a place of the same name.
	private static final Map<String, Boolean> FOREIGN_CITIES = foreignCities();

	private Areas() {
	}

	public record Reading(Set<Area> areas, List<String> unreadable) {
	}

	public static Reading read(List<String> locations) {
		Set<Area> areas = EnumSet.noneOf(Area.class);
		List<String> unreadable = new ArrayList<>();
		for (String location : stated(locations)) {
			Area area = ofOne(normalize(location));
			if (area == null) {
				unreadable.add(location);
			} else {
				areas.add(area);
			}
		}
		// One location we cannot place makes the whole job unstated, so no area filter hides it.
		if (!unreadable.isEmpty()) {
			areas.clear();
		}
		// "United States" next to a specific US place adds nothing, so it only counts on its own.
		if (areas.stream().anyMatch(area -> area != Area.US && area != Area.OTHER)) {
			areas.remove(Area.US);
		}
		return new Reading(areas, unreadable);
	}

	// A job open to the whole US also suits someone who picked one part of it.
	public static Set<Area> matching(Collection<Area> picked) {
		Set<Area> matching = EnumSet.noneOf(Area.class);
		for (Area area : picked) {
			matching.add(area);
			if (area == Area.US) {
				matching.addAll(EnumSet.complementOf(EnumSet.of(Area.OTHER)));
			} else if (area != Area.OTHER) {
				matching.add(Area.US);
			}
		}
		return matching;
	}

	private static List<String> stated(List<String> locations) {
		return locations.stream()
				.filter(Objects::nonNull)
				.flatMap(location -> Stream.of(location.split("[;|]")))
				.map(String::strip)
				.filter(name -> !name.isEmpty())
				.toList();
	}

	// Null when the spelling is not recognized, or fits both a state and another country.
	private static Area ofOne(String location) {
		if (location.startsWith("remote in ")) {
			Area area = ofOne(location.substring("remote in ".length()));
			return area == Area.US ? Area.REMOTE : area == Area.OTHER ? Area.OTHER : null;
		}
		List<String> parts = List.of(location.split(" ?, ?| - "));
		if (UNITED_STATES.contains(parts.getLast())) {
			return parts.size() == 1 ? Area.US : inUnitedStates(parts.subList(0, parts.size() - 1));
		}
		Area state = inUnitedStates(parts);
		if (state == null) {
			return isForeign(parts) ? Area.OTHER : null;
		}
		return parts.size() > 1 && isSharedWithACountry(parts.getLast()) ? stateOrCountry(parts, state) : state;
	}

	private static Area inUnitedStates(List<String> parts) {
		Area shorthand = SHORTHAND.get(String.join(", ", parts));
		if (shorthand != null) {
			return shorthand;
		}
		Area named = STATE_NAMES.get(parts.getLast());
		return named == null && parts.size() > 1 ? STATE_CODES.get(parts.getLast()) : named;
	}

	private static boolean isForeign(List<String> parts) {
		String last = parts.getLast();
		return COUNTRY_NAMES.contains(last)
				|| parts.size() > 1 && (COUNTRY_CODES.containsKey(last) || CANADIAN_PROVINCES.contains(last));
	}

	private static boolean isSharedWithACountry(String last) {
		return COUNTRY_CODES.containsKey(last) || last.equals("georgia");
	}

	// Decides "Toronto, ON, CA" and "Berlin, DE", which end in a code that is both a state and a country.
	private static Area stateOrCountry(List<String> parts, Area state) {
		String last = parts.getLast();
		List<String> before = parts.subList(0, parts.size() - 1);
		String region = before.size() > 1 ? before.getLast() : "";
		if (last.equals("ca") && CANADIAN_PROVINCES.contains(region)) {
			return Area.OTHER;
		}
		List<Boolean> foreignCities = before.stream().map(part -> FOREIGN_CITIES.get(part + ", " + last))
				.filter(Objects::nonNull).toList();
		if (foreignCities.contains(false)) {
			return Area.OTHER;
		}
		if (region.length() == 2 && !region.equals(last)) {
			return STATE_CODES.containsKey(region) ? null : Area.OTHER;
		}
		return foreignCities.isEmpty() && !before.equals(List.of("remote")) ? state : null;
	}

	// "New York,NY 10001" becomes "new york,ny" and "Bogotá, D.C." becomes "bogota, dc".
	private static String normalize(String text) {
		return Normalizer.normalize(text, Normalizer.Form.NFD)
				.replaceAll("[\\p{M}.]", "")
				.replaceAll("\\s+", " ")
				.toLowerCase(Locale.ROOT)
				.strip()
				.replaceFirst("(?<=\\b[a-z]{2}) \\d{5}(-\\d{4})?$", "");
	}

	private static Map<String, String> countryCodes() {
		Set<String> usTerritories = Set.of("US", "AS", "GU", "MP", "PR", "UM", "VI");
		return Locale.getISOCountries(Locale.IsoCountryCode.PART1_ALPHA2).stream()
				.filter(code -> !usTerritories.contains(code))
				.collect(Collectors.toUnmodifiableMap(Areas::normalize,
						code -> normalize(Locale.of("", code).getDisplayCountry(Locale.ENGLISH).replace(" & ", " and "))));
	}

	private static Set<String> countryNames() {
		return Stream.concat(
				COUNTRY_CODES.values().stream().filter(name -> !name.equals("georgia")),
				// Spellings sources use that differ from the names above.
				Stream.of("uk", "england", "scotland", "wales", "northern ireland", "hong kong", "macau", "turkey",
						"czech republic", "holy see (vatican city state)"))
				.collect(Collectors.toUnmodifiableSet());
	}

	private static Map<String, Area> stateNames(String pairs) {
		return Stream.of(pairs.split(",\\s+"))
				.map(pair -> pair.split("="))
				.collect(Collectors.toUnmodifiableMap(pair -> normalize(pair[0]), pair -> Area.valueOf(pair[1])));
	}

	private static Map<String, Boolean> foreignCities() {
		try (InputStream file = Areas.class.getResourceAsStream("/foreign-cities.tsv")) {
			return new String(file.readAllBytes(), StandardCharsets.UTF_8).lines()
					.map(line -> line.split("\t"))
					.collect(Collectors.toUnmodifiableMap(row -> row[0], row -> row[1].equals("both")));
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
