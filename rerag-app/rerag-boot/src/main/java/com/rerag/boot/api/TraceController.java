package com.rerag.boot.api;

import com.rerag.service.observ.TraceStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read side of per-answer tracing. A trace is visible only to the identity that created it; a
 * different user and an unknown id return the same 404, so the endpoint cannot be used to probe
 * for traces. A missing identity is rejected with the same 403 as the answer endpoint.
 *
 * <p>The store is injected optionally: a deployment without a trace adapter (for example a fresh
 * production instance before the PostgreSQL adapter is wired) answers 404 for every id instead of
 * failing to start. The response is a whitelisted {@link TraceResponse}, never the internal record.
 */
@RestController
@RequestMapping(path = "/api/v1/traces", produces = MediaType.APPLICATION_JSON_VALUE)
public class TraceController {

    private final TraceStore traceStore;

    private final UserGrantResolver grants;

    public TraceController(ObjectProvider<TraceStore> traceStore, UserGrantResolver grants) {
        this.grants = grants;
        this.traceStore = traceStore.getIfAvailable();
    }

    @GetMapping("/{traceId}")
    public TraceResponse trace(
            @RequestHeader(name = "X-User-Id", required = false) String userId,
            @PathVariable String traceId) {
        if (userId == null || userId.isBlank()) {
            throw new UserNotAuthorizedException(
                    "A trace can only be read by its creating identity");
        }
        if (traceStore == null) {
            throw new TraceNotFoundException();
        }
        String identity = userId.strip();
        return traceStore.find(traceId)
                .filter(trace -> trace.userId().equals(identity))
                .filter(trace -> grants.permitsHistory(identity, trace.createdAt()))
                .filter(trace -> grants.resolve(identity)
                        .filter(spaces -> spaces.containsAll(trace.knowledgeSpaces())).isPresent())
                .map(TraceResponse::from)
                .orElseThrow(TraceNotFoundException::new);
    }
}
