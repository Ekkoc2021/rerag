package com.rerag.service.persistence;

import com.rerag.service.conversation.ConversationStore;
import com.rerag.service.conversation.ConversationStoreContract;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

@Tag("postgres")
@EnabledIfEnvironmentVariable(named = "RERAG_PG_URL", matches = "(?s).*\\S.*")
@SpringJUnitConfig(PostgresPersistenceTestConfig.class)
@TestPropertySource(properties = {
        "rerag.persistence.mode=jdbc"
})
class JdbcConversationStorePostgresTest extends ConversationStoreContract {

    @Autowired
    private ConversationStore conversationStore;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Override
    protected ConversationStore store() {
        return conversationStore;
    }

    @BeforeEach
    void cleanTables() {
        jdbcTemplate.update("DELETE FROM conversation_summary");
        jdbcTemplate.update("DELETE FROM conversation_message");
        jdbcTemplate.update("DELETE FROM conversation");
    }
}
