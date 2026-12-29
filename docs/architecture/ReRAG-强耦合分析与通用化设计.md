# ReRAG 强耦合分析与通用化设计

> 状态：本文前半部分保留重构前的强耦合分析与通用化目标推演；当前代码已彻底移除了固定的产品/地区/渠道字段及其兼容层，唯一适用范围契约是通用 `dimensions` map。当前实现与残余限制见文末第 7 节，那里描述的是最新代码，不再有旧字段兼容或 LEGACY 默认 schema。

## 1. 先直接回答几个问题

### 1.1 为什么强耦合？

因为最早的示例是“A 套餐在营业厅多少钱”，为了把“证据能不能作证”做成可测试、可确定性执行的规则，把适用条件固定成了四个字段：

- `productCode`（产品）
- `region`（地区）
- `channel`（渠道）
- `validFrom / validUntil`（有效期）

这个选择很快从一次示例扩散到了多个层：

| 层 | 固定字段的位置 |
|---|---|
| 领域值对象 | `EvidenceHit`、`EvidenceQuery.Request`、`DocumentMetadata`、`IndexedChunk` |
| 检索实现 | `InMemoryEvidenceIndex` 与 `ElasticsearchQueryBuilder` 的过滤条件、`size` 前过滤逻辑 |
| 冲突规则 | `ConflictDetector` 用产品/地区/渠道/有效期重叠判断官方冲突 |
| 推理节点 | `RetrieveNode` 用 `RequestScope` 覆盖规划器的地区/渠道/生效时间 |
| HTTP 接口 | `AnswerRequest` 的 `productCode/region/channel` 必填 |
| 上传与连接器 | 上传文档必须提供产品/地区/渠道；业务库/Wiki/工单配置默认列也要求这几个字段 |
| 核验 | `AnswerVerifier` 的数字单位白名单偏电信/中文业务场景 |

所以它强耦合的不是“模型”本身，而是整个**证据契约与查询契约**。这是为了在一个特定垂类里快速建立确定性安全边界，代价是其他领域不能直接复用。

### 1.2 强耦合针对的业务场景确实很少吗？

**重构前**的实现适合以下形态（下述结论描述的是固定四字段时代；当前通用维度模型已能通过配置表达更多维度集合）：

- 知识能表达为“某个产品/服务在一组适用条件下有一条官方结论”；
- 适用条件稳定且可枚举（重构前假定为产品、地区、渠道、有效期）；
- 同一组合同一时间只有一条权威有效证据；
- 坐席问题能明确带上这组条件；
- 答案需要严格拒答而不是开放式创作。

它不适合直接套用的场景：

- 一份文档里混有多个产品/地区/渠道，且上传时无法拆成多个文档；
- 同一主题有多段官方说明（互补而非冲突），当前冲突规则会误判；
- 适用条件不是这四类（如目的地国家、服务类型、员工等级、卡等级、软件版本、地址）；
- 需要查询客户实时状态（余额、欠费、合约、订单、地址覆盖）而非静态知识；
- 纯自由文本知识库（重构前检索要求产品编码；当前配置为开放 schema 的空间允许空维度/任意维度检索）。

### 1.3 这些字段是 AI 生成的吗？

**不是。当前实现中，AI 不能生成、新增或改写任何权威适用维度。**

- 问答请求：调用方通过 HTTP JSON 只传 `question`、`dimensions` map 和可选 `asOf`；服务端 `X-User-Id` 映射出知识空间凭证（开发用）。旧 `productCode/region/channel` 字段已从 DTO 移除，即使出现在 JSON 中也会被当作未知属性忽略，不能替代 `dimensions`。
- 规划模型：`LlmQueryPlanner` 只生成子问题与搜索文本（`searchQuestion`）；模型输出中的任何编码/维度都不被接受，`RetrieveNode` 与 `PlanNode` 始终使用服务端 `RequestScope.dimensions` 与 `asOf`。反思模型同样只提出新的搜索语句，不提出维度。
- 文档上传：适用范围只来自上传请求的 `dimensions` map，或业务库/Wiki/工单连接器配置的 `dimensionColumns`/`dimensions` 映射。
- Python 解析：只按文档结构切分，产出 id、类型、章节路径、正文、锚点；**不从正文自动抽取维度**。表格的表头、表名只是拼进正文，不转为结构字段。

