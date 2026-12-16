package com.rerag.service.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.rerag.service.ingest.DocumentVersionStore;
import com.rerag.service.persistence.entity.DocumentVersionChunkEntity;
import com.rerag.service.persistence.mapper.DocumentVersionChunkMapper;
import com.rerag.service.persistence.mapper.DocumentVersionMapper;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * PostgreSQL-backed {@link DocumentVersionStore} implemented with MyBatis-Plus mappers and
 * portable SQL that also runs on H2 in PostgreSQL compatibility mode.
 *
 * <p>A recorded version owns one {@code document_version} row plus one
 * {@code document_version_chunk} row per chunk id. Recording replaces the whole snapshot inside one
 * transaction: the version row is created or its {@code recorded_at} is refreshed without clearing
 * {@code withdrawn}, old chunk rows are deleted, and the new chunk rows are batch-inserted. Any
 * failure rolls back the replacement so a partial snapshot is never visible.
 *
 * <p>Identifier columns use TEXT, and NUL characters are rejected during validation before any
 * statement runs, so validation matches what PostgreSQL can store. Timestamps are truncated to
 * microseconds before binding because the schema stores microsecond precision.
 *
 * <p>PostgreSQL aborts the current transaction after any failed statement. The update-then-insert
 * upsert therefore retries inside a nested transaction using a JDBC savepoint
 * ({@code TransactionTemplate} with {@code PROPAGATION_NESTED}); a duplicate-key failure rolls back
 * only to that savepoint, leaving the outer transaction usable, and the outer transaction then
 * finishes with an UPDATE. Mapper calls participate in the same Spring-managed transaction. When
 * constructed without a transaction manager the adapter falls back to a direct insert/retry for
 * standalone use.
 *
 * <p>{@code recorded_at} is nullable: marking an unrecorded version withdrawn inserts a
 * withdrawal-only row (NULL {@code recorded_at}), keeping it distinct from a version recorded with
 * an empty chunk snapshot. Snapshot and latest-version queries ignore withdrawal-only rows.
 *
 * <p>The instance is intentionally non-final and its transactional methods are public and
 * overridable so Spring's default CGLIB proxying works in a Boot application.
 */
public class JdbcDocumentVersionStore implements DocumentVersionStore {

    private final DocumentVersionMapper versionMapper;
    private final DocumentVersionChunkMapper chunkMapper;
    private final Clock clock;
    private final TransactionTemplate nestedTemplate;

    public JdbcDocumentVersionStore(DocumentVersionMapper versionMapper,
                                    DocumentVersionChunkMapper chunkMapper) {
        this(versionMapper, chunkMapper, Clock.systemUTC(), null);
    }

    public JdbcDocumentVersionStore(DocumentVersionMapper versionMapper,
                                    DocumentVersionChunkMapper chunkMapper,
                                    PlatformTransactionManager transactionManager) {
        this(versionMapper, chunkMapper, Clock.systemUTC(), transactionManager);
    }

    public JdbcDocumentVersionStore(DocumentVersionMapper versionMapper,
                                    DocumentVersionChunkMapper chunkMapper, Clock clock) {
        this(versionMapper, chunkMapper, clock, null);
    }

    public JdbcDocumentVersionStore(DocumentVersionMapper versionMapper,
                                    DocumentVersionChunkMapper chunkMapper, Clock clock,
                                    PlatformTransactionManager transactionManager) {
        this.versionMapper = Objects.requireNonNull(versionMapper, "versionMapper");
        this.chunkMapper = Objects.requireNonNull(chunkMapper, "chunkMapper");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.nestedTemplate = JdbcNestedUpsert.nestedTemplate(transactionManager);
    }

    @Override
    @Transactional
    public void record(String documentId, long version, Set<String> chunkIds) {
        JdbcValidation.requireText(documentId, "documentId");
        requireVersion(version);
        Objects.requireNonNull(chunkIds, "chunkIds");
        Set<String> snapshot = new HashSet<>(chunkIds);
        snapshot.forEach(chunkId -> JdbcValidation.requireText(chunkId, "chunkId"));

        OffsetDateTime recordedAt = JdbcValidation.offsetDateTime(clock.instant());
        if (versionMapper.updateRecordedAt(documentId, version, recordedAt) == 0) {
            JdbcNestedUpsert.insertOrRetryOuterUpdate(nestedTemplate,
                    () -> versionMapper.updateRecordedAt(documentId, version, recordedAt),
                    () -> versionMapper.insertVersion(documentId, version, false, recordedAt));
        }
        chunkMapper.delete(new LambdaQueryWrapper<DocumentVersionChunkEntity>()
                .eq(DocumentVersionChunkEntity::getDocumentId, documentId)
                .eq(DocumentVersionChunkEntity::getVersion, version));
        if (!snapshot.isEmpty()) {
            chunkMapper.insertBatch(documentId, version, snapshot);
        }
    }

    @Override
    public Optional<Set<String>> chunkIds(String documentId, long version) {
        JdbcValidation.requireText(documentId, "documentId");
        requireVersion(version);
        if (versionMapper.countRecorded(documentId, version) == 0) {
            return Optional.empty();
        }
        return Optional.of(queryChunkIds(documentId, version));
    }

    @Override
    public Optional<Set<String>> chunkIdsBefore(String documentId, long version) {
        JdbcValidation.requireText(documentId, "documentId");
        requireVersion(version);
        Long previous = versionMapper.selectVersionBefore(documentId, version);
        return previous == null
                ? Optional.empty()
                : Optional.of(queryChunkIds(documentId, previous));
    }

    @Override
    public OptionalLong latestVersion(String documentId) {
        JdbcValidation.requireText(documentId, "documentId");
        Long latest = versionMapper.selectLatestVersion(documentId);
        return latest == null ? OptionalLong.empty() : OptionalLong.of(latest);
    }

    @Override
    @Transactional
    public void markWithdrawn(String documentId, long version) {
        JdbcValidation.requireText(documentId, "documentId");
        requireVersion(version);
        if (versionMapper.updateWithdrawn(documentId, version) == 0) {
            JdbcNestedUpsert.insertOrRetryOuterUpdate(nestedTemplate,
                    () -> versionMapper.updateWithdrawn(documentId, version),
                    () -> versionMapper.insertVersion(documentId, version, true, null));
        }
    }

    @Override
    public boolean isWithdrawn(String documentId, long version) {
        JdbcValidation.requireText(documentId, "documentId");
        requireVersion(version);
        return versionMapper.countWithdrawn(documentId, version) > 0;
    }

    private Set<String> queryChunkIds(String documentId, long version) {
        return Set.copyOf(chunkMapper.selectChunkIds(documentId, version));
    }

    private static void requireVersion(long version) {
        if (version <= 0) {
            throw new IllegalArgumentException("version must be positive");
        }
    }
}
