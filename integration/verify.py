"""Check both full playback logs. Export only fixture labels, timings and decoder names."""

import argparse
import csv
from pathlib import Path
import re
import sys

HERE = Path(__file__).resolve().parent
METRICS = ("actualMs", "last", "expected", "activeFrames", "end", "lookupMs",
           "firstMs", "mediaMs", "catalogMatch", "route")


def fixtures():
    expected = {}
    for name in ("tracks.tsv", "links.tsv"):
        with (HERE / name).open(encoding="utf-8") as file:
            for label, _, _, _, duration in csv.reader(file, delimiter="\t"):
                if label in expected:
                    raise ValueError(f"duplicate label {label}")
                expected[label] = int(duration)
    return expected


def check(path, version, expected):
    text = path.read_text(encoding="utf-8", errors="replace")
    if f"Starting Launcher v{version} using Java 21." not in text:
        raise ValueError(f"{version} Java 21 startup missing")
    starts = {}
    results = {}
    for line in text.splitlines():
        if not line.startswith("GATE ") or line.startswith("GATE DONE "):
            continue
        _, label, status, *fields = line.split()
        if label not in expected:
            raise ValueError("unexpected fixture")
        if status == "START" and label not in starts:
            starts[label] = fields[0]
        elif status == "PASS" and label in starts and label not in results:
            values = dict(field.split("=", 1) for field in fields)
            if set(values) != set(METRICS):
                raise ValueError(f"unexpected metric set for {label}")
            if any(not re.fullmatch(r"[a-zA-Z0-9_>.$-]+", value)
                   for value in [starts[label], *values.values()]):
                raise ValueError(f"invalid metric for {label}")
            actual = int(values["actualMs"])
            last = int(values["last"])
            duration = int(values["expected"])
            media = int(values["mediaMs"])
            if (values["end"] != "FINISHED" or int(values["activeFrames"]) * 40 <= actual
                    or int(values["firstMs"]) < 0 or not values["route"]):
                raise ValueError(f"bad audio or end reason for {label}")
            if label == "TTS":
                valid = 300 < actual < 15000
            else:
                def matches(reference):
                    return max(abs(actual - reference), abs(last - reference)) < 2500
                valid = matches(duration) or (
                    abs(media - expected[label]) < 2500 and matches(media) and matches(expected[label]))
            if not valid:
                raise ValueError(f"duration mismatch for {label}")
            results[label] = [version, label, starts[label], *(values[key] for key in METRICS)]
        else:
            raise ValueError(f"{version} {label} incomplete or duplicated")
    if results.keys() != expected.keys() or text.splitlines().count("GATE DONE true") != 1:
        raise ValueError(f"{version} missing results or completion")
    return [results[label] for label in expected]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log422", type=Path)
    parser.add_argument("log430", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    expected = fixtures()
    rows = check(args.log422, "4.2.2", expected) + check(args.log430, "4.3.0", expected)
    with args.output.open("w", encoding="utf-8", newline="") as file:
        writer = csv.writer(file)
        writer.writerow(["Lavalink", "label", "source", *METRICS])
        writer.writerows(rows)
    print(f"Verified {len(rows)} decoded playbacks across both nodes")


if __name__ == "__main__":
    try:
        main()
    except ValueError as error:
        sys.exit(str(error))
