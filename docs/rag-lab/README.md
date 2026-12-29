# 第十八阶段 · 从第一次取证到独立优化 RAG

[离线图册 · 36 张图](atlas.html)　[STAR 面试情景](STAR.md)　[真实测量与复算](../../evaluation/lab/TEACHING.md)　[项目教程](../learn/README.md)　[第 28 阶段 · 运营商后端源码课](../backend28/README.md)

第一次接触项目，先学 01、02。能解释“为什么资料里明明有价格，系统还要拒答”以后，跳到 16 学会量效果，再顺着 03–15 查证据在哪丢了。17、18 用来判断改动是否值得上线。每次只做一个实验，运行前先写预测，运行后保留一个和预测不一致的样本。

## 今天就能跑的第一课

在仓库根目录打开 PowerShell。第一组只用 JDK 21，不用安装中间件。第二组用 Python 3.10+ 标准库复算已经保存的请求，也不需要模型密钥。Python 是实验工具，本项目的问答主链用 Java。

```powershell
java -version
java docs/rag-lab/TinyRag.java ask
python -X utf8 -B scripts/replay18.py answer
```

第一组会看到门店 30、手机端 10、无授权拒答。第二组会看到 13 条正式接口的状态与引用。前者用虚构资料讲机制，后者是小主机试点的真实接口记录。对照 J19 和 J21，想想如果只把问题字符串当缓存键，两个身份不同的人会遇到什么问题。

若 Windows 控制台中文乱码，先执行 `chcp 65001`，并确认终端与源文件编码为 UTF-8。若 Java 版本过低，先检查 `Get-Command java` 和 `mvn -v` 使用的路径。想看图可用支持 Mermaid 的 Markdown 预览器，或在本机浏览器打开本目录的 `atlas.html`，手机可切换为适宽。图中的菱形表示判断，阅读图会省略外围的异常处理。

## 课表和验收

