"""One-time provisioning. Confirm the frozen labels before allowing the holdout replay."""

import time
from hashlib import sha256
from pathlib import Path

from lab import archive, call, emit, stamp
from measure import replay
from seed import build, check_roles, dataset, publish, sync
from suite import labels, manifest, partition, site_tasks
from trials import trial


def install(start=1, pending=None):
    check_roles()
    content = manifest()
    if Path("suite.jsonl").read_bytes() != content:
        raise RuntimeError("Manifest mismatch")
    with archive("s24-install" if not pending else "s24-resume") as f:
        emit(f, before=stamp(), manifest=sha256(content).hexdigest())
        for i in range(start, 10):
            tasks, docs = site_tasks(i)
            for key, (space, text) in docs.items():
                doc = tasks[0].prefix + key
                if pending:
                    if pending != doc:
                        continue
                    status, existing, _ = call("documents/" + doc)
                    if (
                        status != 200
                        or existing["version"] != 1
                        or existing["knowledgeSpace"] != space
                        or existing["dimensions"]
                        != {"region": tasks[0].region, "topic": key}
                        or "|" not in text
                    ):
                        raise ValueError("Check interrupted publish before resuming")
                    begin = time.monotonic()
                    emit(
                        f,
                        document=doc,
                        count=existing["chunkCount"],
                        graph=build(doc, space),
                        writeMs=None,
                        buildMs=round((time.monotonic() - begin) * 1000),
                    )
                    pending = None
                    continue
                # 31 requests per site. Leave headroom below 120/minute per user.
                time.sleep(1.6)
                if call("documents/" + doc)[0] != 404:
                    raise ValueError(doc)
                start = time.monotonic()
                record = publish(
                    doc,
                    space,
                    key,
                    {"filename": doc + ".md", "content": text},
                    tasks[0].region,
                )
                saved = time.monotonic()
                graph = build(doc, space) if "|" in text else None
                emit(
                    f,
                    document=doc,
                    count=record["chunkCount"],
                    graph=graph,
                    writeMs=round((saved - start) * 1000),
                    buildMs=round((time.monotonic() - saved) * 1000) if graph else None,
                )
            if pending:
                raise ValueError("Unknown resume point")
            result = dataset(f"meeting24{i}", f"会务试点 · 园区 {i}", labels(i))
            emit(f, dataset=result["id"], size=result["size"])
            print("site", i, flush=True)
        start = time.monotonic()
        emit(
            f,
            vectors=sync(),
            ms=round((time.monotonic() - start) * 1000),
            after=stamp(),
        )


def execute(name):
    if Path("suite.jsonl").read_bytes() != manifest():
        raise ValueError("Shifting tasks")
    replay("s24-" + name, partition(name), ["A", "D", "ROUTED"], trial, workers=3)


if __name__ == "__main__":
    import sys

    if len(sys.argv) > 1:
        install(int(sys.argv[1]), sys.argv[2])
    else:
        install()
    for part in ("dev", "reg", "hold"):
        execute(part)
