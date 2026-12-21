# ReRAG 上下文管理实现计划

> 状态：Phase 1 / Phase 2 / Phase 3 已实现，全量 Java 测试 1347（0 失败，73 个真实 PG/ES 用例跳过）。设计见 `docs/architecture/ReRAG-上下文管理设计.md`（含第三方 HTTP 契约与配置）。回环假服务验证；真实 PostgreSQL/ES/模型网关/第三方服务仍待联调。
>
> 依据：`docs/architecture/ReRAG-上下文管理设计.md`
> 约束：无 `conversationId` 的现有单轮问答行为必须保持兼容；模型不能生成/修改 `dimensions` 或权限；历史上下文不能作为证据被引用。

## 里程碑

### Phase 1：会话存储、API、维度继承、最近窗口上下文、问题改写、缓存键与 Trace

1. **会话领域模型与存储端口**（rerag-service，`com.rerag.service.conversation`）
   - `Conversation`（conversationId、userId、title、lastDimensions Map、lastSeq、status、createdAt、updatedAt、version）
   - `ConversationMessage`（messageId、conversationId、seq、role USER/ASSISTANT、content、dimensions、asOf、outcome、refusalReason、citationsJson、traceId、requestId、tokenEstimate、createdAt）
   - `ConversationSummary`（conversationId、coveredThroughSeq、summary、strategy、modelVersion、tokenCount、updatedAt）
   - 端口 `ConversationStore`：createConversation、findById、appendUserMessage/appendAssistantMessage（或 appendTurn 原子分配 seq）、listMessages(conversationId, afterSeq, limit)、findByIdempotent(conversationId, requestId)、getSummary/saveSummary、delete/archive。
   - `ConversationMessageRole` enum。
   - 内存实现 `InMemoryConversationStore`（按会话分组、单调 seq、版本乐观校验、不可变返回）。
   - 共享契约测试 `ConversationStoreContract` + 内存测试；后续 JDBC 实现继承。

2. **MyBatis-Plus PostgreSQL 持久化**
   - `schema-postgresql.sql` 增加 conversation / conversation_message / conversation_summary 三表（对齐设计文档第 4 节），索引与唯一约束。
   - entity + mapper（`ConversationEntity/Mapper`, `ConversationMessageEntity/Mapper`, `ConversationSummaryEntity/Mapper`）。
   - `JdbcConversationStore` 实现端口，事务内分配 seq（乐观锁 version + 唯一索引），时间戳截断微秒，NUL 校验走 `JdbcValidation`。
   - H2 PostgreSQL 模式测试；真实 PG 测试由 `RERAG_PG_URL` 控制（可复用现有门控约定，跳过不影响默认构建）。
   - 自动装配：`rerag.persistence.mode=jdbc` 时注册 JdbcConversationStore，否则内存实现；`@ConditionalOnMissingBean` 允许替换。

3. **维度继承与 Session Scope**
   - `ConversationService`：创建会话、查消息、删除（校验 owner，否则 404 `RERAG_CONVERSATION_NOT_FOUND`）。
   - `RequestScope`/`AnswerRequestMapper` 支持：请求 dimensions 为空时使用会话 lastDimensions；非空时与会话值合并（请求覆盖）；统一走 `DimensionScopeResolver` 校验并回写 lastDimensions；授权空间变化后旧维度不合法返回 400。
   - 需要把 `AnswerService` 拆出可复用的入口流程：单轮（无 conversationId）路径保持原样；多轮路径先做会话解析再复用现有缓存/推理/响应逻辑。

