package com.rerag.service.ticket;

import com.rerag.common.ReragException;
import com.rerag.service.ingest.DocumentMetadata;
import com.rerag.service.ingest.IngestService;
import com.rerag.service.ingest.IngestValidationException;
import com.rerag.service.ingest.PublishResult;
import com.rerag.service.observ.PiiRedactor;
import com.rerag.service.retrieval.Dimensions;
import com.rerag.service.retrieval.DimensionsJson;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.TrustLevel;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Imports historical tickets as one EXPERIENCE-trust document snapshot. Each batch performs a full
 * source read, redacts PII before extraction, extracts reusable QA, drops explicit skips and
 * low-confidence results, deduplicates by normalized question, and publishes through
 * {@link IngestService#publishRows(DocumentMetadata, List)}. Because publishing is a complete
 * snapshot, tickets removed from the source are withdrawn on the next version and updated answers
 * replace the previous text at the same stable chunk id.
 *
 * <p>Per-ticket extraction, mapping and validation failures are collected in
 * {@link ImportResult#errors()}; the rest of the batch continues unless {@code failOnTicketError}
 * is true, in which case the first failure aborts with {@link TicketImportException} before
 * anything is published.
 *
 * <p>Dedupe key: Unicode NFKC, whitespace collapse, trim and ASCII-lowercased question, hashed as
 * SHA-256 hex into chunk id {@code ticket:<sourceId>:<hash>}. Within a batch and against the last
 * published snapshot for the same source, the candidate with higher confidence wins; ties prefer
 * the newer ticket timestamp ({@code updatedAt}, then {@code createdAt}) and then the
 * lexicographically smaller ticket id. A previous winning answer is retained when a newer
 * occurrence of the same normalized question has lower confidence (or loses a tie); if that
 * normalized question disappears from the source entirely, it is withdrawn by snapshot semantics.
 *
 * <p><strong>Unchanged-ticket extraction cache:</strong> each ticket gets a SHA-256 fingerprint
 * over the redacted question/resolution text, the ticket's scope/validity columns, the source
 * defaults and the configured text template. A process-local cache per source remembers the last
 * successful extraction outcome for each ticket id; when the fingerprint is unchanged the cached
 * outcome is reused without invoking the model (low-confidence filtering still runs on the cached
 * QA). The cache is updated only after a successful snapshot publish, is lost on restart, and does
 * not skip publishing: every import still builds and publishes the complete candidate snapshot,
 * so unchanged chunks are rewritten at the new version and absent tickets are withdrawn.
 *
 * <p>Limitations: there is no scheduler, persisted cursor, catalog entry or durable dedupe/extraction
 * cache (the previous-snapshot and extraction caches are process-local and cleared on restart).
 * Semantic dedupe is limited to the exact normalized key; no embeddings are used. A ticket-level
 * knowledge space override must equal the source default because one snapshot can only carry one
 * knowledge space.
 */
public final class TicketImportService {

    private final TicketSource source;
    private final QaExtractor extractor;
    private final IngestService ingestService;
    private final TicketProperties properties;
    private final Map<String, Map<String, QaCandidate>> publishedSnapshots = new HashMap<>();
    private final Map<String, Map<String, CachedExtraction>> extractionCache = new HashMap<>();

    public TicketImportService(TicketSource source, QaExtractor extractor,
                               IngestService ingestService, TicketProperties properties) {
        this.source = Objects.requireNonNull(source, "source");
        this.extractor = Objects.requireNonNull(extractor, "extractor");
        this.ingestService = Objects.requireNonNull(ingestService, "ingestService");
        this.properties = Objects.requireNonNull(properties, "properties");
    }

    /**
     * Runs a full snapshot import at the caller-supplied monotonic document version.
     *
     * @param version positive document version; each accepted import should advance it
     */
    public synchronized ImportResult importTickets(long version) {
        if (version <= 0) {
            throw new IllegalArgumentException("version must be positive");
        }
        List<RawTicket> tickets = fetchTickets();
        if (tickets == null) {
            throw new TicketImportException(TicketImportException.ERROR_CODE_SOURCE,
                    "Ticket source returned no ticket list");
        }
        String documentId = properties.documentId();
        Map<String, CachedExtraction> previousCache =
                extractionCache.getOrDefault(documentId, Map.of());
        Map<String, CachedExtraction> newCache = new LinkedHashMap<>();
        int extracted = 0;
        int skippedLowConfidence = 0;
        List<ImportResult.TicketError> errors = new ArrayList<>();
        Map<String, List<QaCandidate>> groups = new LinkedHashMap<>();

        for (RawTicket ticket : tickets) {
            String ticketId = ticket == null ? "" : PiiRedactor.redact(ticket.id());
            try {
                if (ticket == null) {
                    throw new TicketMappingException("Ticket source returned a null ticket");
                }
                RawTicket redacted = redact(ticket);
                // 提取缓存：指纹一致则复用上次提取结果，不再调用模型；否则重新抽取。
                // 注意：缓存仅复用“抽取结果”，低置信度过滤、维度/有效期校验与快照发布每次都会重新执行。
                String fingerprint = fingerprint(redacted);
                CachedExtraction cached = previousCache.get(ticket.id());
                CachedExtraction outcome;
                if (cached != null && cached.fingerprint().equals(fingerprint)) {
                    outcome = cached;
                } else {
                    Optional<ExtractedQa> result = extractor.extract(redacted);
                    if (result == null) {
                        throw new IllegalStateException("QaExtractor returned a null Optional");
                    }
                    outcome = new CachedExtraction(fingerprint, result);
                }
                if (outcome.qa().isEmpty()) {
                    newCache.put(ticket.id(), outcome);
                    continue;
                }
                extracted++;
                ExtractedQa qa = outcome.qa().get();
                if (qa.confidence() < properties.minConfidence()) {
                    newCache.put(ticket.id(), outcome);
                    skippedLowConfidence++;
                    continue;
                }
                QaCandidate candidate = buildCandidate(redacted, qa);
                newCache.put(ticket.id(), outcome);
                groups.computeIfAbsent(candidate.chunkId(), key -> new ArrayList<>())
                        .add(candidate);
            } catch (RuntimeException failure) {
                String message = safeMessage(failure);
                if (properties.failOnTicketError()) {
                    throw new TicketImportException(TicketImportException.ERROR_CODE_TICKET,
                            "Ticket " + ticketId + " failed: " + message, failure);
                }
                errors.add(new ImportResult.TicketError(ticketId, errorCode(failure), message));
            }
        }

        // 去重：同一归一化问题（同一 chunkId）先在本批候选中选出最优（置信度 > 更新时间 > ticketId 字典序），
        // 再与上次已发布快照比较；若新候选没有优于已发布答案则保留旧答案，避免低质量重答覆盖已验证答案。
        // 完全从源数据消失的 chunkId 不进入 current，由 publishRows 的快照语义自动撤回。
        Map<String, QaCandidate> previous = publishedSnapshots.getOrDefault(documentId, Map.of());
        TreeMap<String, QaCandidate> current = new TreeMap<>();
        int skippedDuplicate = 0;
        for (Map.Entry<String, List<QaCandidate>> entry : groups.entrySet()) {
            String chunkId = entry.getKey();
            List<QaCandidate> candidates = entry.getValue();
            QaCandidate best = candidates.get(0);
            for (int index = 1; index < candidates.size(); index++) {
                QaCandidate candidate = candidates.get(index);
                if (isPreferred(candidate, best)) {
                    best = candidate;
                }
            }
            QaCandidate prior = previous.get(chunkId);
            if (prior != null && !best.equals(prior) && !isPreferred(best, prior)) {
                skippedDuplicate += candidates.size();
                current.put(chunkId, prior);
            } else {
                skippedDuplicate += candidates.size() - 1;
                current.put(chunkId, best);
            }
        }

        List<IndexedChunk> chunks = new ArrayList<>(current.size());
        for (QaCandidate candidate : current.values()) {
            chunks.add(candidate.toChunk(version));
        }
        DocumentMetadata metadata = new DocumentMetadata(documentId, version,
                properties.knowledgeSpace(), TrustLevel.EXPERIENCE, properties.dimensions(),
                properties.validFrom(), properties.validUntil());
        PublishResult publishResult;
        try {
            publishResult = ingestService.publishRows(metadata, chunks);
        } catch (IngestValidationException failure) {
            throw new TicketImportException(TicketImportException.ERROR_CODE_MAPPING_FAILED,
                    "Ticket import failed schema validation: " + safeMessage(failure), failure);
        }
        // 只有快照成功发布后才更新进程内缓存；发布失败时旧缓存保持不动，下次导入可重试。
        publishedSnapshots.put(documentId, Map.copyOf(current));
        extractionCache.put(documentId, Map.copyOf(newCache));
        return new ImportResult(tickets.size(), extracted, skippedLowConfidence, skippedDuplicate,
                chunks.size(), publishResult.changed(), errors);
    }

    private List<RawTicket> fetchTickets() {
        try {
            return source.fetchTickets(null);
        } catch (TicketMappingException failure) {
            throw new TicketImportException(TicketMappingException.ERROR_CODE,
                    "Ticket source mapping failed: " + safeMessage(failure), failure);
        } catch (TicketImportException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new TicketImportException(TicketImportException.ERROR_CODE_SOURCE_UNAVAILABLE,
                    "Ticket source unavailable: " + safeMessage(failure), failure);
        }
    }

    private RawTicket redact(RawTicket ticket) {
        return new RawTicket(ticket.id(),
                PiiRedactor.redact(ticket.questionOrDescription()),
                PiiRedactor.redact(ticket.resolution()),
                ticket.updatedAt(), ticket.createdAt(), ticket.knowledgeSpace(),
                ticket.dimensions(), ticket.validFrom(), ticket.validUntil());
    }

    private String fingerprint(RawTicket ticket) {
        StringBuilder input = new StringBuilder();
        appendFingerprintField(input, "question", ticket.questionOrDescription());
        appendFingerprintField(input, "resolution", ticket.resolution());
        appendFingerprintField(input, "knowledgeSpace", ticket.knowledgeSpace());
        appendFingerprintField(input, "dimensions", DimensionsJson.encode(ticket.dimensions()));
        appendFingerprintField(input, "validFrom",
                ticket.validFrom() == null ? null : ticket.validFrom().toString());
        appendFingerprintField(input, "validUntil",
                ticket.validUntil() == null ? null : ticket.validUntil().toString());
        appendFingerprintField(input, "defaultKnowledgeSpace", properties.knowledgeSpace());
        appendFingerprintField(input, "defaultDimensions",
                DimensionsJson.encode(properties.dimensions()));
        appendFingerprintField(input, "defaultValidFrom",
                properties.validFrom() == null ? null : properties.validFrom().toString());
        appendFingerprintField(input, "defaultValidUntil",
                properties.validUntil() == null ? null : properties.validUntil().toString());
        appendFingerprintField(input, "textTemplate", properties.textTemplate());
        return sha256Hex(input.toString());
    }

    private static void appendFingerprintField(StringBuilder out, String name, String value) {
        out.append(name).append('=');
        if (value == null) {
            out.append('N');
        } else {
            out.append('S').append(value.length()).append(':').append(value);
        }
        out.append('\n');
    }

    private QaCandidate buildCandidate(RawTicket ticket, ExtractedQa qa) {
        String question = requireRedactedText(PiiRedactor.redact(qa.question()), "question");
        String cause = requireRedactedText(PiiRedactor.redact(qa.cause()), "cause");
        String solution = requireRedactedText(PiiRedactor.redact(qa.solution()), "solution");
        String normalized = QuestionNormalizer.normalize(question);
        if (normalized.isBlank()) {
            throw new TicketMappingException("Normalized question must not be blank");
        }
        String knowledgeSpace = resolveOptional(ticket.knowledgeSpace(),
                properties.knowledgeSpace(), "knowledgeSpace");
        if (!knowledgeSpace.equals(properties.knowledgeSpace())) {
            throw new TicketMappingException("Ticket knowledgeSpace " + knowledgeSpace
                    + " differs from source default " + properties.knowledgeSpace()
                    + "; one snapshot must share one knowledge space");
        }
        Map<String, String> dimensions;
        try {
            Map<String, String> merged = new LinkedHashMap<>(properties.dimensions());
            merged.putAll(ticket.dimensions());
            dimensions = Dimensions.of(merged);
        } catch (IllegalArgumentException failure) {
            throw new TicketMappingException(
                    "Ticket dimensions are invalid: " + failure.getMessage(), failure);
        }
        Instant validFrom = ticket.validFrom() != null
                ? ticket.validFrom() : properties.validFrom();
        Instant validUntil = ticket.validUntil() != null
                ? ticket.validUntil() : properties.validUntil();
        if (validFrom != null && validUntil != null && !validFrom.isBefore(validUntil)) {
            throw new TicketMappingException("validUntil must be after validFrom for ticket "
                    + PiiRedactor.redact(ticket.id()));
        }
        String chunkId = "ticket:" + properties.sourceId() + ":" + sha256Hex(normalized);
        String anchor = "ticket:" + PiiRedactor.redact(ticket.id());
        String text = renderTemplate(question, cause, solution);
        if (text.isBlank()) {
            throw new TicketMappingException("Rendered ticket text must not be blank");
        }
        return new QaCandidate(chunkId, normalized, ticket.id(), qa.confidence(),
                ticket.lastActivityAt(), knowledgeSpace, anchor, text, dimensions,
                validFrom, validUntil);
    }

    private String renderTemplate(String question, String cause, String solution) {
        String template = properties.textTemplate();
        StringBuilder rendered = new StringBuilder(template.length() + question.length()
                + cause.length() + solution.length());
        int index = 0;
        while (index < template.length()) {
            char current = template.charAt(index);
            if (current == '{') {
                int close = template.indexOf('}', index + 1);
                String name = template.substring(index + 1, close);
                switch (name) {
                    case "question" -> rendered.append(question);
                    case "cause" -> rendered.append(cause);
                    case "solution" -> rendered.append(solution);
                    default -> throw new IllegalStateException("Unsupported placeholder " + name);
                }
                index = close + 1;
            } else {
                rendered.append(current);
                index++;
            }
        }
        return rendered.toString();
    }

    private static String resolveOptional(String ticketValue, String fallback, String name) {
        String value = ticketValue == null || ticketValue.isBlank()
                ? fallback : ticketValue.strip();
        if (value == null || value.isBlank()) {
            throw new TicketMappingException(name + " must not be blank");
        }
        if (value.indexOf('\0') >= 0) {
            throw new TicketMappingException(name + " must not contain NUL");
        }
        return value;
    }

    private static String requireRedactedText(String value, String name) {
        String trimmed = value == null ? "" : value.strip();
        if (trimmed.isBlank()) {
            throw new TicketMappingException("Extracted " + name + " must not be blank");
        }
        if (trimmed.indexOf('\0') >= 0) {
            throw new TicketMappingException("Extracted " + name + " must not contain NUL");
        }
        return trimmed;
    }

    private static boolean isPreferred(QaCandidate candidate, QaCandidate incumbent) {
        int confidence = Double.compare(candidate.confidence(), incumbent.confidence());
        if (confidence != 0) {
            return confidence > 0;
        }
        int timestamp = candidate.timestamp().compareTo(incumbent.timestamp());
        if (timestamp != 0) {
            return timestamp > 0;
        }
        return candidate.ticketId().compareTo(incumbent.ticketId()) < 0;
    }

    private static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is not available", failure);
        }
    }

    private static String safeMessage(RuntimeException failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) {
            message = failure.getClass().getSimpleName();
        }
        String redacted = PiiRedactor.redact(message).replace('\0', ' ');
        return redacted.codePointCount(0, redacted.length()) <= 500
                ? redacted
                : redacted.substring(0, redacted.offsetByCodePoints(0, 500));
    }

    private static String errorCode(RuntimeException failure) {
        if (failure instanceof TicketMappingException) {
            return TicketMappingException.ERROR_CODE;
        }
        if (failure instanceof ReragException reragException) {
            String code = reragException.getCode();
            if (code != null && !code.isBlank()) {
                return code;
            }
        }
        if (failure instanceof IllegalArgumentException) {
            return TicketMappingException.ERROR_CODE;
        }
        return failure.getClass().getSimpleName();
    }

    private record CachedExtraction(String fingerprint, Optional<ExtractedQa> qa) {
    }

    private record QaCandidate(String chunkId, String normalizedQuestion, String ticketId,
                               double confidence, Instant timestamp, String space,
                               String sourceAnchor, String text, Map<String, String> dimensions,
                               Instant validFrom, Instant validUntil) {

        IndexedChunk toChunk(long version) {
            EvidenceHit hit = new EvidenceHit(chunkId, version, sourceAnchor, text,
                    dimensions, validFrom, validUntil, TrustLevel.EXPERIENCE);
            return new IndexedChunk(hit, space);
        }
    }
}
