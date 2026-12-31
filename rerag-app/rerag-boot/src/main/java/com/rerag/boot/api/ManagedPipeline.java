package com.rerag.boot.api;

import com.rerag.boot.governance.AgentCatalog.Backend;
import com.rerag.boot.governance.AgentCatalog.Binding;
import com.rerag.boot.governance.AgentRegistry;
import com.rerag.boot.graph.GraphRetrieval;
import com.rerag.service.reasoning.*;
import com.rerag.boot.telecom.ArticleResolver;
import com.rerag.boot.telecom.TicketTool;
import com.rerag.service.reasoning.ExperimentPolicy.*;
import com.rerag.service.retrieval.*;
import com.rerag.service.retrieval.es.ElasticsearchEvidenceIndex;
import com.rerag.service.retrieval.es.ElasticsearchProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Locale;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.UUID;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

/** Same grant, cache, trace and conversation handling for all deployed strategies. */
@Component
@Profile("lab")
public final class ManagedPipeline {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.rerag.boot.telecom.EvidenceSelection refinement;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ArticleResolver articles;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private TicketTool tickets;
    private final FeedbackSnapshot snapshots;
    private final com.rerag.boot.quality.FeedbackRollout rollout;
    private final String modelName;
    private static final String CAPTURE = ManagedPipeline.class.getName() + ".capture";

    private FeedbackSnapshot.Capture capture() {
        var servlet = ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
        if (servlet.getAttribute(CAPTURE) instanceof FeedbackSnapshot.Capture value) return value;
        var value = new FeedbackSnapshot.Capture();
        servlet.setAttribute(CAPTURE,value);
        return value;
    }

    boolean liveBusiness(String question) {
        return tickets!=null && TicketTool.requested(question);
    }