4. **Context 抽象与最近窗口组装**
   - `com.rerag.service.context`：
     - `ContextSource` enum、`ContextItem`、`ContextBundle` 记录（按设计 3.2）。
     - `TokenEstimator`（CharBasedTokenEstimator 默认：CJK 1 字符≈1 token，ASCII 约 4 字符≈1 token；可替换）。
     - `ContextAssembler`：合并 recent messages + summary + 可选 recalled/外部贡献，去重、排序、按 token 预算裁剪、生成 `contextFingerprint`（SHA-256 对入选 item 的 id/source/seq/摘要版本/provider 稳定排序）。
     - `ContextRenderer`：使用 `PromptText` 转义并渲染分区文本。
     - `ContextProperties`（`rerag.context.*`：enabled、mode、recent-window-messages、recent-window-tokens、summary-trigger-tokens、summary-max-tokens、total-max-tokens、recall-enabled、recall-top-k、recall-max-tokens、rewrite-enabled、cache-degraded-results、external.*）。
   - Phase 1 组装仅包含 `RECENT` 消息（User/Assistant 内容脱敏后）；`ContextBundle` 的 degraded 等字段预留。

5. **问题改写 QueryRewriter**
   - 端口 `QueryRewriter` → `RewrittenQuery(standaloneQuestion, strategy, degraded)`。
   - `LlmQueryRewriter` 使用 Spring AI ChatClient + BeanOutputConverter 严格 JSON `{"standaloneQuestion": "..."}`；提示词中性、数据分隔符 `PromptText` 转义、只允许输出问题文本；空/超长/格式错误/传输错误回退原问题（`degraded=true`，不阻断回答；传输错误是否抛由实现定义并测试）。
   - 自动配置：有 ChatClient 时提供 bean，缺失时提供 passthrough（原问题）实现；`rerag.context.rewrite-enabled=false` 时 passthrough。
   - Phase 1 不改变推理图：改写后问题作为 `ReasoningRequest.question` 传入现有 `ReasoningGraph`。

6. **AnswerService / API 集成**
   - `AnswerRequest` 增加可选 `conversationId`、`requestId`；现有 `question/dimensions/asOf` 不变。
   - `POST /api/v1/conversations`（创建，返回 conversationId/createdAt）、`GET /api/v1/conversations/{id}/messages`、`DELETE /api/v1/conversations/{id}`（可选）。
   - `AnswerService` 多轮流程：会话归属校验 → 维度继承 → 加载并组装最近窗口上下文 → 改写问题 → 缓存键（无会话旧键；有会话键含 conversationId + contextFingerprint + 改写后问题）→ 推理图（改写后问题）→ 响应 → 写用户/助手消息 → 写 trace/metrics（新增字段）。
   - `AnswerResponse` 增加可选 conversationId、messageId（兼容旧 JSON）；缓存命中时仍记录助手消息/trace。
   - 会话 owner 不匹配/不存在：404（新错误码 `RERAG_CONVERSATION_NOT_FOUND`）；`ApiExceptionHandler` 映射。
   - 消息内容落库前 PII 脱敏（`PiiRedactor`）并按配置长度截断。
   - 幂等：`requestId` 命中已完成回合时返回已有助手消息/结果（可选实现，至少唯一索引防重）。

7. **测试（Phase 1）**
   - 内存与 H2/JDBC ConversationStore 契约测试、seq 单调/并发/幂等。
   - 多轮端到端（MockMvc + 脚本化模型/或脚本 QueryRewriter 替身）：第一轮问“A 套餐营业厅多少钱”，第二轮“那线上呢？”（或带维度继承）能改写并引用对应证据；无 conversationId 单轮行为与旧测试全部通过。
   - 会话归属：他人查询/续聊 404；无身份 403。
   - 维度继承：省略 dimensions 用会话值；合并请求值；授权空间收缩后不合法 -> 400。
   - 缓存：conversationId + contextFingerprint 变化时 miss；相同上下文/改写问题命中；降级不缓存。
   - Trace：conversationId/turn/改写前后问题/上下文元数据字段存在，PII 脱敏，TraceResponse 白名单更新测试。
   - 历史不作为证据：历史消息含数字但本轮无证据 -> REFUSED。

### Phase 2：上下文压缩与重新召回

