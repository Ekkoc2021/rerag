"""Local-only regression checks for evidence attribution and run comparisons."""

import json
import unittest

from analyze_diagnostics import stage
from compare_answers import compare
from evaluate import score
from lab import LAB
from quality_gate import assess, records


class DiagnosticTest(unittest.TestCase):
    def setUp(self):
        self.source = {"a": "first", "b": "second"}
        self.chunks = {"a:1@1": ("a", "first"), "b:2@1": ("b", "second")}
        self.first = ["a:1@1"]
        self.both = list(self.chunks)

    def classify(self, retrieved, eligible, cited, verification="NONE", assessment="Sufficient"):
        row = {
            "reason": None,
            "diagnostic": {
                "steps": [{"document": "", "assessment": assessment, "candidates": retrieved}],
                "eligible": eligible,
                "citations": cited,
                "verification": verification,
            },
        }
        return stage(row, self.source, self.chunks)["stage"]

    def test_reports_first_missing_source(self):
        self.assertEqual(self.classify(self.first, [], [], assessment="Gap"), "retrieval")
        self.assertEqual(self.classify(self.both, self.first, []), "assessment")
        self.assertEqual(self.classify(self.both, self.both, [], "UNIT"), "verification")
        self.assertEqual(self.classify(self.both, self.both, self.first), "generation_or_citation")
        self.assertEqual(self.classify(self.both, self.both, self.both), "complete")

    def test_post_finalization_snapshot_is_not_evidence_of_assessment_loss(self):
        self.assertEqual(self.classify(self.both, [], [], "UNIT"), "eligible_unavailable")

    def test_stale_chunk_fails_instead_of_dropping_the_case(self):
        with self.assertRaises(ValueError):
            self.classify(["a:1@2"], [], [])

    def test_refusal_and_failure_are_separate(self):
        self.assertEqual(stage({"error": "timeout"}, {}, {})["stage"], "request_error")
        self.assertEqual(
            stage({"diagnostic": {}, "refusalMatch": False}, {}, {})["stage"],
            "refusal_mismatch",
        )

    def test_original_top_five_contract_requires_same_version(self):
        a = {"chunkId": "a:1", "sourceAnchor": "a", "documentVersion": 1, "text": "first"}
        b = dict(a, chunkId="b:2", text="second")
        case = {"evidence": self.source}
        self.assertTrue(score(case, [a, b])["all"])
        self.assertFalse(score(case, [a, dict(b, documentVersion=2)])["all"])
        self.assertFalse(score(case, [a] * 5 + [b])["all"])

    def test_later_citations_are_reviewable_without_changing_top_five(self):
        hits = [
            {"chunkId": f"d{i}:part", "sourceAnchor": "L1-L2", "documentVersion": 1, "text": "fact"}
            for i in range(6)
        ]
        result = score({"evidence": {"d5": "fact"}}, hits)
        self.assertFalse(result["all"])
        self.assertEqual(result["additionalReferences"], [["d5", "L1-L2", 1]])

    def test_fixed_baseline_is_self_consistent(self):
        folder = LAB / "reports"
        baseline = folder / "final-answers.jsonl"
        delta = compare(baseline, baseline, folder / "candidates30.jsonl")
        self.assertEqual(delta["lost"], [])
        self.assertEqual(delta["newlyAnswered"], [])
        self.assertEqual(len(delta["cohort"]), 19)
        self.assertEqual(delta["negativeCount"], 8)


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        path = LAB / "reports"
        self.answers = records(path / "s10-v13.jsonl")
        self.ranking = records(path / "s10-rank.jsonl")
        self.review = json.loads((path / "s10-v13-review.json").read_text("utf8"))
        self.sections = records(path / "s10-sections.jsonl")

    def result(self):
        return assess(self.answers, self.ranking, self.review, self.sections)

    def test_current_decision_is_reproducible(self):
        path = LAB / "reports"
        actual = assess(
            records(path / "s10-v15.jsonl"),
            records(path / "s10-rank15.jsonl"),
            json.loads((path / "s10-v15-review.json").read_text("utf8")),
            records(path / "s10-isolated.jsonl"),
        )
        self.assertEqual(actual, json.loads((path / "s10-decision15.json").read_text("utf8")))
        self.assertEqual(actual["decision"], "HOLD")

    def test_experimental_hold(self):
        result = self.result()
        self.assertEqual(result["decision"], "HOLD")
        self.assertEqual(result["sectionHits"], 171)
        self.assertIn("independent_review_pending", result["blockers"])
        self.assertIn("business_holdout_pending", result["blockers"])

    def test_review_cannot_be_reused_on_another_trace(self):
        self.review["rows"][0]["trace"] = "other"
        with self.assertRaises(ValueError):
            self.result()

    def test_missed_refusal_blocks(self):
        self.answers["N01"]["refusalMatch"] = False
        self.assertIn("negative_miss", self.result()["blockers"])

    def test_repeated_title_fails_even_with_unique_ids(self):
        self.sections["S001"]["fingerprint"] = self.sections["S002"]["fingerprint"]
        with self.assertRaises(ValueError):
            self.result()

    def test_missing_rank_is_rejected(self):
        self.ranking.pop("N01")
        with self.assertRaises(ValueError):
            self.result()


if __name__ == "__main__":
    unittest.main()
