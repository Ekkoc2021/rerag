# 第 7–10 阶段实施与验收

2026-12-26 · 小主机 Docker · console-v15 · [学习目录](../../docs/learn/README.md) · [部署手册](../../deploy/lab/README.md) · [前一轮记录](ROUTING.md)

**结论为受限试点可用，生产发布 HOLD。** 目前有可运行的多策略 RAG、知识运营、双实例、独立租户入口、模型与运行监控，以及可重复执行的测试程序。尚缺独立业务留出集和独立复核。现有机器只能验证单机部署，不能证明跨机器容灾。未把课程里的简历示例数字当作实测成果。

## 1　先复核最终回答

[60 题逐行记录](reports/s10-v15.jsonl) · [检索记录](reports/s10-rank15.jsonl) · [复核判定](reports/s10-v15-review.json) · [自动发布决定](reports/s10-decision15.json)

| 项目 | 实际结果 | 分母与含义 |
|---|---:|---|
| 问答 HTTP 错误、缓存命中、降级 | 均为 0 | 60 次，4 并发，经过本地转发 |
| 应答题实际答出 | 47/52，90.38% | ANSWER_READY，不等于经过业务方认证的准确率 |
| 前五条引用严格覆盖全部指定原文 | 46/52，88.46% | 文档、版本及原文片段逐项匹配 |
| 负例拒答及原因匹配 | 8/8 | 含无证据、冲突和只看到部分资料 |
| 问答延时 P50 / P95 | 4,172.5 / 9,096 ms | 包含模型调用，单批样本 |
| 跨文档 M01–M04 | 4/4 有回答，3/4 严格覆盖 | M03 的后两处定位未保存在这次的前五条记录中 |
| 跨空间 X01–X04 | 4/4 有回答且严格覆盖 | 只能读当前身份授权的空间 |

**仍有 5 道漏答**。K08 分块长度和重叠量、K09 长短查询权重、K22 高置信阈值均因核验未通过而拒答。K21 并行执行线程池、B06 线上账单因未取得足够证据而拒答。新版本比 v14 多答出 K14、K24、C05、C06、M03、B01，同时少答出 K09、K21、K22、B06。模型与近似检索会波动，单次提升不能推断稳定收益。

这次由 Codex 对照本机答复预览和来源逐题复核。47 道答案拆成 100 项事实，按保守口径 98 项有直接支持。K10 把“可能”写成了确定说法，M03 的后两条引用在历史评分格式下缺失定位，各扣 1 项。评分脚本已给后续批次增加 additionalReferences，不改变前五条得分，也没有向旧记录补写证据。已答的 47 题均涉及所问的全部要点。全体可答题口径为 47/52。该判定为开发复核，不能替代独立标注、RAGAS 或第三方裁判。未向外部裁判上传答案或金标。

## 2　对照 knowledge 第 16 章的八项亮点

| 课程亮点 | 现在可执行的功能 | 验收证据与限制 |
|---|---|---|
| 20+ 优化 | 下节按处理环节列出 | 有联合实验，尚未逐项测量独立增益 |
| 量化评估 | 60 题固定样本、300 道章节检索题、四类指标、逐题变化、离线质量检查 | 后两类生成指标依赖本地复核，独立评判未完成 |
| 四阶段架构 | Naive → Advanced → Self-RAG / CRAG / Adaptive → Agentic，另保留原 RERAG | [七策略对照](reports/s7-policies.json)在正式问答接口执行 |
| 五种分块 | 固定、递归、语义、父子、结构感知均可通过正式发布任务选择 | [真实任务](reports/s8-first.json)及[同题实验](reports/splits.json)。实验工具与 Java 入库实现有差异 |
| 混合检索和重排 | ES BM25、向量 kNN、动态权重 RRF、外部文本精排和降级 | [真实排名](reports/s10-rank15.json)。精排服务的内部模型架构未独立验证 |
| 查询理解 | AUTO 意图、REWRITE、HyDE、Multi-Query、多问题拆解 | [策略记录](reports/s7-policies.json)与[最终意图和改写步骤](reports/s9-metrics15.json) |
| 高级架构 | 检索必要性、证据判断和纠错、难度路由 | 使用规则和模型组合。当前权重和阈值尚未以企业样本校准 |
| Agentic RAG | 受限工具决策、循环、跨授权空间、查重与停止预算 | 有真实请求和对照，未开放任意外部工具。小样本上有漏答 |

