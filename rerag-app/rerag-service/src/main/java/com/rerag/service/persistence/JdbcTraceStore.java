package com.rerag.service.persistence;

import com.rerag.service.observ.AnswerTrace;
import com.rerag.service.observ.TraceStore;
import com.rerag.service.persistence.entity.AnswerTraceEntity;
import com.rerag.service.persistence.mapper.AnswerTraceMapper;
import com.rerag.service.retrieval.DimensionsJson;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * PostgreSQL-backed {@link TraceStore} using MyBatis-Plus mappers, with bounded retention.
 *
 * <p>{@code knowledge_spaces} is stored as a JSON array of strings (for example
 * {@code ["private","retail"]}) in a TEXT column; strings are JSON-escaped so spaces containing
 * quotes, commas or control characters round-trip. Other free text such as the question also uses
 * TEXT, and NUL characters are rejected during validation. Timestamps are truncated to
 * microseconds before binding to match the schema precision.
 *
 * <p>Retention keeps at most {@code maxRows} traces (default {@value #DEFAULT_MAX_ROWS}) ordered by
 * {@code created_at} then {@code trace_id}; older rows are deleted after each save in the same
 * transaction. Note that this is a deliberate persistent-store limitation compared with the
 * in-memory insertion-order map: retention follows {@code created_at} (so replacing a trace with a
 * newer {@code created_at} moves its eviction position) rather than the original insertion order.
 * The table is indexed by {@code trace_id} (primary key), {@code user_id} and {@code created_at}.
 *
 * <p>PostgreSQL aborts the current transaction after any failed statement. The update-then-insert
 * upsert therefore runs the insert inside a nested transaction using a JDBC savepoint
 * ({@code TransactionTemplate} with {@code PROPAGATION_NESTED}); a duplicate-key failure rolls back
 * only to that savepoint, leaving the outer transaction usable, and the outer transaction then
 * finishes with an UPDATE. Mapper calls participate in the same Spring transaction.
 *
 * <p>The instance is intentionally non-final with public, overridable transactional methods so
 * Spring's default CGLIB proxying works in a Boot application.
 */
public class JdbcTraceStore implements TraceStore {

    public static final int DEFAULT_MAX_ROWS = 10_000;

    private final AnswerTraceMapper traceMapper;
    private final int maxRows;
    private final TransactionTemplate nestedTemplate;

    public JdbcTraceStore(AnswerTraceMapper traceMapper) {
        this(traceMapper, DEFAULT_MAX_ROWS, null);
    }

    public JdbcTraceStore(AnswerTraceMapper traceMapper, int maxRows) {
        this(traceMapper, maxRows, null);
    }

    public JdbcTraceStore(AnswerTraceMapper traceMapper,
                          PlatformTransactionManager transactionManager) {
        this(traceMapper, DEFAULT_MAX_ROWS, transactionManager);
    }

    public JdbcTraceStore(AnswerTraceMapper traceMapper, int maxRows,
                          PlatformTransactionManager transactionManager) {
        this.traceMapper = Objects.requireNonNull(traceMapper, "traceMapper");
        if (maxRows <= 0) {
            throw new IllegalArgumentException("maxRows must be positive");
        }
        this.maxRows = maxRows;
        this.nestedTemplate = JdbcNestedUpsert.nestedTemplate(transactionManager);
    }

    @Override
    @Transactional
    public void save(AnswerTrace trace) {
        Objects.requireNonNull(trace, "trace");
        validateTrace(trace);
        AnswerTraceEntity entity = toEntity(trace);
        if (traceMapper.updateTrace(entity) == 0) {
            JdbcNestedUpsert.insertOrRetryOuterUpdate(nestedTemplate,
                    () -> traceMapper.updateTrace(entity),
                    () -> traceMapper.insert(entity));
        }
        // 保留策略：save 后在同一事务中按 created_at、trace_id 排序删除超出 maxRows 的最旧行。
        traceMapper.deleteBeyondRetention(maxRows);
    }

    @Override
    public Optional<AnswerTrace> find(String traceId) {
        Objects.requireNonNull(traceId, "traceId");
        JdbcValidation.rejectNulIfPresent(traceId, "traceId");
        return Optional.ofNullable(traceMapper.selectById(traceId))
                .map(JdbcTraceStore::toTrace);
    }

    private static void validateTrace(AnswerTrace trace) {
        JdbcValidation.rejectNulIfPresent(trace.traceId(), "traceId");
        JdbcValidation.rejectNulIfPresent(trace.userId(), "userId");
        for (String space : trace.knowledgeSpaces()) {
            JdbcValidation.rejectNulIfPresent(space, "knowledgeSpace");
        }
        JdbcValidation.rejectNulIfPresent(trace.question(), "question");
        for (Map.Entry<String, String> dimension : trace.dimensions().entrySet()) {
            JdbcValidation.rejectNulIfPresent(dimension.getKey(), "dimension key");
            JdbcValidation.rejectNulIfPresent(dimension.getValue(),
                    "dimension " + dimension.getKey());
        }
        JdbcValidation.rejectNulIfPresent(trace.outcome(), "outcome");
        JdbcValidation.rejectNulIfPresent(trace.refusalReason(), "refusalReason");
        JdbcValidation.rejectNulIfPresent(trace.conversationId(), "conversationId");
        JdbcValidation.rejectNulIfPresent(trace.messageId(), "messageId");
        JdbcValidation.rejectNulIfPresent(trace.rewrittenQuestion(), "rewrittenQuestion");
        JdbcValidation.rejectNulIfPresent(trace.contextStrategy(), "contextStrategy");
        JdbcValidation.rejectNulIfPresent(trace.summaryVersion(), "summaryVersion");
    }

    private static AnswerTraceEntity toEntity(AnswerTrace trace) {
        AnswerTraceEntity entity = new AnswerTraceEntity();
        entity.setTraceId(trace.traceId());
        entity.setUserId(trace.userId());
        entity.setKnowledgeSpaces(encodeKnowledgeSpaces(trace.knowledgeSpaces()));
        entity.setQuestion(trace.question());
        entity.setDimensions(DimensionsJson.encode(trace.dimensions()));
        entity.setAsOf(JdbcValidation.offsetDateTime(trace.asOf()));
        entity.setOutcome(trace.outcome());
        entity.setRefusalReason(trace.refusalReason());
        entity.setDegraded(trace.degraded());
        entity.setRounds(trace.rounds());
        entity.setCached(trace.cached());
        entity.setCitationCount(trace.citationCount());
        entity.setDurationMillis(trace.durationMillis());
        entity.setCreatedAt(JdbcValidation.offsetDateTime(trace.createdAt()));
        entity.setConversationId(trace.conversationId());
        entity.setMessageId(trace.messageId());
        entity.setTurnSeq(trace.turnSeq());
        entity.setRewrittenQuestion(trace.rewrittenQuestion());
        entity.setContextStrategy(trace.contextStrategy());
        entity.setSummaryVersion(trace.summaryVersion());
        entity.setContextItemCount(trace.contextItemCount());
        entity.setContextTokens(trace.contextTokens());
        entity.setContextDegraded(trace.contextDegraded());
        entity.setRewriteDegraded(trace.rewriteDegraded());
        entity.setRecalledSeqs(encodeRecalledSeqs(trace.recalledSeqs()));
        return entity;
    }

    private static AnswerTrace toTrace(AnswerTraceEntity entity) {
        return new AnswerTrace(
                entity.getTraceId(),
                entity.getUserId(),
                decodeKnowledgeSpaces(entity.getKnowledgeSpaces()),
                entity.getQuestion(),
                DimensionsJson.decode(entity.getDimensions()),
                Objects.requireNonNull(JdbcValidation.instant(entity.getAsOf()), "as_of"),
                entity.getOutcome(),
                entity.getRefusalReason(),
                Boolean.TRUE.equals(entity.getDegraded()),
                entity.getRounds(),
                Boolean.TRUE.equals(entity.getCached()),
                entity.getCitationCount(),
                entity.getDurationMillis(),
                Objects.requireNonNull(JdbcValidation.instant(entity.getCreatedAt()),
                        "created_at"),
                entity.getConversationId(),
                entity.getMessageId(),
                entity.getTurnSeq(),
                entity.getRewrittenQuestion(),
                entity.getContextStrategy(),
                entity.getSummaryVersion(),
                entity.getContextItemCount(),
                entity.getContextTokens(),
                entity.getContextDegraded(),
                entity.getRewriteDegraded(),
                decodeRecalledSeqs(entity.getRecalledSeqs()));
    }

    private static String encodeRecalledSeqs(List<Long> seqs) {
        if (seqs == null) {
            return null;
        }
        StringBuilder json = new StringBuilder("[");
        for (int index = 0; index < seqs.size(); index++) {
            if (index > 0) {
                json.append(',');
            }
            json.append(seqs.get(index));
        }
        return json.append(']').toString();
    }

    private static List<Long> decodeRecalledSeqs(String json) {
        if (json == null) {
            return null;
        }
        String trimmed = json.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) {
            throw new IllegalArgumentException("Malformed recalled_seqs JSON");
        }
        String inner = trimmed.substring(1, trimmed.length() - 1).strip();
        if (inner.isEmpty()) {
            return List.of();
        }
        String[] parts = inner.split(",");
        List<Long> seqs = new ArrayList<>(parts.length);
        for (String part : parts) {
            try {
                seqs.add(Long.parseLong(part.strip()));
            } catch (NumberFormatException failure) {
                throw new IllegalArgumentException("Malformed recalled_seqs JSON", failure);
            }
        }
        return List.copyOf(seqs);
    }

    private static String encodeKnowledgeSpaces(List<String> spaces) {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < spaces.size(); i++) {
            if (i > 0) {
                json.append(',');
            }
            appendJsonString(json, spaces.get(i));
        }
        return json.append(']').toString();
    }

    private static void appendJsonString(StringBuilder json, String value) {
        json.append('"');
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            switch (character) {
                case '"' -> json.append("\\\"");
                case '\\' -> json.append("\\\\");
                case '\b' -> json.append("\\b");
                case '\f' -> json.append("\\f");
                case '\n' -> json.append("\\n");
                case '\r' -> json.append("\\r");
                case '\t' -> json.append("\\t");
                default -> appendJsonCharacter(json, character);
            }
        }
        json.append('"');
    }

    private static void appendJsonCharacter(StringBuilder json, char character) {
        if (character < 0x20) {
            json.append(String.format(Locale.ROOT, "\\u%04x", (int) character));
        } else {
            json.append(character);
        }
    }

    private static List<String> decodeKnowledgeSpaces(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        JsonCursor cursor = new JsonCursor(json);
        cursor.skipWhitespace();
        cursor.expect('[');
        cursor.skipWhitespace();
        List<String> spaces = new ArrayList<>();
        if (cursor.peek() == ']') {
            cursor.advance();
            cursor.finish();
            return List.of();
        }
        while (true) {
            cursor.skipWhitespace();
            spaces.add(cursor.readString());
            cursor.skipWhitespace();
            char separator = cursor.next();
            if (separator == ']') {
                break;
            }
            if (separator != ',') {
                throw new IllegalArgumentException("Malformed knowledge_spaces JSON");
            }
        }
        cursor.finish();
        return List.copyOf(spaces);
    }

    private static final class JsonCursor {

        private final String text;
        private int index;

        private JsonCursor(String text) {
            this.text = text;
        }

        private void skipWhitespace() {
            while (index < text.length() && Character.isWhitespace(text.charAt(index))) {
                index++;
            }
        }

        private char peek() {
            if (index >= text.length()) {
                throw new IllegalArgumentException("Malformed knowledge_spaces JSON");
            }
            return text.charAt(index);
        }

        private char next() {
            char value = peek();
            index++;
            return value;
        }

        private void expect(char expected) {
            if (next() != expected) {
                throw new IllegalArgumentException("Malformed knowledge_spaces JSON");
            }
        }

        private void advance() {
            index++;
        }

        private void finish() {
            skipWhitespace();
            if (index != text.length()) {
                throw new IllegalArgumentException("Malformed knowledge_spaces JSON");
            }
        }

        private String readString() {
            expect('"');
            StringBuilder value = new StringBuilder();
            while (true) {
                char character = next();
                if (character == '"') {
                    return value.toString();
                }
                if (character == '\\') {
                    value.append(readEscape());
                } else {
                    value.append(character);
                }
            }
        }

        private char readEscape() {
            char escape = next();
            return switch (escape) {
                case '"' -> '"';
                case '\\' -> '\\';
                case '/' -> '/';
                case 'b' -> '\b';
                case 'f' -> '\f';
                case 'n' -> '\n';
                case 'r' -> '\r';
                case 't' -> '\t';
                case 'u' -> readUnicodeEscape();
                default -> throw new IllegalArgumentException("Malformed knowledge_spaces JSON");
            };
        }

        private char readUnicodeEscape() {
            if (index + 4 > text.length()) {
                throw new IllegalArgumentException("Malformed knowledge_spaces JSON");
            }
            String hex = text.substring(index, index + 4);
            index += 4;
            try {
                return (char) Integer.parseInt(hex, 16);
            } catch (NumberFormatException failure) {
                throw new IllegalArgumentException("Malformed knowledge_spaces JSON", failure);
            }
        }
    }
}
