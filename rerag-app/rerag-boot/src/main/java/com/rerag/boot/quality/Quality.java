package com.rerag.boot.quality;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Wire types and immutable snapshots used by the evaluation worker and the report UI. */
public final class Quality {
    private Quality() {}

    // The ID, answer, evidence and refuse fields also accept evaluation/lab/cases.jsonl.
    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Example(
            @NotBlank @Pattern(regexp="[a-zA-Z0-9_-]{1,48}") String id,
            @NotBlank @Size(max=2000) String question,
            @Size(max=2000) String answer, @Size(max=50) String refuse,
            @Size(max=12) Map<@NotBlank @Size(max=150) String, @NotBlank @Size(max=500) String> evidence,
            @Size(max=12) Map<@NotBlank String, @NotNull @Positive Long> versions,
            @Size(max=20) List<@NotBlank @Size(max=120) String> terms,
            @Size(min=1,max=20) Set<@NotBlank @Size(max=60) String> grantedSpaces,
            @Size(max=30) Map<@NotBlank @Size(max=100) String, @NotBlank @Size(max=300) String> dimensions,
            @Size(max=48) String asOf, @Size(max=800) String note,
            @Size(max=12) Map<@NotBlank @Size(max=150) String,
                    @NotEmpty @Size(max=6) List<@NotBlank @Size(min=4,max=500) String>> equivalents) {
        public Example {
            if (equivalents == null) equivalents = Map.of();
            if (grantedSpaces == null) grantedSpaces = Set.of("course");
            if (evidence == null) evidence = Map.of();
            if (versions == null) versions = Map.of();
            if (terms == null) terms = List.of();
            if (dimensions == null) dimensions = Map.of();
        }
    }

    public record Rules(@NotNull @Min(1) @Max(100) Integer minPass,
                        @NotNull @Min(0) @Max(100) Integer minCitation,
                        @NotNull @Min(1) @Max(600000) Integer maxP95,
                        @NotNull @Min(0) @Max(100) Integer maxRegressions,
                        @NotNull @Min(1) @Max(50000000) Integer maxTokens) {}

    public record Draft(@NotBlank @Pattern(regexp="[a-z][a-z0-9_-]{0,39}") String key,
                        @NotBlank @Size(max=80) String name, @PositiveOrZero int previous,
                        @NotNull @Valid Rules rules,
                        @NotEmpty @Size(max=100) List<@Valid @NotNull Example> cases) {}

    public record Dataset(UUID id, String key, int version, String name, String actor, Instant created,
                          int size, Set<String> spaces, Rules rules) {}
    public record Suite(Dataset dataset, List<Example> cases) {}

    public record Rate(@NotNull @DecimalMin("0") @Digits(integer=7,fraction=6) BigDecimal input,
                       @NotNull @DecimalMin("0") @Digits(integer=7,fraction=6) BigDecimal output) {}
    public record Start(@NotNull UUID dataset, @NotBlank @Size(max=64) String candidate,
                        @Size(max=64) String baseline, @NotNull UUID requestId,
                        @Size(max=20) Map<@NotBlank @Size(max=120) String, @NotNull @Valid Rate> rates,
                        @JsonInclude(JsonInclude.Include.NON_NULL) Boolean semantic) {
        public Start {
            if (Boolean.FALSE.equals(semantic)) semantic = null;
            if (baseline != null && baseline.isBlank()) baseline = null;
            if (rates == null) rates = Map.of();
        }
    }

    public record Usage(int calls, long input, long output, int unknown) {}
    public record Citation(String id, long version, String anchor, boolean matched, String matchKind) {}
    public record Ballot(int correctness, int grounding, int completeness) {
        boolean passed() { return correctness == 2 && grounding == 2 && completeness == 2; }
    }
    public record Judgment(String rubric, String model, Integer correctness, Integer grounding, Integer completeness,
                           String code, boolean passed, long ms, int input, int output, List<Ballot> ballots) {
        public Judgment {
            if (ballots == null) ballots = List.of();
            else ballots = List.copyOf(ballots);
        }
        public boolean available() { return correctness != null; }
    }
    public record SemanticStats(int judged, int passed, int joint, int unavailable, long tokens, long p95) {}

    public record Result(String example, String ref, String outcome, String reason, String answer,
                         List<Citation> citations, List<String> top5, List<String> missing, List<String> missingTerms,
                         int firstRank, int retrieved, boolean degraded, boolean passed, long ms,
                         Map<String, Usage> usage, List<String> steps, Judgment judgment) {
        Result withJudgment(Judgment value) {
            return new Result(example,ref,outcome,reason,answer,citations,top5,missing,missingTerms,firstRank,
                    retrieved,degraded,passed,ms,usage,steps,value);
        }
    }

    public record Metrics(int count, int passed, int errors, int degraded, int positives, int covered,
                          int negatives, int refused, int hit, double mrr, double recall, long p50, long p95,
                          Map<String, Usage> usage, long tokens, BigDecimal cost, SemanticStats semantic) {}
    public record Summary(Metrics candidate, Metrics baseline, List<String> regressions,
                          List<String> gains, List<String> blockers) {}

    public enum Status { QUEUED, RUNNING, COMPLETE, CANCELLED, FAILED }
    public record Run(UUID id, UUID dataset, String candidate, String baseline, String actor,
                      Instant created, long epoch, String pipeline, Status status, int done, int total,
                      String failure, Summary summary, boolean stale, int issues) {}
    public record Claim(Run run, UUID lease) {}
    public enum Verdict { CONFIRMED, ISSUE }
    public record Decision(@NotNull Verdict verdict, @NotBlank @Size(max=800) String note,
                           @PositiveOrZero int previous) {}
    public record Review(String example, Verdict verdict, String note, int version, String actor, Instant created) {}
    public record Report(Run run, Suite suite, List<Result> results, Map<String, Rate> rates, List<Review> reviews) {}
    public record GateChange(@NotBlank @Pattern(regexp="[a-z][a-z0-9_-]{0,39}") String agent,
                             UUID dataset, @Size(max=64) String baseline, @PositiveOrZero int previous,
                             @NotBlank @Size(max=250) String reason, Boolean semantic) {}
    public record Gate(String agent, UUID dataset, String baseline, int revision,
                       String reason, String actor, Instant created, Boolean semantic) {}
    public record Overview(List<Dataset> datasets, List<Run> runs, List<Gate> gates, List<Gate> history,
                           String model, long epoch, String pipeline) {}
}
