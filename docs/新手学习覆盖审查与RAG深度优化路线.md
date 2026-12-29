# 从零接手 ReRAG，怎样学到能独立优化

> 这是第 18 阶段动工前的审查快照。下文引用的旧问题已在本轮教程中订正，实操从[专题索引](rag-lab/README.md)进入。

审查基线为 `e15b716`，对应第十七阶段 `lab-v25`。本次检查了教学目录、课程资料、架构文档、关键代码、部署说明和评测归档，并在当前工作区复算了部分真实实验。没有重新请求模型、部署服务或进行新一轮压测。以下成绩来自已有存档。

## 先回答三个问题

| 目标 | 目前能学到什么 | 怎样判断自己真的会了 |
|---|---|---|
| 接手整个项目 | 有 Java 后端基础的人能沿主流程跑通问答、上架资料、读报告、做常见维护。零基础读者会遇到环境、术语和版本混淆 | 不看参考答案，能把一份陌生资料入库，让有权限的人答对、无权限的人拿不到，撤回后再次验证 |
| 掌握 RAG 核心技能 | 业务证据、混合检索、补查、引用核验和治理讲得扎实。向量与索引原理、会话和证据预算、实验设计还要串起来 | 给一条陌生错题，能区分资料缺失、召回失败、排序退步、证据被截掉、生成错误、校验误拒和评分错误 |
| 独立做深度优化 | 已有足够材料做第一次受控实验。还缺从选题、建基线到跨业务复验的连续作业 | 能提交一份可被别人复算的改动报告，写清收益、退步、时延、成本、局限和回退条件，必要时能说明为什么不该上线 |

建议把“吃透”定义为能迁移、能定位、能用实验做取舍。GraphRAG、多模态和模型训练面向不同问题，按业务需求选修。掌握每一种变体没有统一终点。

## 一、第一次打开仓库时，先分清五类资料

| 位置 | 它应该回答的问题 | 容易读错的地方 |
|---|---|---|
| [27 篇教学文档](learn/README.md) | 这套系统为什么这样设计，曾经怎样改进 | 按阶段写成，早期“当前状态”与现版本有差异 |
| `docs/knowledge/` 下的 14 章 | RAG 通用原理、四阶段参考项目和 Java 实现如何运作 | 这是参考教材，也是检索语料。教材中的 DeepRAG Engine、默认模型、CLI、Milvus 配置和示例成绩不能直接当作 ReRAG 的现状。课程原文未纳入 Git，新检出的仓库需另备授权副本 |
| [架构文档](architecture/)和[源码阅读约定](源码阅读与设计约定.md) | 上下文、边界和模块如何协作 | 设计允许多种实现，具体启用哪一种需要核对运行配置 |
| [验收档案](../evaluation/lab/README.md)与[本阶段报告](../evaluation/lab/GENERALIZATION.md) | 每次试验在哪个版本、哪些题上得到什么结果 | 相同题目反复用于改进后只能叫回归。版本比较、首次盲测、复测是三种不同证据 |
| [部署手册](../deploy/lab/README.md)、[管理前端说明](../rerag-admin/README.md)和源码 | 现在怎样构建、运行、排错 | 本地内存模式、小主机试点、隔离测试库各有不同入口、身份和数据 |

### 会直接卡住新手的地方

按影响从大到小列出。这里的路径和旧状态都保留在原文中，便于核对。

1. **入口依赖个人环境**。第 4 篇原来固定了个人磁盘路径，现统一从仓库根目录运行。首次体验可选第 20 篇或本文离线练习。
2. **版本混用**。原第 5 篇和学习目录沿用早期状态。本轮已区分当前试点与历史指标。
3. **指标口径**。第 7 篇已对齐 [QualityScoring](../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/QualityScoring.java)。现行试点采用 `/api/v1/quality/runs`，按首检与最终引用分别统计。
4. **参考课与本项目缺少逐项对照。** 例如课程讲 Milvus Dense/Sparse，本项目要先看[第 11 篇](learn/11-拆开看召回排序和生成.md)的 ES 检索实验和[第 17 篇](learn/17-从排队入库到多实例一致性.md)的 Milvus 回查规则。第 17 章面试题 Part B 引用 ext01–ext08，本地未找到对应独立扩展章。问答摘要可做索引，不能算完整实验课。缺少这些扩展也不妨碍先学主线。
5. **多轮会话和证据拼装没有形成连续实操。** [上下文设计](architecture/ReRAG-上下文管理设计.md)已有预算、去重、摘要等细节，教学部分较少带着读者从二次追问一路追到真正送给模型的片段。要分开看历史、当前证据和输出三种预算。

