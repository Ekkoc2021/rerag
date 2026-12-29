"""Replay only the frozen, synthetic inputs on the disposable stage 27 lab."""

import argparse
import hashlib
import json
import subprocess
import sys
from pathlib import Path
from uuid import UUID

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "meeting"))
from lab import archive, call, emit, need, stamp

PORT = 18089
STATE = Path("/run/rerag-telecom27")
INPUT = Path(__file__).with_name("frozen.json")


def isolated():
    # Refuse any publication to a regular instance, even if a port was reassigned.
    name = "rerag-telecom27-app"
    raw = subprocess.check_output(["docker", "inspect", name], text=True)
    row = json.loads(raw)[0]
    mounts = {x["Destination"]: Path(x["Source"]) for x in row["Mounts"]}
    env = set(row["Config"]["Env"])
    if not (
        row["Config"]["Labels"].get("rerag.telecom27.session")
        == (STATE / "session").read_text().strip()
        and row["NetworkSettings"]["Ports"]["8080/tcp"]
        == [{"HostIp": "127.0.0.1", "HostPort": str(PORT)}]
        and mounts["/config/application-lab.yaml"] == STATE / "application-lab.yaml"
        and mounts["/run/secrets/lab.pg.password"] == STATE / "pg"
        and mounts["/run/secrets/lab.es.key"] == STATE / "es-app"
        and mounts["/run/secrets/lab.redis.password"] == STATE / "redis"
        and "RERAG_DEMO_ES_URL=http://rerag-telecom27-es:9200" in env
    ):
        raise RuntimeError("Not the isolated lab")
    return hashlib.sha256(mounts["/srv/app.jar"].read_bytes()).hexdigest()


def snapshot():
    info = need("quality", port=PORT)
    return {k: info[k] for k in ("pipeline", "epoch")}


def seed(docs, stream):
    if any(call("documents/" + key, port=PORT)[0] != 404 for key in docs):
        raise ValueError("Start with a fresh isolated database")
    for key, doc in docs.items():
        body = {k: v for k, v in doc.items() if k != "space"}
        body.update(documentId=key, version=1, filename=key + ".md")
        space = doc["space"]
        result = need("knowledge-bases/" + space + "/documents", body, port=PORT)
        graph = None
        if key.startswith("net-"):
            previous = need("graph/documents", port=PORT)["revision"]
            graph = need(
                "graph/build",
                {
                    "document": key,
                    "space": space,
                    "version": 1,
                    "mode": "STRUCTURED",
                    "revision": previous,
                },
                port=PORT,
            )
        emit(stream, document=key, chunks=result["chunkCount"], graph=graph)
        print(key, flush=True)


def ask(item, mode):
    actor = item["actor"]
    if mode == "formal":
        code, r, ms = call(
            "answers",
            item["request"],
            actor,
            port=PORT,
            backend="GRAPH_LOCAL" if item["id"].startswith("G") else "ELASTICSEARCH",
        )
        extra = {"cached": r.get("cached"), "trace": r.get("traceId")}
    else:
        code, p, ms = call("meeting/trials/" + mode, item["request"], actor, port=PORT)
        r = p.get("response", {})
        extra = {
            k: p.get(k)
            for k in (
                "arm",
                "calls",
                "tokens",
                "verification",
                "candidates",
                "eligible",
                "fallback",
            )
        }
    return {
        "id": item["id"],
        "actor": actor,
        "mode": mode,
        "status": code,
        "ms": ms,
        "answer": r.get("answer"),
        "reason": r.get("refusalReason"),
        "degraded": r.get("degraded"),
        "citations": [
            {
                k: c.get(k)
                for k in ("chunkId", "documentVersion", "sourceAnchor", "text")
            }
            for c in r.get("citations", [])
        ],
        **extra,
    }


