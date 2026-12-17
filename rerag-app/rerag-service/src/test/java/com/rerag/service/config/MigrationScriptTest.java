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
}
