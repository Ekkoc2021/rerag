package com.rerag.boot.api;

import java.time.Duration;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods=false)
@Profile("lab")
public class ModelControl {
    /** Both live and scoped clients share admission control, circuit breaker and telemetry. */
    public record Clients(Controlled shared) {
        public ChatClient measured(Observer observer) {
            return client(observer, false);
        }
        public ChatClient background(Observer observer) {
            return client(observer, true);
        }
        private ChatClient client(Observer observer, boolean background) {
            return ChatClient.builder(new ChatModel() {
                @Override public ChatOptions getOptions() { return shared.getOptions(); }
                @Override public ChatResponse call(Prompt prompt) {
                    observer.beforeCall(prompt);
                    return shared.call(prompt, observer, background);
                }
            }).build();
        }
    }

    public interface Observer {
        void invoked(String model, Integer input, Integer output);
        default void beforeCall(Prompt prompt) {}
        default void fallback() {}
        // Evidence assessments run on worker threads with no servlet request attributes.
        default LiveTurn accounting() { return null; }
        default LiveTurn generation() { return null; }
    }

    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ResourceRouter router;
    @Value("${rerag.model-budget.queue:32}") private int backlog;
    @Value("${rerag.model-budget.wait-ms:200}") private int waitMs;

    @Bean
    @Primary
    public ChatClient controlledClient(Clients clients) {
        return ChatClient.builder(clients.shared()).build();
    }

    @Bean
    public Clients clients(ChatModel model, JdbcTemplate db, MeterRegistry meters, SecondaryChat secondary,
            ObjectProvider<ModelAdmission> admission,
            @Value("${rerag.model-budget.local:8}") int local,
            @Value("${rerag.fallback-model:}") String fallback) {
        db.execute("""
            create table if not exists chat_usage (
             id bigserial primary key, created timestamptz default now(), model text not null,
             fallback boolean not null, ok boolean not null, ms bigint not null, input int, output int)
            """);
        var controlled = new Controlled(model,db,meters,fallback,secondary,admission.getIfAvailable(),local,backlog,waitMs);
        controlled.router = router;
        return new Clients(controlled);
    }

    static final class Controlled implements ChatModel {
        ResourceRouter router;
        private final ChatModel delegate;
        private final String fallback;
        private final JdbcTemplate db;
        private final MeterRegistry meters;
        private final ModelGate gate;
        private final ModelAdmission admission;
        private final ModelCircuit circuit = new ModelCircuit(System::nanoTime,Duration.ofSeconds(30));
        private final SecondaryChat secondary;

        Controlled(ChatModel model, JdbcTemplate db, MeterRegistry meters, String fallback) {
            this(model,db,meters,fallback,null);
        }

        Controlled(ChatModel model, JdbcTemplate db, MeterRegistry meters, String fallback, SecondaryChat secondary) {
            this(model, db, meters, fallback, secondary, null, 8);
        }

        Controlled(ChatModel model, JdbcTemplate db, MeterRegistry meters, String fallback, SecondaryChat secondary,
                   ModelAdmission admission, int local) {
            this(model,db,meters,fallback,secondary,admission,local,0,0);
        }

        Controlled(ChatModel model, JdbcTemplate db, MeterRegistry meters, String fallback, SecondaryChat secondary,
                   ModelAdmission admission, int local, int backlog, int waitMs) {
            gate = new ModelGate(local,backlog,waitMs);
            this.admission = admission;
            meters.gauge("rerag.model.local.active",gate,ModelGate::active);
            meters.gauge("rerag.model.local.limit",gate,ModelGate::limit);
            meters.gauge("rerag.model.local.queued",gate,ModelGate::queued);
            this.secondary=secondary;
            delegate=model;
            this.db=db;
            this.meters=meters;
            this.fallback=fallback;
            meters.gauge("rerag.chat.circuit.open", circuit, c -> c.state() == ModelCircuit.State.CLOSED ? 0 : 1);
        }

        // ChatClient uses getOptions() to build provider-specific runtime requests.
        @Override public ChatOptions getOptions() { return delegate.getOptions(); }
        @Override public ChatOptions getDefaultOptions() { return delegate.getDefaultOptions(); }
        @Override public ChatResponse call(Prompt prompt) { return call(prompt, null); }

