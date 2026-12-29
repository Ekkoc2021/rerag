import unittest
from dataclasses import replace
from pathlib import Path

from measure import in_scope
from report24 import curve, summary
from scenario import TASKS
from suite import manifest, partition, site_tasks


class ScaleTests(unittest.TestCase):
    def test_no_changes_to_frozen_inputs(self):
        self.assertEqual(
            manifest(), Path(__file__).with_name("suite.jsonl").read_bytes()
        )
        self.assertEqual(
            [180, 60, 60], [len(partition(p)) for p in ("dev", "reg", "hold")]
        )
        regions = [{t.region for t in partition(p)} for p in ("dev", "reg", "hold")]
        self.assertEqual(10, len(set.union(*regions)))
        self.assertEqual(10, sum(map(len, regions)))
        for i in range(10):
            tasks, docs = site_tasks(i)
            for task in tasks:
                self.assertEqual(
                    set(task.request()), {"question", "dimensions", "asOf"}
                )
                self.assertEqual(task.id.startswith("N"), not task.refs)
                self.assertTrue(set(task.sources.split()).issubset(docs))

    def test_internal_experience_is_scoped(self):
        case = next(t for t in TASKS if t.id == "G01")
        self.assertTrue(in_scope(case, "meeting-exp-a"))
        self.assertFalse(in_scope(replace(case, actor="operator"), "meeting-exp-a"))
        self.assertFalse(in_scope(site_tasks(1)[0][0], "meeting-exp-a"))

    def test_skipped_slots_reduce_effective_capacity(self):
        header = {"planned": 2, "metrics": {"MemAvailable": 1200, "load1": 1}}
        received = {"id": "G01", "slot": 1, "correct": True, "ms": 1250, "tokens": 3000}
        footer = {"sent": 1, "passed": 1, "wall": 1.8, "statuses": {"200": 1}}
        rows = [header, received, {"slot": 0, "skipped": "busy"}, footer]
        self.assertFalse(curve(rows)["plannedPass"])
        with self.assertRaises(AssertionError):
            curve([header, received, footer])

    def test_budget_is_not_zero_if_receipt_missing(self):
        rows = [
            {
                "variant": arm,
                "id": "S01",
                "docs": ["hall"],
                "answer": "1",
                "correct": True,
                "ms": 100,
                "status": 200,
                "refsMissing": [],
                "tokens": None,
            }
            for arm in ["A", "D", "ROUTED"]
        ]
        self.assertIn("budget", summary(rows)["A"]["blockers"])


if __name__ == "__main__":
    unittest.main()
