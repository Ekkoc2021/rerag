-- Persistent schema for the document version journal, document catalog and answer traces.
-- Standard SQL types and CREATE ... IF NOT EXISTS keep this script valid in PostgreSQL and in
-- H2 running in PostgreSQL compatibility mode.
--
-- Free-form and identifier text uses TEXT so the application never publishes an index update and
-- then fails on a hidden column-length limit. NUL characters are rejected by the application
-- validation layer because standard PostgreSQL text cannot store them.
--
-- document_version.recorded_at is NULL only for a withdrawal-only marker: marking an unrecorded
-- version withdrawn records the withdrawn flag without inventing a chunk snapshot or a version.

-- 文档版本主表：每个 (document_id, version) 一行。
-- withdrawn=true 表示该版本已撤回；recorded_at 为 NULL 仅表示“只记录撤回标记、从未记录过快照”的占位行。
CREATE TABLE IF NOT EXISTS document_version (
    document_id TEXT NOT NULL,
    version BIGINT NOT NULL,
    withdrawn BOOLEAN NOT NULL,
    recorded_at TIMESTAMP(6) WITH TIME ZONE,
    PRIMARY KEY (document_id, version)
);

-- 某个版本身份下的 chunk id 快照：用于新版本发布后算出“消失的 chunk”并撤回，以及撤回时定位到具体 chunk。
-- 外键级联删除：删除 document_version 行时同步清理其 chunk 快照。
CREATE TABLE IF NOT EXISTS document_version_chunk (
    document_id TEXT NOT NULL,
    version BIGINT NOT NULL,
    chunk_id TEXT NOT NULL,
    PRIMARY KEY (document_id, version, chunk_id),
    CONSTRAINT fk_document_version_chunk_version
        FOREIGN KEY (document_id, version)
        REFERENCES document_version (document_id, version)
        ON DELETE CASCADE
);

-- 文档目录/元数据快照：chunk_count 是发布当时写入的切片数量（不是撤回后的实时可答数量），
-- dimensions 列保存 DimensionsJson 编码后的通用维度 JSON（键按字典序，空对象表示无维度）。
CREATE TABLE IF NOT EXISTS document_catalog (
    document_id TEXT NOT NULL,
    version BIGINT NOT NULL,
    knowledge_space TEXT NOT NULL,
    trust_level TEXT NOT NULL,
    dimensions TEXT NOT NULL,
    valid_from TIMESTAMP(6) WITH TIME ZONE,
    valid_until TIMESTAMP(6) WITH TIME ZONE,
    chunk_count INTEGER NOT NULL,
    updated_at TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    PRIMARY KEY (document_id, version)
);

-- 按知识空间列出文档目录时使用（列表查询过滤 knowledge_space）。
CREATE INDEX IF NOT EXISTS idx_document_catalog_space
    ON document_catalog (knowledge_space);

-- 回答轨迹表：只记录关联信息与公开结果，不保存答案正文、证据正文或密钥。
-- knowledge_spaces 存排序后的空间名 JSON 数组文本；dimensions 存 DimensionsJson 编码的通用维度 JSON；
-- question 已经过 PII 脱敏与长度截断（见 AnswerTrace）。
-- answer_trace.knowledge_spaces stores the sorted knowledge-space names as a JSON array text.
CREATE TABLE IF NOT EXISTS answer_trace (
    trace_id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL,
    knowledge_spaces TEXT NOT NULL,
    question TEXT NOT NULL,
    dimensions TEXT NOT NULL,
    as_of TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    outcome TEXT NOT NULL,
    refusal_reason TEXT,
    degraded BOOLEAN NOT NULL,
    rounds INTEGER NOT NULL,
    cached BOOLEAN NOT NULL,
    citation_count INTEGER NOT NULL,
    duration_millis BIGINT NOT NULL,
    created_at TIMESTAMP(6) WITH TIME ZONE NOT NULL
);

-- 供按用户 / 创建时间查询与周转使用。
CREATE INDEX IF NOT EXISTS idx_answer_trace_user
    ON answer_trace (user_id);

CREATE INDEX IF NOT EXISTS idx_answer_trace_created
    ON answer_trace (created_at);
