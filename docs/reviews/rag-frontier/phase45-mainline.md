# 第 45 阶段后，普通问答实际用了哪些 RAG 能力

审查基线 `9e0b523`，面向 IDEA 本机 `lab` 配置。本文沿用[第 41 阶段清单](README.md)的 01–48 编号，每项按请求实际经过的位置重新判断。编号只用于定位。这里没有按功能数量计算完成率。

**结论**　普通聊天有独立的证据推理流程。第 42 至 45 阶段把另一条受控业务流程接入了同一个产品。用户打开运营商业务台可以用到这些能力，普通输入框没有自动路由过去。两边的文档、向量、权限上下文、输出结构和评测分母不同。

## 1. 从输入框反向跟踪

~~~mermaid
flowchart TD
    A[普通输入框] --> B{启用流式}
    B -->|否| C[POST answers]
    B -->|是| D[POST answers/stream]
    C --> E[AnswerService]
    D --> E
    E --> F{会话重放或缓存命中}
    F -->|是| G[已有结果]
    F -->|否| H[ManagedPipeline]
    H --> I{允许且命中特定设备关系}
    I -->|是| J[受限关系查证]
    I -->|否| K[ExperimentPolicy + ReasoningGraph]
    K --> L[ES 默认或显式选择图谱等后端]
    L --> M[评估与有界补查]
    M --> N[生成、校验或拒答]
    T[运营商业务台] --> U[POST telecom/search 或 compare]
    U --> V[OperatorIndex 检索合成手册]
    V --> W[FactBook 逐字段补证]
    W --> X[可选模型选证]
    X --> Y[提供单号时按权限查询业务库与调度]
    Z[质量任务] --> Q[ManagedPipeline.evaluate]
    Q --> K
~~~

图中 API 省略统一前缀 `/api/v1/`。依据如下。

- [工作台](../../../rerag-app/rerag-boot/src/main/resources/static/workspace.js) 的 `ask` 发送 `answers` 或 `answers/stream`，策略初值为 `RERAG + NONE + ELASTICSEARCH`。另一个按钮的 `search` 发送 `telecom/search`。普通 [AnswerRequest](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/AnswerRequest.java) 没有运营商场景、合成单号或排序模型选择字段。
- [普通控制器](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/AnswerController.java) 与 [流式控制器](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/LiveAnswerController.java) 都调用 [AnswerService](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/AnswerService.java)。先做授权，分单轮、多轮，可能命中幂等回放或缓存。`executeGraph` 在注入 [ManagedPipeline](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/ManagedPipeline.java) 的 lab 环境中走托管流程。其他未注入的环境回到基础推理图。代码可达不代表每次请求都执行。
- [运营商控制器](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/telecom/TelecomController.java) 的 `run` 直接调用专用编码器、自建索引、字段核验和可选的查单流程。和普通问答共享应用及访问控制，使用独立数据路径。`git diff --name-only fe346de..9e0b523 -- rerag-app` 也能确认这四阶段没有修改通用服务模块、AnswerService 或 ManagedPipeline。
- [质量任务](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/QualityWorker.java) 用 `ManagedPipeline.evaluate`，复用核心策略，但绕开正式用户会话、答案缓存和 SSE。[学习实验](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/StudyRun.java) 只允许 course 范围并可改 RRF 等参数。排查真实线上状况还要重放对应的 HTTP 入口。

## 2. 逐项归属

“主线”表示普通问答流程具备，表中列出触发条件。“可选”表示在相同 API 上通过策略、智能体或配置触发。“业务台”指独立运营商入口。“治理”指入库、发布、监控、反馈等配套能力。“实验”指只能从单独脚本或历史部署中复核。未见表示此次没有查到相应完整链路。