## 3　改动如何对应到代码

- [解析与切片](../../rerag-app/rerag-service/src/main/java/com/rerag/service/ingest/ChunkStrategy.java)包含结构保留、定长重叠、递归边界、父文返回与子文嵌入、同标题语义合并和 Unicode 边界处理。
- [检索](../../rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/es/ElasticsearchEvidenceIndex.java)包含时点及维度预过滤、限定文档、BM25 和向量双路、RRF、查询权重、标题分词、带标题精排、异常回退和候选身份校验。
- [策略](../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ExperimentPolicy.java)与[选源](../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/LlmQueryPlanner.java)实现意图选择、改写、假设答案搜索、多查询、子问题拆分、课程验收源优先、相关性判断、纠错、难度路由、工具白名单和重复检索抑制。
- [核验](../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/AnswerVerifier.java)按句验证引用，区分业务单位、课程技术表达式与分类计数。[配置值核验](../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/CourseConfigValue.java)对符合条件的单个配置字符串要求引用实际赋值行。不能靠注册名证明配置值。
- [平台入口](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/ManagedPipeline.java)负责正式请求的策略选择。[后台任务](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/IngestionQueue.java)负责幂等、租约与重试。[共享缓存](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/SharedAnswerCache.java)负责代次隔离。[向量投影](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/MilvusStore.java)负责新集合核对和切换，最终仍由 ES 复查版本及权限。

## 4　每阶段真机证据

### 第 7 阶段 · [学习第 16 篇](../../docs/learn/16-把七种检索策略接进问答.md)

七策略各跑 6 道正例和 2 道负例，另跑 6 次 HyDE 和多查询对照，共 62 次。无 HTTP 错误，14 次预期拒答均符合。SELF_RAG 在 6 道正例都严格命中。AGENTIC 在 X01、ADAPTIVE 在 B01 有漏答。小样本不能证明某个策略总是最好，因此默认保留 RERAG。每次调用可用请求头选择策略，反馈和跟踪沿用正式接口。早期单项对照保存在 reports 下的 compare 系列。

### 第 8 阶段 · [学习第 17 篇](../../docs/learn/17-从排队入库到多实例一致性.md)

五项后台任务均一次成功，块数分别为 3、4、9、9、2。重复提交、读取、更新后缓存失效和 5 份材料撤回均经过验证。[网关检查](reports/s8-edge.json)保留 v10 时的 8 项检查结果，包括 HTTPS、两次错误租户身份拒绝、同编号隔离、跨副本缓存读与失效、撤回探针。

[向量试验](reports/s8-milvus.json)和[审批后重新同步](reports/s9-released.json)均运行实际 Milvus。最后一轮代次 22，共 2,005 项。知识变化后必须重新同步，历史集合目前需要人工制定保留与清理规则。后台直发接口用于授权管理员的文本和 Markdown，未接管所有连接器的调度或审核。

### 第 9 阶段 · [学习第 18 篇](../../docs/learn/18-用控制台发现和定位故障.md)

[权限、审核和反馈实测](reports/s9-ops.json)包含 21 项检查。[控制台与指标实测](reports/s9-metrics15.json)验证学习者不能查看全局运营数据、管理员读取 Prometheus、两种查询步骤和向量版本。已观察到 HTTP_ERROR、MODEL_ERROR 和 VECTOR_BEHIND 出现并恢复。控制台只显示内部告警，未发送到外部人员。

[故障批次](reports/s10-formal.json)的 60 次错误全部保留。v11 未委托 ChatModel.getOptions，v12 修复后恢复。发布脚本加入未缓存的报价检查。实际模型有 Token 记录，合同单价和备用模型未配置。OIDC 适配、备用分支仅有测试替身验证。当前部署继续用两套独立的试点身份文件，证书为自签。

### 第 10 阶段 · [学习第 19 篇](../../docs/learn/19-如何做一次可复核的上线验收.md)

