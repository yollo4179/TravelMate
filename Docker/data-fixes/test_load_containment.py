"""python -m unittest Docker/data-fixes/test_load_containment.py"""
import unittest

from load_containment import PlaceTypes, Reason, Status, content_hash, load, sha256, stale

PLACE = {"id": 1, "name": "가나공원", "category": "근린공원"}
CHUNKS = {1: {"c1": "분수가 있다.", "c2": "좋았다."}}


class ContainmentTest(unittest.TestCase):
    def setUp(self) -> None:
        self.types = PlaceTypes()
        self.answers = {
            "checkedAt": "2026-12-28T00:00:00Z", "typeVersions": dict(self.types.versions), "contentHashes": {"1": content_hash(CHUNKS[1])},
            "decisions": [{"placeId": 1, "placeType": "FOUNTAIN", "status": Status.FOUND, "chunkId": "c1", "start": 0, "length": 2, "sha256": sha256("분수")}],
        }

    def saved(self) -> dict:
        return {(row["place_id"], row["place_type"]): {"content_hash": row["content_hash"], "version": row["type_table_version"]}
                for row in load([PLACE], CHUNKS, self.types, self.answers)[0]}

    def test_every_type_gets_a_row_and_only_confirmed_ones_carry_evidence(self) -> None:
        loaded, changed = load([PLACE], CHUNKS, self.types, self.answers)
        self.assertEqual(changed, [])
        self.assertEqual(len(loaded), len(self.types.inside_ok))
        self.assertEqual({row["place_type"]: row["evidence_text"] for row in loaded if row["evidence_text"]}, {"FOUNTAIN": "분수"})

    def test_a_place_that_is_the_type_itself_has_no_row(self) -> None:
        loaded, _ = load([{**PLACE, "name": "가나분수"}], CHUNKS, self.types, {**self.answers, "decisions": []})
        self.assertNotIn("FOUNTAIN", {row["place_type"] for row in loaded})

    def test_evidence_that_is_not_in_the_text_is_refused(self) -> None:
        self.answers["decisions"][0]["start"] = 1
        with self.assertRaises(ValueError):
            load([PLACE], CHUNKS, self.types, self.answers)

    def test_new_text_makes_the_whole_place_stale(self) -> None:
        saved, grown = self.saved(), {1: {**CHUNKS[1], "c3": "새 후기."}}
        self.assertEqual(stale([PLACE], CHUNKS, self.types, saved), [])
        self.assertEqual({row["reason"] for row in stale([PLACE], grown, self.types, saved)}, {Reason.CONTENT_CHANGED})
        self.assertEqual(len(stale([PLACE], grown, self.types, saved)), len(self.types.inside_ok))
        self.assertEqual(load([PLACE], grown, self.types, self.answers), ([], [1]))

    def test_a_changed_definition_makes_only_that_type_stale(self) -> None:
        saved = self.saved()
        self.types.versions["FOUNTAIN"] = "changed"
        self.assertEqual(stale([PLACE], CHUNKS, self.types, saved), [{"placeId": 1, "placeType": "FOUNTAIN", "reason": Reason.TYPE_CHANGED}])

    def test_a_new_place_was_not_read(self) -> None:
        self.assertEqual({row["reason"] for row in stale([PLACE], CHUNKS, self.types, {})}, {Reason.NOT_READ})


if __name__ == "__main__":
    unittest.main()
