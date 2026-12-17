package com.rerag.service.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.common.ReragException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

class SpringAiEmbeddingProviderTest {

    @Test
    void delegatesSingleAndBatchEmbeddingsToTheModel() {
        FakeEmbeddingModel model = new FakeEmbeddingModel(
                Map.of("question", new float[]{1f, 2f}, "doc", new float[]{3f, 4f}));
        SpringAiEmbeddingProvider provider = new SpringAiEmbeddingProvider(model);

        assertThat(provider.embed("question")).containsExactly(1f, 2f);
        List<float[]> batch = provider.embedAll(List.of("doc", "question"));
        assertThat(batch).hasSize(2);
        assertThat(batch.get(0)).containsExactly(3f, 4f);
        assertThat(batch.get(1)).containsExactly(1f, 2f);
        assertThat(model.singleCalls).containsExactly("question");
        assertThat(model.batchCalls).containsExactly(List.of("doc", "question"));
    }

    @Test
    void wrapsModelFailuresAsTypedRuntimeExceptions() {
        IllegalStateException failure = new IllegalStateException("gateway down");
        SpringAiEmbeddingProvider provider =
                new SpringAiEmbeddingProvider(new FakeEmbeddingModel(Map.of(), failure));

        assertThatThrownBy(() -> provider.embed("question"))
                .isInstanceOf(EmbeddingException.class)
                .isInstanceOf(ReragException.class)
                .hasMessageContaining("Embedding")
                .satisfies(exception -> assertThat(((ReragException) exception).getCode())
                        .isEqualTo(EmbeddingException.ERROR_CODE))
                .hasCause(failure);
        assertThatThrownBy(() -> provider.embedAll(List.of("doc")))
                .isInstanceOf(EmbeddingException.class)
                .hasCause(failure);
    }

    @Test
    void nullModelResultsAreRejectedAsTypedFailures() {
        FakeEmbeddingModel nullSingle = new FakeEmbeddingModel(Map.of());
        nullSingle.nullSingle = true;
        assertThatThrownBy(() -> new SpringAiEmbeddingProvider(nullSingle).embed("question"))
                .isInstanceOf(EmbeddingException.class);

        FakeEmbeddingModel nullBatch = new FakeEmbeddingModel(Map.of());
        nullBatch.nullBatch = true;
        assertThatThrownBy(() -> new SpringAiEmbeddingProvider(nullBatch).embedAll(List.of("doc")))
                .isInstanceOf(EmbeddingException.class);

        FakeEmbeddingModel wrongSize = new FakeEmbeddingModel(Map.of("doc", new float[]{1f}));
        wrongSize.returnFewer = true;
        assertThatThrownBy(() -> new SpringAiEmbeddingProvider(wrongSize).embedAll(List.of("doc", "doc")))
                .isInstanceOf(EmbeddingException.class);
    }

    @Test
    void providerRejectsNullTextsAndNullVectors() {
        FakeEmbeddingModel nullVector = new FakeEmbeddingModel(Map.of());
        nullVector.nullVector = true;
        SpringAiEmbeddingProvider provider = new SpringAiEmbeddingProvider(nullVector);
        assertThatThrownBy(() -> provider.embed("question"))
                .isInstanceOf(EmbeddingException.class);
        assertThatThrownBy(() -> provider.embedAll(null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> provider.embed(null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new SpringAiEmbeddingProvider(null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void rejectsBlankTextInputsBeforeCallingTheModel() {
        FakeEmbeddingModel model = new FakeEmbeddingModel(
                Map.of("doc", new float[]{1f, 2f}));
        SpringAiEmbeddingProvider provider = new SpringAiEmbeddingProvider(model);

        for (String blank : new String[]{"", " ", "\t\n"}) {
            assertThatThrownBy(() -> provider.embed(blank))
                    .as("blank single text '%s'", blank)
                    .isInstanceOf(EmbeddingException.class);
            assertThatThrownBy(() -> provider.embedAll(List.of("doc", blank)))
                    .as("blank batch text '%s'", blank)
                    .isInstanceOf(EmbeddingException.class);
        }
        assertThatThrownBy(() -> provider.embedAll(java.util.Arrays.asList("doc", null)))
                .isInstanceOf(EmbeddingException.class);
        assertThat(model.singleCalls).isEmpty();
        assertThat(model.batchCalls).isEmpty();
    }

    @Test
    void rejectsZeroLengthAndNonFiniteVectorsAsTypedFailures() {
        Map<String, float[]> vectors = new java.util.LinkedHashMap<>();
        vectors.put("empty", new float[0]);
        vectors.put("nan", new float[]{0.1f, Float.NaN});
        vectors.put("infinity", new float[]{Float.POSITIVE_INFINITY, 0.2f});
        vectors.put("negative-infinity", new float[]{Float.NEGATIVE_INFINITY, 0.2f});
        FakeEmbeddingModel model = new FakeEmbeddingModel(vectors);
        SpringAiEmbeddingProvider provider = new SpringAiEmbeddingProvider(model);

        for (String text : vectors.keySet()) {
            assertThatThrownBy(() -> provider.embed(text))
                    .as("single vector for %s", text)
                    .isInstanceOf(EmbeddingException.class);
            assertThatThrownBy(() -> provider.embedAll(List.of(text)))
                    .as("batch vector for %s", text)
                    .isInstanceOf(EmbeddingException.class);
        }
    }

    private static final class FakeEmbeddingModel implements EmbeddingModel {
        private final Map<String, float[]> vectors;
        private final RuntimeException failure;
        private final List<String> singleCalls = new ArrayList<>();
        private final List<List<String>> batchCalls = new ArrayList<>();
        private boolean nullSingle;
        private boolean nullBatch;
        private boolean nullVector;
        private boolean returnFewer;

        private FakeEmbeddingModel(Map<String, float[]> vectors, RuntimeException failure) {
            this.vectors = vectors;
            this.failure = failure;
        }

        private FakeEmbeddingModel(Map<String, float[]> vectors) {
            this(vectors, null);
        }

        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public float[] embed(Document document) {
            throw new UnsupportedOperationException();
        }

        @Override
        public float[] embed(String text) {
            singleCalls.add(text);
            if (failure != null) {
                throw failure;
            }
            if (nullSingle) {
                return null;
            }
            if (nullVector) {
                return null;
            }
            return vectors.get(text);
        }

        @Override
        public List<float[]> embed(List<String> texts) {
            batchCalls.add(List.copyOf(texts));
            if (failure != null) {
                throw failure;
            }
            if (nullBatch) {
                return null;
            }
            if (nullVector) {
                List<float[]> result = new ArrayList<>();
                result.add(null);
                return result;
            }
            if (returnFewer) {
                return List.of(vectors.values().iterator().next());
            }
            List<float[]> result = new ArrayList<>();
            for (String text : texts) {
                result.add(vectors.get(text));
            }
            return result;
        }
    }
}
