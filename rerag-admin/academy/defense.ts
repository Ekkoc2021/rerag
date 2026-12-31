import { challenge } from './quiz.ts'
import type { Question } from './model'

export type Round = Pick<Question, 'id' | 'title' | 'answer' | 'follow' | 'reference'> & {
  exam: ReturnType<typeof challenge>
}
const topics = [
  [
    '用三分钟介绍项目、分工和一项可验证的贡献。',
    '如果合作方不给真实数据，怎样证明项目确实落地过？',
    '我负责问答后端这条线。先用专线客服、装维与网运手册演练授权检索，再用普通和流式双入口检查证据。现场展示一条请求、一个缺陷和一条回归测试。',
    '能证明的是隔离环境里的实现和试点验证。准备可重放的输入、提交差异和失败 trace。团队规模、正式客户量和线上收入需要另外的事实依据。',
    '以下哪项能直接证明实现？',
    '用提交和原始回执重跑一题',
    '用团队设计图证明客户数',
    '把做过的验证和预期收益分开。',
  ],
  [
    '客户问专线的初装费与月租，你会怎么设计验收？',
    '只有一个费用能找到时，要不要照常报总价？',
    '拆成两个独立事实，限定同一服务和适用版本，分别检查正文与引用。S2 的合成手册给了安装费 300 元、月租八百元。',
    '本项目要求全部子问得到支持，缺项要停。即使齐全也没有首月折算依据。若业务接受部分回答，先修改交付契约、界面和评测口径。',
    'S5 能否承诺审批通过？',
    '提交权限不能证明结果',
    '有经理提交就能通过',
    '审批结果需要独立证据。',
  ],
  [
    '宽带复测要采几次？客户质疑系统明明找到了三十分钟。',
    '模型若把“一次性赠送三十分钟”中的一次当作次数，哪里拦？',
    'F5 只给时长，次数缺少采样规则。核对 RequestedMeasure 的问题单位及证据单位，确认整题拒答。',
    '一次性说明方式。数量识别跳过这一用法，再把有次数与没有次数放在一起做对照。生成时还需按本句引用核对数值和周期。',
    '可以把每天最高 500 元说成每笔最高 500 元吗？',
    '必须检查额度周期',
    '金额相同就能放行',
    '数字、单位、周期都参与含义。',
  ],
  [
    '网运申请删除权限时，系统返回岗位和存储要求，为什么仍算错？',
    '再加三个候选就能解决吗？',
    'X48 的两段证据都真实，但第二问要求获取流程。角色描述不能证明申请路径。检查 IntentCoverage、RequestedRelation 和拒答后的空引用。',
    '先确认授权范围内有没有流程。没有就补权威资料。有而没召回才优化检索。已见 X 题只能算回归。',
    '本轮 X 组的合理结论是什么？',
    '两策略共 96 次同题复测',
    '96 道独立新题',
    '同题不同策略不能重复计算独立样本。',
  ],
  [
    '为什么最后一次 HTTP 很快，使用者仍等了 57 秒？',
    '把限流阈值调高一倍能证明性能提升吗？',
    'R285 原 clientMs 57154，末次 HTTP 92 ms，退避 57 秒。先看 429 和重试时间，再看检索和生成。',
    '同账号按 560 ms 间隔发送，退避请求 7 到 0，整批约 168 秒。不同时间和版本不能证明同负载容量变强。还需相同窗口、到达率和队列的对照。',
    '哪个指标包含重试睡眠？',
    'clientMs',
    '末次 ms',
    '排程时间另外计。',
  ],
  [
    '怎样在十分钟内为上线评审讲清楚方案？',
    '你会在哪些情况下建议停止发布？',
    '先说明客户风险，再画授权、手册、状态工具和校验路径。用 S1、N5 演示修复前后，再展示 300 题批处理耗时和配额。最后讲角色边界及回滚演练。',
    '发现越权、错误承诺、断流后重复提交或关键负例失守先暂停扩大范围。保留失败回执，用上个已验版本复测。没有恢复演练不能声称具备整机容灾。',
    '一台小主机可以证明什么？',
    '隔离环境能跑通并复现问题',
    '具备跨机房容灾',
    '部署规模必须据实表述。',
  ],
] as const

export const defenses: Round[] = topics.map(
  ([title, follow, answer, reference, task, correct, wrong, reason], i) => ({
    id: 'D' + (i + 1),
    title,
    follow,
    answer,
    reference,
    exam: { task, correct, choices: [correct, wrong], reason },
  }),
)

export function bank(questions: Question[]): Round[] {
  return questions.map((q) => ({ ...q, exam: challenge(q.group, q.id) }))
}

export function draw(input: Round[], size: number, random = Math.random) {
  function shuffle<T>(list: T[]) {
    const copy = list.slice()
    for (let i = copy.length - 1; i > 0; i--) {
      const j = Math.floor(random() * (i + 1))
      ;[copy[i], copy[j]] = [copy[j], copy[i]]
    }
    return copy
  }
  return shuffle(input)
    .slice(0, size)
    .map((q) => ({ ...q, exam: { ...q.exam, choices: shuffle(q.exam.choices) } }))
}

export function timeLeft(deadline: number, at: number) {
  return Math.max(0, Math.ceil((deadline - at) / 1000))
}
