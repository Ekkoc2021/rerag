package com.rerag.boot.governance;

import com.rerag.boot.governance.AgentCatalog.*;
import com.rerag.boot.iam.TenantDirectory;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@Service
@Profile("lab")
public final class AgentRegistry {
    public record Event(long revision, String operation, String target, String actor, Instant created) {}
    public record View(long revision, Set<String> allowedModels, AgentCatalog catalog, List<Event> events) {}
    public record Published(String ref, String name, StrategyInfo retrieval) {}
    public record StrategyInfo(String strategy, String expansion, String backend) {}
    public record Receipt(long revision, String target) {}
    private record Snapshot(long revision, AgentCatalog catalog) {}

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final TenantDirectory directory;
    private final ChatClient client;
    private final String tenant;
    private final Environment environment;
    private final PublicationGuard publicationGuard;
    private final Set<String> allowedModels;

    public AgentRegistry(JdbcTemplate db, PlatformTransactionManager transactions, ObjectMapper json,
                         TenantDirectory directory, ChatClient client, Environment environment, PublicationGuard publicationGuard,
                         @Value("${rerag.deployment}") String tenant,
                         @Value("${spring.ai.openai.chat.options.model}") String primary,
                         @Value("${rerag.agents.additional-models:}") String additional) {
        this.db = db;
        this.tx = new TransactionTemplate(transactions);
        this.json = json;
        this.directory = directory;
        this.client = client;
        this.tenant = tenant;
        this.environment = environment;
        this.publicationGuard = publicationGuard;
        this.allowedModels = Stream.concat(Stream.of(primary), Arrays.stream(additional.split(",")))
                .map(String::strip).filter(s -> !s.isEmpty()).collect(Collectors.toUnmodifiableSet());
        tx.executeWithoutResult(status -> initialize());
    }

    private void initialize() {
        db.execute("select pg_advisory_xact_lock(73013001)");
        db.execute("""
                create table if not exists agent_catalog (
                    tenant text primary key, revision bigint not null, payload jsonb not null)
                """);
        db.execute("""
                create table if not exists agent_event (
                    tenant text not null, revision bigint not null, actor text not null,
                    operation text not null, target text not null, created timestamptz default clock_timestamp(),
                    primary key(tenant,revision))
                """);
        db.update("""
                insert into agent_catalog(tenant,revision,payload) values (?,1,?::jsonb)
                on conflict (tenant) do nothing
                """, tenant, json.writeValueAsString(AgentCatalog.empty()));
    }

    private Snapshot read() {
        return db.queryForObject("select revision,payload from agent_catalog where tenant=?",
                (rs, row) -> new Snapshot(rs.getLong(1), json.readValue(rs.getString(2), AgentCatalog.class)), tenant);
    }

    View view() {
        var state = read();
        var events = db.query("""
                select revision,operation,target,actor,created from agent_event
                where tenant=? and revision<=? order by revision desc limit 50
                """, (rs, row) -> new Event(rs.getLong(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getTimestamp(5).toInstant()), tenant, state.revision);
        return new View(state.revision, allowedModels, state.catalog, events);
    }

    List<Published> published() {
        var catalog = read().catalog;
        return catalog.active().values().stream().sorted().filter(ref ->
                allowedModels.contains(catalog.models().get(catalog.agents().get(ref).modelRef()).model()))
                .map(ref -> {
                    Agent agent = catalog.agents().get(ref);
                    return new Published(ref, agent.name(), new StrategyInfo(agent.strategy().name(),
                            agent.expansion().name(), agent.backend().name()));
                }).toList();
    }

    public Binding resolve(String ref) {
        return read().catalog.resolve(ref, allowedModels);
    }

    public boolean hasAgent(String id) {
        return read().catalog.agents().containsKey(id + "@1");
    }

    /** For the isolated evaluation worker only. Public requests always go through resolve. */
    public Binding evaluationBinding(String ref) {
        return read().catalog.preview(ref, allowedModels);
    }

    Receipt model(String actor, long revision, String id, Model item) {
        return update(actor, revision, "MODEL", catalog -> catalog.addModel(id, item, allowedModels));
    }

    Receipt prompt(String actor, long revision, String id, Template item) {
        return update(actor, revision, "PROMPT", catalog -> catalog.addPrompt(id, item));
    }

    Receipt agent(String actor, long revision, String id, Agent item) {
        return update(actor, revision, "AGENT", catalog -> catalog.addAgent(id, item));
    }

    Receipt publish(String actor, long revision, String ref) {
        return update(actor, revision, "PUBLISH", catalog -> {
            var change = catalog.publish(ref, allowedModels);
            publicationGuard.requireEligible(ref);
            return change;
        });
    }

    Receipt withdraw(String actor, long revision, String ref) {
        return update(actor, revision, "WITHDRAW", catalog -> catalog.withdraw(ref));
    }

    Receipt probe(String actor, long revision, String ref) {
        var snapshot = read();
        checkRevision(snapshot.revision, revision);
        var model = snapshot.catalog.allowedModel(ref, allowedModels);
        // Never hold a database lock or transaction during a provider request.
        Check check = testConnection(model);
        return update(actor, revision, check.ok() ? "PROBE_OK" : "PROBE_FAILED", catalog -> catalog.checked(ref, check));
    }

    /** Some model gateways return a canonical name instead of the request alias. */
    public Set<String> reportedNames(String requested) {
        String alias = environment.getProperty("rerag.agents.reported-models." + requested, requested);
        return alias.isBlank() || requested.equals(alias) ? Set.of(requested) : Set.of(requested, alias);
    }

    private Check testConnection(Model model) {
        long start = System.nanoTime();
        String reported = "";
        boolean ok = false;
        try {
            var result = client.prompt(new Prompt("只回复 OK", model.options())).call().chatResponse();
            if (result != null && result.getMetadata().getModel() != null) {
                reported = result.getMetadata().getModel();
                String text = result.getResult().getOutput().getText();
                ok = reportedNames(model.model()).contains(reported) && text != null && !text.isBlank();
            }
        } catch (RuntimeException unavailable) {
            // Provider errors can include request URLs or credentials. Do not persist raw responses.
        }
        return new Check(ok, reported, (System.nanoTime() - start) / 1_000_000, Instant.now());
    }

    private static void checkRevision(long actual, long expected) {
        if (actual != expected) throw new ResponseStatusException(HttpStatus.CONFLICT);
    }

    private Receipt update(String actor, long revision, String operation, Function<AgentCatalog, Change> edit) {
        return tx.execute(status -> {
            if (!directory.session(actor).administrator()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            var snapshot = read();
            checkRevision(snapshot.revision, revision);
            Change change = edit.apply(snapshot.catalog);
            int changed = db.update("""
                    update agent_catalog set revision=revision+1, payload=?::jsonb where tenant=? and revision=?
                    """, json.writeValueAsString(change.next()), tenant, revision);
            checkRevision(changed, 1);
            db.update("insert into agent_event(tenant,revision,actor,operation,target) values(?,?,?,?,?)",
                    tenant, revision + 1, actor, operation, change.target());
            return new Receipt(revision + 1, change.target());
        });
    }
}
