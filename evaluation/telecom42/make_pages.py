"""Build the reviewable release bundle. No test questions or gold answers enter the service."""
import json
from pathlib import Path

HERE = Path(__file__).resolve().parent
OUTPUT = HERE.parents[1] / "rerag-app/rerag-boot/src/main/resources/telecom/pages.json"


def documents():
    for name in ("school", "unseen"):
        book = json.loads((HERE.parent / "field" / (name + ".json")).read_text("utf8"))
        for page in book["docs"][:6]:
            yield page
    yield from [
        dict(id="G1", title="云杉畅联 个人版续约", body=["套餐月费为48元。", "包含本地流量20GB。", "通过手机营业厅确认。"]),
        dict(id="G2", title="云杉畅联 家庭版续约", body=["套餐月费为78元。", "包含共享流量60GB。", "全体成员到自营厅签字。"]),
        dict(id="H1", title="海棠宽带 城区报修", body=["报修后两小时内回电。", "入户前准备设备序列号。", "接单前可在小程序取消。"]),
        dict(id="H2", title="海棠宽带 乡镇报修", body=["报修后六小时内回电。", "入户前准备光猫标签照片。", "接单前可拨打服务台取消。"]),
        dict(id="J1", title="竹溪机房 核心链路告警", body=["采集最近三次丢包日志。", "由核心网值班组接手。", "观察四十五分钟无异常后销障。"]),
        dict(id="J2", title="竹溪机房 边缘链路告警", body=["采集最近七次丢包日志。", "由边缘接入组接手。", "观察二十分钟无异常后销障。"]),
    ]


if __name__ == "__main__":
    pages = list(documents())
    if not (HERE / "backgrounds.jsonl").exists():
        # Write only explicitly synthetic pages for the existing approved lab model.
        print(json.dumps(dict(docs=pages), ensure_ascii=False))
    else:
        replies = [json.loads(line) for line in (HERE / "backgrounds.jsonl").read_text("utf8").splitlines()]
        assert [p["id"] for p in pages] == [r["id"] for r in replies]
        for page, reply in zip(pages, replies):
            page["scene"] = ("SHOP", "FIELD", "NETWORK")["ABCDEFGHJ".index(page["id"][0]) % 3]
            page["context"] = json.loads(reply["text"].strip().removeprefix("```json").removesuffix("```"))
            assert len(page["context"]) == len(page["body"]) == 3
            assert all(isinstance(c, str) and 0 < len(c) <= 70 for c in page["context"])
        OUTPUT.parent.mkdir(exist_ok=True)
        OUTPUT.write_bytes((json.dumps(pages, ensure_ascii=False, indent=2) + "\n").encode())
