-- PostgreSQL upgrade for conversation context management (Phase 1 + 2).
-- Fresh databases use schema-postgresql.sql directly; run this script manually for existing
-- databases. Every statement is idempotent.
--
-- answer_trace gains the multi-turn correlation and context metadata columns.
ALTER TABLE answer_trace
    ADD COLUMN IF NOT EXISTS conversation_id TEXT;

ALTER TABLE answer_trace
    ADD COLUMN IF NOT EXISTS message_id TEXT;

ALTER TABLE answer_trace
    ADD COLUMN IF NOT EXISTS turn_seq BIGINT;

ALTER TABLE answer_trace
    ADD COLUMN IF NOT EXISTS rewritten_question TEXT;

ALTER TABLE answer_trace
    ADD COLUMN IF NOT EXISTS context_strategy TEXT;

ALTER TABLE answer_trace
    ADD COLUMN IF NOT EXISTS summary_version TEXT;

ALTER TABLE answer_trace
    ADD COLUMN IF NOT EXISTS context_item_count INTEGER;

ALTER TABLE answer_trace
    ADD COLUMN IF NOT EXISTS context_tokens INTEGER;

ALTER TABLE answer_trace
    ADD COLUMN IF NOT EXISTS context_degraded BOOLEAN;

ALTER TABLE answer_trace
    ADD COLUMN IF NOT EXISTS rewrite_degraded BOOLEAN;

-- Bounded JSON array of recalled message sequence numbers (for example [1,5]); NULL for
-- single-turn traces.
ALTER TABLE answer_trace
    ADD COLUMN IF NOT EXISTS recalled_seqs TEXT;

-- Optional index for looking up traces belonging to one conversation.
CREATE INDEX IF NOT EXISTS idx_answer_trace_conversation
    ON answer_trace (conversation_id);

-- conversation_message stores the SHA-256 request fingerprint used to reject a reused requestId
-- with a different payload.
ALTER TABLE conversation_message
    ADD COLUMN IF NOT EXISTS request_hash TEXT;
