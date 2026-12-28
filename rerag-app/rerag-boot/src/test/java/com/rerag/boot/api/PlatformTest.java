package com.rerag.boot.api;

import com.rerag.boot.iam.Permission;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;

class PlatformTest {
    @Test void requiredRolesForMonitoringAndJobs() {
        assertFalse(LabAccessTest.allowed(Permission.READ,"POST","/api/v1/platform/jobs"));
        assertFalse(LabAccessTest.allowed(Permission.READ,"GET","/actuator/prometheus"));
        assertTrue(LabAccessTest.allowed(Permission.OPERATE,"GET","/actuator/prometheus"));
        assertFalse(LabAccessTest.allowed(Permission.OPERATE,"GET","/actuator/env"));
        assertTrue(LabAccessTest.allowed(Permission.OPERATE,"POST","/api/v1/platform/vectors"));
    }

    @Test void oidcRequiresCorrectAudienceTenantAndSubjectAfterDecoding() {
        Jwt jwt=Jwt.withTokenValue("example").header("alg","RS256").subject("learner").claim("tenant","blue")
                .audience(List.of("qa")).expiresAt(Instant.now().plusSeconds(60)).build();
        var gate=new EnterpriseIdentity(token->jwt,"qa","blue");
        assertTrue(gate.matches("learner","Bearer example"));
        assertFalse(gate.matches("curator","Bearer example"));
        assertFalse(new EnterpriseIdentity(token->jwt,"qa","primary").matches("learner","Bearer example"));
        assertFalse(new EnterpriseIdentity(token->jwt,"other","blue").matches("learner","Bearer example"));
        assertFalse(new EnterpriseIdentity(token->{throw new JwtException("invalid");},"qa","blue")
                .matches("learner","Bearer example"));
    }

    @Test void relayPreservesMessagesAndStopsAfterOneFallback() {
        var model=mock(ChatModel.class);
        var db=mock(JdbcTemplate.class);
        var response=new ChatResponse(List.of());
        var options=org.springframework.ai.chat.prompt.ChatOptions.builder().model("primary").build();
        when(model.getOptions()).thenReturn(options);
        when(model.call(any(Prompt.class))).thenThrow(new IllegalStateException("provider")).thenReturn(response);
        var meter=new SimpleMeterRegistry();
        var guard=new ModelControl.Controlled(model,db,meter,"secondary");
        assertSame(options,guard.getOptions());
        assertSame(response,guard.call(new Prompt("test")));
        var captured=ArgumentCaptor.forClass(Prompt.class);
        verify(model,times(2)).call(captured.capture());
        assertEquals("test",captured.getValue().getContents());
        assertEquals("secondary",captured.getValue().getOptions().getModel());
    }

    @Test void repeatedFailuresOpenTheCircuit() {
        var model=mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenThrow(new IllegalStateException("provider"));
        var guard=new ModelControl.Controlled(model,mock(JdbcTemplate.class),new SimpleMeterRegistry(),"");
        for(int i=0;i<5;i++) assertThrows(IllegalStateException.class,()->guard.call(new Prompt("test")));
        verify(model,times(4)).call(any(Prompt.class));
    }
}
