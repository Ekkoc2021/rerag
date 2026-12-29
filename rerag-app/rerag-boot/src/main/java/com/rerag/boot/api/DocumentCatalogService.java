package com.rerag.boot.api;

import com.rerag.service.ingest.DocumentCatalog;
import com.rerag.service.ingest.DocumentCatalogEntry;
import com.rerag.service.ingest.DocumentMetadata;
import com.rerag.service.ingest.IngestService;
import com.rerag.service.ingest.IngestTooLargeException;
import com.rerag.service.ingest.IngestValidationException;
import com.rerag.service.ingest.PublishResult;
import com.rerag.service.persistence.PersistenceValidationException;
import java.time.Clock;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Orchestrates the document HTTP use cases over the existing {@link IngestService} and a
 * {@link DocumentCatalog}. The controller stays thin; this class owns authorization and the
 * publish/catalog/withdraw ordering.
 *
 * <p>Authorization rules:
 *
 * <ul>
 *   <li>A missing or empty identity is always 403, like the answer API.</li>
 *   <li>Upload and listing name the knowledge space in the path, so a caller without that grant
 *       receives 403; the space is public in the request already.</li>
 *   <li>Single-document reads and deletes resolve the document's space from the catalog first.
 *       A document that is absent and one that exists in an ungranted space both return 404, so
 *       these endpoints never reveal that a document exists elsewhere.</li>
 * </ul>
 *
 * <p>Deletion rules: a delete without a version removes the whole document, withdrawing every
 * catalogued version and removing every entry. A versioned delete removes only that version, but a
 * request to delete the latest version while earlier versions remain is rejected with 409 so a
 * shared chunk cannot be tombstoned and silently break the earlier versions.
 *
 * <p>Known limitations (not implemented in this iteration): the catalog's {@code chunkCount} is
 * the count at publication time, not a live count after a partial withdrawal; there is no deletion
 * audit trail beyond the version store's withdrawn marker; and concurrent uploads of the same
 * document are not locked, so the catalog's space/conflict checks and the publish are not atomic.
 *
 * <p>A catalog failure after publishing a new version rolls that version back, but shared chunks
 * already replaced by the new version cannot be restored automatically; a higher version is
 * required. An idempotent replay reports {@code changed=false} and is never rolled back.
 */
public final class DocumentCatalogService {

    private static final int MAX_PDF_BYTES = 2 * 1024 * 1024;
    private static final int MAX_PDF_BASE64_LENGTH = 4 * ((MAX_PDF_BYTES + 2) / 3);

    private final IngestService ingestService;
    private final DocumentCatalog catalog;
    private final UserGrantResolver userGrantResolver;
    private final DocumentRequestMapper requestMapper;
    private final DocumentResponseMapper responseMapper;
    private final Clock clock;

