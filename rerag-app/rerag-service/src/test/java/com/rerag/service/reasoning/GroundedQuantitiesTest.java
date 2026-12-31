package com.rerag.service.reasoning;

import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.TrustLevel;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.*;

class GroundedQuantitiesTest {
    private boolean verified(String explanation, String value) {
        var hit = new EvidenceHit("d:value",1,"规则","【试验】依据："+value+"。",
                Map.of(),null,null,TrustLevel.OFFICIAL);
        String text = explanation+"，依据为「"+value+"」[e1]。";
        return GroundedGeneration.verify(text,List.of(hit),List.of(hit),Map.of(hit,value)).verified();
    }

    @ParameterizedTest
    @CsvSource({
            "一天最多受理八单,每天最多受理8单",
            "一天有额度上限,每日最高300元",
            "每周最多受理二十次,每周最多受理20次",
            "等待2小时,等待两小时",
            "每人限一百零五元,每人限105元",
            "上限为一千零三十元,上限为1030元",
            "最多八台,最多8台",
            "最多8台,最多8台",
            "最多八笔,最多8笔",
            "提交2件,提交两件",
            "每小时限五通,每小时限5通",
            "两个工作日,2工作日",
            "一次性赠送三十分钟,一次性赠送30分钟"
    })
    void equivalentRepresentationsStayLocal(String wording, String literal) {
        assertTrue(verified(wording,literal));
    }

    @ParameterizedTest
    @CsvSource({
            "一天内可完成,每天最高300元",
            "一周最多受理八单,每天最多受理8单",
            "每月最多受理八单,每天最多受理8单",
            "两十元,20元",
            "等候负二小时,等候两小时",
            "一天后最多受理八单,每天最多受理8单",
            "十一天最多受理八单,每天最多受理8单",
            "第一天最多受理八单,每天最多受理8单",
            "每人限四百元,每人限4000元",
            "每人限五百美元,每人限500元",
            "二十分钟,一百二十分钟",
            "等待两天,等待2小时",
            "等待一小时,等待1.5小时",
            "限两台,限三台",
            "最多退八笔,最多退两笔",
            "提交八件,提交两件",
            "允许拨八通,允许拨两通",
            "每次最高500元,每天最高500元",
            "每小时最高300元,每日最高300元",
            "每天限五元,每笔限五元",
            "每分钟限八台,每人限8台",
            "每户限两台,每人限两台",
            "单笔限三件,每天限3件",
            "限八台,限18台",
            "限一百二元,限102元",
            "免费五米,免费五厘米",
            "等待二小时,等待12小时"
    })
    void noDurationUnitSignOrPartialNumberMatches(String wording, String literal) {
        assertFalse(verified(wording,literal));
    }

    @Test void nonCanonicalNumbersCannotBeGuessed() {
        assertEquals("21",GroundedQuantities.canonical("二十一"));
        assertEquals("2000",GroundedQuantities.canonical("两千"));
        assertEquals("一千五",GroundedQuantities.canonical("一千五"));
        assertEquals("一万",GroundedQuantities.canonical("一万"));
    }
}
