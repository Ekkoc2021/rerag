package com.rerag.boot.api;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModelWindowTest {
    @Test void nearestRankMissingAndAge() {
        var clock = new AtomicLong();
        var window = new ModelWindow(clock::get);
        for (int i=100;i>0;i--) window.record("a",i,i!=1,i==1?null:10,2);
        assertEquals(new ModelWindow.Report(100,1,1,990,198,50,95,99),window.reports().get("a"));
        clock.set(900001);
        assertTrue(window.reports().isEmpty());
        for (int i=0;i<=ModelWindow.SIZE;i++) window.record("a",1,true,10,2);
        assertEquals(ModelWindow.SIZE,window.reports().get("a").calls());
    }
}
