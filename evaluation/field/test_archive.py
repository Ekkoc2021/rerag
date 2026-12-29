"""Offline tests of the learning pack, including tampering and failed release cases."""

import io
import json
import re
import unittest
from collections import defaultdict
from contextlib import redirect_stdout
from unittest.mock import patch

import audit
import context
import extract


class ArchiveTests(unittest.TestCase):
    def test_all_archives(self):
        with redirect_stdout(io.StringIO()):
            for stage, run in audit.STAGES.items():
                with self.subTest(stage=stage):
                    passed = run()
                    if stage == "36":
                        self.assertFalse(passed)

    def test_gate(self):
        for expected, n11, n01, n10, n00 in [
            (True, 20, 3, 0, 1),
            (False, 21, 2, 1, 0),
            (False, 24, 0, 0, 0),
            (False, 19, 3, 0, 2),
        ]:
            cases = defaultdict(list)
            for k, n in zip(
                [(1, 1), (0, 1), (1, 0), (0, 0)], (n11, n01, n10, n00), strict=True
            ):
                cases[k] = list(range(n))
            self.assertEqual(audit.gate(cases), expected)

    def test_invalid_outputs_do_not_render(self):
        for answer in ("not JSON", '{"id":"A"}', '["A","A"]', '["B"]', "[2]", "[]"):
            self.assertEqual(extract.render(answer, ["A"], {})[1], [])

    def test_multiple_channels_and_wrong_field(self):
        docs = audit.read("school")["docs"]
        self.assertEqual(
            context.route("银杏卡线上和营业厅", docs), ("CLARIFY_SCOPE", [])
        )
        text = json.dumps({"value": "15GB", "quote": "赠送全国流量15GB。", "id": "A2"})
        self.assertEqual(
            context.typed_verify(text, [docs[1]], "月租"), "FIELD_MISMATCH"
        )

    def test_duplicate_prediction(self):
        entry = {"key": "one", "ranks": {"x": ["a"]}}
        with self.assertRaisesRegex(ValueError, "query set"):
            audit.summarize([entry, entry], {"one": ["a"]})

    def test_tamper(self):
        original = audit.rows

        def check_mutation(report, run, change):
            def mutated(name):
                lines = original(name)
                if report == name:
                    change(lines)
                return lines

            with (
                patch.object(audit, "rows", mutated),
                redirect_stdout(io.StringIO()),
                self.assertRaises(ValueError),
            ):
                run()

        check_mutation("stage30", audit.review30, lambda x: x[1].update(pool=[]))
        check_mutation("stage32", audit.review32, lambda x: x[4].update(slot="wrong"))
        check_mutation(
            "stage34", audit.review34, lambda x: x[1]["hits"]["exact"].__setitem__(0, 1)
        )
        check_mutation("stage35", audit.review35, lambda x: x[4].update(reason="OK"))
        check_mutation(
            "answers36", audit.review36, lambda x: x[0].update(lines=["forged"])
        )

    def test_material_links(self):
        root = audit.ROOT.parents[1]
        html = (root / "docs/interview29/index.html").read_text("utf8")
        for file in (root / "docs/field").glob("*.md"):
            for url in re.findall(r"\]\(([^)]+)\)", file.read_text("utf8")):
                if url.startswith("https://"):
                    continue
                rel, _, anchor = url.partition("#")
                target = file.parent / rel
                self.assertTrue(target.is_file(), url)
                if anchor.startswith("Q"):
                    self.assertIn(f'id="{anchor}"', html)


if __name__ == "__main__":
    unittest.main()