|编号与能力|实际范围|核实到的边界|
|---|---|---|
|01 解析与 OCR，02 五种切分，03 发布撤回|入库治理，结果供主线查询|[切分](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/ingest/ChunkStrategy.java)有结构化、固定、递归、父子、语义。OCR、表格上下文和锚点在入库侧处理。父子切分按子区间编码，不能当作后池化。|
|04 上下文增强，05 Late Chunking|业务台，主线仅有部分相关能力|[ES 查询](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/es/ElasticsearchQueryBuilder.java)用 [useHeadings](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/EvidenceQuery.java) 限制仅独占 course 范围才用标题字段加权。没看到主 ES 入库普遍生成背景或整页后池化。|
|06 RAPTOR|未见|有标题路径、会话摘要和图社群，没查到递归聚类、多级摘要索引及其查询。|
|07 混合检索，08 融合，09 模型精排|主线和可选|[ES 索引](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/es/ElasticsearchEvidenceIndex.java) 默认对照路径做 BM25、向量 kNN、RRF，在有配置且候选非空时尝试 HTTP 精排。向量失败可退到词法，精排无效可回到融合顺序。ADVANCED / ADAPTIVE 的 ES 分支另有规则动态加权。NAIVE 是纯向量对照。|
|10 MMR|业务台默认，另有实验|[OperatorIndex](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/telecom/OperatorIndex.java) 以 0.82 平衡相关性和冗余。普通流程里的去重和多列表交替取项不等同于 MMR。|
|11 学习型稀疏，12 ColBERT|未见|BM25、单段向量与 HTTP 精排不能证明使用了 SPLADE 或多向量晚交互。|
|13 会话与追问改写，14 分解补查|主线，按条件运行|有会话且启用时载入和改写。`Expansion.NONE` 仅表示不主动扩展检索词。普通问题仍可规划子问题。[推理图](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ReasoningGraph.java) 最多两轮，出现缺口且无明确阻断时才重查。|
|15 改写、HyDE、多查询，16 动态路由|可选|[ExperimentPolicy](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ExperimentPolicy.java) 的 AUTO 选扩展策略，ADAPTIVE 在直接、规划、Agent 间选路。有检索次数和时间预算，未见学习型质量、成本、排队联合调度。|
|17 Self-RAG，18 CRAG|可选，借鉴相关方法|前者做是否查找及相关性判断，后者用双路一致性、模型分级和改写纠错。没有对应的反思标记训练，也未见开放网络补查。|
|19 局部图，20 全局社群|可选主线|[管理端图谱](../../../rerag-admin/src/views/Graph.vue) 生成时实际调用 answers，传 GRAPH_LOCAL 或 GRAPH_GLOBAL。[图检索](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/graph/GraphRetrieval.java) 和[社群算法](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/graph/KnowledgeGraph.java)可在授权内选关系原文。默认 ES 也有适用部分设备问题的精确查证捷径，普通问题不会遍历全图。|
|21 DRIFT|未见|能单选局部和全局没有形成从全局报告发起一系列局部追查的机制。|
|22 Agentic|可选主线|按授权空间查询，依据观察执行 FINISH、HYDE 或 REWRITE。没有通用 SQL 或调度工具注册。检索预算上限 6 次、90 秒，不能当成端到端响应承诺。|
|23 规则、订单、统计|业务台另有真实读取，普通主线未见统一联查|[业务适配](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/telecom/WorkStatus.java) 对确认的工单查 PostgreSQL 和独立调度 API。管理统计是另一个接口。既有业务库同步、会议操作和工单导入不等于在聊天时实时查单。|
|24 图像连线与区域引用|实验|[拓扑实验](../../../evaluation/field/topology.py)和 OCR 都能学习，未见主线按图区域检索、线路推理及引用的完整交付。|
|25 可答性，26 引用和数值核验|主线|[可生成条件](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/AnswerEligibility.java)查子问题充分性、冲突和范围。[生成器](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/LlmAnswerGenerator.java)有特定失败重试。[核验器](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/AnswerVerifier.java)逐句对照引用、数量、单位、日期和标识符等。|
|27 每条主张的语义支撑|主线部分，业务台强化|[加强思考](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/StreamingChat.java) 对匹配指定格式的课程问题可做整稿 YES/NO 审核。业务台做字段和原句核对。二者都不能证明任意业务自由文本逐条有依据且无遗漏。|
|28 压缩与位置，29 学习型证据集合选择|实验或未见|有上下文和位置消融，主线会话压缩与本次证据压缩用途不同。逐段学习打分未解决整套证据如何互补。|
|30 校验后流式|主线，须开 live|[LiveTurn.release](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/LiveTurn.java) 允许先发阶段事件，确认成品和引用后再分片发送正文。模型首 token 与用户首段可信正文是两个时间点。|
|31 调试实验室，32 规则与语义评测|治理及独立入口|[实验接口](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/LabExperiments.java)、[语义裁判](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/SemanticJudge.java)、[质量门禁](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/QualityGate.java)与[巡检](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/QualityMonitor.java)有执行路径。离线裁判不会自动核实每次线上回答。|
|33 反馈、审核与灰度|主线采集，治理及显式选路|[反馈快照](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/FeedbackSnapshot.java)关联问答。[灰度](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/FeedbackRollout.java)要显式选择反馈通道，具有单独的发布条件。|
|34 困难负例与排序|业务台可选，训练离线|[训练脚本](../../../evaluation/telecom42/train.py) 读取合成训练题。Java [排序模型](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/telecom/PairwiseRanker.java)读绑定版本的权重，业务台可选 HARD 或 RANDOM。主 ES 没有调用这套排序器。|
|35 从审核样本自动训练上线，36 自动寻优|未见端到端实现|[样本导出](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/FeedbackSamples.java)有 SFT、DPO、向量、排序和回归格式。策略灰度与业务台训练各自可运行，未见用户打分触发训练、模型注册、验收和主线换模全流程。|
|37 共享缓存，38 降级和用量|主线，受配置和模式控制|[共享缓存](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/SharedAnswerCache.java)使用 Redis 和知识代次。[模型控制](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/ModelControl.java)及流式记录有调用预算、回退或用量记录。备用模型和供应商切换需配置，历史演练不能证明当前已启用。|
|39 容量与量化，40 联合调度，41 KV 复用|实验、部分能力或未见|[容量试验](../../../evaluation/field/capacity.py) 的 pgvector 结果不能直接套到 ES。有预算控制和负载演练，没看到联合优化器或由本工程控制推理引擎 KV 复用。|
|42 多实例容灾|独立部署演练|[历史实测](../../../evaluation/lab/reports/s40/README.md)和[桌面配置](../../../scripts/local/config.mjs)分开看。本地默认是单 Java 进程，不能按双实例估算容量。|
|43 身份与检索范围，44 来源可信，45 一致性|主线及入库治理，部分待补|身份、范围、版本、时点过滤及提示隔离已存在。来源污染测试、发布撤回与图投影之间的空窗仍需专项验收。|
|46 泛化，47 重复采样，48 真实业务结果|评测、实验，缺现网验收|保留历史集、未见页题和多批运行，有研究价值。缺独立业务人员标注和现网客户结果，无法推断首次解决率、减少转人工或实际收益。|

