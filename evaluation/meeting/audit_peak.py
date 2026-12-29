"""Read only the decision names for recorded, uncached staff requests on the lab host."""

import argparse
import json
import subprocess
from collections import Counter
from pathlib import Path
from uuid import UUID

from lab import archive, emit
from report import read
from report26 import audit_paths, stats


def extract(label):
    records = read(Path("records") / f"s26-{label}-formal.jsonl")
    stats(records)
    sent = {
        str(UUID(r["trace"])): r for r in records if "trace" in r and not r["cached"]
    }
    if not sent:
        raise ValueError("No uncached calls")
    # Only UUIDs in canonical form reach SQL. Do not export prompts, accounts or reports.
    ids = ",".join("'" + k + "'" for k in sent)
    sql = f"""SELECT json_build_object('trace',id,'mode',mode,'ms',elapsed_ms,
              'steps',jsonb_path_query_array(report,'$.decisions[*].action'))
              FROM lab_run WHERE actor='staff' AND id IN ({ids}) ORDER BY created"""
    data = subprocess.check_output(
        [
            "docker",
            "compose",
            "-f",
            "compose.demo.yaml",
            "exec",
            "-T",
            "pg-demo",
            "psql",
            "-v",
            "ON_ERROR_STOP=1",
            "-U",
            "rerag_demo",
            "-d",
            "rerag_demo",
            "-tA",
            "-c",
            sql,
        ],
        cwd="/opt/rerag-demo",
        stdin=subprocess.DEVNULL,
        text=True,
    )
    paths = []
    for row in map(json.loads, data.splitlines()):
        original = sent[row["trace"]]
        paths.append(
            {"run": label, "id": original["id"], "slot": original["slot"], **row}
        )
    audit_paths(label, records, paths)
    return paths


if __name__ == "__main__":
    cli = argparse.ArgumentParser()
    cli.add_argument("batch", choices=["historical", "release"])
    historical = cli.parse_args().batch == "historical"
    labels = ["before", "final"] if historical else ["release"]
    paths = [row for label in labels for row in extract(label)]
    with archive("s26-formal-paths" if historical else "s26-release-paths") as out:
        for row in paths:
            emit(out, **row)
    print(Counter((r["run"], r["steps"][0]) for r in paths))
