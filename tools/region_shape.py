"""The outline of the region being built: the Census state for U.S. regions (FIPS set), otherwise
Geofabrik's .poly file for the extract (work/region.poly)."""
import os


def region_shape():
    from shapely.geometry import Polygon, MultiPolygon, shape
    fips = os.environ.get("FIPS", "").strip()
    if fips:
        import shapefile
        r = shapefile.Reader("census/tl_2025_us_state.shp")
        f = [x[0] for x in r.fields[1:]]
        for sr in r.iterShapeRecords():
            if sr.record[f.index("STATEFP")] == fips:
                return shape(sr.shape.__geo_interface__)
        raise SystemExit(f"No Census state {fips}")
    return read_poly("work/region.poly")


def read_poly(path):
    from shapely.geometry import Polygon, MultiPolygon
    # Osmosis .poly: a name line, then sections of "lon lat" lines each ending in END; a section whose
    # name starts with ! is a hole in the one before it.
    lines = [l.strip() for l in open(path) if l.strip()]
    parts, holes, i = [], [], 1
    while i < len(lines) and lines[i] != "END":
        name = lines[i]; i += 1
        ring = []
        while lines[i] != "END":
            x, y = lines[i].split()[:2]; ring.append((float(x), float(y))); i += 1
        i += 1
        (holes if name.startswith("!") else parts).append(ring)
    polys = [Polygon(p) for p in parts]
    geom = MultiPolygon(polys) if len(polys) > 1 else polys[0]
    for h in holes:
        geom = geom.difference(Polygon(h))
    return geom.buffer(0)


def lon_lat_sql(shape, lon, lat):
    """A WHERE clause for points in the shape's box. A region that crosses the 180th meridian (Alaska's
    Aleutians) has a box spanning the whole world, so it gets one box east of 180 and one west of it."""
    x0, y0, x1, y1 = shape.bounds
    if x1 - x0 <= 180:
        return f"{lon} BETWEEN {x0} AND {x1} AND {lat} BETWEEN {y0} AND {y1}"
    from shapely.geometry import box
    boxes = []
    for half in (box(-180, -90, 0, 90), box(0, -90, 180, 90)):
        part = shape.intersection(half)
        if not part.is_empty:
            a, b, c, d = part.bounds
            boxes.append(f"({lon} BETWEEN {a} AND {c} AND {lat} BETWEEN {b} AND {d})")
    return "(" + " OR ".join(boxes) + ")"
