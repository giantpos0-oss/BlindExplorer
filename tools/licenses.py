#!/usr/bin/env python3
"""
Writes docs/open-source-licenses.md, shown by Open source licenses on the Help tab: every open source
project and data source BlindExplorer includes or downloads, what it's used for, its license, and the
full license text, fetched from each project at build time so it's always the project's own wording.

Run by the app build (.github/workflows/build.yml) before Gradle, so the file is bundled as an asset.
Plain text only, # headings and - bullets, for the in-app reader.
"""
import sys
import time
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
APACHE = (ROOT / "tools" / "Apache-2.0.txt").read_text()

# name, what it does, license, URLs of the license text to try in order (None: the Apache 2.0 text kept here)
PROJECTS = [
    ("ONNX Runtime, by Microsoft", "runs the camera's text reading and traffic light models", "MIT License",
     ["https://raw.githubusercontent.com/microsoft/onnxruntime/v1.22.0/LICENSE",
      "https://raw.githubusercontent.com/microsoft/onnxruntime/main/LICENSE"]),
    ("sherpa-onnx, by the k2-fsa project", "runs the Parakeet speech recognition", "Apache License 2.0",
     ["https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/v2.0.3/LICENSE",
      "https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/master/LICENSE"]),
    ("Vosk, by Alpha Cephei", "the quick speech recognizer and its small English model", "Apache License 2.0",
     ["https://raw.githubusercontent.com/alphacep/vosk-api/master/COPYING",
      "https://raw.githubusercontent.com/alphacep/vosk-api/master/LICENSE"]),
    ("Parakeet TDT 0.6B v3, by NVIDIA", "the accurate speech recognition model, downloaded if you choose it. "
     "BlindExplorer uses the int8 ONNX version made by the sherpa-onnx project. Model page: "
     "huggingface.co/nvidia/parakeet-tdt-0.6b-v3", "Creative Commons Attribution 4.0 International (CC BY 4.0)",
     ["https://creativecommons.org/licenses/by/4.0/legalcode.txt"]),
    ("Valhalla routing engine", "makes routes on your phone, and builds the routing part of each offline map", "MIT License",
     ["https://raw.githubusercontent.com/valhalla/valhalla/master/COPYING",
      "https://raw.githubusercontent.com/valhalla/valhalla/master/LICENSE"]),
    ("valhalla-mobile, by Rallista", "brings the Valhalla routing engine to Android", "MIT License",
     ["https://raw.githubusercontent.com/Rallista/valhalla-mobile/main/LICENSE",
      "https://raw.githubusercontent.com/Rallista/valhalla-mobile/main/LICENSE.md"]),
    ("PaddleOCR, by the PaddlePaddle authors", "the camera's text reading models", "Apache License 2.0",
     ["https://raw.githubusercontent.com/PaddlePaddle/PaddleOCR/main/LICENSE"]),
    ("YOLOX, by Megvii", "the camera's traffic light spotting model, YOLOX-Nano", "Apache License 2.0",
     ["https://raw.githubusercontent.com/Megvii-BaseDetection/YOLOX/main/LICENSE"]),
    ("Java Native Access (JNA)", "connects Vosk to the app", "Apache License 2.0 (JNA is offered under Apache 2.0 or LGPL 2.1)",
     None),
    ("Android Jetpack libraries and Kotlin, by Google and JetBrains", "the app's screens, background work and camera", "Apache License 2.0",
     None),
]

DATA = """# Map data and other information

- Map data © OpenStreetMap contributors, available under the Open Database License (ODbL) 1.0. License: opendatacommons.org/licenses/odbl/1-0. More: openstreetmap.org/copyright.
- Businesses, other places and address points from Overture Maps (overturemaps.org). Most of Overture's places are under the Community Data License Agreement Permissive 2.0, text at cdla.dev/permissive-2-0. Places from Foursquare Open Source Places are under the Apache License 2.0, text below in this page.
- In the United States: state, county, city and zip code areas, and house number ranges, from the U.S. Census Bureau's TIGER/Line files, which are in the public domain.
- Public transit trips from Transitous (transitous.org), a free community service using open timetable data. Its data sources are listed at transitous.org/sources.
"""


def fetch(urls):
    for url in urls:
        for attempt in range(3):
            try:
                req = urllib.request.Request(url, headers={"User-Agent": "BlindExplorer build (github.com/giantpos0-oss/BlindExplorer)"})
                text = urllib.request.urlopen(req, timeout=30).read().decode("utf-8", "replace")
                if len(text) > 200:
                    return text
            except Exception as e:
                print(f"  {url}: {e}", file=sys.stderr)
                time.sleep(3)
    return None


def plain(text):
    # Lines that start like headings or bullets would be read as structure by the in-app reader.
    out = []
    for line in text.replace("\r", "").splitlines():
        s = line.strip()
        if s.startswith("#"):
            s = s.lstrip("#").strip()
        out.append(s)
    return "\n".join(out).strip()


def main():
    parts = ["# Open source licenses", "",
             "BlindExplorer is free software under the GNU General Public License version 3. It's built with the open source projects and open data below, which their authors share freely as long as they're credited and their licenses come with the app. Thank you to all of them.", ""]
    missing = []
    for name, use, lic, urls in PROJECTS:
        parts += [f"# {name}", "", f"- Used for: {use}.", f"- License: {lic}.", ""]
        text = APACHE if urls is None else fetch(urls)
        if text is None:
            missing.append(name)
            parts += [f"The license text is at {urls[0]}", ""]
        else:
            parts += [plain(text), ""]
    parts += [DATA, "# Apache License 2.0 text", "", plain(APACHE), ""]
    out = ROOT / "docs" / "open-source-licenses.md"
    out.write_text("\n".join(parts))
    print(f"Wrote {out}, {out.stat().st_size} bytes")
    if missing:
        print("::warning title=License texts::Couldn't fetch: " + ", ".join(missing))


main()
