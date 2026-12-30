# RAG 答错、拒答、慢、贵时，先查哪个节点

[返回学习目录](README.md) · [指标入门](07-RAG指标与优化方向.md) · [运行项目](../../deploy/local/README.md) · [调试实验室](http://127.0.0.1:18180/learn/#lab)

**先选一条失败请求，写清它应该依据哪一版材料、回答哪几件事。沿着这条请求，找到预期事实第一次消失、变形或被错误放行的位置。** 这一步决定应该改哪个节点。下表列的是诊断假设和可做的实验，不代表每一个问题都在当前版本发生过。

例如，营业厅坐席问“老用户在柜台办这个套餐，首月多少钱，次月多少钱？”需要至少核对客户资格、办理渠道、首月规则、次月规则。如果第二条价格只在原文里，先看解析。如果两条价格都进了生成请求，输出只提到首月，先看生成与核验。如果系统并不知道“这个套餐”指谁，先看多轮上下文。

## 一、先还原现场

1. 记录脱敏问题、期望回答或拒答、必须出现的事实、允许等价的来源和不能使用的反例。写出适用的地区、渠道、客户类型和日期。若连业务人员都没有权威依据，应先补资料或确认需要人工处理的边界。
2. 用同一身份、时点、文档版本、会话、模型及策略重放一次。记录 traceId，确认是否命中缓存、发生降级或走了业务专用路径。缓存命中可能完全绕过本次检索。
3. 先查 [TraceResponse](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/TraceResponse.java) 的 outcome、refusalReason、rounds、cached、degraded、citationCount、durationMillis。多轮再对照 rewrittenQuestion、contextTokens、contextDegraded。正式轨迹会隐藏证据正文等内部信息。不要因为某个字段没有展示，就断言该步骤没有执行。
4. 遇到越权、隐私泄漏、错误派单或无依据的业务承诺，先停用受影响的能力、回退版本或转人工，保留脱敏证据。后续所有实验都要包括不可见文档、已失效版本和应该拒答的对照题。

## 二、先看全链路，再看出错位置

~~~mermaid
flowchart TD
    S[业务原文与生效范围] --> P[解析 OCR 表格]
    P --> K[切块 元数据 向量化 发布索引]
    U[用户问题] --> C[身份 会话 改写 缓存与业务路由]
    C -->|通用推理路径| A[Analyze 范围判断]
    A -->|超范围| F[Finalize 统一给出终态]
    A --> B[Plan 拆题与检索条件]
    B --> R[Retrieve 召回 融合 精排]
    K --> R
    R --> E[Reflect 判断证据是否够用]
    E -->|有缺口且还可重试| B
    E -->|冲突或不可答| F
    E -->|证据足够| G[Generate 根据证据生成]
    G --> V[Verify 检查事实和引用]
    V --> F
    F --> O[响应 流式交付 记录用量]
    O --> Q[反馈 评测 对照 发布或回退]
~~~

七个正式节点见 [ReasoningGraph](../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ReasoningGraph.java)。图中还画了入库、请求处理与交付。它们在推理图外，也会影响结果。当前通用推理图最多两轮检索，首轮算在内。只有未被冲突或不可答阻断且确实存在缺口时，才有机会再次规划。业务精确查找、不同实验策略与缓存有各自的路径，先在 [AnswerService](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/AnswerService.java) 和 [ManagedPipeline](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/ManagedPipeline.java) 确认实际走了哪条。

## 三、按现象排查

### 1. 资料已经上传，为什么还是找不到

|观察到的现象|先检查什么|可以尝试的改动|用什么验证|
|---|---|---|---|
|上传显示受理，搜索不到|任务是否真正完成，目录与索引发布的版本是否相同|把接收、解析、建索引、发布拆开显示。对失败任务幂等重试|入库成功率、上传到可检索的耗时、缺失片段数|
|扫描件里的 1000M 变成 100M|对照原页、OCR 文本和落库片段，查首次变形的位置|只给低质量页做纠偏与重识别。关键编号、金额和单位做字段校验或人工复核|关键字段完全一致率、错误放行数、每页耗时|
|金额都正确，却把月租当成安装费|检查跨页表头、合并单元格、行名、列名和脚注|保留“行对象＋列含义＋值＋单位＋适用条件”，给续表补表头|逐行核对对象、字段、值、单位的组合|
|搜到优惠，漏掉“仅限新用户”|看正文与限制条款是否被切到两块|按标题和条款切分，尝试父子块或相邻块回填，保留章节标题|证据完整率、重复片段比例、输入 Token|
|多份内容近似，前五条都是同一段|查页眉、模板、重叠切块、复制文件和历史版本|去除模板噪声，按来源和内容去重，为不同子问题保留位置|前 K 条中不同有效事实数、重复率|
|改完政策还答旧价格|先查生效日、失效日、撤回状态、向量和答案缓存的版本|按时点与版本筛选，发布后同步失效缓存，保留有权限的历史查询|当前与历史时点成对测试，过期引用数|
|更换向量模型后效果骤降|核对文档与查询的模型版本、维度、预处理及重建进度|用新索引完整重算向量，影子比对通过后切换，保留旧索引可回退|固定题集的向量召回率、索引覆盖率、切换前后差异|

**从哪里打断点**　[解析与 OCR](../../rerag-parser/app/) → [IngestService](../../rerag-app/rerag-service/src/main/java/com/rerag/service/ingest/IngestService.java) → [ChunkStrategy.split](../../rerag-app/rerag-service/src/main/java/com/rerag/service/ingest/ChunkStrategy.java) → [索引读写](../../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/es/ElasticsearchEvidenceIndex.java)。项目提供 STRUCTURED、FIXED、RECURSIVE、PARENT、SEMANTIC 五种切分策略。先拿同一页分别切两种，肉眼确认每个片段独立阅读时还能否说清适用条件。

### 2. 用户的问题被理解错了

|现象|优先定位|建议实验与判断标准|
|---|---|---|
|“那次月呢”查到另一个套餐|会话读取、摘要压缩、问题改写|对照原话与改写结果，保留套餐和渠道，再加一题主动换套餐的反例，检查旧实体是否被错误继承|
|“投诉处理时限是多少”直接转人工|Analyze 的范围规则|当前有关键词匹配。区分公开流程咨询与要求处理具体投诉，按明确业务授权设置边界，分别统计误转和漏转|
|无法判断哪个省、哪种渠道，还给出确定价格|维度提取、澄清和适用性判断|缺失条件会改变答案时先反问，比较不同省份、线上与营业厅的交叉反例|
|“能否办理、多少钱、如何取消”只答了前两项|Plan 输出的子问题和各自过滤条件|把原问题拆成三项验收事实，检查是否全部进入规划。对齐后只补查缺项，记录子问题覆盖率和模型次数|
|口语“猫亮红灯”搜不到“LOS 告警”|术语映射、改写、查询扩展|保留原句，并行对照同义词或改写，保护型号和故障码。用相似但不同告警做误召回检查|
|查“师傅到哪了”却只给出制度规定|业务路由及数据来源|制度查文档，实时状态查经授权的工单系统。缺少数据时说明无法确认，禁止编造到场时间。检查路由准确率和错误承诺数|

**从哪里打断点**　[会话与改写](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/AnswerService.java) → [AnalyzeNode](../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/AnalyzeNode.java) → [PlanNode](../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/PlanNode.java) → [ExperimentPolicy](../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ExperimentPolicy.java)。记录改写前后哪些限定词发生变化。HyDE 的假设性文本只用于帮助搜索，不能当事实来源。

### 3. 搜到的内容不对，先分清哪一轮排序丢了证据

选定一个应该命中的片段，按文档 ID、版本和片段锚点追踪。若多段内容都能充分支撑同一事实，可把它们标成一组等价证据。仅仅出现同一个金额或相同关键词，不足以证明两段等价。

|观察到的现象|先优化哪个节点|一次只改一个因素|主要指标|
|---|---|---|---|
|索引有正确片段，关键词与向量均未命中|召回前过滤|检查授权空间、文档 ID、渠道、时点。用授权账号重现，排查误过滤。严禁绕开租户授权|允许集合内的召回率、越权命中数|
|编号、产品型号、端口代码搜不准|BM25 关键词召回|记录分词结果，测试代码精确字段、别名或标题权重|精确编号 Hit@K、相似编号误命中|
|换种说法就找不到|向量召回|先看 vectorAvailable，问句与文档向量是否同源，再比较术语改写、候选宽度或模型|同义改写题 Recall@K、向量不可用率|
|两路各自能搜到，合并后靠后|RRF 融合|保留两路排名，单独改 RRF 常数或按问题类型调权。检查是否被另一条重复材料挤掉|融合前后目标排名、完整证据覆盖率|
|融合前几名正确，精排后掉出前 K|重排模型、输入截断、候选上限|先看 rerankStatus，再固定候选比较开关精排。确认限制条件是否进入重排文本|前 K 保留率、首条相关结果排名、精排耗时|
|前 K 看起来都相关，只覆盖一个子问题|截断、去重与候选分配|为每个必要子问题保留证据，控制重复来源。对照较小与较大 K|所有必要事实均有依据的题目比例、上下文长度|
|单跳正确，跨系统查责任组时接错关系|图谱实体对齐、多跳路径、有效期|逐条核对设备、线路、站点和责任组关系的来源及有效期。补同名设备、已迁移设备反例|路径逐跳正确率、最终责任组正确率、错误派单数|

**三个容易调错的参数**

- 初始候选池决定“有谁能参加排序”。[ElasticsearchProperties](../../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/es/ElasticsearchProperties.java) 里默认 candidateLimit 为 50，numCandidates 为 100。两者分别影响检索候选和向量近邻搜索范围，实际以请求和运行配置为准。
- 精排窗口决定“有几条进入精排模型”。[实验环境模板](../../deploy/lab/application-lab.yaml.example) 配置 rerank-limit 为 30。正确片段若排在融合第 35 名，单独换精排模型无法把它捞回来。
- 最终 K 决定“本次检索最多带回几条”。[默认值](../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/RetrievalDefaults.java) 为 5。[StudyRun.search](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/StudyRun.java) 取规划请求上限与实验室 topK 的较小值。面板从 5 改到 10 时应核对实际 limit，若两次都为 5，就没有完成有效的 K 对照。

**排名怎么读**　假设某条证据的关键词名次为 2，向量名次为 8。普通 RRF 在常数 60 时给它的分数为 1/62 + 1/68，约 0.03084。未进入某一路则该路贡献为零。常数越大，头部名次间差异越小。这里的值用于比较同次候选的相对顺序，不能当成答案正确概率。动态加权策略还会进一步改变顺序。

**从哪里打断点**　[RetrieveNode](../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/RetrieveNode.java) → [ElasticsearchQueryBuilder](../../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/es/ElasticsearchQueryBuilder.java) → [ElasticsearchEvidenceIndex.compare 与 applyReranker](../../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/es/ElasticsearchEvidenceIndex.java) → [RrfFusion](../../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/es/RrfFusion.java)。按本次请求检查 lexical、dense、fused、ranked 四个列表。图检索另查 [GraphRetrieval](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/graph/GraphRetrieval.java)。

### 4. 引用不全、答错、没依据却敢答

|现象|先收集的证据|优先修改与验证|
|---|---|---|
|前五条里有正确片段，系统仍说不知道|各子问题的 verdict、候选 ID 与 eligible 的差集|检查适用条件、等价证据、冲突和充分性规则。对照可答题误拒率与不可答题误答率|
|第二轮几乎搜了同一批材料|两轮 query、过滤条件、目标缺口、新增证据|把缺口写成具体补查条件。无新增时停止，统计第二轮真正补齐缺口的比例|
|两份政策互相矛盾|有效期是否重叠、是否同一客户与渠道、哪个版本获授权|分清不同适用范围与真实冲突。真实冲突交给业务确认，统计错误消解和漏报|
|证据通过判定，生成时看不见关键条款|核对 eligible 和实际送入模型的证据编号、片段、截断位置|按子问题组织上下文，去除重复，优先保留例外和否定条件。测关键事实进入提示词的比例|
|有完整证据，模型答非所问或漏答|逐项对照用户子问、证据、生成文本|要求每个子问给结论和出处，缺失条件明确说明。固定证据后只更换提示词，比较事实覆盖率|
|引用的文件是真实的，但金额对应错套餐|逐句核对实体、字段、金额、单位、有效期和引用|要求关键事实就近引用，验证“对象＋属性＋值＋条件”。用互换价格、改变单位作为反例|
|模型回答正确却被拦截|定位失败的校验规则，核对数字格式、日期、单位、等价表述|只允许有明确依据的等价归一化，同时保留“月费改成年费”等必须拦截的反例|
|无依据却给肯定答案|检查可答性判定、模型擅自补全、校验漏检和缓存污染|构造无答案、缺必要条件和错误前提样本。对无支撑主张采取澄清、拒答或转人工|
|后端有正确引用，前端少了一条|比较原始最终响应、流式终帧、页面和历史会话|检查事件拼接、去重键、文档版本和页面渲染，比较四处事实与引用集合|

**从哪里打断点**　[ReflectNode](../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ReflectNode.java) 把子问判为 Sufficient、Gap、Unanswerable 或 Conflict。[AnswerEligibility](../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/AnswerEligibility.java) 检查能否进入生成。[GenerateNode](../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/GenerateNode.java) 只接收合格证据。继续查 [VerifyNode](../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/VerifyNode.java)、[AnswerVerifier](../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/AnswerVerifier.java) 和 [FinalizeNode](../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/FinalizeNode.java)。

### 5. 拒答时直接查原因码

|原因码|含义和下一步|
|---|---|
|OUT_OF_SCOPE|终态为 ESCALATED。检查范围规则与转人工策略，此路径可在检索前结束|
|NO_EVIDENCE|可能有候选但不适用、不可引用、子问不可答，或两轮后仍有缺口。逐步对比候选、合格证据和子问题|
|CONFLICT|检查冲突证据是否属于同一时点和维度，再判断是否真有矛盾|
|REFLECTION_UNAVAILABLE|反思评估无法提供可用结果，先检查评估器输出协议和降级记录|
|GENERATION_UNAVAILABLE|检查模型是否按约定返回可解析且长度合规的结果，另查调用错误或超时日志|
|GENERATION_REFUSED|生成模型明确拒绝，核对提供给它的证据与任务要求，确认拒绝是否合理|
|VERIFICATION_FAILED|已经有草稿，校验未通过。分辨草稿事实错误和校验规则误杀，补正反两类回归用例|

原因码定义见 [RefusalReason](../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/RefusalReason.java)。接口错误、连接中断、限流或进程退出可能没有推理终态。先看请求是否送达、是否有完整响应，再谈拒答原因。

### 6. 响应慢、成本高、并发不稳

|现象|测量位置|首选实验与风险|
|---|---|---|
|同一句话有时 1 秒，有时十几秒|按缓存、模型、问题类型、检索轮数、降级、冷启动分组看 P50 与 P95|先按最慢请求重建耗时分布，区分排队、外部调用和本地计算。避免用平均数掩盖长尾|
|页面很快显示“处理中”，正文迟迟不来|分别记录首事件、首次模型活动、首段可信正文和最终完成|看正文前哪些步骤串行，比较简单题走较短路径。保留证据校验，防止把草稿误当最终答案|
|检索慢|分别测查询向量化、关键词检索、向量检索、精排和网络|同一题固定其余参数，逐项测试候选宽度、精排窗口、查询扩展。独立操作可试有界并发，监控下游压力|
|多数时间花在多轮模型调用|按阶段列出规划、评估、生成、复核的调用和重试次数|简单任务减少重复调用，难题才扩大预算。对照质量、输入输出用量与 P95，短输出上限可能增加补写|
|上下文越长越贵，关键信息却丢失|看会话历史、检索证据、系统说明各占多少 Token|压缩旧历史，去重复片段，保留实体、期限、例外和出处。用多轮反例检查是否丢限定词|
|同一问题重复计费、重连后多了一条答案|按用户操作、HTTP 连接、会话轮次和模型尝试分别计数|核对请求幂等键、流断开与重放、取消传播、回执。缺失用量标未知，按每个成功且合规的任务核算总成本|
|并发升高，完成率下降|分开统计计划、实际发出、服务收到、HTTP 成功、业务合格|未发送先看施压端并发槽。已发送再查排队、429、连接池、上游配额、超时与重试。不要直接扩线程池|
|失败时请求越来越多|看失败分类、重试层级、退避时间、熔断和恢复|给整次请求设总时限与尝试上限，只重试可恢复错误。模拟超时，验证降级不放松授权与证据要求|
|高缓存命中，却出现串答案|核对身份和权限范围、时点、业务维度、版本、会话摘要与策略|先隔离错误缓存，再补键或失效机制。做跨账号、改权限、撤文、更新政策复测|

**源码入口**　[流式入口](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/LiveAnswerController.java) · [流式轮次](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/LiveTurn.java) · [模型调用](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/ModelControl.java) · [熔断](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/ModelCircuit.java) · [用量对账](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/UsageReconciliation.java) · [缓存](../../rerag-app/rerag-service/src/main/java/com/rerag/service/cache/)

### 7. 离线高分，真实用户却在点踩

|现象|先排除的偏差|下一步|
|---|---|---|
|命中率高，业务仍错|只找到一份材料就算命中，一题却需要两份|为每题标必须覆盖的事实组、可替代的出处与禁止出现的错误，统计全组覆盖|
|规则通过，语义裁判不通过|参考答案漏条件、业务词含义不同、裁判随机性|让两位复核者按同一事实清单独立判断，保留分歧。分别报告规则、裁判、人工结果|
|训练集越来越好，换场景就退步|同一政策改写题跨集合泄漏，测试集被用于调参|按文档族、地区、时间和业务拆分开发集与独立留出集，锁定后再评估|
|点踩增加，却不知道该改哪里|慢、页面问题、权限、资料错误和生成错误混在一起|关联 traceId、版本和脱敏事实，人工归因并去重。资料问题更新知识库，确认过的错例先加入回归集|
|总体分数升高，某类客户体验变差|平均值掩盖小群体，或样本构成变了|分业务、渠道、题型和风险统计。关键反例失败时停止放量，回退并保留对照数据|

**源码入口**　[反馈样本](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/FeedbackSamples.java) · [反馈灰度](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/FeedbackRollout.java) · [规则评分](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/QualityScoring.java) · [语义裁判](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/SemanticJudge.java) · [发布门禁](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/QualityGate.java)。点踩只能说明用户不满意。进入训练或评测之前，先确认授权、脱敏、正确依据与期望答案。

## 四、三个运营商练习

以下为合成练习，历史实测另列在下一节。

|业务|给学员的故障|第一处该查的地方|改完必须通过的反例|
|---|---|---|---|
|客服与营业厅|柜台用户拿到了手机端专享价格，引用有真实出处|先查渠道是否随会话正确继承。如果请求已有渠道，再查索引维度、过滤与证据适用性|同套餐分别问手机端和柜台，答案随渠道变化。未给渠道且存在差异时先澄清|
|宽带装维|用户问“光猫亮红灯，今天能来修吗”，回答承诺下午到场|拆成故障处理建议和实时预约两项。前者检查 LOS 规则召回，后者检查工单来源与授权|没有实时预约数据时仍能解释可确认的流程，不能承诺具体时间|
|网络运维协同|两个机房有同名设备，系统把故障转给另一组|检查设备的站点、唯一标识、线路映射、关系生效日和责任组证据，逐跳寻找首条错边|同名异地、历史迁移、缺失责任关系分别测试。缺一跳时不得推断责任组|

继续练习可用[第 30–36 阶段运营商实验](../field/README.md)。三类题分别练习适用范围、真实数据来源和跨文档关系。

## 五、从历史实测看，为什么要先定位

以下是仓库已有的实验结果，不等于当前本地部署或运营商生产指标。

|实验|实测与失败点|能支持的判断|
|---|---|---|
|[60 题优化](25-从七道错题优化召回与生成.md)|一版把模型对话从 196 次降到 160 次，输出 Token 却从 33,056 增至 33,358，P95 从 14.12 秒升到 17.06 秒|调用次数少无法单独证明用户等待时间缩短，需要拆开输出长度、重试与慢请求|
|[图谱同题实验](30-怎么判断图谱值不值得开.md)|固定精简生成，混合检索 B 组通过 54/60，图辅助 D 组 58/60。P95 从 2,376 升到 2,623 毫秒，Token 从 149,719 增到 162,036|每组是 30 道题重复两轮，图辅助含候选与关系提示。优先在多跳题分组复测净收益|
|[多跳高峰与引用](35-为什么请求没发出去和引用不齐.md)|历史有 54 个计划位置，40 次发出且通过，14 个因客户端忙没有发出。后续同代次对照中原策略完成率 77.8%，新策略两轮 100%|先区分漏发和服务错误，再分析单请求占用并发槽的时间。质量还需另测|
|[同阶段的 C01 和 C06](35-为什么请求没发出去和引用不齐.md)|C01 报价涉及参会人数、容量和费用。C06 有一版两份资料均在前五却未生成。v35 引用连续两轮 24/24，第二轮联合通过仍为 29/30|引用齐全、事实适用、语义判断是三个检查点。不要为了多过一道题而取消数字校验|
|[加强思考](../../evaluation/lab/reports/s40/README.md)|同日旧包 5/6 有引用，成功样本中位 10,074 毫秒。交付包复测 6/6，中位 7,917.5 毫秒|同题小样本、多变量变化、成功分母不同。可作为继续验证的线索，不能推广成所有任务的提速比例|

## 六、亲手做一次定位实验

本机已有 IDEA 后端时，双击 [start-idea.cmd](../../start-idea.cmd)，打开[学习中心实验室](http://127.0.0.1:18180/learn/#lab)。实验端点仅支持课程空间，跳过正式会话与答案缓存。会调用真实模型，请用课程材料，避免填入客户数据。业务案例使用前面的独立实训资料。

1. 问“HyDE 为什么要先生成一段假设性答案？”先读课程原文，把“假设文本用来帮助召回”和“最终事实应来自真实材料”列为两个要检查的点，记录可用的真实出处。
2. 建立基线。扩展 NONE、Top K 5、RRF 常数 60、向量和精排都开启。记录实际子问与查询、limit、向量状态、精排状态、目标片段的四个名次、合格证据和最终引用。
3. 只关精排，检查正确片段是上升、下降还是根本没进入精排窗口。恢复基线后，只关向量，再看原来依赖同义表达的片段能否命中。每种设置交错重复，保留失败结果。
4. 若关键词和向量均缺少目标片段，先查原文、切块和过滤。若正确片段在候选内但精排后消失，固定同一批候选单独测试重排。若证据已进入提示词，优先查生成和验证。
5. 最后换一组未参与调参的问题，加入明确不可答、同金额不同业务、相似型号、跨版本题。检查正确率、误拒率、错误放行率、P95 和用量。如果问题只在正式多轮路径上复现，要回到同一会话与正式策略验证。

**读实验报告的限制**　[StudyRun.rows](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/StudyRun.java) 只展示融合前十及额外入选的片段，预览最多 320 个字符。行里没有看到目标，不能断定初始召回一定没找到。空白的 ranked 也可能只是没进最终 K。rerankStatus 里 OK 表示成功运行，SKIPPED 表示本次关闭，DISABLED 表示没有可用精排器，EMPTY 表示候选为空，FALLBACK 表示回退到融合序。降级样本要单列。

### 每个失败案例留一张记录

~~~text
样本编号 / 脱敏问题 / 业务与授权范围 / 业务时点
预期终态 / 必要事实组 / 等价来源 / 明确禁止的答案
文档版本 / 检索与模型版本 / 是否缓存或降级 / 复现次数
目标证据的关键词、向量、融合、精排名次 / 实际 K
子问判定 / 合格证据 / 最终引用 / 拒答码 / 第一处偏离
只修改的一项 / 对照结果 / 新增失败 / 留出集结果
首段可信正文耗时 / 总耗时 / 模型调用次数 / Token 与回执缺失
保留、回退或继续观察的理由 / 负责人 / 可复测链接
~~~

计算时把分母写出来。假设 10 道可答题有 2 道误拒，另有 5 道不可答题被错误回答 1 道，误拒率是 2/10，错误放行率是 1/5。若某题要求两份不同事实，找回其中一份，命中记 1，事实召回率是 1/2，整题依据齐全记 0。分开记录后才能看出下一步究竟该提高召回、修正判断还是限制不可靠的生成。
