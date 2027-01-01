package com.rerag.boot.api;

import java.io.IOException;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

/** Route text-only managed calls. Only explicitly compatible model names can share traffic. */
@Component
@Profile("lab")
@ConditionalOnProperty(name="rerag.resources.enabled", havingValue="true")
final class ResourceRouter {
    enum Policy { ROUND_ROBIN, WEIGHTED, LEAST_BUSY, ADAPTIVE }
    interface Call {
        ChatResponse invoke(ResourceVault.Target target, ModelAdmission.Reservation slot);
    }

    private final ResourceCatalog catalog;
    private final ModelAdmission admission;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final String defaultModel;
    private final Policy policy;
    final ResourceHealth health;
    final ModelWindow window = new ModelWindow(System::currentTimeMillis);
    private final AtomicLong sequence = new AtomicLong();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    ResourceRouter(ResourceCatalog catalog, ModelAdmission admission, JdbcTemplate db, ObjectMapper json,
                   @Value("${spring.ai.openai.chat.options.model}") String defaultModel,
                   @Value("${rerag.resources.policy:ADAPTIVE}") Policy policy) {
        this.catalog = catalog;
        this.admission = admission;
        this.db = db;
        this.json = json;
        this.defaultModel = defaultModel;
        this.policy = policy;
        health = new ResourceHealth(db);
    }

    record Load(long active, long requests, long tokens) {
        double score(ResourceCatalog.Resource r, Policy policy) {
            double busy = (double)active / r.slots();
            if (policy == Policy.LEAST_BUSY) return busy;
            return Math.max(busy, Math.max((double)requests / r.rpm(), (double)tokens / r.tpm()));
        }
    }

    Map<String,Load> loads() {
        var since = db.queryForObject("select current_timestamp", java.sql.Timestamp.class).toInstant().minusSeconds(60);
        var cutoff = java.sql.Timestamp.from(since);
        var result = new HashMap<String,Load>();
        db.query("""
            select account, count(case when active then 1 end),
            count(case when started>=? then 1 end),
            sum(case when started>=? then coalesce(actual,reserved) else 0 end)
            from model_reservation where account like 'dyn:%' and started>=? group by account
            """, rs -> {
            result.put(rs.getString(1).substring(4), new Load(rs.getLong(2),rs.getLong(3),rs.getLong(4)));
        }, cutoff, cutoff, java.sql.Timestamp.from(since.minusSeconds(60)));
        return result;
    }

    List<ResourceCatalog.Resource> order(List<ResourceCatalog.Resource> rows, String model) {
        var ready = new ArrayList<>(rows.stream().filter(r -> r.enabled() && r.model().equals(model)).toList());
        if (ready.isEmpty()) return ready;
        long next = sequence.getAndIncrement();
        long sum = ready.stream().mapToLong(ResourceCatalog.Resource::weight).sum();
        long step = Math.floorMod(next, sum);
        int index = 0;
        while (step >= ready.get(index).weight()) step -= ready.get(index++).weight();
        Collections.rotate(ready, policy == Policy.ROUND_ROBIN ? -Math.floorMod(next, ready.size()) : -index);
        if (policy == Policy.ADAPTIVE || policy == Policy.LEAST_BUSY) {
            var usage = loads();
            ready.sort(Comparator.comparingDouble(r -> usage.getOrDefault(r.group(),new Load(0,0,0)).score(r,policy)));
        }
        return ready;
    }

    ChatResponse execute(String model, ModelAdmission.Lane lane, long tokens, Call call) {
        var snapshot = catalog.snapshot();
        return runCandidates(snapshot,order(snapshot.resources(),model),lane,tokens,call);
    }

