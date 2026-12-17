package com.rerag.service.eval;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/** Deterministic JSON serialization of an {@link EvalReport}. */
public final class EvalReportWriter {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private EvalReportWriter() {
    }

    public static String toJson(EvalReport report) {
        Objects.requireNonNull(report, "report");
        try {
            return MAPPER.writeValueAsString(report);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize eval report", e);
        }
    }

    public static void write(EvalReport report, Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(path, toJson(report), StandardCharsets.UTF_8);
    }
}
