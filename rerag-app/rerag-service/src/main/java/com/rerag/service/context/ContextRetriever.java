package com.rerag.service.context;

import java.util.List;

/**
 * Re-recall of older conversation messages based on the current question. Results are strictly
 * scoped to one conversation owned by one user and become RECALLED context items only; they never
 * enter answer evidence.
 */
public interface ContextRetriever {

    List<ContextItem> recall(RecallRequest request);
}
