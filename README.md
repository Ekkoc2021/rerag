# ReRAG 源码阅读入口

**本机登录**　IDEA 运行 Java 后，[首次设置管理员密码](http://127.0.0.1:18080/account.html?from=admin&view=activate)。用 `curator` 登录即可在同一浏览器发布文档并体验问答。[给新用户发账号、找回密码、管理会话和应用令牌](docs/quickstart/登录与账号管理.md) · [登录回归记录](docs/quickstart/登录回归记录.md)

**第一次操作请从这里开始**　[发布一份宽带手册，验证问答、引用和调价](docs/quickstart/README.md) · [可直接上传的练习资料](docs/quickstart/practice-aurora-701.md) · [运营商三条业务线](docs/telecom/01-从资费咨询到机房协同.md)

[Kafka 三台 Broker 交互图](docs/field78/kafka-cluster.html) · [从 RocketMQ 到 Kafka，图解一条消息](docs/field78/73.md) · [后端模型与学习路线](docs/field78/README.md) · [启动学习中心后进入实战](http://127.0.0.1:18180/learn/#field)

**第 70 阶段 · 后端与中间件实战**　[18 讲目录](docs/stack70/README.md) · [从 RocketMQ 到 Kafka](docs/stack70/08.md) · [消费者组与位点](docs/stack70/09.md) · [可靠交接与重试](docs/stack70/10.md)。已安装前端依赖时运行 `.\start.cmd --offline`，打开[分区实验](http://127.0.0.1:18180/learn/#books/stack08)。零基础先做[第一道报价](docs/learn/54-新手从第一道报价开始.md)。

**第 60 至 69 阶段**　[本机双实例、Worker 与故障恢复](docs/learn/70-本机集群与故障复验.md) · [十章导航与真实验证](evaluation/scale/README.md) · [集群与容量面板](http://127.0.0.1:18080/admin/index.html#operations)。已有开发环境可执行 `start-scale.cmd`，与 IDEA 单实例二选一。需要 Kafka 时加 `--kafka`。结果是功能验证，未测极限容量。

**第 53 至 59 阶段**　[七站学习与项目答辩](docs/learn/60-把专线项目讲明白并接受连续追问.md) · [对照数据和失败复盘](evaluation/academy59/README.md) · [直接进入专线实训](http://127.0.0.1:18180/learn/#line)

首次接触 RAG 请读[第一小时入门](docs/learn/54-新手从第一道报价开始.md)。[学习门户](http://127.0.0.1:18180/learn/)提供 60 天路线和专线实训，启动及最新课程见[学习目录](docs/learn/README.md)。第 51、52 阶段的普通和流式手册路径及计时边界见[实测](evaluation/quality52/README.md)。

**本机开发**　这台电脑先双击 [start-parser.cmd](start-parser.cmd) 启动 Python，再在 IDEA 用 JDK 21 运行 [ReragApplication](rerag-app/rerag-boot/src/main/java/com/rerag/boot/ReragApplication.java)，工作目录选仓库根目录。打开[问答前台](http://127.0.0.1:18080/)或[管理后台](http://127.0.0.1:18080/admin/index.html)。Java 直接连接小主机 192.168.1.8 的数据库、缓存和检索服务，无需隧道。[账号登录和本机配置](deploy/local/README.md)。

**第 46 至 50 阶段**　从首页直接问“海棠宽带城区报修多久回电，当前工单 F100 进度如何？”。默认 RERAG 和 ES 可联查已登记的教学手册、业务库和调度服务。管理端从“反馈 → 评测与灰度”进入反馈排序器。参阅[五阶段学习目录](docs/learn/README.md)、[双入口评测与失败清单](evaluation/mainline/README.md)和[独立开发库准备](deploy/local/README.md)。

**学习中心**　已启动 IDEA 后端时，双击 [start-idea.cmd](start-idea.cmd) 加载[学习中心](http://127.0.0.1:18180/learn/)。需要脚本同时启动 Java 时，改用 [start.cmd](start.cmd)。首次构建需要 Node 22.13+ 和 npm。已安装依赖时可运行 `.\start.cmd --offline` 离线学习。没有本机开发环境标记时，start.cmd 的在线模式使用原来的 SSH 试点入口。

[新手第一课](docs/learn/42-从第一天到独立调试RAG.md) · [60 天路线](http://127.0.0.1:18180/learn/#route) · [真实调试实验](http://127.0.0.1:18180/learn/#lab) · [验证记录与失败案例](evaluation/lab/reports/s41/README.md)。在线实验只查询课程库，业务案例来自合成题和历史试点。下面的阶段入口供复测旧版本使用。

**第 40 阶段高可用试点**　[启动问答和管理平台](start-ha.cmd)经 SSH 访问小主机 18092，使用独立的主备数据库快照。切换版本前先关闭已有桌面启动器。可在[运行监控](http://127.0.0.1:18181/admin/index.html#operations)核查流式用量，阅读[加强思考与主备切换及用量对账](docs/learn/41-加强思考与主备切换及用量对账.md)、[复测手册](deploy/lab/ha40/README.md)和[一小时压力与真实故障记录](evaluation/lab/reports/s40/README.md)。同一物理机上的容器冗余不能覆盖整机断电。

**第 39 阶段双实例试点**　双击 [start-cluster.cmd](start-cluster.cmd)，桌面代理通过 SSH 连接小主机 18089。体验[问答](http://127.0.0.1:18180/)和[按实例核查生成用量](http://127.0.0.1:18181/admin/index.html#operations)。切换版本前先关闭当前启动器。查看[稳定性教程](docs/learn/40-流式问答稳定性与故障切换.md)和[并发、长尾及故障演练](evaluation/lab/reports/s39/README.md)。

**第 38 阶段流式试点**　双击 [start-live.cmd](start-live.cmd)，连接小主机 18088。选择快速回答、深度思考或加强思考。在[管理端工作台](http://127.0.0.1:18181/admin/index.html#studio)查看生成回执，在运行监控查看用量。切换启动器前请先关闭已启动的工作台。[教程](docs/learn/39-流式问答与深度思考.md) · [阶段对照和失败记录](evaluation/lab/reports/s38/README.md)。

**原版问答首页**　双击 [start-rerag.cmd](start-rerag.cmd) → 按提示登录小主机 → 打开 [ReRAG 工作台](http://127.0.0.1:18180/)。已有本机工作台时可以直接点链接。常见问题、管理入口和停止方法见[前端使用说明](docs/learn/20-启动和使用问答工作台.md)。

**进入管理平台**　从工作台侧栏打开[管理平台](http://127.0.0.1:18180/admin/index.html)。已[构建管理端](rerag-admin/README.md)的开发机优先预览本地界面，其他情况打开小主机发布版。两者均连接真实试点，需使用租户账号和访问令牌。

用户问「A 套餐在营业厅办理多少钱？」时，线上价格不能作为营业厅报价的依据。ReRAG 的设计是补查当前生效的营业厅资费，找到后给出金额和来源，仍无依据则拒答。

**第一次学习**　先看[第十八阶段 · 18 个专题](docs/rag-lab/README.md)。[项目教程](docs/learn/README.md)讲工程演进，[面试案例](docs/rag-lab/STAR.md)区分试点实测和情景推演。[本轮实验记录](evaluation/lab/TEACHING.md)保留逐题对照和局限。

**第 37 阶段**　[从一次点踩到灰度回滚](docs/learn/38-从一次点踩到灰度回滚.md) · [8 题对比、训练数据与失败案例](evaluation/feedback37/README.md)。双击 [start-feedback.cmd](start-feedback.cmd) 使用第 37 阶段独立试点，在[反馈处理](http://127.0.0.1:18180/admin/index.html#feedback)完成证据标注、样本导出、对照评测、灰度与回滚。启动前请先关闭普通工作台。

**第 30–36 阶段**　[运营商 RAG 优化实验与验收](docs/field/README.md) · [115 个公开考点对应表](docs/field/coverage.md) · [留出评测、三道错题与一小时答辩](docs/field/36.md)。小主机上运行隔离实验。预选方案的前三证据全齐从 15/24 到 21/24，未达到 23/24 门槛。

**第 29 阶段**　[三条业务线的后端面试课](docs/interview29/README.md) · [离线自测](docs/interview29/index.html) · [系统设计](docs/interview29/design.md) · [项目答辩](docs/interview29/defense.md)。

**第 28 阶段**　[运营商 RAG 后端源码课](docs/backend28/README.md) · [离线看图与面试自测](docs/backend28/reader.html) · [18 份 Java 练习](docs/backend28/OperatorLab.java) · [小主机实测和失败复盘](evaluation/source28/README.md)。沿客服与营业厅、宽带装维、网运协同三条线读源码、打断点、独立编码。

**第 27 阶段**　[运营商坐席与装维协同实战](docs/learn/36-运营商坐席与装维协同实战.md) · [30 题离线面试练习](evaluation/telecom/reports/index.html) · [职责与连续追问](docs/telecom/03-个人职责与面试演练.md)。合成业务资料在小主机隔离副本实测。无 Milvus 时的状态接口由 500 恢复到 200。正式问答两轮通过 30/30、29/30，另保留机房补录中间状态的失败。

**第 26 阶段**　[从 14 次漏发排查到逐跳引用](docs/learn/35-为什么请求没发出去和引用不齐.md) · [离线点选每个到达时段](evaluation/meeting/reports/s26/index.html) · [复算和重跑](evaluation/meeting/README.md)。小主机 lab-v35 两轮受控高峰和一轮正式问答各通过 54/54。普通智能体两轮引用齐全均为 24/24，语义联合通过分别为 30/30、29/30。全局图的尾延迟和裁判分歧仍需跟踪。

**第 20 至 25 阶段**　[会议服务与设备运维](docs/learn/29-从会议咨询到故障交接.md) · [离线逐题复盘](evaluation/meeting/reports/s25/index.html) · [业务主线与技术评审演示](docs/learn/34-用一场会议讲清RAG的技术取舍.md)。该阶段归档版本为 lab-v32。启动转发后进入[管理台会议工作区](http://127.0.0.1:18080/admin/index.html#meeting)。300 个合成任务在三种策略下共 900 次请求，完整分母、峰值漏发和裁判阻断项见[容量评审](docs/learn/33-换园区之后还能用吗.md)。仅限内部试点。

**第 19 阶段**　[从扫描件到可追溯的图谱问答](docs/learn/28-从扫描件到可追溯的图谱问答.md) · [小主机验收和失败记录](evaluation/lab/GRAPH.md)。管理平台的“知识文档”支持预览扫描 PDF、PNG、JPEG。“知识图谱”可以抽取关系、查找多跳路径、浏览社群和核对问答引用。

**第 17 阶段**　[从盲测错题到长时间压测](docs/learn/27-从盲测错题到长时间压测.md) · [验收报告和逐题记录](evaluation/lab/GENERALIZATION.md) · [30 分钟压测交互图](evaluation/lab/reports/s17/soak.html)。新题首轮联合通过 18/24。小主机 lab-v25 终验开发集 59/60，旧题和新题复测均为 23/24。保留降级、误拒答和裁判不可用的记录，继续用于受限试点。

**第 16 阶段**　[盲测、语义裁判和稳定性实践](docs/learn/26-盲测语义裁判与生产稳定性.md) · [真实验收、405 条压测及演练数据](evaluation/lab/STABILITY.md) · [离线交互图](evaluation/lab/reports/s16/pressure.html)。最终盲测复测联合通过 20/24，未达到预设门槛。小主机用于验证，保留失败样本和限流记录。

**第 15 阶段**　[从七道错题优化召回与生成](docs/learn/25-从七道错题优化召回与生成.md) · [60 题跨版本对比与验收](evaluation/lab/OPTIMIZATION.md)。按题号核对来源、拒答、参数校验和响应时间，也保留中间版本的退步题。

**第 14 阶段**　[打开质量评测](http://127.0.0.1:18080/admin/index.html#quality) · [从评测题集到发布门禁](docs/learn/24-从评测题集到发布门禁.md) · [真实数据与验收记录](evaluation/lab/QUALITY.md)。管理员可导入题集、并排验证版本、定位失败题并设置发布条件。

**第 13 阶段**　[模型与智能体](http://127.0.0.1:18080/admin/index.html#governance) · [模型、提示词与智能体的发布和回退](docs/learn/23-模型提示词与智能体的发布和回退.md) · [联调与审查记录](evaluation/lab/AGENTS-PLATFORM.md)。管理员可建版本和发布，读者在「问答与检索」中选用已发布版本。

**第 12 阶段**　[打开统一管理平台](http://127.0.0.1:18080/admin/index.html) · [运营与开发教程](docs/learn/22-企业管理平台从登录到上线验收.md) · [真实浏览器验收记录](evaluation/lab/ADMIN.md)。沿用原来的 SSH 转发，使用当前租户的账号与访问令牌。发布前先构建 [rerag-admin](rerag-admin/README.md)，再打包后端。

**第 11 阶段**　[打开组织与权限](http://127.0.0.1:18080/iam.html) · [跟着案例学习用户、部门、角色和租户隔离](docs/learn/21-用户组织角色与多租户隔离.md) · [验收结果与审查记录](evaluation/lab/IAM.md)。先启动工作台，再用当前租户的账号和访问令牌登录。普通账号可查看自身权限。

**小主机试点**　[部署与访问](deploy/lab/README.md) · [第 7–10 阶段验收与待办](evaluation/lab/PLATFORM.md) · [早期复测结果](evaluation/lab/ROUTING.md) · [首次验收与未完成项](evaluation/lab/RESULTS.md) · [学习目录](docs/learn/README.md)。当前版本仅用于受限实验，生产准入仍有缺口。

企业建设从[分阶段计划与功能差距](docs/plans/2026-12-26-rerag-enterprise.md)开始。可先运行[60 题语料检查](evaluation/lab/README.md)，再按[小主机 Docker 手册](deploy/lab/README.md)准备隔离测试环境。

当前代码已实现：完整推理链路（规划 → 检索 → 反思补查 → 生成 → 确定性核验 → 拒答）；内存与 Elasticsearch 两套检索适配器（同一套契约测试，ES 支持精确过滤、BM25 + 向量 kNN 混合检索与可选重排）；MyBatis-Plus PostgreSQL 持久化（文档版本、目录、轨迹）；Markdown/纯文本/PDF 解析与上传管理 API、业务库/Wiki/历史工单连接器；答案缓存、轨迹、指标、评测框架与静态调试页。

历史快照 · 2026-12-26 小主机 console-v15 复测，Java 1,379 项通过、0 跳过，解析器 72 项通过。52 道可答题中，前五名命中 46 道，正式问答答出 47 道，46 道严格覆盖全部指定原句，8 道预期拒答均匹配。[上线检查](evaluation/lab/PLATFORM.md)仍为 HOLD。当前供受限试点和学习使用。

通过[SSH 转发](deploy/lab/README.md)访问[问答与审核](http://127.0.0.1:18080/lab.html)和[运行控制台](http://127.0.0.1:18080/console.html)。第 7–10 阶段的多策略入口、后台任务、Milvus、Redis、身份与监控在 lab 配置下启用。

## 建议阅读顺序

先读[教学文档](docs/learn/README.md)按从零到实现的顺序理解 RAG 和本项目；[源码阅读与设计约定](docs/源码阅读与设计约定.md)说明为什么要区分「召回了价格」和「价格能作证」。[总体设计](docs/ReRAG-总体设计.md)说明目标系统与设计取舍。再按下面的顺序对照代码：

1. [GraphApiBaselineTest](rerag-app/rerag-service/src/test/java/com/rerag/service/reasoning/GraphApiBaselineTest.java)：沿 `START → increment` 读条件边。计数不足 3 就回到同一节点，到 3 就结束；这是图 API 的验证，并非资费补检索。
2. [ChatClientConfig](rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ChatClientConfig.java) → [ChatClientConfigTest](rerag-app/rerag-service/src/test/java/com/rerag/service/reasoning/ChatClientConfigTest.java)：看 `ChatClient` 如何由框架提供的 builder 构建，再看测试如何用模拟的 `ChatModel` 验证装配，不发送提示词。
3. [EvidenceRetriever](rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/EvidenceRetriever.java) / [ChunkIndexWriter](rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/ChunkIndexWriter.java) → [InMemoryEvidenceIndex](rerag-app/rerag-service/src/main/java/com/rerag/service/retrieval/InMemoryEvidenceIndex.java) → [EvidenceBackendContract](rerag-app/rerag-service/src/test/java/com/rerag/service/retrieval/EvidenceBackendContract.java) → [InMemoryEvidenceIndexTest](rerag-app/rerag-service/src/test/java/com/rerag/service/retrieval/InMemoryEvidenceIndexTest.java)：先读端口 Javadoc 的语义约定（同版本冲突抛错、撤回后同版本重放静默忽略、空授权 fail-closed），再看内存参考实现如何满足；Elasticsearch 实现在 `com.rerag.service.retrieval.es`，用同一份契约测试（有状态本地假 ES 离线跑，真实 ES 由 `RERAG_ES_URL` 开启）。试点另有 [MilvusStore](rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/MilvusStore.java) 负责向量候选，原文和版本由 ES 回查。
4. [ReasoningGraph](rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ReasoningGraph.java) → [ReasoningGraphAcceptanceTest](rerag-app/rerag-service/src/test/java/com/rerag/service/reasoning/ReasoningGraphAcceptanceTest.java)：真实 Graph 编排“规划 → 检索 → 反思 → 补查 → 生成 → 核验 → 收尾”。测试用脚本替身固定规划与反思结论，覆盖补查、拒答、冲突、禁答转人工、空授权、子问题证据隔离。生产适配器在 [LlmReasoningAcceptanceTest](rerag-app/rerag-service/src/test/java/com/rerag/service/reasoning/LlmReasoningAcceptanceTest.java)，用模拟 `ChatModel` 返回 JSON 联测。
5. [AnswerVerifier](rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/AnswerVerifier.java) → [AnswerVerifierTest](rerag-app/rerag-service/src/test/java/com/rerag/service/reasoning/AnswerVerifierTest.java)：确定性核验。重点读按句绑定引用、数字带单位和正负号、千分位整体识别、日期整体比对，以及畸形写法一律拒答的用例。
6. [ReragApplication](rerag-app/rerag-boot/src/main/java/com/rerag/boot/ReragApplication.java) → [ReragApplicationTests](rerag-app/rerag-boot/src/test/java/com/rerag/boot/ReragApplicationTests.java)：从 Spring Boot 入口读到上下文测试，确认完整应用也能注入 `ChatClient`。
7. [Python 应用](rerag-parser/app/main.py) → [parser.py](rerag-parser/app/parser.py) → [chunker.py](rerag-parser/app/chunker.py)：`/health` 与内部 `POST /internal/v1/chunk`、`POST /internal/v1/chunk-pdf`。支持 Markdown、纯文本和可提取文字的 PDF：按标题路径、表格按行带表头和适用条件、问答对不拆；PDF 按 `p{页}-L{行}` 定位，疑似扫描页明确拒绝。[结构测试](rerag-parser/tests/test_structure.py) 与 [PDF 测试](rerag-parser/tests/test_pdf.py) 覆盖这些规则。Office 尚未支持；Java 上传接口按文件类型接收文本或 PDF（`content` / `contentBase64`）。
8. [AnswerController](rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/AnswerController.java) → [AnswerApiIntegrationTest](rerag-app/rerag-boot/src/test/java/com/rerag/boot/api/AnswerApiIntegrationTest.java)：问答 HTTP 接口。本地开发按 `X-User-Id` 映射权限，lab 另需访问令牌和目录授权；答案引用编号按返回列表重新编号；核验失败详情对外脱敏。测试用模拟 `ChatModel` 和预置证据走真实 Graph。

## 复现验证（Windows Git Bash）

从含 `rerag-app/pom.xml` 的仓库根目录打开 Git Bash。先执行 `java -version`、`mvn -v`，确认 Maven 使用 JDK 21。构建解析服务需 Python 3.10+ 和 uv。首次下载依赖需要联网。完整管理端需先按[管理端说明](rerag-admin/README.md)构建前端。

**Java**：全局与用户设置都指向[项目镜像配置](rerag-app/.mvn/settings-aliyun.xml)，依赖只进本项目的 `.m2/repository`，不复用公司 Maven 缓存。`verify` 会运行测试并打包。

```bash
mvn \
  -gs rerag-app/.mvn/settings-aliyun.xml \
  -s rerag-app/.mvn/settings-aliyun.xml \
  "-Dmaven.repo.local=$PWD/.m2/repository" \
  -f rerag-app/pom.xml verify
```

**Python**：使用 [pyproject.toml](rerag-parser/pyproject.toml) 配置的唯一默认索引（阿里云 PyPI）和 [uv.lock](rerag-parser/uv.lock)。子 shell 中清除索引覆盖，不复用共享 uv 缓存；`--locked` 保证命令不会改写锁文件。

```bash
(
  cd rerag-parser || exit 1
  unset UV_INDEX UV_INDEX_URL UV_DEFAULT_INDEX UV_EXTRA_INDEX_URL UV_FIND_LINKS
  export UV_NO_CACHE=1
  uv sync --locked && uv run --locked pytest && uv run --locked ruff check app tests
)
```

## 可选：本地启动

只读源码或验证骨架可跳过这一步，不必启动后台进程或手动请求健康接口。若要启动 Java，先为[运行配置](rerag-app/rerag-boot/src/main/resources/application.yml)设置 `RERAG_LLM_BASE_URL`、`RERAG_LLM_API_KEY`、`RERAG_LLM_CHAT_MODEL`、`RERAG_LLM_EMBEDDING_MODEL`，并设置 `RERAG_RETRIEVAL_MODE=memory` 使用进程内检索栈（不设置则需要自行提供读写适配器，只提供一个会启动失败）。身份映射是开发用的：在 `application.yml` 或环境变量中配置 `rerag.identity.users.<userId>=space1,space2`，未配置时所有请求返回 403。然后在根目录运行已打包的 JAR：

```bash
java -jar rerag-app/rerag-boot/target/rerag-boot-0.1.0-SNAPSHOT.jar --server.address=127.0.0.1
```

问答接口（文档管理接口默认关闭，需要设置 `RERAG_DOCUMENTAPI_ENABLED=true`，或启动参数 `--rerag.document-api.enabled=true`，才能上传）：

```bash
curl -s http://127.0.0.1:8080/api/v1/answers \
  -H 'Content-Type: application/json' \
  -H 'X-User-Id: agent-1' \
  -d '{"question":"A 套餐在营业厅办理多少钱？","dimensions":{"product":"A","region":"GE","channel":"shop"}}'
```

多轮会话（上下文管理已实现）：先 `POST /api/v1/conversations` 创建会话得到 `conversationId`，再在 `POST /api/v1/answers` 请求体带上 `conversationId`（可选 `requestId`）；后续追问可省略已继承的 `dimensions`。会话历史只用于问题改写，回答引用仍只来自本轮检索证据。配置见 `rerag.context.*`（默认 `mode=local` 使用本地上下文；`external`/`hybrid` 可接第三方上下文平台并降级本地），完整设计见 [docs/architecture/ReRAG-上下文管理设计.md](docs/architecture/ReRAG-上下文管理设计.md)。已有 PostgreSQL 库升级需执行 `rerag-app/rerag-service/src/main/resources/db/migration-context-management.sql`。

上传一份带产品适用范围的资费文档，然后就能被问答检索到：

```bash
curl -s http://127.0.0.1:8080/api/v1/knowledge-bases/retail/documents \
  -H 'Content-Type: application/json' \
  -H 'X-User-Id: agent-1' \
  -d '{"documentId":"shop-tariff","filename":"shop.md","version":1,"dimensions":{"product":"A","region":"GE","channel":"shop"},"content":"# 营业厅资费\n|产品|月费|\n|---|---|\n|A|30 GEL|\n"}'
```

需要先启动 Python 解析服务，并配置 `rerag.parser.base-url` 与 `rerag.parser.token`。身份映射是开发用的：在 `application.yml` 或环境变量中配置 `rerag.identity.users.<userId>=space1,space2`，`retail` 就是这里的一个知识空间。

本地模式的进程内目录和版本快照随重启丢失。试点有数据库和审计，但目录、索引与版本依然不是单个事务。目录保存失败后需核对旧切片，必要时发布更高版本。历史 `chunkCount` 表示发布时的数量。

Python 可单独启动。完成上面的同步后，从根目录运行（仅监听本机，`Ctrl+C` 退出）：

```bash
(cd rerag-parser && uv run --locked --no-sync uvicorn app.main:app --host 127.0.0.1 --port 8081)
```

Java 启动后，浏览器打开 `http://127.0.0.1:8080/debug/index.html` 可使用调试页面：输入 `X-User-Id` 后发起问答、查询轨迹、上传或删除文档。页面不需要构建；它只是开发调试工具，不含登录认证。