|专题|本课要亲手做到|图解|
|---|---|---|
|[01 RAG 全景与证据边界](01.md)|复述一份文档怎样成为一句能引用的话|[看图](atlas.html#c01)|
|[02 从零写一个能拒答的 Java RAG](02.md)|改日期触发歧义，解释为什么拒答|[看图](atlas.html#c02)|
|[03 Embedding 与向量相似度](03.md)|手算余弦，观察长度如何改变点积排名|[看图](atlas.html#c03)|
|[04 向量数据库与 HNSW、IVF 调优](04.md)|复算真实 Milvus 的六档近邻召回，区分索引与业务漏检|[看图](atlas.html#c04)|
|[05 文档解析、清洗和表格继承](05.md)|用 H16 找回说明，设计串表反例|[看图](atlas.html#c05)|
|[06 分块策略与参数实验](06.md)|复算五种切法的新增和退步题|[看图](atlas.html#c06)|
|[07 中文分词、倒排索引与 BM25](07.md)|解释词频饱和与长文影响|[看图](atlas.html#c07)|
|[08 混合检索、RRF 与动态权重](08.md)|用两次加权让第一名翻转|[看图](atlas.html#c08)|
|[09 Rerank 重排与候选调优](09.md)|比较 14 和 30 个候选，找退步题|[看图](atlas.html#c09)|
|[10 查询改写、意图识别与拆问](10.md)|复核 K09 的四轮波动和 M01 的失败|[看图](atlas.html#c10)|
|[11 上下文工程、预算与多轮记忆](11.md)|重现一段历史挤掉关键条款|[看图](atlas.html#c11)|
|[12 Prompt、幻觉与引用核验](12.md)|按 GENERATE 前后区分三道错题|[看图](atlas.html#c12)|
|[13 Self-RAG、CRAG 与 Adaptive RAG](13.md)|用 K09、X04 追踪七种策略|[看图](atlas.html#c13)|
|[14 Agentic RAG 与多跳查证](14.md)|解释一次 FINISH 后为什么还会检索|[看图](atlas.html#c14)|
|[15 GraphRAG、图片与复杂版面](15.md)|运行两跳例子，另见[第十九阶段真实环境](../learn/28-从扫描件到可追溯的图谱问答.md)|[看图](atlas.html#c15)|
|[16 评测集、语义裁判与实验设计](16.md)|手算 MRR，按整票复核三张裁判票|[看图](atlas.html#c16)|
|[17 性能、成本与容量规划](17.md)|从长测点位计算合格吞吐与跳过比例|[看图](atlas.html#c17)|
|[18 从故障定位到跨业务验收](18.md)|在会议室业务验收两份证据、权限和时效|[看图](atlas.html#c18)|

## 把术语翻译成你要检查的东西

|遇到的词|先问一句|
|---|---|
|chunk / anchor|这段话从哪份文件的哪个版本、哪一行来？|
|embedding / dense|意思接近的说法在向量空间里近吗？|
|lexical / BM25|原句用词、型号和数字有没有匹配？|
|fusion / rerank|两份候选合起来后，谁被精排挤掉了？|
|Top K / MRR|只看前 K 条，第一份合格材料有多靠前？|
|token / context|模型能读多少，哪句话根本没送进去？|
|grounding / citation|这句承诺能由它标注的原文推出吗？|
|epoch / trace|数据是哪个代次，凭哪个编号还原本次请求？|
|P95 / P99|把耗时排好，走到 95% 或 99% 的位置要等多久？|

## 对照源码运行

根目录的[构建说明](../../README.md)给出 Maven、前端与解析器的完整准备步骤。在 JDK 21 和 Maven 已可用的终端，以下为定向测试。切换课程时可只保留对应的类名。多模块构建中有的模块没有这些测试，所以关闭该模块的空匹配错误，结束后仍须核对实际测试数量。

```powershell
mvn -f rerag-app/pom.xml -B -ntp test "-Dtest=ReasoningGraphAcceptanceTest,AnswerVerifierTest,ExperimentPolicyTest,TableContextTest,ChunkStrategyTest,RrfFusionTest,SpringAiEmbeddingProviderTest,HttpRerankerTest,ContextAssemblerTest,ContextManagerTest,AnswerServiceConversationTest,ConversationServiceTest,PromptTextTest,QualityScoringTest,SemanticJudgeTest,AnswerServiceCacheTest,AgentCatalogTest" "-Dsurefire.failIfNoSpecifiedTests=false"
uv run --project rerag-parser --locked pytest -q rerag-parser/tests
python -X utf8 -B scripts/replay18.py all
python -X utf8 -B scripts/check_ann18.py
python -X utf8 -B evaluation/lab/check-s17.py
```

想自己从界面验证，先按[试点访问手册](../../deploy/lab/README.md)建立本地转发和登录，再读[问答工作台](../learn/20-启动和使用问答工作台.md)和[管理端](../learn/22-企业管理平台从登录到上线验收.md)。通过[实验说明](../../evaluation/lab/TEACHING.md)核对真实服务与离线回放的差异。教学记录使用 lab-v25、epoch 70。运行实时请求会消耗模型配额并写入追踪。原始参考教材位于本地 `docs/knowledge`，新检出仓库不包含它，读教程、跑 Java 小程序和回放不依赖教材副本。

## 每次改动交一张实验单

```text
问题、影响对象、题号与授权范围
假设与反例（哪一条结果出现就推翻假设）
基线与候选版本、固定项、唯一改动、快照、重复次数
按题比较首次候选、重排位置、被引用原文、答案与拒答原因
新增命中、退步、全证据齐全、错误拒答、P95、成本
失败 trace、能确认的事实、还缺的证据
是否发布、谁来复核、退回哪个组合、回退后重跑哪些题
```

[上一阶段学习审查](../新手学习覆盖审查与RAG深度优化路线.md)保留了这套课程的由来。第 15 课的离线示例和第 19 阶段的实际服务可以对照学习。实测数据、历史记录与假设推算在各课分别标明。
