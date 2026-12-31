export const requirements = [
  { kind: 'rule', title: '营业厅查资费', ask: '两端开通的专线，每月怎么计费？', proof: '对应地区和时点的正式资费表' },
  { kind: 'order', title: '装维查进度', ask: '客户的新专线，明早九点会开通吗？', proof: '本单的预约和派工回执' },
  { kind: 'network', title: '网运查归属', ask: '专线经过哪个汇聚点，由谁维护？', proof: '端点到汇聚点、汇聚点到维护组的两条有效关系' },
] as const
export type Scenario = typeof requirements[number]['kind']
export type Stage = { name: string; note: string; stop?: boolean }

export function design(kind: Scenario, allowed: boolean, hasSource: boolean, conflict: boolean, generated: boolean) {
  const data = requirements.find(s => s.kind === kind)!
  const steps: Stage[] = []
  const add = (name: string, note: string, stop = false) => steps.push({name, note, stop})
  if (!allowed) {
    add('校验访问范围', '当前身份没有访问范围。停止，不查询也不展示原文。', true)
    return steps
  }
  add('校验访问范围', '在服务端确定身份、空间与业务时点。')
  if (kind === 'order') {
    add('业务接口', '按授权订单号查当前派工记录，不从规程推断上门承诺。')
  } else if (kind === 'network') {
    add('关系检索', '沿已登记的实体关系找两跳。')
    add('回查原文', '逐边核对来源和版本，拒绝拼接失效关系。')
  } else {
    add('混合检索', '精确词找专线名称，语义搜索补充口语表达。')
    add('候选筛选', '再次核对渠道、版本、时效，排除旧资费。')
  }
  if (!hasSource || conflict) {
    add('停止交付', hasSource ? '来源冲突，交业务方核实。' : '缺少' + data.proof + '。说明缺口，不能作出承诺。', true)
    return steps
  }
  add('必要证据', data.proof)
  if (generated && kind !== 'order') {
    add('生成说明', '只给生成器已授权条款，不让它新增费用或承诺。')
    add('逐句核验', '拆开核对每句话的主体、金额、单位与出处。')
  }
  add('交付', kind === 'order' ? '列出回执状态和查询时点。' : '附原文编号。折扣、工期等未覆盖字段不得补猜。')
  return steps
}
