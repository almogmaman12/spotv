from datetime import date
import unittest
from acoustid_catalog import build_catalog, unsigned_frames

D = date(2026,12,12)
A = "0829e1f3-d55d-41c3-9aff-dfadca12d6ca"
B = "2f7b34fa-b008-454a-9e74-e99b3d71a715"

class CatalogTest(unittest.TestCase):
    def test_shards_join_across_days_and_signed_frames_decode(self):
        old = date(2026,12,11)
        fixtures = {
            (D,"track_mbid"): [{"track_id": 42, "mbid": A}],
            (D,"track_fingerprint"): [{"track_id": 42, "fingerprint_id": 71,"submission_count": 4}],
            (old,"fingerprint"): [{"id":71,"fingerprint":[-1,1]*31}],
        }
        catalog = build_catalog([A,B], [D,old], lambda d,k: fixtures.get((d,k), ()))
        self.assertEqual(catalog["missingRecordingMbids"], [B])
        self.assertEqual(catalog["recordings"][0]["frames"][:2], [0xffffffff, 1])
        self.assertEqual(catalog["attribution"]["license"], "CC BY-SA 3.0")

    def test_missing_or_ambiguous_candidates_skip_large_download(self):
        def read(d,k):
            if k == "fingerprint":
                self.fail("ambiguous rows must not cause a fingerprint download")
            if k == "track_mbid":
                return [{"track_id": 42,"mbid": A},{"track_id":42,"mbid":B}]
            return [{"track_id":42,"fingerprint_id":71}]
        self.assertFalse(build_catalog([A,B], [D], read)["recordings"])

    def test_malformed_or_oversize_frames_fail_closed(self):
        self.assertIsNone(unsigned_frames([True] * 70))
        self.assertIsNone(unsigned_frames([1 << 32] * 70))
        self.assertIsNone(unsigned_frames([1] * 4001))

if __name__ == "__main__":
    unittest.main()