    public DocumentCatalogService(IngestService ingestService, DocumentCatalog catalog,
                                  UserGrantResolver userGrantResolver,
                                  DocumentRequestMapper requestMapper,
                                  DocumentResponseMapper responseMapper, Clock clock) {
        this.ingestService = ingestService;
        this.catalog = catalog;
        this.userGrantResolver = Objects.requireNonNull(userGrantResolver, "userGrantResolver");
        this.requestMapper = Objects.requireNonNull(requestMapper, "requestMapper");
        this.responseMapper = Objects.requireNonNull(responseMapper, "responseMapper");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Parses, publishes and catalogues one document version. */
    public DocumentUploadResponse upload(String userId, String knowledgeBaseId,
                                         DocumentUploadRequest request) {
        return upload(userId, knowledgeBaseId, request, com.rerag.service.ingest.ChunkStrategy.STRUCTURED, null);
    }

    public DocumentUploadResponse upload(String userId, String knowledgeBaseId,
            DocumentUploadRequest request, com.rerag.service.ingest.ChunkStrategy strategy,
            com.rerag.service.retrieval.EmbeddingProvider provider) {
        requireIngestion();
        Set<String> grantedSpaces = grantedSpaces(userId);
        String knowledgeSpace = knowledgeSpace(knowledgeBaseId);
        requireSpaceGrant(grantedSpaces, knowledgeSpace);

        DocumentMetadata metadata = requestMapper.toMetadata(knowledgeSpace, request);
        try {
            requireNoSpaceConflict(metadata);
        } catch (PersistenceValidationException failure) {
            throw new InvalidIngestionRequestException();
        }

        PublishResult published;
        try {
            if (isBinaryFilename(request.filename())) {
                published = ingestService.ingestPdf(metadata, request.filename(),
                        decodePdfContent(request));
            } else {
                published = strategy == com.rerag.service.ingest.ChunkStrategy.STRUCTURED
                        ? ingestService.ingest(metadata, request.filename(), textContent(request))
                        : ingestService.ingest(metadata, request.filename(), textContent(request), strategy, provider);
            }
        } catch (IngestTooLargeException failure) {
            throw new DocumentTooLargeException();
        } catch (IngestValidationException | PersistenceValidationException failure) {
            // Only explicit input-policy failures become 400. Index/version conflicts are typed
            // IngestException values and keep their 409/404 mapping; programming errors stay 500.
            throw new InvalidIngestionRequestException();
        }
        try {
            catalog.save(metadata, published.chunkIds(), clock.instant());
        } catch (PersistenceValidationException failure) {
            if (published.changed()) {
                rollbackPublishedVersion(metadata, failure);
            }
            throw new InvalidIngestionRequestException();
        } catch (RuntimeException failure) {
            if (published.changed()) {
                // Only roll back evidence this request actually wrote. An idempotent replay was
                // already live before the request and must survive a catalog failure.
                rollbackPublishedVersion(metadata, failure);
            }
            throw new DocumentCatalogUnavailableException(failure);
        }
        return responseMapper.toUploadResponse(metadata, published.chunkIds().size());
    }

    /** Keep unauthorized documents indistinguishable from missing ones in version history. */
    public List<DocumentDetailResponse> versions(String userId, String documentId) {
        var spaces = grantedSpaces(userId);
        var versions = catalog.listByDocument(documentId).stream()
                .filter(entry -> spaces.contains(entry.metadata().knowledgeSpace()))
                .map(responseMapper::toDetail)
                .sorted(java.util.Comparator.comparingLong(DocumentDetailResponse::version).reversed())
                .toList();
        if (versions.isEmpty()) throw new DocumentNotFoundException(documentId);
        return versions;
    }

    /** Lists the latest version of every document in a granted knowledge space. */
    public DocumentListResponse list(String userId, String knowledgeBaseId) {
        requireIngestion();
        Set<String> grantedSpaces = grantedSpaces(userId);
        String knowledgeSpace = knowledgeSpace(knowledgeBaseId);
        requireSpaceGrant(grantedSpaces, knowledgeSpace);
        return responseMapper.toList(catalog.listByKnowledgeSpace(knowledgeSpace));
    }

    /** Returns one version, or the latest when {@code version} is null. */
    public DocumentDetailResponse get(String userId, String documentId, Long version) {
        requireIngestion();
        Set<String> grantedSpaces = grantedSpaces(userId);
        rejectNul(documentId, "documentId");
        requirePositiveVersion(version);
        return responseMapper.toDetail(visibleEntry(grantedSpaces, documentId, version));
    }

    /**
     * Deletes one version, or the whole document when {@code version} is null. Deleting the latest
     * version while earlier versions remain is a conflict; delete the whole document instead.
     */
    public void withdraw(String userId, String documentId, Long version) {
        requireIngestion();
        Set<String> grantedSpaces = grantedSpaces(userId);
        rejectNul(documentId, "documentId");
        requirePositiveVersion(version);

        Set<String> withdrawalSpaces = userGrantResolver.withdrawalSpaces(userId.strip(), documentId);
        List<DocumentCatalogEntry> entries = catalog.listByDocument(documentId);
        if (entries.isEmpty()) {
            throw new DocumentNotFoundException(documentId);
        }
        for (DocumentCatalogEntry entry : entries) {
            requireEntryGrant(grantedSpaces, documentId, entry);
            requireEntryGrant(withdrawalSpaces, documentId, entry);
        }
        if (version == null) {
            withdrawWholeDocument(documentId, entries);
            return;
        }

        DocumentCatalogEntry target = entries.stream()
                .filter(entry -> entry.metadata().version() == version)
                .findFirst()
                .orElseThrow(() -> new DocumentNotFoundException(documentId));
        long latestVersion = entries.stream()
                .mapToLong(entry -> entry.metadata().version())
                .max()
                .orElseThrow(() -> new DocumentNotFoundException(documentId));
        if (target.metadata().version() == latestVersion && entries.size() > 1) {
            throw new DocumentHasEarlierVersionsException(documentId, version);
        }
        ingestService.withdraw(documentId, version);
        catalog.remove(documentId, version);
    }

    private void withdrawWholeDocument(String documentId, List<DocumentCatalogEntry> entries) {
        List<DocumentCatalogEntry> newestFirst = entries.stream()
                .sorted(Comparator.comparingLong(
                        (DocumentCatalogEntry entry) -> entry.metadata().version()).reversed())
                .toList();
        for (DocumentCatalogEntry entry : newestFirst) {
            ingestService.withdraw(documentId, entry.metadata().version());
        }
        for (DocumentCatalogEntry entry : entries) {
            catalog.remove(documentId, entry.metadata().version());
        }
    }

    private void requireNoSpaceConflict(DocumentMetadata metadata) {
        for (DocumentCatalogEntry entry : catalog.listByDocument(metadata.documentId())) {
            if (!entry.metadata().knowledgeSpace().equals(metadata.knowledgeSpace())) {
                throw new DocumentSpaceConflictException(metadata.documentId());
            }
        }
    }

    private void rollbackPublishedVersion(DocumentMetadata metadata, RuntimeException failure) {
        try {
            ingestService.withdraw(metadata.documentId(), metadata.version());
        } catch (RuntimeException rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
        }
    }

    private DocumentCatalogEntry visibleEntry(Set<String> grantedSpaces, String documentId,
                                              Long version) {
        Optional<DocumentCatalogEntry> found = version == null
                ? catalog.latest(documentId)
                : catalog.find(documentId, version);
        return found.filter(entry -> grantedSpaces.contains(entry.metadata().knowledgeSpace()))
                .orElseThrow(() -> new DocumentNotFoundException(documentId));
    }

    private static void requireEntryGrant(Set<String> grantedSpaces, String documentId,
                                          DocumentCatalogEntry entry) {
        if (!grantedSpaces.contains(entry.metadata().knowledgeSpace())) {
            throw new DocumentNotFoundException(documentId);
        }
    }

    private Set<String> grantedSpaces(String userId) {
        return userGrantResolver.resolve(userId)
                .filter(spaces -> !spaces.isEmpty())
                .orElseThrow(() -> new UserNotAuthorizedException(
                        "The request identity has no granted knowledge spaces"));
    }

    private static String knowledgeSpace(String knowledgeBaseId) {
        rejectNul(knowledgeBaseId, "knowledgeBaseId");
        return knowledgeBaseId == null ? "" : knowledgeBaseId.trim();
    }

    private static void rejectNul(String value, String field) {
        if (value != null && value.indexOf('\0') >= 0) {
            throw new InvalidRequestFieldException(field, "must not contain NUL");
        }
    }

    private static void requireSpaceGrant(Set<String> grantedSpaces, String knowledgeSpace) {
        if (!grantedSpaces.contains(knowledgeSpace)) {
            throw new UserNotAuthorizedException(
                    "The request identity is not granted the requested knowledge space");
        }
    }

    private static boolean isBinaryFilename(String filename) {
        if (filename == null) {
            return false;
        }
        String name = filename.substring(Math.max(filename.lastIndexOf('/'),
                filename.lastIndexOf('\\')) + 1);
        int dot = name.lastIndexOf('.');
        return dot >= 0 && java.util.Set.of(".pdf", ".png", ".jpg", ".jpeg")
                .contains(name.substring(dot).toLowerCase(java.util.Locale.ROOT));
    }

    private static String textContent(DocumentUploadRequest request) {
        requireExactlyOneContent(request);
        if (request.contentBase64() != null) {
            throw new InvalidRequestFieldException("content",
                    "must be provided for text uploads");
        }
        return request.content();
    }

    private static byte[] decodePdfContent(DocumentUploadRequest request) {
        requireExactlyOneContent(request);
        if (request.contentBase64() == null) {
            throw new InvalidRequestFieldException("contentBase64",
                    "is required for PDF or image uploads");
        }
        String encoded = request.contentBase64();
        if (encoded.length() > MAX_PDF_BASE64_LENGTH) {
            throw new DocumentTooLargeException();
        }
        if (encoded.isBlank()) {
            throw new InvalidRequestFieldException("contentBase64", "must not be blank");
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException failure) {
            throw new InvalidRequestFieldException("contentBase64", "must be valid Base64");
        }
        if (!Base64.getEncoder().encodeToString(decoded).equals(encoded)) {
            throw new InvalidRequestFieldException("contentBase64", "must be valid Base64");
        }
        if (decoded.length > MAX_PDF_BYTES) {
            throw new DocumentTooLargeException();
        }
        return decoded;
    }

    private static void requireExactlyOneContent(DocumentUploadRequest request) {
        boolean hasContent = request.content() != null;
        boolean hasContentBase64 = request.contentBase64() != null;
        if (hasContent == hasContentBase64) {
            throw new InvalidRequestFieldException("content",
                    "exactly one of content or contentBase64 must be provided");
        }
    }

    private static void requirePositiveVersion(Long version) {
        if (version != null && version <= 0) {
            throw new InvalidRequestFieldException("version", "must be positive");
        }
    }

    private void requireIngestion() {
        if (ingestService == null || catalog == null) {
            throw new IngestionUnavailableException();
        }
    }
}
