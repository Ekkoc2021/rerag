package com.rerag.boot.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * The management endpoints are opt-in. Without {@code rerag.document-api.enabled=true} they are
 * not mapped at all, so they answer 404 rather than 503: the feature is absent, not a temporarily
 * failing dependency. This is the documented choice for the switch.
 */
@SpringBootTest(properties = {
        "RERAG_LLM_BASE_URL=http://127.0.0.1:1",
        "RERAG_LLM_API_KEY=synthetic-test-key",
        "RERAG_LLM_CHAT_MODEL=synthetic-chat",
        "RERAG_LLM_EMBEDDING_MODEL=synthetic-embedding",
        "rerag.retrieval.mode=memory",
        "rerag.identity.users.alice=retail"
})
class DocumentApiDisabledTest {

    @Autowired
    private WebApplicationContext context;

    @MockitoBean
    private ChatModel chatModel;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void documentEndpointsAreAbsentUnlessExplicitlyEnabled() throws Exception {
        mockMvc.perform(get("/api/v1/knowledge-bases/retail/documents")
                        .header("X-User-Id", "alice"))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/v1/knowledge-bases/retail/documents")
                        .header("X-User-Id", "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"documentId":"disabled-doc","filename":"tariff.md",
                                 "content":"base:30 GEL","version":1,
                                 "dimensions":{"product":"OFF","region":"GE","channel":"shop"}}
                                """))
                .andExpect(status().isNotFound());
    }
}
