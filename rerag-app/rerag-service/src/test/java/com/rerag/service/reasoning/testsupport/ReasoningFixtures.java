package com.rerag.service.reasoning.testsupport;

import com.rerag.service.reasoning.ReasoningRequest;
import com.rerag.service.reasoning.RequestScope;
import com.rerag.service.reasoning.SubQuestion;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.EvidenceQuery;
import com.rerag.service.retrieval.IndexedChunk;
import java.time.Instant;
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

    public static ReasoningRequest request(String question, Set<String> grants) {
        return new ReasoningRequest(question, shopScope(grants));
    }

    public static ReasoningRequest request(String question, RequestScope scope) {
        return new ReasoningRequest(question, scope);
    }

    public static RequestScope shopScope(Set<String> grants) {
        return new RequestScope(PRODUCT, REGION, SHOP, TODAY, grants);
    }

    public static RequestScope scope(String productCode, String region, String channel, Instant asOf,
                                     Set<String> grants) {
        return new RequestScope(productCode, region, channel, asOf, grants);
    }

    public static EvidenceQuery.Request criteria(String question, String channel) {
        return criteria(question, channel, TODAY);
    }

    public static EvidenceQuery.Request criteria(String question, String channel, Instant asOf) {
        return criteria(question, PRODUCT, REGION, channel, asOf);
    }

    public static EvidenceQuery.Request criteria(String question, String productCode, String region,
                                                 String channel, Instant asOf) {
        return new EvidenceQuery.Request(question, productCode, region, channel, asOf, 5);
    }

    public static SubQuestion subQuestion(String id, String question, EvidenceQuery.Request criteria) {
        return new SubQuestion(id, question, criteria);
    }

    public static IndexedChunk tariff(String id, String channel, Instant from, Instant until, String price) {
        return tariff(PRODUCT, id, channel, from, until, price);
    }

    public static IndexedChunk tariff(String productCode, String id, String channel, Instant from,
                                      Instant until, String price) {
        return new IndexedChunk(hit(productCode, id, price), "retail", productCode, REGION, channel,
                from, until);
    }

    public static IndexedChunk chunk(String id, String space, String text) {
        return new IndexedChunk(hit(id, text), space, PRODUCT, REGION, SHOP, YESTERDAY, null);
    }

    public static EvidenceHit hit(String id, String text) {
        return hit(PRODUCT, id, text);
    }

    public static EvidenceHit hit(String productCode, String id, String text) {
        return new EvidenceHit(id, 1, "catalog/" + productCode + "#" + id, text);
    }
}
