package com.interndrops.backend.job;

import static com.interndrops.backend.job.Area.BOSTON;
import static com.interndrops.backend.job.Area.LOS_ANGELES;
import static com.interndrops.backend.job.Area.NYC;
import static com.interndrops.backend.job.Area.OTHER_US;
import static com.interndrops.backend.job.Area.OUTSIDE_US;
import static com.interndrops.backend.job.Area.REMOTE_US;
import static com.interndrops.backend.job.Area.SEATTLE;
import static com.interndrops.backend.job.Area.SF_BAY;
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
				one("NYC", NYC),
				one("Manhattan, NYC", NYC),
				one("Long Island, New York", NYC),
				one("Long Island City, Queens, NY", NYC),
				one("Iselin, Woodbridge Township, NJ", NYC),
				one("White Plains, NY", NYC),
				one("Jersey City, NJ", NYC),
				one("SF", SF_BAY),
				one("South SF", SF_BAY),
				one("Santa Rosa, CA", SF_BAY),
				one("LA", LOS_ANGELES),
				one("Irvine, CA", LOS_ANGELES),
				one("Cambridge, MA", BOSTON),
				one("Brighton, Boston, MA", BOSTON),
				one("Portsmouth, NH", BOSTON),
				one("Tacoma, WA", SEATTLE),
				one("Redmond, WA", SEATTLE),

				one("Princeton, NJ", OTHER_US),
				one("Trenton, NJ", OTHER_US),
				one("Poughkeepsie, NY", OTHER_US),
				one("Stamford, CT", OTHER_US),
				one("Thousand Oaks, CA", OTHER_US),
				one("Simi Valley, CA", OTHER_US),
				one("Santa Cruz, CA", OTHER_US),
				one("Worcester, MA", OTHER_US),
				one("Nashua, NH", OTHER_US),
				one("Spokane, WA", OTHER_US),
				one("Boston, NY", OTHER_US),
				one("Quincy, WA", OTHER_US),
				one("Auburn, NY", OTHER_US),
				one("Vancouver, WA", OTHER_US),
				one("Washington, DC", OTHER_US),
				one("San Juan, PR", OTHER_US),
				one("U.S. Virgin Islands", OTHER_US),

				one("California", SF_BAY, LOS_ANGELES, OTHER_US),
				one("New York", NYC, OTHER_US),
				one("New Jersey", NYC, OTHER_US),
				one("Massachusetts", BOSTON, OTHER_US),
				one("New Hampshire", BOSTON, OTHER_US),
				one("Washington", SEATTLE, OTHER_US),
				one("Texas", OTHER_US),

				one("Remote", REMOTE_US),
				one("Remote in USA", REMOTE_US),
				one("Remote in US", REMOTE_US),
				one("Remote in Canada", OUTSIDE_US),
				one("Toronto, ON, Canada", OUTSIDE_US),
				one("Cambridge, UK", OUTSIDE_US),
				one("Singapore", OUTSIDE_US),
				one("Dubai - United Arab Emirates", OUTSIDE_US),
				one("Hong Kong", OUTSIDE_US),
				one("Remote in Bosnia and Herzegovina", OUTSIDE_US),

				// A spelling we do not recognize is unstated, so it passes every area filter.
				one("USA"),
				one("Austin, Texas"),
				one("Washington, D.C."),
				one("Remote in Texas"),
				many(List.of("London, UK", "Austin, Texas")),
				many(List.of("NYC", "Narnia")),

				many(List.of("United States"), NYC, SF_BAY, SEATTLE, BOSTON, LOS_ANGELES, OTHER_US, REMOTE_US),
				many(List.of("Canada", "Santa Clara, CA", "United States"), SF_BAY, OUTSIDE_US),
				many(List.of("United States", "Remote in USA"), REMOTE_US),
				many(List.of("Canada", "United States"), Area.values()),
				many(List.of("NYC", "SF"), NYC, SF_BAY),
				many(List.of(" "), new Area[0]),
				many(List.of(), new Area[0]));
	}

	@ParameterizedTest
	@MethodSource
	void locations(List<String> locations, List<Area> expected) {
		assertThat(Areas.of(locations)).containsExactlyInAnyOrderElementsOf(expected);
	}

	@Test
	void ignoresAMissingEntry() {
		assertThat(Areas.of(Arrays.asList(null, "NYC"))).isEqualTo(EnumSet.of(NYC));
	}

	private static Arguments one(String location, Area... areas) {
		return many(List.of(location), areas);
	}

	private static Arguments many(List<String> locations, Area... areas) {
		return Arguments.of(locations, List.of(areas));
	}
}
