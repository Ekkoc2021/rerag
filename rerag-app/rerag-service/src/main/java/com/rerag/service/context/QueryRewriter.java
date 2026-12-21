package com.rerag.service.context;

/**
 * Turns the current question plus assembled history into a standalone question. Implementations
 * must not emit dimensions or widen the server scope; only the question text may change.
 */
public interface QueryRewriter {

    RewrittenQuery rewrite(String question, ContextBundle context);
}
