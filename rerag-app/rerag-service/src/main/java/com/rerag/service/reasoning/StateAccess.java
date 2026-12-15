package com.rerag.service.reasoning;

import com.alibaba.cloud.ai.graph.OverAllState;
import java.util.List;
import java.util.Map;

/** Typed reads over the untyped graph state; keys stay confined to {@link ReasoningStateKeys}. */
final class StateAccess {

    private StateAccess() {
    }

    @SuppressWarnings("unchecked")
    static <T> List<T> list(OverAllState state, String key) {
        return (List<T>) state.value(key, List.of());
    }

    @SuppressWarnings("unchecked")
    static <K, V> Map<K, V> map(OverAllState state, String key) {
        return (Map<K, V>) state.value(key, Map.of());
    }
}
