# ReRAG 问答数据流：问答式说明

> 状态：前文保留问答式分析与设计推演；本轮已实现通用维度 map 与知识空间 schema，实际数据流和残余限制见文末第 6 节。
>
> **读图说明**：流程图中的方框写“数据长什么样”，箭头写“哪一步把数据变成下一形态”。

---

## 1. 总览问答

### Q1：整个问答里，数据从哪里来，最后变成什么？

从一段原始问题开始，经过 8 个阶段变成“答案 + 引用 + 轨迹”或“拒答原因”。

```mermaid
flowchart TD
    A["阶段 1 原始输入<br/>问题文本 + 会话上下文<br/>坐席身份 / 渠道 / 地区 / 当前时间"]
    B["阶段 2 AI 理解<br/>子问题 + 意图 + 候选条件<br/>例：城市=上海、套餐=A、错误码=E123"]
    C["阶段 3 服务端与工具补全校验<br/>身份权限 / 知识空间维度定义 / 字典 / CRM / 资源系统 / 产品接口"]
    C1["缺必填维度且无法确定<br/>向坐席澄清，或无硬过滤检索并标注不确定"]
    D["阶段 4 可信查询条件<br/>已校验的维度过滤值 + 检索文本 或 接口参数"]
    T["阶段 5a 精确查询工具<br/>产品资费 / 错误码 / 客户余额 / 地址覆盖"]
    R["阶段 5b 文档检索<br/>BM25 / 向量 / 混合 + 维度过滤"]
    E["阶段 6 候选证据<br/>正文或结构化结果 + 出处 + 版本 + 适用范围 + 可信级别"]
    F["阶段 7 反思<br/>证据充分吗 / 适用吗 / 冲突吗<br/>不足可补查一轮"]
    G["阶段 8a 生成答案<br/>只使用合格证据，每句绑定引用"]
    H["阶段 8b 确定性核验<br/>引用存在、数字单位日期来自引用原文"]
    OK["输出<br/>答案 + 引用 + traceId + 轨迹"]
    NO["拒答或转人工<br/>原因写入结果与轨迹"]

    A --> B --> C
    C -->|"条件不全"| C1
    C -->|"条件可信"| D
    D -->|"精确数据类"| T
    D -->|"规则文档类"| R
    T --> E
    R --> E
    E --> F
    F -->|"证据充分"| G --> H
    F -->|"无依据 / 冲突 / 越权"| NO
    H -->|"通过"| OK
    H -->|"不通过"| NO
```

### Q2：每个阶段的数据形态是什么？

| 阶段 | 数据形态 | 谁产生 |
|---|---|---|
| 1 原始输入 | 自然语言问题 + 会话上下文 | 调用方 / 坐席 |
| 2 AI 理解 | 子问题文本、意图、候选维度值、候选实体 | 模型（只算候选） |
| 3 服务端补全 | 身份权限、坐席渠道/地区、产品/客户/资源接口结果 | 服务端或业务工具（权威） |
| 4 可信查询 | 校验后的过滤条件 + 检索文本 或 接口参数 | 代码 |
| 5 检索/查询 | 带出处、版本、适用范围、可信级别的候选证据 | 检索器或业务接口 |
| 6 反思 | 充分性、适用性、冲突结论；可能触发补查 | 模型给判断，代码做硬校验 |
| 7 生成 | 答案草稿 + 引用编号 | 模型（只允许用合格证据） |
| 8 核验/输出 | 答案 + 引用 + 状态/拒答原因 + traceId | 代码核验后决定 |

### Q3：问题里的文字怎么变成过滤条件？不是让 AI 直接生成吗？

AI 可以**建议**候选条件，但不能直接当权威条件。例如问题“7 月上海出差，正式员工住宿上限多少”：

