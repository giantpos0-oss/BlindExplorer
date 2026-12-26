"""
Chain store details from All the Places (alltheplaces.xyz, CC0): every store with opening hours, a phone
number or a website, as one small CSV (lat,lon,name,brand,phone,website,opening_hours) that each map
build then cuts down to its own region.

    python3 tools/chains.py out.csv              # everywhere
    python3 tools/chains.py out.csv --cc US,GB   # only some countries

All the Places publishes each run as a Parquet file; its newest run is named in runs/latest.json.
The column layout is found from the file itself, so a change upstream shows up as a clear message.
"""
import argparse
import json
import sys
import urllib.request

LATEST = "https://data.alltheplaces.xyz/runs/latest.json"
WANT = ["name", "brand", "phone", "website", "opening_hours"]


KIND_KEYS = ("amenity", "shop", "tourism", "leisure", "healthcare", "office", "craft", "highway")

# Rough boxes around each country a map is built for, for stores whose country isn't given.
BOXES = {
    "US": [(-180, 17.5, -64.5, 72)], "GB": [(-8.7, 49.8, 1.8, 60.9)], "LB": [(35.0, 33.0, 36.7, 34.7)],
    "PA": [(-83.1, 7.0, -77.1, 9.7)], "JP": [(122.9, 24.0, 146.0, 45.6)], "DE": [(5.8, 47.2, 15.1, 55.1)], "TR": [(25.6, 35.8, 44.9, 42.2)], "NL": [(3.3, 50.7, 7.3, 53.6)], "CZ": [(12.0, 48.5, 18.9, 51.1)], "LK": [(79.5, 5.9, 82.0, 9.9)], "IN": [(68.0, 6.5, 97.5, 35.7)], "PL": [(14.1, 49.0, 24.2, 54.9)], "TW": [(118.2, 21.8, 122.1, 26.4)], "MY": [(99.6, 0.8, 119.3, 7.4)], "IT": [(6.6, 36.6, 18.6, 47.1)],
}