这是为了安全：避免模型“编一个维度值”导致查错证据。同时，哪些维度允许/必填已由每个知识空间自己的 schema 声明（未配置空间使用开放 schema），不再写死在核心类型中。

## 2. 十个跨领域问题看当前模型够不够

> 说明：下表是**重构前固定四字段模型**的评估；当前代码支持按知识空间配置 `dimensions`/`required-dimensions`，未配置空间为开放 schema，因此第 2、4、5、6、9、10 类场景可以直接用不同维度集合接入（实时客户/资源数据仍需业务工具）。

| # | 场景 | 示例问题 | 答对需要哪些过滤/来源 | 当前模型表现 |
|---|---|---|---|---|
| 1 | 电信资费 | A 套餐今天在营业厅办理多少钱？ | 产品 A、地区 GE、渠道 shop、生效日期、官方来源 | **支持**（当前主场景） |
| 2 | 电信漫游 | 客户用 B 套餐去某国，流量怎么收费？ | 产品 B、**目的地国家**、**服务类型**（语音/数据/短信）、有效期、是否开通漫游 | 只有单 `region`，无法同时表达客户地区与目的地/服务类型；需硬塞字段或用新维度 |
| 3 | 电信宽带 | 某地址能不能装 500M 宽带？安装费多少？ | **地址/资源覆盖**（实时系统）、带宽档位、地区、渠道、资费文档 | 覆盖能力不是文档字段，需要资源系统工具；文档侧只能回答安装费/规则 |
| 4 | 差旅制度 | 7 月上海出差、正式员工，住宿每晚上限多少？ | **城市、员工类别、费用类型、日期/制度版本** | 四个字段对不上：需要把“上海/正式员工/住宿”硬编码成产品/地区/渠道，而且同一制度多条款可能同键被判冲突 |
| 5 | 人力资源制度 | 某类合同员工在 X 地区有几天年假？ | **地区、雇佣类型、司龄/类别、制度版本生效期** | 需要新维度；带数字答案时单位“天”虽然在白名单，但“司龄/类别”无法表达 |
| 6 | 银行费率 | 白金卡在境外 ATM 取现手续费多少？ | **卡等级、渠道/ATM 网络、地区/国家、有效期** | 字段集合不同：卡等级不是产品编码，ATM 网络不是渠道；同一卡种多费率表容易被冲突规则误拒 |
| 7 | IT 运维手册 | 生产环境 5.2 版本报错误码 E123 怎么处理？ | **系统、环境、版本、错误码（精确匹配）**、处理版本 | 错误码可放在正文，但版本/环境没有结构化维度；按精确编码查询没有专门索引字段 |
| 8 | 产品保修/手册 | 型号 X 在地区 Y 的保修期多久？ | **产品型号、地区、销售渠道/批次、购买日期** | 产品/地区可勉强映射；批次/购买日期需客户侧信息，纯文档答不了个人保修期 |
| 9 | 保险/医疗条款 | 计划 B 在地区 X 住院报销比例是多少？ | **计划、地区、医疗机构等级、条款版本生效期** | 需要多个新维度；医疗/保险条款通常多段互补说明，容易被“同键不同正文”误判冲突 |
| 10 | 合同/合规条款 | C 类合同在管辖地 X 提前终止怎么约定？ | **合同类型、管辖地、条款版本、条款类型** | 同上：四个固定字段不足，且条款文档往往需要按章节/条款而非按“同一产品价格”做冲突判断 |

**结论**：当前模型只覆盖第 1 类，以及第 2、3、8 类中能静态规则化的部分。至少需要支持“按知识空间声明适用维度”，并且把实时客户/资源数据交给工具查询。

## 3. 当前查询流程与字段来源