```mermaid
flowchart LR
    Q["原始文本<br/>7 月上海出差，正式员工住宿上限多少"] --> AI["AI 提取候选<br/>city=上海<br/>employeeLevel=正式员工<br/>expenseType=住宿<br/>time=2026-07"]
    AI --> V["服务端校验<br/>知识空间维度 schema + 字典 / HR 系统"]
    V --> S["可信条件<br/>city=上海, employeeLevel=正式员工,<br/>expenseType=住宿, version=2026-07"]
    S --> F["检索过滤 + 查询文本"]
```

校验不通过的候选值不会进入过滤条件；身份、权限、客户属性这类安全字段只能来自服务端或业务接口。

### Q4：当前代码里这些字段是谁生成的？是 AI 生成的吗？

**不是 AI 生成的。** 当前实现：

- 问答 API：调用方直接传 `question + productCode + region + channel + asOf`；
- 权限：服务端根据 `X-User-Id` 映射出知识空间集合；
- 文档上传：上传请求里传 `productCode / region / channel / validFrom / validUntil`；
- 业务库、Wiki、工单：从配置列或来源默认值映射；
- Python 解析：只按标题、表格、段落、页码切块，**不从正文自动识别**产品/地区/渠道；
- 模型：`LlmQueryPlanner` 只生成子问题、检索文本，以及服务端没有产品编码时才允许给一个产品编码；地区、渠道、查询时间在 `RetrieveNode` 由服务端范围强制覆盖。

### Q5：为什么不都让 AI 提取，省得用户传？

错一个字段就会查错证据：模型把营业厅理解成线上，就会拿线上价回答营业厅问题。当前选择宁可查不到或拒答，也不让模型决定权威条件。代价是字段写死在代码与接口里，换领域不灵活。通用化方向是：AI 只提候选，服务端用维度 schema 和业务系统校验后再用。

### Q6：那为什么不直接把字段做成每个知识空间可配置？

这正是通用化方案。当前代码还没实现；现状是固定四字段，详见第 3 节。

---

## 2. 当前代码实际数据流

### Q7：当前代码里，一次问答的数据具体怎么走？

```mermaid
flowchart TD
    U["HTTP 请求<br/>question + productCode + region + channel + 可选 asOf<br/>Header: X-User-Id"] --> H["UserGrantResolver<br/>X-User-Id → grantedSpaces"]
    U --> S["RequestScope<br/>productCode / region / channel / asOf / grantedSpaces"]
    H --> S
    S --> P["LlmQueryPlanner（模型）<br/>输出子问题与搜索文本<br/>不再生成地区/渠道/生效时间"]
    P --> V["RetrieveNode 覆盖<br/>地区 / 渠道 / asOf 强制用 RequestScope"]
    V --> Q["EvidenceQuery<br/>固定字段 Request + grants"]
    Q --> I["InMemoryEvidenceIndex 或 ElasticsearchEvidenceIndex<br/>过滤：product + region + channel + grant<br/>+ withdrawn + validFrom<=asOf<validUntil<br/>然后才截取 size"]
    I --> E["EvidenceHit<br/>固定字段 productCode / region / channel / 有效期 / trust"]
    E --> C["ReflectNode / ConflictDetector<br/>同 product/region/channel、时间重叠、正文不同 → 官方冲突"]
    C --> G["GenerateNode → VerifyNode → FinalizeNode"]
    G --> O["AnswerResponse<br/>答案 / 引用 / 拒答原因 / traceId"]
```

### Q8：当前代码为什么强耦合？

最早示例是“A 套餐在营业厅多少钱”，为了让“证据有没有资格”可确定性测试，把适用范围固定成产品/地区/渠道/有效期；这个假设随后出现在：

| 位置 | 固定字段 |
|---|---|
| `EvidenceHit`、`EvidenceQuery.Request`、`DocumentMetadata`、`IndexedChunk` | 产品/地区/渠道/有效期 |
| 内存与 ES 检索过滤 | 产品/地区/渠道 + 有效期 |
| `ConflictDetector` | 同产品/地区/渠道 + 时间重叠 |
| `AnswerRequest` | 产品/地区/渠道必填 |
| 上传接口/连接器 | 默认必须提供产品/地区/渠道 |
| `AnswerVerifier` | 数字单位白名单偏电信/中文业务 |

