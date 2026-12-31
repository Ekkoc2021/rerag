package com.rerag.boot.telecom;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.ObjectMapper;
import java.util.List;
import static com.rerag.boot.telecom.OperatorIndex.*;
import static com.rerag.boot.telecom.FactBook.*;
import static org.junit.jupiter.api.Assertions.*;

class TelecomFactsTest {
    private final FactBook book;

    TelecomFactsTest() throws Exception {
        var mapper = new ObjectMapper();
        book = new FactBook(List.of(mapper.readValue(new ClassPathResource("telecom/pages.json")
                .getContentAsByteArray(), Page[].class)), List.of(mapper.readValue(
                new ClassPathResource("telecom/facts.json").getContentAsByteArray(), Topic[].class)));
    }

    @Test void oldClientsOmitReviewAndNeverSpendModelQuota() {
        var request = new ObjectMapper().readValue(
                "{\"scene\":\"SHOP\",\"question\":\"月租\"}", TelecomController.Question.class);
        assertFalse(request.requestsReview());
    }

    @Test void resolvesTwoFieldsWithoutUsingWrongLine() {
        var plan = book.plan(Scene.NETWORK, "青石主路由抖动报谁，多久能销障");
        assertEquals(2,plan.expected().size());
        var result = book.answer(plan, new Ranking(Method.HARD,
                List.of(new Hit("F2-3","备用路","一小时",.9))));
        assertEquals(List.of("F1-2","F1-3"),result.supplemental());
        assertEquals("VERIFIED",result.outcome());
        assertEquals("INCOMPLETE",book.decide(plan,List.of(result.claims().getFirst()),List.of(),"TEST").outcome());
    }

    @Test void recoversBothObservedMisses() {
        assertEquals(List.of("月费","保号期限"),book.plan(Scene.SHOP,"梧桐主卡保号要花多少能留几个月")
                .expected().stream().map(Claim::field).toList());
        assertEquals(List.of("责任班组"),book.plan(Scene.NETWORK,"竹溪核心链路告警应该交给哪个小组")
                .expected().stream().map(Claim::field).toList());
    }

    @Test void rejectsMismatchesAndDuplicates() {
        var plan = book.plan(Scene.SHOP,"银杏卡营业厅月租");
        var only = plan.expected().getFirst();
        for (var claims : List.of(List.of(only,only),
                List.of(new Claim(only.field(),"A1-1",only.quote())),
                List.of(new Claim(only.field(),only.source(),"标准月租为39元起。")),
                List.of(new Claim(only.field(),only.source(),"标准年租为39元。")))) {
            assertTrue(book.decide(plan,claims,List.of(),"TEST").claims().isEmpty());
        }
    }

    @Test void stopsOnMissingScopeOrMixedEntities() {
        assertEquals("CLARIFY_SCOPE",book.plan(Scene.SHOP,"银杏卡月租").outcome());
        assertEquals("CLARIFY_SCOPE",book.plan(Scene.SHOP,"银杏卡线上和营业厅月租").outcome());
        assertEquals("CLARIFY_OBJECT",book.plan(Scene.SHOP,"银杏和云杉月租").outcome());
        assertEquals("NOT_SUPPORTED",book.plan(Scene.SHOP,"银杏营业厅月租和赔偿金额").outcome());
        assertEquals("WRONG_SCENE",book.plan(Scene.FIELD,"银杏卡营业厅月租").outcome());
    }
}