## 二、建议的新手学习顺序

不用按阶段从头顺读。每学一组先交出右栏的结果，再往下走。

| 顺序 | 先读什么 | 能够独立完成的练习 |
|---|---|---|
| 1. 看到证据 | 学习 01、20，教材 ch02 的 2.2–2.5 | 对同一问题指出原文、切片、首次候选、最终引文。解释“语义相关”和“有资格作为证据”的区别 |
| 2. 看懂一次请求 | 学习 02、03、04，教材 ch03–05 | 从 HTTP 请求画到拒答或回答。把权限、业务维度、有效期、版本和模型各自的责任标在图上 |
| 3. 先学测量 | 学习 08、10、24，再读 07 的术语 | 手算至少命中、全部证据齐全、MRR、错误拒答。自行写一道双文档题和一道越权题 |
| 4. 拆检索 | 学习 09、11、17，教材 ch07–08 | 复算第三节的两个实验。找出一次切片损失和一次重排损失，说明它们在生成之前已经发生 |
| 5. 拆回答 | 学习 12、13、15、16、25、27，教材 ch10–11、13–14 | 比较一次直答、一次追加检索和一次拒答。指出哪一步决定停止，为什么校验不能直接关闭 |
| 6. 补会话 | 学习 20、22，配合上下文设计和下方代码入口 | 让旧价格进入对话，再更新或撤销资料后追问。历史可以帮助理解指代，当前回答必须有本轮有权限的证据 |
| 7. 接手系统 | 学习 05、14、18、19、21–23、26 | 从管理端发起一次隔离实验，记录版本、权限、成本、缓存、降级和回滚条件。能向同事解释该次实验的适用范围 |
| 8. 迁移验证 | 第四、五节，再回看 06 和教材 ch16–17 | 在另一种业务资料上验证自己的策略，展示至少一条退步样本和取舍依据。最后再整理项目介绍 |

**如果连后端也刚入门**，先能读 HTTP 请求、JSON 数组和状态码，理解表、主键和索引，能在 Java 单元测试里打断点。用三段文本学会词频、向量、余弦相似度。例子是查询向量 (1,0)，候选 A=(1,1)、B=(0,2)，余弦分别约 0.707 和 0。A 在这个玩具例子里更近。如果 A 已过期，仍不能给用户引用。真实库的距离类型、归一化、过滤和近似检索还需要逐项确认。

### 一次问题该去哪里调试

- 文档变成什么了，先看 [parser.py](../rerag-parser/app/parser.py)、[chunker.py](../rerag-parser/app/chunker.py)，再对照 [ingest](../rerag-app/rerag-service/src/main/java/com/rerag/service/ingest/) 的发布逻辑。拿一条带表格的记录核对行号和字段。
- 谁发起的、是否走缓存，查 [AnswerService](../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/AnswerService.java)。多轮还要看 [ConversationService](../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/ConversationService.java)、[ContextManager](../rerag-app/rerag-service/src/main/java/com/rerag/service/context/ContextManager.java)、[ContextAssembler](../rerag-app/rerag-service/src/main/java/com/rerag/service/context/ContextAssembler.java)。重点核对保留的历史消息和改写后的问题。
- 什么证据被找到了，读 [ElasticsearchEvidenceIndex](../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/es/ElasticsearchEvidenceIndex.java) 的各路排名和 [TableContext](../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/es/TableContext.java)。把搜索排序实验与正式问答使用的拆问、追问区分开。
- 为什么没生成，沿 [ReasoningGraph](../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ReasoningGraph.java) 看 Retrieve、Analyze、Reflect、Generate、Verify 的输入和退出原因。模型看到的正文范围查 [PromptText.evidenceText](../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/prompt/PromptText.java)，核验查 [AnswerVerifier](../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/AnswerVerifier.java)。
- 谁判定错误，读 [QualityWorker](../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/QualityWorker.java) 的评测顺序，再看 [QualityScoring](../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/QualityScoring.java)、[SemanticJudge](../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/SemanticJudge.java) 和 [管理端明细](../rerag-admin/src/quality/ResultDetail.vue)。评分失败与线上生成失败要分开处理。