### Q9：当前模型只适合什么业务？

适合：知识能表达为“某产品/服务在一组静态条件下有一条官方结论”，且条件就是产品/地区/渠道/有效期，同一组合同一时间只有一条权威有效证据。主要覆盖电信资费、部分政策规则、部分故障处理手册。

不适合直接套用：一份文档混多个适用条件；同一主题多段互补官方说明（会被当前冲突规则误判）；适用维度不是这四类；需要实时客户/资源数据；纯自由文本知识库（当前检索要求产品编码）。

---

## 3. 十个跨领域问题的数据流

### Q10：这 10 个问题分别该怎么走数据流？

```mermaid
flowchart TB
    Q1["1 电信营业厅资费"] --> API1["产品/资费接口精确查询<br/>产品 + 地区 + 渠道 + 时间"]
    Q2["2 国际漫游收费"] --> API2["漫游资费接口或规则文档<br/>产品 + 目的地国家 + 服务类型 + 有效期"]
    Q3["3 宽带可安装性 / 安装费"] --> TOOL3["资源覆盖系统工具<br/>地址 + 带宽档位"]
    Q3 --> DOC3["安装费规则/资费文档"]
    Q4["4 差旅住宿标准"] --> DOC4["制度文档检索<br/>城市 + 员工类别 + 费用类型 + 版本"]
    Q5["5 HR 年假天数"] --> DOC5["制度文档检索<br/>地区 + 雇佣类型 + 司龄/类别 + 版本"]
    Q6["6 银行白金卡费率"] --> API6["费率查询或规则文档<br/>卡等级 + 渠道/网络 + 地区 + 有效期"]
    Q7["7 IT 错误码 E123"] --> API7["错误码精确查表 + 运维文档/经验<br/>系统 + 环境 + 版本 + 错误码"]
    Q8["8 产品保修期限"] --> TOOL8["保修/产品查询（购买日期、批次）<br/>+ 保修文档（型号、地区）"]
    Q9["9 保险/医疗报销比例"] --> DOC9["条款文档检索<br/>计划 + 地区 + 机构等级 + 条款版本"]
    Q10["10 合同提前终止条款"] --> DOC10["合同/条款文档检索<br/>合同类型 + 管辖地 + 版本 + 条款类型"]
```

### Q11：电信资费问题（第 1 题）的数据流？

问：“A 套餐今天在营业厅办理多少钱？”

```mermaid
sequenceDiagram
    participant U as 坐席
    participant AI as AI 规划
    participant S as 服务端/上下文
    participant T as 产品资费接口
    participant V as 代码核验
    U->>AI: A 套餐今天在营业厅办理多少钱？
    AI-->>S: 候选：产品=A、渠道=营业厅、意图=查资费
    S->>S: 补全地区=GE、时间=今天、校验坐席权限
    S->>T: 查 A 套餐 / GE / 营业厅 / 今天的资费
    T-->>S: 结构化结果：30 GEL、生效期、版本
    S->>AI: 以该结果作为证据生成答案
    AI-->>V: “营业厅月费 30 GEL，来源：资费接口版本 V”
    V-->>U: 核验数字与来源后输出答案 + 引用
```

**当前代码差异**：还没接产品资费接口；现在是文档/业务库同步进索引后用固定字段过滤检索。

### Q12：国际漫游问题（第 2 题）的数据流？

问：“B 套餐去 A 国，流量怎么收费？”

需要的过滤维度：产品 B、**目的地国家 A**、**服务类型=数据流量**、有效期（可能还有是否开通漫游）。当前只有一个 `region` 字段，无法同时表达客户所在地区和漫游目的地，也没有服务类型字段；需要用新维度或改代码。

### Q13：宽带问题（第 3 题）的数据流？

