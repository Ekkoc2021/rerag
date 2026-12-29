"""Stage 19 replay on an authorized lab host. Only synthetic trial documents use the supplied prefix."""

import argparse
import base64
import json
import re
import time
from datetime import datetime, timezone
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import ProxyHandler, Request, build_opener

HTTP = build_opener(ProxyHandler({}))
ACTORS = dict(
    line.split("=", 1)
    for line in Path("/etc/rerag/demo/lab.users").read_text().splitlines()
    if "=" in line
)
AT = "2032-01-01T00:00:00Z"
DOCUMENTS = {
    "room": "星桥大厅 | 配备 | 星环投影机",
    "model": "星环投影机 | 设备编号 | ZX702",
    "team": "ZX702 | 维护团队 | 松柏小组",
    "depot": "松柏小组 | 驻地 | 兰亭工坊",
    "second": "南山展厅 | 配备 | 白帆音箱",
    "sound": "白帆音箱 | 维护团队 | 青竹小组",
    "auto": "远帆阅览室配备海棠打印机。海棠打印机归属文印中心。",
    "private": "ZX702 | 内部调度 | 松石专线",
}
TOPICS = {
    "room": "星桥大厅设备清单",
    "model": "星环投影机型号",
    "team": "ZX702维护团队",
    "depot": "松柏小组驻地",
    "second": "南山展厅设备清单",
    "sound": "白帆音箱维护团队",
    "auto": "阅览室打印机归属",
    "private": "ZX702内部调度",
    "sheet": "ZX702巡检单",
}
QUESTIONS = {
    "local": (
        "星桥大厅的投影机由哪个维护团队负责？",
        "松柏小组",
        ["room", "model", "team"],
    ),
    "multi": (
        "星环投影机的维护团队驻地在哪里？",
        "兰亭工坊",
        ["model", "team", "depot"],
    ),
    "ocr": ("设备编号 ZX702 的维护周期是多少天，费用是多少 GEL？", "45,350", ["sheet"]),
    "auto": ("远帆阅览室配备的打印机归属哪个中心？", "文印中心", ["auto"]),
    "global": (
        "请概括星桥大厅和南山展厅各配备的设备名称。",
        "星环投影机,白帆音箱",
        ["room", "second"],
    ),
    "hidden": ("ZX702 的内部调度专线是什么？", "", []),
}


def emit(**row):
    print(json.dumps(row, ensure_ascii=False, separators=(",", ":")), flush=True)


def call(path, body=None, actor="curator", method=None, backend=None, port=18080):
    headers = {
        "Authorization": "Bearer " + ACTORS[actor],
        "X-User-Id": actor,
        "Content-Type": "application/json",
    }
    if backend:
        headers["X-Rerag-Backend"] = backend
        headers["X-Rerag-Strategy"] = "RERAG"
    data = json.dumps(body).encode() if body is not None else None
    url = "http://127.0.0.1:" + str(port) + "/api/v1/" + path
    req = Request(url, data, headers, method=method)
    try:
        with HTTP.open(req, timeout=160) as reply:
            raw = reply.read()
            return reply.status, json.loads(raw) if raw else {}
    except HTTPError as exc:
        return exc.code, {}


def need(path, body=None, **options):
    status, result = call(path, body, **options)
    if not 200 <= status < 300:
        raise RuntimeError(path, status)
    return result


def binary(file):
    return {
        "filename": file,
        "contentBase64": base64.b64encode(
            (Path("fixtures") / file).read_bytes()
        ).decode(),
    }


def setup(prefix, scoped):
    for file in (
        "mixed.pdf",
        "device.png",
        "device.jpg",
        "scan.pdf",
        "blank-last.pdf",
        "blank.png",
        "native.pdf",
    ):
        status, chunks = call("graph/preview", binary(file))
        emit(
            preview=file,
            status=status,
            anchors=[c["sourceAnchor"] for c in chunks],
            fields=all(t in str(chunks) for t in ["ZX702", "45", "350"]),
        )
    for name in [*DOCUMENTS, "sheet"]:
        doc = prefix + name
        space = "staff" if name == "private" else "review"
        current = need("graph/documents")
        payload = (
            binary("scan.pdf" if scoped else "mixed.pdf")
            if name == "sheet"
            else {"filename": doc + ".md", "content": DOCUMENTS[name]}
        )
        body = {
            "documentId": doc,
            "version": 1,
            **payload,
            "validFrom": "2031-12-01T00:00:00Z",
            "validUntil": "2032-02-01T00:00:00Z",
            "dimensions": {"region": prefix},
        }
        if scoped:
            body["dimensions"]["topic"] = TOPICS[name]
        status, uploaded = call("knowledge-bases/" + space + "/documents", body)
        emit(upload=doc, status=status, chunks=uploaded.get("chunkCount"))
        if status != 201:
            raise RuntimeError("upload", doc, status)
        if name == "sheet":
            continue
        edit = {
            "document": doc,
            "space": space,
            "version": 1,
            "mode": "AUTO",
            "revision": current["revision"],
        }
        status, result = call("graph/build", edit)
        emit(build=doc, status=status, result=result)
        if status != 200 and name != "auto":
            raise RuntimeError("build", doc, status)
        if name == "room" and status == 200:
            emit(
                staleWrite=call("graph/build", edit)[0],
                deniedWrite=call("graph/build", edit, "reviewer")[0],
            )


