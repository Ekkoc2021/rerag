package com.rerag.boot.api;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DrainPolicyTest {
    @Test void closingIsTerminalAndCancellationStaysOpen() {
        var policy = new DrainPolicy();
        String api = "/api/v1/answers";
        assertFalse(policy.rejects("POST",api));
        policy.ready(false);
        assertTrue(policy.rejects("POST",api));
        assertTrue(policy.rejects("POST",api+"/stream"));
        assertFalse(policy.rejects("POST",api+"/cancel"));
        assertTrue(policy.rejects("POST","/api/v1/platform/jobs"));
        policy.ready(true);
        assertFalse(policy.rejects("POST",api));
        policy.close();
        policy.ready(true);
        assertTrue(policy.rejects("POST",api));
    }
}