问：“某地址能不能装 500M 宽带？安装费多少？”

```mermaid
flowchart TD
    Q["原始问题<br/>地址 + 500M + 安装费"] --> AI["AI 提取候选<br/>地址、带宽档位=500M、意图=可安装性+安装费"]
    AI --> S["服务端校验地址格式与权限"]
    S --> R["资源覆盖系统查询<br/>该地址是否支持 500M → 可/不可安装"]
    S --> D["资费/规则查询<br/>500M 安装费、设备费"]
    R --> E["合并证据<br/>覆盖结论 + 费用条款"]
    D --> E
    E --> F["反思：两项都有依据吗？"]
    F -->|"都有"| A["答案 + 引用"]
    F -->|"覆盖系统不可用"| P["说明可安装性无法确认<br/>可转人工或只回答费用"]
```

当前代码没有资源系统工具，只能回答文档里已有的费用/规则。

### Q14：差旅制度问题（第 4 题）的数据流？

问：“7 月上海出差，正式员工住宿每晚上限多少？”

```mermaid
sequenceDiagram
    participant U as 坐席
    participant AI as AI 规划
    participant S as 服务端校验
    participant R as 制度文档检索
    participant V as 生成与核验
    U->>AI: 7月上海出差，正式员工住宿上限多少？
    AI-->>S: 候选：city=上海、employeeLevel=正式员工、expenseType=住宿、time=2026-07
    S->>S: 按 travel 知识空间维度 schema 与字典校验
    S->>R: 过滤 city=上海 / employeeLevel=正式员工 / expenseType=住宿 / version=2026-07
    R-->>V: 切片：上海住宿标准，正式员工，每晚上限 600 元
    V-->>U: 反思充分 → 生成 600 元/晚 [1] → 核验数字/单位 → 输出
```

当前代码没有这些维度，只能硬编码映射到产品/地区/渠道，或改代码。

### Q15：HR 年假、银行费率、保险条款、合同条款（第 5、6、9、10 题）的共同数据流？

```mermaid
flowchart LR
    Q["问题文本"] --> AI["AI 提取候选维度值"]
    AI --> V["服务端按该知识空间维度 schema 校验"]
    V --> F["动态过滤条件 + 检索文本"]
    F --> R["文档检索 / 费率接口"]
    R --> E["证据（带版本、出处、适用范围）"]
    E --> J["反思充分性 / 适用性 / 冲突（按空间策略）"]
    J --> G["生成 + 核验"]
```

它们不同的只是“维度集合”：HR 需要地区/雇佣类型/司龄/版本；银行需要卡等级/渠道/地区/有效期；保险需要计划/地区/机构等级/版本；合同需要合同类型/管辖地/版本/条款类型。这证明维度不能写死成产品/地区/渠道/有效期。

### Q16：错误码问题（第 7 题）的数据流？

问：“生产环境 5.2 版本报错误码 E123 怎么处理？”

1. AI 提取候选：错误码=E123、环境=生产、版本=5.2、系统=某系统；
2. 服务端校验并从字典/配置确认；
3. 先按错误码**精确查表**得到含义/常见原因；
4. 再按系统/环境/版本检索运维手册和历史工单经验；
5. 合并证据，生成处理步骤，核验引用后输出。

当前错误码只在切片正文里，没有独立的精确查询字段/路径。

### Q17：客户余额、是否欠费、这个客户能不能办，怎么走？

这类不是文档知识问题，而是实时客户数据问题：

```mermaid
flowchart LR
    Q["客户余额 / 欠费 / 能否办理"] --> AI["识别意图与客户标识"]
    AI --> S["服务端权限校验"]
    S --> CRM["调用 CRM / BSS 工具<br/>余额、欠费、合约、订购关系"]
    CRM --> J["结合规则文档解释条件"]
    J --> O["回答或转人工"]
```

当前项目未接这些业务工具，不能用 RAG 切片回答个人实时状态。