    // Re-read current authorization and lifecycle even on an idempotent retry.
    AnswerResponse deliver(String user, AnswerRequest request, AnswerResponse response) {
        snapshot(response);
        if (!liveBusiness(request.question()) || request.asOf()!=null && !request.asOf().isBlank()
                || request.dimensions()!=null && !request.dimensions().isEmpty()
                || response.refusalReason()!=null && !"NO_EVIDENCE".equals(response.refusalReason()))
            return response;
        var delivery = tickets.deliver(user,request.question(),response);
        var steps = new java.util.ArrayList<>(capture().steps);
        steps.add("STATUS_"+delivery.route());
        var live = LiveTurn.current();
        if (live!=null) live.decisions(steps);
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a
                && a.getResponse()!=null && !a.getResponse().isCommitted())
            a.getResponse().setHeader("X-Rerag-Steps",String.join(",",steps));
        return delivery.answer();
    }

    void noteReplay() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes current)
            current.getRequest().setAttribute(PIN + ".replay", Boolean.TRUE);
    }

    void snapshot(AnswerResponse response) {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes current)
                || !(current.getRequest().getAttribute(PIN) instanceof Selection pinned)) return;
        var binding = pinned.binding();
        // Cache hits and idempotent retries have no new search trace. Do not report a fresh retrieval.
        if (capture().steps.isEmpty()) {
            String step = current.getRequest().getAttribute(PIN + ".replay") != null
                    ? "REPLAY" : "CACHE_HIT";
            capture().steps = List.of(step);
            if (LiveTurn.current() != null) LiveTurn.current().decisions(capture().steps);
            if (current.getResponse() != null && !current.getResponse().isCommitted())
                current.getResponse().setHeader("X-Rerag-Steps", step);
        }
        snapshots.save(response,capture(),variant(),
                binding == null ? modelName : binding.agent().modelRef() + " / " + binding.model().model(),
                binding == null ? "default" : binding.agent().promptRef());
    }

    public List<EvidenceHit> searchForReview(EvidenceQuery query) {
        return index.compare(query).ranked();
    }
    private final ElasticsearchEvidenceIndex index;
    private final ObjectProvider<MilvusStore> milvus;
    private final GraphRetrieval graph;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Strategy defaultStrategy;
    private final AgentRegistry agents;
    private final ModelControl.Clients clients;
    private final String outline;
    private static final String PIN = ManagedPipeline.class.getName() + ".selection";

    ManagedPipeline(ElasticsearchProperties config,
            EmbeddingProvider embedding, ObjectProvider<Reranker> reranker, JdbcTemplate db, ObjectMapper json,
            ObjectProvider<MilvusStore> milvus, GraphRetrieval graph, AgentRegistry agents, ModelControl.Clients clients,
            FeedbackSnapshot snapshots, com.rerag.boot.quality.FeedbackRollout rollout,
            @Value("${spring.ai.openai.chat.options.model}") String modelName,
            @Value("${rerag.course-outline:}") String outline, @Value("${rerag.strategy:RERAG}") Strategy defaultStrategy) {
        this.snapshots = snapshots;
        this.rollout = rollout;
        this.modelName = modelName;
        this.agents = agents;
        this.clients = clients;
        this.outline = outline;
        this.index = new ElasticsearchEvidenceIndex(config, embedding, reranker.getIfAvailable());
        this.db = db;
        this.json = json;
        this.milvus = milvus;
        this.graph = graph;
        this.defaultStrategy = defaultStrategy;
    }

    private record Selection(Strategy strategy, Expansion expansion, Backend backend, Binding binding) {}

    private static <T extends Enum<T>> T select(HttpServletRequest request, String name, T fallback) {
        String header = request == null ? null : request.getHeader("X-Rerag-" + name);
        if (header == null) return fallback;
        try {
            return Enum.valueOf(fallback.getDeclaringClass(), header.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid retrieval option");
        }
    }

    private Selection selection() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return new Selection(defaultStrategy, Expansion.NONE, Backend.ELASTICSEARCH, null);
        }
        HttpServletRequest request = attributes.getRequest();
        if (request.getAttribute(PIN) instanceof Selection pinned) return pinned;
        String ref = request.getHeader("X-Rerag-Agent");
        String rolloutTag = request.getHeader("X-Rerag-Rollout");
        if (rolloutTag != null && (!"feedback".equals(rolloutTag) || ref != null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        Selection choice;
        if (ref == null && rolloutTag == null) {
            choice = new Selection(select(request, "Strategy", defaultStrategy),
                    select(request, "Expansion", Expansion.NONE), select(request, "Backend", Backend.ELASTICSEARCH), null);
        } else {
            if (request.getHeader("X-Rerag-Strategy") != null || request.getHeader("X-Rerag-Expansion") != null
                    || request.getHeader("X-Rerag-Backend") != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Agent and overrides are mutually exclusive");
            }
            if (rolloutTag != null) {
                var route = rollout.route(request.getHeader("X-User-Id"));
                ref = route.ref();
                capture().rolloutTag = "feedback/" + route.revision() + "/" + route.arm();
                if (attributes.getResponse()!=null) attributes.getResponse().setHeader("X-Rerag-Rollout", capture().rolloutTag);
            }
            Binding binding = agents.resolve(ref);
            var agent = binding.agent();
            choice = new Selection(agent.strategy(), agent.expansion(), agent.backend(), binding);
            if (attributes.getResponse() != null) attributes.getResponse().setHeader("X-Rerag-Agent", ref);
        }
        // Cache lookup, idempotent replay and execution must all use the same immutable release.
        if (!choice.backend().supports(choice.strategy())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "NAIVE requires dense retrieval");
        }
        request.setAttribute(PIN, choice);
        return choice;
    }

    // Idempotent replay must bind explicit retrieval overrides as well as named releases.
    // Do not include mutable epochs: a transport retry is still the same user intent.
    String replayVariant() {
        Selection choice = selection();
        return replayKey(choice.strategy(), choice.expansion(), choice.backend(),
                choice.binding() == null ? null : choice.binding().ref()) + liveVariant();
    }

    static String replayKey(Strategy strategy, Expansion expansion, Backend backend, String agent) {
        if (agent != null) return agent;
        // Preserve the existing fingerprint for default requests already stored in conversations.
        if (strategy == Strategy.RERAG && expansion == Expansion.NONE && backend == Backend.ELASTICSEARCH)
            return "";
        return "options/" + strategy + "/" + expansion + "/" + backend;
    }

    private static String liveVariant() {
        var live = LiveTurn.current();
        return live == null ? "" : "/live40/" + live.mode;
    }

    String variant() {
        var choice = selection();
        return "v50.1/" + (refinement == null ? "plain" : refinement.revision()) + "/" + choice.strategy() + "/" + choice.expansion() + "/" + choice.backend()
                + (supportsExact(choice) ? "/exact-v1" : "")
                + (usesGraph(choice) ? "/g" + graph.revision() : "")
                + (choice.binding() == null ? "" : "/agent/" + choice.binding().ref()) + liveVariant();
    }

    private static final class Attempt implements ModelControl.Observer {
        private final ModelControl.Observer delegate;
        private volatile boolean fallback;

        Attempt(ModelControl.Observer delegate) { this.delegate = delegate; }

        @Override public LiveTurn accounting() { return delegate == null ? null : delegate.accounting(); }

        @Override public void invoked(String model, Integer input, Integer output) {
            if (delegate != null) delegate.invoked(model,input,output);
        }

        @Override public void fallback() {
            fallback = true;
            if (delegate != null) delegate.fallback();
        }

        ReasoningResult finish(ReasoningResult r) {
            if (!fallback) return r;
            return new ReasoningResult(r.outcome(), r.refusalReason(), r.refusalDetail(), r.rounds(),
                    r.subQuestions(), r.assessments(), r.citations(), r.answer(), r.answerDraft(), true,
                    r.degraded() ? "MODEL_FALLBACK+" + r.degradationReason() : "MODEL_FALLBACK");
        }
    }

    private boolean supportsExact(Selection choice) {
        return graph.exactEnabled() && choice.strategy() == Strategy.RERAG && choice.expansion() == Expansion.NONE
                && (choice.backend() == Backend.ELASTICSEARCH || choice.backend() == Backend.GRAPH_LOCAL);
    }

    private Optional<GraphRetrieval.Exact> lookup(Selection choice, ReasoningRequest request) {
        return supportsExact(choice) ? graph.exact(request, usesGraph(choice)) : Optional.empty();
    }

    private Optional<ArticleResolver.Proof> article(Selection choice, ReasoningRequest request) {
        if (articles==null || choice.strategy()!=Strategy.RERAG || choice.expansion()!=Expansion.NONE
                || choice.backend()!=Backend.ELASTICSEARCH) return Optional.empty();
        return articles.resolve(index,request);
    }

    private static final String EXACT = "VERIFIED_RELATIONS";

    ReasoningResult answer(ReasoningRequest request, String traceId, String actor) {
        var choice = selection();
        long start = System.nanoTime();
        var article = article(choice,request);
        if (article.isPresent()) {
            var proof = article.get();
            capture().record(request.question(),proof.candidates());
            var actions = new java.util.ArrayList<Decision>();
            actions.add(new Decision("SCOPED_ES_"+proof.ranking(),"",proof.candidates().size(),false,"FIELDS"));
            if (proof.supplemented()>0)
                actions.add(new Decision("SUPPLEMENT","",proof.supplemented(),false,"FIELDS"));
            actions.add(new Decision("SPAN_CHECK","",proof.claims().size(),false,"FIELDS"));
            var checked = proof.result();
            if (LiveTurn.current()!=null) {
                LiveTurn.current().stage("verify");
                LiveTurn.current().verification(ReasoningGraph.verification(checked));
            }
            return record(traceId,actor,start,checked,actions);
        }
        if (liveBusiness(request.question())) {
            // Never forward ticket numbers to a language model or invent progress from a manual.
            return record(traceId,actor,start,ArticleResolver.refused(RefusalReason.NO_EVIDENCE),
                    List.of(new Decision("STATUS_ONLY","",0,false,"N/A")));
        }
        var exact = lookup(choice, request);
        if (exact.isPresent()) {
            var proof = exact.get();
            capture().record(request.question(),proof.path());
            return record(traceId, actor, start, proof.inspection().result(),
                    List.of(new Decision(EXACT, "", proof.path().size(), false, "EXACT")));
        }
        var live = LiveTurn.current();
        var attempt = new Attempt(live == null ? null : new ModelControl.Observer() {
            @Override public LiveTurn accounting() { return live; }
            @Override public void invoked(String name, Integer in, Integer out) { live.usage(in, out); }
            @Override public void fallback() { live.fallback(); }
        });
        var model = clients.measured(attempt);
        var planner = new LlmQueryPlanner(model,outline);
        var guidance = choice.backend().graph() ? new GraphGuidance() : null;
        var assessor = new LlmEvidenceAssessor(model, guidance);
        var author = live == null ? model : clients.measured(new ModelControl.Observer() {
            // Generation receipts are accounted at the attempt boundary, even on length limits.
            @Override public void invoked(String name, Integer in, Integer out) {}
            @Override public LiveTurn generation() { return live; }
            @Override public void fallback() { attempt.fallback(); }
        });
        var generator = generator(choice.binding(), author, guidance);
        java.util.function.Consumer<String> progress = live == null ? ignored -> {} : live::stage;
        // Keep definition lookup and paired assessment consistent with evaluated agents.
        var policy = policy(choice, model, guidance);
        policy.observe(capture()::record);
        policy.progress(progress);
        var computed = policy.answer(request, planner, assessor, generator);
        var actions = new java.util.ArrayList<>(policy.decisions());
        if (ClaimGate.needed(request,computed)) {
            computed = ClaimGate.verify(request,computed,model,json);
            actions.add(new Decision("CLAIM_AUDIT","",computed.citations().size(),false,"N/A"));
        }
        var result = attempt.finish(computed);
        if (live != null && live.reduced() && !result.degraded())
            result = new ReasoningResult(computed.outcome(), computed.refusalReason(), computed.refusalDetail(),
                    computed.rounds(), computed.subQuestions(), computed.assessments(), computed.citations(),
                    computed.answer(), computed.answerDraft(), true, "THINKING_BUDGET");
        if (live != null) live.verification(ReasoningGraph.verification(result));
        return record(traceId, actor, start, result, actions);
    }

    private ReasoningResult record(String traceId, String actor, long start, ReasoningResult result,
                                   List<Decision> decisions) {
        var steps = decisions.stream().map(d -> !d.rerank().equals("N/A") && d.rerank().contains("/")
                ? d.action()+"_"+d.rerank().substring(d.rerank().lastIndexOf('/')+1) : d.action()).toList();
        capture().steps = steps;
        var live = LiveTurn.current();
        if (live != null) live.decisions(steps);
        var record = Map.of("decisions", decisions, "outcome",result.outcome(),
                "rounds",result.rounds(),"degraded",result.degraded());
        db.update("insert into lab_run(id,actor,mode,elapsed_ms,report) values(?,?,?,?,?::jsonb)",
                UUID.fromString(traceId),actor,variant(),(System.nanoTime()-start)/1_000_000,json.writeValueAsString(record));
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a
                && a.getResponse() != null && !a.getResponse().isCommitted()) {
            a.getResponse().setHeader("X-Rerag-Steps", String.join(",",steps));
        }
        return result;
    }

    public record Trial(ReasoningResult result, java.util.List<EvidenceHit> ranking, java.util.List<String> steps) {}

    /** Evaluate a checked immutable binding without a servlet, user chat history or answer cache. */
    public Trial evaluate(ReasoningRequest request, Binding binding, ModelControl.Observer observer) {
        var agent = binding.agent();
        var choice = new Selection(agent.strategy(), agent.expansion(), agent.backend(), binding);
        var article = article(choice,request);
        if (article.isPresent()) {
            var proof = article.get();
            return new Trial(proof.result(),proof.candidates(),List.of("SCOPED_ES_"+proof.ranking(),"SPAN_CHECK"));
        }
        var exact = lookup(choice, request);
        if (exact.isPresent()) {
            var proof = exact.get();
            return new Trial(proof.inspection().result(), proof.path(), List.of(EXACT));
        }
        var attempt = new Attempt(observer);
        ChatClient scoped = clients.measured(attempt);
        var guidance = choice.backend().graph() ? new GraphGuidance() : null;
        var policy = policy(choice, scoped, guidance);
        var result = policy.answer(request, new LlmQueryPlanner(scoped, outline),
                new LlmEvidenceAssessor(scoped, guidance), generator(binding, scoped, guidance));
        if (ClaimGate.needed(request,result)) result = ClaimGate.verify(request,result,scoped,json);
        return new Trial(attempt.finish(result), policy.firstRanking(), policy.decisions().stream().map(Decision::action).toList());
    }

    private AnswerGenerator generator(Binding binding, ChatClient client, GraphGuidance guidance) {
        if (binding == null) return new LlmAnswerGenerator(client, null, "", java.util.Set.of(), ignored -> false, guidance);
        return new LlmAnswerGenerator(client, binding.model().options(), binding.instruction(),
                agents.reportedNames(binding.model().model()), SecondaryChat::trusted, guidance);
    }

    private boolean usesGraph(Selection choice) {
        return choice.backend().graph();
    }

    private ExperimentPolicy policy(Selection choice, ChatClient client, GraphGuidance guidance) {
        return new ExperimentPolicy(choice.strategy(), choice.expansion(),
                q -> {
                    if (usesGraph(choice)) return graph.rank(q, choice.backend() == Backend.GRAPH_GLOBAL, guidance);
                    if (choice.backend() == Backend.MILVUS) {
                        var vectors = milvus.getIfAvailable();
                        if (vectors == null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
                        return vectors.search(q, index);
                    }
                    return switch (choice.strategy()) {
                        case NAIVE -> index.denseOnly(q);
                        case ADVANCED, ADAPTIVE -> index.compare(q, true);
                        case RERAG -> refinement == null ? index.compare(q) : refinement.search(index,q);
                        default -> index.compare(q);
                    };
                }, prompt -> client.prompt().user(prompt).call().content());
    }
}
