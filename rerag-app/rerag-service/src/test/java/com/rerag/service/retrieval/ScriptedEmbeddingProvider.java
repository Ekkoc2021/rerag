package com.rerag.service.retrieval;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Test-only embedding provider that returns scripted vectors and records calls. */
public final class ScriptedEmbeddingProvider implements EmbeddingProvider {

    private final Map<String, float[]> vectors;
    private final RuntimeException failure;
    private final List<String> singleCalls = new ArrayList<>();
    private final List<List<String>> batchCalls = new ArrayList<>();

    private ScriptedEmbeddingProvider(Map<String, float[]> vectors, RuntimeException failure) {
        this.vectors = Map.copyOf(vectors);
        this.failure = failure;
    }

    public static ScriptedEmbeddingProvider returning(Map<String, float[]> vectors) {
        return new ScriptedEmbeddingProvider(vectors, null);
    }

    public static ScriptedEmbeddingProvider failing(RuntimeException failure) {
        return new ScriptedEmbeddingProvider(Map.of(), failure);
    }

    @Override
    public List<float[]> embedAll(List<String> texts) {
        batchCalls.add(List.copyOf(texts));
        if (failure != null) {
            throw failure;
        }
        List<float[]> result = new ArrayList<>();
        for (String text : texts) {
            float[] vector = vectors.get(text);
            if (vector == null) {
                throw new IllegalStateException("No scripted vector for text: " + text);
            }
            result.add(vector.clone());
        }
        return result;
    }

    @Override
    public float[] embed(String text) {
        singleCalls.add(text);
        if (failure != null) {
            throw failure;
        }
        float[] vector = vectors.get(text);
        if (vector == null) {
            throw new IllegalStateException("No scripted vector for text: " + text);
        }
        return vector.clone();
    }

    public List<String> singleCalls() {
        return List.copyOf(singleCalls);
    }

    public List<List<String>> batchCalls() {
        return List.copyOf(batchCalls);
    }
}
