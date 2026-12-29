"""Checks for the stage 18 sampler and offline exercises. No lab access needed."""
import unittest
from unittest.mock import patch

import replay18
import teach18


class TeachingTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.fixture = teach18.prepare()

    def test_complete_schedule(self):
        start, first = replay18.read_stage("paired", self.fixture)
        again, second = replay18.read_stage("followup", self.fixture)
        self.assertEqual((start["epoch"], start["pipeline"]), (again["epoch"], again["pipeline"]))
        self.assertEqual((len(first), len(second)), (99, 26))
        self.assertEqual(len({row["trace"] for row in first + second}), 125)

    def test_detect_bad_archive(self):
        records = replay18.lines("s18/paired.jsonl")
        for kind, altered in (
            ("duplicate", records[:2] + records[1:]),
            ("missing", records[:2] + records[3:]),
            ("drift", [*records[:-1], {**records[-1], "epoch": -1}]),
            ("partial", records[:-1]),
            ("error", [records[0], {**records[1], "error": "HTTP_429"}, *records[2:]]),
            ("absent leg", [records[0], {k: v for k, v in records[1].items() if k != "dense"}, *records[2:]]),
        ):
            with self.subTest(kind=kind), patch.object(replay18, "lines", return_value=altered), self.assertRaises(ValueError):
                replay18.read_stage("paired", self.fixture)

    def test_strict_top_five(self):
        def hit(doc, version, text):
            return {"chunkId": doc + ":abc", "documentVersion": version, "text": text}

        hits = [hit("A", 2, "right"), hit("A", 1, "wrong"), hit("B", 1, "right"),
                hit("B", 1, "right"), hit("C", 1, "right"), hit("A", 1, "right")]
        scores = teach18.ranking(hits, {"A": "right", "B": "right"})
        self.assertEqual(scores["match"], {"B": 3})

    def test_labels_do_not_enter_requests(self):
        sample = self.fixture["J19"]
        with patch.object(teach18, "request", return_value={}) as req, patch.object(teach18, "emit"):
            teach18.measure({}, "J19", sample, "answer")
        self.assertEqual(req.call_args.args[1], "operator")
        self.assertEqual(set(req.call_args.args[3]), {"dimensions", "asOf", "question"})


if __name__ == "__main__":
    unittest.main()
