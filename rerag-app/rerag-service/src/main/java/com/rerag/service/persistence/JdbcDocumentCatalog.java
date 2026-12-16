package com.rerag.service.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.rerag.service.ingest.DocumentCatalog;
import com.rerag.service.ingest.DocumentCatalogEntry;
import com.rerag.service.ingest.DocumentMetadata;
import com.rerag.service.persistence.entity.DocumentCatalogEntity;
import com.rerag.service.persistence.mapper.DocumentCatalogMapper;
import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * PostgreSQL-backed {@link DocumentCatalog} using MyBatis-Plus mappers. Only metadata, publication
 * time and the chunk count are stored here; the authoritative chunk ids remain in the version
 * store.
 *
 * <p>Saving is an upsert implemented as transactional UPDATE-then-INSERT, which works identically
 * on PostgreSQL and H2 in PostgreSQL mode without database-specific MERGE or ON CONFLICT syntax.
 * PostgreSQL aborts the current transaction after any failed statement, so the insert runs inside
 * a nested transaction ({@code TransactionTemplate} with {@code PROPAGATION_NESTED}) that owns a
 * JDBC savepoint; a duplicate-key race rolls back only to that savepoint and the outer transaction
 * then finishes with an UPDATE. Mapper calls participate in the same Spring transaction. The class
 * is non-final so Spring CGLIB transaction proxies can subclass it.
 *
 * <p>Text columns are TEXT and NUL characters are rejected during validation; timestamps are
 * truncated to microseconds to match the schema precision. Listing by knowledge space sorts in
 * Java with the same document-id/version comparator as the in-memory catalog, independent of
 * database collation.
 */
public class JdbcDocumentCatalog implements DocumentCatalog {

    private static final Comparator<DocumentCatalogEntry> ENTRY_ORDER = Comparator
            .comparing((DocumentCatalogEntry entry) -> entry.metadata().documentId())
            .thenComparingLong(entry -> entry.metadata().version());

    private final DocumentCatalogMapper catalogMapper;
    private final TransactionTemplate nestedTemplate;

    public JdbcDocumentCatalog(DocumentCatalogMapper catalogMapper) {
        this(catalogMapper, null);
    }

    public JdbcDocumentCatalog(DocumentCatalogMapper catalogMapper,
                               PlatformTransactionManager transactionManager) {
        this.catalogMapper = Objects.requireNonNull(catalogMapper, "catalogMapper");
        this.nestedTemplate = JdbcNestedUpsert.nestedTemplate(transactionManager);
    }

    @Override
    @Transactional
    public void save(DocumentMetadata metadata, Set<String> chunkIds, Instant updatedAt) {
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(chunkIds, "chunkIds");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (chunkIds.isEmpty()) {
            throw new IllegalArgumentException("chunkIds must not be empty");
        }
        validateMetadata(metadata);
        chunkIds.forEach(chunkId -> JdbcValidation.requireText(chunkId, "chunkId"));

        DocumentCatalogEntity entity = toEntity(metadata, chunkIds.size(), updatedAt);
        if (catalogMapper.updateCatalog(entity) == 0) {
            JdbcNestedUpsert.insertOrRetryOuterUpdate(nestedTemplate,
                    () -> catalogMapper.updateCatalog(entity),
                    () -> catalogMapper.insertCatalog(entity));
        }
    }

    @Override
    public Optional<DocumentCatalogEntry> find(String documentId, long version) {
        JdbcValidation.requireText(documentId, "documentId");
        requireVersion(version);
        DocumentCatalogEntity entity = catalogMapper.selectByVersion(documentId, version);
        return entity == null ? Optional.empty() : Optional.of(toEntry(entity));
    }

    @Override
    public Optional<DocumentCatalogEntry> latest(String documentId) {
        JdbcValidation.requireText(documentId, "documentId");
        DocumentCatalogEntity entity = catalogMapper.selectLatest(documentId);
        return entity == null ? Optional.empty() : Optional.of(toEntry(entity));
    }

    @Override
    public List<DocumentCatalogEntry> listByKnowledgeSpace(String knowledgeSpace) {
        JdbcValidation.requireText(knowledgeSpace, "knowledgeSpace");
        List<DocumentCatalogEntry> entries = new ArrayList<>(
                catalogMapper.selectByKnowledgeSpace(knowledgeSpace).stream()
                        .map(JdbcDocumentCatalog::toEntry)
                        .toList());
        entries.sort(ENTRY_ORDER);
        return List.copyOf(entries);
    }

    @Override
    public List<DocumentCatalogEntry> listByDocument(String documentId) {
        JdbcValidation.requireText(documentId, "documentId");
        return List.copyOf(catalogMapper.selectByDocument(documentId).stream()
                .map(JdbcDocumentCatalog::toEntry)
                .toList());
    }

    @Override
    public void remove(String documentId, long version) {
        JdbcValidation.requireText(documentId, "documentId");
        requireVersion(version);
        catalogMapper.delete(new LambdaQueryWrapper<DocumentCatalogEntity>()
                .eq(DocumentCatalogEntity::getDocumentId, documentId)
                .eq(DocumentCatalogEntity::getVersion, version));
    }

    private static DocumentCatalogEntity toEntity(DocumentMetadata metadata, int chunkCount,
                                                  Instant updatedAt) {
        DocumentCatalogEntity entity = new DocumentCatalogEntity();
        entity.setDocumentId(metadata.documentId());
        entity.setVersion(metadata.version());
        entity.setKnowledgeSpace(metadata.knowledgeSpace());
        entity.setTrustLevel(metadata.trustLevel().name());
        entity.setProductCode(metadata.productCode());
        entity.setRegion(metadata.region());
        entity.setChannel(metadata.channel());
        entity.setValidFrom(JdbcValidation.offsetDateTime(metadata.validFrom()));
        entity.setValidUntil(JdbcValidation.offsetDateTime(metadata.validUntil()));
        entity.setChunkCount(chunkCount);
        entity.setUpdatedAt(JdbcValidation.offsetDateTime(updatedAt));
        return entity;
    }

    private static DocumentCatalogEntry toEntry(DocumentCatalogEntity entity) {
        DocumentMetadata metadata = new DocumentMetadata(
                entity.getDocumentId(),
                entity.getVersion(),
                entity.getKnowledgeSpace(),
                TrustLevel.valueOf(entity.getTrustLevel()),
                entity.getProductCode(),
                entity.getRegion(),
                entity.getChannel(),
                JdbcValidation.instant(entity.getValidFrom()),
                JdbcValidation.instant(entity.getValidUntil()));
        return new DocumentCatalogEntry(metadata, entity.getChunkCount(),
                Objects.requireNonNull(JdbcValidation.instant(entity.getUpdatedAt()),
                        "updated_at"));
    }

    private static void validateMetadata(DocumentMetadata metadata) {
        JdbcValidation.requireText(metadata.documentId(), "documentId");
        JdbcValidation.requireText(metadata.knowledgeSpace(), "knowledgeSpace");
        if (metadata.productCode() != null) {
            JdbcValidation.requireText(metadata.productCode(), "productCode");
        }
        JdbcValidation.requireText(metadata.region(), "region");
        JdbcValidation.requireText(metadata.channel(), "channel");
    }

    private static void requireVersion(long version) {
        if (version <= 0) {
            throw new IllegalArgumentException("version must be positive");
        }
    }
}
