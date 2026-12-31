package com.rerag.boot.telecom;

import com.rerag.boot.iam.TenantDirectory;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import static com.rerag.boot.telecom.OperatorIndex.*;
import static com.rerag.boot.iam.Permission.*;

/** Dedicated learning corpus with the existing tenant, session, quota and audit filters. */
@RestController
@Profile("lab")
@ConditionalOnProperty(name="rerag.telecom.url")
@RequestMapping("/api/v1/telecom")
public final class TelecomController {
    public record Question(@NotNull Scene scene, @NotBlank @Size(max=320) String question, Method method,
                           Boolean review, @Pattern(regexp="[SFN][0-9]{3}") String ticket) {
        boolean requestsReview() { return Boolean.TRUE.equals(review); }
    }
    public record Report(String version, String model, String ranker, List<Ranking> rankings, FactBook.Decision answer,
                         WorkStatus.Result status, long ms) {}
    private final Optional<WorkStatus> work;
    private final TenantDirectory directory;
    private final TelecomEncoder encoder;
    private final List<Page> pages;
    private final String version;
    private final PairwiseRanker ranker;
    private final FactBook book;
    private final ClaimReview reviewer;
    private volatile OperatorIndex index;

    public TelecomController(Optional<WorkStatus> work, TenantDirectory directory, ObjectMapper json, org.springframework.ai.chat.client.ChatClient model,
            @Value("${rerag.telecom.url}") String endpoint, @Value("${lab.telecom.key}") String key)
            throws java.io.IOException {
        this.work = work;
        this.directory = directory;
        this.encoder = new TelecomEncoder(json, endpoint, key);
        byte[] data = new ClassPathResource("telecom/pages.json").getContentAsByteArray();
        var weights = new ClassPathResource("telecom/ranker.json").getContentAsByteArray();
        this.ranker = json.readValue(weights, PairwiseRanker.class);
        ranker.validate(data);
        this.pages = List.of(json.readValue(data, Page[].class));
        version = java.util.UUID.nameUUIDFromBytes(data).toString();
        byte[] schema = new ClassPathResource("telecom/facts.json").getContentAsByteArray();
        book = new FactBook(pages, List.of(json.readValue(schema, FactBook.Topic[].class)));
        reviewer = new ClaimReview(model, json, book);
    }

    // Publish an entire immutable release or nothing. A failed cold start can be retried.
    private synchronized OperatorIndex prepare() {
        if (index == null) index = new OperatorIndex(pages, encoder, ranker);
        return index;
    }

    @PostMapping("/search")
    public Report search(@RequestHeader("X-User-Id") String actor, @Valid @RequestBody Question input) {
        return run(actor, input, false);
    }

    @PostMapping("/compare")
    public Report compare(@RequestHeader("X-User-Id") String actor, @Valid @RequestBody Question input) {
        return run(actor, input, true);
    }

    public record Draft(@NotNull Scene scene, @NotBlank @Size(max=320) String question,
                        @NotNull @Size(max=10) List<FactBook.Claim> claims) {}

    @PostMapping("/check")
    public FactBook.Decision check(@RequestHeader("X-User-Id") String actor, @Valid @RequestBody Draft input) {
        authorize(actor, true);
        return book.decide(book.plan(input.scene(),input.question()), input.claims(),List.of(),"REPLAY");
    }

    @PostMapping("/stats")
    public List<CaseBook.Count> stats(@RequestHeader("X-User-Id") String actor) {
        var session = authorize(actor,true);
        return work.orElseThrow(() -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE)).stats(session);
    }

    private TenantDirectory.Session authorize(String actor, boolean compare) {
        var session = directory.current(actor);
        var access = session.access();
        if (!access.has(READ) || !access.spaces().contains("course") || compare && !access.has(OPERATE))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return session;
    }

    private Report run(String actor, Question input, boolean compare) {
        var user = authorize(actor, compare || input.requestsReview());
        long start = System.nanoTime();
        OperatorIndex current = index == null ? prepare() : index;
        var query = encoder.encode(List.of(List.of(input.question().strip())));
        if (!current.model.equals(query.model())) throw new TelecomEncoder.Unavailable();
        var methods = compare ? List.of(Method.values()) : List.of(Objects.requireNonNullElse(input.method(), Method.MMR));
        var results = methods.stream().map(method -> current.rank(input.scene(), input.question(),
                query.vectors().getFirst().getFirst(), method, 3)).toList();
        Method target = Objects.requireNonNullElse(input.method(), Method.MMR);
        var ranking = results.stream().filter(row -> row.method()==target).findFirst().orElseThrow();
        var plan = book.plan(input.scene(), input.question());
        var answer = book.answer(plan, ranking);
        if (input.requestsReview()) answer = reviewer.review(plan, answer, ranking);
        // Resolve status last so that a slow model review cannot age the observation.
        WorkStatus.Result status = null;
        if (input.ticket()!=null) {
            status = work.map(service -> service.resolve(user,input.scene(),input.ticket(),plan.subject()))
                    .orElseGet(WorkStatus::manual);
        } else if (FactBook.requestsStatus(input.question())) {
            status = new WorkStatus.Result("CLARIFY_TICKET","请在单号栏填入合成单号，再查询当前状态。",null,null,null);
        }
        return new Report(version, current.model, ranker.version(), results, answer, status,
                (System.nanoTime()-start)/1_000_000);
    }

    @ExceptionHandler(TelecomEncoder.Unavailable.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    void unavailable() {}
}
