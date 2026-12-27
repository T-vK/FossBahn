#!/usr/bin/env python3
"""Build a compact EVA stop directory from db-hafas-stations 2.0.0 full.ndjson."""

import gzip
import io
import json
import sys
import tarfile
import urllib.request
from pathlib import Path

ASSETS = Path(__file__).resolve().parents[1] / "app/src/main/assets/openbahn"
SOURCE = "https://registry.npmjs.org/db-hafas-stations/-/db-hafas-stations-2.0.0.tgz"


def write_index(source):
    railway_ids = {
        line.split("\t", 1)[0]
        for line in (ASSETS / "stations.tsv").read_text(encoding="utf-8").splitlines()
        if not line.startswith("#")
    }
    rows = {}
    for line in source:
        stop = json.loads(line)
        eva = stop["id"]
        name = " ".join(stop["name"].split())
        coords = stop.get("location") or {}
        lat, lon = coords.get("latitude"), coords.get("longitude")
        if not eva.isascii() or not eva.isdigit() or eva in railway_ids or not name:
            continue
        if lat is None or lon is None or not (-90 <= lat <= 90 and -180 <= lon <= 180):
            continue
        rows[eva] = f"{eva}\t{name}\t{lat:.6f}\t{lon:.6f}\t3\n"

    with (ASSETS / "transit-stops.tsv.gz").open("wb") as file:
        with gzip.GzipFile(filename="", fileobj=file, mode="wb", mtime=0) as compressed:
            with io.TextIOWrapper(compressed, encoding="utf-8", newline="\n") as out:
                out.write("# Derived from db-hafas-stations 2.0.0. See transit-stops-LICENSE.txt.\n")
                out.writelines(rows[eva] for eva in sorted(rows))
    print(f"Wrote {len(rows):,} additional transit stops")


if __name__ == "__main__":
    if len(sys.argv) > 1:
        with Path(sys.argv[1]).open(encoding="utf-8") as source:
            write_index(source)
    else:
        with urllib.request.urlopen(SOURCE, timeout=90) as response:
            with tarfile.open(fileobj=response, mode="r|gz") as archive:
                for member in archive:
                    if member.name == "package/full.ndjson":
                        with archive.extractfile(member) as source:
                            write_index(source)
                        break
                else:
                    raise RuntimeError("full.ndjson was missing from the source archive")
