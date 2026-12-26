package com.rerag.service.retrieval;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.ai.embedding.EmbeddingModel;

/**
 * {@link EmbeddingProvider} backed by Spring AI's {@link EmbeddingModel}. Model failures and
 * malformed results are wrapped in {@link EmbeddingException} so callers can degrade or surface a
 * typed error without parsing framework exceptions.
 */
public final class SpringAiEmbeddingProvider implements EmbeddingProvider {

    private final EmbeddingModel embeddingModel;

    public SpringAiEmbeddingProvider(EmbeddingModel embeddingModel) {
        this.embeddingModel = Objects.requireNonNull(embeddingModel, "embeddingModel");
    }

    @Override
    public List<float[]> embedAll(List<String> texts) {
        Objects.requireNonNull(texts, "texts");
        List<String> validated = new ArrayList<>(texts.size());
        for (String text : texts) {
            validated.add(requireText(text));
        }
        List<float[]> result = new ArrayList<>(texts.size());
        // Bound each request independently. Validate each response before associating vectors.
        for (int start = 0; start < validated.size(); start += 10) {
            result.addAll(embedBatch(validated.subList(start, Math.min(start + 10, validated.size()))));
        }
        return List.copyOf(result);
    }

    private List<float[]> embedBatch(List<String> validated) {
        List<float[]> embeddings;
        try {
            embeddings = embeddingModel.embed(validated);
        } catch (RuntimeException failure) {
            throw new EmbeddingException("Embedding batch call failed", failure);
        }
        if (embeddings == null) {
            throw new EmbeddingException("Embedding model returned no batch result", null);
        }
        if (embeddings.size() != validated.size()) {
            throw new EmbeddingException("Embedding model returned " + embeddings.size()
                    + " vectors for " + validated.size() + " texts", null);
        }
        List<float[]> copy = new ArrayList<>(embeddings.size());
        for (float[] embedding : embeddings) {
            copy.add(requireVector(embedding));
        }
        return List.copyOf(copy);
    }

    @Override
    public float[] embed(String text) {
        Objects.requireNonNull(text, "text");
        String validated = requireText(text);
        float[] embedding;
        try {
            embedding = embeddingModel.embed(validated);
        } catch (RuntimeException failure) {
            throw new EmbeddingException("Embedding call failed", failure);
        }
        return requireVector(embedding);
    }

    private static String requireText(String text) {
        if (text == null || text.isBlank()) {
            throw new EmbeddingException("Embedding text must not be null or blank", null);
        }
        return text;
    }

    private static float[] requireVector(float[] embedding) {
        if (embedding == null) {
            throw new EmbeddingException("Embedding model returned a null vector", null);
        }
        if (embedding.length == 0) {
            throw new EmbeddingException("Embedding model returned an empty vector", null);
        }
        for (float value : embedding) {
            if (!Float.isFinite(value)) {
                throw new EmbeddingException(
                        "Embedding model returned a vector with a non-finite value", null);
            }
        }
        return embedding;
    }
}
