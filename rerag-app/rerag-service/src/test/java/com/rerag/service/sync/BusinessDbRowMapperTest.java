package com.rerag.service.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.ingest.DocumentMetadata;
import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.IndexedChunk;
import com.rerag.service.retrieval.TrustLevel;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class BusinessDbRowMapperTest {

    private static final String TEMPLATE =
            "产品：{product}；地区：{region}；渠道：{channel}；月费：{price} GEL；生效：{valid_from}";
    private final BusinessDbRowMapper mapper = new BusinessDbRowMapper();

    @Test
    void rendersTemplateAndMapsStableCompositeKeyAndApplicability() {
        BusinessDbSourceConfig config = configBuilder().build();
        DocumentMetadata metadata = metadata();

        IndexedChunk chunk = mapper.mapRow(config, metadata, row());

        assertThat(chunk.space()).isEqualTo("retail");
        EvidenceHit hit = chunk.hit();
        assertThat(hit.chunkId()).isEqualTo(dbChunkId("tariff", "A", "GE", "shop"));
        assertThat(hit.sourceAnchor()).isEqualTo("row:A|GE|shop");
        assertThat(hit.documentVersion()).isEqualTo(1);
        assertThat(hit.text()).isEqualTo(
                "产品：A；地区：GE；渠道：shop；月费：30 GEL；生效：2026-01-01T00:00:00Z");
        assertThat(hit.dimensions()).containsEntry("product", "A")
                .containsEntry("region", "GE").containsEntry("channel", "shop");
        assertThat(hit.validFrom()).isEqualTo(Instant.parse("2026-01-01T00:00:00Z"));
        assertThat(hit.validUntil()).isEqualTo(Instant.parse("2026-07-01T00:00:00Z"));
        assertThat(hit.trust()).isEqualTo(TrustLevel.OFFICIAL);
    }

    @Test
    void resolvesColumnNamesCaseInsensitively() {
        BusinessDbSourceConfig config = configBuilder().build();
        Map<String, Object> upper = new HashMap<>();
        for (Map.Entry<String, Object> entry : row().entrySet()) {
            upper.put(entry.getKey().toUpperCase(), entry.getValue());
        }

        IndexedChunk chunk = mapper.mapRow(config, metadata(), upper);

        assertThat(chunk.hit().chunkId()).isEqualTo(dbChunkId("tariff", "A", "GE", "shop"));
        assertThat(chunk.hit().text()).contains("月费：30 GEL");
    }

    @Test
    void failsOnUnknownPlaceholderAndNullPlaceholderValue() {
        BusinessDbSourceConfig unknown = configBuilder()
                .textTemplate("产品：{product}；未知：{missing}")
                .build();
        assertThatThrownBy(() -> mapper.mapRow(unknown, metadata(), row()))
                .isInstanceOf(BusinessDbMappingException.class)
                .hasMessageContaining("missing");

        Map<String, Object> nullPrice = row();
        nullPrice.put("price", null);
        BusinessDbSourceConfig config = configBuilder().build();
        assertThatThrownBy(() -> mapper.mapRow(config, metadata(), nullPrice))
                .isInstanceOf(BusinessDbMappingException.class)
                .hasMessageContaining("price");
    }

    @Test
    void failsWhenRequiredApplicabilityColumnIsNullOrBlank() {
        BusinessDbSourceConfig config = configBuilder().build();
        Map<String, Object> nullProduct = row();
        nullProduct.put("product", null);
        assertThatThrownBy(() -> mapper.mapRow(config, metadata(), nullProduct))
                .isInstanceOf(BusinessDbMappingException.class)
                .hasMessageContaining("product");

        Map<String, Object> blankRegion = row();
        blankRegion.put("region", "  ");
        assertThatThrownBy(() -> mapper.mapRow(config, metadata(), blankRegion))
                .isInstanceOf(BusinessDbMappingException.class)
                .hasMessageContaining("region");

        Map<String, Object> missingChannel = row();
        missingChannel.remove("channel");
        assertThatThrownBy(() -> mapper.mapRow(config, metadata(), missingChannel))
                .isInstanceOf(BusinessDbMappingException.class)
                .hasMessageContaining("channel");
    }

    @Test
    void parsesValidityAndEnforcesHalfOpenWindow() {
        BusinessDbSourceConfig config = configBuilder().build();
        Map<String, Object> expired = row();
        expired.put("valid_from", "2026-07-01T00:00:00Z");
        expired.put("valid_until", "2026-01-01T00:00:00Z");
        assertThatThrownBy(() -> mapper.mapRow(config, metadata(), expired))
                .isInstanceOf(BusinessDbMappingException.class)
                .hasMessageContaining("validUntil");

        Map<String, Object> equal = row();
        equal.put("valid_from", "2026-01-01T00:00:00Z");
        equal.put("valid_until", "2026-01-01T00:00:00Z");
        assertThatThrownBy(() -> mapper.mapRow(config, metadata(), equal))
                .isInstanceOf(BusinessDbMappingException.class);

        Map<String, Object> malformed = row();
        malformed.put("valid_from", "not-a-date");
        assertThatThrownBy(() -> mapper.mapRow(config, metadata(), malformed))
                .isInstanceOf(BusinessDbMappingException.class)
                .hasMessageContaining("valid_from");

        Map<String, Object> unbounded = row();
        unbounded.put("valid_from", null);
        unbounded.put("valid_until", null);
        BusinessDbSourceConfig withoutTemplateValidity = configBuilder()
                .textTemplate("产品：{product}").build();
        IndexedChunk chunk = mapper.mapRow(withoutTemplateValidity, metadata(), unbounded);
        assertThat(chunk.hit().validFrom()).isNull();
        assertThat(chunk.hit().validUntil()).isNull();
    }

    @Test
    void mapsTrustLevelColumnAndFallsBackToConfiguredDefault() {
        BusinessDbSourceConfig withColumn = configBuilder().trustLevelColumn("trust_level").build();
        Map<String, Object> experience = row();
        experience.put("trust_level", "experience");
        assertThat(mapper.mapRow(withColumn, metadata(), experience).hit().trust())
                .isEqualTo(TrustLevel.EXPERIENCE);

        Map<String, Object> missingValue = row();
        missingValue.put("trust_level", null);
        assertThat(mapper.mapRow(withColumn, metadata(), missingValue).hit().trust())
                .isEqualTo(TrustLevel.OFFICIAL);

        Map<String, Object> invalid = row();
        invalid.put("trust_level", "bogus");
        assertThatThrownBy(() -> mapper.mapRow(withColumn, metadata(), invalid))
                .isInstanceOf(BusinessDbMappingException.class)
                .hasMessageContaining("trust_level");

        BusinessDbSourceConfig defaultOnly = configBuilder()
                .trustLevelDefault(TrustLevel.EXPERIENCE).build();
        assertThat(mapper.mapRow(defaultOnly, metadata(), row()).hit().trust())
                .isEqualTo(TrustLevel.EXPERIENCE);
    }

    @Test
    void mapsAllRowsAndDoesNotEmitPartialResultWhenAnyRowFails() {
        BusinessDbSourceConfig config = configBuilder().build();
        Map<String, Object> bad = row();
        bad.put("price", null);
        assertThatThrownBy(() -> mapper.mapRows(config, metadata(), List.of(row(), bad)))
                .isInstanceOf(BusinessDbMappingException.class);
    }

    @Test
    void rejectsNulCharactersInRenderedTextOrKey() {
        BusinessDbSourceConfig config = configBuilder().build();
        Map<String, Object> nulPrice = row();
        nulPrice.put("price", "30\0GEL");
        assertThatThrownBy(() -> mapper.mapRow(config, metadata(), nulPrice))
                .isInstanceOf(BusinessDbMappingException.class);

        Map<String, Object> nulPrimaryKey = row();
        nulPrimaryKey.put("product", "A\0B");
        assertThatThrownBy(() -> mapper.mapRow(config, metadata(), nulPrimaryKey))
                .isInstanceOf(BusinessDbMappingException.class)
                .hasMessageContaining("NUL");
    }

    @Test
    void rejectsBlankRenderedTextAsMappingException() {
        BusinessDbSourceConfig config = configBuilder().textTemplate("{price}").build();
        Map<String, Object> blankPrice = row();
        blankPrice.put("price", "   ");
        assertThatThrownBy(() -> mapper.mapRow(config, metadata(), blankPrice))
                .isInstanceOf(BusinessDbMappingException.class)
                .hasMessageContaining("text");

        Map<String, Object> emptyPrice = row();
        emptyPrice.put("price", "");
        assertThatThrownBy(() -> mapper.mapRow(config, metadata(), emptyPrice))
                .isInstanceOf(BusinessDbMappingException.class)
                .hasMessageContaining("text");
    }

    @Test
    void chunkIdEncodesCompositeKeyUnambiguouslyAndCannotCollideWithDelimitersOrParserIds() {
        BusinessDbSourceConfig config = configBuilder()
                .primaryKeyColumns(List.of("k1", "k2"))
                .textTemplate("文本：{k1}-{k2}")
                .build();
        Map<String, Object> pipe1 = compositeRow("A|B", "C");
        Map<String, Object> pipe2 = compositeRow("A", "B|C");
        Map<String, Object> colon1 = compositeRow("A:B", "C");
        Map<String, Object> colon2 = compositeRow("A", "B:C");

        String idPipe1 = mapper.mapRow(config, metadata(), pipe1).hit().chunkId();
        String idPipe2 = mapper.mapRow(config, metadata(), pipe2).hit().chunkId();
        String idColon1 = mapper.mapRow(config, metadata(), colon1).hit().chunkId();
        String idColon2 = mapper.mapRow(config, metadata(), colon2).hit().chunkId();

        assertThat(idPipe1).startsWith("db:tariff:");
        assertThat(idPipe1).isNotEqualTo(idPipe2);
        assertThat(idColon1).isNotEqualTo(idColon2);
        assertThat(idPipe1).isNotEqualTo(idColon1);
        assertThat(idPipe1).doesNotStartWith("tariff:");
        assertThat(idPipe1).isEqualTo(dbChunkId("tariff", "A|B", "C"));
    }

    @Test
    void interpretsZonelessTimestampsAsUtc() {
        BusinessDbSourceConfig config = configBuilder()
                .textTemplate("产品：{product}").build();
        Map<String, Object> row = row();
        row.put("valid_from", LocalDate.parse("2026-01-01"));
        row.put("valid_until", LocalDateTime.parse("2026-07-01T00:00:00"));

        IndexedChunk chunk = mapper.mapRow(config, metadata(), row);

        assertThat(chunk.hit().validFrom()).isEqualTo(Instant.parse("2026-01-01T00:00:00Z"));
        assertThat(chunk.hit().validUntil()).isEqualTo(Instant.parse("2026-07-01T00:00:00Z"));
    }

    private static Map<String, Object> compositeRow(String k1, String k2) {
        Map<String, Object> row = new HashMap<>();
        row.put("k1", k1);
        row.put("k2", k2);
        row.put("product", "A");
        row.put("region", "GE");
        row.put("channel", "shop");
        row.put("valid_from", null);
        row.put("valid_until", null);
        return row;
    }

    private static String dbChunkId(String sourceId, String... pkValues) {
        String json = Arrays.stream(pkValues)
                .map(value -> "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(Collectors.joining(",", "[", "]"));
        return "db:" + sourceId + ":"
                + Base64.getUrlEncoder().withoutPadding()
                        .encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, Object> row() {
        Map<String, Object> row = new HashMap<>();
        row.put("product", "A");
        row.put("region", "GE");
        row.put("channel", "shop");
        row.put("price", 30);
        row.put("valid_from", "2026-01-01T00:00:00Z");
        row.put("valid_until", "2026-07-01T00:00:00Z");
        return row;
    }

    private static DocumentMetadata metadata() {
        return new DocumentMetadata("tariff", 1, "retail", TrustLevel.OFFICIAL,
                Map.of(), null, null);
    }

    private static RowMapperConfigBuilder configBuilder() {
        return new RowMapperConfigBuilder();
    }

    private static final class RowMapperConfigBuilder {
        private String textTemplate = TEMPLATE;
        private String trustLevelColumn;
        private TrustLevel trustLevelDefault = TrustLevel.OFFICIAL;
        private List<String> primaryKeyColumns = List.of("product", "region", "channel");

        RowMapperConfigBuilder textTemplate(String value) {
            this.textTemplate = value;
            return this;
        }

        RowMapperConfigBuilder primaryKeyColumns(List<String> value) {
            this.primaryKeyColumns = value;
            return this;
        }

        RowMapperConfigBuilder trustLevelColumn(String value) {
            this.trustLevelColumn = value;
            return this;
        }

        RowMapperConfigBuilder trustLevelDefault(TrustLevel value) {
            this.trustLevelDefault = value;
            return this;
        }

        BusinessDbSourceConfig build() {
            return new BusinessDbSourceConfig("tariff", "TARIFF", null,
                    primaryKeyColumns, textTemplate,
                    Map.of("product", "product", "region", "region", "channel", "channel"),
                    "valid_from", "valid_until",
                    trustLevelColumn, trustLevelDefault, "updated_at", "retail", null, 0, 0);
        }
    }
}
