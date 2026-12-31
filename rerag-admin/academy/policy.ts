export const goals=['申请角色','申请步骤','审批结果','复测时长','复测次数']
export const clauses=[
  {goal:0,body:'政企经理提交', allowed:true, version:2},
  {goal:1,body:'大厅填单', allowed:true, version:1},
  {goal:1,body:'内部工单申请', allowed:false, version:2},
  {goal:3,body:'复测三十分钟', allowed:true, version:2},
  {goal:1,body:'登录门户填写申请表', allowed:true, version:2},
  {goal:0,body:'仅客户代表提交', allowed:true, version:2},
]
export function decide(targets:number[], selected:number[]) {
  const rows = clauses.map((r,i) => {
    const reason = !selected.includes(i) ? '未纳入' : !r.allowed ? '越权' : r.version!==2 ? '旧版本' :
      !targets.includes(r.goal) ? '关系不符' : '待核对'
    return {...r, reason}
  })
  const checks = targets.map(goal=>{
    const unique = new Set(rows.filter(r=>r.reason==='待核对' && r.goal===goal).map(r=>r.body))
    return {goal, message:unique.size===1 ? [...unique][0] : unique.size ? '条款冲突' : '缺少证据', ok:unique.size===1}
  })
  return {rows,checks,pass:checks.length>0 && checks.every(c=>c.ok)}
}
