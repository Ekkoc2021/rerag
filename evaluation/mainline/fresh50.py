"""Final unseen wording check on 15 topics absent from the 30-case colloquial regression."""
from run46 import rows, test
import json, re

cases=[
(4,"23","月底才办岚山优选卡的话，一个月多少流量，哪天生效？"),
(6,"24","归林销户我人在外地，可以委托他人吗，需要带什么证件？"),
(10,"23","灯塔夜间包每次用一次扣一次钱吗？帮查下计费方式和有效期。"),
(14,"","碧溪积分兑换线下提货点的地址能发我吗？"),
(18,"12","晚霞融合卡一个月花多少钱，最少得签几个月？"),
(22,"12","林屿企业专线报障后什么时候给我们回电话，现场准备什么？"),
(23,"34","荷塘乡村宽带不装了怎么撤单，超时了通知谁？"),
(31,"","南堤入户改线下个月师傅几点能到？"),
(35,"13","现场怀疑金桂无线干扰，拿什么测比较好？处理步骤一并列一下。"),
(38,"24","暮云园区别墅报修上门材料有要求吗？修完跟进多久？"),
(44,"14","值班碰到林泉交换环路，从哪儿入手，什么情况允许关单？"),
(48,"13","龙池门禁失联请给应急办法，另外属于什么等级？"),
(51,"23","梓溪域名割接谁来批准，什么情况回退？"),
(55,"24","短信网关的同事问白浪短信积压先看哪里，恢复后要观察多久？"),
(57,"","沧海出口主备异常造成的用户损失由哪家保险公司承担？"),
]

docs=rows("documents.jsonl")
assert len({q for _,_,q in cases})==15
assert {q for _,_,q in cases}.isdisjoint(r["question"] for r in rows("blind.jsonl"))
for i,(number,slots,question) in enumerate(cases):
    doc=docs[number-1]
    facts=re.findall(r"】[^：]+：([^。]+)。",doc["content"])
    assert len(facts)==4
    q=dict(id=f"H{number:02d}",doc=doc["documentId"],status=None,question=question,
           expected=[facts[int(k)-1] for k in slots])
    print(json.dumps(test((q,i%2==0)),ensure_ascii=False),flush=True)
