package com.rerag.boot.api;

import com.rerag.service.ingest.DocumentCatalogEntry;
import com.rerag.service.ingest.DocumentMetadata;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Maps catalog entries onto the public wire shapes. A listing keeps only the latest recorded
 * version of each document, ordered by document id; the internal chunk-id snapshot is never
 * exposed, only its count.
 */
public final class DocumentResponseMapper {

    public DocumentUploadResponse toUploadResponse(DocumentMetadata metadata, int chunkCount) {
        return new DocumentUploadResponse(metadata.documentId(), metadata.version(), chunkCount);
    }

    public DocumentDetailResponse toDetail(DocumentCatalogEntry entry) {
        DocumentMetadata metadata = entry.metadata();
        return new DocumentDetailResponse(metadata.documentId(), metadata.version(),
                metadata.knowledgeSpace(), metadata.trustLevel().name(), metadata.dimensions(),
                metadata.productCode(), metadata.region(), metadata.channel(),
                metadata.validFrom(), metadata.validUntil(), entry.chunkCount(),
                entry.updatedAt());
    }

    public DocumentListResponse toList(List<DocumentCatalogEntry> entries) {
        Map<String, DocumentCatalogEntry> latestByDocument = new TreeMap<>();
        for (DocumentCatalogEntry entry : entries) {
            latestByDocument.merge(entry.metadata().documentId(), entry,
                    (left, right) -> left.metadata().version() >= right.metadata().version()
                            ? left : right);
        }
        List<DocumentSummaryResponse> documents = latestByDocument.values().stream()
                .map(entry -> new DocumentSummaryResponse(entry.metadata().documentId(),
                        entry.metadata().version(), entry.chunkCount(), entry.updatedAt()))
                .toList();
        return new DocumentListResponse(documents);
    }
}
