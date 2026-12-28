package com.rerag.boot.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.rerag.service.observ.TraceStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** The trace endpoint must exist even when no trace adapter is wired. */
class TraceControllerTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        var provider = new DefaultListableBeanFactory().getBeanProvider(TraceStore.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new TraceController(provider, actor -> java.util.Optional.empty()))
                .setControllerAdvice(new ApiExceptionHandler())
                .build();
    }

    @Test
    void withoutATraceStoreEveryTraceIdIs404() throws Exception {
        mockMvc.perform(get("/api/v1/traces/{traceId}", "any-id")
                        .header("X-User-Id", "alice"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RERAG_TRACE_NOT_FOUND"));
    }

    @Test
    void aMissingIdentityIs403EvenWithoutAStore() throws Exception {
        mockMvc.perform(get("/api/v1/traces/{traceId}", "any-id"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("RERAG_USER_NOT_AUTHORIZED"));
    }
}