```mermaid
flowchart TD
    U["提问 JSON<br/>question + dimensions map + 可选 asOf"] --> H["HTTP 头 X-User-Id"]
    H --> R["UserGrantResolver<br/>得到知识空间集合"]
    U --> S["DimensionScopeResolver<br/>校验 dimensions map 与授权空间 schema<br/>计算 effectiveSpaces / allowedDimensions"]
    R --> S
    S --> P["LlmQueryPlanner 模型调用<br/>仅生成子问题与 searchQuestion，不能输出维度"]
    P --> V["RetrieveNode / PlanNode<br/>维度与 asOf 强制取服务端 RequestScope"]
    V --> Q["EvidenceQuery(Request dimensions map, effectiveSpaces)"]
    Q --> I["InMemory / Elasticsearch 过滤<br/>逐查询维度精确过滤 + grant + withdrawn + 有效期 + size"]
    I --> E["EvidenceHit dimensions map"]
    E --> C["ReflectNode/ConflictDetector<br/>完整 dimensions map 相等 + 有效期重叠判官方冲突"]
    C --> G["Generate → AnswerVerifier → Finalize"]
```

字段来源一句话：

- 查询条件：只有 HTTP 请求的 `dimensions` map + 服务端身份权限；AI 不能修改/新增维度或时间；
- 文档元数据：上传请求的 `dimensions`、Wiki 的 `dimensions`、业务库/工单的 `dimensionColumns` + 默认 `dimensions`；Python 不从正文抽取；
- 维度 schema：配置在 `rerag.knowledge-spaces`；未配置空间使用开放 schema（接受任意合法维度、无必填），配置空间按声明与必填校验。

## 4. 通用化目标设计

目标不是“不要字段”，而是**字段由每个知识空间自己声明，不再写死四元组**。

### 4.1 知识空间声明维度模型

示例（设计示意，不是现有配置格式）：

```yaml
knowledge-spaces:
  telecom-tariff:
    dimensions:
      - {name: product, type: string, required: true}
      - {name: region, type: string, required: true}
      - {name: channel, type: string, required: true}
    validity: {from: validFrom, until: validUntil}
    conflict-policy: official-same-key-different-body
    verification-profile: telecom-units

  travel-policy:
    dimensions:
      - {name: city, type: string, required: true}
      - {name: employeeLevel, type: string, required: true}
      - {name: expenseType, type: string, required: false}
    validity: {from: effectiveFrom, until: effectiveUntil}
    conflict-policy: latest-version-preferred
    verification-profile: generic
```

切片元数据从固定字段变成可校验的 map（或保留常用字段 + 扩展 map）；检索端口接收 `scope` map，ES 适配器按知识空间声明动态生成 `term`/`terms` filter。

### 4.2 AI 在条件提取中的位置

- 模型可以从问题里**建议**维度值（例如“上海” → city=上海，“正式员工” → employeeLevel=正式员工），但这些只是候选；
- 候选值必须查字典/枚举校验，或者由业务系统上下文提供可信值（CRM/客服工单上下文）；
- 无法确定必需维度时：向坐席澄清，或只做不过滤的语义检索并标注不确定性，**不能把模型猜的值当权威过滤条件**；
- 身份、权限、客户类型等安全字段只能来自服务端，模型不能生成。

### 4.3 通用查询流程

```mermaid
flowchart TD
    Q["问题"] --> A["AI 查询规划<br/>拆子问题；从文本提取候选维度值（仅候选）"]
    T["可信上下文<br/>身份 / 坐席渠道 / 地区 / CRM 工具结果"] --> V["服务端维度校验<br/>知识空间维度 schema + 字典 / 业务系统"]
    A --> V
    V -->|"缺必需维度且无法确定"| CL["向坐席澄清 或 不加硬过滤做语义检索并标记"]
    V -->|"维度齐全或部分"| D["动态生成检索条件<br/>按知识空间声明：字段 term 过滤 + 有效期 + 权限"]
    D --> R["BM25 / 向量 / 混合检索"]
    R --> P["反思：证据是否充分、适用、冲突（按该空间冲突策略）"]
    P --> G["生成 + 按空间核验配置（单位/格式/引用）"]
    G --> O["答案或拒答"]
```

### 4.4 与“结构化接口直查”的关系

真实电信系统的资费通常是结构化数据，直接查产品/计费接口更合理。通用化后应明确分工：

