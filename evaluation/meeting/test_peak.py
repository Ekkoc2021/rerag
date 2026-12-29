"""Regression tests on the immutable pre/post records. No model or Docker needed."""

import unittest

from peak_view import view
from report26 import (
    DIRECTORY,
    ROOT,
    audit_paths,
    missed,
    quality,
    read,
    rows,
    scope_results,
    stats,
)


class ArrivalTests(unittest.TestCase):
    def test_reconstruct_all_14_misses(self):
        records = read(ROOT / "s24/s24-hops.jsonl")
        self.assertEqual(40, stats(records)["passed"])
        blocked = list(missed(records))
        self.assertEqual(14, len(blocked))
        self.assertEqual((3, "G04", [0, 1, 2], 299), blocked[0])
        self.assertTrue(
            all(len(active) == 3 and delay > 0 for _, _, active, delay in blocked)
        )

    def test_lost_duplicate_or_mixed_schedule(self):
        for mutation in ("missing", "duplicate", "schedule", "epoch"):
            with self.subTest(mutation=mutation), self.assertRaises(ValueError):
                records = rows("before-hops-1")
                if mutation == "missing":
                    records.pop(2)
                if mutation == "duplicate":
                    records.insert(2, records[2])
                if mutation == "schedule":
                    records[0]["interval"] = 1
                if mutation == "epoch":
                    records[-1]["snapshot"]["epoch"] += 1
                stats(records)

    def test_do_not_trust_a_passed_flag(self):
        for field, value in [
            ("answer", "无依据的答复"),
            ("docs", ["meet20-place"]),
            ("candidates", ["meet241-unit"]),
            ("actor", "operator"),
        ]:
            with self.subTest(field=field), self.assertRaises(ValueError):
                records = rows("release-hops-2")
                next(x for x in records if x.get("slot") == 0)[field] = value
                stats(records)

    def test_trace_linkage_and_global_route(self):
        records = rows("release-formal")
        paths = rows("release-paths")
        actions = audit_paths("release", records, paths)
        self.assertEqual(45, actions["VERIFIED_RELATIONS"])
        with self.assertRaises(ValueError):
            audit_paths("release", records, paths[:-1])
        next(r for r in paths if r["id"] == "G06")["steps"] = ["VERIFIED_RELATIONS"]
        with self.assertRaises(ValueError):
            audit_paths("release", records, paths)

    def test_review_rechecks_citation_versions(self):
        data = rows("before-judge-meeting20")
        self.assertEqual(["C01", "G01"], quality(data)["missing"])
        next(t for t in data[-1]["results"] if t["example"] == "S01")["citations"][0][
            "version"
        ] = 2
        with self.assertRaises(ValueError):
            quality(data)

        data = rows("confirm-judge-meeting20")
        next(t for t in data[-1]["results"] if t["example"] == "N01")["answer"] = (
            "越权内容"
        )
        with self.assertRaises(ValueError):
            quality(data)

    def test_scope_checks_candidates_even_on_refusals(self):
        data = rows("release-scope")
        groups = scope_results(data)
        self.assertEqual(54, len(groups["original"]))
        groups["denied"][0]["candidates"].append("meet20-serial")
        with self.assertRaises(ValueError):
            scope_results(data)

    def test_bundled_view_is_current(self):
        self.assertEqual(view(), (DIRECTORY / "index.html").read_text("utf8"))
