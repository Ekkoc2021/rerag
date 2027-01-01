package com.rerag.boot.api;

import com.rerag.service.cache.CacheKey;
import java.util.*;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FaqAliasesTest {
    @Test void appliesOnlyToReviewedPublicSingleTurn() {
        var aliases = new FaqAliases("光猫红灯怎么办|光猫亮红灯怎么处理");
        var q = "光猫亮红灯怎么处理";
        var key = new CacheKey(q,List.of("course"),Map.of(),Instant.EPOCH,1,"p");
        assertEquals("光猫红灯怎么办",aliases.identity(key));
        assertEquals(q,aliases.identity(new CacheKey(q,List.of("staff"),Map.of(),Instant.EPOCH,1,"p")));
        assertEquals(q,aliases.identity(new CacheKey(q,List.of("course"),Map.of(),Instant.EPOCH,1,"p","id","ctx")));
        assertThrows(IllegalArgumentException.class,()->new FaqAliases("套餐19|套餐29"));
        assertThrows(IllegalArgumentException.class,()->new FaqAliases("a|b;b|c"));
    }
}