        ChatResponse call(Prompt prompt, Observer observer) {
            return call(prompt, observer, false);
        }

        private ChatResponse call(Prompt prompt, Observer observer, boolean background) {
            var turn = observer == null ? null : observer.generation();
            if (turn == null && observer != null) turn = observer.accounting();
            if (!gate.enter(background,turn)) {
                meters.counter("rerag.model.local.rejected").increment();
                if (admission != null) throw new ModelAdmission.Denied("local");
                throw new IllegalStateException("Chat concurrency limit");
            }
            boolean ok = false, congested = false;
            try {
                var result = admitted(prompt,observer,background);
                ok = true;
                return result;
            } catch (ResourceHealth.Rejection failed) {
                congested = failed.status == 429 || failed.status == 503;
                throw failed;
            } finally {
                gate.leave(ok,congested);
            }
        }

        private ChatResponse admitted(Prompt prompt, Observer observer, boolean background) {
                if (router != null) return invoke(prompt,false,false,observer,background);
                boolean external = observer != null && secondary != null && secondary.enabled();
                long ticket = circuit.acquire();
                if (ticket >= 0) {
                    try {
                        var response=invoke(prompt,false,false,observer,background);
                        circuit.finish(ticket,true);
                        return response;
                    } catch (ModelAdmission.Denied limited) {
                        circuit.abandon(ticket);
                        throw limited;
                    } catch (RuntimeException primaryFailure) {
                        LiveTurn live = observer == null ? null : observer.generation();
                        if (live != null && live.stopped()) {
                            circuit.finish(ticket,true);
                            live.check();
                        }
                        // A local output/time budget must not trip the shared provider circuit.
                        circuit.finish(ticket,primaryFailure instanceof StreamingChat.BudgetExceeded);
                        if (live != null && live.available() < 750) throw primaryFailure;
                        if ((!external && fallback.isBlank()) || Thread.currentThread().isInterrupted()) throw primaryFailure;
                    }
                } else {
                    meters.counter("rerag.chat.circuit.rejected").increment();
                    if (!external && fallback.isBlank()) throw new IllegalStateException("Chat circuit open");
                }
                if (observer != null) observer.fallback();
                if (external) return invoke(prompt,true,true,observer,background);
                var options = prompt.getOptions()==null ? delegate.getOptions().mutate() : prompt.getOptions().mutate();
                return invoke(prompt.mutate().chatOptions(options.model(fallback).build()).build(),true,false,observer,background);
        }

        private ChatResponse backup(Prompt prompt, LiveTurn turn, boolean external) {
            long remaining = turn.available();
            if (remaining < 750) throw new StreamingChat.BudgetExceeded();
            long start = turn.millis();
            var key = turn.beginAttempt("BACKUP");
            ChatResponse reply = null;
            try {
                if (external) reply = secondary.answer(prompt, Math.min(7500, remaining));
                else reply = delegate.call(prompt);
                return reply;
            } finally {
                var usage = reply == null ? null : reply.getMetadata().getUsage();
                Integer input = usage == null ? null : usage.getPromptTokens();
                Integer output = usage == null ? null : usage.getCompletionTokens();
                boolean complete = input != null && output != null && input > 0 && output > 0;
                if (reply != null) turn.identify(key, reply.getMetadata().getModel(), reply.getMetadata().getId());
                turn.finishAttempt(key, new LiveReceipts.Entry("BACKUP", reply == null ? "UNAVAILABLE" : "OK",
                        turn.millis() - start, input, output, null, complete));
            }
        }

