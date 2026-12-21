package com.rerag.service.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class MigrationScriptTest {

    @Test
    void postgresqlUpgradeScriptAddsBackfillsAndDropsLegacyDimensions() throws IOException {
        try (InputStream stream = getClass().getClassLoader().getResourceAsStream(
                "db/migration-from-fixed-dimensions.sql")) {
            assertThat(stream).isNotNull();
            String script = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(script)
                    .contains("ALTER TABLE document_catalog")
                    .contains("ALTER TABLE answer_trace")
                    .contains("ADD COLUMN IF NOT EXISTS dimensions TEXT")
                    .contains("jsonb_strip_nulls(jsonb_build_object")
                        .contains("'product', product_code")
                    .contains("ALTER COLUMN dimensions SET NOT NULL")
                    .contains("DROP COLUMN IF EXISTS product_code")
                    .contains("DROP COLUMN IF EXISTS region")
                    .contains("DROP COLUMN IF EXISTS channel");
        }
    }

    @Test
    void contextManagementMigrationAddsEveryTraceColumnAndMessageRequestHash()
            throws IOException {
        try (InputStream stream = getClass().getClassLoader().getResourceAsStream(
                "db/migration-context-management.sql")) {
            assertThat(stream).isNotNull();
            String script = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(script)
                    .contains("ALTER TABLE answer_trace")
                    .contains("ADD COLUMN IF NOT EXISTS conversation_id TEXT")
                    .contains("ADD COLUMN IF NOT EXISTS message_id TEXT")
                    .contains("ADD COLUMN IF NOT EXISTS turn_seq BIGINT")
                    .contains("ADD COLUMN IF NOT EXISTS rewritten_question TEXT")
                    .contains("ADD COLUMN IF NOT EXISTS context_strategy TEXT")
                    .contains("ADD COLUMN IF NOT EXISTS summary_version TEXT")
                    .contains("ADD COLUMN IF NOT EXISTS context_item_count INTEGER")
                    .contains("ADD COLUMN IF NOT EXISTS context_tokens INTEGER")
                    .contains("ADD COLUMN IF NOT EXISTS context_degraded BOOLEAN")
                    .contains("ADD COLUMN IF NOT EXISTS rewrite_degraded BOOLEAN")
                    .contains("ADD COLUMN IF NOT EXISTS recalled_seqs TEXT")
                    .contains("ALTER TABLE conversation_message")
                    .contains("ADD COLUMN IF NOT EXISTS request_hash TEXT");
        }
    }
}
