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
