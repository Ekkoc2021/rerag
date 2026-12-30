package com.rerag.boot.telecom;

import org.junit.jupiter.api.Test;
import java.util.List;
import static com.rerag.boot.telecom.OperatorIndex.*;
import static org.junit.jupiter.api.Assertions.*;

class OperatorIndexTest {
    @Test void diversityDoesNotMutateRankingOrQuotes() {
        var first = new Candidate(null, .93, new double[]{1,0});
        var duplicate = new Candidate(null, .92, new double[]{1,0});
        var different = new Candidate(null, .81, new double[]{0,1});
        var pool = List.of(first, duplicate, different);
        assertEquals(List.of(first, duplicate), pick(pool, 2, 1));
        assertEquals(List.of(first, different), pick(pool, 2, .82));
        assertEquals(3, pick(pool, 6, .82).size());
        assertThrows(TelecomEncoder.Unavailable.class, () -> dot(new double[3], new double[2]));
    }

    @Test void numbersAndIdentifiersAreAtomic() {
        assertEquals(0, coverage(tokens("G123"), "g1234"));
        assertEquals(1, coverage(tokens("光 G123"), "g123 光"));
    }
}
