#!/usr/bin/env python3
"""
Builds Treker's offline street database for one region from an OpenStreetMap .osm.pbf extract.

    python3 build_region.py region.osm.pbf out.db --id illinois --name "Illinois"

The database holds everything Treker needs offline except routing (Valhalla tiles are built
separately):
  streets        named streets and paths, geometry as packed int32 lat/lon/junction triples
  street_cells   which ~1 km cells each street passes through, for fast lookups around a point
  junctions      every node shared by two or more named streets, with the street names there
  pois           named places (shops, restaurants, stops, landmarks...) with a spoken kind
  addresses      house numbers with street, city and zip code
  areas          country, state, county, city, neighborhood and zip polygons for "where am I"
  meta           region id, name, bounding box, build date

Map data © OpenStreetMap contributors, ODbL.
"""
import argparse
import datetime
import os
import re
import sqlite3
import struct
import sys

import numpy as np
import osmium
from shapely.geometry import MultiPolygon, Polygon, box, shape

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import opening_hours  # noqa: E402

CELL = 0.01  # degrees, about 1.1 km north-south


def cell_of(lat, lon):
    return int((lat + 90) / CELL) * 100000 + int((lon + 180) / CELL)


# How far a town or village mapped only as a point is taken to reach, in kilometres.
TOWN_RADIUS = {"city": 5.0, "town": 2.0, "village": 0.8, "hamlet": 0.3}

SKIP_HIGHWAY = {"proposed", "construction", "abandoned", "platform", "raceway", "bus_guideway",
                "elevator", "razed", "disused", "no", "via_ferrata"}


# Language to prefer for names (--lang), e.g. "en" in countries whose own script the phone's voice
# may not read: name:en is used where mapped, the local name otherwise.
NAME_LANG = ""


def nm(tags):
    return (NAME_LANG and tags.get("name:" + NAME_LANG)) or tags.get("name")


def street_name(tags):
    name = nm(tags) or tags.get("ref")
    hw = tags.get("highway")
    if not hw or hw in SKIP_HIGHWAY or tags.get("area") == "yes":
        return None
    return name


# ---- What a place is, in words a person would say ----

POI_KEYS = ["amenity", "shop", "tourism", "leisure", "office", "healthcare", "craft", "historic",
            "public_transport", "railway", "aeroway", "man_made", "emergency", "sport", "club", "building"]

SPECIAL_KINDS = {
    ("amenity", "fast_food"): "Fast food",
    ("amenity", "fuel"): "Gas station",
    ("amenity", "pharmacy"): "Pharmacy",
    ("amenity", "place_of_worship"): "Place of worship",
    ("amenity", "bus_station"): "Bus station",
    ("amenity", "parking"): "Parking",
    ("amenity", "toilets"): "Restrooms",
    ("amenity", "atm"): "ATM",
    ("shop", "supermarket"): "Supermarket",
    ("shop", "convenience"): "Convenience store",
    ("shop", "department_store"): "Department store",
    ("shop", "mall"): "Shopping mall",
    ("highway", "bus_stop"): "Bus stop",
    ("public_transport", "platform"): "Transit stop",
    ("public_transport", "station"): "Transit station",
    ("public_transport", "stop_position"): None,
    ("railway", "station"): "Train station",
    ("railway", "halt"): "Train station",
    ("railway", "tram_stop"): "Tram stop",
    ("railway", "subway_entrance"): "Subway entrance",
    ("aeroway", "aerodrome"): "Airport",
    ("tourism", "hotel"): "Hotel",
    ("leisure", "park"): "Park",
}

SKIP_VALUES = {"yes", "no", "parking_space", "parking_entrance", "bench", "waste_basket", "bicycle_parking",
               "vending_machine", "grit_bin", "house", "residential", "detached", "garage", "garages",
               "apartments", "shed", "roof", "terrace", "semidetached_house", "hut", "boundary_stone",
               "survey_point", "pole", "street_lamp", "manhole", "utility_pole", "pipeline", "tower",
               "mast", "storage_tank", "silo", "chimney", "water_tower", "flagpole", "clock", "cairn"}


def poi_kind(tags):
    if tags.get("highway") == "bus_stop":
        return "Bus stop"
    for k in POI_KEYS:
        v = tags.get(k)
        if not v:
            continue
        if (k, v) in SPECIAL_KINDS:
            return SPECIAL_KINDS[(k, v)]
        if v in SKIP_VALUES:
            if k == "building":
                return None
            continue
        words = v.replace("_", " ").replace(";", ", ")
        if k == "shop":
            return words.capitalize() + " shop"
        if k == "office":
            return words.capitalize() + " office"
        if k == "building":
            return words.capitalize() + " building"
        return words.capitalize()
    return None


class Pass1(osmium.SimpleHandler):
    """Counts how many named-street ways use each node, to find junctions."""

    def __init__(self):
        super().__init__()
        self.chunks = []
        self.buf = []

    def way(self, w):
        if street_name(w.tags) is None:
            return
        # Each node counted once per way, so a looping way doesn't make false junctions.
        self.buf.extend(set(n.ref for n in w.nodes))
        if len(self.buf) > 1_000_000:
            self.chunks.append(np.array(self.buf, dtype=np.int64))
            self.buf = []

    def junction_nodes(self):
        if self.buf:
            self.chunks.append(np.array(self.buf, dtype=np.int64))
        if not self.chunks:
            return np.array([], dtype=np.int64)
        all_refs = np.concatenate(self.chunks)
        uniq, counts = np.unique(all_refs, return_counts=True)
        return uniq[counts >= 2]


def bearing(lat1, lon1, lat2, lon2):
    """Compass bearing in degrees from one point to another."""
    import math
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dl = math.radians(lon2 - lon1)
    y = math.sin(dl) * math.cos(p2)
    x = math.cos(p1) * math.sin(p2) - math.sin(p1) * math.cos(p2) * math.cos(dl)
    return (math.degrees(math.atan2(y, x)) + 360) % 360


def clean_phone(v):
    """The first phone number in a value, if it looks like a real one (7 to 15 digits)."""
    if not v:
        return ""
    v = str(v).split(";")[0].strip()
    if "undefined" in v.lower() or "null" in v.lower():
        return ""
    digits = sum(ch.isdigit() for ch in v)
    if not 7 <= digits <= 15 or not re.fullmatch(r"[+\d\s().\-/]+", v):
        return ""
    return v


def clean_website(v):
    """A web address people can open: the first one, with https:// added if it's missing."""
    if not v:
        return ""
    v = str(v).split(";")[0].strip()
    if " " in v or "." not in v or len(v) > 250 or "undefined" in v.lower():
        return ""
    if not re.match(r"^https?://", v, re.I):
        v = "https://" + v
    return v


def clean_hours(v):
    """Opening hours, only in a form the app reads for certain (tools/opening_hours.py)."""
    if not v:
        return ""
    v = " ".join(str(v).split())
    return v if len(v) <= 250 and opening_hours.valid(v) else ""


def contact(tags):
    """Phone, website and opening hours from OpenStreetMap tags."""
    phone = clean_phone(tags.get("phone") or tags.get("contact:phone") or tags.get("contact:mobile"))
    website = clean_website(tags.get("website") or tags.get("contact:website") or tags.get("url"))
    return phone, website, clean_hours(tags.get("opening_hours"))


