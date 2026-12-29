package com.rerag.boot.quality;

import com.rerag.boot.api.FeedbackSnapshot.Passage;
import com.rerag.boot.api.ManagedPipeline;
import com.rerag.boot.quality.FeedbackLedger.Member;
import com.rerag.boot.quality.FeedbackSamples.*;
import com.rerag.boot.quality.Quality.*;
import com.rerag.service.observ.PiiRedactor;
import com.rerag.service.retrieval.EvidenceQuery;
import jakarta.validation.Valid;
import jakarta.validation.Validator;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import static com.rerag.boot.quality.QualityStore.require;
import static org.springframework.http.HttpStatus.*;

@RestController
@Profile("lab")
@RequestMapping("/api/v1/improvement")
public final class ImprovementController {
    private final QualityAccess access;
    private final QualityStore store;
    private final FeedbackLedger ledger;
    private final ManagedPipeline pipeline;
    private final QualityController quality;
    private final FeedbackRollout rollout;
    private final Validator validator;

    public ImprovementController(QualityAccess access,QualityStore store,FeedbackLedger ledger,ManagedPipeline pipeline,
                                 QualityController quality,FeedbackRollout rollout,Validator validator) {
        this.access=access;
        this.store=store;
        this.ledger=ledger;
        this.pipeline=pipeline;
        this.quality=quality;
        this.rollout=rollout;
        this.validator=validator;
    }

    @GetMapping("/case")
    public Item detail(@RequestHeader("X-User-Id") String actor, @RequestParam String id) {
        return ledger.item(access.scope(actor),id,false);
    }

    public record Lookup(@NotBlank String id, @NotNull Instant updated, @NotBlank @Size(max=500) String query,
                         @Pattern(regexp="[a-zA-Z0-9_.-]{1,128}") String document) {}

    @PostMapping("/search")
    public List<Passage> search(@RequestHeader("X-User-Id") String actor,@Valid @RequestBody Lookup request) {
        var source=detail(actor,request.id());
        require(source.reuse() && source.updated().equals(request.updated()),CONFLICT);
        var policy=new EvidenceQuery.Request(FeedbackSamples.safe(request.query()),source.dimensions(),
                Instant.parse(source.asOf()),10);
        var hits=pipeline.searchForReview(new EvidenceQuery(policy,source.spaces(),request.document())).stream()
                .limit(10).map(h->new Passage(h.chunkId(),h.documentVersion(),PiiRedactor.redact(h.sourceAnchor()),
                        PiiRedactor.redact(h.text()))).toList();
        return store.write(()->{
            var now=ledger.item(access.scope(actor),request.id(),true);
            require(now.updated().equals(source.updated()) && now.reuse(),CONFLICT);
            ledger.supplements(source.id(),hits);
            return hits;
        });
    }

    @PostMapping("/labels")
    public Sample label(@RequestHeader("X-User-Id") String actor,@Valid @RequestBody Label body) {
        var scope=access.scope(actor);
        return store.write(()->{
            var item=ledger.item(scope,body.id(),true);
            var sample=FeedbackSamples.verify(item,body);
            require(validator.validate(sample.example()).isEmpty(),BAD_REQUEST);
            ledger.record(actor,body,sample);
            return sample;
        });
    }

    public record Version(@NotBlank @Pattern(regexp="[a-z][a-z0-9_-]{0,30}") String key,
                          @NotBlank @Size(max=80) String name,@PositiveOrZero int previous,
                          @NotEmpty @Size(max=100) List<@NotNull @Valid Member> members,
                          @NotNull @Valid Rules rules) {}

    @PostMapping("/versions")
    public Dataset freeze(@RequestHeader("X-User-Id") String actor,@Valid @RequestBody Version body) {
        var scope=access.scope(actor);
        return store.write(()->{
            var samples=ledger.samples(scope,body.members());
            var cases=samples.stream().map(Sample::example).toList();
            require(cases.stream().map(e->e.question().strip().toLowerCase(Locale.ROOT)).distinct().count()
                    ==cases.size(),BAD_REQUEST);
            var draft=new Draft("feedback_"+body.key(),body.name(),body.previous(),body.rules(),cases);
            require(validator.validate(draft).isEmpty(),BAD_REQUEST);
            var data=quality.save(actor,draft);
            ledger.freeze(data.id(),body.members());
            return data;
        });
    }

    @GetMapping("/export")
    public ResponseEntity<String> download(@RequestHeader("X-User-Id") String actor,
                                           @RequestParam UUID dataset, @RequestParam Format format) {
        var scope=access.scope(actor);
        var data=quality.dataset(actor,dataset).dataset();
        var members=ledger.versions().get(dataset);
        require(members!=null,NOT_FOUND);
        var samples=store.write(()->ledger.samples(scope,members));
        var rows=FeedbackSamples.rows(samples,format);
        require(!rows.isEmpty(),UNPROCESSABLE_ENTITY);
        var body=rows.stream().map(store::encode).collect(Collectors.joining("\n","","\n"));
        return ResponseEntity.ok().header("Cache-Control","no-store")
                .header("Content-Type","application/x-ndjson;charset=UTF-8")
                .header("Content-Disposition","attachment; filename="+data.key()+"-v"+data.version()+"-"+format+".jsonl")
                .body(body);
    }

    @GetMapping
    public Map<String,Object> overview(@RequestHeader("X-User-Id") String actor) {
        var scope=access.scope(actor);
        var ids=ledger.versions().keySet();
        var versions=store.datasets().stream().filter(scope::sees).filter(d->ids.contains(d.id())).toList();
        var visible=versions.stream().map(Dataset::id).collect(Collectors.toSet());
        var releases=rollout.history(30);
        var tasks=new ArrayList<>(store.recent(store.epoch()).stream().filter(r->visible.contains(r.dataset())
                && r.created().isAfter(scope.historyAfter())).toList());
        // Keep rollback available even when more than 100 ordinary quality jobs have run.
        if (!releases.isEmpty() && visible.contains(releases.getFirst().dataset())
                && tasks.stream().noneMatch(r->r.id().equals(releases.getFirst().run()))) {
            var released=store.run(releases.getFirst().run());
            if (released.created().isAfter(scope.historyAfter())) tasks.add(released);
        }
        return Map.of("approved",ledger.approved(scope),"versions",versions,
                "revision",releases.isEmpty()?0:releases.getFirst().revision(),
                "history",releases.stream().filter(r->visible.contains(r.dataset())).toList(),
                "retired",ledger.retired().stream().filter(visible::contains).toList(),"runs",tasks);
    }

    @PostMapping("/rollout")
    public FeedbackRollout.Release change(@RequestHeader("X-User-Id") String actor,
                                          @Valid @RequestBody FeedbackRollout.Change change) {
        return rollout.change(actor,access.scope(actor),change);
    }
}