8. **压缩策略**
   - `ContextCompressor` 端口：`CompressedContext compress(CompressRequest)`。
   - `SlidingWindowCompressor`（默认）：按 token 预算保留最近消息，不拆单条消息。
   - `LlmSummaryCompressor`：增量摘要 `covered_through_seq` 之后的消息（严格 JSON：summary 文本 + 可选 topics/entities；不含证据引用），模型输出校验/长度限制；失败回退滑窗并标记 degraded；摘要存 `conversation_summary`（strategy/modelVersion/tokenCount）。
   - `NoopContextCompressor` 用于测试/关闭。
   - 配置：summary 触发阈值、summary-max-tokens；上下文超预算时裁剪顺序 recent→summary→recalled→external（当前问题永远保留）。
   - 自动装配与降级指标。

9. **重新召回上下文**
   - `ContextRetriever` 端口：`List<ContextItem> recall(conversationId, userId, query, topK)`。
   - 本地实现 `DbContextRetriever`：按 conversationId + userId 查询历史消息内容匹配（`ILIKE`/简单关键词，参数化防注入），topK + token 上限；可选 ES 实现留接口。
   - `ContextAssembler` 集成：召回项 source=RECALLED，去重 recent，低优先级参与预算裁剪；仅作改写上下文，不进入证据/引用。
   - 召回失败记录指标并继续（不阻断）。

10. **测试（Phase 2）**
    - 滑窗/摘要超预算裁剪；增量摘要只覆盖新增区间；摘要格式错误/失败回退；摘要模型输出不进入证据。
    - 长会话：早期消息被窗口淘汰后，当前问题提到其中的实体时通过 recall 找回并改写正确。
    - 历史数字不作为证据的拒答测试。
    - 评测数据集支持 `turns` 多轮（如设计 8.3）；补多轮评测用例。

### Phase 3：第三方上下文/压缩/召回兼容

11. **ContextProvider SPI 与兼容适配**
    - 端口 `ContextProvider`：`ContextBundle load(LoadContextRequest)`、`void appendTurn(TurnRecord)`、`Optional<ConversationSummary> compact(CompactRequest)`；默认 `LocalContextProvider`（组合本地 store + assembler + compressor + retriever）。
    - `ExternalContextProvider`：通过可配置 HTTP 接口（`rerag.context.external.base-url`、超时、api-key 脱敏）定义最小 JSON 契约（load/append/compact/recall 可选），把外部条目映射为 `ContextItem(EXTERNAL)`；非 2xx/超时/非法响应 -> 标记降级或失败回退。
    - `HybridContextProvider`：本地为权威（先写本地），加载时合并本地与外部（按优先级/预算），外部失败降级本地并置 `degraded=true`。
    - 配置 `rerag.context.mode=local|external|hybrid` + provider 选择；`@ConditionalOnMissingBean` 允许业务自定义。
    - 契约测试：所有 provider 共用 `ContextProviderContract`（至少覆盖 load 形状、appendTurn 写入、外部失败降级、会话隔离、预算裁剪）；第三方 HTTP 适配器用回环假服务测试请求与错误映射。
    - 第三方压缩器 `RemoteContextCompressor` 实现 `ContextCompressor`，失败回退本地滑窗。

12. **文档与验收**
    - 更新 README、总体设计、教学文档中接口/配置说明（新增会话 API、`rerag.context.*`、多轮行为）。
    - 全量 `mvn verify`（JDK21、阿里云 settings、隔离 .m2），保持现有测试全部通过；新增测试覆盖设计第 11 节验收标准。

## 关键文件（预计）

- service：`conversation/*`、`context/*`、`config/ContextProperties.java`、`config/ContextWiringConfig.java`、`observ/AnswerTrace.java`、`cache/CacheKey.java`、`reasoning/RequestScope.java`（如需）
- boot：`api/AnswerRequest.java`、`AnswerRequestMapper.java`、`AnswerService.java`、`AnswerResponse.java`、`AnswerResponseMapper.java`、新增 `ConversationController/ConversationService/...`、`ApiExceptionHandler.java`、`TraceResponse.java`
- persistence：`schema-postgresql.sql`、conversation entities/mappers/`JdbcConversationStore`、`InMemoryConversationStore`
- tests：契约测试、集成测试、fake HTTP 服务