```mermaid
flowchart LR
    Q["坐席问题 / 上下文"] --> Router["查询路由"]
    Router -->|"精确产品码/错误码/余额/账单"| API["业务接口 / 数据库精确查询（工具）"]
    Router -->|"规则、政策、说明、经验"| RAG["文档 / Wiki / 工单 RAG"]
    API --> Judge["统一证据校验与回答组装"]
    RAG --> Judge
    Judge --> Ans["带引用回答 / 拒答 / 转人工"]
```

## 5. 演进步骤建议（本轮已完成第 2、3、5 步的主体）

1. **拆开结构化查询与文档 RAG**：产品/资费/错误码/客户状态优先作为精确查询工具；文档 RAG 聚焦规则与说明类知识。
2. **引入知识空间维度 schema（已实现）**：把适用范围从 Java 记录里的固定字段下沉为通用 `dimensions` map + 可配置维度定义；未配置空间使用开放 schema，需要严格约束的空间显式配置 `dimensions`/`required-dimensions`，不存在 LEGACY 默认 schema。
3. **通用化证据契约**：`EvidenceHit` 保留通用基础属性（id、版本、锚点、正文、权限空间、权威级别），适用范围改为 `dimensions` map；检索端口接收 map 并由后端动态构造过滤；`EvidenceBackendContract` 增加按空间维度 schema 的用例。
4. **策略可配置**：冲突策略（强冲突拒答/最新版本优先/按文档章节）、数字核验单位白名单/语言、拒答类别按空间配置。
5. **API 调整**：问答请求允许只传 question + 上下文；必需的维度由服务端校验/澄清；保留 `asOf` 可选默认当前时间。
6. **回归验证**：现有电信资费契约测试全部保留；新增差旅、HR、IT 运维三类跨领域文档用例，证明不修改核心代码即可接入。

## 6. 结论

- 固定四字段强耦合是**重构前为了实现确定性证据资格与冲突规则做的第一版建模选择**；当前已重构为通用 `dimensions` map，不再有业务字段耦合或旧字段兼容层。
- 维度值由调用方/配置/服务端提供，不是 AI 生成的；模型只负责子问题与搜索文本，不能新增/修改权威维度或 `asOf`。
- 当前仍保留在通用维度模型之外的可配置策略（冲突键/冲突策略、核验单位白名单）是后续项；实时数据仍应交给业务接口工具，而不是硬塞进文档切片。


## 7. 当前状态：通用维度模型（终审后）

> 2026-12-18 终审：主代码中已不存在 `productCode` / `region` / `channel` / `LEGACY` 硬编码字段或兼容层（除一次性 PostgreSQL 迁移脚本必须引用旧列外，且由 `MainCodeDecouplingTest` 守卫）。

### 7.1 已实现

