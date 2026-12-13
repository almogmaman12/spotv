"""Offline acoustic alignment lab. No audio or fingerprints are uploaded or persisted."""
import argparse
from dataclasses import dataclass
import json
from pathlib import Path
import struct
import subprocess

HOP_MS = 1365 * 1000 / 11025  # Chromaprint default algorithm (FFmpeg algorithm 1).
MIN_FRAMES = 52
MAX_OFFSET_ERROR_MS = 360
MIN_AVERAGE_AGREEMENT = .78
MIN_RUNNER_UP_GAP = .036
GLGLZ = "https://api.bynetcdn.com/Redirector/glz/glglz/ICE-LIVE"

@dataclass(frozen=True)
class Match:
    recording: str
    offset_ms: int
    agreement: float
    lead: float

def fingerprint(source, seconds, seek=0):
    if not 8 <= seconds <= 480 or not 0 <= seek <= 8 * 3600:
        raise ValueError("unsupported audio window")
    args = ["ffmpeg", "-nostdin", "-v", "error"]
    if str(source).startswith("https://"):
        args += ["-rw_timeout", "7000000"]
    if seek:
        args += ["-ss", str(seek)]
    args += ["-i", str(source), "-t", str(seconds), "-vn", "-sn", "-ar", "11025", "-ac", "1",
             "-f", "chromaprint", "-algorithm", "1", "-fp_format", "raw", "-"]
    proc = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                          check=True, timeout=seconds + 22)
    return tuple(word for (word,) in struct.iter_unpack("=I", proc.stdout))

def identify(query, references):
    """Return identity plus song-relative offset only if no comparable location/recording competes."""
    n = len(query)
    if n < MIN_FRAMES or len(set(query)) < 12:
        return None
    candidates = []
    for recording, ref in references.items():
        offsets = len(ref) - n + 1
        if offsets <= 0:
            continue
        for j in range(offsets):
            distance = sum((sample ^ ref[j + i]).bit_count() for i, sample in enumerate(query))
            candidates.append((distance, recording, j))
    if not candidates:
        return None
    distance, recording, position = min(candidates)
    # Neighbouring hops of the same peak are expected; distinct locations and recordings compete.
    competitors = (d for d, r, j in candidates if r != recording or abs(j - position) > 3)
    second = min(competitors, default=32 * n)
    agreement = 1 - distance / (32 * n)
    lead = (second - distance) / (32 * n)
    if agreement < MIN_AVERAGE_AGREEMENT or lead < MIN_RUNNER_UP_GAP:
        return None
    return Match(recording, round(position * HOP_MS), agreement, lead)

def prove(first, second, separation_ms):
    """Require distinct windows and a playback-rate slope, not just the same song title."""
    if not first or not second or first.recording != second.recording:
        return None
    if separation_ms < 1500:
        return None
    if abs(second.offset_ms - first.offset_ms - separation_ms) > MAX_OFFSET_ERROR_MS:
        return None
    return second

def probe_match(stream, refs):
    """Match two disjoint windows of one continuous fingerprint stream."""
    span = len(stream) // 2
    if span < MIN_FRAMES or not refs:
        return None
    first = identify(stream[:span], refs)
    second = identify(stream[span:span * 2], refs)
    return prove(first, second, round(span * HOP_MS))

def load_catalog(path):
    from acoustid_catalog import unsigned_frames
    if path.stat().st_size > 2_000_000:
        raise ValueError("reference catalog is too large")
    data = json.loads(path.read_text(encoding="utf-8"))
    if data.get("schema") != 1 or not isinstance(data.get("recordings"), list) or len(data["recordings"]) > 30:
        raise ValueError("unsupported catalog schema")
    result = {}
    for row in data["recordings"]:
        ref = row.get("recordingMbid")
        frames = unsigned_frames(row.get("frames"))
        if not isinstance(ref, str) or not frames or ref in result:
            raise ValueError("invalid or duplicate catalog recording")
        result[ref] = frames
    return result

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--reference", action="append", default=[], type=Path,
                        help="Local, authorized recording. Repeated flags form the reference catalog.")
    parser.add_argument("--query", type=Path, help="Local query audio; omit to run a Glglz capture probe.")
    parser.add_argument("--probe-glglz", action="store_true", help="Probe the original Glglz stream; do not capture other radio stations.")
    parser.add_argument("--catalog", type=Path, help="A local AcoustID catalog for live Glglz comparison.")
    parser.add_argument("--reference-seconds", type=int, default=240)
    args = parser.parse_args()
    if (args.query is None) == (not args.probe_glglz):
        parser.error("choose --query or --probe-glglz")
    if args.probe_glglz and args.reference:
        parser.error("use --catalog for live Glglz matching")
    if args.query and args.catalog:
        parser.error("--catalog is used with --probe-glglz")
    if args.query and not args.reference:
        parser.error("--query requires at least one authorized reference")
    if len(args.reference) > 12:
        parser.error("this lab accepts at most 12 references")
    refs = {p.name: fingerprint(p, args.reference_seconds) for p in args.reference}
    if len(refs) != len(args.reference):
        parser.error("reference file names must be distinct")
    # A single download/decoder for the live probe. It emits only fingerprints to memory.
    if args.probe_glglz:
        stream = fingerprint(GLGLZ, 22)
        references = load_catalog(args.catalog) if args.catalog else {}
        match = probe_match(stream, references)
        # A desktop-stream match is not proof of alignment to the TV audio output.
        print(json.dumps({"station":"Glglz","fingerprintFrames":len(stream),
                          "references":len(references), "match":match.__dict__ if match else None,
                          "lyricsSyncArmed":False, "note":"The live comparison does not set a TV lyrics clock."}))
        return
    a = fingerprint(args.query, 11, seek=0)
    b = fingerprint(args.query, 11, seek=11)
    result = prove(identify(a, refs), identify(b, refs), 11000)
    print(json.dumps({"confirmed":result is not None, "match":result.__dict__ if result else None}))

if __name__ == "__main__":
    main()
