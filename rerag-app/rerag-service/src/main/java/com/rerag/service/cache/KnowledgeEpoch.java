package com.rerag.service.cache;

/**
 * Monotonic marker of the knowledge state a cached answer was produced from.
 *
 * <p>Ingestion bumps the epoch whenever it actually changes the evidence index. A cache entry that
 * was stored under an older epoch is treated as a miss, so a new document version or a withdrawal
 * cannot leave a stale price answer in front of a user. An idempotent replay that reports
 * {@code changed=false} deliberately does not bump it.
 *
 * <p>A Redis-backed answer cache must share this epoch across every instance. A process-local
 * epoch would let one instance keep serving answers invalidated by a publish on another instance.
 */
public interface KnowledgeEpoch {

    /** Current epoch value. */
    long current();

    /**
     * Advances the epoch and returns the new value. Implementations must make concurrent callers
     * observe a single, non-decreasing sequence.
     */
    long bump();
}
