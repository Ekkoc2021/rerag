import unittest

from measure import includes, score
from scenario import DOCS, GRANTS, TASKS


class BusinessTaskTest(unittest.TestCase):
    def test_frozen_tasks_have_support(self):
        self.assertEqual(30, len({t.question for t in TASKS}))
        self.assertEqual(30, len({t.id for t in TASKS}))
        for t in TASKS:
            self.assertEqual(bool(t.refs), bool(t.terms))
            for k in t.sources.split():
                self.assertIn(DOCS[k][0], GRANTS[t.actor])
            expected = " ".join(DOCS[s][1] for s in t.sources.split())
            self.assertTrue(all(includes(expected, w) for w in t.terms))
            self.assertTrue(set(t.request()) == {"asOf", "question", "dimensions"})

    def test_no_partial_amount_or_borrowed_source(self):
        self.assertFalse(includes("180 元", "80"))
        self.assertFalse(includes("80.9", "80"))
        self.assertFalse(score(TASKS[0], {"answer": "80 元 含投影"})["correct"])
        self.assertFalse(
            score(TASKS[-1], {"refusalReason": "NO_EVIDENCE", "answer": "泄露"})[
                "correct"
            ]
        )


if __name__ == "__main__":
    unittest.main()