## 3. 业务台六种排序到底比了什么

[运行配置](../../../deploy/telecom/README.md)中共 18 页合成手册，每页 3 条。用户先选业务线，再在该场景 18 个片段内选前三。`RAW` 使用片段向量和原文词项覆盖。`CONTEXT` 同时改变编码和词项输入。`LATE` 让原页标题及各段共同参与注意力，按区间池化，词项输入仍有增强背景。[编码器](../../../deploy/telecom/encoder.py)上限 512 token。`MMR` 在 LATE 上去冗余。`HARD` 与 `RANDOM` 都用后池化向量和训练权重，未再叠加 MMR。六路是并排方案，不能将提升逐级相加。业务台的词项覆盖也不是 ES 的 BM25。

下表由同一手册和编码版本的[历史题记录](../../../evaluation/telecom42/s43-regression.jsonl)与[冻结题记录](../../../evaluation/telecom42/s43-frozen.jsonl)重新按题号核对。统计每道题全部标注来源是否被各自的前三条包含。两组分别报告，合并行只用于诊断。场景行和事实数量行分别拆解同一批 48 题。

|分组|题数|RAW|CONTEXT|LATE|MMR|RANDOM|HARD|
|---|---:|---:|---:|---:|---:|---:|---:|
|历史回归|24|16|19|21|21|21|21|
|新页冻结题，现已揭晓|24|16|24|23|23|24|24|
|合并诊断|48|32|43|44|44|45|45|
|营业厅|16|9|13|14|15|14|14|
|宽带装维|16|13|15|16|15|16|16|
|网络运维|16|10|15|14|14|15|15|
|只需一条来源|36|30|33|35|35|35|35|
|需两条来源|12|2|10|9|9|10|10|

