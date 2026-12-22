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
        if not url:
            raise SystemExit("All the Places latest.json has no parquet_url: " + json.dumps(info)[:500])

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
                     {sel['phone']} AS phone, {sel['website']} AS website, {sel['opening_hours']} AS opening_hours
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
