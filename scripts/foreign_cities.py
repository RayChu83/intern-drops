"""Builds src/main/resources/foreign-cities.tsv from GeoNames.

Download and unzip cities500.zip and cities15000.zip from https://download.geonames.org/export/dump/, then run:
python3 scripts/foreign_cities.py <folder with both .txt files> > src/main/resources/foreign-cities.tsv
"""
import re
import sys
import unicodedata

STATES = set("""AK AL AR AZ CA CO CT DC DE FL GA HI IA ID IL IN KS KY LA MA MD ME MI MN MO MS MT NC ND NE NH NJ NM NV NY
OH OK OR PA RI SC SD TN TX UT VA VT WA WI WV WY""".split())


# Must match normalize() in Areas.java.
def normalize(text):
    text = "".join(c for c in unicodedata.normalize("NFD", text) if not unicodedata.combining(c))
    return " ".join(text.replace(".", "").lower().split())


def rows(name):
    with open(f"{sys.argv[1]}/{name}", encoding="utf-8") as file:
        for line in file:
            yield line.split("\t")


in_state = {(normalize(name), row[10]) for row in rows("cities500.txt") if row[8] == "US" for name in row[1:3]}

cities = {}
for row in rows("cities15000.txt"):
    country = row[8]
    if country not in STATES and country != "GE":
        continue
    # Georgia the country collides with the state's name, not with its code.
    ending, state = ("georgia", "GA") if country == "GE" else (country.lower(), country)
    names = {normalize(name) for name in row[1:3]}
    # Other names, such as Bangalore, are kept for large cities only. Three letters is an airport code.
    if int(row[14]) >= 100_000:
        names |= {n for n in map(normalize, row[3].split(",")) if len(n) > 3 and re.fullmatch("[a-z' -]+", n)}
    for name in names:
        cities[f"{name}, {ending}"] = "both" if (name, state) in in_state else "foreign"

sys.stdout.reconfigure(encoding="utf-8")
for city in sorted(cities):
    print(city, cities[city], sep="\t")
