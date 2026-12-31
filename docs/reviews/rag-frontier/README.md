# ReRAG 与前沿 RAG 优化的差距

> **第 50 阶段更新**　[第 45 阶段主链路审查](phase45-mainline.md)记录了改造前的调用边界。默认 ES 与 RERAG 的授权课程问答现已接入候选窗口重排、登记条款抽取与缺项补查，普通和流式回答都能核对工单。反馈排序已支持训练、影子对照、受控预览和灰度门槛，本轮保持原排序。见[学习目录](../../learn/README.md)和[实测证据](../../../evaluation/mainline/README.md)。本文下方的历史计数不随本次试验改写。

> **历史基线**　下方 48 项记录第 41 阶段结束时的状态。第 42 至 45 阶段已在受控运营商业务台接入增强检索、后池化、MMR、训练排序、字段核验和 SQL 与调度联查。参见[学习目录](../../learn/README.md)与[归档](../../../evaluation/telecom42/README.md)。旧版通用问答和历史盲测门禁仍按各自口径解读。

[按技术、场景和状态筛选 48 项](index.html) · [按故障定位节点](../../learn/RAG问题定位与优化手册.md) · [早期教程与面试题审查](../rag-2026/README.md)

**结论**　已有一条完整的文本问答链，适合学习检索、证据判定、拒答、评测和服务治理。最值得继续的工作，是用新的业务数据证明复杂问题能找齐所有依据，并把确有收益的实验迁入 Java。当前证据不足以承诺覆盖所有优化方案、跨机房容灾或运营商现网成效。

2026-12-30 审查，仓库基线 `c47e6fe` 及本地开发配置。对照范围包括 Java、解析服务、实验代码、归档与文档。下文的“已接入”指在应用、管理平台或明确标出的教学工具中可找到执行路径。有些功能需要指定模式或配置。当前开发使用单实例和 ES，[小主机设置](../../../deploy/local/README.md)与历史 HA 配置分开看。本次没有重新部署或发起模型请求。

## 判断口径

项目里可以**学习一种技术**、可以**执行一项实验**、已经**接入业务问答**和**在真实业务验收通过**，是四个不同问题。下面每项只按所写范围记一次。

- **已接入**　有对应功能入口和执行路径。未必默认开启，也不自动满足生产指标。
- **部分实现**　已经做了其中一部分，或有工程化近似，表中写明证据边界。
- **独立实验**　有可复核的旁路代码和数据，尚未发现所述技术完整进入在线业务流程。
- **未见接入**　这次审查没有找到足够的运行或验收证据。相邻源码用于解释边界，不能当成该技术的实现证明。

选取八个维度，每组抽六项作决策清单。分组和粒度是本次审查的选择，行业没有统一“全部优化方案”的分母。各项价值不同，不将数量换算成项目完成百分比。外部链接是对照方法，研究预印本只提供备选假设，产品文档不证明本项目或当前版本已启用对应功能。

## 先看最能影响决策的实测

|证据|本次核对|能说明什么|
|---|---|---|
|[运营商回归](../../../evaluation/telecom/README.md) · [原因分析](../../telecom/02-架构配置上线与排障.md)|历史候选包正式题 29/30，对照 24/24，变更场景 8/9。严格门禁 HOLD。|F04 都拒答但原因不同。G05 在资料已发布、图未刷新期间误拒，建图后恢复。两类失败要分别验收。|
|[第 36 阶段留出](../../field/36.md)|6 页合成资料、18 段、24 道可答题。裸融合 15/24，标题融合 21/24，标题融合加 MMR 仍 21/24，预设门槛 23/24。|调参前要做消融。标题融合相对裸融合多找齐 6 题，本组未观察到 MMR 额外增加全齐题数。18 段旁路实验只能解释该语料。|
|[探索记录](../../../evaluation/field/reports/explore36.jsonl) · [轻量训练](../../field/33.md)|困难负例查询头在揭晓后追加对照中达到 24/24。|可列为下一轮冻结候选。当前 24 题只能继续做回归，不再承担新方法的独立盲测。|
|[第 37 阶段反馈](../../../evaluation/feedback37/README.md)|归档含 8 行 SFT、2 行 DPO、5 行向量样本、10 行排序样本。策略对照 5/8 与 8/8。|几种格式会复用同一批样本。8 题结果不代表训练收益，也不能外推到其他业务。|
|[第 40 阶段一小时](../../../evaluation/lab/reports/s40/README.md)|计划均速 0.8 请求/秒，峰值在途 13。2,880 次有引用，2,879 次通过词项检查。总体完成 P95 为 3.246 秒，DEEP 仅 40 次，P95 为 18.519 秒。|混合流量中 FAST 占 2,820 次。分别看模式和首段可信正文，不能从整体 P95 推算深度模式或生产峰值承载力。|

