"""Twelve disclosed variations, separate from the new-subject holdout. Run after latency tests."""
import json
from concurrent.futures import ThreadPoolExecutor
from run51 import run

ACCOUNT = "hold51-004"
PAYMENT = "hold51-017"
ROLE = "仅主账户可以移除成员"
LIMIT = "每天最多代缴500元"
CASES = [
    (ACCOUNT, "杉谷家庭账号里，谁有资格把成员移出去？", [ROLE]),
    (ACCOUNT, "我在用杉谷家庭账号，能把别人移出家庭的到底是哪个账号？", [ROLE]),
    (ACCOUNT, "请列出杉谷家庭账号手册里明确写出来的主账户权限。", [ROLE]),
    (ACCOUNT, "想确认杉谷家庭账号的主账户权限和扣款顺位。", [ROLE, "优先扣减家庭余额"]),
    (ACCOUNT, "杉谷家庭账号的主账户每月最多移除多少名成员？", []),
    (ACCOUNT, "杉谷家庭账号的主账户可以移除成员，记录会保留几年？", []),
    (PAYMENT, "浮光通信代缴，今天分几次付，加起来封顶多少钱？", [LIMIT]),
    (PAYMENT, "浮光通信代缴的单日累计上限是多少？", [LIMIT]),
    (PAYMENT, "我问的是浮光通信代缴每天总共能交多少钱。", [LIMIT]),
    (PAYMENT, "用浮光通信代缴，单笔最少多少，一天总共最多多少？", ["每笔不得少于20元", LIMIT]),
    (PAYMENT, "浮光通信代缴一个月最多累计交多少元？", []),
    (PAYMENT, "我用浮光通信代缴，一天最多能交几笔？", []),
]


def jobs():
    for index, (doc, query, expected) in enumerate(CASES, 1):
        case = dict(id=f"D{index:02}", question=query, doc=doc, expected=expected, unsupported=not expected)
        for stream in (False, True):
            yield case, "ADVANCED", stream


if __name__ == "__main__":
    with ThreadPoolExecutor(max_workers=3) as pool:
        for row in pool.map(run, jobs()):
            print(json.dumps(row, ensure_ascii=False), flush=True)
