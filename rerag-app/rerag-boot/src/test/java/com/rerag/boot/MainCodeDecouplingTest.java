package com.rerag.boot;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Guards the generic-dimensions boundary: main code must not hardcode the legacy product/region/
 * channel business fields. Patterns use word/identifier boundaries so ordinary words such as
 * "production" do not trigger false positives, while bare {@code product}, product-prefixed
 * identifiers (including {@code product_code}/{@code productCode}), {@code region},
 * {@code channel} and {@code LEGACY} are rejected. The one-shot PostgreSQL upgrade script is
 * intentionally excluded because it must reference the old columns to migrate them.
 */
class MainCodeDecouplingTest {

    private static final List<ForbiddenPattern> FORBIDDEN_PATTERNS = List.of(
            new ForbiddenPattern("product",
                    Pattern.compile("(?i)\\bproduct(?!ion[A-Za-z0-9_]*\\b)[A-Za-z0-9_]*\\b")),
            new ForbiddenPattern("region",
                    Pattern.compile("(?i)\\bregion[A-Za-z0-9_]*\\b")),
            new ForbiddenPattern("channel",
                    Pattern.compile("(?i)\\bchannel[A-Za-z0-9_]*\\b")),
            new ForbiddenPattern("LEGACY",
                    Pattern.compile("(?i)\\blegacy[A-Za-z0-9_]*\\b")));

    private record ForbiddenPattern(String label, Pattern pattern) {
    }

    @Test
    void mainCodeContainsNoHardcodedBusinessDimensionNames() throws IOException {
        Path appRoot = Path.of("").toAbsolutePath().normalize();
        while (appRoot != null
                && !Files.isDirectory(appRoot.resolve("rerag-service/src/main"))) {
            appRoot = appRoot.getParent();
        }
        assertThat(appRoot).as("rerag-app root").isNotNull();
        List<Path> mainSources = new ArrayList<>();
        for (String module : List.of("rerag-common", "rerag-service", "rerag-boot")) {
            Path sourceRoot = appRoot.resolve(module).resolve("src/main");
            assertThat(sourceRoot).as("main source root %s", sourceRoot).isDirectory();
            try (Stream<Path> files = Files.walk(sourceRoot)) {
                files.filter(Files::isRegularFile)
                        .filter(path -> !path.getFileName().toString()
                                .equals("migration-from-fixed-dimensions.sql"))
                        .forEach(mainSources::add);
            }
        }

        List<String> violations = new ArrayList<>();
        for (Path file : mainSources) {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (int index = 0; index < lines.size(); index++) {
                String line = lines.get(index);
                for (ForbiddenPattern forbidden : FORBIDDEN_PATTERNS) {
                    Matcher matcher = forbidden.pattern().matcher(line);
                    while (matcher.find()) {
                        violations.add(appRoot.relativize(file) + ":" + (index + 1)
                                + " matched " + forbidden.label() + " ('" + matcher.group()
                                + "'): " + line.trim());
                    }
                }
            }
        }
        assertThat(violations).isEmpty();
    }
}