---

## 4. 通用化应该怎么改

### Q18：目标通用化数据流是什么？

```mermaid
flowchart TD
    Q["问题文本"] --> A["AI 查询规划<br/>拆子问题；提取候选维度值与实体（仅候选）"]
    T["可信上下文<br/>身份、坐席渠道/地区、CRM/资源/产品工具结果"] --> V["服务端校验<br/>知识空间维度 schema + 字典 / 业务系统"]
    A --> V
    V -->|"缺必需维度且无法确定"| CL["向坐席澄清<br/>或不加硬过滤做语义检索并标记不确定"]
    V -->|"条件可信"| R{"查询路由"}
    R -->|"精确结构化数据"| T2["业务接口 / 数据库精确查询"]
    R -->|"规则、政策、说明、经验"| D["按空间维度动态生成过滤<br/>BM25 / 向量 / 混合检索"]
    T2 --> E["候选证据"]
    D --> E
    E --> F["反思：充分性 / 适用性 / 冲突（按空间策略）"]
    F -->|"充分"| G["生成 + 按空间核验配置（单位/格式/引用）"]
    F -->|"不足"| X["拒答 / 转人工"]
    G --> H["答案 + 引用 + traceId + 轨迹"]
```

### Q19：维度 schema 应长什么样？

设计示意（尚未实现）：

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

切片适用范围从固定字段变成可校验 map；检索端口接收 map，Elasticsearch 适配器按知识空间声明动态生成 `term`/`terms` 过滤条件。

### Q20：冲突、核验策略怎么支持不同领域？

- 冲突策略按知识空间配置：电信默认“同键官方不同正文拒答”；通用文档可“最新版本优先”“按文档/章节分组才比较冲突”。
- 数字核验单位白名单按空间配置：电信有 GEL/GB/元等等；其他领域可加入“晚、公里、人”等，避免合法答案被拒。
- 拒答类别按空间配置。
- 当前代码里这些是固定规则，需在通用化阶段改造。

### Q21：版本、撤回、缓存分别在数据流里起什么作用？

- 版本：证据带文档版本和来源位置，引用可追溯；
- 撤回：发布新版本时删除的行自动撤回，旧版本不再作为证据；
- 缓存：命中“已核验答案”时跳过整个推理流程；缓存键含问题、范围、权限、精确 `asOf`、知识版本、流水线版本，所以发布/撤回或同一天不同时刻不会复用旧答案。

### Q22：一句话总结这 10 个问题的数据流差异？

都是“自然语言 → AI 候选条件 → 服务端/工具校验 → 精确接口或文档检索 → 证据 → 反思 → 生成 → 核验 → 回答/拒答”。差异只在**过滤维度和数据源**：电信资费偏精确产品/时效；漫游多目的地/服务类型；宽带要资源系统；差旅/HR/保险/合同偏制度条款和版本；错误码偏精确编码。因此范围维度应由知识空间自己声明，而不是写死为产品/地区/渠道/有效期。

---

## 5. 现状与限制总结

- 当前代码只实现了“固定产品/地区/渠道/有效期 + 文档/结构化行入库 + 推理核验”的垂直切片；
- 所有字段来自调用方/配置/服务端，不由 AI 自动生成；AI 只生成子问题、检索文本和受限的产品编码建议；
- 多领域支持需要：知识空间维度 schema、可信上下文校验、可配置冲突与核验策略，以及把产品资费/客户/资源等实时数据交给业务接口工具，而不是全部塞进文档切片；
- 以上第 4 节是设计目标，尚未在代码实现。


---

## 6. 本轮已实现的通用维度数据流与残余限制

### Q23：现在一次问答的数据实际怎么走？

