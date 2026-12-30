package com.interndrops.backend.job;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class Areas {

	// Spellings the feed uses that are not "City, ST".
	private static final Map<String, Area> SHORTHAND = Map.ofEntries(
			Map.entry("NYC", Area.NYC),
			Map.entry("Manhattan, NYC", Area.NYC),
			Map.entry("Long Island, New York", Area.NYC),
			Map.entry("SF", Area.SF_BAY),
			Map.entry("South SF", Area.SF_BAY),
			Map.entry("LA", Area.LOS_ANGELES),
			Map.entry("Remote", Area.REMOTE_US),
			Map.entry("Remote in USA", Area.REMOTE_US),
			Map.entry("Remote in US", Area.REMOTE_US),
			Map.entry("U.S. Virgin Islands", Area.OTHER_US));

	private static final Map<String, String> STATE_CODES = stateCodes("""
			Alabama=AL, Alaska=AK, Arizona=AZ, Arkansas=AR, California=CA, Colorado=CO, Connecticut=CT,
			Delaware=DE, District of Columbia=DC, Florida=FL, Georgia=GA, Hawaii=HI, Idaho=ID, Illinois=IL,
			Indiana=IN, Iowa=IA, Kansas=KS, Kentucky=KY, Louisiana=LA, Maine=ME, Maryland=MD, Massachusetts=MA,
			Michigan=MI, Minnesota=MN, Mississippi=MS, Missouri=MO, Montana=MT, Nebraska=NE, Nevada=NV,
			New Hampshire=NH, New Jersey=NJ, New Mexico=NM, New York=NY, North Carolina=NC, North Dakota=ND,
			Ohio=OH, Oklahoma=OK, Oregon=OR, Pennsylvania=PA, Puerto Rico=PR, Rhode Island=RI,
			South Carolina=SC, South Dakota=SD, Tennessee=TN, Texas=TX, Utah=UT, Vermont=VT, Virginia=VA,
			Washington=WA, West Virginia=WV, Wisconsin=WI, Wyoming=WY""");

	// A state named on its own could be anywhere in it. States not listed here are only OTHER_US.
	private static final Map<String, Set<Area>> WHOLE_STATE = Map.of(
			"CA", EnumSet.of(Area.SF_BAY, Area.LOS_ANGELES, Area.OTHER_US),
			"NY", EnumSet.of(Area.NYC, Area.OTHER_US),
			"NJ", EnumSet.of(Area.NYC, Area.OTHER_US),
			"MA", EnumSet.of(Area.BOSTON, Area.OTHER_US),
			"NH", EnumSet.of(Area.BOSTON, Area.OTHER_US),
			"WA", EnumSet.of(Area.SEATTLE, Area.OTHER_US));

	// The feed ends a foreign location with its country, or names the country alone.
	private static final Set<String> FOREIGN_COUNTRIES = foreignCountries();

	// Keyed by "City, ST", because the same city name exists in many states.
	private static final Map<String, Area> METRO_CITIES = metroCities();

	private Areas() {
	}

	public static Set<Area> of(List<String> locations) {
		Set<Area> areas = EnumSet.noneOf(Area.class);
		boolean unitedStates = false;
		for (String location : locations) {
			if (location == null || location.isBlank()) {
				continue;
			}
			String name = location.strip();
			if (name.equals("United States")) {
				unitedStates = true;
			} else {
				Set<Area> found = ofOne(name);
				// One location we cannot place makes the whole job unstated, so no area filter hides it.
				if (found.isEmpty()) {
					return found;
				}
				areas.addAll(found);
			}
		}
		// "United States" next to a specific US place adds nothing, so it only counts on its own.
		if (unitedStates && areas.stream().allMatch(area -> area == Area.OUTSIDE_US)) {
			areas.addAll(EnumSet.complementOf(EnumSet.of(Area.OUTSIDE_US)));
		}
		return areas;
	}

	private static Set<Area> ofOne(String location) {
		Area shorthand = SHORTHAND.get(location);
		if (shorthand != null) {
			return EnumSet.of(shorthand);
		}
		String stateCode = STATE_CODES.get(location);
		if (stateCode != null) {
			return WHOLE_STATE.getOrDefault(stateCode, EnumSet.of(Area.OTHER_US));
		}
		String[] parts = location.split(", ");
		String state = parts[parts.length - 1];
		if (parts.length < 2 || !STATE_CODES.containsValue(state)) {
			return isForeign(location) ? EnumSet.of(Area.OUTSIDE_US) : EnumSet.noneOf(Area.class);
		}
		for (int i = 0; i < parts.length - 1; i++) {
			Area metro = METRO_CITIES.get(parts[i] + ", " + state);
			if (metro != null) {
				return EnumSet.of(metro);
			}
		}
		return EnumSet.of(Area.OTHER_US);
	}

	// Reads the country from "City, Country", "City - Country" and "Remote in Country".
	private static boolean isForeign(String location) {
		String[] parts = location.replaceFirst("^Remote in ", "").split(", | - ");
		return FOREIGN_COUNTRIES.contains(parts[parts.length - 1]);
	}

	private static Set<String> foreignCountries() {
		Set<String> usTerritories = Set.of("US", "AS", "GU", "MP", "PR", "UM", "VI");
		return Stream.concat(
				Locale.getISOCountries(Locale.IsoCountryCode.PART1_ALPHA2).stream()
						.filter(code -> !usTerritories.contains(code))
						.map(code -> Locale.of("", code).getDisplayCountry(Locale.ENGLISH).replace(" & ", " and ")),
				// Spellings the feed uses that differ from the names above.
				Stream.of("UK", "England", "Hong Kong", "Holy See (Vatican City State)"))
				.collect(Collectors.toUnmodifiableSet());
	}

	private static Map<String, String> stateCodes(String pairs) {
		return List.of(pairs.split(",\\s+")).stream()
				.map(pair -> pair.split("="))
				.collect(Collectors.toUnmodifiableMap(pair -> pair[0], pair -> pair[1]));
	}

	private static Map<String, Area> metroCities() {
		Map<String, Area> cities = new HashMap<>();

		// New York-Newark-Jersey City metro area.
		add(cities, Area.NYC, "NY", """
				Armonk, Astoria, Bethpage, Bohemia, Bronx, Brooklyn, Elmsford, Farmingdale, Flushing, Garden City,
				Great Neck, Harrison, Hauppauge, Hawthorne, Hicksville, Holtsville, Jamaica, Lake Success,
				Long Island City, Manhasset, Manhattan, Melville, Mount Vernon, Nanuet, New Rochelle, New York,
				New York City, Orangeburg, Pearl River, Plainview, Port Washington, Purchase, Queens, Ronkonkoma,
				Rye, Sleepy Hollow, Staten Island, Stony Brook, Suffern, Syosset, Tarrytown, Uniondale, Upton,
				Valhalla, White Plains, Yonkers, Yorktown Heights""");
		add(cities, Area.NYC, "NJ", """
				Basking Ridge, Belleville, Berkeley Heights, Bloomfield, Branchburg, Branchville, Bridgewater,
				Bridgewater Township, Budd Lake, Clifton, Cranbury, East Brunswick, East Hanover, Eatontown, Edison,
				Elizabeth, Englewood, Englewood Cliffs, Florham Park, Fort Lee, Freehold, Glen Rock, Hackensack,
				Hampton, Hanover, Harrison, Hoboken, Holmdel, Iselin, Jackson Township, Jersey City, Kearny,
				Lakewood, Livingston, Lyndhurst, Madison, Mahwah, Metuchen, Midland Park, Montclair, Montvale,
				Morris Plains, Morristown, Murray Hill, New Brunswick, New Providence, Newark, Paramus,
				Parsippany-Troy Hills, Paterson, Pine Brook, Piscataway, Rahway, Raritan, Red Bank, Roseland,
				Saddle Brook, Secaucus, Short Hills, Somerset, Somerset County, Teaneck, Toms River, Totowa,
				Union City, Warren, Wayne, West Orange, Whippany, Woodbridge Township""");

		// Los Angeles and Orange counties.
		add(cities, Area.LOS_ANGELES, "CA", """
				Agoura Hills, Alhambra, Aliso Viejo, Anaheim, Arcadia, Azusa, Beverly Hills, Brea, Buena Park,
				Burbank, Calabasas, Carson, Century City, Cerritos, Chatsworth, City of Industry, Commerce, Compton,
				Costa Mesa, Culver City, Cypress, Diamond Bar, Downey, Duarte, El Monte, El Segundo,
				Fountain Valley, Fullerton, Garden Grove, Gardena, Glendale, Hawthorne, Hermosa Beach, Hollywood,
				Huntington Beach, Inglewood, Irvine, La Cañada Flintridge, La Palma, Laguna Beach, Laguna Hills,
				Lake Forest, Lakewood, Lancaster, Long Beach, Los Alamitos, Los Angeles, Malibu, Manhattan Beach,
				Marina del Rey, Mission Viejo, Monrovia, Monterey Park, Newport Beach, North Hollywood, Northridge,
				Norwalk, Orange, Orange County, Pacoima, Palmdale, Pasadena, Placentia, Playa Vista, Pomona,
				Rancho Santa Margarita, Redondo Beach, Rosemead, San Clemente, San Pedro, Santa Ana, Santa Clarita,
				Santa Fe Springs, Santa Monica, Seal Beach, Signal Hill, Sylmar, Torrance, Tustin, Universal City,
				Valencia, Van Nuys, Venice, Vernon, West Athens, West Covina, West Hollywood, Westlake Village,
				Westminster, Whittier, Woodland Hills, Yorba Linda""");

		// The nine Bay Area counties.
		add(cities, Area.SF_BAY, "CA", """
				Alameda, Antioch, Belmont, Benicia, Berkeley, Brisbane, Burlingame, Campbell, Castro Valley,
				Concord, Cupertino, Daly City, Danville, Dublin, East Palo Alto, Emeryville, Fairfield, Foster City,
				Fremont, Gilroy, Half Moon Bay, Hayward, Livermore, Los Altos, Los Altos Hills, Los Gatos, Martinez,
				Menlo Park, Mill Valley, Millbrae, Milpitas, Moffett Field, Morgan Hill, Mountain View, Napa,
				Newark, Novato, Oakland, Palo Alto, Petaluma, Pittsburg, Pleasanton, Portola Valley, Redwood City,
				Redwood Shores, Richmond, Rohnert Park, San Bruno, San Carlos, San Francisco, San Jose, San Leandro,
				San Mateo, San Pablo, San Rafael, San Ramon, Santa Clara, Santa Rosa, Saratoga, Sausalito,
				Silicon Valley, Sonoma, South San Francisco, Stanford, Sunnyvale, Union City, Vacaville, Vallejo,
				Walnut Creek, Woodside""");

		// King, Pierce and Snohomish counties.
		add(cities, Area.SEATTLE, "WA", """
				Arlington, Auburn, Bellevue, Bothell, Burien, Des Moines, DuPont, Edmonds, Everett, Federal Way,
				Issaquah, Joint Base Lewis-McChord, Kent, Kirkland, Lakewood, Lynnwood, Marysville, McChord AFB,
				Mercer Island, Monroe, Mountlake Terrace, Mukilteo, Newcastle, Puyallup, Redmond, Renton, Sammamish,
				SeaTac, Seattle, Shoreline, Snoqualmie, Tacoma, Tukwila, Woodinville""");

		// Essex, Middlesex, Norfolk, Plymouth and Suffolk counties, then Rockingham and Strafford.
		add(cities, Area.BOSTON, "MA", """
				Acton, Allston, Amesbury, Andover, Arlington, Ashland, Bedford, Belmont, Beverly, Billerica, Boston,
				Boxborough, Braintree, Brighton, Brookline, Burlington, Cambridge, Canton, Charlestown, Chelmsford,
				Chelsea, Concord, Danvers, Dedham, Devens, Dorchester, Everett, Foxborough, Framingham, Franklin,
				Gloucester, Hingham, Holliston, Hopkinton, Hudson, Lakeville, Lawrence, Lexington, Littleton,
				Lowell, Lynn, Malden, Marlborough, Maynard, Medford, Melrose, Middleborough, Natick, Needham,
				Newton, North Andover, North Reading, Norwood, Peabody, Plymouth, Quincy, Reading, Revere, Salem,
				Saugus, Somerville, Stoneham, Sudbury, Tewksbury, Tyngsborough, Wakefield, Waltham, Watertown,
				Wayland, Wellesley, Westford, Westwood, Wilmington, Winchester, Woburn""");
		add(cities, Area.BOSTON, "NH", """
				Derry, Dover, Durham, Exeter, Londonderry, Newington, Portsmouth, Rochester, Salem, Seabrook,
				Somersworth, Stratham""");

		return Map.copyOf(cities);
	}

	private static void add(Map<String, Area> cities, Area area, String state, String names) {
		for (String city : names.split(",\\s+")) {
			cities.put(city + ", " + state, area);
		}
	}
}