def question(prefix, text, at=AT):
    return {"question": text, "dimensions": {"region": prefix}, "asOf": at}


def explore(prefix):
    for actor, port, at in [
        ("reviewer", 18080, AT),
        ("reviewer", 18082, AT),
        ("reviewer", 18081, AT),
        ("curator", 18080, AT),
        ("learner", 18080, AT),
        ("reviewer", 18080, "2032-02-01T00:00:00Z"),
    ]:
        body = {**question(prefix, "星桥大厅", at), "global": False, "hops": 4}
        code, result = call("graph/search", body, actor, port=port)
        view = result.get("graph", {})
        emit(
            actor=actor,
            port=port,
            at=at,
            status=code,
            nodes=view.get("nodes"),
            relations=view.get("relations"),
            paths=[
                (s["hop"], s["edge"]["chunk"].split(":")[0])
                for s in view.get("path", [])
            ],
            internal="松石专线" in str(result),
        )
    status, result = call(
        "graph/search",
        {**question(prefix, "全局概览"), "global": True, "hops": 3},
        "reviewer",
    )
    emit(
        mode="communities",
        status=status,
        topics=[c["topic"] for c in result.get("graph", {}).get("communities", [])],
    )


def lifecycle(prefix):
    # A fresh namespace is mandatory. Refuse to withdraw anything left by another run.
    names = [prefix + name for name in ("history", "clash")]
    if any(call("documents/" + doc)[0] != 404 for doc in names):
        raise ValueError("Lifecycle fixture already exists")

    def publish(doc, version, team):
        body = {
            "documentId": doc,
            "version": version,
            "filename": doc + ".md",
            "content": "新枝厅 | 管理方 | " + team,
            "validFrom": "2031-12-01T00:00:00Z",
            "validUntil": "2032-02-01T00:00:00Z",
            "dimensions": {"region": prefix, "topic": "新枝厅管理方"},
        }
        need("knowledge-bases/review/documents", body)

    def change(op, version):
        data = {
            "space": "review",
            "document": names[0],
            "version": version,
            "revision": need("graph/documents")["revision"],
            "mode": "STRUCTURED",
        }
        return need("graph/" + op, data)["revision"]

    scope = question(prefix, "新枝厅的管理方是谁？")

    def verify(stage, expected):
        result = need(
            "graph/search",
            {**scope, "global": False, "hops": 2},
            actor="reviewer",
            port=18082,
        )
        found = [item["edge"]["fact"]["object"] for item in result["graph"]["path"]]
        emit(stage=stage, objects=found, expected=expected, revision=result["revision"])
        if found != expected:
            raise AssertionError(stage)

    publish(names[0], 1, "南树队")
    change("build", 1)
    verify("built-v1", ["南树队"])
    publish(names[0], 2, "北树队")
    verify("stale-v1", [])
    change("build", 2)
    verify("rebuilt-v2", ["北树队"])
    change("remove", 2)
    verify("removed", [])
    need("documents/" + names[0])
    change("build", 2)
    publish(names[1], 1, "东树队")
    for backend in ["GRAPH_LOCAL", "ELASTICSEARCH"]:
        answer = need("answers", scope, actor="reviewer", backend=backend)
        emit(stage="conflict", backend=backend, reason=answer.get("refusalReason"))
        if answer.get("refusalReason") != "CONFLICT":
            raise AssertionError("conflict missed")
    for doc in names:
        need("documents/" + doc, method="DELETE")
    verify("withdrawn", [])
    change("remove", 2)


def photo(prefix, revision):
    doc = prefix + "photo"
    status, previous = call("documents/" + doc)
    if revision:
        if (
            status != 200
            or previous["version"] != 1
            or previous["knowledgeSpace"] != "review"
            or previous["dimensions"] != {"region": prefix, "topic": "影印通知"}
        ):
            raise ValueError("Expected the original synthetic photo")
    elif status != 404:
        raise ValueError("Photo fixture already exists")
    version = 2 if revision else 1
    data = binary("size50.png" if revision else "relation.png")
    chunks = need("graph/preview", data)
    emit(preview=[(c["sourceAnchor"], c["text"]) for c in chunks])
    if not all(t in str(chunks) for t in ["阅览室", "打印机", "文印中心"]):
        raise ValueError("Unclear scan, check recognition before publication")
    if revision and str(chunks).count("海棠打印机") != 2:
        raise ValueError("Entity still inconsistent")
    need(
        "knowledge-bases/review/documents",
        {
            **data,
            "documentId": doc,
            "version": version,
            "validFrom": "2031-12-01T00:00:00Z",
            "validUntil": "2032-02-01T00:00:00Z",
            "dimensions": {"region": prefix, "topic": "影印通知"},
        },
    )
    edit = {
        "document": doc,
        "space": "review",
        "version": version,
        "mode": "AUTO",
        "revision": need("graph/documents")["revision"],
    }
    status, result = call("graph/build", edit)
    state = need("quality")
    emit(
        build=doc,
        status=status,
        result=result,
        pipeline=state["pipeline"],
        epoch=state["epoch"],
    )
    body = question(prefix, QUESTIONS["auto"][0])
    found = need(
        "graph/search",
        {**body, "global": False, "hops": 3},
        actor="reviewer",
        port=18082,
    )
    for step in found["graph"]["path"]:
        edge = step["edge"]
        if edge["chunk"].split(":")[0] == doc:
            emit(anchor=edge["anchor"], fact=edge["fact"])
    result = need("answers", body, actor="reviewer", backend="GRAPH_LOCAL")
    if any(c["chunkId"].split(":")[0] != doc for c in result.get("citations", [])):
        raise RuntimeError("Unexpected source outside the trial")
    emit(
        answer=result.get("answer"),
        refusal=result.get("refusalReason"),
        anchors=[c["sourceAnchor"] for c in result.get("citations", [])],
    )