## 三、今天就能独立做的三个实验

下面的 PowerShell 命令从仓库根目录运行。使用已保存数据，无需 API Key。前两项用 PowerShell 即可，第三项中的 Python 只用于运行仓库自带的核对脚本，不涉及另一门语言的 RAG 实现课程。

### 实验 1　重排候选从 14 增到 30，是否更好

先猜两件事。扩大候选是否会让每道题都更好？命中一篇文档，能否回答一道要求两篇文档的问题？

读取[候选 14 的逐题排名](../evaluation/lab/reports/pilot-rank.jsonl)和[候选 30 的逐题排名](../evaluation/lab/reports/candidates30.jsonl)。两份记录各 60 道，8 道预期拒答没有 `rr`，应答题未命中时 `rr=0`。注意保留数字零。

```powershell
$root = 'evaluation/lab/reports'
function Read-RankedHits($file) {
    $rows = @(Get-Content -Encoding utf8 "$root/$file.jsonl" | ConvertFrom-Json)
    $positive = @($rows | Where-Object { $null -ne $_.ranked.rr })
    if ($positive.Count -ne 52) { throw "请核对 $file 的题集与字段" }
    $positive | Where-Object { $_.ranked.rr -gt 0 } | ForEach-Object { $_.id }
}
$before = @(Read-RankedHits 'pilot-rank')
$after = @(Read-RankedHits 'candidates30')
"前后命中数为 $($before.Count) 和 $($after.Count)"
Compare-Object -ReferenceObject $before -DifferenceObject $after
```

核对结果。`=>` 是本轮新增命中的 K01、K16、K23、M01。`<=` 是退步的 K09。40/52 变成 43/52，净多三题。全部必要证据齐全从 38/52 到 40/52，只多两题。归档检索 P95 从 516 到 563 毫秒，不能当作完整问答时间。

- **K09 的目标是 ch03。** 两轮词法都排第 2，融合都排第 3。14 候选重排后排第 5，30 候选重排后前五名已没有目标。先看新增候选如何挤占名额、重排用的文本有没有缺条件。现有档案定位到重排输出的变化，不能确定每条候选得分变化的原因。
- **M01 需要 ch00 和 ch05。** 第二轮只找到 ch05，排第 4。此题 Hit@5 为 1，RR@5 为 1/4，Recall@5 为 1/2，全部证据齐全为否。若答案只给出 Java 示例数量，就遗漏了课程验收目标。用这道题向同事解释四个指标。
- **延伸练习。** 从[五种分块记录](../evaluation/lab/reports/splits.json)逐题比较 `structured` 和 `semantic` 的 `cases[].match` 是否非空。正确对照为 31/52 到 33/52，新增 K15、K19、M03，丢失 K06。这个实验用词法排名测切法，不足以证明正式混合检索和生成也会变好。下次只换切法，固定同一批文档版本、查询和生成预算，再测完整问答。

### 实验 2　都是错题，为什么修法完全不同

```powershell
$dir = 'evaluation/lab/reports/s17'
foreach ($name in 'dev-v25','regression-v25','blind-v25') {
    $run = Get-Content -Raw -Encoding utf8 "$dir/$name.json" | ConvertFrom-Json
    $run.rows | Where-Object {
        -not $_.passed -or ($null -ne $_.judgment -and -not $_.judgment.passed)
    } | Select-Object example, firstRank, retrieved, reason,
        @{Name='actions';Expression={ $_.steps -join ' → ' }} | Format-List
}
```

