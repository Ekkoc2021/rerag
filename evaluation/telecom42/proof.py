"""Exercise the actual gated endpoints. No answer text or user tokens in the archive."""
import json
from replay import call, cases


def emit(**row):
    print(json.dumps(row, ensure_ascii=False), flush=True)


def test_facts():
    for name in ("unseen", "frozen"):
        for case in cases(name):
            body = {k: case[k] for k in ("scene", "question")}
            result = call(body, "search", "learner")
            decision = result["answer"]
            before = [h["id"] for h in result["rankings"][0]["hits"]]
            after = [c["source"] for c in decision["claims"]]
            emit(group=name, key=case["key"], expected=case["gold"], candidates=before, actual=after,
                 supplement=decision["supplemental"], outcome=decision["outcome"], ms=result["ms"])
    for scene, q, expected in [
        ("SHOP","银杏续费月租多少","CLARIFY_SCOPE"),
        ("SHOP","银杏线上和营业厅价格","CLARIFY_SCOPE"),
        ("FIELD","海棠宽带城区可以赔偿多少钱","NOT_SUPPORTED"),
        ("FIELD","未知小区需要准备什么","CLARIFY_OBJECT"),
        ("NETWORK","青石主路负责人手机号","NO_EVIDENCE"),
        ("NETWORK","枫桥端口调拨谁批","WRONG_SCENE"),
    ]:
        reply = call(dict(scene=scene,question=q), "search", "learner")["answer"]
        emit(group="negative", question=q, expected=expected, actual=reply["outcome"], count=len(reply["claims"]))
    for scene, q in [
        ("SHOP","梧桐副卡保号谁办，一月收多少"),
        ("FIELD","海棠城区报修多久回电，准备什么材料"),
        ("NETWORK","青石主路由抖动报谁，多久能销障"),
    ]:
        body = dict(scene=scene,question=q)
        claims = call(body, "search", "learner")["answer"]["claims"]
        assert len(claims) == 2
        assert call(dict(body, claims=claims), "check","learner") == {"error":403}
        for reason, draft in [
            ("VERIFIED", claims),
            ("INCOMPLETE", claims[:1]),
            ("DUPLICATE", [*claims,claims[0]]),
            ("WRONG_SOURCE", [claims[0],dict(claims[1],source=claims[0]["source"])]),
            ("UNSUPPORTED_CLAIM", [dict(claims[0],quote=claims[0]["quote"]+"起"),claims[1]]),
            ("EXTRA_CLAIM", [*claims,dict(claims[0],field="赠品")]),
        ]:
            result = call(dict(body,claims=draft),"check")
            emit(group="check",scene=scene,expected=reason,actual=result["outcome"], count=len(result["claims"]))
        report = call(dict(body,review=True),"compare")
        verdict = report["answer"]
        emit(group="live",scene=scene,expected=[c["source"] for c in claims],
             actual=[c["source"] for c in verdict["claims"]],review=verdict["review"],
             outcome=verdict["outcome"],ms=report["ms"])


if __name__ == "__main__":
    test_facts()
