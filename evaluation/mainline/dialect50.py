"""Unseen, independently phrased stress cases. Do not use to change the release being scored."""
from run46 import test, rows
import json, re

# 1-based document and fact ordinals. Empty slots mean no evidence for the requested service.
items = [
(1,"14","我给孩子问榆港轻享卡，月租和办理地点请一起发我。"),
(2,"23","白露校园卡当天能用上吗？一个月能上多少G？"),
(3,"12","青枫亲情卡每月多少钱？共享的那部分有多少流量？"),
(5,"24","青禾补卡家里人能跑一趟吗？证件要求也讲下。"),
(8,"3","松石电子卡换机急着用，今天交资料多久办完？"),
(9,"","远帆漫游包的境外报警电话是多少？"),
(12,"34","梅岭临时包我还没用，怎么退订？留着能用多久？"),
(13,"23","银沙充值纠错要拿什么凭证，要等几个工作日才能拿到钱？"),
(15,"14","赤湾差额返还申请资格、找谁复核，能都列出来吗？"),
(20,"1","银杏卡营业厅续费有人说每月收一百，实际月费呢？"),
(21,"1","榕湾家庭宽带约了师傅，大概要多久才给我打电话？"),
(24,"34","沙洲公寓宽带我想取消，怎么操作，不给处理找谁升级？"),
(25,"12","云岗弱光报障第一步要做啥，取证要求也给我。"),
(26,"34","春台光猫离线派给谁，后面怎么复测？"),
(27,"2","北峰拨号失败现场要拍什么留证？"),
(28,"4","竹桥间歇断网的复测要求里有时间规定吗？"),
(29,"23","泠泉跨楼移机能去哪装，施工限制有哪些？"),
(30,"","江畔全屋组网在售的路由器品牌有哪些？"),
(33,"12","紫藤网线故障拿什么测，怎样才算有问题？"),
(39,"14","云岭远郊报修多久回电，修好了还要跟进多久？"),
(41,"34","虹桥核心环丢包，日志范围多长，什么情况下才准关单？"),
(42,"12","汀州边缘网拥塞，先查什么，再通知谁？"),
(43,"4","鹭港接入环中断双端好了能马上关闭吗？"),
(45,"23","皓月机房高温多久升级，临时怎么处理？"),
(46,"4","山岚直流掉电市电来了就可以结单吗？恢复判据给一下。"),
(47,"","枫堤水浸告警保险公司的联系电话是什么？"),
(49,"13","镜湖出口扩容变更窗口、回滚条件，一起发到值班群前让我核对下。"),
(50,"34","文峰版本升级要是检查没过，什么情况回退，回退动作呢？"),
(53,"23","樱谷基站退服先看哪里，应该叫哪个部门一起处理？"),
(54,"14","秋禾语音单通采集什么，恢复后观察多久？"),
]

docs=rows("documents.jsonl")
assert len({q for _,_,q in items})==30
assert {q for _,_,q in items}.isdisjoint(r["question"] for r in rows("blind.jsonl"))
for number,slots,question in items:
    d=docs[number-1]
    facts=re.findall(r"】[^：]+：([^。]+)。",d["content"])
    assert len(facts)==4
    q=dict(id=f"D{number:02d}",doc=d["documentId"],status=None,question=question,
           expected=[facts[int(k)-1] for k in slots])
    print(json.dumps(test((q,number%2==0)),ensure_ascii=False),flush=True)
