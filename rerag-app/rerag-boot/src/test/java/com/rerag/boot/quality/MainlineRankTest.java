package com.rerag.boot.quality;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static com.rerag.boot.quality.RankTrainer.*;

class MainlineRankTest {
    @Test void holdoutDeduplicatesAndSmallSetsCannotShip() {
        var one=new Example("套餐月租","标准套餐月租39","备件");
        var report=train(List.of(one,one,new Example("宽带装维","宽带装维队","月租"),
                new Example("光猫状态","光猫状态红灯","积分"),new Example("链路抖动","链路抖动","网厅")));
        assertEquals(4,report.groups());
        assertEquals(4,report.hard());
        assertEquals(0,report.ceiling());
        assertTrue(report.weights().adjustment("光猫","光猫状态")>0);
        assertTrue(report.weights().adjustment("光猫","光猫状态")<=.15);
        assertThrows(ResponseStatusException.class,()->train(List.of(one,one)));
        assertThrows(ResponseStatusException.class,()->train(List.of(one,new Example("套餐月租？","备件","标准套餐月租39"))));
    }

    @Test void gateRequiresPositiveGainAgainstBothArmsAndNoRegressions() {
        assertEquals(10,new Report(40,37,36,38,0,null).ceiling());
        assertEquals(0,new Report(40,37,36,38,1,null).ceiling());
        assertEquals(0,new Report(40,37,38,38,0,null).ceiling());
        assertFalse(RankRegistry.OFF.active());
    }
}
