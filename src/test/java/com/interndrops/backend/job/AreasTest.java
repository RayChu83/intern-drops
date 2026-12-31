package com.interndrops.backend.job;

import static com.interndrops.backend.job.Area.CA;
import static com.interndrops.backend.job.Area.CT;
import static com.interndrops.backend.job.Area.DC;
import static com.interndrops.backend.job.Area.DE;
import static com.interndrops.backend.job.Area.GA;
import static com.interndrops.backend.job.Area.IL;
import static com.interndrops.backend.job.Area.IN;
import static com.interndrops.backend.job.Area.LA;
import static com.interndrops.backend.job.Area.MA;
import static com.interndrops.backend.job.Area.NH;
import static com.interndrops.backend.job.Area.NJ;
import static com.interndrops.backend.job.Area.NY;
import static com.interndrops.backend.job.Area.OTHER;
import static com.interndrops.backend.job.Area.PR;
import static com.interndrops.backend.job.Area.REMOTE;
import static com.interndrops.backend.job.Area.TX;
import static com.interndrops.backend.job.Area.US;
import static com.interndrops.backend.job.Area.VI;
import static com.interndrops.backend.job.Area.WA;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class AreasTest {

	static Stream<Arguments> locations() {
		return Stream.of(
				one("NYC", NY),
				one("Manhattan, NYC", NY),
				one("Long Island, New York", NY),
				one("Long Island City, Queens, NY", NY),
				one("Jersey City, NJ", NJ),
				one("SF", CA),
				one("South SF", CA),
				one("LA", CA),
				one("San Jose, CA", CA),
				one("Irvine, CA", CA),
				one("New Orleans, LA", LA),
				one("Chicago, IL", IL),
				one("Cambridge, MA", MA),
				one("Portsmouth, NH", NH),
				one("Stamford, CT", CT),
				one("Vancouver, WA", WA),
				one("Washington, DC", DC),
				one("San Juan, PR", PR),
				one("Charlotte Amalie, VI", VI),
				one("U.S. Virgin Islands", VI),

				one("California", CA),
				one("New York", NY),
				one("Washington", WA),
				one("Texas", TX),
				one("District of Columbia", DC),
				one("Puerto Rico", PR),

				one("Remote", REMOTE),
				one("Remote in USA", REMOTE),
				one("Remote in US", REMOTE),
				one("Remote in Canada", OTHER),
				one("Toronto, ON, Canada", OTHER),
				one("Cambridge, UK", OTHER),
				one("Singapore", OTHER),
				one("Dubai - United Arab Emirates", OTHER),
				one("Hong Kong", OTHER),
				one("Remote in Bosnia and Herzegovina", OTHER),

				// A spelling we do not recognize is unstated, so it passes every area filter.
				one("Chicago"),
				one("Chicago, US"),
				one("Remote in Texas"),
				many(List.of("London, UK", "Chicago")),
				many(List.of("NYC", "Narnia")),
				many(List.of("United States", "Narnia")),

				// These codes are both a US state and a country.
				one("Toronto, ON, CA", OTHER),
				one("Toronto, Ontario, CA", OTHER),
				one("Smallville, ON, CA", OTHER),
				one("Vancouver, CA", OTHER),
				one("Berlin, BE, DE", OTHER),
				one("Berlin, DE", OTHER),
				one("Bengaluru, KA, IN", OTHER),
				one("Bangalore, IN", OTHER),
				one("Tel Aviv, IL", OTHER),
				one("Bogotá, CO", OTHER),
				one("Bogota, DC, CO", OTHER),
				one("Wilmington, DE", DE),
				one("Crane, IN", IN),
				one("Ontario, CA", CA),
				one("Riverside-San Bernardino-Ontario, CA, CA", CA),
				one("Long Island City, Queens, NY, US", NY),
				// A Richmond exists in both California and Canada, and "Remote, CA" could be either.
				one("Richmond, CA"),
				one("Remote, CA"),
				one("Richmond, CA, US", CA),
				one("Richmond, BC, CA", OTHER),
				one("Springfield, IL, CA"),

				one("Atlanta, Georgia", GA),
				one("Georgia", GA),
				one("Tbilisi, Georgia", OTHER),
				one("Remote in Georgia"),

				one("Toronto, ON", OTHER),
				one("Toronto, Ontario", OTHER),
				one("London, GB", OTHER),
				one("Perth, WA, AU", OTHER),
				one("Istanbul, Turkey", OTHER),
				one("Edinburgh, Scotland", OTHER),
				one("Remote - Canada", OTHER),

				one("USA", US),
				one("Remote, US", REMOTE),
				one("Remote - US", REMOTE),
				one("San Francisco, CA, US", CA),
				one("San Francisco, CA, USA", CA),
				one("San Francisco, California", CA),
				one("San Francisco, California, United States", CA),
				one("Washington, D.C.", DC),
				one("New York, NY 10001", NY),
				one("new york,ny", NY),
				one("nyc", NY),
				one("New York, NY; Austin, TX", NY, TX),
				one("New York, NY; Narnia"),

				one("United States", US),
				many(List.of("Santa Clara, CA", "United States"), CA),
				many(List.of("United States", "Remote in USA"), REMOTE),
				many(List.of("Canada", "United States"), US, OTHER),
				many(List.of("NYC", "SF"), NY, CA),
				many(List.of(" "), new Area[0]),
				many(List.of(), new Area[0]));
	}

	@ParameterizedTest
	@MethodSource
	void locations(List<String> locations, List<Area> expected) {
		assertThat(Areas.read(locations).areas()).containsExactlyInAnyOrderElementsOf(expected);
	}

	@Test
	void ignoresAMissingEntry() {
		assertThat(Areas.read(Arrays.asList(null, "NYC")).areas()).isEqualTo(EnumSet.of(NY));
	}

	@Test
	void listsEveryUnreadableLocation() {
		assertThat(Areas.read(Arrays.asList(null, " ", "Narnia", "NYC", "United States", " Richmond, CA ")).unreadable())
				.containsExactly("Narnia", "Richmond, CA");
	}

	private static Arguments one(String location, Area... areas) {
		return many(List.of(location), areas);
	}

	private static Arguments many(List<String> locations, Area... areas) {
		return Arguments.of(locations, List.of(areas));
	}
}
