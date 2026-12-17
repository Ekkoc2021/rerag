# ReRAG 强耦合分析与通用化设计

> 状态：本文前半部分保留重构前的强耦合分析；本轮已实现“通用维度 map + 知识空间维度 schema + 业务转换层 + 动态检索/持久化/缓存/评测”。已实现范围与残余限制见文末第 7 节。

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

当前实现适合：

- 知识能表达为“某个产品/服务在一组适用条件下有一条官方结论”；
- 适用条件稳定且可枚举（本实现假定为产品、地区、渠道、有效期）；
- 同一组合同一时间只有一条权威有效证据；
- 坐席问题能明确带上这组条件；
- 答案需要严格拒答而不是开放式创作。

它不适合直接套用的场景：

- 一份文档里混有多个产品/地区/渠道，且上传时无法拆成多个文档；
- 同一主题有多段官方说明（互补而非冲突），当前冲突规则会误判；
- 适用条件不是这四类（如目的地国家、服务类型、员工等级、卡等级、软件版本、地址）；
- 需要查询客户实时状态（余额、欠费、合约、订单、地址覆盖）而非静态知识；
- 纯自由文本知识库（当前检索要求产品编码，纯自由文本查询未支持）。

### 1.3 这些字段是 AI 生成的吗？

**不是。当前实现中，AI 不能生成权威的适用字段。**

- 问答请求：调用方通过 HTTP JSON 传入 `productCode/region/channel/asOf`；服务端 `X-User-Id` 映射出知识空间凭证（开发用）。
- 规划模型：`LlmQueryPlanner` 只生成子问题、搜索文本，以及**在服务端 scope 没有产品编码时**才可能给出产品编码；地区、渠道、生效时间在 `RetrieveNode` 中始终由服务端 `RequestScope` 覆盖，模型给的会被忽略。
- 文档上传：产品/地区/渠道/有效期来自上传请求字段，或业务库/Wiki/工单来源的配置列/默认值。
- Python 解析：只按文档结构切分，产出 id、类型、章节路径、正文、锚点；**不从正文自动抽取产品/地区/渠道**。表格的表头、表名只是拼进正文，不转为结构字段。

这是为了安全：避免模型“编一个渠道”导致查错证据。但它把“哪些字段必须成立”写死在代码里，而不是让每个知识空间自己声明。

## 2. 十个跨领域问题看当前模型够不够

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
    U["提问 JSON<br/>question + productCode + region + channel + 可选 asOf"] --> H["HTTP 头 X-User-Id"]
    H --> R["UserGrantResolver<br/>得到知识空间集合"]
    U --> S["RequestScope 固定字段<br/>productCode / region / channel / asOf / grantedSpaces"]
    R --> S
    S --> P["LlmQueryPlanner 模型调用<br/>可生成子问题/搜索语句<br/>产品码仅 scope 为空时可用；地区/渠道/时间不能改"]
    P --> V["RetrieveNode 覆盖<br/>地区/渠道/asOf 强制取服务端 scope"]
    V --> Q["EvidenceQuery(Request固定字段, grants)"]
    Q --> I["InMemory / Elasticsearch 过滤<br/>product + region + channel + grant + withdrawn + 有效期 + size"]
    I --> E["EvidenceHit 固定字段"]
    E --> C["ReflectNode/ConflictDetector<br/>同 product/region/channel/有效期重叠判官方冲突"]
    C --> G["Generate → AnswerVerifier → Finalize"]