class Pass2(osmium.SimpleHandler):
    def __init__(self, db, junction_ids):
        super().__init__()
        self.db = db
        # node id -> junction index
        self.junction_index = {int(n): i for i, n in enumerate(junction_ids)}
        self.junction_pos = [None] * len(junction_ids)
        self.junction_names = [set() for _ in junction_ids]
        self.streets = []
        self.street_cells = []
        self.pois = []
        self.addresses = []
        self.areas = []
        self.place_nodes = []
        self.signals = []
        # Highway exits: junction nodes (node id -> [lat, lon, number, name, exit_to]) and the ramps that
        # leave them (node id -> (bearing, destination)).
        self.exit_nodes = {}
        self.exit_ramps = {}
        self.bbox = [90.0, 180.0, -90.0, -180.0]
        self.next_street = 1
        self.next_poi = 1

    def flush(self, force=False):
        c = self.db
        if force or len(self.streets) > 20000:
            c.executemany("INSERT INTO streets VALUES (?,?,?,?,?)", self.streets)
            c.executemany("INSERT INTO street_cells VALUES (?,?)", self.street_cells)
            self.streets.clear(); self.street_cells.clear()
        if force or len(self.pois) > 20000:
            c.executemany("INSERT INTO pois VALUES (?,?,?,?,?,?,?,?,?,?,?)", self.pois)
            self.pois.clear()
        if force or len(self.signals) > 20000:
            c.executemany("INSERT INTO signals VALUES (?,?,?)", self.signals)
            self.signals.clear()
        if force or len(self.addresses) > 20000:
            c.executemany("INSERT INTO addresses VALUES (?,?,?,?,?,?,?)", self.addresses)
            self.addresses.clear()

    def grow(self, lat, lon):
        b = self.bbox
        b[0] = min(b[0], lat); b[1] = min(b[1], lon); b[2] = max(b[2], lat); b[3] = max(b[3], lon)

    def add_poi_or_address(self, tags, lat, lon, osm=""):
        name = nm(tags)
        if name:
            kind = poi_kind(tags)
            if kind:
                street = tags.get("addr:street", "")
                num = tags.get("addr:housenumber", "")
                addr = f"{num} {street}".strip()
                phone, website, hours = contact(tags)
                self.pois.append((self.next_poi, name, kind, lat, lon, cell_of(lat, lon), addr, osm, phone, website, hours))
                self.next_poi += 1
        num = tags.get("addr:housenumber")
        street = tags.get("addr:street")
        if num and street:
            self.addresses.append((num, street, tags.get("addr:city", ""), tags.get("addr:postcode", ""),
                                   lat, lon, cell_of(lat, lon)))
        self.flush()

    def node(self, n):
        if not n.location.valid():
            return
        lat, lon = n.location.lat, n.location.lon
        self.grow(lat, lon)
        idx = self.junction_index.get(n.id)
        if idx is not None:
            self.junction_pos[idx] = (lat, lon)
        tags = n.tags
        if len(tags) == 0:
            return
        if tags.get("highway") == "motorway_junction":
            self.exit_nodes[n.id] = [lat, lon, (tags.get("ref") or "").strip(), (tags.get("name") or "").strip(),
                                     (tags.get("exit_to") or "").strip()]
        # Traffic lights: signals for cars, and crossings with pedestrian signals.
        if tags.get("highway") == "traffic_signals" or tags.get("crossing") == "traffic_signals":
            self.signals.append((lat, lon, cell_of(lat, lon)))
        place = tags.get("place")
        if place in ("neighbourhood", "suburb", "quarter") and nm(tags):
            self.place_nodes.append(("neighborhood", nm(tags), lat, lon))
        elif place in TOWN_RADIUS and nm(tags):
            # In much of the world (most of the U.K.), towns and villages are only a point on the map, with no
            # boundary. They become a circle the size of a typical place of that kind; the smallest wins.
            self.place_nodes.append((place, nm(tags), lat, lon))
        self.add_poi_or_address(tags, lat, lon, f"node/{n.id}")

    def way(self, w):
        if w.tags.get("highway") in ("motorway_link", "trunk_link") and len(w.nodes) >= 2:
            # A ramp: which way it leaves its exit, so an exit is only announced to traffic going that way,
            # and where it goes, from its signs.
            try:
                a, b = w.nodes[0], w.nodes[min(3, len(w.nodes) - 1)]
                if a.location.valid() and b.location.valid() and a.ref not in self.exit_ramps:
                    dest = ", ".join(x.strip() for part in (w.tags.get("destination:ref"), w.tags.get("destination"))
                                     if part for x in part.split(";") if x.strip())
                    self.exit_ramps[a.ref] = (bearing(a.lat, a.lon, b.lat, b.lon), dest)
            except osmium.InvalidLocationError:
                pass
        name = street_name(w.tags)
        if name is None:
            return
        try:
            pts = [(n.lat, n.lon, n.ref) for n in w.nodes]
        except osmium.InvalidLocationError:
            pts = [(n.lat, n.lon, n.ref) for n in w.nodes if n.location.valid()]
        if len(pts) < 2:
            return
        sid = self.next_street
        self.next_street += 1
        blob = bytearray()
        cells = set()
        for lat, lon, ref in pts:
            j = self.junction_index.get(ref, -1)
            if j >= 0:
                self.junction_names[j].add(name)
            blob += struct.pack("<iii", round(lat * 1e6), round(lon * 1e6), j)
            cells.add(cell_of(lat, lon))
        # The road's numbers (US 59;I 69), so the app knows a stretch named differently is the same road.
        self.streets.append((sid, name, w.tags.get("highway"), bytes(blob), w.tags.get("ref") or ""))
        self.street_cells.extend((c, sid) for c in cells)
        self.flush()

    def area(self, a):
        tags = a.tags
        level = None
        name = nm(tags)
        boundary = tags.get("boundary")
        if boundary == "administrative":
            level = {"2": "country", "4": "state", "6": "county", "7": "city", "8": "city",
                     "9": "neighborhood", "10": "neighborhood"}.get(tags.get("admin_level"))
        elif boundary == "postal_code" and tags.get("postal_code"):
            level, name = "zip", tags.get("postal_code")
        elif tags.get("place") in ("city", "town", "village", "hamlet") and name:
            level = "city"
        elif tags.get("place") in ("neighbourhood", "suburb", "quarter") and name:
            level = "neighborhood"
        if level and name:
            self.add_area(level, name, a)
            return
        # A place mapped as a building or area: use its middle.
        if name and poi_kind(tags) or (tags.get("addr:housenumber") and tags.get("addr:street")):
            try:
                ring = next(iter(a.outer_rings()))
                pts = list(ring)[:-1] or list(ring)
                lats = [n.lat for n in pts]; lons = [n.lon for n in pts]
            except (StopIteration, osmium.InvalidLocationError):
                return
            if lats:
                osm = f"way/{a.orig_id()}" if a.from_way() else f"relation/{a.orig_id()}"
                self.add_poi_or_address(tags, sum(lats) / len(lats), sum(lons) / len(lons), osm)

    def add_area(self, level, name, a):
        polys = []
        try:
            for outer in a.outer_rings():
                shell = [(n.lon, n.lat) for n in outer]
                holes = [[(n.lon, n.lat) for n in inner] for inner in a.inner_rings(outer)]
                if len(shell) >= 4:
                    polys.append(Polygon(shell, [h for h in holes if len(h) >= 4]))
        except osmium.InvalidLocationError:
            return
        if not polys:
            return
        geom = MultiPolygon(polys) if len(polys) > 1 else polys[0]
        # Simplify: about 20 m accuracy is plenty for "which city am I in".
        geom = geom.simplify(0.0002, preserve_topology=True)
        if geom.is_empty:
            return
        self.areas.append((level, name, geom))


