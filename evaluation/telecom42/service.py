"""Scoped synthetic demo only. Run on the mini PC against its temporary HTTP validation service."""
import json
import subprocess
from replay import call

QUESTIONS = {
    "S": ("SHOP", "银杏卡营业厅续费月租多少，当前订单状态如何？"),
    "F": ("FIELD", "海棠宽带城区报修多久回电，当前工单进度如何？"),
    "N": ("NETWORK", "青石汇聚环主路由抖动报谁，当前工单状态如何？"),
}


def emit(**row):
    print(json.dumps(row, ensure_ascii=False), flush=True)


def probe(key, number, actor="learner", *, change=None, omit=False):
    scene, q = change or QUESTIONS[number[0]]
    body = dict(scene=scene, question=q)
    if not omit:
        body["ticket"] = number
    result = call(body, "search", actor)
    status = result.get("status") or {}
    sources = [c["source"] for c in result.get("answer", {}).get("claims", [])]
    emit(key=key, outcome=result.get("error") or status.get("outcome"), sources=sources,
         sql=status.get("sqlRevision"), dispatch=status.get("dispatchRevision"),
         observed=status.get("observedAt"), ms=result.get("ms"), version=result.get("version"))


def flip(before, after):
    # Fixed two-state experiment on F101 only. Roll forward the version even when restoring.
    command = """
import sqlite3,sys
with sqlite3.connect('/state/status.db',timeout=2) as db:
    cursor=db.execute("update dispatch set state=?,revision=revision+1 where reference='F101' and scene='FIELD' and state=?",
                      (sys.argv[2],sys.argv[1]))
    if cursor.rowcount != 1:
        raise RuntimeError('Fixture has changed; stop without replacing newer data')
"""
    subprocess.run(["docker", "exec", "rerag-telecom-dispatch", "python", "-B", "-c", command, before, after],
                   check=True, timeout=10)


def run():
    for number in ("S100","F100","N100"):
        probe(number+"-rule", number, omit=True)
        probe(number, number)
    for number in ("F102","F103","F104","F105","N101","N999"):
        probe(number, number)
    probe("operator", "N101", "curator")
    probe("wrong-scene","S100",change=QUESTIONS["N"])
    probe("wrong-channel","S100",change=("SHOP","银杏卡线上续费月租多少，当前订单状态如何？"))
    probe("ambiguous","S100",change=("SHOP","银杏卡续费月租多少，当前订单状态如何？"))
    probe("status-only","F100",change=("FIELD","海棠宽带城区报修工单进度"))
    probe("malformed","S1000")
    emit(key="operator-stat",counts=call({},"stats"))
    emit(key="forbidden-stat",outcome=call({},"stats","learner").get("error"))
    probe("before","F101")
    flip("WAITING","BOOKED")
    try:
        probe("change","F101")
    finally:
        flip("BOOKED","WAITING")
    probe("restored","F101")


if __name__ == "__main__":
    run()