MMR 对比 LATE 救回 T102 又丢了 T108。HARD 相比 MMR 多过 T108、N120，又丢了 T102。在这组题上，RANDOM 和 HARD 的总分相同，单凭分数不能证明困难负例带来增量。12 道双来源题也不能代表多跳推理难度。

|MMR 失分题|缺失依据|从记录可以判断的部分|应验证的动作|
|---|---|---|---|
|T107 梧桐副卡保号谁办、多少钱|D2-3 主号在家庭专区申请|六个方案各自的前三条都没它，单纯拼接六个前三无效|单独检索办理主体，先约束副卡，再找申请方式|
|T119 青石主路由报谁、多久销障|F1-2 通知骨干网班|六个前三都没有，MMR 还保留了备用路条款|约束主路，分开检索班组和销障条件|
|T108 枫桥穿线不通先做什么|E1-1 先拍摄堵点|LATE 已命中，MMR 后丢失|给唯一能回答“首查动作”的原句保留名额，再对剩余项去重|
|N120 竹溪核心链路谁接手、稳定多久关单|J1-3 观察四十五分钟无异常|CONTEXT、RANDOM、HARD 均找到，MMR 只保留了正确班组|禁止边缘链路替代核心链路，检查第二项是否真的覆盖|

**如何理解 48/48。** [FactBook](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/telecom/FactBook.java) 依据产品、适用范围和别名字典确定页与必答字段，能从该页按字段位置补回缺少的出处。[第 44 阶段结果](../../../evaluation/telecom42/s44-proof.jsonl)正好在上述四题发生补查。补查后 48/48 衡量的是最终出处集合。前三完整仍为 44/48。这里没有测普通聊天的回答正确率。

[首轮 T103](../../../evaluation/telecom42/s44-first.jsonl) 明明已有两条原文，却因没有识别“花多少”漏掉月费，仍通过了校验。它说明验证字段之前还要独立考查“有没有把问题拆全”。模型原句复述两轮分别通过 2/3、0/3，改成[按编号选择](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/telecom/ClaimReview.java)后 3/3。管理端默认关闭额外复核，三题不足以证明稳定。

[跨源检查](../../../evaluation/telecom42/s45-service.jsonl) 23 条包含权限、无结果、撤单、统计和状态变化等多种断言。F101 的调度版本从 3 到 5，排队、预约再恢复，手册仍引用 H1-1。F104 超时后约 1.23 秒转人工。这验证独立模拟台账可变和失败兜底，不能换算为 23 道生产问答全对。

## 4. 最有价值的后续建设

### 优先一　给主线建立能分清故障环节的基线