def from_zip(url, out, ccs):
    """Reads the run's zip of GeoJSON files (one per store chain), when there's no Parquet file."""
    import csv, io, os, subprocess, zipfile
    path = "atp-output.zip"
    if not os.path.exists(path):
        subprocess.run(["curl", "-fsSL", "--retry", "5", "--retry-delay", "20", "-A",
                        "BlindExplorer map builder (github.com/giantpos0-oss/BlindExplorer)", "-o", path, url], check=True)
    boxes = [b for c in ccs for b in BOXES.get(c, [])]
    n = h = 0
    with zipfile.ZipFile(path) as z, open(out, "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(["lat", "lon", "name", "brand", "phone", "website", "opening_hours", "tags"])
        for info in z.infolist():
            if info.is_dir() or not info.filename.endswith((".geojson", ".json", ".ndjson")):
                continue
            with z.open(info) as fh:
                text = io.TextIOWrapper(fh, encoding="utf-8", errors="replace").read()
            text = text.strip()
            if not text:
                continue
            try:
                feats = json.loads(text).get("features", []) if '"FeatureCollection"' in text[:300] else None
            except ValueError:
                feats = None
            if feats is None:
                feats = []
                for line in text.splitlines():
                    line = line.strip().rstrip(",")
                    if line.startswith("{"):
                        try:
                            feats.append(json.loads(line))
                        except ValueError:
                            pass
            for ft in feats:
                pr = ft.get("properties") or {}
                g = ft.get("geometry") or {}
                if g.get("type") != "Point":
                    continue
                try:
                    lon, lat = float(g["coordinates"][0]), float(g["coordinates"][1])
                except (KeyError, IndexError, TypeError, ValueError):
                    continue
                hours, phone, web = pr.get("opening_hours"), pr.get("phone"), pr.get("website")
                name, brand = pr.get("name"), pr.get("brand")
                if not (hours or phone or web) or not (name or brand):
                    continue
                if ccs:
                    cc = (pr.get("addr:country") or "").upper()
                    if cc:
                        if cc not in ccs:
                            continue
                    elif not any(x0 <= lon <= x1 and y0 <= lat <= y1 for x0, y0, x1, y1 in boxes):
                        continue
                # What sort of place it is, in OpenStreetMap's words, so a store missing from the map can be added.
                kind = {k: pr[k] for k in KIND_KEYS if isinstance(pr.get(k), str)}
                w.writerow([round(lat, 6), round(lon, 6), name or "", brand or "", phone or "", web or "", hours or "",
                            json.dumps(kind, ensure_ascii=False) if kind else ""])
                n += 1; h += bool(hours)
    print(f"{n} chain stores, {h} with opening hours", file=sys.stderr)
    if n == 0:
        raise SystemExit("No chain stores read from All the Places")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out")
    ap.add_argument("--cc", default="", help="Country codes to keep, comma separated (empty keeps all)")
    ap.add_argument("--url", default="", help="Parquet file to read instead of the newest run")
    args = ap.parse_args()

    import duckdb
    url = args.url
    if not url:
        req = urllib.request.Request(LATEST, headers={"User-Agent": "BlindExplorer map builder (github.com/giantpos0-oss/BlindExplorer)"})
        info = json.load(urllib.request.urlopen(req, timeout=60))
        url = info.get("parquet_url") or ""
        print("All the Places run:", info.get("run_id"), url, file=sys.stderr)
        ccs = {c.strip().upper() for c in args.cc.split(",") if c.strip()}
        try:
            req = urllib.request.Request(url, method="HEAD", headers={"User-Agent": "BlindExplorer map builder"})
            urllib.request.urlopen(req, timeout=60)
        except Exception as e:
            print(f"No Parquet file ({e}); reading the zip instead: {info.get('output_url')}", file=sys.stderr)
            return from_zip(info["output_url"], args.out, ccs)

    con = duckdb.connect()
    con.execute("INSTALL httpfs; LOAD httpfs;")
    con.execute("INSTALL spatial; LOAD spatial;")
    src = f"read_parquet('{url}')"
    schema = con.execute(f"DESCRIBE SELECT * FROM {src}").fetchall()
    cols = {r[0]: r[1] for r in schema}
    print("Columns:", ", ".join(f"{k} {v}" for k, v in cols.items()), file=sys.stderr)

    def field(key):
        for k in (key, key.replace(":", "_"), f"properties.{key}"):
            if k in cols:
                return f'CAST("{k}" AS VARCHAR)'
        if "properties" in cols:
            t = cols["properties"].upper()
            if t.startswith("STRUCT"):
                return f"CAST(properties['{key}'] AS VARCHAR)" if f'"{key}"' in cols["properties"] or f" {key} " in cols["properties"] else "NULL"
            if t.startswith("MAP"):
                return f"CAST(element_at(properties, '{key}')[1] AS VARCHAR)"
            return f"json_extract_string(properties, '$.\"{key}\"')"
        if "tags" in cols:
            return f"json_extract_string(CAST(tags AS JSON), '$.\"{key}\"')"
        return "NULL"

    if "lat" in cols and "lon" in cols:
        lat, lon = "CAST(lat AS DOUBLE)", "CAST(lon AS DOUBLE)"
    elif "latitude" in cols and "longitude" in cols:
        lat, lon = "CAST(latitude AS DOUBLE)", "CAST(longitude AS DOUBLE)"
    elif "geometry" in cols:
        g = "geometry" if "GEOMETRY" in cols["geometry"].upper() else "ST_GeomFromWKB(geometry)"
        lat, lon = f"ST_Y(ST_Centroid({g}))", f"ST_X(ST_Centroid({g}))"
    else:
        raise SystemExit("Can't find coordinates in All the Places columns: " + ", ".join(cols))

    sel = {k: field(k) for k in WANT}
    print("Reading:", json.dumps(sel), file=sys.stderr)
    where = [f"({sel['opening_hours']} IS NOT NULL OR {sel['phone']} IS NOT NULL OR {sel['website']} IS NOT NULL)",
             f"({sel['name']} IS NOT NULL OR {sel['brand']} IS NOT NULL)"]
    if args.cc:
        cc_field = field("addr:country")
        codes = ",".join(f"'{c.strip().upper()}'" for c in args.cc.split(",") if c.strip())
        if cc_field != "NULL":
            where.append(f"upper({cc_field}) IN ({codes})")
    sql = f"""
        COPY (SELECT {lat} AS lat, {lon} AS lon, {sel['name']} AS name, {sel['brand']} AS brand,
                     {sel['phone']} AS phone, {sel['website']} AS website, {sel['opening_hours']} AS opening_hours, NULL AS tags
              FROM {src} WHERE {' AND '.join(where)})
        TO '{args.out}' (HEADER, DELIMITER ',')
    """
    con.execute(sql)
    n, h, p, w = con.execute(f"""SELECT COUNT(*), COUNT(opening_hours), COUNT(phone), COUNT(website)
                                 FROM read_csv_auto('{args.out}', all_varchar=true)""").fetchone()
    print(f"{n} chain stores: {h} with opening hours, {p} with phones, {w} with websites", file=sys.stderr)
    if n == 0:
        raise SystemExit("No chain stores read from All the Places")


if __name__ == "__main__":
    main()
