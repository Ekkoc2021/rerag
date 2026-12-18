package com.rerag.service.wiki;

import com.rerag.common.ReragException;
import com.rerag.service.ingest.DocumentMetadata;
import com.rerag.service.ingest.DocumentVersionStore;
import com.rerag.service.ingest.IngestService;
import com.rerag.service.ingest.PublishResult;
import com.rerag.service.retrieval.Dimensions;
import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Synchronizes {@link WikiPage}s from a {@link WikiSource} into the existing ingestion and
 * version semantics. Each live page becomes one document with ID {@code <prefix>-<pageId>},
 * filename {@code <pageId>.md}, and content parsed through the configured {@code ParserClient}
 * behind {@link IngestService}. Pages are isolated: an invalid page or failed ingest is recorded
 * as a per-page error (with an {@code errorCode} taken from {@link ReragException#getCode()} or
 * the exception's simple class name) and the rest of the batch continues.
 *
 * <p><strong>Version rule (millisecond precision):</strong> the document version is deterministic
 * — the page's {@code updatedAt} in epoch milliseconds (which must be positive). Instant values
 * that differ only below one millisecond collapse to the same version; a publisher must advance
 * {@code updatedAt} by at least one millisecond when content changes. The same unchanged page
 * replays at the same version and {@link IngestService} reports {@code changed=false}, so it is
 * counted as skipped without bumping the knowledge epoch. Changed content at the same version
 * (including two updates within the same millisecond) is rejected as
 * {@code RERAG_INGEST_VERSION_CONFLICT}; content at an older timestamp is rejected as
 * {@code RERAG_INGEST_VERSION_STALE}. A higher {@code updatedAt} creates a new version that
 * supersedes the previous chunks through the normal publish path.
 *
 * <p><strong>Deletion watermark:</strong> a delete marker with {@code markerVersion =
 * updatedAt.toEpochMilli()} withdraws the latest live version through
 * {@link IngestService#withdraw(String, long)} (when present and not already withdrawn), then
 * records an empty chunk snapshot at {@code markerVersion} and marks that watermark withdrawn in
 * the {@link DocumentVersionStore}. Future live pages can republish only with
 * {@code updatedAt} millis strictly greater than the watermark: equal must be rejected as
 * {@code RERAG_INGEST_VERSION_WITHDRAWN} and lower as {@code RERAG_INGEST_VERSION_STALE}. A
 * repeated delete whose latest recorded version is the same withdrawn empty snapshot is skipped
 * without touching the epoch; a delete for a never-published page is also skipped; a stale delete
 * marker older than the latest recorded version is rejected. Withdrawal and watermark recording
 * are separate store operations and are not transactional: if withdrawal fails, the marker is not
 * recorded and the page is reported failed so the same delete can be retried, though a partial
 * withdrawal may already have removed some chunks and bumped the epoch; if recording fails after
 * a successful withdrawal, retrying the same marker completes the watermark idempotently.
 *
 * <p><strong>Scope and defaults:</strong> {@code knowledgeSpace}, {@code dimensions},
 * {@code validFrom}, {@code validUntil} and {@code trustLevel} fall back to
 * {@link WikiProperties} when absent on the page; present values override the defaults (page
 * dimensions override matching default keys) and are validated per page, including schema
 * validation during ingestion. A per-page {@code knowledgeSpace} override is treated as
 * trusted Wiki configuration (from the same trusted source that supplies the credentials), not as
 * end-user input; retrieval authorization still requires the caller to hold a grant for that
 * knowledge space. Existing knowledge-space grants are the only permission model — inherited Wiki
 * page permissions are not mapped.
 *
 * <p><strong>Per-page failure and {@code failOnPageError}:</strong> by default failures are
 * collected and the batch continues. When {@code failOnPageError} is true, the first failing page
 * aborts the batch with {@link WikiSyncException#ERROR_CODE_PAGE} preserving the original
 * exception as its cause; pages processed earlier in the same batch remain committed (no rollback
 * of already ingested or withdrawn pages), and later pages are not attempted. The source cursor
 * is not advanced or persisted by this service, so callers should retry the failed page or batch.
 *
 * <p><strong>Limitations:</strong> only the single inline-list REST contract of
 * {@link HttpWikiSource} is assumed (no attachments, detail endpoints or pagination). There is no
 * {@code DocumentCatalog} integration yet, so Wiki-synced documents are ingested and searchable
 * but not listed by the document catalog/API. There is no scheduler, HTTP trigger, persisted
 * cursor or local content-fingerprint cache; callers supply the {@code since} cursor and rely on
 * the version store's idempotent replay semantics.
 */
public final class WikiSyncService {

    private static final Pattern RESOURCE_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final WikiSource source;
    private final IngestService ingestService;
    private final DocumentVersionStore versionStore;
    private final WikiProperties properties;

    public WikiSyncService(WikiSource source, IngestService ingestService,
                           DocumentVersionStore versionStore, WikiProperties properties) {
        this.source = Objects.requireNonNull(source, "source");
        this.ingestService = Objects.requireNonNull(ingestService, "ingestService");
        this.versionStore = Objects.requireNonNull(versionStore, "versionStore");
        this.properties = Objects.requireNonNull(properties, "properties");
    }

    /** Synchronizes pages updated since {@code since}, including delete markers. */
    public SyncResult sync(Instant since) {
        return sync(since, true);
    }

    /** Synchronizes pages updated since {@code since} with explicit delete-marker handling. */
    public SyncResult sync(Instant since, boolean includeDeleted) {
        Objects.requireNonNull(since, "since");
        List<WikiPage> pages = source.fetchUpdatedSince(since, includeDeleted);
        if (pages == null) {
            throw new WikiSyncException(WikiSyncException.ERROR_CODE_RESPONSE,
                    "Wiki source returned no page list");
        }
        int synced = 0;
        int skipped = 0;
        int deleted = 0;
        int failed = 0;
        List<SyncResult.PageError> errors = new ArrayList<>();
        for (WikiPage page : pages) {
            if (page == null) {
                throw new WikiSyncException(WikiSyncException.ERROR_CODE_RESPONSE,
                        "Wiki source returned a null page");
            }
            try {
                Outcome outcome = process(page);
                switch (outcome) {
                    case SYNCED -> synced++;
                    case SKIPPED -> skipped++;
                    case DELETED -> deleted++;
                    default -> throw new IllegalStateException("Unknown outcome " + outcome);
                }
            } catch (RuntimeException failure) {
                String message = safeMessage(failure);
                if (properties.failOnPageError()) {
                    throw new WikiSyncException(WikiSyncException.ERROR_CODE_PAGE,
                            "Wiki page " + page.pageId() + " failed: " + message, failure);
                }
                failed++;
                errors.add(new SyncResult.PageError(page.pageId(), errorCode(failure), message));
            }
        }
        return new SyncResult(synced, skipped, deleted, failed, errors);
    }

    private Outcome process(WikiPage page) {
        String documentId = properties.documentIdPrefix() + "-" + page.pageId();
        if (page.deleted()) {
            return processDeleted(page, documentId);
        }
        return processLive(page, documentId);
    }

    /**
     * 处理 Wiki 删除标记。删除采用“水位线”模型：删除标记的版本号 = updatedAt 毫秒值。
     * 顺序约定：先撤回当前最新版本的所有 chunk（若尚未撤回），再记录空快照并标记该水位线已撤回。
     * 这样后续任何更新只能使用严格更大的 updatedAt 重新发布；同版本会命中 VERSION_WITHDRAWN，
     * 旧版本会命中 VERSION_STALE。重复删除同一水位线、或删除从未发布过的页面都幂等跳过。
     * 注意：withdraw、record、markWithdrawn 不是跨表事务（见类 Javadoc 的限制说明）。
     */
    private Outcome processDeleted(WikiPage page, String documentId) {
        long markerVersion = positiveVersion(page);
        OptionalLong latest = versionStore.latestVersion(documentId);
        if (latest.isEmpty()) {
            return Outcome.SKIPPED;
        }
        long latestVersion = latest.getAsLong();
        boolean latestWithdrawn = versionStore.isWithdrawn(documentId, latestVersion);
        // 已是同一水位线的空快照且标记撤回：重复删除，幂等跳过（不 bump epoch）。
        if (latestVersion == markerVersion && latestWithdrawn
                && versionStore.chunkIds(documentId, latestVersion)
                        .map(Set::isEmpty).orElse(false)) {
            return Outcome.SKIPPED;
        }
        // 删除标记比已发布版本还旧：拒绝，避免迟到的删除请求误删更新内容。
        if (markerVersion < latestVersion) {
            throw new IllegalArgumentException("Wiki delete marker for " + page.pageId()
                    + " is older than published version " + latestVersion);
        }
        if (!latestWithdrawn) {
            ingestService.withdraw(documentId, latestVersion);
        }
        // 记录空快照 + 标记撤回，建立水位线，阻止 <= markerVersion 的后续发布“复活”该文档。
        versionStore.record(documentId, markerVersion, Set.of());
        versionStore.markWithdrawn(documentId, markerVersion);
        return Outcome.DELETED;
    }

    private Outcome processLive(WikiPage page, String documentId) {
        long version = positiveVersion(page);
        if (page.content() == null || page.content().isBlank()) {
            throw new IllegalArgumentException("content must not be blank");
        }
        Map<String, String> mergedDimensions = new LinkedHashMap<>(properties.dimensions());
        if (page.dimensions() != null) {
            mergedDimensions.putAll(page.dimensions());
        }
        Map<String, String> dimensions;
        try {
            dimensions = Dimensions.of(mergedDimensions);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("dimensions: " + failure.getMessage(), failure);
        }
        DocumentMetadata metadata = new DocumentMetadata(documentId, version,
                resolveKnowledgeSpace(page), resolveTrustLevel(page), dimensions,
                page.validFrom(), page.validUntil());
        PublishResult result = ingestService.ingest(metadata, page.pageId() + ".md",
                page.content());
        return result.changed() ? Outcome.SYNCED : Outcome.SKIPPED;
    }

    private static long positiveVersion(WikiPage page) {
        long version = page.updatedAt().toEpochMilli();
        if (version <= 0) {
            throw new IllegalArgumentException(
                    "updatedAt must produce a positive version: " + page.updatedAt());
        }
        return version;
    }

    private String resolveKnowledgeSpace(WikiPage page) {
        if (page.knowledgeSpace() == null) {
            return properties.knowledgeSpace();
        }
        String value = requireNonBlankOverride(page.knowledgeSpace(), "knowledgeSpace");
        if (!RESOURCE_ID.matcher(value).matches()) {
            throw new IllegalArgumentException(
                    "knowledgeSpace must match [A-Za-z0-9_-]{1,64}: " + value);
        }
        return value;
    }

    private TrustLevel resolveTrustLevel(WikiPage page) {
        return page.trustLevel() == null ? properties.trustLevelDefault() : page.trustLevel();
    }

    private static String requireNonBlankOverride(String value, String name) {
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        if (value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(name + " must not contain NUL");
        }
        return value.strip();
    }

    private String safeMessage(RuntimeException failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) {
            message = failure.getClass().getSimpleName();
        }
        String token = properties.token();
        return token == null || token.isEmpty() ? message : message.replace(token, "***");
    }

    private static String errorCode(RuntimeException failure) {
        if (failure instanceof ReragException reragException) {
            String code = reragException.getCode();
            if (code != null && !code.isBlank()) {
                return code;
            }
        }
        return failure.getClass().getSimpleName();
    }

    private enum Outcome {
        SYNCED,
        SKIPPED,
        DELETED
    }
}
