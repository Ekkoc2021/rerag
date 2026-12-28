import json
import unittest

from compare_quality import LAB, compact, compare


class ComparisonTest(unittest.TestCase):
    def setUp(self):
        self.labels = {item["id"]: item for item in map(json.loads, (LAB / "cases.jsonl").read_text("utf-8").splitlines())}
        self.old, self.new = [
            compact(json.loads((LAB / "reports" / name).read_text("utf-8")))
            for name in ("s14-quality.json", "s15-intermediate.json")
        ]

    def test_score_gain_does_not_hide_regressions(self):
        result = compare(self.old, self.new, self.labels)
        self.assertEqual(["K21", "C05", "M03", "B07"], result["regressions"])
        self.assertEqual(["K19", "M04"], result["remaining"])
        self.assertEqual(5, len(result["gains"]))
        self.assertTrue(result["blockers"])

    def test_different_thresholds_are_incomparable(self):
        self.new["rules"]["minPass"] -= 1
        with self.assertRaisesRegex(ValueError, "rules"):
            compare(self.old, self.new, self.labels)

    def test_duplicate_result_is_rejected(self):
        self.new["results"].append(self.new["results"][0])
        with self.assertRaisesRegex(ValueError, "Duplicate"):
            compare(self.old, self.new, self.labels)

    def test_bad_percentile_cannot_pass(self):
        self.new["summary"]["candidate"]["p95"] += 1
        with self.assertRaisesRegex(ValueError, "p95"):
            compare(self.old, self.new, self.labels)

    def test_compact_omits_answers(self):
        self.old["results"][0]["answer"] = "private"
        self.assertNotIn("answer", compact(self.old)["results"][0])


if __name__ == "__main__":
    unittest.main()
