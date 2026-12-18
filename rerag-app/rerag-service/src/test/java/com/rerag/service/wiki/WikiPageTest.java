package com.rerag.service.wiki;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rerag.service.retrieval.TrustLevel;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

class WikiPageTest {

    private static final Instant UPDATED = Instant.parse("2026-01-02T03:04:05.123Z");

    @Test
    void trimsPageIdAndTitleAndKeepsContentAndOptionalFields() {
        Map<String, String> dimensions = Map.of("product", " A ", "region", " GE ",
                "channel", " shop ");
        WikiPage page = new WikiPage(" page_1-A ", " 标题 ", "# 正文\r\n", UPDATED, false,
                " retail ", dimensions, UPDATED, UPDATED.plusSeconds(1),
                TrustLevel.EXPERIENCE);

        assertThat(page.pageId()).isEqualTo("page_1-A");
        assertThat(page.title()).isEqualTo("标题");
        assertThat(page.content()).isEqualTo("# 正文\r\n");
        assertThat(page.updatedAt()).isEqualTo(UPDATED);
        assertThat(page.deleted()).isFalse();
        assertThat(page.knowledgeSpace()).isEqualTo(" retail ");
        assertThat(page.dimensions()).isEqualTo(dimensions);
        assertThat(page.validFrom()).isEqualTo(UPDATED);
        assertThat(page.validUntil()).isEqualTo(UPDATED.plusSeconds(1));
        assertThat(page.trustLevel()).isEqualTo(TrustLevel.EXPERIENCE);
    }

    @Test
    void defaultsMissingTitleToEmptyAndAllowsNullContentForDeleteMarkers() {
        WikiPage page = new WikiPage("gone", null, null, UPDATED, true,
                null, null, null, null, null);

        assertThat(page.title()).isEmpty();
        assertThat(page.content()).isNull();
        assertThat(page.deleted()).isTrue();
        assertThat(page.trustLevel()).isNull();
        assertThat(page.dimensions()).isNull();
    }

    @Test
    void rejectsInvalidPageId() {
        assertThatThrownBy(() -> pageWithId(null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> pageWithId(" "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("pageId");
        assertThatThrownBy(() -> pageWithId("bad id"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("pageId");
        assertThatThrownBy(() -> pageWithId("bad:id"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> pageWithId("bad.id"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> pageWithId("a".repeat(65)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> pageWithId("bad\0id"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void acceptsBoundaryPageIdLengthsAndAlphabet() {
        assertThat(pageWithId("a").pageId()).isEqualTo("a");
        assertThat(pageWithId("a".repeat(64)).pageId()).hasSize(64);
        assertThat(pageWithId("A-z_09").pageId()).isEqualTo("A-z_09");
    }

    @Test
    void rejectsNullUpdatedAt() {
        assertThatThrownBy(() -> new WikiPage("page", "t", "c", null, false,
                null, null, null, null, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("updatedAt");
    }

    private static WikiPage pageWithId(String pageId) {
        return new WikiPage(pageId, "t", "c", UPDATED, false,
                null, null, null, null, null);
    }
}
