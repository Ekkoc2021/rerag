"""Read-only historical regression and invalid changes on fixed lab-v32 inventory."""

from assets import CLOUD, PATH
from lab import archive, binary, call, emit, need, stamp
from measure import includes
from scenario import TASKS

COURSE = [
    (
        "K02",
        "课程为 Stage 2 的忠实度和命中率分别设了什么目标？",
        "ch00",
        ("0.85", "0.8"),
    ),
    ("K03", "项目概述中，第三阶段靠哪种策略按问题复杂度选路？", "ch01", ("adaptive",)),
    ("K06", "检索结果里正确来源排得越靠前，哪项排名指标越高？", "ch02", ("mrr",)),
    ("K08", "架构篇的基础分块长度和重叠量是多少？", "ch03", ("500", "50")),
]


def historical():
    with archive("s24-course") as f:
        emit(f, snapshot=stamp())
        for k, q, doc, terms in COURSE:
            status, row, ms = call(
                "answers",
                {"question": q, "asOf": "2026-06-08T13:05:10Z", "dimensions": {}},
                "learner",
                backend="ELASTICSEARCH",
            )
            docs = [x["chunkId"].split(":")[0] for x in row.get("citations", [])]
            answer = row.get("answer") or ""
            emit(
                f,
                id=k,
                status=status,
                ms=ms,
                cached=row.get("cached"),
                docs=docs,
                answer=answer,
                reason=row.get("refusalReason"),
                correct=doc in docs and all(includes(answer.lower(), t) for t in terms),
            )


def challenges():
    with archive("s24-boundary") as f:
        items = need(PATH)
        current = next(r["asset"] for r in items if r["asset"]["code"] == CLOUD["code"])
        draft = {**current, "version": current["version"] + 1}
        for reason, body, expected in [
            ("stale_location", {**current, "site": "异地园区"}, 409),
            ("expired", {**draft, "until": "2020-01-01T00:00:00Z"}, 400),
            ("similar_model", {**draft, "model": "云鹊型"}, 400),
            ("skipped_version", {**draft, "version": draft["version"] + 1}, 409),
        ]:
            code, _, ms = call(PATH, body)
            emit(f, reason=reason, status=code, ms=ms)
            assert code == expected
        code, _, ms = call(
            PATH + "/check",
            {"code": "QS-YF-O1", "version": 1, "image": binary("scan44.png")},
        )
        emit(f, reason="letter O instead of zero", status=code, ms=ms)
        assert code == 409
        assert items == need(PATH)
        task = next(t for t in TASKS if t.id == "G01")
        for actor in ["learner", "operator", "staff", "operator"]:
            code, r, ms = call("answers", task.request(), actor, backend="GRAPH_LOCAL")
            answer = r.get("answer") or ""
            refs = [x["chunkId"] for x in r.get("citations", [])]
            emit(
                f,
                actor=actor,
                status=code,
                answer=answer,
                cached=r.get("cached"),
                refs=refs,
                reason=r.get("refusalReason"),
                ms=ms,
            )
            if actor != "staff":
                assert "青杉" not in answer and not refs


if __name__ == "__main__":
    historical()
    challenges()
