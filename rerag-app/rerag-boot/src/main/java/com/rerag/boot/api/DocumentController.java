package com.rerag.boot.api;

import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Non-streaming document upload, inspection and withdrawal endpoints.
 *
 * <p>This management API is opt-in through {@code rerag.document-api.enabled=true}; absent or
 * false means the routes are not registered at all. Disabled therefore answers 404 (the feature is
 * absent), not 503 (the feature exists but a dependency is down).
 */
@RestController
@RequestMapping(path = "/api/v1", produces = MediaType.APPLICATION_JSON_VALUE)
@ConditionalOnProperty(prefix = "rerag.document-api", name = "enabled", havingValue = "true")
public class DocumentController {

    private final DocumentCatalogService documentCatalogService;

    public DocumentController(DocumentCatalogService documentCatalogService) {
        this.documentCatalogService = documentCatalogService;
    }

    /**
     * Publishes one version. A repeated identical version/content upload is idempotent in effect
     * but still returns 201 so a client can retry it unchanged; a changed body at the same version
     * returns 409 through the ingest exception mapping.
     */
    @PostMapping(path = "/knowledge-bases/{knowledgeBaseId}/documents",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<DocumentUploadResponse> upload(
            @RequestHeader(name = "X-User-Id", required = false) String userId,
            @PathVariable("knowledgeBaseId") String knowledgeBaseId,
            @Valid @RequestBody DocumentUploadRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(documentCatalogService.upload(userId, knowledgeBaseId, request));
    }

    @GetMapping("/knowledge-bases/{knowledgeBaseId}/documents")
    public DocumentListResponse list(
            @RequestHeader(name = "X-User-Id", required = false) String userId,
            @PathVariable("knowledgeBaseId") String knowledgeBaseId) {
        return documentCatalogService.list(userId, knowledgeBaseId);
    }

    @GetMapping("/documents/{documentId}")
    public DocumentDetailResponse get(
            @RequestHeader(name = "X-User-Id", required = false) String userId,
            @PathVariable("documentId") String documentId,
            @RequestParam(name = "version", required = false) Long version) {
        return documentCatalogService.get(userId, documentId, version);
    }

    @DeleteMapping("/documents/{documentId}")
    public ResponseEntity<Void> withdraw(
            @RequestHeader(name = "X-User-Id", required = false) String userId,
            @PathVariable("documentId") String documentId,
            @RequestParam(name = "version", required = false) Long version) {
        documentCatalogService.withdraw(userId, documentId, version);
        return ResponseEntity.noContent().build();
    }
}
