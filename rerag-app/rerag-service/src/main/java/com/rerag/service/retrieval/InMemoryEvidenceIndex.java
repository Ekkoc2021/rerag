package com.rerag.service.retrieval;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * 进程内、按 chunkId 精确查找的参考实现（每实例初始为空），与 Elasticsearch 适配器共用同一份
 * {@link ChunkIndexWriter}/{@link EvidenceRetriever} 契约。
 *
 * <p>每个 chunkId 保存一个“版本 + 内容”状态，可用如下状态机理解：
 * <ul>
 *   <li>未出现 + upsert/publish → 存活记录，返回 CREATED；</li>
 *   <li>存活记录 + 更高版本 → 覆盖为新内容，返回 REPLACED（旧版本数据不再可检索）；</li>
 *   <li>存活记录 + 同版本且内容完全相同 → 幂等重放，忽略；</li>
 *   <li>存活记录 + 同版本但任何字段不同（文本/维度/有效期/信任级别/所属空间）→ 冲突，抛
 *       {@link IllegalArgumentException} 且不改动已存数据；</li>
 *   <li>存活记录 + 更低版本 → 过期事件，忽略；</li>
 *   <li>存活记录 + withdraw(version >= 当前版本) → 变成 tombstone（chunk 为 null），只保留已撤回的
 *       最高版本号，使后续同版本或更低版本的重放无法“复活”该 chunk；只有更高版本可以重新发布。</li>
 * </ul>
 * 所有方法均为同步方法，保证单实例内的原子性；批量发布先完整规划校验、最后一次性写入，失败时不留半成品。
 */
public final class InMemoryEvidenceIndex implements EvidenceRetriever, ChunkIndexWriter {
    private final NavigableMap<String, Entry> byChunkId = new TreeMap<>();

    // A null chunk is a tombstone: retain its version, not the withdrawn data.
    private record Entry(long version, IndexedChunk chunk) {}

    @Override
    public synchronized UpsertOutcome upsert(IndexedChunk chunk) {
        EvidenceHit hit = chunk.hit();
        Entry previous = byChunkId.get(hit.chunkId());
        if (previous == null) {
            byChunkId.put(hit.chunkId(), new Entry(hit.documentVersion(), chunk));
            return UpsertOutcome.CREATED;
        }
        if (hit.documentVersion() > previous.version()) {
            byChunkId.put(hit.chunkId(), new Entry(hit.documentVersion(), chunk));
            return UpsertOutcome.REPLACED;
        }
        if (hit.documentVersion() == previous.version() && previous.chunk() != null && !previous.chunk().equals(chunk)) {
            throw new IllegalArgumentException("Conflicting evidence for " + hit.chunkId() + " version " + hit.documentVersion());
        }
        // Stale writes, identical retries and replays at a tombstone's version are no-ops.
        return UpsertOutcome.UNCHANGED;
    }

    @Override
    public synchronized void publishVersion(List<IndexedChunk> chunks) {
        Objects.requireNonNull(chunks, "chunks");
        if (chunks.isEmpty()) {
            return;
        }
        Map<String, Entry> planned = new HashMap<>();
        Set<String> seen = new HashSet<>();
        long version = validateVersion(chunks.get(0), seen);
        planChunk(chunks.get(0), version, planned);
        for (int index = 1; index < chunks.size(); index++) {
            IndexedChunk chunk = chunks.get(index);
            if (chunk == null) {
                throw new IllegalArgumentException("chunks must not contain null");
            }
            if (chunk.hit().documentVersion() != version) {
                throw new IllegalArgumentException("A version publish must contain one version");
            }
            if (!seen.add(chunk.hit().chunkId())) {
                throw new IllegalArgumentException("Duplicate chunk id: " + chunk.hit().chunkId());
            }
            planChunk(chunk, version, planned);
        }
        planned.forEach(byChunkId::put);
    }

    private static long validateVersion(IndexedChunk chunk, Set<String> seen) {
        if (chunk == null) {
            throw new IllegalArgumentException("chunks must not contain null");
        }
        if (!seen.add(chunk.hit().chunkId())) {
            throw new IllegalArgumentException("Duplicate chunk id: " + chunk.hit().chunkId());
        }
        return chunk.hit().documentVersion();
    }

    private void planChunk(IndexedChunk chunk, long version, Map<String, Entry> planned) {
        String chunkId = chunk.hit().chunkId();
        Entry previous = byChunkId.get(chunkId);
        if (previous == null) {
            planned.put(chunkId, new Entry(version, chunk));
            return;
        }
        if (previous.chunk() == null) {
            if (version <= previous.version()) {
                throw new IllegalArgumentException("Withdrawn chunk " + chunkId
                        + " can only be republished at a higher version");
            }
            planned.put(chunkId, new Entry(version, chunk));
            return;
        }
        if (version > previous.version()) {
            planned.put(chunkId, new Entry(version, chunk));
            return;
        }
        if (version == previous.version() && !previous.chunk().equals(chunk)) {
            throw new IllegalArgumentException("Conflicting evidence for " + chunkId
                    + " version " + version);
        }
        // Identical retries and stale lower versions leave the stored entry untouched.
    }

    @Override
    public synchronized void withdraw(String chunkId, long documentVersion) {
        RetrievalChecks.requireText(chunkId, "chunkId");
        RetrievalChecks.requirePositive(documentVersion, "documentVersion");
        Entry previous = byChunkId.get(chunkId);
        // 旧版本撤回请求直接忽略；等于或高于当前版本时覆盖为 tombstone，保留最高撤回版本号。
        if (previous == null || documentVersion >= previous.version()) {
            byChunkId.put(chunkId, new Entry(documentVersion, null));
        }
    }

    @Override
    public synchronized List<EvidenceHit> search(EvidenceQuery query) {
        EvidenceQuery.Request request = query.request();
        // 空授权集合按 fail-closed 处理：不返回任何证据，也不是“不过滤空间”。
        if (query.grantedSpaces().isEmpty()) {
            return List.of();
        }
        return byChunkId.values().stream()
                .map(Entry::chunk)
                .filter(Objects::nonNull)
                .filter(chunk -> query.grantedSpaces().contains(chunk.space()))
                .filter(chunk -> query.acceptsDocument(chunk.hit().chunkId()))
                .filter(chunk -> applies(chunk.hit(), request))
                .limit(request.limit())
                .map(IndexedChunk::hit)
                .toList();
    }

    /**
     * Every query dimension must be present and equal on the hit. An empty query dimension map
     * applies no dimension filter.
     */
    private static boolean applies(EvidenceHit hit, EvidenceQuery.Request request) {
        for (Map.Entry<String, String> dimension : request.dimensions().entrySet()) {
            if (!Objects.equals(hit.dimensions().get(dimension.getKey()),
                    dimension.getValue())) {
                return false;
            }
        }
        return (hit.validFrom() == null || !request.asOf().isBefore(hit.validFrom()))
                && (hit.validUntil() == null || request.asOf().isBefore(hit.validUntil()));
    }
}
