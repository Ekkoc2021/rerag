package com.rerag.service.reasoning.testsupport;

import com.rerag.service.reasoning.AnswerDraft;
import com.rerag.service.reasoning.AnswerGenerator;
import com.rerag.service.reasoning.ReasoningRequest;
import com.rerag.service.reasoning.RequestScope;
import com.rerag.service.reasoning.SubQuestion;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Synthetic tariff fixtures shared by the acceptance tests. */
public final class ReasoningFixtures {

    public static final Instant TODAY = Instant.parse("2026-06-01T00:00:00Z");
    public static final Instant YESTERDAY = TODAY.minusSeconds(86_400);
    public static final Instant TOMORROW = TODAY.plusSeconds(86_400);

    public static final String PRODUCT = "A";
    public static final String REGION = "GE";
    public static final String SHOP = "shop";
    public static final String WEB = "web";

    public static final Set<String> RETAIL = Set.of("retail");
    public static final Set<String> PRIVATE = Set.of("private");

    private ReasoningFixtures() {
    }

    public static Map<String, String> dims(String product, String region, String channel) {
        Map<String, String> dimensions = new LinkedHashMap<>();
        if (product != null) {
            dimensions.put("product", product);
        }
        dimensions.put("region", region);
        dimensions.put("channel", channel);
        return dimensions;
    }

    public static Map<String, String> dims() {
        return dims(PRODUCT, REGION, SHOP);
    }

    public static ReasoningRequest request(String question, Set<String> grants) {
        return new ReasoningRequest(question, shopScope(grants));
    }

    public static ReasoningRequest request(String question, RequestScope scope) {
        return new ReasoningRequest(question, scope);
    }

    public static RequestScope shopScope(Set<String> grants) {
        return new RequestScope(dims(PRODUCT, REGION, SHOP), TODAY, grants);
    }

    public static RequestScope scope(String productCode, String region, String channel, Instant asOf,
                                     Set<String> grants) {
        return new RequestScope(dims(productCode, region, channel), asOf, grants);
    }

    public static EvidenceQuery.Request criteria(String question, String channel) {
        return criteria(question, channel, TODAY);
    }

    public static EvidenceQuery.Request criteria(String question, String channel, Instant asOf) {
        return criteria(question, PRODUCT, REGION, channel, asOf);
    }

    public static EvidenceQuery.Request criteria(String question, String productCode, String region,
                                                 String channel, Instant asOf) {
        return new EvidenceQuery.Request(question, dims(productCode, region, channel), asOf, 5);
    }

    public static SubQuestion subQuestion(String id, String question, EvidenceQuery.Request criteria) {
        return new SubQuestion(id, question, criteria);
    }

    public static IndexedChunk tariff(String id, String channel, Instant from, Instant until, String price) {
        return tariff(PRODUCT, id, channel, from, until, price, TrustLevel.OFFICIAL);
    }

    public static IndexedChunk tariff(String id, String channel, Instant from, Instant until, String price,
                                      TrustLevel trust) {
        return tariff(PRODUCT, id, channel, from, until, price, trust);
    }

    public static IndexedChunk tariff(String productCode, String id, String channel, Instant from,
                                      Instant until, String price) {
        return tariff(productCode, id, channel, from, until, price, TrustLevel.OFFICIAL);
    }

    public static IndexedChunk tariff(String productCode, String id, String channel, Instant from,
                                      Instant until, String price, TrustLevel trust) {
        return new IndexedChunk(hit(productCode, id, channel, from, until, price, trust), "retail");
    }

    public static IndexedChunk chunk(String id, String space, String text) {
        return new IndexedChunk(hit(PRODUCT, id, SHOP, YESTERDAY, null, text, TrustLevel.OFFICIAL), space);
    }

    public static EvidenceHit hit(String id, String text) {
        return hit(PRODUCT, id, text);
    }

    public static EvidenceHit hit(String productCode, String id, String text) {
        return hit(productCode, id, SHOP, YESTERDAY, null, text, TrustLevel.OFFICIAL);
    }

    public static EvidenceHit hit(String productCode, String id, String channel, Instant from,
                                  Instant until, String text, TrustLevel trust) {
        return new EvidenceHit(id, 1, "catalog/" + productCode + "#" + id, text,
                dims(productCode, REGION, channel), from, until, trust);
    }

    /**
     * A deterministic generator for tests that only care whether the graph reaches a verified
     * answer. It cites every eligible hit with the same opaque numbering the production verifier
     * uses (chunkId@version order) and contains no numeric tokens, so it passes verification.
     */
    public static AnswerGenerator answeringWithAllEvidence() {
        return (question, evidence) -> {
            List<EvidenceHit> ordered = new ArrayList<>(new LinkedHashSet<>(evidence));
            ordered.sort(Comparator.comparing(hit -> hit.chunkId() + "@" + hit.documentVersion()));
            if (ordered.isEmpty()) {
                return new AnswerDraft.Refused("没有可用证据");
            }
            StringBuilder answer = new StringBuilder("根据证据作答");
            for (int index = 0; index < ordered.size(); index++) {
                answer.append(" [e").append(index + 1).append(']');
            }
            return new AnswerDraft.Answered(answer.append('。').toString(), List.copyOf(ordered));
        };
    }
}
