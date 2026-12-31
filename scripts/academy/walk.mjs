// Resolve only curated, unique statements. A renamed or duplicated branch breaks the course test.
const steps = [
  ['普通入口','api/AnswerController','answerService.answer(userId, request)','哪个字段确定请求人？','先查已认证的 userId。请求里的企业名称不能自己授予读权限。'],
  ['流式入口','api/LiveAnswerController','AnswerResponse response = service.answer(actor, body)','两个通道会独立检索吗？','两个入口都进入 AnswerService。流式单轮先查缓存，未命中才占执行名额。多轮可能调用模型改写，要提前拿名额。首个状态事件和首段答案分别计时。'],
  ['权限','api/AnswerService','userGrantResolver.resolve(identity)','用户指定库名就能看到所有库吗？','观察 grantedSpaces。授权范围由身份解析，后续限定到 course 也要有相应权限。'],
  ['路由','api/ManagedPipeline','var trial=manual(choice,request,model','哪种情况不会进入专线手册？','查看 choice、backend、expansion 和文章组件是否启用。Optional.empty 表示要继续判断路线，不等于已有拒答。'],
  ['实时边界','api/ManagedPipeline','if (liveBusiness(request.question())) {','关闭派单工具后，模型能猜工单状态吗？','手册分支没有结果时，状态请求在此停止。工具可用时才在 deliver 中复核身份，离线评测会阻止此类请求。'],
  ['主题','telecom/ArticleResolver','var matched = index.articles(query,subject)','为什么查两次？','首查找到授权主题，次查只取同主题的条款。比较 initial、matched 和白名单版本。'],
  ['理解','telecom/ArticleResolver','var plan=interpreter.resolve','S2 的两个费用如何保留下来？','口语子问需要逐句覆盖。核对 plan.state 和 fields。字段明确的 F1 可能跳过此处。'],
  ['排序','telecom/ArticleResolver','var top = selector.select','候选里有答案就算排在第一吗？','比较 pool 和 top.hits() 的首项。只记录实际选中的顺序，后续补齐不改变首次名次。'],
  ['生成','api/ManagedPipeline','var audit = new ManualReview','生成出文字后还可能失败吗？','检查 facts、SPAN_CHECK 和 CLAIM_AUDIT。缺少原文或说明不受支持都可能拦截。'],
  ['流式交付','api/LiveAnswerController','turn.release(response, frames','何时才交付正文？','观察 pipeline.deliver 的结果，再比较 delta 拼接与 final。答复可能是无正文的拒答。有资格续传的会话会先写入短期快照。'],
]
export function walk(read) {
  return steps.map(([label,name,needle,ask,note])=>{
    const file='rerag-app/rerag-boot/src/main/java/com/rerag/boot/'+name+'.java'
    const source=read(file).split('\n')
    const match=source.flatMap((line,i)=>line.includes(needle)?[i]:[])
    if(match.length!==1) throw Error('Recheck source anchor '+file+' '+needle)
    const at=match[0]+1, from=Math.max(1,at-4)
    return {label,file,at,from,ask,note,lines:source.slice(from-1,at+5)}
  })
}
