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

CREATE TABLE IF NOT EXISTS document_version (
    document_id TEXT NOT NULL,
    version BIGINT NOT NULL,
    withdrawn BOOLEAN NOT NULL,
    recorded_at TIMESTAMP(6) WITH TIME ZONE,
    PRIMARY KEY (document_id, version)
);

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

CREATE TABLE IF NOT EXISTS document_catalog (
    document_id TEXT NOT NULL,
    version BIGINT NOT NULL,
    knowledge_space TEXT NOT NULL,
    trust_level TEXT NOT NULL,
    product_code TEXT,
    region TEXT NOT NULL,
    channel TEXT NOT NULL,
    valid_from TIMESTAMP(6) WITH TIME ZONE,
    valid_until TIMESTAMP(6) WITH TIME ZONE,
    chunk_count INTEGER NOT NULL,
    updated_at TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    PRIMARY KEY (document_id, version)
);

CREATE INDEX IF NOT EXISTS idx_document_catalog_space
    ON document_catalog (knowledge_space);

-- answer_trace.knowledge_spaces stores the sorted knowledge-space names as a JSON array text.
CREATE TABLE IF NOT EXISTS answer_trace (
    trace_id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL,
    knowledge_spaces TEXT NOT NULL,
    question TEXT NOT NULL,
    product_code TEXT,
    region TEXT NOT NULL,
    channel TEXT NOT NULL,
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

CREATE INDEX IF NOT EXISTS idx_answer_trace_user
    ON answer_trace (user_id);

CREATE INDEX IF NOT EXISTS idx_answer_trace_created
    ON answer_trace (created_at);
