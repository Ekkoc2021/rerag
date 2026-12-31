package com.rerag.boot.api;

import com.rerag.service.cache.KnowledgeEpoch;
import com.rerag.service.retrieval.*;
import com.rerag.service.retrieval.es.ElasticsearchEvidenceIndex;
import com.rerag.service.retrieval.es.ElasticsearchProperties;
import java.io.IOException;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Versioned vector projection. No source text, signing keys or user prompts are sent to Milvus. */
@RestController
@Profile("lab")
@ConditionalOnProperty(name="rerag.milvus-url")
public class MilvusStore {
    private final StorageHttp client;
    private final EmbeddingProvider embeddings;
    private final ElasticsearchEvidenceIndex es;
    private final JdbcTemplate db;
    private final KnowledgeEpoch epoch;
    private final ObjectMapper json;
    private final int dimension;

    public MilvusStore(@Value("${rerag.milvus-url}") String url, ElasticsearchProperties config,
                       EmbeddingProvider embeddings, ObjectProvider<Reranker> reranker, JdbcTemplate db,
                       KnowledgeEpoch epoch, ObjectMapper json,
                       @Value("${rerag.milvus-token:}") String token) {
        this.embeddings = embeddings;
        this.es = new ElasticsearchEvidenceIndex(config, embeddings, reranker.getIfAvailable());
        this.dimension = config.embeddingDimensions();
        this.db = db;
        this.epoch = epoch;
        this.json = json;
        client = new StorageHttp(url, Duration.ofSeconds(3), token.isBlank() ? null : "Bearer " + token);
        db.execute("""
            create table if not exists vector_release (
              collection text primary key, epoch bigint not null, total int not null,
              created timestamptz not null default now(), active boolean not null default false)
            """);
        db.execute("create unique index if not exists vector_active on vector_release(active) where active");
    }

    boolean behind() {
        return Boolean.TRUE.equals(db.queryForObject(
                "select exists(select 1 from vector_release where active and epoch<>?)", Boolean.class, epoch.current()));
    }

    List<Map<String, Object>> activeReleases() {
        return db.queryForList("select epoch,total,created from vector_release where active");
    }

    private JsonNode call(String path, String collection, Map<String,?> args) {
        Map<String,Object> body = new LinkedHashMap<>(args);
        body.put("collectionName",collection);
        boolean read = "entities/search".equals(path) || "entities/query".equals(path);
        try {
            var response = client.send("POST", "/v2/vectordb/" + path, json.writeValueAsString(body),
                    "application/json", Duration.ofSeconds(35), read);
            if (response.statusCode() == 200) {
                var decoded = json.readTree(response.body());
                if (decoded != null && decoded.path("code").asInt(-1) == 0) return decoded.path("data");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | tools.jackson.core.JacksonException unavailable) {
            // Keep provider payloads, endpoint details and credentials out of error responses.
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Vector operation failed: " + path);
    }

    @PostMapping("/api/v1/platform/vectors")
    public synchronized Map<String,Object> publish() {
        long generation = epoch.current();
        String collection = "rerag_" + UUID.randomUUID().toString().replace("-","");
        call("collections/create",collection,Map.of("dimension",dimension,"metricType","COSINE",
                "autoID",false,"params", Map.of("enableDynamicField",true,"consistencyLevel","Strong")));
        int count = 0;
        String after = "";
        try {
            while (true) {
                var page = es.vectorPage(after,64);
                if (page.isEmpty()) break;
                var rows = new ArrayList<Map<String,Object>>();
                for (var row : page) {
                    var entry = new HashMap<>(row);
                    entry.put("id", ++count);
                    rows.add(entry);
                    after = (String) row.get("chunk");
                }
                var inserted = call("entities/insert",collection,Map.of("data",rows));
                if (inserted.path("insertCount").asInt() != rows.size()) throw new IllegalStateException("Short write");
            }
            if (epoch.current() != generation || count == 0) throw new ResponseStatusException(HttpStatus.CONFLICT);
            var check = call("entities/query",collection,Map.of("filter","id > 0",
                    "consistencyLevel","Strong","outputFields",List.of("count(*)")));
            if (check.path(0).path("count(*)").asInt(-1) != count) throw new IllegalStateException("Count mismatch");
            db.update("""
                with prior as (update vector_release set active=false where active returning collection)
                insert into vector_release(collection,epoch,total,active)
                select ?,?,?,true from (select count(*) from prior) p
                """,collection,generation,count);
            return Map.of("collection",collection,"epoch",generation,"count",count);
        } catch (RuntimeException failure) {
            // Do not drop a collection whose activation may have committed during a lost DB response.
            if (db.queryForObject("select count(*) from vector_release where collection=?",Integer.class,collection)==0) {
                call("collections/drop",collection,Map.of());
            }
            throw failure;
        }
    }

    ElasticsearchEvidenceIndex.Rankings search(EvidenceQuery query, ElasticsearchEvidenceIndex index) {
        if (query.grantedSpaces().isEmpty()) return empty();
        long generation = epoch.current();
        var releases = db.queryForList("select collection from vector_release where active and epoch=?",String.class,generation);
        if (releases.isEmpty()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Refresh vector release");
        String filter = "space in " + json.writeValueAsString(query.grantedSpaces());
        if (query.documentId()!=null) filter += " and doc == " + json.writeValueAsString(query.documentId());
        var data = call("entities/search",releases.getFirst(), Map.of("data",List.of(embeddings.embed(query.request().question())),
                "consistencyLevel","Strong","limit",100,"filter",filter,"outputFields",List.of("chunk","rev")));
        var ids = new LinkedHashMap<String,Long>();
        data.forEach(row -> ids.put(row.path("chunk").asText(),row.path("rev").asLong()));
        var hits = index.hydrate(query,ids);
        if (generation != epoch.current()) throw new ResponseStatusException(HttpStatus.CONFLICT,"Knowledge changed");
        return new ElasticsearchEvidenceIndex.Rankings(List.of(),hits,hits,hits,true,"MILVUS");
    }

    private ElasticsearchEvidenceIndex.Rankings empty() {
        return new ElasticsearchEvidenceIndex.Rankings(List.of(),List.of(),List.of(),List.of(),true,"EMPTY");
    }
}
