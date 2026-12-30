"""Lab-only evidence export. Omit actor, original question, answers, citations and any credential."""
import json
import sys
from pathlib import Path
from urllib.request import ProxyHandler, Request, build_opener
from uuid import UUID


def get(path):
    users = Path("/etc/rerag/demo/lab.users").read_text().splitlines()
    token = dict(line.split("=", 1) for line in users if "=" in line)["curator"]
    req = Request("http://127.0.0.1:18080/api/v1/quality/" + path,
                  headers={"X-User-Id": "curator", "Authorization": "Bearer " + token})
    with build_opener(ProxyHandler({})).open(req, timeout=10) as response:
        return json.load(response)


def export(run_id):
    data = get("runs/" + str(UUID(run_id)))
    run = data["run"]
    dataset = data["suite"]["dataset"]
    if run["status"] in ("RUNNING", "QUEUED"):
        raise ValueError("Wait for a terminal state before export")
    run.pop("actor")
    rows = []
    for result in data["results"]:
        row = {key: result.get(key) for key in (
            "example", "ref", "outcome", "reason", "firstRank", "retrieved", "degraded", "passed",
            "ms", "usage", "steps", "judgment")}
        row["citations"] = len(result["citations"])
        row["matches"] = [c["matchKind"] for c in result["citations"] if c.get("matchKind")]
        row["missingSources"] = len(result["missing"])
        row["missingTerms"] = len(result["missingTerms"])
        rows.append(row)
    return {"run": run, "frozen": dataset["created"], "rules": dataset["rules"], "rows": rows}


if __name__ == "__main__":
    print(json.dumps(export(sys.argv[1]), indent=2, ensure_ascii=False))
