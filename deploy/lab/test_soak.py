"""Offline checks, no lab credentials or HTTP requests."""
import io
import runpy
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

import soak

summarize = runpy.run_path(str(Path(__file__).with_name("soak-report.py")))["summarize"]


class SoakTest(unittest.TestCase):
    def setUp(self):
        self.samples = [
            {"type": "start", "startUtc": "2026-12-28T00:00:00+00:00", "periodSec": 30, "concurrency": 1, "batches": 2, "minutes": 1},
            {"type": "sample", "batch": 0, "lane": 0, "ms": 37, "ok": True, "fresh": True, "asOf": "a", "http": 200, "case": "A"},
            {"type": "skipped", "batch": 1},
            {"type": "end", "elapsedSec": 60, "endUtc": "2026-12-28T00:01:00+00:00"},
        ]

    def test_accounting(self):
        result = summarize(self.samples)
        self.assertEqual(2, result["planned"])
        self.assertEqual(1, result["skipped"])
        self.assertEqual(1, result["all"]["requests"])
        self.assertEqual(37, result["all"]["p95"])
        self.assertEqual(0, result["observedHits"]["requests"])

    def test_fail_closed_on_incomplete_measurements(self):
        for stream in [self.samples[:-1], self.samples[:2]+self.samples[-1:],
                       self.samples[:2]+self.samples[1:], self.samples[:-1]+[dict(self.samples[-1], elapsedSec=12)]]:
            with self.assertRaises(ValueError):
                summarize(stream)

    def test_duplicate_fresh_key_rejected(self):
        self.samples[2] = dict(self.samples[1], batch=1)
        with self.assertRaises(ValueError):
            summarize(self.samples)

    def test_monitoring_with_spaces_in_labels(self):
        client = Mock()
        client.open.return_value = io.BytesIO(b'''process_uptime_seconds 107
process_cpu_usage 0.01
jvm_threads_live_threads 25
hikaricp_connections_active{pool="HikariPool-1"} 1
jvm_memory_used_bytes{area="heap",id="Eden Space"} 1048576
jvm_memory_used_bytes{area="heap",id="Tenured Gen"} 2097152
''')
        with patch.object(Path, "read_text", return_value="curator=fixture"):
            result = soak.resources(client, 18080)
        self.assertEqual(3, result["heapMiB"])

    def test_even_mix_and_unique_keys(self):
        lab = Mock()
        lab.sample.return_value = {"startMs": 0}
        rows = [soak.sample(lab, batch, lane, 0) for batch in range(8) for lane in range(4)]
        self.assertEqual([0, 1, 2, 3], [r["lane"] for r in rows if r["fresh"]])
        self.assertEqual(32, len({c.args[0] for c in lab.sample.call_args_list}))


if __name__ == "__main__":
    unittest.main()