def pack_rings(geom):
    """All rings, outer and inner: count, then for each ring its point count and int32 lat/lon pairs.
    Point-in-polygon with the even-odd rule over every ring gives the right answer for holes."""
    polys = list(geom.geoms) if geom.geom_type == "MultiPolygon" else [geom]
    rings = []
    for p in polys:
        rings.append(p.exterior.coords)
        rings.extend(i.coords for i in p.interiors)
    out = bytearray(struct.pack("<i", len(rings)))
    for r in rings:
        pts = list(r)
        out += struct.pack("<i", len(pts))
        for lon, lat in pts:
            out += struct.pack("<ii", round(lat * 1e6), round(lon * 1e6))
    return bytes(out)


def zcta_areas(path, bbox):
    """Zip code tabulation areas from the Census Bureau that overlap this region."""
    import shapefile  # pyshp
    region = box(bbox[1], bbox[0], bbox[3], bbox[2])
    reader = shapefile.Reader(path)
    fields = [f[0] for f in reader.fields[1:]]
    key = next(f for f in fields if f.upper().startswith("ZCTA5CE"))
    n = 0
    for sr in reader.iterShapeRecords():
        x0, y0, x1, y1 = sr.shape.bbox
        if x1 < bbox[1] or x0 > bbox[3] or y1 < bbox[0] or y0 > bbox[2]:
            continue
        geom = shape(sr.shape.__geo_interface__)
        if not geom.intersects(region):
            continue
        # About 5 m accuracy: zip edges often run down the middle of a street.
        geom = geom.simplify(0.00005, preserve_topology=True)
        n += 1
        yield ("zip", sr.record[fields.index(key)], geom)
    print(f"  {n} zip code areas", file=sys.stderr)


def census_areas(path, bbox, level):
    """Census Bureau boundaries (public domain) of one kind that overlap this region."""
    import shapefile  # pyshp
    region = box(bbox[1], bbox[0], bbox[3], bbox[2])
    reader = shapefile.Reader(path)
    fields = [f[0] for f in reader.fields[1:]]
    name_field = "NAMELSAD" if level == "county" and "NAMELSAD" in fields else "NAME"
    lsad = fields.index("LSAD") if "LSAD" in fields else None
    n = 0
    for sr in reader.iterShapeRecords():
        x0, y0, x1, y1 = sr.shape.bbox
        if x1 < bbox[1] or x0 > bbox[3] or y1 < bbox[0] or y0 > bbox[2]:
            continue
        geom = shape(sr.shape.__geo_interface__)
        if not geom.intersects(region):
            continue
        geom = geom.simplify(0.00005, preserve_topology=True)
        n += 1
        # Census-designated places (LSAD 57), like Pecan Grove, aren't cities: their mail goes to a real
        # city, which is what people say. Kept as "cdp", the community you're in.
        kind = "cdp" if level == "city" and lsad is not None and str(sr.record[lsad]) == "57" else level
        yield (kind, sr.record[fields.index(name_field)], geom)
    print(f"  {n} {level} areas from {path}", file=sys.stderr)


# Census street names are abbreviated ("Emily Morgan Cir"); people say them in full.
SUFFIXES = {"aly": "Alley", "ave": "Avenue", "blvd": "Boulevard", "byp": "Bypass", "cir": "Circle", "ct": "Court",
            "cv": "Cove", "dr": "Drive", "expy": "Expressway", "fwy": "Freeway", "hwy": "Highway", "ln": "Lane",
            "loop": "Loop", "pass": "Pass", "path": "Path", "pkwy": "Parkway", "pl": "Place", "plz": "Plaza",
            "pt": "Point", "rd": "Road", "rdg": "Ridge", "row": "Row", "run": "Run", "sq": "Square", "st": "Street",
            "ter": "Terrace", "trce": "Trace", "trl": "Trail", "tpke": "Turnpike", "vw": "View", "walk": "Walk",
            "way": "Way", "xing": "Crossing", "crk": "Creek", "holw": "Hollow", "hts": "Heights", "spgs": "Springs",
            "grv": "Grove", "mdw": "Meadow", "mdws": "Meadows", "pk": "Park", "frk": "Fork", "cyn": "Canyon"}
DIRECTIONS = {"n": "North", "s": "South", "e": "East", "w": "West", "ne": "Northeast", "nw": "Northwest",
              "se": "Southeast", "sw": "Southwest"}


def full_street_name(name):
    words = name.split()
    if not words:
        return name
    out = list(words)
    if len(out) > 1 and out[0].lower() in DIRECTIONS:
        out[0] = DIRECTIONS[out[0].lower()]
    if len(out) > 1 and out[-1].lower() in DIRECTIONS:
        out[-1] = DIRECTIONS[out[-1].lower()]
        if len(out) > 2 and out[-2].lower() in SUFFIXES:
            out[-2] = SUFFIXES[out[-2].lower()]
    elif len(out) > 1 and out[-1].lower() in SUFFIXES:
        out[-1] = SUFFIXES[out[-1].lower()]
    return " ".join(out)


def num(v):
    try:
        return int(str(v).strip())
    except (TypeError, ValueError):
        return None


def load_ranges(db, paths, bbox):
    """House number ranges along each side of every street, from the Census Bureau (public domain).
    Treker estimates your house number from where you are along the street."""
    import shapefile  # pyshp
    rows, cells, rid = [], [], 0
    for path in paths:
        try:
            reader = shapefile.Reader(path)
        except Exception as e:
            print(f"  skipping {path}: {e}", file=sys.stderr)
            continue
        fields = [f[0] for f in reader.fields[1:]]
        ix = {k: fields.index(k) for k in ("FULLNAME", "LFROMHN", "LTOHN", "RFROMHN", "RTOHN", "ZIPL", "ZIPR") if k in fields}
        if "FULLNAME" not in ix:
            continue
        for sr in reader.iterShapeRecords():
            rec = sr.record
            name = rec[ix["FULLNAME"]]
            lf, lt = num(rec[ix["LFROMHN"]]), num(rec[ix["LTOHN"]])
            rf, rt = num(rec[ix["RFROMHN"]]), num(rec[ix["RTOHN"]])
            if not name or (lf is None and rf is None):
                continue
            pts = sr.shape.points
            if len(pts) < 2:
                continue
            rid += 1
            blob = bytearray()
            cs = set()
            for lon, lat in pts:
                blob += struct.pack("<ii", round(lat * 1e6), round(lon * 1e6))
                cs.add(cell_of(lat, lon))
            rows.append((rid, full_street_name(name), lf, lt, rf, rt,
                         rec[ix["ZIPL"]] if "ZIPL" in ix else "", rec[ix["ZIPR"]] if "ZIPR" in ix else "", bytes(blob)))
            cells.extend((c, rid) for c in cs)
            if len(rows) > 20000:
                db.executemany("INSERT INTO ranges VALUES (?,?,?,?,?,?,?,?,?)", rows)
                db.executemany("INSERT INTO range_cells VALUES (?,?)", cells)
                rows.clear(); cells.clear()
    db.executemany("INSERT INTO ranges VALUES (?,?,?,?,?,?,?,?,?)", rows)
    db.executemany("INSERT INTO range_cells VALUES (?,?)", cells)
    print(f"  {rid} house number ranges", file=sys.stderr)


