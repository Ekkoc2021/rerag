"""Freeze inputs before the run. All entities and operating rules are fictional."""

import json
from pathlib import Path

HERE = Path(__file__).resolve().parent
LAB = HERE.parent / "lab"
AT = "2026-06-01T02:00:00Z"
GRANTS = {
    "shop": ["retail"],
    "care": ["care"],
    "staff": ["staff"],
    "operator": ["retail", "care"],
    "reviewer": ["review"],
}
FIBER = {"region": "bay27", "channel": "install"}
NOC = {"region": "bay27", "channel": "network"}
EXTRA = {
    "fiber-new": (
        "care",
        "海湾区家庭宽带新装预约，需要登记装机地址和期望上门时段。具体到场时间以装维订单的预约回执为准。",
    ),
    "fiber-move": (
        "care",
        "海湾区家庭宽带移机申请需要提供原装机地址和新装机地址。新址能否安装，须等待资源系统核查。",
    ),
    "fiber-note": (
        "staff",
        "海湾区家庭宽带装维人员遇到端口资料不符，须提交资源校核单。该单由潮汐资源组受理。",
    ),
    "net-site": ("staff", "南桥机房 | 配备 | 青岚接入设备"),
    "net-model": ("staff", "青岚接入设备 | 设备型号 | 雨燕型"),
    "net-owner": ("staff", "雨燕型 | 维护团队 | 海棠维护组"),
    "net-base": ("staff", "海棠维护组 | 驻地 | 西港服务站"),
    "net-gap": ("staff", "北桥机房 | 配备 | 暮云接入设备"),
}


# Single-source cases use a literal fact in both the citation and the answer.
# The multi-document and refusal expectations are separate from any model input.
def documents():
    source = LAB / "corpus"
    rows = json.loads((source / "manifest.json").read_text("utf8"))
    result = {}
    for row in rows:
        key = row["documentId"]
        result[key] = {
            "space": row["knowledgeSpace"],
            "content": (source / row["filename"]).read_text("utf8"),
            **{
                k: row[k] for k in ("validFrom", "validUntil", "dimensions") if k in row
            },
        }
    for key, (space, text) in EXTRA.items():
        dims = FIBER if key.startswith("fiber-") else NOC
        result[key] = {
            "space": space,
            "content": text,
            "validFrom": "2026-05-01T00:00:00Z",
            "dimensions": {**dims, "topic": key},
        }
    return result


def cases():
    result = []

    def add(key, actor, question, dims, terms, refs, reason=None, at=AT):
        result.append(
            {
                "id": key,
                "actor": actor,
                "request": {"question": question, "dimensions": dims, "asOf": at},
                "terms": terms,
                "evidence": refs,
                "refuse": reason,
            }
        )

    for path in ("cases.jsonl", "holdout-v1.jsonl"):
        for line in (LAB / path).read_text("utf8").splitlines():
            row = json.loads(line)
            k = row["id"]
            if not k.startswith(("B0", "N0")) and k not in ("H19", "H23"):
                continue
            actor = next(
                a
                for a, spaces in GRANTS.items()
                if set(spaces) == set(row["grantedSpaces"])
            )
            evidence = row.get("evidence", {})
            terms = {"B06": ["电子"], "H19": ["次日", "纸质"]}.get(
                k, list(evidence.values())
            )
            add(
                k,
                actor,
                row["question"],
                row["dimensions"],
                terms,
                evidence,
                row.get("refuse"),
                row.get("asOf", AT),
            )

    add(
        "F01",
        "care",
        "海湾区家庭宽带新装预约需要登记什么？",
        FIBER,
        ["装机地址", "时段"],
        {"fiber-new": "期望上门时段"},
    )
    add(
        "F02",
        "care",
        "家庭宽带移机申请需要提供哪些地址？",
        FIBER,
        ["原装机地址", "新装机地址"],
        {"fiber-move": "原装机地址和新装机地址"},
    )
    add(
        "F03",
        "staff",
        "家庭宽带装维人员遇到端口资料不符，应提交什么单，由哪个组受理？",
        FIBER,
        ["资源校核单", "潮汐资源组"],
        {"fiber-note": "潮汐资源组"},
    )
    add(
        "F04",
        "operator",
        "我的宽带新装订单明天几点到场？请给出具体钟点。",
        FIBER,
        [],
        {},
        "NO_EVIDENCE",
    )
    add(
        "F05",
        "care",
        "家庭宽带装维人员遇到端口资料不符，应提交什么单，由哪个组受理？",
        FIBER,
        [],
        {},
        "NO_EVIDENCE",
    )
    add(
        "F06",
        "care",
        "宽带移机新址能否安装要等待哪个系统核查？",
        FIBER,
        ["资源系统"],
        {"fiber-move": "资源系统核查"},
    )
    site = {"net-site": "青岚接入设备"}
    model = {"net-model": "雨燕型"}
    owner = {"net-owner": "海棠维护组"}
    base = {"net-base": "西港服务站"}
    add("G01", "staff", "南桥机房的设备对应哪个型号？", NOC, ["雨燕型"], site | model)
    add(
        "G02",
        "staff",
        "南桥机房的设备由哪个维护团队负责？",
        NOC,
        ["海棠维护组"],
        site | model | owner,
    )
    add(
        "G03",
        "staff",
        "青岚接入设备的维护团队驻地在哪里？",
        NOC,
        ["西港服务站"],
        model | owner | base,
    )
    add(
        "G04",
        "staff",
        "雨燕型的维护团队叫什么，驻地在哪？",
        NOC,
        ["海棠维护组", "西港服务站"],
        owner | base,
    )
    add(
        "G05", "staff", "北桥机房的设备由哪个维护团队负责？", NOC, [], {}, "NO_EVIDENCE"
    )
    add(
        "G06",
        "operator",
        "南桥机房的设备由哪个维护团队负责？",
        NOC,
        [],
        {},
        "NO_EVIDENCE",
    )
    return result


if __name__ == "__main__":
    pack = {"grants": GRANTS, "docs": documents(), "cases": cases()}
    if len(pack["cases"]) != 30 or len({x["id"] for x in pack["cases"]}) != 30:
        raise ValueError("Unexpected task set")
    (HERE / "frozen.json").write_text(
        json.dumps(pack, ensure_ascii=False, indent=2) + "\n",
        encoding="utf8",
        newline="\n",
    )
