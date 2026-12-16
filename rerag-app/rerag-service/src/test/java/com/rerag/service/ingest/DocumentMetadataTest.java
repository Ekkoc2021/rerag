package com.rerag.service.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class DocumentMetadataTest {

    private static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant UNTIL = Instant.parse("2026-07-01T00:00:00Z");

    @Test
    void keepsOptionalProductAndValidityWindow() {
        var metadata = new DocumentMetadata("doc-1", 2, "retail", TrustLevel.OFFICIAL,
                null, "GE", "shop", FROM, UNTIL);

        assertThat(metadata.documentId()).isEqualTo("doc-1");
        assertThat(metadata.version()).isEqualTo(2);
        assertThat(metadata.productCode()).isNull();
        assertThat(metadata.validFrom()).isEqualTo(FROM);
        assertThat(metadata.validUntil()).isEqualTo(UNTIL);
    }

    @Test
    void rejectsInvalidIdentityAndScope() {
        assertThatThrownBy(() -> metadata(" ", 1, "retail", "GE", "shop"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata("doc", 0, "retail", "GE", "shop"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata("doc", -1, "retail", "GE", "shop"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata("doc", 1, "  ", "GE", "shop"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata("doc", 1, "retail", null, "shop"))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> metadata("doc", 1, "retail", " ", "shop"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata("doc", 1, "retail", "GE", " "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new DocumentMetadata("doc", 1, "retail", TrustLevel.OFFICIAL,
                "A", "GE", "shop", FROM, null).trustLevel()).isEqualTo(TrustLevel.OFFICIAL);
    }

    @Test
    void rejectsBlankProductCodeWhenPresentAndInvalidValidityWindow() {
        assertThatThrownBy(() -> new DocumentMetadata("doc", 1, "retail", TrustLevel.OFFICIAL,
                " ", "GE", "shop", null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DocumentMetadata("doc", 1, "retail", TrustLevel.OFFICIAL,
                "A", "GE", "shop", FROM, FROM)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DocumentMetadata("doc", 1, "retail", TrustLevel.OFFICIAL,
                "A", "GE", "shop", FROM, FROM.minusSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatCode(() -> new DocumentMetadata("doc", 1, "retail", TrustLevel.OFFICIAL,
                "A", "GE", "shop", null, FROM)).doesNotThrowAnyException();
        assertThatThrownBy(() -> new DocumentMetadata("doc", 1, "retail", null,
                "A", "GE", "shop", null, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void rejectsNullRequiredFields() {
        assertThatThrownBy(() -> new DocumentMetadata(null, 1, "retail", TrustLevel.OFFICIAL,
                "A", "GE", "shop", null, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new DocumentMetadata("doc", 1, "retail", TrustLevel.OFFICIAL,
                "A", "GE", null, null, null)).isInstanceOf(NullPointerException.class);
    }

    private static DocumentMetadata metadata(String documentId, long version, String space,
                                             String region, String channel) {
        return new DocumentMetadata(documentId, version, space, TrustLevel.OFFICIAL,
                "A", region, channel, null, null);
    }
}
