"""Focused counterexamples after disclosure. Keep this separate from the sealed draws."""
import json
from concurrent.futures import ThreadPoolExecutor

# One source and two questions per pair. The negative question asks a different relation.
PAIRS = [
    (16, "超限动作", "额度耗尽后暂停夜间加速",
     "春汀夜间畅享的额度用光了会怎么处理？", "春汀夜间畅享的额度用光后是谁负责通知用户？"),
    (17, "票据归属", "发票开给被代缴号码的机主",
     "浮光通信代缴，钱我交的，最后发票开给谁？", "浮光通信代缴开完的发票到哪个页面下载？"),
    (18, "完工记录", "上传整改前后对照图",
     "望舒弱电箱整改收工要留下哪些照片？", "望舒弱电箱整改收工上传的照片要保存多少年？"),
    (19, "取样终端", "使用装维专用笔记本",
     "翠岭上行异常要用哪种设备做测试？", "翠岭上行异常做测试的设备在哪儿领？"),
    (20, "备用资源", "提前预留两对备用纤芯",
     "泠河光缆割接得提前留出多少备用纤芯？", "泠河光缆割接的备用纤芯在哪个配线架？"),
    (21, "负载迁移目标", "将非实时业务迁到北区资源池",
     "金橙边缘节点过热后非实时业务往哪里迁？", "金橙边缘节点过热后由谁批准非实时业务迁移？"),
]


def cases():
    for i, (number, field, answer, yes, no) in enumerate(PAIRS):
        for missing, question in enumerate([yes, no]):
            yield dict(id=f"P{i*2+1+missing:02}", scene=["营业厅", "宽带装维", "网络运维"][i//2],
                       doc=f"hold51-{number:03}", question=question, fields=[field],
                       unsupported=bool(missing), expected=[] if missing else [answer])


def jobs():
    for q in cases():
        for strategy in ["RERAG", "ADVANCED"]:
            # Vary the protocol by document so both protocols see positive and negative cases.
            sse = bool((int(q["id"][1:])-1)//2 % 2) ^ (strategy == "ADVANCED")
            yield q, strategy, sse


if __name__ == "__main__":
    from run51 import run
    with ThreadPoolExecutor(max_workers=3) as pool:
        for record in pool.map(run, jobs()):
            print(json.dumps(record, ensure_ascii=False), flush=True)
