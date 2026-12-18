package com.rerag.service.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DocumentMetadataTest {

    private static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant UNTIL = Instant.parse("2026-07-01T00:00:00Z");

    @Test
    void keepsGenericDimensionsAndValidityWindow() {
        var metadata = new DocumentMetadata("doc-1", 2, "retail", TrustLevel.OFFICIAL,
                Map.of("product", "A", "region", "GE", "channel", "shop"), FROM, UNTIL);

        assertThat(metadata.documentId()).isEqualTo("doc-1");
        assertThat(metadata.version()).isEqualTo(2);
        assertThat(metadata.dimensions()).containsEntry("product", "A")
                .containsEntry("region", "GE").containsEntry("channel", "shop");
        assertThat(metadata.validFrom()).isEqualTo(FROM);
        assertThat(metadata.validUntil()).isEqualTo(UNTIL);
    }

    @Test
    void rejectsInvalidIdentityAndScope() {
        assertThatThrownBy(() -> metadata(" ", 1, "retail"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata("doc", 0, "retail"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata("doc", -1, "retail"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata("doc", 1, "  "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DocumentMetadata("doc", 1, "retail", TrustLevel.OFFICIAL,
                null, null, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new DocumentMetadata("doc", 1, "retail", TrustLevel.OFFICIAL,
                Map.of("product", " "), null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new DocumentMetadata("doc", 1, "retail", TrustLevel.OFFICIAL,
                Map.of("product", "A"), FROM, null).trustLevel()).isEqualTo(TrustLevel.OFFICIAL);
    }

    @Test
    void rejectsBlankDimensionValueAndInvalidValidityWindow() {
        assertThatThrownBy(() -> new DocumentMetadata("doc", 1, "retail", TrustLevel.OFFICIAL,
                Map.of("product", " "), null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DocumentMetadata("doc", 1, "retail", TrustLevel.OFFICIAL,
                Map.of("product", "A"), FROM, FROM))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DocumentMetadata("doc", 1, "retail", TrustLevel.OFFICIAL,
                Map.of("product", "A"), FROM, FROM.minusSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatCode(() -> new DocumentMetadata("doc", 1, "retail", TrustLevel.OFFICIAL,
                Map.of("product", "A"), null, FROM)).doesNotThrowAnyException();
        assertThatThrownBy(() -> new DocumentMetadata("doc", 1, "retail", null,
                Map.of("product", "A"), null, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void rejectsNullRequiredFields() {
        assertThatThrownBy(() -> new DocumentMetadata(null, 1, "retail", TrustLevel.OFFICIAL,
                Map.of("product", "A"), null, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new DocumentMetadata("doc", 1, null, TrustLevel.OFFICIAL,
                Map.of("product", "A"), null, null)).isInstanceOf(NullPointerException.class);
        assertThatCode(() -> new DocumentMetadata("doc", 1, "retail", TrustLevel.OFFICIAL,
                Map.of("product", "A"), null, null)).doesNotThrowAnyException();
    }

    private static DocumentMetadata metadata(String documentId, long version, String space) {
        return new DocumentMetadata(documentId, version, space, TrustLevel.OFFICIAL,
                Map.of("product", "A", "region", "GE", "channel", "shop"), null, null);
    }
}