把一份授权、版本固定的测试文档按普通入库流程写入独立测试空间。先用相同资料在正式 `answers` 和 `answers/stream` 回放，分别记录冷启动、缓存、策略、规划子题、检索前后排名、补查、生成使用、最终引用和拒答原因。不要把业务台公开手册绕过权限挂到主索引。

- 用相同生成器比较正常检索、给足经授权的标注证据、刻意移除必要证据。前两组的差距反映候选与选证的损失，给足仍错要查生成和校验，移除后仍答要查泄漏或无据作答。参考 [Sufficient Context](https://research.google/pubs/sufficient-context-a-new-lens-on-retrieval-augmented-generation-systems-2/)、[Evidence-Ladder 审计](https://arxiv.org/abs/2612.35738) 与 [RAGChecker](https://arxiv.org/abs/2408.08067)。
- 对照必须使用独立请求 ID。当前会话的 `AnswerService.requestHash` 在策略侧取 `ManagedPipeline.agentRef()`，包含绑定和流式模式，普通覆盖头里的策略、扩展和后端没有全部进入该指纹。缓存的 `variant()` 则含这些选项。复用相同会话、请求号和问题切换策略，按代码存在先回放旧结果的风险。建议给这个边界补 HTTP 回归，再确定冲突还是沿用旧结果。此项是静态审查发现，未在线复现。
- 优先复测[历史 F04 与 G05](../../../evaluation/telecom/README.md)。F04 要分开评价“拒答是否正确”和“拒答原因是否准确”。G05 要测发布、图投影完成、撤回三个时点。图过期时对当前授权的文本证据回退或要求稍后重试，旧版关系不得混入新答复。

### 优先二　把主线的“充分”细化到每个必答事实

已有子问题与 Gap 机制，可以扩展 [RetrieveNode](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/RetrieveNode.java)、[ExperimentPolicy](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ExperimentPolicy.java) 和 [VerifyNode](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/VerifyNode.java)。让每个问题保留对象、渠道、地区、版本和要回答的各项。允许同义证据绑定同一项。先保留各项唯一有效证据，再对剩余名额去重，缺哪一项只补那一项。不要将演示手册固定页号作为生产知识结构。可对照[互补证据研究](https://arxiv.org/abs/2610.15285)的思路，先做可解释的集合覆盖基线。

生成后将每条结论绑定到获准的原文跨度。保留金额、时长、引用、主客体与否定词的规则核验。对规则无法判定的高风险结论再做独立语义复核，拒答原因和已支持的部分分别记录。新增近似反例，例如“连续稳定 30 分钟才销障”与“将在 30 分钟内恢复”。两句话数值相同，承诺完全不同。

### 优先三　把增强索引做成可灰度、可回退的 ES 方案

把原文、来源锚点和仅供检索的背景字段分开。背景来自同权限、同版本内容，撤回、重建和缓存代次同步更新。做分组对照，依次测原 ES、仅标题和结构、增加检索背景、独立的向量后池化索引，最后再测事实覆盖选择或 MMR。不能把当前专用 ONNX 向量和主线向量混放在同一相似度空间。

[Contextual Retrieval](https://www.anthropic.com/research/contextual-retrieval)同时讨论词法与向量侧的上下文增强。[Late Chunking](https://arxiv.org/abs/2409.04701)在编码之后按区间池化，需要拿到 token 隐状态。只有整段向量的接口无法直接实现它。本项目应先测成本低的标题、表头与范围继承，再决定要不要维护第二套推理服务。

### 优先四　普通对话按授权查单，隔离易变结果

业务台先保留。将手册、工单、调度拆成只读适配器，通过受控意图接入正式问答，禁止模型提交任意 SQL、目标 URL 或账号。普通输入框要能分辨“规定多久回电”和“我的单是否已经预约”。需要当前状态的请求必须在共享答案缓存命中前分流。命中历史对话时明确标注查询时间，状态须重新授权获取，不能把旧答复当实时状态。保留取消优先、二次读库、查不到时不泄露、超时人工核对。参考 [EnterpriseRAG-Bench](https://arxiv.org/abs/2605.05253) 的多来源任务设计。

### 并行监测与暂缓项

- 监测按条线拆分的必要事实全齐率、无证据放行率、错误拒答率、引用支持率、可信正文首段 P95、完成 P95、合格任务成本和模型用量缺口。建议硬约束为权限越界、撤回资料泄露和错误业务承诺在验收样本中均为零。其余门槛用当前主线基线和业务可接受风险共同确定。拒答率单独下降不能作为放量条件。
- 为每条线另留未揭晓的资料族、地区、时间和问题，保留相似产品、问法变化、证据冲突及不可答。已有 48 题只能回归。审过的负例先做数据去重和分组隔离，再比较同一 ES 基线上通用精排、困难负例和随机负例的增益。对成绩相同的方案优先选成本低且易维护者。
- 长篇专题总结失败再试 RAPTOR。跨社群追查确有缺口再试 [DRIFT](https://microsoft.github.io/graphrag/query/drift_search/)。设备编码或同义词问题集中再测学习型稀疏和多向量检索。拓扑图接线本身决定答案时再做页图检索与区域取证。没有明确失败集时暂不优先增加这些系统。

## 5. 可复算的审查范围

本次核对源码、配置生成脚本和历史归档，未重新部署、未发送模型请求、未改业务代码。下面是已经复跑的仓库命令。前两条退出码为 1，表明各自历史门禁保留阻断。其余为 0。门禁针对各自版本和题集，不能据此推断当前主线必然失败或已经通过。

~~~powershell
python.exe -B -X utf8 evaluation/telecom/verify.py --gate
python.exe -B -X utf8 evaluation/field/audit.py --gate
python.exe -B -X utf8 evaluation/lab/reports/s40/verify.py
python.exe -B -X utf8 evaluation/telecom42/audit.py
python.exe -B -X utf8 evaluation/telecom42/gate43.py --gate
python.exe -B -X utf8 evaluation/telecom42/audit44.py
python.exe -B -X utf8 evaluation/telecom42/audit45.py
~~~

[早期运营商回归](../../../evaluation/telecom/README.md)正式组 29/30、对照 24/24、变更组 8/9。[第 36 阶段](../../field/36.md)的预选方案 21/24，低于 23/24。第 43 阶段新题门槛通过只支持扩大试验。新旧门禁不能互相替代。

以下为本次对照表的最小复算脚本，在仓库根目录用 Python 3 执行，无需模型和服务。

~~~python
from pathlib import Path
import json

root = Path("evaluation/telecom42")
def read(name):
    lines = (root / (name + ".jsonl")).read_text("utf8").splitlines()
    return [json.loads(line) for line in lines]

old, new = read("s43-regression"), read("s43-frozen")
rows = old + new
assert len(old) == len(new) == 24
assert len({r["key"] for r in rows}) == 48
assert len({(r["version"],r["model"]) for r in rows}) == 1
arms = ["RAW", "CONTEXT", "LATE", "MMR", "RANDOM", "HARD"]
def full(r, arm):
    return set(r["gold"]) <= set(r["ranking"][arm])

groups = {"old": old, "new": new, "all": rows}
for scene in ("SHOP","FIELD","NETWORK"):
    groups[scene] = [r for r in rows if r["scene"] == scene]
for n in (1, 2):
    groups[str(n)] = [r for r in rows if len(r["gold"]) == n]
for label, data in groups.items():
    print(label, len(data), *(sum(full(r,a) for r in data) for a in arms))
missing = set()
for row in rows:
    if full(row,"MMR"):
        continue
    missing.add(row["key"])
    union = {x for a in arms for x in row["ranking"][a]}
    print(row["key"], "absent in all six top 3", sorted(set(row["gold"]) - union))
assert missing == {r["key"] for r in read("s44-proof") if r.get("supplement")}
~~~