def tidy_street(name):
    """Address files often shout ("EMILY MORGAN CIR"); say it the normal way, in full."""
    name = " ".join(name.split())
    words = name.split()
    shouting = sum(1 for w in words if w.isupper() and len(w) > 1)
    if name.islower() or shouting * 2 >= len(words):
        # Mixed files like "EMILY MORGAN Circle" count as shouting too. Road prefixes keep their capitals.
        name = " ".join(w if any(ch.isdigit() for ch in w) or w.upper() in KEEP_CAPS else w.capitalize() for w in words)
    return full_street_name(name)


KEEP_CAPS = {"FM", "RM", "CR", "SH", "US", "IH", "NE", "NW", "SE", "SW", "II", "III", "IV", "PR", "SR", "HWY"}


def load_points(db, path):
    """Real address points (each house's own location), so house numbers are exact, not estimated."""
    import csv
    rows, n = [], 0
    with open(path, newline="", encoding="utf-8") as f:
        for r in csv.DictReader(f):
            num, street = (r.get("number") or "").strip(), (r.get("street") or "").strip()
            if not num or not street:
                continue
            try:
                lat, lon = float(r["lat"]), float(r["lon"])
            except (KeyError, ValueError):
                continue
            rows.append((num, tidy_street(street), "", (r.get("postcode") or "")[:5], lat, lon, cell_of(lat, lon)))
            n += 1
            if len(rows) > 50000:
                db.executemany("INSERT INTO addresses VALUES (?,?,?,?,?,?,?)", rows); rows.clear()
    db.executemany("INSERT INTO addresses VALUES (?,?,?,?,?,?,?)", rows)
    print(f"  {n} address points", file=sys.stderr)


# ---------------------------------------------------------------- places from Overture Maps

NAME_NOISE = {"the", "inc", "llc", "ltd", "co", "corp", "company", "store", "shop", "restaurant", "of", "and",
              "at", "a", "an", "by", "on", "in", "pllc", "pc", "pa", "lp", "llp", "dds", "md", "dba"}


def name_tokens(name):
    import re
    s = name.lower().replace("&", " and ").replace("'", "").replace("’", "")
    # Letters of any script count, so Japanese and Arabic names match too.
    return [t for t in re.split(r"[\W_]+", s) if t and t not in NAME_NOISE]


def same_name(a, b):
    """Whether two names are the same place: Walmart Supercenter and Walmart, H-E-B and HEB, Raising Cane's and
    Raising Canes Chicken Fingers. Names with nothing in common never match."""
    import difflib
    ta, tb = name_tokens(a), name_tokens(b)
    if not ta or not tb:
        return False
    ja, jb = "".join(ta), "".join(tb)
    if ja == jb:
        return True
    # Different numbers mean different places: Store 12 and Store 13, Terminal A Gate 4 and Gate 5.
    if {t for t in ta if any(ch.isdigit() for ch in t)} != {t for t in tb if any(ch.isdigit() for ch in t)}:
        return False
    if difflib.SequenceMatcher(None, ja, jb).ratio() >= 0.85:
        return True
    sa, sb = set(ta), set(tb)
    small, big = (sa, sb) if len(sa) <= len(sb) else (sb, sa)
    # Every word of the shorter name is in the longer one, and it isn't just one tiny generic word.
    if not small <= big:
        return False
    if len(small) >= 2 or len(next(iter(small))) >= 4:
        return True
    # A short single word, like CVS, only when the longer name starts with it: CVS Pharmacy.
    return len(next(iter(small))) >= 3 and (ja.startswith(jb) or jb.startswith(ja))


STREET_WORDS = {"rd", "road", "st", "street", "ave", "avenue", "dr", "drive", "blvd", "boulevard", "ln", "lane",
                "hwy", "highway", "pkwy", "parkway", "ct", "court", "cir", "circle", "way", "pl", "place", "fwy",
                "freeway", "farm", "to", "market", "n", "s", "e", "w", "north", "south", "east", "west"}


def address_key(addr):
    """1120 FM 359 Rd, 1120 FM359 and 1120 Farm to Market 359 all give the same key; suites are ignored."""
    import re
    if not addr:
        return ""
    a = re.split(r"\b(?:ste|suite|unit|apt|#)\b", addr.lower())[0]
    a = re.sub(r"\b(\d+)\s+(?:alt|alternate)\b", r"\1a", a)   # Hwy 90 Alt is Hwy 90A
    words = [w for w in re.split(r"[^a-z0-9]+", a) if w and w not in STREET_WORDS]
    if len(words) < 2 or not words[0][0].isdigit():
        return ""
    return "".join(words).replace("fm", "")


BIG_KINDS = ("school", "college", "university", "hospital", "park", "campus", "church", "place of learning",
             "stadium", "mall", "airport", "zoo", "cemetery", "golf")


def is_big(kind):
    k = (kind or "").lower()
    return any(b in k for b in BIG_KINDS)


def overture_kind(category):
    if not category:
        return "Place"
    return category.replace("_", " ").strip().capitalize()


# Kinds of business that are nearly always a registration at someone's house, not a place to go.
HOME_BASED = {"contractor", "home_service", "landscaping", "plumbing", "electrician", "roofing", "handyman",
              "cleaning_service", "home_cleaning", "carpet_cleaning", "pest_control", "lawn_service",
              "consultant", "business_consultant", "professional_services", "financial_service",
              "insurance_agency", "real_estate_agent", "real_estate_service", "photographer", "event_planner",
              "it_service_and_computer_repair", "software_development", "web_designer", "marketing_agency",
              "trucking_company", "freight_and_cargo_service", "construction_services", "general_contractor",
              "professional_service", "real_estate_service", "building_or_construction_service",
              "corporate_or_business_office", "media_service", "educational_service", "event_service",
              "business_to_business_service", "transportation_service", "personal_service"}

US_STATES = set("AL AK AZ AR CA CO CT DE FL GA HI ID IL IN IA KS KY LA ME MD MA MI MN MS MO MT NE NV NH NJ NM NY NC ND "
                "OH OK OR PA RI SC SD TN TX UT VT VA WA WV WI WY DC PR VI".split())


def looks_like_ad(name):
    """Listings named like search ads rather than businesses: "Plumber Richmond TX", "Locksmith Near Me"."""
    import re
    if re.search(r"\bnear me\b", name, re.I):
        return True
    words = name.replace(",", " ").split()
    return len(words) >= 3 and words[-1] in US_STATES


def source_names(raw):
    import json
    try:
        items = json.loads(raw) if raw else []
    except ValueError:
        return {raw.lower()} if raw else set()
    out = set()
    for it in items if isinstance(items, list) else [items]:
        if isinstance(it, dict):
            for k in ("dataset", "provider"):
                if it.get(k):
                    out.add(str(it[k]).lower())
    return out