| 52 道可答题，最终检索 | HitRate@5 | MRR@5 | 全部来源进入前五 |
|---|---:|---:|---:|
| 关键词 | 55.77% | 0.4750 | 27 |
| 向量 | 71.15% | 0.5817 | 35 |
| 融合 | 67.31% | 0.5410 | 33 |
| 精排 | 88.46% | 0.8045 | 45 |

[标题优化前](reports/s10-sections.json)命中 171/300。[优化后并发混跑](reports/s10-sections14.json)曾有一次账号限流，计入失败，命中 285/300。[与完整问答分批复测](reports/s10-isolated.json)命中 286/300，0 错误。该批次使用 v14 检索逻辑，v15 只改了规划提示与生成校验。v15 再跑 60 题原始排名与 v14 一致。标题题包含标题原词，成绩只能说明按章节定位的能力。不要用它代替业务问题。

[七道历史漏答重放](reports/s10-refusals-analysis.json)暴露了配置字符串与 Java 注册名混淆。v15 的正式 C05 返回 `retryStrategy: rewrite_then_hyde`，对应 ch10 第 346 行。新一轮五道漏答仍需处理。

[并发实测](reports/s10-load.json)每档 12 次，在 v13 上执行，含 SSH 转发。限于两道脱敏业务问题，1、2、4 并发分别如下。

| 场景 | P95 毫秒 | 成功请求数/秒 | 错误 |
|---|---|---|---:|
| 热缓存问答 | 126 / 84 / 40 | 11.36 / 36.46 / 126.71 | 0 |
| 实时混合检索与精排 | 413 / 469 / 574 | 3.21 / 6.07 / 10.55 | 0 |

以上没有测出系统饱和点。完整生成更慢，不能用热缓存数字外推。缺少持续负载、并发写、故障切换期间的服务目标与成本数据。

## 5　交付、恢复和验收边界

最终 JDK 21 全量回归共 **1,379 项**，分模块 1、1,183、195，失败、错误、跳过均为 0。测试时运行独立 PG 和 ES 容器，结束后只停止这两只测试容器。解析器 72 项通过，有 1 条 FastAPI 测试客户端依赖弃用提示。评测工具 13 项通过，Ruff 检查通过。60 道题的语料锚点检查没有发现缺失。主租户和 blue 的 HTTPS 健康检查均返回 UP。v14 回退副本的 JAR 和配置摘要核对成功。

[分批发布](../../deploy/lab/promote.sh)实际检查了主应用和副本的真实报价、blue 健康和网关 TLS。[固定的镜像摘要](../../deploy/lab/images.env)已核对，独立构建的解析器仍使用本地标签。两个租户同宿主机，主应用和副本共用数据层。未做跨主机接管。脚本带失败回退，未在最终服务上人为注入一次会中断流量的回退故障。

```text
console-v15
app.jar                 de1da247e8e329884aaade182f163889e4da8ad864a51ab67ec22453d9df05e7
application-lab.yaml    752296cc876511c42dc6bd07d883b58030c8a683a9eb5edf6a124fe370943d1f
```

[恢复演练](../../deploy/lab/verify-backup.sh)在标题子字段迁移前执行。快照 `/var/backups/rerag/20261226090200_42c8d4` 校验通过，恢复出 21 条 PG 目录记录、2,038 条 ES 记录，其中 2,005 条带向量。临时库和临时索引随演练结束清理，备份保留。用时 7.255 秒。恢复这份旧索引后需重跑标题补索引。标题索引迁移后，v15 又执行了一次隔离恢复，最新快照为 `/var/backups/rerag/20261226092331_3a4f36`。用时 6.514 秒，目录、索引和向量计数与上一轮一致，四份文件校验通过。该脚本只覆盖主部署 PG 和 ES，未覆盖 blue、原件、外部凭据与异机灾备。

[CI 配置](../../.github/workflows/verify.yml)与离线验收脚本保留在仓库。实际执行环境是本机 JDK 21、Python 和小主机隔离测试库，未触发远端工作流。发布检查可在本机重放，退出码 2 表示当前应保留在试点。正式放行前还需独立业务验收、真实身份和撤权联调、正式证书、备用模型及费用验证、告警接收与跨故障域恢复演练。