        private ChatResponse invoke(Prompt prompt, boolean backup, boolean external, Observer observer, boolean background) {
            LiveTurn turn = observer == null ? null : observer.generation();
            // StreamingChat reserves separately for each draft, audit and retry.
            if (admission == null || (turn != null && !backup)) return dispatch(prompt, backup, external, observer);
            if (turn == null && observer != null) turn = observer.accounting();
            if (turn != null) turn.check();
            var lane = background ? ModelAdmission.Lane.BACKGROUND :
                    turn != null && turn.mode != LiveTurn.Mode.FAST ? ModelAdmission.Lane.DEEP : ModelAdmission.Lane.ONLINE;
            var provider = external ? ModelAdmission.Provider.SECONDARY : ModelAdmission.Provider.PRIMARY;
            var options = prompt.getOptions() == null ? delegate.getOptions() : prompt.getOptions();
            int output = admission.cap(options == null ? null : options.getMaxTokens());
            if (external) output = Math.min(2048, output);
            var bounded = (options == null ? ChatOptions.builder() : options.mutate()).maxTokens(output).build();
            var request = prompt.mutate().chatOptions(bounded).build();
            // Allow for the secondary's extra citation instruction.
            long tokens = ModelAdmission.input(request) + output + (external ? 1024 : 0);
            if (router != null) return dispatch(request, backup, external, observer, lane, tokens);
            try (var slot = admission.reserve(provider, lane, tokens)) {
                var reply = dispatch(request, backup, external, observer);
                var usage = reply.getMetadata() == null ? null : reply.getMetadata().getUsage();
                if (usage != null) slot.receipt(usage.getPromptTokens(), usage.getCompletionTokens());
                return reply;
            }
        }

        private ChatResponse dispatch(Prompt prompt, boolean backup, boolean external, Observer observer) {
            return dispatch(prompt, backup, external, observer, null, 0);
        }

        private ChatResponse dispatch(Prompt prompt, boolean backup, boolean external, Observer observer,
                                      ModelAdmission.Lane lane, long tokens) {
            long start=System.nanoTime();
            ChatResponse result=null;
            LiveTurn live = observer == null ? null : observer.generation();
            LiveTurn auxiliary = observer == null ? null : observer.accounting();
            String route = backup ? "AUX_BACKUP" : "AUX";
            var key = auxiliary == null ? null : auxiliary.beginAttempt(route);
            try {
                if (live != null) live.check();
                if (live != null && backup) result = backup(prompt, live, external);
                else if (external) result = secondary.answer(prompt);
                else if (!backup && live != null) result = live.provider.call(prompt, live);
                else if (router != null) result = router.chat(prompt, lane, tokens, auxiliary);
                else result = delegate.call(prompt);
                if (result == null) throw new IllegalStateException("Missing model response");
                return result;
            } catch (RuntimeException failure) {
                System.getLogger(ModelControl.class.getName()).log(System.Logger.Level.WARNING,
                        "Model failure type: " + failure.getClass().getSimpleName());
                throw failure;
            } finally {
                try {
                    var meta=result == null ? null : result.getMetadata();
                    var usage=meta == null ? null : meta.getUsage();
                    String name=meta==null || meta.getModel()==null
                            ? (external ? secondary.model() : backup ? fallback : "primary") : meta.getModel();
                    if (observer != null) observer.invoked(name, usage == null ? null : usage.getPromptTokens(),
                            usage == null ? null : usage.getCompletionTokens());
                    if (auxiliary != null) {
                        Integer in = usage == null ? null : usage.getPromptTokens();
                        Integer out = usage == null ? null : usage.getCompletionTokens();
                        if (meta != null) auxiliary.identify(key, name, meta.getId());
                        auxiliary.finishAuxiliary(key, new LiveReceipts.Entry(route,
                                result == null ? "UNAVAILABLE" : "OK", (System.nanoTime()-start)/1_000_000,
                                in, out, null, in != null && in > 0 && out != null && out > 0));
                    }
                    meters.counter("rerag.chat.calls","backend",backup?"fallback":"primary","outcome",
                            result==null?"error":"ok").increment();
                    db.update("insert into chat_usage(model,fallback,ok,ms,input,output) values(?,?,?,?,?,?)",
                            name,backup,result!=null,(System.nanoTime()-start)/1000000,
                            usage==null?null:usage.getPromptTokens(), usage==null?null:usage.getCompletionTokens());
                } catch (RuntimeException observationFailure) {
                    meters.counter("rerag.chat.measurement.failed").increment();
                }
            }
        }
    }
}