    private ChatResponse runCandidates(ResourceCatalog.Snapshot snapshot, List<ResourceCatalog.Resource> ordered,
                                       ModelAdmission.Lane lane, long tokens, Call call) {
        var exhausted = new HashSet<String>();
        var pauses = health.paused();
        int calls = 0;
        ResourceHealth.Rejection last = null;
        for (var row : ordered) {
            if (exhausted.contains(row.group()) || pauses.containsKey("g:"+row.group())
                    || pauses.containsKey("k:"+row.id())) continue;
            ResourceVault.Target target;
            try {
                target = catalog.target(row);
            } catch (ResponseStatusException missing) {
                continue;
            }
            var breaker = health.circuit(row.id());
            long ticket = breaker.acquire();
            if (ticket < 0) continue;
            ModelAdmission.Reservation slot;
            try {
                slot = admission.reserve(row,snapshot.revision(),lane,tokens);
            } catch (ModelAdmission.Denied limited) {
                breaker.abandon(ticket);
                if (Set.of("store","changed").contains(limited.reason)) throw limited;
                exhausted.add(row.group());
                continue;
            }
            long started = System.nanoTime();
            boolean success = false;
            long elapsed = -1;
            try (slot) {
                calls++;
                ChatResponse result;
                try {
                    result = call.invoke(target,slot);
                } finally {
                    elapsed = (System.nanoTime()-started)/1_000_000;
                }
                var usage = result.getMetadata().getUsage();
                if (usage != null) slot.receipt(usage.getPromptTokens(), usage.getCompletionTokens());
                success = true;
                breaker.finish(ticket,true);
                return result;
            } catch (ResourceHealth.Rejection failure) {
                breaker.finish(ticket,failure.status < 500);
                health.reject(row,failure);
                if (failure.status == 429) exhausted.add(row.group());
                if (!failure.retryable() || calls >= 2) throw failure;
                last = failure;
            } catch (RuntimeException ambiguous) {
                if (ambiguous instanceof java.util.concurrent.CancellationException ||
                        ambiguous instanceof StreamingChat.BudgetExceeded) breaker.abandon(ticket);
                else breaker.finish(ticket,false);
                throw ambiguous;
            } finally {
                window.record(row.id(),elapsed < 0 ? (System.nanoTime()-started)/1_000_000 : elapsed,
                        success,slot.input(),slot.output());
            }
        }
        if (last != null) throw last;
        throw new ModelAdmission.Denied("pool");
    }

    ChatResponse chat(Prompt prompt, ModelAdmission.Lane lane, long tokens, LiveTurn turn) {
        return text(prompt,lane,tokens,turn,null);
    }

    /** Explicit admin probe of exactly one registered endpoint, even before enabling business traffic. */
    void probe(String id) {
        var snapshot = catalog.snapshot();
        var row = snapshot.resources().stream().filter(r -> r.id().equals(id)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST));
        int output = admission.cap(32);
        var opts = org.springframework.ai.chat.prompt.ChatOptions.builder().model(row.model()).maxTokens(output).build();
        var prompt = new Prompt("Reply with OK.",opts);
        text(prompt,ModelAdmission.Lane.BACKGROUND,ModelAdmission.input(prompt)+output,null,
                new Probe(snapshot,row));
    }

    private record Probe(ResourceCatalog.Snapshot snapshot, ResourceCatalog.Resource row) {}

    private ChatResponse text(Prompt prompt, ModelAdmission.Lane lane, long tokens, LiveTurn turn, Probe probe) {
        var opts = prompt.getOptions();
        String model = opts.getModel() == null ? defaultModel : opts.getModel();
        var body = new HashMap<String,Object>();
        body.put("model",model);
        body.put("max_tokens",opts.getMaxTokens());
        if (opts.getTemperature() != null) body.put("temperature",opts.getTemperature());
        body.put("messages",prompt.getInstructions().stream().map(m -> {
            var role = m.getMessageType().name().toLowerCase(Locale.ROOT);
            if (!Set.of("user","system","assistant").contains(role)) throw new IllegalArgumentException("Text only");
            return Map.of("role",role,"content",m.getText());
        }).toList());
        long deadline = System.nanoTime()+Duration.ofSeconds(15).toNanos();
        Call send = (target,slot) -> {
            if (turn != null) turn.check();
            long timeout = (deadline-System.nanoTime())/1_000_000;
            if (turn != null) timeout = Math.min(timeout,turn.available());
            if (timeout < 100) throw new StreamingChat.BudgetExceeded();
            var req = HttpRequest.newBuilder(target.endpoint()).timeout(Duration.ofMillis(timeout))
                    .header("Authorization","Bearer "+target.key()).header("Content-Type","application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
            try {
                var response = http.send(req,BoundedChatBody.handler());
                if (response.statusCode() != 200) throw new ResourceHealth.Rejection(response.statusCode(),response.headers());
                var root = json.readTree(response.body());
                var choice = root.path("choices").path(0);
                String text = choice.path("message").path("content").asString("");
                String reported = root.path("model").asString("");
                if (text.isBlank() || !model.equals(reported) || !"stop".equals(choice.path("finish_reason").asString("")))
                    throw new IllegalStateException("Invalid chat result");
                var usage = root.path("usage");
                var metadata = ChatResponseMetadata.builder().id(root.path("id").asString("")).model(reported)
                        .usage(new DefaultUsage(usage.path("prompt_tokens").asInt(0),usage.path("completion_tokens").asInt(0)));
                return new ChatResponse(List.of(new Generation(new AssistantMessage(text))),metadata.build());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted");
            } catch (IOException failed) {
                throw new IllegalStateException("Chat transport unavailable");
            }
        };
        return probe == null ? execute(model,lane,tokens,send)
                : runCandidates(probe.snapshot(),List.of(probe.row()),lane,tokens,send);
    }
}