对照 [X04](../evaluation/lab/reports/s17/dev-v25.json)、[H02](../evaluation/lab/reports/s17/regression-v25.json) 和 [J12](../evaluation/lab/reports/s17/blind-v25.json)。

| 观察到的事实 | 可以定位到哪一步 | 下一次要补的证据 |
|---|---|---|
| X04 首检排名 1，找到 2 个必需文档，检索 4 次，没进生成就返回 `NO_EVIDENCE` | 先排查检索之后、生成之前发生了什么 | 对照拆问和每轮保留的文档标识、权限过滤、冲突、证据充分性、停止原因。做单问 A、单问 B、合问 A+B 三组 |
| H02 和 J12 首检排名 1，都进入生成后返回 `VERIFICATION_FAILED` | 先看生成和校验的交界 | 记录脱敏的失败类别、被截断位置、引用编号是否有效、重试前后是否同因。用最小对照句检查确有误拒才改规则 |
| H02 复核版认可同一资料的两处原文，但本次没有最终引文 | 等价标注解决的是评分口径 | 先看有没有经过核验并发给用户的答案。无最终引文时，加标注无法让系统回答 |

当前脱敏文件没有被拒草稿和每轮详细判定，无法进一步确认具体哪个词或哪条条件导致失败。以上最后一列属于建议增加的诊断。已有题目现在都是回归样本，另留没参与调试的新题检验迁移。

### 实验 3　不接模型也能复核学习结果

```powershell
python -X utf8 -B scripts/check_knowledge.py --course --strict
python -X utf8 -B evaluation/lab/check-s17.py
python -X utf8 -B deploy/lab/soak-report.py evaluation/lab/reports/s17/soak.jsonl --resources evaluation/lab/reports/s17/resources.jsonl
```

1. 第一条需要本地教材。本次得到 14 篇课程文档、1,992 个课程切片，另有早期 7 篇合成资料、13 个切片。52 道应答题的标注原文缺失为 0。这只能证明标注能落到切片，不能证明线上能检索到。第十七阶段新加会议室资料以后，在线数量与此不同。
2. 第二条核对 12 份报告。按 `-v25` 找到开发集 59/60、旧题和新题复测各 23/24。开发集只评规则，另两组要求规则和语义同时通过。`blind.json` 是首次新题测量，18/24，6 题因备用模型接管不能独立评分。不可把后续复测的分数当成首次泛化成绩。
3. 第三条读[第十七阶段压测图](../evaluation/lab/reports/s17/soak.html)背后的数据。1,440 个计划位，1,352 次实发，1,348 次严格通过，88 位跳过。实发通过率约 99.70%，按计划位约 93.61%。实际命中缓存的 P95 约 77 毫秒，新时点 P95 约 13.67 秒，混合 P95 约 1.91 秒。分析尾延迟时要拆开看。这是 `lab-v23` 的 30 分钟试验，不能据此断言 `lab-v25` 的容量。

## 四、怎样把一次修错变成深度优化

### 先写一份实验单

**示例问题**　多文档合问时，资料已经进入首检，为什么最后仍然拒答？假设某个子问题的有效证据在后续步骤丢失。先看证据是否真的消失，再决定改哪一行。

