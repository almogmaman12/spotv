"""Build a small local reference catalog from AcoustID's CC BY-SA JSONL shards."""
import argparse
from datetime import date
import gzip
import json
from pathlib import Path
from urllib.request import Request, urlopen
from uuid import UUID

BASE = "https://data.acoustid.org/"
ATTRIBUTION = {"name": "AcoustID", "source": "https://acoustid.org/database",
               "license": "CC BY-SA 3.0", "licenseUrl": "https://creativecommons.org/licenses/by-sa/3.0/"}
KINDS = ("track_mbid", "track_fingerprint", "fingerprint")
FINGERPRINT_BUDGET_BYTES = 140_000_000
MAX_RECORDINGS = 30

def records(day, kind):
    """Read a known, official directory/file only; don't persist the daily dump."""
    if kind not in KINDS:
        raise ValueError("unknown shard kind")
    prefix = f"{BASE}{day:%Y}/{day:%Y-%m}/"
    name = f"{day.isoformat()}-{kind}-update.jsonl.gz"
    opener = lambda path: urlopen(Request(path, headers={"User-Agent": "SpotvRadio-catalog/0.1"}), timeout=18)
    with opener(prefix + "index.json") as idx:
        manifest = json.loads(idx.read(1_500_000))
    advertised = next((row for row in manifest if row.get("name") == name), None)
    if advertised is None:
        return
    if not 0 < advertised.get("size", 0) <= FINGERPRINT_BUDGET_BYTES:
        raise ValueError(f"Shard exceeds lab download budget: {name}")
    with opener(prefix + name) as response, gzip.GzipFile(fileobj=response) as archive:
        for raw in archive:
            if len(raw) > 150_000:
                raise ValueError(f"Unexpected oversized record in {name}")
            row = json.loads(raw)
            if isinstance(row, dict):
                yield row

def unsigned_frames(value):
    if (not isinstance(value, list) or not 52 <= len(value) <= 4000 or
        any(type(v) is not int or not -(1 << 31) <= v < (1 << 32) for v in value)):
        return None
    return [v & 0xffffffff for v in value]

def build_catalog(mbids, days, read=records):
    wanted = {str(UUID(m)) for m in mbids}
    if not 1 <= len(wanted) <= MAX_RECORDINGS or not 1 <= len(days) <= 7:
        raise ValueError("choose 1–30 recordings and 1–7 days for a bounded run")
    track_mappings = {}
    for day in days:
        for row in read(day, "track_mbid"):
            if row.get("mbid") in wanted and type(row.get("track_id")) is int:
                track_mappings.setdefault(row["track_id"], set()).add(row["mbid"])
    candidates = {m: {} for m in wanted}
    for day in days:
        for row in read(day, "track_fingerprint"):
            linked = track_mappings.get(row.get("track_id"), set())
            f = row.get("fingerprint_id")
            if len(linked) != 1 or type(f) is not int:
                continue
            m = next(iter(linked))
            votes = row.get("submission_count")
            if f in candidates[m] or len(candidates[m]) < 12:
                candidates[m][f] = max(candidates[m].get(f, 0), votes if type(votes) is int else 0)
    reverse = {}
    for m, items in candidates.items():
        for f, votes in items.items():
            reverse.setdefault(f, []).append((m, votes))
    picked = {}
    pending = {f for f, refs in reverse.items() if len(refs) == 1}
    # If nothing could be joined exactly, do not open the large fingerprint files at all.
    for day in days if pending else ():
        for row in read(day, "fingerprint"):
            f = row.get("id")
            if f not in pending:
                continue
            frames = unsigned_frames(row.get("fingerprint"))
            pending.remove(f)
            if frames:
                m, votes = reverse[f][0]
                rank = (votes, len(frames))
                if m not in picked or rank > picked[m][0]:
                    picked[m] = (rank, {"recordingMbid": m, "fingerprintId": f,
                                      "frames": frames, "shardDate": day.isoformat()})
            if not pending:
                break
        if not pending:
            break
    return {"schema": 1, "attribution": ATTRIBUTION, "recordings": [picked[m][1] for m in sorted(picked)],
            "missingRecordingMbids": sorted(wanted - picked.keys())}

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--recording-mbid", action="append", required=True)
    p.add_argument("--day", action="append", type=date.fromisoformat, required=True)
    p.add_argument("--output", required=True, type=Path)
    a = p.parse_args()
    days = list(dict.fromkeys(a.day))
    doc = build_catalog(a.recording_mbid, days)
    with a.output.open("x", encoding="utf-8") as out:
        json.dump(doc, out, ensure_ascii=False, separators=(",", ":"))
    print(json.dumps({"recordings": len(doc["recordings"]), "missing": doc["missingRecordingMbids"]}))

if __name__ == "__main__":
    main()