```mermaid
flowchart TD
    U["HTTP 请求<br/>question + 可选 dimensions map<br/>可选 legacy productCode/region/channel + asOf<br/>Header: X-User-Id"] --> H["UserGrantResolver<br/>X-User-Id → 用户授权空间集合"]
    U --> M["DimensionScopeResolver（业务转换层）<br/>合并 legacy 字段与 dimensions map（冲突 400）<br/>按授权空间 schema 校验维度/必填<br/>计算 effectiveSpaces（schema 声明全部维度且满足必填）"]
    H --> M
    M -->|"无有效空间/缺必填/未知维度"| E400["400 InvalidRequestFieldException"]
    M --> S["RequestScope<br/>dimensions / allowedDimensions / asOf / effectiveSpaces"]
    S --> P["LlmQueryPlanner（模型）<br/>子问题 + 搜索文本<br/>仅当 effective schema 允许 product 时才可回退 productCode<br/>其他模型维度/时间全部忽略"]
    P --> V["RetrieveNode / PlanNode<br/>强制用 scope.dimensions 与 asOf 覆盖; 按 allowedDimensions 判断 product 回退"]
    V --> Q["EvidenceQuery(Request 通用 dimensions map, effectiveSpaces)"]
    Q --> I["InMemory 或 Elasticsearch<br/>逐查询维度精确过滤（空 map 不做维度过滤）<br/>+ effectiveSpaces + withdrawn + validFrom<=asOf<validUntil<br/>ES 使用 dimensions flattened + dimensions.&lt;key&gt; term"]
    I --> EH["EvidenceHit<br/>通用 dimensions map + 版本/有效期/trust"]
    EH --> C["ReflectNode / ConflictDetector<br/>scope 每个维度必须匹配; 官方证据同完整 dimensions map + 时间重叠 + 正文不同 → CONFLICT"]
    C --> G["GenerateNode → VerifyNode → FinalizeNode"]
    G --> O["AnswerResponse + traceId<br/>AnswerTrace 记录实际检索 effectiveSpaces 与 dimensions"]
```

### Q24：上传文档的数据流有什么变化？

- 上传请求可只传 `dimensions` map（例如 `{"city":"Tbilisi","employeeLevel":"gold"}`），legacy `productCode/region/channel` 变为可选；
- `DimensionScopeResolver.resolveForUpload` 用目标知识空间 schema 校验未知维度与必填维度；`IngestService`（解析文档与 `publishRows` 结构化行）再次按 `schemaFor(knowledgeSpace)` 校验每个切片的维度后才发布；
- 未配置空间使用 LEGACY schema `{product, region, channel}`，旧上传请求/测试行为不变；generic 空间中的 legacy Wiki/工单行会因未知维度/缺必填失败关闭。

### Q25：缓存、持久化和迁移需要注意什么？

- 缓存键包含规范化问题、effectiveSpaces、排序后的 dimensions map、精确 `asOf`、知识版本、流水线版本；不同 city/employeeLevel 不会互相命中。
- `document_catalog` / `answer_trace` 已改为 `dimensions TEXT` 存储有序 JSON；API DTO 同时暴露 `dimensions` 与由它派生的 legacy `productCode/region/channel`。
- PostgreSQL 存量库需手动执行 `rerag-service/src/main/resources/db/migration-from-fixed-dimensions.sql`；Elasticsearch 需重建/reindex 为新 `dimensions: flattened` 映射；旧缓存需清空。应用启动不自动迁移。

### Q26：还有哪些没做？

- Wiki/工单/业务库连接器仍只支持 legacy `productCode/region/channel` 列配置（已标注限制，通用列配置为后续工作）。
- 冲突策略仍固定为“同完整 dimensions map 的官方证据冲突”；`conflict-key` 配置已移除以避免假承诺，按空间配置冲突策略为后续项。
- 提示词已去掉电信业务措辞，但 AnswerVerifier 的单位白名单仍偏电信/中文业务；评测已支持通用 `dimensions` 样例，但历史电信数据集仍是 legacy 字段。
- 模型仍不能新增权威维度；除 schema 允许的 legacy product 回退外，模型提供的其他维度不会被接受。