| 需要事先写清的事 | 一种可执行的做法 |
|---|---|
| 样本 | 每个业务主题准备单问 A、单问 B、合问、同义改写、缺其中一项权限、过期或冲突等对照题。分别标注必要文档、版本、条件、可接受替代表达和拒答原因。相同事实的改写留在同一数据分组，避免泄漏 |
| 基线 | 记录代码版本、知识快照、模型与提示版本、入口、身份、时点、缓存和并发。固定配置先重复跑，确认自身波动。比较在线路径与评测路径时分别记录 |
| 上限试验 | 仅在隔离诊断环境把已确认有权限的正确原文交给同一个生成与校验流程，不给参考答案，结果单列。如果仍失败，先查上下文、生成和校验。若成功，再沿检索和证据选择回查 |
| 单项改动 | 先验证子问题与证据的对应关系。只有证实材料被挤掉后，才试每个子问题保留一条合格证据，再分配余量。第一次对比保持候选总量、生成预算和模型一致 |
| 效果和代价 | 每题同时记录首次命中、必需来源齐全率、最终引用、应答题误拒率、拒答题误答率、裁判不可用、模型调用、Token、P95/P99。错误引用、越权和过期证据单独复核。每项都写清分母 |
| 判断和回退 | 比较两版都通过、都失败、新增通过、原来通过现在失败的四组题。按业务组汇总，重要结论换独立资料再验证。必要时对配对差值按事实或文档分组重采样，报告不确定性。24 题中一题约占 4.17 个百分点。出现越权、关键事实错误或超出既定预算就停止放量并回退 |

**可复制的记录格式**

```text
我要改善的用户问题及失败分组
基线版本、数据版本、题集、模型、身份与缓存条件
假设，以及什么观察会推翻假设
本轮只改变什么，哪些条件保持不变
新增通过的题号、退步题号、反例与错误类别
应答、拒答、完整引用、延迟、消耗和降级的变化
未测到的风险、是否继续发布、回退触发条件
```

### 建议按顺序补的六个专题

| 优先级 | 现有内容和缺口 | 应补的实验与验收 |
|---|---|---|
| 先补 | 教材 ch02、ch07 和学习 11 讲了检索，缺少从分词、打分到真实排位的连续练习 | 用几段相似文本对照中文词、数字、错误码和同义问法，手算一次 BM25 与余弦，再比较 ES 词法、向量、融合、重排，解释各路独有和丢失的证据 |
| 先补 | 教材有 Embedding 和索引介绍，缺少同语料选型及迁移 | 在隔离索引比较两种向量模型。每种模型用同一批原文重新编码，查询侧与索引侧保持一致。用精确近邻对照近似检索，再对照人工相关性。分别测漏检、时延、内存、重建耗时和切换回退 |
| 先补 | 多轮历史、检索证据和输出约束分散在不同文档 | 固定检索结果，分别把关键句放在开头、中间、末尾和截断边界。逐组比较答对率、来源完整性及 Token。再做追问、摘要丢条件、旧知识撤回和角色变更的反例 |
| 先补 | 第 24–27 篇已经能运行评测，还缺独立标注、统计和迁移训练 | 两名标注者独立判断同一批样本，复核分歧。人工与裁判按类别交叉统计误放与误拒。用新业务、新时间段或新文档族留出验证，记录重复测量波动与上线回退标准 |
| 再补 | 第 18、19、26、27 篇有故障案例与压测，缺少一次从慢请求到容量决策的练习 | 分解排队、向量化、检索、重排、生成、重试耗时。固定到达率，对比不同命中率与并发下的有效吞吐、跳过、拒绝、P99 和每个合格答案成本；用受控流量验证退化告警 |
| 按业务选修 | 复杂版面、OCR、图片、多语言、图检索、结构化查询、领域微调多为局部介绍或尚无实操 | 按实际失败选一个方向。先做普通文本或规则基线，再看新方法是否解决同样数据上的错误。若训练检索模型，专门采集词面相似但证据错误的负例，按文档族切分训练和测试 |

## 五、结课标准

找一组现有教程没有用过的资料，例如三份不同生效期的设备维保条款、一个价格表、一个仅内部可见的维修指引。选择同名设备、不同型号和地区做干扰项。先写题和判定标准，留出一个独立型号给其他人命题。

最终交出四样东西。一张数据流图，一份逐题基线与失败分类，一次单项优化和反例对照，一份包含未解决问题与回退条件的上线建议。能解释哪项指标变好、为什么仍可能不该上线，并让另一个人在相同快照上复算，才说明具备独立优化这类 RAG 的能力。