def project_scan(prefix):
    doc = prefix + "sheet"
    registry = need("graph/documents")
    if any(r["document"] == doc for r in registry["documents"]):
        raise ValueError("Scan already projected")
    edit = {
        "document": doc,
        "space": "review",
        "version": 1,
        "mode": "AUTO",
        "revision": registry["revision"],
    }
    status, result = call("graph/build", edit)
    emit(build=doc, status=status, result=result, pipeline=need("quality")["pipeline"])
    body = {**question(prefix, "ZX702 的维护费用"), "global": False, "hops": 1}
    found = need("graph/search", body, actor="reviewer", port=18082)
    for item in found["graph"]["path"]:
        edge = item["edge"]
        if edge["chunk"].split(":")[0] == doc:
            emit(anchor=edge["anchor"], fact=edge["fact"])


def compare(prefix, timestamp):
    for i, (key, (text, expected, labels)) in enumerate(QUESTIONS.items()):
        target = [prefix + s for s in labels]
        body = question(prefix, text, timestamp)
        baseline = need("lab/rank", body, actor="reviewer")["rankings"]["ranked"]
        graph = need(
            "graph/search",
            {**body, "global": key == "global", "hops": 3},
            actor="reviewer",
        )
        for stage, hits in (("ranked", baseline), ("graph", graph["evidence"])):
            ids = [r["chunkId"].split(":")[0] for r in hits[:5]]
            emit(
                case=key,
                stage=stage,
                targets=target,
                top=ids,
                full=bool(target) and set(target).issubset(ids),
            )
        options = [
            "ELASTICSEARCH",
            "GRAPH_GLOBAL" if key == "global" else "GRAPH_LOCAL",
        ]
        for mode in options[::-1] if i % 2 else options:
            start = time.monotonic()
            code, result = call("answers", body, "reviewer", backend=mode)
            docs = [h["chunkId"].split(":")[0] for h in result.get("citations", [])]
            answer = result.get("answer") or ""
            if any(doc not in {prefix + key for key in TOPICS} for doc in docs):
                raise RuntimeError("Unexpected source outside the trial")
            match = (
                all(t in answer for t in expected.split(","))
                if labels
                else result.get("refusalReason") == "NO_EVIDENCE" and not docs
            )
            emit(
                case=key,
                backend=mode,
                status=code,
                trace=result.get("traceId"),
                result=result.get("outcome"),
                answer=answer if docs else "",
                reason=result.get("refusalReason"),
                ms=round(1000 * (time.monotonic() - start), 2),
                cached=result.get("cached"),
                degraded=result.get("degraded"),
                terms=match,
                docs=docs,
                full=bool(target) and set(target).issubset(docs),
                ocr=any(
                    "@ocr-" in h["sourceAnchor"] for h in result.get("citations", [])
                ),
            )


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "mode",
        choices=["setup", "scoped", "explore", "compare", "lifecycle", "scan", "photo"],
    )
    parser.add_argument("prefix")
    parser.add_argument("--at", default=AT)
    parser.add_argument("--correct", action="store_true")
    args = parser.parse_args()
    if not re.fullmatch(r"graph19-[a-z0-9]+-", args.prefix):
        raise ValueError("Use a fresh synthetic trial prefix, e.g. graph19-run1-")
    quality = need("quality")
    emit(
        start=datetime.now(timezone.utc).isoformat(),
        mode=args.mode,
        prefix=args.prefix,
        at=args.at,
        pipeline=quality["pipeline"],
        epoch=quality["epoch"],
    )
    if args.mode in ("setup", "scoped"):
        setup(args.prefix, args.mode == "scoped")
    if args.mode == "explore":
        explore(args.prefix)
    if args.mode == "compare":
        compare(args.prefix, args.at)
    if args.mode == "lifecycle":
        lifecycle(args.prefix)
    if args.mode == "scan":
        project_scan(args.prefix)
    if args.mode == "photo":
        photo(args.prefix, args.correct)
