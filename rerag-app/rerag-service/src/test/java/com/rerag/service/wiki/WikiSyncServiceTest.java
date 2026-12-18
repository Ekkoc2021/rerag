package com.rerag.service.wiki;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.cache.InMemoryKnowledgeEpoch;
import com.rerag.service.config.KnowledgeSpaceProperties;
import com.rerag.service.config.KnowledgeSpaceProperties.SpaceDefinition;
import com.rerag.service.config.KnowledgeSpaceSchemaRegistry;
import com.rerag.service.ingest.IngestException;
import com.rerag.service.ingest.IngestService;
import com.rerag.service.ingest.InMemoryDocumentVersionStore;
import com.rerag.service.ingest.ParsedChunk;
import com.rerag.service.ingest.ParserClient;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.InMemoryEvidenceIndex;
import com.rerag.service.retrieval.TrustLevel;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class WikiSyncServiceTest {

    private static final Instant UPDATED = Instant.parse("2026-01-02T03:04:05.123Z");
    private static final Instant UPDATED_LATER = UPDATED.plusSeconds(1);
    private static final Instant T10 = Instant.parse("2026-01-02T10:00:00Z");
    private static final Instant T11 = Instant.parse("2026-01-02T11:00:00Z");
    private static final Instant T12 = Instant.parse("2026-01-02T12:00:00Z");
    private static final Instant T12_01 = Instant.parse("2026-01-02T12:01:00Z");
    private static final Instant T12_01_0001 = Instant.parse("2026-01-02T12:01:00.0001Z");
    private static final Instant T12_01_0009 = Instant.parse("2026-01-02T12:01:00.0009Z");
    private static final Instant VALID_FROM = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant VALID_UNTIL = Instant.parse("2027-01-01T00:00:00Z");
    private static final Instant AS_OF = Instant.parse("2026-02-01T00:00:00Z");
    private static final String SECRET = "secret-wiki-token";

    private InMemoryEvidenceIndex index;
    private InMemoryDocumentVersionStore store;
    private InMemoryKnowledgeEpoch epoch;
    private StubWikiSource source;
    private AtomicReference<String> lastFilename;
    private AtomicInteger parserCalls;
    private IngestService ingestService;
    private WikiSyncService service;

    @BeforeEach
    void setUp() {
        index = new InMemoryEvidenceIndex();
        store = new InMemoryDocumentVersionStore();
        epoch = new InMemoryKnowledgeEpoch();
        source = new StubWikiSource();
        lastFilename = new AtomicReference<>();
        parserCalls = new AtomicInteger();
        ParserClient parser = (documentId, filename, content) -> {
            parserCalls.incrementAndGet();
            lastFilename.set(filename);
            return List.of(new ParsedChunk(chunkIdFor(content), "PARAGRAPH", List.of(),
                    content, "L1-L1"));
        };
        KnowledgeSpaceSchemaRegistry registry = KnowledgeSpaceSchemaRegistry.fromProperties(
                new KnowledgeSpaceProperties(Map.of("retail", new SpaceDefinition(
                        List.of("product", "region", "channel"),
                        List.of("product", "region", "channel")))));
        ingestService = new IngestService(parser, index, store, epoch, registry);
        service = new WikiSyncService(source, ingestService, store, defaultProperties());
    }

    @Test
    void syncCreatesDocumentSearchableThroughInMemoryIndex() {
        String content = "# A plan\nmonthly 30 GEL";
        source.pages = List.of(livePage("pricing", content, UPDATED));

        SyncResult result = service.sync(Instant.EPOCH);

        assertThat(result).isEqualTo(new SyncResult(1, 0, 0, 0, List.of()));
        assertThat(source.lastSince).isEqualTo(Instant.EPOCH);
        assertThat(source.lastIncludeDeleted).isTrue();
        assertThat(lastFilename.get()).isEqualTo("pricing.md");
        long version = UPDATED.toEpochMilli();
        String expectedChunkId = "wiki-pricing:" + chunkIdFor(content);
        assertThat(store.latestVersion("wiki-pricing")).hasValue(version);
        assertThat(store.chunkIds("wiki-pricing", version).orElseThrow())
                .containsExactly(expectedChunkId);
        assertThat(epoch.current()).isEqualTo(1);
        assertThat(search("A", "GE", "shop", Set.of("retail"), AS_OF))
                .singleElement().satisfies(hit -> {
                    assertThat(hit.chunkId()).isEqualTo(expectedChunkId);
                    assertThat(hit.documentVersion()).isEqualTo(version);
                    assertThat(hit.text()).isEqualTo(content);
                    assertThat(hit.dimensions()).containsEntry("product", "A")
                            .containsEntry("region", "GE").containsEntry("channel", "shop");
                    assertThat(hit.validFrom()).isNull();
                    assertThat(hit.validUntil()).isNull();
                    assertThat(hit.trust()).isEqualTo(TrustLevel.OFFICIAL);
                });
        assertThat(search("A", "GE", "shop", Set.of("other"), AS_OF)).isEmpty();
    }

    @Test
    void secondSyncOfUnchangedPageIsSkippedWithoutBumpingEpoch() {
        String content = "# A plan";
        source.pages = List.of(livePage("pricing", content, UPDATED));
        service.sync(Instant.EPOCH);
        long epochAfterFirst = epoch.current();

        SyncResult replay = service.sync(Instant.EPOCH);

        assertThat(replay).isEqualTo(new SyncResult(0, 1, 0, 0, List.of()));
        assertThat(epoch.current()).isEqualTo(epochAfterFirst);
        assertThat(store.latestVersion("wiki-pricing")).hasValue(UPDATED.toEpochMilli());
        assertThat(search("A", "GE", "shop", Set.of("retail"), AS_OF))
                .singleElement()
                .extracting(EvidenceHit::chunkId)
                .isEqualTo("wiki-pricing:" + chunkIdFor(content));
    }

    @Test
    void updatedPageWithHigherUpdatedAtPublishesNewVersionAndSupersedes() {
        String oldContent = "# A plan\nmonthly 30 GEL";
        String newContent = "# A plan\nmonthly 45 GEL";
        source.pages = List.of(livePage("pricing", oldContent, UPDATED));
        service.sync(Instant.EPOCH);
        long firstVersion = UPDATED.toEpochMilli();
        String oldChunkId = "wiki-pricing:" + chunkIdFor(oldContent);
        String newChunkId = "wiki-pricing:" + chunkIdFor(newContent);

        source.pages = List.of(livePage("pricing", newContent, UPDATED_LATER));
        SyncResult result = service.sync(UPDATED);

        assertThat(result).isEqualTo(new SyncResult(1, 0, 0, 0, List.of()));
        long secondVersion = UPDATED_LATER.toEpochMilli();
        assertThat(secondVersion).isGreaterThan(firstVersion);
        assertThat(newChunkId).isNotEqualTo(oldChunkId);
        assertThat(store.latestVersion("wiki-pricing")).hasValue(secondVersion);
        assertThat(store.chunkIds("wiki-pricing", secondVersion).orElseThrow())
                .containsExactly(newChunkId);
        assertThat(epoch.current()).isEqualTo(2);
        assertThat(search("A", "GE", "shop", Set.of("retail"), AS_OF))
                .singleElement().satisfies(hit -> {
                    assertThat(hit.chunkId()).isEqualTo(newChunkId);
                    assertThat(hit.documentVersion()).isEqualTo(secondVersion);
                    assertThat(hit.text()).isEqualTo(newContent);
                });
    }

    @Test
    void changedContentAtSameUpdatedAtIsAPerPageConflictAndKeepsOldText() {
        String oldContent = "# A plan\nmonthly 30 GEL";
        source.pages = List.of(livePage("pricing", oldContent, UPDATED));
        service.sync(Instant.EPOCH);
        long epochAfterFirst = epoch.current();

        source.pages = List.of(livePage("pricing", "# A plan\nmonthly 50 GEL", UPDATED));
        SyncResult result = service.sync(Instant.EPOCH);

        assertThat(result.synced()).isZero();
        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.errors()).singleElement().satisfies(error -> {
            assertThat(error.pageId()).isEqualTo("pricing");
            assertThat(error.errorCode())
                    .isEqualTo(IngestException.ERROR_CODE_VERSION_CONFLICT);
            assertThat(error.message()).isNotBlank();
        });
        assertThat(epoch.current()).isEqualTo(epochAfterFirst);
        assertThat(store.latestVersion("wiki-pricing")).hasValue(UPDATED.toEpochMilli());
        assertThat(search("A", "GE", "shop", Set.of("retail"), AS_OF))
                .singleElement()
                .extracting(EvidenceHit::text)
                .isEqualTo(oldContent);
    }

    @Test
    void updatesWithinTheSameMillisecondCollapseToSameVersionAndConflictWhenChanged() {
        source.pages = List.of(livePage("pricing", "# Version A", T12_01_0001));
        service.sync(Instant.EPOCH);

        source.pages = List.of(livePage("pricing", "# Version B", T12_01_0009));
        SyncResult result = service.sync(Instant.EPOCH);

        assertThat(T12_01_0001.toEpochMilli()).isEqualTo(T12_01_0009.toEpochMilli());
        assertThat(result.synced()).isZero();
        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.errors()).singleElement().satisfies(error -> {
            assertThat(error.pageId()).isEqualTo("pricing");
            assertThat(error.errorCode())
                    .isEqualTo(IngestException.ERROR_CODE_VERSION_CONFLICT);
        });
        assertThat(search("A", "GE", "shop", Set.of("retail"), AS_OF))
                .singleElement()
                .extracting(EvidenceHit::text)
                .isEqualTo("# Version A");
    }

    @Test
    void livePageWithOlderUpdatedAtIsRejectedAsStaleAndKeepsNewerVersion() {
        source.pages = List.of(livePage("pricing", "# New", T12));
        service.sync(Instant.EPOCH);
        long epochAfterFirst = epoch.current();

        source.pages = List.of(livePage("pricing", "# Old", T11));
        SyncResult result = service.sync(Instant.EPOCH);

        assertThat(result.synced()).isZero();
        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.errors()).singleElement().satisfies(error -> {
            assertThat(error.pageId()).isEqualTo("pricing");
            assertThat(error.errorCode()).isEqualTo(IngestException.ERROR_CODE_VERSION_STALE);
        });
        assertThat(epoch.current()).isEqualTo(epochAfterFirst);
        assertThat(store.latestVersion("wiki-pricing")).hasValue(T12.toEpochMilli());
        assertThat(search("A", "GE", "shop", Set.of("retail"), AS_OF))
                .singleElement()
                .extracting(EvidenceHit::text)
                .isEqualTo("# New");
    }

    @Test
    void deletedPageWithdrawsLatestVersionAndRecordsWatermark() {
        source.pages = List.of(livePage("pricing", "# A plan", T10));
        service.sync(Instant.EPOCH);
        assertThat(search("A", "GE", "shop", Set.of("retail"), AS_OF)).hasSize(1);
        long publishedVersion = T10.toEpochMilli();

        source.pages = List.of(deletedPage("pricing", T12));
        SyncResult result = service.sync(T10);

        long watermark = T12.toEpochMilli();
        assertThat(result).isEqualTo(new SyncResult(0, 0, 1, 0, List.of()));
        assertThat(search("A", "GE", "shop", Set.of("retail"), AS_OF)).isEmpty();
        assertThat(store.isWithdrawn("wiki-pricing", publishedVersion)).isTrue();
        assertThat(store.latestVersion("wiki-pricing")).hasValue(watermark);
        assertThat(store.chunkIds("wiki-pricing", watermark).orElseThrow()).isEmpty();
        assertThat(store.isWithdrawn("wiki-pricing", watermark)).isTrue();
        assertThat(epoch.current()).isEqualTo(2);

        SyncResult replay = service.sync(T10);
        assertThat(replay).isEqualTo(new SyncResult(0, 1, 0, 0, List.of()));
        assertThat(epoch.current()).isEqualTo(2);
        assertThat(store.latestVersion("wiki-pricing")).hasValue(watermark);
    }

    @Test
    void deleteWatermarkBlocksOldPagesAndAllowsOnlyNewerTimestampsToRepublish() {
        source.pages = List.of(livePage("pricing", "# Original", T10));
        service.sync(Instant.EPOCH);
        source.pages = List.of(deletedPage("pricing", T12));
        service.sync(T10);
        assertThat(search("A", "GE", "shop", Set.of("retail"), AS_OF)).isEmpty();

        source.pages = List.of(livePage("pricing", "# Rewritten at 11", T11));
        SyncResult stale = service.sync(T10);
        assertThat(stale.failed()).isEqualTo(1);
        assertThat(stale.errors()).singleElement().satisfies(error -> {
            assertThat(error.pageId()).isEqualTo("pricing");
            assertThat(error.errorCode()).isEqualTo(IngestException.ERROR_CODE_VERSION_STALE);
        });

        source.pages = List.of(livePage("pricing", "# Rewritten at 12", T12));
        SyncResult withdrawn = service.sync(T10);
        assertThat(withdrawn.failed()).isEqualTo(1);
        assertThat(withdrawn.errors()).singleElement().satisfies(error -> {
            assertThat(error.pageId()).isEqualTo("pricing");
            assertThat(error.errorCode()).isEqualTo(IngestException.ERROR_CODE_VERSION_WITHDRAWN);
        });
        assertThat(search("A", "GE", "shop", Set.of("retail"), AS_OF)).isEmpty();
        assertThat(store.latestVersion("wiki-pricing")).hasValue(T12.toEpochMilli());

        String reborn = "# Reborn at 12:01";
        source.pages = List.of(livePage("pricing", reborn, T12_01));
        SyncResult republished = service.sync(T10);
        assertThat(republished).isEqualTo(new SyncResult(1, 0, 0, 0, List.of()));
        assertThat(store.latestVersion("wiki-pricing")).hasValue(T12_01.toEpochMilli());
        assertThat(search("A", "GE", "shop", Set.of("retail"), AS_OF))
                .singleElement().satisfies(hit -> {
                    assertThat(hit.chunkId()).isEqualTo("wiki-pricing:" + chunkIdFor(reborn));
                    assertThat(hit.documentVersion()).isEqualTo(T12_01.toEpochMilli());
                    assertThat(hit.text()).isEqualTo(reborn);
                });
    }

    @Test
    void deleteMarkerForNeverPublishedPageIsSkipped() {
        source.pages = List.of(deletedPage("missing", T12));

        SyncResult result = service.sync(Instant.EPOCH);

        assertThat(result).isEqualTo(new SyncResult(0, 1, 0, 0, List.of()));
        assertThat(store.latestVersion("wiki-missing")).isEmpty();
        assertThat(epoch.current()).isZero();
    }

    @Test
    void staleDeleteMarkerIsRejectedAndKeepsDocumentLive() {
        source.pages = List.of(livePage("pricing", "# A plan", UPDATED_LATER));
        service.sync(Instant.EPOCH);

        source.pages = List.of(deletedPage("pricing", UPDATED));
        SyncResult result = service.sync(Instant.EPOCH);

        assertThat(result.deleted()).isZero();
        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.errors()).singleElement().satisfies(error -> {
            assertThat(error.pageId()).isEqualTo("pricing");
            assertThat(error.errorCode()).isEqualTo("IllegalArgumentException");
            assertThat(error.message()).contains("older");
        });
        assertThat(search("A", "GE", "shop", Set.of("retail"), AS_OF)).hasSize(1);
        assertThat(store.latestVersion("wiki-pricing")).hasValue(UPDATED_LATER.toEpochMilli());
        assertThat(store.isWithdrawn("wiki-pricing", UPDATED_LATER.toEpochMilli())).isFalse();
    }

    @Test
    void blankPageContentIsReportedPerPageWithoutAbortingOthers() {
        source.pages = List.of(
                livePage("blank-page", "   \n\t", T10),
                livePage("good-page", "# Good", T10),
                livePage("null-page", null, T10));

        SyncResult result = service.sync(Instant.EPOCH);

        assertThat(result.synced()).isEqualTo(1);
        assertThat(result.failed()).isEqualTo(2);
        assertThat(result.errors()).extracting(SyncResult.PageError::pageId)
                .containsExactly("blank-page", "null-page");
        assertThat(result.errors()).allSatisfy(error -> {
            assertThat(error.errorCode()).isEqualTo("IllegalArgumentException");
            assertThat(error.message()).contains("content");
        });
        assertThat(store.latestVersion("wiki-blank-page")).isEmpty();
        assertThat(store.latestVersion("wiki-null-page")).isEmpty();
        assertThat(store.latestVersion("wiki-good-page")).hasValue(T10.toEpochMilli());
        assertThat(search("A", "GE", "shop", Set.of("retail"), AS_OF)).hasSize(1);
    }

    @Test
    void invalidScopeAndValidityWindowArePerPageFailures() {
        WikiPage invalidSpace = fullPage("bad-space", "# Bad", UPDATED,
                "bad space", "A", "GE", "shop", null, null, null);
        WikiPage invalidWindow = fullPage("bad-window", "# Bad", UPDATED,
                null, null, null, null, VALID_UNTIL, VALID_FROM, null);
        WikiPage blankProduct = fullPage("blank-product", "# Bad", UPDATED,
                null, " ", null, null, null, null, null);
        source.pages = List.of(invalidSpace, invalidWindow, blankProduct,
                livePage("good-page", "# Good", UPDATED));

        SyncResult result = service.sync(Instant.EPOCH);

        assertThat(result.synced()).isEqualTo(1);
        assertThat(result.failed()).isEqualTo(3);
        assertThat(result.errors()).extracting(SyncResult.PageError::pageId)
                .containsExactly("bad-space", "bad-window", "blank-product");
        assertThat(result.errors().get(0).message()).contains("knowledgeSpace");
        assertThat(result.errors().get(1).message()).contains("validUntil");
        assertThat(result.errors().get(2).message()).contains("product");
        assertThat(result.errors()).allSatisfy(error ->
                assertThat(error.errorCode()).isEqualTo("IllegalArgumentException"));
        assertThat(store.latestVersion("wiki-good-page")).hasValue(UPDATED.toEpochMilli());
        assertThat(store.latestVersion("wiki-bad-space")).isEmpty();
        assertThat(store.latestVersion("wiki-bad-window")).isEmpty();
        assertThat(store.latestVersion("wiki-blank-product")).isEmpty();
    }

    @Test
    void nonPositiveUpdatedAtIsAPerPageFailureWithoutAbortingOthers() {
        source.pages = List.of(
                livePage("epoch-page", "# Epoch", Instant.EPOCH),
                livePage("pre-epoch-page", "# Pre", Instant.parse("1969-12-31T23:59:59Z")),
                livePage("good-page", "# Good", T10));

        SyncResult result = service.sync(Instant.EPOCH);

        assertThat(result.synced()).isEqualTo(1);
        assertThat(result.failed()).isEqualTo(2);
        assertThat(result.errors()).extracting(SyncResult.PageError::pageId)
                .containsExactly("epoch-page", "pre-epoch-page");
        assertThat(result.errors()).allSatisfy(error -> {
            assertThat(error.errorCode()).isEqualTo("IllegalArgumentException");
            assertThat(error.message()).contains("positive version");
        });
        assertThat(store.latestVersion("wiki-epoch-page")).isEmpty();
        assertThat(store.latestVersion("wiki-pre-epoch-page")).isEmpty();
        assertThat(store.latestVersion("wiki-good-page")).hasValue(T10.toEpochMilli());
    }

    @Test
    void pageFieldsOverrideSourceDefaults() {
        String content = "# Override";
        WikiPage override = fullPage("override-page", content, UPDATED,
                "enterprise", "B", "US", "web", VALID_FROM, VALID_UNTIL,
                TrustLevel.EXPERIENCE);
        source.pages = List.of(override);

        SyncResult result = service.sync(Instant.EPOCH);

        assertThat(result.synced()).isEqualTo(1);
        assertThat(search("A", "GE", "shop", Set.of("retail"), AS_OF)).isEmpty();
        assertThat(search("B", "US", "web", Set.of("retail"), AS_OF)).isEmpty();
        assertThat(search("B", "US", "web", Set.of("enterprise"), AS_OF))
                .singleElement().satisfies(hit -> {
                    assertThat(hit.chunkId())
                            .isEqualTo("wiki-override-page:" + chunkIdFor(content));
                    assertThat(hit.validFrom()).isEqualTo(VALID_FROM);
                    assertThat(hit.validUntil()).isEqualTo(VALID_UNTIL);
                    assertThat(hit.trust()).isEqualTo(TrustLevel.EXPERIENCE);
                });
        assertThat(search("B", "US", "web", Set.of("enterprise"), VALID_UNTIL)).isEmpty();
        assertThat(search("B", "US", "web", Set.of("enterprise"), VALID_FROM)).hasSize(1);
    }

    @Test
    void pageDimensionsOverrideMatchingDefaultsAndKeepOtherDefaults() {
        WikiPage partial = fullPage("partial-page", "# Partial", UPDATED,
                null, null, null, "web", null, null, null);
        source.pages = List.of(partial);

        SyncResult result = service.sync(Instant.EPOCH);

        assertThat(result.synced()).isEqualTo(1);
        assertThat(search("A", "GE", "web", Set.of("retail"), AS_OF))
                .singleElement().satisfies(hit -> assertThat(hit.dimensions())
                        .containsEntry("product", "A")
                        .containsEntry("region", "GE")
                        .containsEntry("channel", "web"));
    }

    @Test
    void missingRequiredDimensionFailsOnlyPagesWithoutOneWhenNoDefaultIsConfigured() {
        WikiProperties noDefaultProduct = new WikiProperties(
                "http://127.0.0.1:1", SECRET, null, null, null,
                "retail", Map.of("region", "GE", "channel", "shop"),
                null, null, null, null, false);
        WikiSyncService scoped = new WikiSyncService(source, ingestService, store,
                noDefaultProduct);
        WikiPage withProduct = fullPage("with-product", "# A", UPDATED,
                null, "A", null, null, null, null, null);
        source.pages = List.of(livePage("no-product", "# Unknown", UPDATED), withProduct);

        SyncResult result = scoped.sync(Instant.EPOCH);

        assertThat(result.synced()).isEqualTo(1);
        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.errors()).singleElement().satisfies(error -> {
            assertThat(error.pageId()).isEqualTo("no-product");
            assertThat(error.errorCode()).isEqualTo("IngestValidationException");
            assertThat(error.message()).contains("product");
        });
    }

    @Test
    void failOnPageErrorPreservesCauseAndKeepsEarlierPageProgress() {
        WikiProperties strict = new WikiProperties(
                "http://127.0.0.1:1", SECRET, null, null, null,
                "retail", Map.of("product", "A", "region", "GE", "channel", "shop"),
                null, null, null, null, true);
        WikiSyncService strictService = new WikiSyncService(source, ingestService, store, strict);
        source.pages = List.of(
                livePage("good-page", "# Good", T10),
                livePage("bad-page", " ", T10),
                livePage("later-page", "# Later", T10));

        assertThatThrownBy(() -> strictService.sync(Instant.EPOCH))
                .isInstanceOf(WikiSyncException.class)
                .satisfies(exception -> {
                    WikiSyncException failure = (WikiSyncException) exception;
                    assertThat(failure.getCode()).isEqualTo(WikiSyncException.ERROR_CODE_PAGE);
                    assertThat(failure.getMessage()).contains("bad-page");
                    assertThat(failure.getCause()).isInstanceOf(IllegalArgumentException.class);
                    assertThat(failure.getCause().getMessage()).contains("content");
                    assertThat(String.valueOf(failure)).doesNotContain(SECRET);
                });
        assertThat(parserCalls).hasValue(1);
        assertThat(store.latestVersion("wiki-good-page")).hasValue(T10.toEpochMilli());
        assertThat(store.latestVersion("wiki-bad-page")).isEmpty();
        assertThat(store.latestVersion("wiki-later-page")).isEmpty();
        assertThat(search("A", "GE", "shop", Set.of("retail"), AS_OF))
                .singleElement()
                .extracting(EvidenceHit::text)
                .isEqualTo("# Good");
    }

    @Test
    void perPageErrorMessageNeverContainsConfiguredToken() {
        ParserClient failingParser = (documentId, filename, content) -> {
            throw new IllegalStateException("upstream rejected " + SECRET);
        };
        IngestService failingIngest = new IngestService(failingParser, index, store, epoch,
                KnowledgeSpaceSchemaRegistry.openDefault());
        WikiSyncService redacting = new WikiSyncService(source, failingIngest, store,
                defaultProperties());
        source.pages = List.of(livePage("pricing", "# A plan", UPDATED));

        SyncResult result = redacting.sync(Instant.EPOCH);

        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.errors()).singleElement().satisfies(error -> {
            assertThat(error.pageId()).isEqualTo("pricing");
            assertThat(error.errorCode()).isEqualTo("IllegalStateException");
            assertThat(error.message()).doesNotContain(SECRET).contains("***");
        });
    }

    @Test
    void syncRejectsNullSinceAndPropagatesSourceFailures() {
        assertThatThrownBy(() -> service.sync(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("since");

        WikiSource failing = (since, includeDeleted) -> {
            throw new WikiSyncException(WikiSyncException.ERROR_CODE_UNAVAILABLE,
                    "Wiki source is unavailable", null, true, null);
        };
        WikiSyncService failingService = new WikiSyncService(failing, ingestService, store,
                defaultProperties());
        assertThatThrownBy(() -> failingService.sync(Instant.EPOCH))
                .isInstanceOf(WikiSyncException.class)
                .extracting(exception -> ((WikiSyncException) exception).getCode())
                .isEqualTo(WikiSyncException.ERROR_CODE_UNAVAILABLE);
    }

    @Test
    void legacyWikiDefaultsFailClosedInAGenericDimensionSpace() {
        KnowledgeSpaceSchemaRegistry registry = KnowledgeSpaceSchemaRegistry.fromProperties(
                new KnowledgeSpaceProperties(Map.of("travel", new SpaceDefinition(
                        List.of("city", "employeeLevel"), List.of("city", "employeeLevel")))));
        ParserClient unusedParser = (documentId, filename, content) -> {
            parserCalls.incrementAndGet();
            throw new AssertionError("Schema validation must fail before parsing");
        };
        IngestService genericIngest = new IngestService(unusedParser, index, store, epoch,
                registry);
        WikiProperties travelDefaults = new WikiProperties(
                "http://127.0.0.1:1", SECRET, null, null, null,
                "travel", Map.of("product", "A", "region", "GE", "channel", "shop"),
                null, null, null, null, false);
        WikiSyncService genericService = new WikiSyncService(source, genericIngest, store,
                travelDefaults);
        source.pages = List.of(livePage("legacy-page", "# A plan", UPDATED));

        SyncResult result = genericService.sync(Instant.EPOCH);

        assertThat(result.synced()).isZero();
        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.errors()).singleElement().satisfies(error -> {
            assertThat(error.errorCode()).isEqualTo("IngestValidationException");
            assertThat(error.message()).contains("dimension");
        });
        assertThat(parserCalls).hasValue(0);
        assertThat(store.latestVersion("wiki-legacy-page")).isEmpty();
    }

    @Test
    void returnsImmutableSummaryAndRejectsNegativeCounters() {
        source.pages = List.of(livePage("pricing", "# A plan", UPDATED));
        SyncResult result = service.sync(Instant.EPOCH);
        assertThat(result.errors()).isUnmodifiable();
        assertThatThrownBy(() -> new SyncResult(-1, 0, 0, 0, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SyncResult(0, 0, 0, 1, null))
                .isInstanceOf(NullPointerException.class);
    }

    private List<EvidenceHit> search(String product, String region, String channel,
                                     Set<String> spaces, Instant asOf) {
        return index.search(new EvidenceQuery(
                new EvidenceQuery.Request("question",
                        Map.of("product", product, "region", region, "channel", channel),
                        asOf, 10),
                spaces));
    }

    private static WikiProperties defaultProperties() {
        return new WikiProperties(
                "http://127.0.0.1:1", SECRET, null, null, null,
                "retail", Map.of("product", "A", "region", "GE", "channel", "shop"),
                null, null, null, null, false);
    }

    private static WikiPage livePage(String pageId, String content, Instant updatedAt) {
        return fullPage(pageId, content, updatedAt, null, null, null, null, null, null, null);
    }

    private static WikiPage deletedPage(String pageId, Instant updatedAt) {
        return new WikiPage(pageId, "", null, updatedAt, true,
                null, null, null, null, null);
    }

    private static WikiPage fullPage(String pageId, String content, Instant updatedAt,
                                     String space, String productCode, String region,
                                     String channel, Instant validFrom, Instant validUntil,
                                     TrustLevel trustLevel) {
        Map<String, String> dimensions = new java.util.LinkedHashMap<>();
        if (productCode != null) {
            dimensions.put("product", productCode);
        }
        if (region != null) {
            dimensions.put("region", region);
        }
        if (channel != null) {
            dimensions.put("channel", channel);
        }
        return new WikiPage(pageId, "Title " + pageId, content, updatedAt, false,
                space, dimensions.isEmpty() ? null : dimensions, validFrom, validUntil,
                trustLevel);
    }

    private static String chunkIdFor(String content) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(content.getBytes(StandardCharsets.UTF_8));
            return "c-" + HexFormat.of().formatHex(digest, 0, 8);
        } catch (NoSuchAlgorithmException failure) {
            throw new AssertionError(failure);
        }
    }

    private static final class StubWikiSource implements WikiSource {

        private List<WikiPage> pages = new ArrayList<>();
        private Instant lastSince;
        private boolean lastIncludeDeleted;

        @Override
        public List<WikiPage> fetchUpdatedSince(Instant since, boolean includeDeleted) {
            this.lastSince = since;
            this.lastIncludeDeleted = includeDeleted;
            return List.copyOf(pages);
        }
    }
}
