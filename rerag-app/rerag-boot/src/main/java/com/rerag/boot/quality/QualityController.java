package com.rerag.boot.quality;

import static com.rerag.boot.quality.QualityStore.require;

import com.rerag.boot.api.AnswerRequest;
import com.rerag.boot.api.AnswerRequestMapper;
import com.rerag.boot.governance.AgentRegistry;
import com.rerag.boot.quality.Quality.*;
import jakarta.validation.Valid;
import java.time.Instant;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("lab")
@RequestMapping("/api/v1/quality")
public class QualityController {
    private final QualityStore store;
    private final QualityQueue queue;
    private final QualityGate gate;
    private final QualityAccess access;
    private final AgentRegistry agents;
    private final AnswerRequestMapper mapper;
    private final String model;
    private final SemanticJudge judge;

    public QualityController(QualityStore store, QualityQueue queue, QualityGate gate, QualityAccess access,
                             AgentRegistry agents, AnswerRequestMapper mapper, SemanticJudge judge,
                             @Value("${spring.ai.openai.chat.options.model}") String model) {
        this.store = store;
        this.queue = queue;
        this.gate = gate;
        this.access = access;
        this.agents = agents;
        this.mapper = mapper;
        this.model = model;
        this.judge = judge;
    }

    @GetMapping
    public Overview overview(@RequestHeader("X-User-Id") String actor) {
        var scope = access.scope(actor);
        var datasets = store.datasets().stream().filter(scope::sees).toList();
        var ids = datasets.stream().map(Dataset::id).collect(Collectors.toSet());
        long epoch = store.epoch();
        var runs = store.recent(epoch).stream().filter(run -> ids.contains(run.dataset())
                && run.created().isAfter(scope.historyAfter())).toList();
        return new Overview(datasets,runs,store.gates(false),store.gates(true),model,epoch,store.pipeline());
    }

    @PostMapping("/datasets")
    public Dataset save(@RequestHeader("X-User-Id") String actor, @Valid @RequestBody Draft body) {
        var scope = access.scope(actor);
        var ids = new HashSet<String>();
        var spaces = new HashSet<String>();
        for (Example item : body.cases()) {
            require(ids.add(item.id()),HttpStatus.BAD_REQUEST);
            validateLabel(item);
            require(scope.spaces().containsAll(item.grantedSpaces()), HttpStatus.FORBIDDEN);
            spaces.addAll(item.grantedSpaces());
            mapper.toReasoningRequest(new AnswerRequest(item.question(),item.dimensions(),item.asOf()),item.grantedSpaces());
        }
        return store.save(actor,body,spaces);
    }

    static void validateLabel(Example item) {
        require(item.evidence().keySet().containsAll(item.equivalents().keySet()),HttpStatus.BAD_REQUEST);
        item.equivalents().forEach((doc, phrases) -> {
            var distinct = new HashSet<>(phrases);
            require(distinct.size() == phrases.size() && !distinct.contains(item.evidence().get(doc))
                            && phrases.stream().allMatch(p -> p.strip().length() >= 4),
                    HttpStatus.BAD_REQUEST);
        });
        if (item.refuse() == null) {
            require(!item.evidence().isEmpty() && item.evidence().keySet().containsAll(item.versions().keySet()),
                    HttpStatus.BAD_REQUEST);
        } else {
            require(Set.of("NO_EVIDENCE","CONFLICT","OUT_OF_SCOPE").contains(item.refuse())
                    && item.evidence().isEmpty() && item.terms().isEmpty() && item.versions().isEmpty()
                    && (item.answer() == null || item.answer().isBlank()),HttpStatus.BAD_REQUEST);
        }
        require(item.asOf() == null || !item.asOf().isBlank(),HttpStatus.BAD_REQUEST);
    }

    @GetMapping("/datasets/{id}")
    public Suite dataset(@RequestHeader("X-User-Id") String actor, @PathVariable UUID id) {
        var suite = store.suite(id);
        access.scope(actor).require(suite.dataset());
        return suite;
    }

    @PostMapping("/runs")
    public Run start(@RequestHeader("X-User-Id") String actor, @Valid @RequestBody Start body) {
        var suite = dataset(actor,body.dataset());
        require(!Boolean.TRUE.equals(body.semantic()) || judge.enabled(),HttpStatus.SERVICE_UNAVAILABLE);
        require(!Objects.equals(body.candidate(),body.baseline()),HttpStatus.BAD_REQUEST);
        agents.evaluationBinding(body.candidate());
        if (body.baseline() != null) agents.evaluationBinding(body.baseline());
        return queue.enqueue(actor,body,suite.cases().size());
    }

    private Run visible(String actor, UUID id) {
        var run = store.run(id);
        access.scope(actor).require(run,store.suite(run.dataset()).dataset());
        return run;
    }

    @GetMapping("/runs/{id}")
    public Report report(@RequestHeader("X-User-Id") String actor, @PathVariable UUID id) {
        var run = visible(actor,id);
        return new Report(run,store.suite(run.dataset()),store.results(id),store.rates(id),store.reviews(id));
    }

    @PostMapping("/runs/{id}/cancel")
    public Run cancel(@RequestHeader("X-User-Id") String actor, @PathVariable UUID id) {
        visible(actor,id);
        return queue.cancel(id);
    }

    @PutMapping("/runs/{id}/reviews/{example}")
    public Review review(@RequestHeader("X-User-Id") String actor, @PathVariable UUID id,
                         @PathVariable String example, @Valid @RequestBody Decision body) {
        return store.write(() -> {
            Run run = visible(actor,id);
            require(run.status() == Status.COMPLETE,HttpStatus.CONFLICT);
            require(store.results(id).stream().anyMatch(r -> r.example().equals(example)),HttpStatus.NOT_FOUND);
            int previous = store.reviews(id).stream().filter(r -> r.example().equals(example))
                    .mapToInt(Review::version).max().orElse(0);
            require(previous == body.previous(),HttpStatus.CONFLICT);
            var review = new Review(example,body.verdict(),body.note(),previous+1,actor,Instant.now());
            store.db.update("""
                    insert into quality_review(tenant,run,example,version,verdict,payload) values(?,?,?,?,?,?::jsonb)
                    """,store.tenant,id,example,review.version(),review.verdict().name(),store.encode(review));
            return review;
        });
    }

    @PutMapping("/gates")
    public Gate gate(@RequestHeader("X-User-Id") String actor, @Valid @RequestBody GateChange body) {
        access.scope(actor);
        require(agents.hasAgent(body.agent()),HttpStatus.NOT_FOUND);
        require(!Boolean.TRUE.equals(body.semantic()) || body.dataset() != null && judge.enabled(),HttpStatus.BAD_REQUEST);
        if (body.dataset() != null) dataset(actor,body.dataset());
        if (body.baseline() != null) {
            require(body.dataset() != null,HttpStatus.BAD_REQUEST);
            agents.evaluationBinding(body.baseline());
        }
        return gate.configure(actor,body);
    }
}
