"""Install a versioned trial corpus without overwriting existing business documents."""

from lab import archive, binary, call, emit, need, stamp
from scenario import AT, DOCS, END, GRANTS, PREFIX, REGION, SCANS, START, TASKS


def check_roles():
    for user, expected in GRANTS.items():
        actual = need("iam/me", actor=user)["access"]["spaces"]
        if sorted(actual) != sorted(expected):
            raise ValueError(f"Unexpected grants for {user}")


def publish(doc, space, topic, payload, region=REGION, version=1):
    body = {
        "documentId": doc,
        "version": version,
        "validFrom": START,
        "validUntil": END,
        "dimensions": {"region": region, "topic": topic},
        **payload,
    }
    return need("knowledge-bases/" + space + "/documents", body)


def build(doc, space, version=1):
    return need(
        "graph/build",
        {
            "document": doc,
            "space": space,
            "version": version,
            "mode": "STRUCTURED",
            "revision": need("graph/documents")["revision"],
        },
    )


def dataset(key, name, cases):
    draft = {
        "key": key,
        "name": name,
        "previous": 0,
        "cases": cases,
        "rules": {
            "minPass": 90,
            "minCitation": 90,
            "maxP95": 15000,
            "maxRegressions": 0,
            "maxTokens": 450000,
        },
    }
    return need("quality/datasets", draft)


def sync():
    result = need("platform/vectors", {})
    return {"count": result["count"], "epoch": result["epoch"]}


def provision(images):
    check_roles()
    for k, file in images.items():
        text = "".join(c["text"] for c in need("graph/preview", binary(file)))
        if "".join(text.split()) != "".join(DOCS[k][1].split()):
            raise ValueError("Review OCR before publication: " + file)
    if any(call("documents/" + PREFIX + key)[0] != 404 for key in DOCS):
        raise ValueError("Namespace occupied")
    with archive("s20-seed") as log:
        emit(log, before=stamp())
        for key, (space, text) in DOCS.items():
            doc = PREFIX + key
            payload = (
                binary(images[key])
                if key in SCANS
                else {"filename": doc + ".md", "content": text}
            )
            result = publish(doc, space, key, payload)
            graph = build(doc, space) if "|" in text else None
            emit(
                log,
                document=doc,
                space=space,
                filename=payload["filename"],
                chunks=result["chunkCount"],
                graph=graph,
            )
            print(doc, flush=True)
        suite = dataset(
            "meeting20", "青石园区 · 会议服务与投影运维", [t.label() for t in TASKS]
        )
        emit(
            log,
            dataset=suite["id"],
            size=suite["size"],
            after=stamp(),
            at=AT,
            vectors=sync(),
        )


if __name__ == "__main__":
    import sys

    provision(dict(zip(("scan", "sheet"), sys.argv[1:], strict=True)))
