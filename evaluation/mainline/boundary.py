"""Independent conversational probes outside the template, no customer text retained."""
from run46 import send
import json

def run():
    probes=[
        ("price","帮家里老人瞧一眼，棠溪长者卡月费多少，要绑多久？",["月租18元","无最低合约期"]),
        ("shop","青枫亲情卡每月给多大数据额度，在哪儿办？",["30GB","家庭专区"]),
        ("site","请说明竹桥间歇断网，先查什么，怎样确认网络恢复？",["水晶头","半小时"]),
        ("deadline","海棠宽带城区报修，多长时间回电，还要我提前准备什么？",["两小时","序列号"]),
        ("rollback","镜湖出口扩容要是失败了，如何回退，谁来批准？",["路由权重","变更经理"]),
        ("sla","虹桥核心环丢包，多久销障，通知谁处理？",["二十分钟","骨干承载组"]),
        ("missing","榆港轻享卡月租以及赔偿上限？",[]),
        ("mixed","青枫亲情卡和榆港轻享卡哪个月租便宜？",[]),
        ("audit","榆港轻享卡是否能保证每月10GB国内流量，月租是多少？",["月租","10GB"]),
    ]
    for i,(key,question,terms) in enumerate(probes):
        route="answers" if i%2==0 else "answers/stream"
        r,h,ms=send(route,dict(question=question,dimensions={}),
                    headers={"X-Rerag-Strategy":"ADVANCED"} if key=="audit" else {})
        text=r.get("answer") or ""
        ok=all(t in text for t in terms) if terms else r.get("outcome")=="REFUSED"
        print(json.dumps(dict(key=key,ok=ok,outcome=r.get("outcome"),reason=r.get("refusalReason"),
            steps=h.get("X-Rerag-Steps") or r.get("steps"),ms=ms,missing=[t for t in terms if t not in text]),
            ensure_ascii=False),flush=True)


if __name__=="__main__":
    run()
