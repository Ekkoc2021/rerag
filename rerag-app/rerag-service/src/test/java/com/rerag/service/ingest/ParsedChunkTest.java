package com.rerag.service.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class ParsedChunkTest {

    @Test
    void headingPathIsAnImmutableSnapshot() {
        List<String> path = new ArrayList<>(List.of("手册", "办理"));
        var chunk = new ParsedChunk("c1", "PARAGRAPH", path, " 正文 ", "L2-L3");

        path.add("其他");

        assertThat(chunk.headingPath()).containsExactly("手册", "办理");
        assertThatThrownBy(() -> chunk.headingPath().add("x"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void preservesParserTextWhitespaceExactly() {
        String text = "  第一行\r\n\t第二行  \n";
        var chunk = new ParsedChunk("c1", "PARAGRAPH", List.of(), text, "L1-L2");

        assertThat(chunk.text()).isEqualTo(text);
    }

    @Test
    void rejectsMissingRequiredValues() {
        assertThatThrownBy(() -> new ParsedChunk(null, "PARAGRAPH", List.of(), "text", "L1"))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ParsedChunk("c1", "PARAGRAPH", null, "text", "L1"))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ParsedChunk("c1", "PARAGRAPH", Arrays.asList("a", null), "text", "L1"))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ParsedChunk("c1", "PARAGRAPH", List.of(), null, "L1"))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ParsedChunk("c1", "PARAGRAPH", List.of(), "text", null))
                .isInstanceOf(NullPointerException.class);
    }
}
