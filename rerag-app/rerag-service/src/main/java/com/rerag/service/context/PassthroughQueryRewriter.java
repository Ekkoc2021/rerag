package com.rerag.service.context;

import java.util.Objects;

/** Default rewrite implementation used when rewriting is disabled or no model is wired. */
public final class PassthroughQueryRewriter implements QueryRewriter {

    @Override
    public RewrittenQuery rewrite(String question, ContextBundle context) {
        return new RewrittenQuery(Objects.requireNonNull(question, "question"), "passthrough",
                false);
    }
}