## 下一轮实验怎么排

1. **把失败定位到必要事实。** 用 T102 验证“办理方式”不会被“主号”字样替代。用 T107 验证申请人与费用都出现。用 T119 验证主路对应的责任班与时限都齐全，备用路证据不混入。给每项标实体、动作、值、约束和可替代原句。查明缺项在哪一步消失，再决定补查、重排还是校验。[逐题记录](../../field/36.md)与 [RAGChecker](https://arxiv.org/abs/2408.08067) 可对读。
2. **在同一套 Java 请求路径做对照。** 先固定可见文档、索引代次、模型、提示、缓存、重试和计时边界。比较当前基线、仅标题增强、标题加按事实分配名额，再单独比较困难负例查询头。MMR 作为单独开关。按字段完整率、误答、误拒、P95 和每个合格任务用量选择，避免多项同时变化后无法归因。[检索表示实验](../../field/30.md)与 [RAG-Stack](https://arxiv.org/abs/2608.03487) 可作参考。
3. **用新资料校验泛化。** 三条运营商场景分别隔离文档族、时间和区域。保留无答案、冲突、过期、条件缺失、同名实体和授权差异的样本。先冻结门槛、标注和候选，再揭晓保留集。把业务决定与拒答原因分别判分，保留人审分歧。可参考 [EnterpriseRAG-Bench](https://arxiv.org/abs/2605.05253) 的多源任务类型与 [EnterpriseRAG](https://arxiv.org/abs/2608.11584) 的噪声、缺口和冲突设计。
4. **按业务需要补能力。** 客服优先测适用性和逐事实引用。宽带装维优先验证授权订单状态和不可用时的转人工。网络运维优先解决图文更新一致性与主备链路混淆。只有图中关键事实无法靠文本和结构化关系恢复时，才投入页图向量与区域引文。不要为了补满表格增加外网工具或自建推理服务。

|维度|已接入|部分实现|独立实验|未见接入|
|---|---:|---:|---:|---:|
|入库与表示|3|0|2|1|
|检索与排序|3|0|1|2|
|问题理解与路由|3|3|0|0|
|图谱与多源|2|1|2|1|
|生成与校验|3|1|1|1|
|评测与反馈|3|0|1|2|
|性能与可靠性|2|2|1|1|
|安全与生产验证|1|4|0|1|
|**合计**|20|11|8|9|

## 分项证据

### 1 · 入库与表示

|编号与方向|状态|本项目做到哪里|如何继续验证|本地依据与外部对照|
|---|---|---|---|---|
|01 文档解析与 OCR|已接入|有自动 OCR、表格上下文继承及来源锚点。识别总分相同也可能读错设备名。|逐字段核对型号、金额、单位、跨页表头，另测错误派单。|[OCR](../../../rerag-parser/app/ocr.py) · [表格](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/es/TableContext.java) · [图谱](../../../docs/learn/28-从扫描件到可追溯的图谱问答.md)<br>[ViDoRe v3](https://arxiv.org/abs/2601.08620)|
|02 五种文本切分|已接入|结构化、固定、递归、父子、语义切分均有实现。父子切分保留父文并用子区间编码。|同一原文比较必要条件是否被切断，同时记录索引膨胀和输入长度。|[入库](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/ingest/IngestService.java) · [分块](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/ingest/ChunkStrategy.java)|
|03 版本发布与撤回|已接入|目录、文档版本、时点过滤和缓存代次都有入口。|用同一问题查变更前后两个时点，再撤回并检查旧缓存。|[发布](../../../docs/learn/14-发布撤回与恢复演练.md) · [检索请求](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/es/ElasticsearchQueryBuilder.java) · [缓存](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/SharedAnswerCache.java)<br>[EnterpriseRAG-Bench](https://arxiv.org/abs/2605.05253)|
|04 上下文增强索引|独立实验|做过拼标题、模型补背景及向量与关键词对照。正式链有表格补充，未证实给所有片段普遍补背景。|先比较低成本标题方案，再查模型补充是否引入原文没有的条件。|[表示](../../../docs/field/30.md) · [表格](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/es/TableContext.java)<br>[Anthropic · Contextual Retrieval](https://www.anthropic.com/research/contextual-retrieval)|
|05 Late Chunking 后池化|独立实验|短页实验先整体编码，再按字符区间聚合，超过 512 token 的页有实验限制。|在长页、跨段指代和权限分界上复测，不能混用不同可见范围的上下文。|[表示](../../../docs/field/30.md) · [留出](../../../docs/field/36.md)<br>[Late Chunking](https://arxiv.org/abs/2409.04701)|
|06 RAPTOR 多层摘要树|未见接入|父子切块和图社群都有，但未找到递归聚类、逐层摘要及跨层检索链。|只有大量跨章节总览题时再做，与长上下文和图全局检索比较。|[分块](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/ingest/ChunkStrategy.java) · [社群](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/graph/KnowledgeGraph.java)<br>[RAPTOR](https://arxiv.org/abs/2401.18059)|

### 2 · 检索与排序

|编号与方向|状态|本项目做到哪里|如何继续验证|本地依据与外部对照|
|---|---|---|---|---|
|07 关键词与稠密向量混检|已接入|ES 的 BM25 与 kNN 共用适用性过滤。Milvus 有可选路径，本机开发配置未启用。|分别测编号精确题和口语改写题，单列向量不可用时的结果。|[检索请求](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/es/ElasticsearchQueryBuilder.java) · [入口](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/ManagedPipeline.java) · [Milvus](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/MilvusStore.java) · [本机配置](../../../scripts/local/config.mjs)<br>[Elastic · RRF](https://www.elastic.co/docs/reference/elasticsearch/rest-apis/retrievers/rrf-retriever)|
|08 RRF 与动态加权|已接入|有普通 RRF 和按编号等规则偏向关键词的加权路径。加权分支的常数写为 60。|确认实际策略，按业务类型记录融合前后目标排名，避免调了未生效的参数。|[ES](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/es/ElasticsearchEvidenceIndex.java) · [策略](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ExperimentPolicy.java)<br>[Elastic · RRF](https://www.elastic.co/docs/reference/elasticsearch/rest-apis/retrievers/rrf-retriever)|
|09 模型精排与回退|已接入|支持外部精排、候选窗口、返回值检查及故障回退。融合窗口外的证据不会被精排救回。|冻结候选，比较精排开关、窗口和模型，分开统计 OK 与 FALLBACK。|[ES](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/es/ElasticsearchEvidenceIndex.java) · [精排](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/HttpReranker.java) · [试验台](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/StudyRun.java)|
|10 MMR 多样性重排|独立实验|离线对照做过 MMR。正式路径有去重和轮流选取，未见通用 MMR 接入。|同题比较标题融合与标题融合加 MMR，重点看缺失事实和冗余。|[表示](../../../docs/field/30.md) · [留出](../../../docs/field/36.md) · [策略](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ExperimentPolicy.java)<br>[Elastic · MMR](https://www.elastic.co/docs/reference/elasticsearch/rest-apis/retrievers/diversify-retriever)|
|11 学习型稀疏召回|未见接入|未找到 SPLADE 或 ELSER 类稀疏编码与索引分支。已有 BM25 是词法检索。|选有中文能力的模型，比较同义词、产品编码和索引成本。|[检索请求](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/es/ElasticsearchQueryBuilder.java)<br>[Elastic · 稀疏向量](https://www.elastic.co/docs/solutions/search/vector/sparse-vector)|
|12 ColBERT 多向量晚交互|未见接入|未见保留词级向量并在查询时做 MaxSim 匹配的检索器。后池化和外部精排不证明已实现这一机制。|先小范围重排相似政策，比较命中、存储和尾延迟。|[ES](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/es/ElasticsearchEvidenceIndex.java) · [表示](../../../docs/field/30.md)<br>[ColBERTv2](https://arxiv.org/abs/2112.01488)|

### 3 · 问题理解与路由

|编号与方向|状态|本项目做到哪里|如何继续验证|本地依据与外部对照|
|---|---|---|---|---|
|13 会话记忆与追问改写|已接入|有对话读取、摘要压缩、指代改写及回退。|使用“那次月呢”及主动切换套餐的成对问题，核对对象、时间、渠道有无串用。|[问答](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/AnswerService.java) · [多轮](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/context/ContextManager.java) · [改写](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/context/LlmQueryRewriter.java)|
|14 分解与有界补查|已接入|通用图按子问检索，存在可补缺口时重新规划，最多两轮检索。|比较第二轮新增有效证据数、漏答率和额外开销。|[图编排](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ReasoningGraph.java) · [规划](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/PlanNode.java) · [判定](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ReflectNode.java)<br>[微软 · 检索规划与预算](https://learn.microsoft.com/en-us/azure/search/search-agentic-retrieval-how-to-pipeline)|
|15 多查询、HyDE 与改写|已接入|支持 Multi-Query、HyDE、Rewrite 与 AUTO。查询变体参与检索，引用仍需真实片段。|用相同过滤条件只切换扩展方式，检查错误前提是否被放大。|[策略](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ExperimentPolicy.java) · [课程实验](../../../evaluation/lab/reports/s41/README.md)|
|16 按问题动态分配检索预算|部分实现|ADAPTIVE 有直接查询、规划和智能体选择。未见以质量、耗时及成本联合学习的路由器。|先按题型对照固定路径与当前路由，再验证新路由在预算内能否少漏事实。|[策略](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ExperimentPolicy.java) · [模型](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/ModelControl.java)<br>[Retriever Portfolios](https://arxiv.org/abs/2605.31176)|
|17 Self-RAG 反思|部分实现|用提示判断是否检索、候选是否相关，后续仍做证据评估。未见训练带反思标记的专用模型。|按业务需要测试误跳过和错误放行，保留不可答题。|[策略](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ExperimentPolicy.java) · [策略说明](../../../docs/learn/16-把七种检索策略接进问答.md)<br>[Self-RAG](https://arxiv.org/abs/2310.11511)|
|18 CRAG 纠错检索|部分实现|比较双路一致性并评估材料，弱证据触发受控改写。未见原论文的开放网络补证流程。|企业内优先比较第二授权来源和主动澄清，避免把内部问题直接交给外网。|[策略](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ExperimentPolicy.java) · [策略说明](../../../docs/learn/16-把七种检索策略接进问答.md)<br>[CRAG](https://arxiv.org/abs/2401.15884)|

### 4 · 图谱与多源

|编号与方向|状态|本项目做到哪里|如何继续验证|本地依据与外部对照|
|---|---|---|---|---|
|19 局部图多跳查证|已接入|图谱投影、授权范围内路径、关系引文和特定事实精确查找可用。|补同名站点、迁移设备和缺失一条关系的反例，逐跳核对来源。|[图投影](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/graph/GraphProjection.java) · [图检索](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/graph/GraphRetrieval.java) · [图谱](../../../docs/learn/28-从扫描件到可追溯的图谱问答.md)|
|20 全局社群检索|已接入|按社群选取可追溯的关系与原句，分组轮流分配证据预算。|在跨园区概览题上比较漏掉的社群、原文支撑和成本。|[社群](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/graph/KnowledgeGraph.java) · [图对照](../../../docs/learn/30-怎么判断图谱值不值得开.md)|
|21 DRIFT 全局引导局部追查|未见接入|局部与全局后端可选，未发现基于社群线索迭代追问、汇总问题层次的 DRIFT 流程。|只有混合概览与细节的复杂问题明显失败时，才追加与局部、全局的三组对照。|[后端选择](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/governance/AgentCatalog.java) · [图检索](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/graph/GraphRetrieval.java)<br>[微软 · DRIFT](https://microsoft.github.io/graphrag/query/drift_search/)|
|22 Agentic 检索与工具选择|部分实现|智能体能在授权空间内查询并选择结束、HyDE 或改写。最多 6 次搜索和 2 次追加工具决策，未见通用业务工具规划。|测试重复调用、权限拒绝、超时和部分结果。已发起的调用还需独立超时。|[策略](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ExperimentPolicy.java) · [策略说明](../../../docs/learn/16-把七种检索策略接进问答.md)<br>[微软 · 检索规划与预算](https://learn.microsoft.com/en-us/azure/search/search-agentic-retrieval-how-to-pipeline)|
|23 制度、实时订单与统计联合作答|独立实验|已有 Wiki 和业务库同步、会议工单。运营商订单实验使用制度快照及临时 PostgreSQL 合成订单。|以只读沙箱接入带授权的订单查询，区分未排期、撤单、越权、超时和无记录。|[跨源](../../../docs/field/32.md) · [数据库同步](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/sync/BusinessDbSyncService.java) · [Wiki](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/wiki/WikiSyncService.java) · [工单](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/meeting/WorkOrders.java)<br>[EnterpriseRAG-Bench](https://arxiv.org/abs/2605.05253)|
|24 拓扑图区域与连线取证|独立实验|在合成图实验里保留 OCR 框、连线、路径和失败区域。未见通用页图检索和区域引用正式交付。|相同文字换连线，验证责任组能否随图变化。仅在需要时评估 ColPali 类视觉检索。|[视觉](../../../docs/field/35.md) · [图谱](../../../docs/learn/28-从扫描件到可追溯的图谱问答.md)<br>[ColPali](https://arxiv.org/abs/2407.01449) · [ViDoRe v3](https://arxiv.org/abs/2601.08620)|

### 5 · 生成与校验

|编号与方向|状态|本项目做到哪里|如何继续验证|本地依据与外部对照|
|---|---|---|---|---|
|25 可答性与拒答分类|已接入|反思阶段区分充分、缺口、不可答、冲突。终态可区分范围外、证据不足、模型拒绝和校验失败等 7 种原因。|分开评估业务决定与原因码，记录误拒和错误放行。|[可答性](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/AnswerEligibility.java) · [拒答](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/FinalizeNode.java) · [业务回归](../../../evaluation/telecom/README.md)<br>[EnterpriseRAG](https://arxiv.org/abs/2608.11584)|
|26 证据约束生成与引用核验|已接入|生成器只接收合格证据。已有引用存在性、数字等核验，特定报价另有结构化规则。|交换金额、单位、适用渠道和引用，验证应当拒绝的反例。|[生成](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/GenerateNode.java) · [校验](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/AnswerVerifier.java) · [业务规则](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/VenueComparison.java)|
|27 逐条主张的语义支撑|部分实现|已有规则核验和离线语义裁判。未证实每条自由文本主张都有独立、可审计的蕴含判断与缺项检查。|拆成对象、属性、值、条件、原句，对漏答和无依据新增分别计分。|[校验](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/AnswerVerifier.java) · [裁判](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/SemanticJudge.java)<br>[RAGChecker](https://arxiv.org/abs/2408.08067)|
|28 证据压缩与位置敏感性|独立实验|对照过完整证据、抽取证据和位置变化。会话摘要与本次证据选择是两种任务。|真实长文保持事实不变，轮换证据位置，同时检查关键限定词保留率。|[压缩](../../../docs/field/31.md) · [多轮](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/context/ContextManager.java)|
|29 训练式证据集合选择|未见接入|未见以最终回答收益训练证据选择器、再让生成器适配所选证据的实现。|先用必要事实覆盖和近似干扰项做低成本基线，确有增益再训练。|[判定](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ReflectNode.java) · [训练](../../../docs/field/33.md)<br>[BAR-RAG](https://arxiv.org/abs/2602.03689)|
|30 校验后的流式正文|已接入|服务端接收分片、先发送进度，整份答案通过后分段发正文。|单独核算首事件、首段可信正文、最终完成时间和中断后重复提交。|[流式](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/LiveTurn.java) · [流式说明](../../../docs/learn/39-流式问答与深度思考.md)|

### 6 · 评测与反馈

|编号与方向|状态|本项目做到哪里|如何继续验证|本地依据与外部对照|
|---|---|---|---|---|
|31 可视化调试与消融|已接入|课程实验室暴露两路排序、融合、精排、证据判定和引用。显示的是融合前十与额外入选行，限课程实验。|导出实际 limit 和降级状态，避免把未展示候选判成检索遗漏。|[试验台](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/StudyRun.java) · [课程实验](../../../evaluation/lab/reports/s41/README.md)|
|32 规则评测、语义裁判与发布门禁|已接入|有评分、语义复核、门禁和质量巡检。业务验收仍需按场景设置条件。|把规则与裁判分歧交人工盲审，统计漏报、误报与需复核数量。|[裁判](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/SemanticJudge.java) · [门禁](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/QualityGate.java) · [监控](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/QualityMonitor.java)<br>[RAGChecker](https://arxiv.org/abs/2408.08067)|
|33 反馈审核、导出、灰度与回退|已接入|有反馈授权、复核、样本版本、策略对照和显式通道灰度。导出训练文件不会自动更新模型。|复测撤回授权、旧版本失效及回滚，单独验收下游副本清理。|[反馈](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/FeedbackSamples.java) · [灰度](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/FeedbackRollout.java) · [反馈说明](../../../docs/learn/38-从一次点踩到灰度回滚.md)|
|34 困难负例与轻量学习排序|独立实验|独立训练过查询修正头与线性排序器。24/24 的查询头属于揭晓后探索，未见正式服务加载其权重。|冻结模型、预处理与回退条件，在全新文档族上与未训练基线盲比。|[训练](../../../docs/field/33.md) · [留出](../../../docs/field/36.md)<br>[Agentic-R](https://arxiv.org/abs/2601.11888)|
|35 用审核反馈训练并部署新模型|未见接入|有 SFT、DPO、向量和重排样本文件。未见用这些样本训练、独立验收、上线新权重的完整记录。|先核对授权和样本量，优先验证小型检索器，未优于现有路径则不发布。|[反馈实验](../../../evaluation/feedback37/README.md) · [反馈说明](../../../docs/learn/38-从一次点踩到灰度回滚.md)<br>[Agentic-R](https://arxiv.org/abs/2601.11888)|
|36 自动归因及多目标参数搜索|未见接入|有人工消融、调试面板和规则辅助诊断。未见按失败归因自动提出新配置并联合筛选质量、时延、成本。|仅在开发集搜索，冻结候选后单独验证，保留性能不占优的失败组。|[试验台](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/StudyRun.java) · [反馈](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/FeedbackSamples.java)<br>[Agentic AutoRAG](https://arxiv.org/abs/2610.08452) · [RAG-Stack](https://arxiv.org/abs/2608.03487)|

### 7 · 性能与可靠性

|编号与方向|状态|本项目做到哪里|如何继续验证|本地依据与外部对照|
|---|---|---|---|---|
|37 共享答案缓存与失效|已接入|Redis 共享答案，持久化知识代次，结合请求范围生成缓存键。|跨租户、撤权、换版本和 Redis 重启后复查，缓存命中与未命中分组计时。|[缓存](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/SharedAnswerCache.java) · [问答](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/AnswerService.java)|
|38 流量控制、熔断、降级及对账|已接入|有模型控制、调用回执与用量对账。历史长测仍有 3 份生成回执缺失。|按尝试统计首次、重试、取消与未知用量，检验模型故障时的业务终态。|[模型](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/ModelControl.java) · [熔断](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/ModelCircuit.java) · [用量](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/UsageReconciliation.java) · [并发](../../../evaluation/lab/reports/s40/README.md)|
|39 向量索引容量与量化|独立实验|临时 pgvector 实验覆盖 HNSW、分区、过滤和量化。数据为 12,000 个 64 维合成向量。|用真实规模及维度对 ES 做过滤召回、更新、索引重建和内存对照。|[容量](../../../docs/field/34.md) · [ES](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/es/ElasticsearchEvidenceIndex.java)|
|40 负载与质量联合调度|部分实现|有模型模式、请求预算、并发控制和历史压测。未见按在线拥塞和质量目标联合调度的完整验证。|分别测高峰各模式的 P95、完整回答率、错误拒答和单位成功成本。|[高峰](../../../docs/learn/35-为什么请求没发出去和引用不齐.md) · [模型](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/ModelControl.java) · [并发](../../../evaluation/lab/reports/s40/README.md)<br>[RAG-Stack](https://arxiv.org/abs/2608.03487)|
|41 推理引擎 KV 复用|未见接入|应用级答案缓存可见。未见应用直接控制的跨片段 KV 复用，无法据此判断模型供应商内部行为。|使用托管模型时先看计费回执，只有可控推理引擎才评估这项优化。|[缓存](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/SharedAnswerCache.java) · [用量](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/UsageReconciliation.java)<br>[CacheBlend](https://arxiv.org/abs/2405.16444)|
|42 多实例与故障域|部分实现|已有单机多容器切换和一小时实测。本机开发为单实例。缺独立主机和独立故障域的切换证据。|用独立节点演练入口和数据库失联，核对恢复耗时、已确认数据和重复写入。|[并发](../../../evaluation/lab/reports/s40/README.md) · [预案](../../../docs/learn/41-加强思考与主备切换及用量对账.md) · [本机配置](../../../scripts/local/config.mjs)|

### 8 · 安全与生产验证

|编号与方向|状态|本项目做到哪里|如何继续验证|本地依据与外部对照|
|---|---|---|---|---|
|43 身份、租户与检索边界|已接入|有身份、角色、知识空间和会话归属检查，关键词与向量查询使用共同过滤条件。|对相同查询切换身份，再撤权重放，覆盖缓存、轨迹和图谱查询。|[账号](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/iam/TenantDirectory.java) · [检索请求](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/es/ElasticsearchQueryBuilder.java) · [身份实测](../../../docs/learn/21-用户组织角色与多租户隔离.md)<br>[OWASP · RAG 安全](https://cheatsheetseries.owasp.org/cheatsheets/RAG_Security_Cheat_Sheet.html)|
|44 来源可信与不可信文本隔离|部分实现|有来源锚点、发布控制、提示词分隔与长度限制。尚缺覆盖入库到回答的统一污染防护验收。|用脱敏防御测试集核实来源、隔离、撤回和告警，权限必须由服务端决定。|[防护](../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/prompt/PromptText.java) · [发布](../../../docs/learn/14-发布撤回与恢复演练.md) · [反馈说明](../../../docs/learn/38-从一次点踩到灰度回滚.md)<br>[OWASP · RAG 安全](https://cheatsheetseries.owasp.org/cheatsheets/RAG_Security_Cheat_Sheet.html) · [OWASP · 向量与嵌入](https://genai.owasp.org/llmrisk/llm082025-vector-and-embedding-weaknesses/)|
|45 跨索引变更一致性|部分实现|文档与图谱分阶段更新。历史 G05 在已发布未建图时出现一次误拒，更新图后恢复。|覆盖新增、撤回、换版本、图更新失败，统计变更后可见时间和错误引用窗口。|[图投影](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/graph/GraphProjection.java) · [业务回归](../../../evaluation/telecom/README.md) · [发布](../../../docs/learn/14-发布撤回与恢复演练.md)<br>[EnterpriseRAG-Bench](https://arxiv.org/abs/2605.05253)|
|46 留出集与泛化评估|部分实现|有运营商合成题、独立资料留出和失败样本。题型、出题者及语料规模仍有限。|冻结新资料族，覆盖无答案、冲突、约束和干扰项，按文档与业务分层估计差异。|[留出](../../../docs/field/36.md) · [业务回归](../../../evaluation/telecom/README.md)<br>[EnterpriseRAG-Bench](https://arxiv.org/abs/2605.05253) · [EnterpriseRAG](https://arxiv.org/abs/2608.11584)|
|47 评测可信度与重复采样|部分实现|有重复批次、配对分析和按页重采样。尚缺跨业务的人审校准与题目、检索路径、回答重采样的成本规划。|先扩大独立问题，再单独复测高分歧样本，报告每组分母和区间。|[留出](../../../docs/field/36.md) · [高峰](../../../docs/learn/35-为什么请求没发出去和引用不齐.md)<br>[Agentic RAG Evaluation](https://arxiv.org/abs/2610.05034)|
|48 运营商真实业务效果|未见接入|可复核的是合成运营商案例和试点记录。未见运营商真实工单上的客户结果、长期成本与业务验收。|获授权后用脱敏真实任务做影子评估，核对首次解决率、误派率、人工转接与合规。|[业务回归](../../../evaluation/telecom/README.md) · [跨源](../../../docs/field/32.md)<br>[EnterpriseRAG-Bench](https://arxiv.org/abs/2605.05253)|

## 怎么复核结论

从仓库根目录执行以下命令。只复算归档，无需 API Key 或小主机。

~~~powershell
python.exe -B -X utf8 evaluation/telecom/verify.py --gate
python.exe -B -X utf8 evaluation/field/audit.py
python.exe -B -X utf8 evaluation/field/audit.py --gate
python.exe -B -X utf8 evaluation/lab/reports/s40/verify.py
~~~

本次依次得到退出码 1、0、1、0。两条带 --gate 的命令都触发历史验收阻断。普通归档核对成功表示数据可以复算，业务指标仍用门禁判断。判断当前发布版需要重新部署指定构建，固定资料、模型和身份，再跑正式 HTTP 入口。

如果拿它做面试项目，最有说服力的一段是讲清 T107 的申请人证据在哪一层丢了，为什么 MMR 没有补回它，如何在不增加错误放行的前提下用新题证明有改进。涉及实验室结果时要说明样本和环境，涉及候选方案时要说明尚待验证。