def repair(pack, out):
    """An explicit counterfactual. A policy owner supplies the missing model as new material."""
    key = "net-gap-model"
    if call("documents/" + key, port=PORT)[0] != 404:
        raise ValueError("Already repaired")
    tasks = {item["id"]: item for item in pack["cases"]}

    def probe(stage):
        now = snapshot()
        for case in ("G05", "G06", "G02"):
            emit(out, stage=stage, snapshot=now, **ask(tasks[case], "formal"))

    probe("gap")
    body = {
        "documentId": key,
        "version": 1,
        "filename": key + ".md",
        "validFrom": "2026-05-01T00:00:00Z",
        "dimensions": {**tasks["G05"]["request"]["dimensions"], "topic": key},
        "content": "暮云接入设备 | 设备型号 | 雨燕型",
    }
    receipt = need("knowledge-bases/staff/documents", body, port=PORT)
    emit(out, document=body, chunks=receipt["chunkCount"])
    probe("published")
    receipt = need(
        "graph/build",
        {
            "document": key,
            "space": "staff",
            "version": 1,
            "mode": "STRUCTURED",
            "revision": need("graph/documents", port=PORT)["revision"],
        },
        port=PORT,
    )
    emit(out, graph=receipt)
    probe("projected")


def export_paths(action):
    """Select only metadata for these requests. No prompts, credentials or account rows."""
    isolated()
    batch = "formal" if action == "paths" else "repair"
    records = [
        json.loads(line)
        for line in Path(f"records/telecom27-{batch}.jsonl").read_text().splitlines()
    ]
    if (
        sum("trace" in r for r in records) != (30 if batch == "formal" else 9)
        or records[-1]["isolated"]["epoch"] > snapshot()["epoch"]
    ):
        raise ValueError("Incomplete run or different lab")
    attempts = {str(UUID(r["trace"])): r for r in records[1:-1] if r.get("trace")}
    keys = ",".join("'" + k + "'" for k in attempts)
    query = f"""SELECT json_build_object('trace',a.trace_id,'mode',b.mode,'ms',a.duration_millis,
              'cached',a.cached,'outcome',a.outcome,'reason',a.refusal_reason,'count',a.citation_count,
              'steps',jsonb_path_query_array(b.report,'$.decisions[*].action'))
              FROM answer_trace a LEFT JOIN lab_run b ON a.trace_id=b.id::text
              WHERE a.trace_id IN ({keys}) ORDER BY a.created_at"""
    output = subprocess.check_output(
        [
            "docker",
            "exec",
            "rerag-telecom27-pg",
            "psql",
            "-U",
            "rerag_demo",
            "-d",
            "rerag_demo",
            "-tA",
            "-c",
            query,
        ],
        text=True,
    )
    audit = list(map(json.loads, output.splitlines()))
    if {r["trace"] for r in audit} != set(attempts):
        raise ValueError("Missing trace")
    with archive("telecom27-" + action) as out:
        for row in audit:
            emit(out, id=attempts[row["trace"]]["id"], **row)
    print("Linked", len(audit), "requests")


def run(action):
    if action in ("paths", "repair-paths"):
        export_paths(action)
        return
    jar = isolated()
    raw = INPUT.read_bytes()
    pack = json.loads(raw)
    for actor, expected in pack["grants"].items():
        if set(need("iam/me", actor=actor, port=PORT)["access"]["spaces"]) != set(
            expected
        ):
            raise RuntimeError("Unexpected role: " + actor)
    with archive("telecom27-" + action) as out:
        emit(
            out,
            action=action,
            main=stamp(),
            isolated=snapshot(),
            jar=jar,
            suite=hashlib.sha256(raw).hexdigest(),
        )
        if action == "seed":
            seed(pack["docs"], out)
        elif action == "repair":
            repair(pack, out)
        else:
            for item in pack["cases"]:
                if action == "formal":
                    modes = ["formal"]
                elif item["id"].startswith("G"):
                    modes = (
                        ["D", "VERIFIED"] if action == "paired" else ["VERIFIED", "D"]
                    )
                else:
                    continue
                for mode in modes:
                    event = ask(item, mode)
                    emit(out, **event)
                    print(
                        mode, item["id"], event["status"], event["reason"], flush=True
                    )
        emit(out, main=stamp(), isolated=snapshot())


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "action",
        choices=(
            "seed",
            "formal",
            "paired",
            "reverse",
            "paths",
            "repair",
            "repair-paths",
        ),
    )
    run(parser.parse_args().action)
