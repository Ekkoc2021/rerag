package com.rerag.boot.graph;

import com.rerag.boot.api.AnswerRequest;
import com.rerag.boot.api.AnswerRequestMapper;
import com.rerag.boot.iam.TenantDirectory;
import com.rerag.service.cache.KnowledgeEpoch;
import com.rerag.service.ingest.ParsedChunk;
import com.rerag.service.ingest.ParserClient;
import com.rerag.service.ingest.ParserClientException;
import com.rerag.service.retrieval.EvidenceQuery;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/v1/graph")
@Profile("lab")
public class GraphController {
    public record Edit(@NotBlank String space,
                       @NotBlank @Pattern(regexp="[A-Za-z0-9_.-]{1,128}") String document,
                       @Positive long version, @NotNull @PositiveOrZero Long revision,
                       @NotNull RelationExtractor.Mode mode) {}
    public record Question(@NotBlank @Size(max=2000) String question, Map<String,String> dimensions,
                           String asOf, boolean global, @Min(1) @Max(4) int hops) {}
    public record Preview(@NotBlank @Size(max=255) String filename,
                          @NotBlank @Size(max=2796204) String contentBase64) {}

    private final GraphRetrieval retrieval;
    private final GraphProjection store;
    private final TenantDirectory directory;
    private final KnowledgeEpoch epoch;
    private final ParserClient parser;
    private final AnswerRequestMapper mapper;
    private final RelationExtractor extractor;

    GraphController(GraphRetrieval retrieval, GraphProjection store, TenantDirectory directory,
                    KnowledgeEpoch epoch, ParserClient parser, AnswerRequestMapper mapper,
                    ChatClient client, ObjectMapper json) {
        this.retrieval = retrieval;
        this.store = store;
        this.directory = directory;
        this.epoch = epoch;
        this.parser = parser;
        this.mapper = mapper;
        this.extractor = new RelationExtractor(json, prompt -> client.prompt().user(prompt).call().content());
    }

    private Set<String> writable(String actor) {
        var access = directory.current(actor).access();
        var result = new HashSet<>(access.publicationSpaces());
        result.retainAll(access.spaces());
        return result;
    }

    private void authorize(String actor, Edit request) {
        if (!writable(actor).contains(request.space())) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if (request.revision() != store.revision()) throw new ResponseStatusException(HttpStatus.CONFLICT);
    }

    @GetMapping("/documents")
    public Map<String,Object> documents(@RequestHeader("X-User-Id") String actor) {
        long revision = store.revision();
        return Map.of("revision", revision, "documents", store.list(writable(actor)));
    }

    @PostMapping("/build")
    public Map<String,Object> build(@RequestHeader("X-User-Id") String actor, @Valid @RequestBody Edit request) {
        authorize(actor, request);
        long generation = epoch.current();
        var hits = retrieval.document(request.space(), request.document(), request.version());
        var result = extractor.extract(hits, request.mode());
        var source = new GraphProjection.Source(request.space(), request.document(), request.version(),
                result.links().size(), request.mode().name(), actor, request.revision());
        long revision = store.replace(source, result.links(), generation);
        return Map.of("revision", revision, "chunks", hits.size(), "relations", result.links().size(),
                "calls", result.calls(), "rejected", result.rejected());
    }

    @PostMapping("/remove")
    public Map<String,Long> remove(@RequestHeader("X-User-Id") String actor, @Valid @RequestBody Edit request) {
        authorize(actor, request);
        return Map.of("revision", store.remove(request.space(), request.document(), request.version(), request.revision()));
    }

    @PostMapping("/search")
    public GraphRetrieval.Search search(@RequestHeader("X-User-Id") String actor, @Valid @RequestBody Question request) {
        var body = new AnswerRequest(request.question(), request.dimensions(), request.asOf());
        var scope = mapper.toReasoningRequest(body, directory.current(actor).access().spaces()).scope();
        var query = new EvidenceQuery(new EvidenceQuery.Request(request.question(), scope.dimensions(),
                scope.asOf(), 12), scope.grantedSpaces());
        return retrieval.preview(query, request.global(), request.hops());
    }

    /** Preview only. Does not update the catalog, the graph, or a cache. */
    @PostMapping("/preview")
    public List<ParsedChunk> preview(@Valid @RequestBody Preview body) {
        try {
            byte[] data = Base64.getDecoder().decode(body.contentBase64());
            if (data.length > 2 * 1024 * 1024) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
            return parser.parsePdf("preview", body.filename(), data);
        } catch (ParserClientException e) {
            throw new ResponseStatusException(e.isRetryable() ? HttpStatus.SERVICE_UNAVAILABLE
                    : HttpStatus.UNPROCESSABLE_ENTITY, "Unable to extract document");
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid file");
        }
    }
}
