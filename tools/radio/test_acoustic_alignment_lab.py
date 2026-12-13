import math
from pathlib import Path
import random
import struct
import subprocess
import tempfile
import unittest
import wave

from acoustic_alignment_lab import fingerprint, identify, prove, probe_match

def score_fixture(path, seed):
    randomizer = random.Random(seed)
    rate = 11025
    chord = []
    for _ in range(120):
        chord.append([130 * 2 ** (randomizer.randrange(0, 38) / 12) for _ in range(4)])
    with wave.open(str(path), "wb") as out:
        out.setparams((1, 2, rate, 0, "NONE", "not compressed"))
        samples = []
        for i in range(rate * 44):
            t = i / rate
            bar = int(t / .435)
            phase = (t % .435) / .435
            envelope = min(1., phase * 22, (1 - phase) * 8)
            y = sum(math.sin(math.tau*f*t) + .5*math.sin(math.tau*f*t*2) for f in chord[bar])
            samples.append(int(3500 * envelope * y))
        out.writeframes(struct.pack("<%dh" % len(samples), *samples))

class AlignmentTest(unittest.TestCase):
    def test_unknown_and_repeated_positions_are_not_called_matches(self):
        rng = random.Random(180)
        clip = [rng.getrandbits(32) for _ in range(72)]
        other = [rng.getrandbits(32) for _ in range(125)]
        self.assertIsNone(identify(clip, {"unknown": other}))
        self.assertIsNone(identify(clip, {"duplicate chorus": clip + other + clip}))
        self.assertIsNone(identify([0] * 72, {"silence": [0] * 100}))
        self.assertIsNone(identify(clip, {"version 1": clip, "version 2": clip}))

    def test_continuous_capture_needs_both_halves_in_same_recording(self):
        rng = random.Random(91)
        frames = [rng.getrandbits(32) for _ in range(300)]
        self.assertIsNotNone(probe_match(frames[51:195], {"one": frames}))
        self.assertIsNone(probe_match(frames[51:123] + frames[160:232], {"one": frames}))

    def test_transcoded_nonzero_recording_offset_and_consistent_second_window(self):
        with tempfile.TemporaryDirectory() as tmp:
            d = Path(tmp)
            reference = d / "reference.wav"
            unrelated = d / "other.wav"
            query = d / "query.mp3"
            score_fixture(reference, 218)
            score_fixture(unrelated, 399)
            start = 8.37
            subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-ss", str(start),
                            "-i", str(reference), "-t", "23", "-b:a", "32k", str(query)], check=True)
            index = {"reference": fingerprint(reference, 44), "unrelated": fingerprint(unrelated, 44)}
            a = identify(fingerprint(query, 11), index)
            b = identify(fingerprint(query, 11, seek=11), index)
            result = prove(a, b, 11000)
            self.assertIsNotNone(result, (a,b))
            self.assertEqual(result.recording, "reference")
            self.assertLessEqual(abs(a.offset_ms - round(start * 1000)), 250)
            self.assertLessEqual(abs(result.offset_ms - round((start + 11) * 1000)), 250)
            self.assertIsNone(prove(a, b, 8500))
            print("Generated MP3 fixture offset errors (ms):", a.offset_ms - 8370, result.offset_ms - 19370)

if __name__ == "__main__":
    unittest.main()