- **通用维度值对象**：`Dimensions` 负责 key 校验（`[a-z][A-Za-z0-9_]{0,63}`，兼容 `employeeLevel`）、值 trim、拒绝空值/控制字符/NUL、值长度上限 256，返回按 key 排序的不可变 map，保证相等性、缓存键、JSON 与提示词输出确定。已删除固定的产品/地区/渠道常量、`fromLegacy` 与 legacy 字段名映射。
- **领域契约只保留 dimensions map**：`EvidenceHit`、`EvidenceQuery.Request`、`DocumentMetadata`、`RequestScope`、`CacheKey`、`AnswerTrace` 的适用范围唯一字段是 `Map<String,String> dimensions`；旧构造器、访问器（如 `productCode()`）、`LEGACY` 常量与 `fromLegacy` 已全部删除。上传/响应/轨迹 DTO 也只暴露 `dimensions` map，不再派生旧字段。
- **知识空间维度 schema**：通过 `rerag.knowledge-spaces.spaces.<space>.dimensions / required-dimensions`（以及紧凑/环境变量形式）配置。**未配置空间使用开放 `OPEN` schema**：接受任意合法维度键（包括空 map），不声明也不要求必填维度；已配置空间严格按声明维度与必填维度校验。`knowlege-spaces` 配置校验维度 key、必填为维度子集、禁止重复。
- **业务转换层 `DimensionScopeResolver`**：只读取通用 `dimensions` map（不再合并任何 legacy 字段），规范化并校验键值格式；未知维度、缺少必填维度、无效键值均返回 400。`effectiveSpaces` 只保留接受本次查询空间：开放空间始终有效，已配置空间必须声明全部查询维度并满足必填；`allowedDimensions` 为有效空间允许的维度集合。检索 `RequestScope.grantedSpaces` 只使用 `effectiveSpaces`。
- **上传/检索/推理/缓存**：`AnswerRequest` / `DocumentUploadRequest` 仅接受 `dimensions` map（`@JsonIgnoreProperties` 忽略未知属性，旧字段即使传入也不会生效）；上传与 `publishRows` 按目标空间 schema 校验（`publishRows` 即使空快照也校验非空 metadata 维度；空 map 作为结构化快照的文档级 sentinel，每行 chunk 仍逐条校验并必须满足 schema）。内存检索与 Elasticsearch（`dimensions: flattened`，动态 `dimensions.<key>` term，BM25/kNN 共用）按查询维度精确过滤；空查询维度不做维度过滤。Planner/Assessor/Retrieve/Plan 全部以服务端 `RequestScope.dimensions` 为准，**没有任何模型 product 回退**；提示词领域中性，模型不能新增维度。
- **持久化与评测**：`document_catalog` / `answer_trace` 使用 `dimensions TEXT` 存储确定性排序 JSON；API 只返回 `dimensions` map。`EvalCase/EvalDataset` JSON 只接受 `dimensions` map（旧字段会作为未知字段被拒绝）；`EvalRunner` 在配置 schema 下有效空间为空时把该用例记为 `ERROR`（错误信息说明维度不满足 schema，不执行推理图），不再回退到全部授权。
- **连接器与调试页**：
  - 业务库：`BusinessDbSourceConfig.dimensionColumns`（维度名 → 列名 Map）声明行级维度，`BusinessDbRowMapper` 每行构造 `dimensions`，缺失/null/空白维度列使该行映射失败；模板占位符不变；文档级 metadata 使用空维度 map，发布时按 schema 校验每行切片。
  - Wiki：`WikiProperties.dimensions` 为默认维度 map，`WikiPage.dimensions` 为可选页面覆盖（按 key 合并覆盖）；`HttpWikiSource` 解析页面 JSON 的 `dimensions` 对象；入库时经 `IngestService` 做 schema 校验。
  - 历史工单：`TicketProperties.dimensionColumns` + 默认 `dimensions` map，`JdbcTicketSource` 映射行级维度，`TicketImportService` 按行合并并交由 `publishRows` 做 schema 校验（批量校验失败映射为明确的导入异常）；模板不变。
  - 调试页改用通用 `dimensions` JSON 输入与展示，不再出现旧业务字段输入框。
- **验证**：`MainCodeDecouplingTest` 用词边界/正则检查主代码中不存在 bare `product`、`product*` 标识符（含 `product_code`/`productCode`）、`region`、`channel`、`LEGACY`（排除 `production/Production` 误报与迁移脚本）；全量 Maven `verify` 通过，真实 PG/ES 用例仍按环境变量跳过。

### 7.2 残余限制 / 后续项

- **冲突策略**：当前冲突判定仍是“官方证据、完整 `dimensions` map 相等、有效期重叠、正文不同、不同 chunk”；按空间配置冲突键/最新版本优先等策略仍未做。
- **数字核验**：`AnswerVerifier` 单位白名单仍偏电信/中文常见单位；按空间配置单位/语言/拒答类别仍未做。
- **连接器运维能力**：业务库/Wiki/工单已支持通用维度配置，但仍无调度入口/HTTP 触发/持久化游标；工单指纹缓存与 Wiki 删除水位为进程内实现，Wiki 删除两步操作仍非事务。
- **迁移与 ES reindex**：旧 PostgreSQL 库需手动执行 `db/migration-from-fixed-dimensions.sql`（脚本必须引用旧列来回填并删除旧列，应用不自动执行）；现有 Elasticsearch 索引需重建/reindex 为 `dimensions: flattened` 映射；旧答案缓存需清理。
- **真实环境**。后续试点已验证 PostgreSQL、ES、模型、Embedding、Rerank 与解析服务，开发与合成题成绩见[验收报告](../../evaluation/lab/GENERALIZATION.md)。企业实际语料需另外验收。
- **维度来源**：维度仍由调用方/配置/受信任服务端提供；模型不能自行新增、修改或覆盖维度与 `asOf`。
