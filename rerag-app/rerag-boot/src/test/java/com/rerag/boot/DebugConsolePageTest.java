package com.rerag.boot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * The debug console is a self-contained static page served from {@code static/debug}. This test
 * only checks that Spring serves it as HTML with the API endpoints wired into the form markup;
 * browser JavaScript is intentionally not executed here.
 */
@SpringBootTest(properties = {
        "RERAG_LLM_BASE_URL=http://127.0.0.1:1",
        "RERAG_LLM_API_KEY=synthetic-test-key",
        "RERAG_LLM_CHAT_MODEL=synthetic-chat",
        "RERAG_LLM_EMBEDDING_MODEL=synthetic-embedding",
        "rerag.retrieval.mode=memory"
})
class DebugConsolePageTest {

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
    void debugConsolePageIsServedAsHtmlWithTheExpectedFormsAndEndpoints() throws Exception {
        MvcResult result = mockMvc.perform(get("/debug/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andReturn();
        String html = result.getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertThat(html)
                .contains("id=\"userId\"")
                .contains("id=\"answerForm\"")
                .contains("id=\"answerDimensions\"")
                .contains("id=\"documentDimensions\"")
                .doesNotContain("productCode")
                .doesNotContain("answerProductCode")
                .doesNotContain("documentProductCode")
                .contains("id=\"traceForm\"")
                .contains("id=\"uploadForm\"")
                .contains("id=\"deleteForm\"")
                .contains("id=\"pdfFile\"")
                .contains("contentBase64")
                .contains("?version=")
                .contains("\"DELETE\"")
                .contains("\"/api/v1/answers\"")
                .contains("\"/api/v1/traces/\"")
                .contains("\"/api/v1/knowledge-bases/\"")
                .contains("\"/api/v1/documents/\"")
                .contains("endsWith(\".pdf\")")
                .contains("setAttribute(\"role\", \"alert\")")
                .contains("rerag.document-api.enabled=true")
                .contains("rerag.retrieval.mode=memory")
                .contains("X-User-Id")
                .doesNotContain("novalidate")
                .doesNotContain("innerHTML")
                .doesNotContain("https://")
                .doesNotContain("http://")
                .doesNotContain("<link")
                .doesNotContain("<script src");
    }
}