```

字段来源一句话：

- 查询条件：调用方 HTTP 参数 + 服务端身份权限；AI 不能改地区/渠道/时间；
- 文档元数据：上传请求/连接器配置；Python 不从正文抽取；
- 当前没有“知识空间自定义维度”的机制。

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
2. **引入知识空间维度 schema**：把 `productCode/region/channel/validFrom/validUntil` 从 Java 记录里的固定字段下沉为可配置的维度定义；旧电信空间保留原配置作为兼容默认。
3. **通用化证据契约**：`EvidenceHit` 保留通用基础属性（id、版本、锚点、正文、权限空间、权威级别），适用范围改为 `dimensions` map；检索端口接收 map 并由后端动态构造过滤；`EvidenceBackendContract` 增加按空间维度 schema 的用例。
4. **策略可配置**：冲突策略（强冲突拒答/最新版本优先/按文档章节）、数字核验单位白名单/语言、拒答类别按空间配置。
5. **API 调整**：问答请求允许只传 question + 上下文；必需的维度由服务端校验/澄清；保留 `asOf` 可选默认当前时间。
6. **回归验证**：现有电信资费契约测试全部保留；新增差旅、HR、IT 运维三类跨领域文档用例，证明不修改核心代码即可接入。

## 6. 结论

- 当前强耦合是**为了实现确定性证据资格与冲突规则做的第一版建模选择**，适合作为教学/电信资费垂直切片，但不是通用 RAG 平台。
- 字段是调用方/配置/服务端提供的，不是 AI 生成的；AI 当前只能在受限位置建议产品编码，不能决定地区/渠道/时间。
- 若要支持其他场景，需要把“适用范围”从固定四元组改为**每个知识空间声明的维度模型 + 可信上下文校验 + 可配置冲突/核验策略**，并把精确实时数据交给业务接口工具，而不是硬塞进文档切片。


## 7. 本轮已实现的通用维度模型与残余限制

### 7.1 已实现

- **通用维度值对象**：`Dimensions` 负责 key 校验（`[a-z][A-Za-z0-9_]{0,63}`，兼容 `employeeLevel`）、值 trim、拒绝空值/控制字符/NUL、值长度上限 256，返回按 key 排序的不可变 map，保证相等性、缓存键、JSON 与提示词输出确定。
- **领域契约通用化**：`EvidenceHit`、`EvidenceQuery.Request`、`DocumentMetadata`、`RequestScope`、`CacheKey`、`AnswerTrace` 的规范字段改为 `Map<String,String> dimensions`；旧 `productCode/region/channel` 构造器和访问器保留为兼容层，映射到 `product/region/channel` 维度。
- **知识空间维度 schema**：`rerag.knowledge-spaces.spaces.<space>.dimensions / required-dimensions`（也支持紧凑 `rerag.knowledge-spaces.<space>.*` 与 `RERAG_KNOWLEDGE_SPACES_<SPACE>_DIMENSIONS` 环境变量风格）。未配置空间回退到 LEGACY schema `{product, region, channel}`，旧电信行为不变。配置校验维度 key、必填为维度子集、禁止重复。
- **业务转换层**：`DimensionScopeResolver` 合并 legacy 字段与 `dimensions` map（同键不一致返回 400），校验维度属于授权空间并集，计算 **effectiveSpaces**（schema 声明全部查询维度且满足必填的空间）；检索 `RequestScope.grantedSpaces` 只使用 effectiveSpaces，避免“多授权空间”绕过 schema 过滤。空维度只命中无必填维度的空间，legacy 空间仍返回 400。
- **上传/检索/推理/缓存**：`DocumentUploadRequest/AnswerRequest` 支持可选 `dimensions` map；上传与入索引（含 `publishRows` 每个结构化行切片）按目标空间 schema 校验；内存检索与 Elasticsearch（`dimensions` 为 `flattened` 字段，动态生成 `dimensions.<key>` term，BM25 与 kNN 共用）按查询维度精确过滤；空查询维度表示不做维度过滤；Planner/Assessor/Retrieve/Plan 仅在 effective schema 允许 `product` 维度时才接受模型 legacy `productCode` 回退；提示词改为领域中性“业务知识库/适用范围维度”。
- **持久化与评测**：`document_catalog` 和 `answer_trace` 改为 `dimensions TEXT`（JSON，确定性排序）；文档详情/轨迹 DTO 同时返回 `dimensions` 与兼容的 legacy 字段；新增 PostgreSQL 升级脚本 `db/migration-from-fixed-dimensions.sql`；`EvalCase/EvalDataset/EvalRunner` 支持可选 `dimensions` map 并按 effective scope 构造 `RequestScope`（新增 travel 评测用例）。

### 7.2 残余限制 / 后续项

- **连接器列配置**：Wiki、工单、业务库仍只支持 legacy `productCode/region/channel` 列/默认值，通过 `Dimensions.fromLegacy` 转换；通用 `dimensionColumns/dimensions` 配置是后续工作。legacy 文档/行写入 generic 空间会按 schema 失败关闭（400 / `IngestValidationException`）。
- **冲突策略**：已移除 `conflict-key` 假承诺配置；当前冲突判定仍是“同完整 dimensions map、有效期重叠、正文不同、不同 chunk 的官方证据”。按空间配置冲突键/最新版本优先等策略是后续项。
- **评测与提示词**：评测 JSON 已支持通用 `dimensions`，但电信样例与部分回答生成器仍沿用 legacy 字段；提示词已改为领域中性，但数字单位核验白名单仍偏电信/中文业务。
- **迁移与 ES reindex**：旧 PostgreSQL 库需手动执行 `migration-from-fixed-dimensions.sql`（PG 专用、应用不自动执行）；现有 Elasticsearch 索引需重建/reindex 为 `dimensions: flattened` 映射；旧答案缓存需清理。
- **维度值来源**：维度仍由调用方/配置/服务端提供（API 为业务转换层），AI 不能自行新增权威维度；除 legacy product 回退外，模型输出的其他维度一律忽略。