def last_update(sources):
    """When any source last confirmed an Overture place, as an ISO date string; "" if unknown."""
    import json
    try:
        items = json.loads(sources) if sources else []
    except ValueError:
        return ""
    times = [str(it.get("update_time") or "") for it in (items if isinstance(items, list) else [items]) if isinstance(it, dict)]
    return max(times, default="")


def has_unit(addr):
    import re
    return bool(addr) and bool(re.search(r"\b(?:ste|suite|unit|apt|bldg|building|space|spc)\b|#\s*\w", addr.lower()))


FOOD_WORDS = ("restaurant", "food", "cafe", "coffee", "bar", "pub", "grill", "pizza", "diner", "bakery", "taco",
              "burger", "bistro", "eatery", "kitchen", "steak", "barbecue", "bbq", "sandwich", "donut", "ice cream")


def kind_family(kind):
    """Businesses that replace each other: any eating or drinking place counts as one sort."""
    k = (kind or "").lower()
    return "food" if any(w in k for w in FOOD_WORDS) else k


def merge_places(db, path):
    """
    Adds businesses and other places from Overture Maps (Foursquare, Microsoft, Meta, BrightQuery and
    others, matched together by Overture), to fill the gaps in OpenStreetMap, without duplicates:

    - Places Overture says have closed are dropped, and so is the OpenStreetMap place they match:
      that's how closed businesses still in OpenStreetMap disappear.
    - Overture places with low confidence, or only from a business registry and of a kind that's usually
      someone's home address, are left out.
    - An Overture place that matches an OpenStreetMap place (same name, within about 250 feet) isn't added
      again; its address and phone fill in what OpenStreetMap lacks.
    - Overture places that are the same as each other are kept once.
    - OpenStreetMap places mapped twice (a point and a building, say) are kept once.
    - Stale places: when businesses of the same sort, like two restaurants, share one address, no suite
      and the same spot, one has replaced the other. Only the one confirmed most recently is kept.
    - The same name at the same street address, however far apart: one listing was put in the wrong
      place. Only one is kept: OpenStreetMap's if it has it, otherwise the one nearest that address's
      real position on the map, otherwise the first.
    """
    import csv, json, math
    from collections import Counter, defaultdict

    def key(lat, lon, size=0.002):  # about 200 m
        return (int(math.floor(lat / size)), int(math.floor(lon / size)))

    def near(grid, lat, lon, reach=1):
        k = key(lat, lon)
        for dy in range(-reach, reach + 1):
            for dx in range(-reach, reach + 1):
                yield from grid.get((k[0] + dy, k[1] + dx), ())

    def dist(a, b, c, d):
        x = (d - b) * 111320 * math.cos(math.radians(a)); y = (c - a) * 110540
        return math.hypot(x, y)

    # OpenStreetMap places already in the map.
    osm = {}
    grid = defaultdict(list)
    for pid, name, kind, lat, lon, addr in db.execute("SELECT id, name, kind, lat, lon, address FROM pois"):
        osm[pid] = [name, kind, lat, lon, addr]
        grid[key(lat, lon)].append(pid)

    # 1. OpenStreetMap places mapped twice: same name within 60 m, like a gas station and its store, or a
    #    church and its building. Keep the more useful one: the place itself over a building, marker or
    #    parking lot, then the one with an address. Stops on each side of a street are separate, so stay.
    SEPARATE = {"Bus stop", "Transit stop", "Transit station", "Train station", "Tram stop", "Subway entrance",
                "Post box", "Charge point", "Pitch", "ATM", "Restrooms"}
    MINOR = {"Memorial", "Parking", "Attraction", "Grave yard", "Artwork", "Monument", "Plaque"}

    def rank(o):
        kind = o[1] or ""
        return (0 if kind in MINOR or kind.endswith(" building") else 1, 1 if o[4] else 0)

    drop = set()
    for pid, o in osm.items():
        name, kind, lat, lon, addr = o
        if pid in drop or kind in SEPARATE:
            continue
        for q in near(grid, lat, lon):
            if q == pid or q in drop:
                continue
            o2 = osm[q]
            if o2[1] in SEPARATE:
                continue
            if dist(lat, lon, o2[2], o2[3]) < 60 and name_tokens(name) == name_tokens(o2[0]):
                loser = q if rank(o) >= rank(o2) else pid
                drop.add(loser)
                if loser == pid:
                    break
    osm_dupes = len(drop)

    stats = Counter()
    rows = []
    with open(path, newline="", encoding="utf-8") as f:
        for r in csv.DictReader(f):
            try:
                lat, lon = float(r["lat"]), float(r["lon"]); conf = float(r.get("confidence") or 0)
            except ValueError:
                continue
            name = (r.get("name") or "").strip()
            if not name:
                continue
            rows.append((conf, name, lat, lon, r))
    rows.sort(key=lambda x: -x[0])
    stats["overture rows"] = len(rows)

    added = []
    agrid = defaultdict(list)
    new = []
    osm_seen = {}   # OpenStreetMap place -> when Overture's matching record was last updated
    for conf, name, lat, lon, r in rows:
        status = (r.get("operating_status") or "").lower()
        cat = (r.get("category") or "").lower()
        sources = r.get("sources") or ""
        names = source_names(sources)
        only_registry = bool(names) and all("brightquery" in n for n in names)
        # The OpenStreetMap place this is, if any.
        match = None
        street = " ".join((r.get("street") or "").replace("\\n", ", ").replace("\n", ", ").split())
        akey = address_key(street)
        big = is_big(overture_kind(cat))
        for q in near(grid, lat, lon, 3):
            if q in drop:
                continue
            n2, k2, la2, lo2, a2 = osm[q]
            d = dist(lat, lon, la2, lo2)
            exact = name_tokens(name) == name_tokens(n2)
            # Same name nearby; the exact same name farther off (150 m, or 450 m for campuses, parks and
            # the like, whose locations can be anywhere on the grounds); or a similar name at the same address.
            if (d < 80 and same_name(name, n2)) or (exact and d < (450 if big or is_big(k2) else 150)) or \
                    (akey and akey == address_key(a2) and d < 1000 and same_name(name, n2)):
                match = q; break
        if status in ("closed", "permanently_closed"):
            stats["closed in overture"] += 1
            if match is not None:
                drop.add(match); stats["closed osm places removed"] += 1
            continue
        if match is not None:
            stats["matched osm"] += 1
            osm_seen[match] = max(osm_seen.get(match, ""), last_update(sources))
            o = osm[match]
            ph, web = clean_phone(r.get("phone")), clean_website(r.get("website"))
            if ph or web:
                db.execute("UPDATE pois SET phone = CASE WHEN COALESCE(phone, '') = '' THEN ? ELSE phone END, "
                           "website = CASE WHEN COALESCE(website, '') = '' THEN ? ELSE website END WHERE id = ?", (ph, web, match))
                stats["osm contacts filled"] += 1
            if not o[4]:
                street = (r.get("street") or "").strip()
                if street:
                    db.execute("UPDATE pois SET address = ? WHERE id = ?", (street, match)); stats["osm addresses filled"] += 1
            continue
        if conf < 0.6:
            stats["low confidence"] += 1; continue
        if only_registry and (cat in HOME_BASED or conf < 0.8):
            stats["registry only, likely a home"] += 1; continue
        if looks_like_ad(name):
            stats["advert-style names"] += 1; continue
        # Already added from Overture under this or a similar name nearby.
        def same_place(a):
            d = dist(lat, lon, a[1], a[2])
            exact = name_tokens(name) == name_tokens(a[0])
            return (d < 50 and same_name(name, a[0])) or (exact and d < (450 if big else 150)) or \
                (akey and akey == a[3] and d < 1000 and same_name(name, a[0]))
        if any(same_place(added[i]) for i in near(agrid, lat, lon, 3)):
            stats["overture duplicates"] += 1; continue
        agrid[key(lat, lon)].append(len(added)); added.append((name, lat, lon, akey))
        new.append((name, overture_kind(cat), lat, lon, street, last_update(sources),
                    (clean_phone(r.get("phone")), clean_website(r.get("website")))))
        stats["added"] += 1

    # Stale places: the same address, no suite, the same spot and the same sort of business, under
    # different names: keep the one confirmed most recently.
    cands = [("new", i, n, k, la, lo, a, u) for i, (n, k, la, lo, a, u, _) in enumerate(new)]
    cands += [("osm", q, osm[q][0], osm[q][1], osm[q][2], osm[q][3], osm[q][4], u) for q, u in osm_seen.items() if q not in drop]
    groups = defaultdict(list)
    for c in cands:
        akey = address_key(c[6])
        if akey and c[7] and not has_unit(c[6]) and not is_big(c[3]):
            groups[(akey, kind_family(c[3]))].append(c)
    stale_new = set()
    for g in groups.values():
        if len(g) < 2:
            continue
        g.sort(key=lambda c: c[7], reverse=True)
        keep = g[0]
        for c in g[1:]:
            if same_name(c[2], keep[2]) or dist(c[4], c[5], keep[4], keep[5]) > 40:
                continue
            stats["stale, replaced at the same address"] += 1
            if c[0] == "new":
                stale_new.add(c[1])
            else:
                drop.add(c[1])
    new = [x[:5] + (x[6],) for i, x in enumerate(new) if i not in stale_new]

    # Same name, same street address, any distance: one listing is misplaced.
    def name_key(n):
        return " ".join(sorted(name_tokens(n)))
    osm_at = set()
    for q, (n, k, la, lo, a) in osm.items():
        if q not in drop and address_key(a):
            osm_at.add((name_key(n), address_key(a)))
    groups = defaultdict(list)
    keep_new = []
    for i, x in enumerate(new):
        akey = address_key(x[4])
        if not akey or not name_tokens(x[0]):
            keep_new.append(x); continue
        nk = (name_key(x[0]), akey)
        if nk in osm_at:
            stats["same name and address as OpenStreetMap, misplaced"] += 1
            continue
        groups[nk].append(x)
    def address_point(addr, la, lo):
        """Where the map's own address point for [addr] is, within about 30 km of (la, lo)."""
        import re
        m = re.match(r"\s*(\d+[a-z]?)\b", (addr or "").lower())
        if not m:
            return None
        want = address_key(addr)
        for num, street, alat, alon in db.execute(
                "SELECT number, street, lat, lon FROM addresses WHERE number = ? AND lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?",
                (m.group(1), la - 0.3, la + 0.3, lo - 0.3, lo + 0.3)):
            if address_key(f"{num} {street}") == want:
                return alat, alon
        return None
    dup_groups = sum(1 for g in groups.values() if len(g) > 1)
    if dup_groups:
        db.execute("CREATE INDEX IF NOT EXISTS tmp_address_number ON addresses(number)")
    for nk, g in groups.items():
        if len(g) == 1:
            keep_new.append(g[0]); continue
        pt = address_point(g[0][4], g[0][2], g[0][3])
        best = min(g, key=lambda x: dist(x[2], x[3], pt[0], pt[1])) if pt else g[0]
        keep_new.append(best)
        stats["same name and address, misplaced copy"] += len(g) - 1
    new = keep_new
    if dup_groups:
        db.execute("DROP INDEX IF EXISTS tmp_address_number")

    if drop:
        db.executemany("DELETE FROM pois WHERE id = ?", [(i,) for i in drop])
    nid = (db.execute("SELECT MAX(id) FROM pois").fetchone()[0] or 0) + 1
    db.executemany("INSERT INTO pois VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                   [(nid + i, n, k, la, lo, cell_of(la, lo), a, "", c[0], c[1], "") for i, (n, k, la, lo, a, c) in enumerate(new)])
    print(f"  places: {osm_dupes} OpenStreetMap duplicates removed, " + ", ".join(f"{v} {k}" for k, v in stats.items()), file=sys.stderr)
    cats = Counter(overture_kind((r.get("category") or "").lower()) for _, _, _, _, r in rows[:200000])
    print("  top Overture kinds: " + ", ".join(f"{k} {v}" for k, v in cats.most_common(25)), file=sys.stderr)


def merge_chains(db, path):
    """
    Opening hours, phone numbers and websites from All the Places (alltheplaces.xyz, CC0): store details
    that chains publish on their own store locators. Each is matched to a place already in the map (the
    same name or brand within about 150 m, or the same sort of place within 40 m). A store that isn't in
    the map at all, of a sort the map lists, is added under its brand name. A chain's own hours replace
    older hours from OpenStreetMap; its phone and website only fill in what's missing. Hours that can't
    be read for certain are left out.
    """
    import csv, json, math
    from collections import Counter, defaultdict

    def key(lat, lon, size=0.002):
        return (int(math.floor(lat / size)), int(math.floor(lon / size)))

    def dist(a, b, c, d):
        x = (d - b) * 111320 * math.cos(math.radians(a)); y = (c - a) * 110540
        return math.hypot(x, y)

    grid = defaultdict(list)
    places = {}
    for pid, name, lat, lon, phone, web, hours in db.execute("SELECT id, name, lat, lon, phone, website, hours FROM pois"):
        places[pid] = (name, lat, lon, phone or "", web or "", hours or "")
        grid[key(lat, lon)].append(pid)
    stats = Counter()
    updates = {}
    added = []
    kinds = {pid: k for pid, k in db.execute("SELECT id, kind FROM pois")}
    missing = Counter()
    with open(path, newline="", encoding="utf-8") as f:
        for r in csv.DictReader(f):
            try:
                lat, lon = float(r["lat"]), float(r["lon"])
            except (ValueError, KeyError, TypeError):
                continue
            stats["rows"] += 1
            names = [n for n in ((r.get("name") or "").strip(), (r.get("brand") or "").strip()) if n]
            if not names:
                continue
            hours = clean_hours(r.get("opening_hours"))
            phone = clean_phone(r.get("phone"))
            web = clean_website(r.get("website"))
            if r.get("opening_hours") and not hours:
                stats["hours not readable"] += 1
            if not (hours or phone or web):
                continue
            best, bd = None, 1e9
            k = key(lat, lon)
            exact = {"".join(name_tokens(n)) for n in names}
            for dy in (-2, -1, 0, 1, 2):
                for dx in (-2, -1, 0, 1, 2):
                    for pid in grid.get((k[0] + dy, k[1] + dx), ()):
                        p = places[pid]
                        d = dist(lat, lon, p[1], p[2])
                        # The exact same name within 300 m (a store in a mall, placed at the mall's middle),
                        # a similar one within 150 m.
                        reach = 300 if "".join(name_tokens(p[0])) in exact else 150
                        if d < reach and d < bd and any(same_name(n, p[0]) for n in names):
                            best, bd = pid, d
            tags = {}
            if r.get("tags"):
                try:
                    tags = json.loads(r["tags"])
                except ValueError:
                    tags = {}
            kind = poi_kind(tags) if tags else None
            if best is None and kind:
                # The same sort of place, right there, under another name: "CVS Pharmacy" mapped as "CVS #1234".
                for dy in (-1, 0, 1):
                    for dx in (-1, 0, 1):
                        for pid in grid.get((k[0] + dy, k[1] + dx), ()):
                            p = places[pid]
                            if kinds.get(pid) == kind and dist(lat, lon, p[1], p[2]) < 40:
                                best = pid
            if best is None:
                if not kind or kind in ("Bus stop", "Post box", "Atm", "ATM", "Vending machine", "Charging station", "Parcel locker", "Parking", "Parking entrance", "Bicycle parking", "Toilets", "Restrooms"):
                    stats["no matching place"] += 1
                    missing[(r.get("brand") or r.get("name") or "")[:40]] += 1
                    continue
                # A chain store the map doesn't have yet.
                nm_ = (r.get("brand") or "").strip() or (r.get("name") or "").strip()
                if any(same_name(nm_, a[0]) and dist(lat, lon, a[2], a[3]) < 60 for a in added[-50:]):
                    stats["duplicate chain rows"] += 1
                    continue
                added.append((nm_, kind, lat, lon, phone, web, hours))
                stats["chain stores added"] += 1
                continue
            name, la, lo, ph0, web0, h0 = places[best]
            u = updates.get(best, [ph0, web0, h0])
            if hours:
                if not u[2]:
                    stats["hours added"] += 1
                elif u[2] != hours:
                    stats["hours updated"] += 1
                u[2] = hours
            if phone and not u[0]:
                u[0] = phone; stats["phones added"] += 1
            if web and not u[1]:
                u[1] = web; stats["websites added"] += 1
            updates[best] = u
    db.executemany("UPDATE pois SET phone = ?, website = ?, hours = ? WHERE id = ?",
                   [(u[0], u[1], u[2], pid) for pid, u in updates.items()])
    nid = (db.execute("SELECT MAX(id) FROM pois").fetchone()[0] or 0) + 1
    db.executemany("INSERT INTO pois VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                   [(nid + i, n, kd, la, lo, cell_of(la, lo), "", "", ph, web, h) for i, (n, kd, la, lo, ph, web, h) in enumerate(added)])
    if missing:
        print("  chains not matched (no sort given): " + ", ".join(f"{k} {v}" for k, v in missing.most_common(15)), file=sys.stderr)
    print("  chains: " + ", ".join(f"{v} {k}" for k, v in stats.items()), file=sys.stderr)


def build_zip_cities(db):
    """The city each zip code's mail goes to, for places outside any city's limits (like Pecan Grove,
    whose mail says Richmond): the city most addresses in that zip code give."""
    rows = db.execute("""SELECT postcode, city, COUNT(*) n FROM addresses
                         WHERE postcode != '' AND city != '' GROUP BY postcode, city ORDER BY postcode, n DESC""").fetchall()
    best = {}
    for z, c, n in rows:
        best.setdefault(z[:5], c)
    db.executemany("INSERT OR REPLACE INTO zip_city VALUES (?,?)", best.items())
    print(f"  {len(best)} zip codes with a mailing city", file=sys.stderr)


def check(db, region_id=""):
    """Stops the build if the map is clearly broken, so a bad map never reaches anyone's phone."""
    q = lambda sql: db.execute(sql).fetchone()[0]
    problems = []
    if q("SELECT COUNT(*) FROM streets") < 100: problems.append("almost no streets")
    if q("SELECT COUNT(*) FROM junctions") < 50: problems.append("almost no intersections")
    # Outside the US a state's own boundary can be cut by its extract's edge (Sachsen-Anhalt); only US maps need one.
    if region_id.startswith("us-") and q("SELECT COUNT(*) FROM areas WHERE level = 'state'") < 1: problems.append("no state boundary")
    # Very small regions (like the U.S. Virgin Islands) may have no Census places, and Hawaii has
    # no incorporated cities at all, only census-designated places.
    if q("SELECT COUNT(*) FROM areas WHERE level IN ('city', 'cdp')") < 1 and q("SELECT COUNT(*) FROM streets") > 5000:
        problems.append("no city boundaries")
    if q("SELECT COUNT(*) FROM pois") < 50: problems.append("almost no places")
    return problems


SCHEMA = """
CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT);
CREATE TABLE streets (id INTEGER PRIMARY KEY, name TEXT, kind TEXT, geom BLOB, ref TEXT);
CREATE TABLE street_cells (cell INTEGER, street INTEGER);
CREATE TABLE junctions (id INTEGER PRIMARY KEY, lat REAL, lon REAL, names TEXT, cell INTEGER);
CREATE TABLE signals (lat REAL, lon REAL, cell INTEGER);
CREATE TABLE exits (lat REAL, lon REAL, number TEXT, name TEXT, destination TEXT, bearing REAL, cell INTEGER);
CREATE TABLE pois (id INTEGER PRIMARY KEY, name TEXT, kind TEXT, lat REAL, lon REAL, cell INTEGER, address TEXT, osm TEXT,
    phone TEXT, website TEXT, hours TEXT);
CREATE TABLE addresses (number TEXT, street TEXT, city TEXT, postcode TEXT, lat REAL, lon REAL, cell INTEGER);
CREATE TABLE ranges (id INTEGER PRIMARY KEY, street TEXT, lfrom INTEGER, lto INTEGER, rfrom INTEGER, rto INTEGER,
    zipl TEXT, zipr TEXT, geom BLOB);
CREATE TABLE range_cells (cell INTEGER, range INTEGER);
CREATE TABLE zip_city (zip TEXT PRIMARY KEY, city TEXT);
CREATE TABLE areas (id INTEGER PRIMARY KEY, level TEXT, name TEXT,
    minlat REAL, minlon REAL, maxlat REAL, maxlon REAL, geom BLOB);
"""

INDEXES = """
CREATE INDEX street_cells_cell ON street_cells(cell);
CREATE INDEX junctions_cell ON junctions(cell);
CREATE INDEX pois_cell ON pois(cell);
CREATE INDEX signals_cell ON signals(cell);
CREATE INDEX exits_cell ON exits(cell);
CREATE INDEX pois_name ON pois(name COLLATE NOCASE);
CREATE INDEX addresses_cell ON addresses(cell);
CREATE INDEX addresses_street ON addresses(street COLLATE NOCASE);
CREATE INDEX streets_name ON streets(name COLLATE NOCASE);
CREATE INDEX areas_box ON areas(minlat, maxlat);
CREATE INDEX range_cells_cell ON range_cells(cell);
"""


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("pbf")
    ap.add_argument("out")
    ap.add_argument("--id", required=True)
    ap.add_argument("--name", required=True)
    ap.add_argument("--zcta", help="Census ZCTA shapefile for exact zip code areas")
    ap.add_argument("--census", nargs="*", default=[],
                    help="Census shapefiles for state, county and city areas (tl_*_state, tl_*_county, tl_*_place)")
    ap.add_argument("--country", help="Country name for the whole region, e.g. United States")
    ap.add_argument("--state", help="State or nation for the whole region when the extract cuts its boundary off, e.g. England")
    ap.add_argument("--outline", help="Osmosis .poly outline of the region: the --state area if given, and the map's edge")
    ap.add_argument("--lang", default="", help="Prefer names in this language (name:xx) where mapped, e.g. en")
    ap.add_argument("--addrfeat", nargs="*", default=[], help="Census ADDRFEAT shapefiles: house number ranges along streets")
    ap.add_argument("--places", help="CSV of places from Overture Maps, merged with OpenStreetMap's without duplicates")
    ap.add_argument("--chains", help="CSV of chain store details from All the Places (lat,lon,name,brand,phone,website,opening_hours)")
    ap.add_argument("--points", help="CSV of address points (number,street,unit,postcode,lat,lon), e.g. from Overture Maps")
    args = ap.parse_args()
    global NAME_LANG
    NAME_LANG = args.lang.strip()

    print("Pass 1: finding junctions", file=sys.stderr)
    p1 = Pass1()
    p1.apply_file(args.pbf)
    junctions = p1.junction_nodes()
    del p1
    print(f"  {len(junctions)} junction nodes", file=sys.stderr)

    db = sqlite3.connect(args.out)
    db.executescript("PRAGMA journal_mode=OFF; PRAGMA synchronous=OFF; PRAGMA page_size=4096;")
    db.executescript(SCHEMA)

    print("Pass 2: streets, places, addresses, areas", file=sys.stderr)
    p2 = Pass2(db, junctions)
    p2.apply_file(args.pbf, locations=True, idx="flex_mem")
    # Highway exits that have a number, a name or signs, with the way their ramp leaves.
    exits = []
    for nid, (la, lo, num, name, exit_to) in p2.exit_nodes.items():
        ramp = p2.exit_ramps.get(nid)
        if ramp is None:
            continue
        dest = ramp[1] or exit_to.replace(";", ", ")
        if num or name or dest:
            exits.append((la, lo, num, name, dest, round(ramp[0], 1), cell_of(la, lo)))
    db.executemany("INSERT INTO exits VALUES (?,?,?,?,?,?,?)", exits)
    print(f"  {len(exits)} highway exits", file=sys.stderr)
    p2.flush(force=True)

    rows = []
    for i, pos in enumerate(p2.junction_pos):
        if pos is None:
            continue
        names = sorted(p2.junction_names[i])
        rows.append((i, pos[0], pos[1], "|".join(names), cell_of(pos[0], pos[1])))
    db.executemany("INSERT INTO junctions VALUES (?,?,?,?,?)", rows)

    # Neighborhoods mapped only as points become small round areas (about 600 m across).
    import math
    from shapely.affinity import scale as stretch
    from shapely.geometry import Point
    for kind, name, lat, lon in p2.place_nodes:
        if kind == "neighborhood":
            p2.areas.append(("neighborhood", name, Point(lon, lat).buffer(0.004, quad_segs=4)))
        else:
            # Kilometres to degrees: the same distance east-west as north-south.
            r = TOWN_RADIUS[kind] / 111.0
            circle = stretch(Point(lon, lat).buffer(r, quad_segs=8), xfact=1 / max(0.2, math.cos(math.radians(lat))), yfact=1)
            p2.areas.append(("city", name, circle))

    b = p2.bbox
    if args.zcta:
        p2.areas = [a for a in p2.areas if a[0] != "zip"] + list(zcta_areas(args.zcta, b))
    # State, county and city boundaries from the Census Bureau replace OpenStreetMap's: regional
    # OpenStreetMap extracts cut big boundaries at their edges, and the Census ones are official.
    for path in args.census:
        level = "state" if "_state" in path else "county" if "_county" in path else "city"
        found = list(census_areas(path, b, level))
        if found:
            p2.areas = [a for a in p2.areas if a[0] != level and not (level == "city" and a[0] == "cdp")] + found
    if args.state:
        # A county extract cuts the boundary of the nation around it, so the area is the region's own outline.
        if args.outline:
            sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
            from region_shape import read_poly
            geom = read_poly(args.outline)
        else:
            geom = box(b[1] - 0.05, b[0] - 0.05, b[3] + 0.05, b[2] + 0.05)
        p2.areas = [a for a in p2.areas if a[0] != "state"]
        p2.areas.append(("state", args.state, geom))
    if args.country:
        p2.areas = [a for a in p2.areas if a[0] != "country"]
        p2.areas.append(("country", args.country, box(b[1] - 0.5, b[0] - 0.5, b[3] + 0.5, b[2] + 0.5)))

    if args.addrfeat:
        load_ranges(db, args.addrfeat, b)
    if args.points:
        load_points(db, args.points)
    build_zip_cities(db)
    if args.places:
        merge_places(db, args.places)
    if args.chains:
        merge_chains(db, args.chains)
    q = lambda sql: db.execute(sql).fetchone()[0]
    counts = {c: q(f"SELECT COUNT(*) FROM pois WHERE COALESCE({c}, '') != ''") for c in ("phone", "website", "hours")}
    print(f"  contact details: {counts['phone']} phones, {counts['website']} websites, "
          f"{counts['hours']} with opening hours, of {q('SELECT COUNT(*) FROM pois')} places", file=sys.stderr)

    arows = []
    for i, (level, name, geom) in enumerate(p2.areas):
        minx, miny, maxx, maxy = geom.bounds
        arows.append((i + 1, level, name, miny, minx, maxy, maxx, pack_rings(geom)))
    db.executemany("INSERT INTO areas VALUES (?,?,?,?,?,?,?,?)", arows)

    b = p2.bbox
    # Long roads, rivers and relations reach far outside a state; what the map covers is the state itself,
    # so overlapping boxes don't make the app pick a neighbouring state's map.
    own = [g for lv, n, g in p2.areas if lv == "state" and n in (args.state, args.name)]
    if args.outline:
        sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
        from region_shape import read_poly as _rp
        own = [_rp(args.outline)]
    if own:
        x0, y0, x1, y1 = own[0].bounds
        b = [max(b[0], y0 - 0.05), max(b[1], x0 - 0.05), min(b[2], y1 + 0.05), min(b[3], x1 + 0.05)]
    if args.outline:
        # Long ways and relations reach well outside a county extract; what the map covers is its outline.
        sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
        from region_shape import read_poly
        x0, y0, x1, y1 = read_poly(args.outline).bounds
        b = [max(b[0], y0), max(b[1], x0), min(b[2], y1), min(b[3], x1)]
    meta = {
        "id": args.id, "name": args.name, "format": "1",
        "minlat": b[0], "minlon": b[1], "maxlat": b[2], "maxlon": b[3],
        "built": datetime.date.today().isoformat(),
    }
    db.executemany("INSERT INTO meta VALUES (?,?)", [(k, str(v)) for k, v in meta.items()])
    db.executescript(INDEXES)
    db.commit()
    if not args.id.startswith("test"):
        problems = check(db, args.id)
        if problems:
            raise SystemExit("Map check failed: " + ", ".join(problems))
    db.execute("VACUUM")
    db.close()
    counts = {t: sqlite3.connect(args.out).execute(f"SELECT COUNT(*) FROM {t}").fetchone()[0]
              for t in ("streets", "junctions", "pois", "addresses", "areas")}
    print("Done:", counts, file=sys.stderr)


if __name__ == "__main__":
    main()
