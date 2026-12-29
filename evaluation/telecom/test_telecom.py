"""Offline reconstruction checks. The two observed mismatches must remain visible."""

import unittest

from cases import cases, documents
from practice import page
from verify import (
    ROOT,
    connect,
    diagnostic,
    monitoring,
    read,
    run,
    score,
    verify_source,
)


class TelecomArchiveTest(unittest.TestCase):
    def setUp(self):
        self.tasks = {t["id"]: t for t in cases()}
        self.docs = documents()

    def test_original_release_and_repair(self):
        groups = run()
        self.assertEqual([30, 24, 9], list(map(len, groups)))
        self.assertTrue(all(row["passed"] for group in groups for row in group))
        self.assertEqual(
            4, sum(r["steps"] == ["VERIFIED_RELATIONS"] for r in groups[0])
        )

    def test_candidate_did_not_erase_failures(self):
        formal, paired, repair = run(ROOT / "patched")
        self.assertEqual(
            [("F04", "GENERATION_REFUSED")],
            [(r["id"], r["reason"]) for r in formal if not r["passed"]],
        )
        self.assertTrue(all(r["passed"] for r in paired))
        self.assertEqual(
            [("G05", "published", "NO_EVIDENCE")],
            [(r["id"], r["stage"], r["reason"]) for r in repair if not r["passed"]],
        )
        self.assertTrue(all(r["passed"] for r in diagnostic()))

    def test_historical_validity_and_channel(self):
        for doc, k in [("old-branch", "B05"), ("branch", "B04"), ("online", "B01")]:
            with self.subTest(key=k), self.assertRaises(ValueError):
                verify_source(doc, self.tasks[k], self.docs)

    def test_rejects_leakage_even_without_visible_answer(self):
        row = next(r for r in read("paired") if r.get("id") == "G06")
        row["candidates"].append("net-owner:hidden")
        with self.assertRaises(ValueError):
            score(row, self.tasks["G06"], self.docs)

    def test_wrong_price_is_not_a_substring_match(self):
        row = next(r for r in read("formal") if r.get("id") == "B01")
        row["answer"] = "130 GEL [1]"
        self.assertFalse(score(row, self.tasks["B01"], self.docs))

    def test_refusal_must_be_empty(self):
        row = next(r for r in read("formal") if r.get("id") == "F04")
        row["answer"] = "明早八点"
        self.assertFalse(score(row, self.tasks["F04"], self.docs))

    def test_requires_all_bridges_and_anchors(self):
        row = next(r for r in read("formal") if r.get("id") == "G02")
        row["citations"].pop(1)
        self.assertFalse(score(row, self.tasks["G02"], self.docs))
        row["citations"][0]["sourceAnchor"] = ""
        with self.assertRaises(ValueError):
            score(row, self.tasks["G02"], self.docs)

    def test_trace_join_handles_absent_strategy_rows_but_not_missing_traces(self):
        paths = read("paths")
        events = read("formal")[1:-1]
        self.assertEqual(24, sum(p["mode"] is None for p in paths))
        connect(events, paths)
        with self.assertRaises(ValueError):
            connect(events, paths[:-1])
        paths[-1]["trace"] = paths[0]["trace"]
        with self.assertRaises(ValueError):
            connect(events, paths)

    def test_milvus_disabled_monitor_has_real_before_after(self):
        self.assertEqual([500, 200], [r["platformStatus"] for r in monitoring()])

    def test_static_page_is_reproducible(self):
        self.assertEqual(page(), (ROOT / "index.html").read_text("utf8"))
