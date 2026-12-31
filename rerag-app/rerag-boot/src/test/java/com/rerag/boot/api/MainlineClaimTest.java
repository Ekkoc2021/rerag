package com.rerag.boot.api;

import com.rerag.service.retrieval.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static com.rerag.boot.api.ClaimGate.*;
import static org.junit.jupiter.api.Assertions.*;

class MainlineClaimTest {
    @Test void onlyExactLinkedSpansAndCompleteCoveragePass() {
        var source = new EvidenceHit("doc:a",1,"章","连续稳定三十分钟才销障。",Map.of(),null,null,TrustLevel.OFFICIAL);
        var claims = new String[]{"必须连续稳定三十分钟。[1]"};
        var good = new Finding(1,"连续稳定三十分钟","SUPPORTED");
        assertTrue(accepts(new Report(true,new Finding[]{good}),claims,List.of(source)));
        assertFalse(accepts(new Report(false,new Finding[]{good}),claims,List.of(source)));
        assertFalse(accepts(new Report(true,new Finding[]{good}),new String[]{"答复[2]"},List.of(source)));
        for (Finding item : List.of(new Finding(1,"三十分钟内恢复","SUPPORTED"),
                new Finding(1,"连续稳定三十分钟","REJECT"),new Finding(2,"连续稳定三十分钟","SUPPORTED")))
            assertFalse(accepts(new Report(true,new Finding[]{item}),claims,List.of(source)));
    }
}
