package com.rerag.boot.api;

import com.rerag.service.reasoning.*;
import com.rerag.service.reasoning.ExperimentPolicy.*;
import com.rerag.service.retrieval.*;
import com.rerag.service.retrieval.es.ElasticsearchEvidenceIndex;
import com.rerag.service.retrieval.es.ElasticsearchProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Locale;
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
    private final ReasoningGraph baseline;
    private final QueryPlanner planner;
    private final EvidenceAssessor assessor;
    private final AnswerGenerator generator;
    private final ChatClient model;
    private final ElasticsearchEvidenceIndex index;
    private final ObjectProvider<MilvusStore> milvus;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Strategy defaultStrategy;

    ManagedPipeline(ReasoningGraph baseline, QueryPlanner planner, EvidenceAssessor assessor,
            AnswerGenerator generator, ChatClient model, ElasticsearchProperties config,
            EmbeddingProvider embedding, ObjectProvider<Reranker> reranker, JdbcTemplate db, ObjectMapper json,
            ObjectProvider<MilvusStore> milvus, @Value("${rerag.strategy:RERAG}") Strategy defaultStrategy) {
        this.baseline = baseline;
        this.planner = planner;
        this.assessor = assessor;
        this.generator = generator;
        this.model = model;
        this.index = new ElasticsearchEvidenceIndex(config, embedding, reranker.getIfAvailable());
        this.db = db;
        this.json = json;
        this.milvus = milvus;
        this.defaultStrategy = defaultStrategy;
    }

    private record Selection(Strategy strategy, Expansion expansion, Backend backend) {}
    private enum Backend { ELASTICSEARCH, MILVUS }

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
        HttpServletRequest request = RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a
                ? a.getRequest() : null;
        return new Selection(select(request, "Strategy", defaultStrategy),
                select(request,"Expansion",Expansion.NONE), select(request,"Backend",Backend.ELASTICSEARCH));
    }

    String variant() {
        var choice = selection();
        return choice.strategy() + "/" + choice.expansion() + "/" + choice.backend();
    }

    ReasoningResult answer(ReasoningRequest request, String traceId, String actor) {
        var choice = selection();
        if (choice.strategy() == Strategy.RERAG && choice.expansion() == Expansion.NONE
                && choice.backend() == Backend.ELASTICSEARCH) return baseline.run(request);
        long start = System.nanoTime();
        var policy = new ExperimentPolicy(choice.strategy(), choice.expansion(),
                q -> {
                    if (choice.backend() == Backend.MILVUS) {
                        var vectors = milvus.getIfAvailable();
                        if (vectors == null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
                        return vectors.search(q, index);
                    }
                    return switch (choice.strategy()) {
                        case NAIVE -> index.denseOnly(q);
                        case ADVANCED, ADAPTIVE -> index.compare(q, true);
                        default -> index.compare(q);
                    };
                }, prompt -> model.prompt().user(prompt).call().content());
        var result = policy.answer(request, planner, assessor, generator);
        var record = Map.of("decisions", policy.decisions(), "outcome",result.outcome(),
                "rounds",result.rounds(),"degraded",result.degraded());
        db.update("insert into lab_run(id,actor,mode,elapsed_ms,report) values(?,?,?,?,?::jsonb)",
                UUID.fromString(traceId),actor,variant(),(System.nanoTime()-start)/1_000_000,json.writeValueAsString(record));
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a
                && a.getResponse() != null) {
            a.getResponse().setHeader("X-Rerag-Steps", String.join(",",
                    policy.decisions().stream().map(Decision::action).toList()));
        }
        return result;
    }
}
