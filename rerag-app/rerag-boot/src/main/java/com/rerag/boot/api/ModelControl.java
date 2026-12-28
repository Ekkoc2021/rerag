package com.rerag.boot.api;

import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods=false)
@Profile("lab")
public class ModelControl {
    /** Both live and scoped clients share admission control, circuit breaker and telemetry. */
    public record Clients(Controlled shared) {
        public ChatClient measured(Observer observer) {
            return ChatClient.builder(new ChatModel() {
                @Override public ChatOptions getOptions() { return shared.getOptions(); }
                @Override public ChatResponse call(Prompt prompt) { return shared.call(prompt, observer); }
            }).build();
        }
    }

    public interface Observer {
        void invoked(String model, Integer input, Integer output);
    }

    @Bean
    @Primary
    public ChatClient controlledClient(Clients clients) {
        return ChatClient.builder(clients.shared()).build();
    }

    @Bean
    public Clients clients(ChatModel model, JdbcTemplate db, MeterRegistry meters,
            @Value("${rerag.fallback-model:}") String fallback) {
        db.execute("""
            create table if not exists chat_usage (
             id bigserial primary key, created timestamptz default now(), model text not null,
             fallback boolean not null, ok boolean not null, ms bigint not null, input int, output int)
            """);
        return new Clients(new Controlled(model,db,meters,fallback));
    }

    static final class Controlled implements ChatModel {
        private final ChatModel delegate;
        private final String fallback;
        private final JdbcTemplate db;
        private final MeterRegistry meters;
        private final Semaphore permits = new Semaphore(8);
        private final AtomicInteger failed = new AtomicInteger();
        private final AtomicLong reopen = new AtomicLong();

        Controlled(ChatModel model, JdbcTemplate db, MeterRegistry meters, String fallback) {
            delegate=model;
            this.db=db;
            this.meters=meters;
            this.fallback=fallback;
        }

        // ChatClient uses getOptions() to build provider-specific runtime requests.
        @Override public ChatOptions getOptions() { return delegate.getOptions(); }
        @Override public ChatOptions getDefaultOptions() { return delegate.getDefaultOptions(); }
        @Override public ChatResponse call(Prompt prompt) { return call(prompt, null); }

        ChatResponse call(Prompt prompt, Observer observer) {
            if (!permits.tryAcquire()) throw new IllegalStateException("Chat concurrency limit");
            try {
                if (System.currentTimeMillis() >= reopen.get()) {
                    try {
                        var response=invoke(prompt,false,observer);
                        failed.set(0);
                        return response;
                    } catch (RuntimeException primaryFailure) {
                        if (failed.incrementAndGet()>=4) {
                            reopen.set(System.currentTimeMillis()+30000);
                            failed.set(0);
                        }
                        if (fallback.isBlank()) throw primaryFailure;
                    }
                } else if (fallback.isBlank()) throw new IllegalStateException("Chat circuit open");
                var options = prompt.getOptions()==null ? delegate.getOptions().mutate() : prompt.getOptions().mutate();
                return invoke(prompt.mutate().chatOptions(options.model(fallback).build()).build(),true,observer);
            } finally {
                permits.release();
            }
        }

        private ChatResponse invoke(Prompt prompt, boolean backup, Observer observer) {
            long start=System.nanoTime();
            ChatResponse result=null;
            try {
                result=delegate.call(prompt);
                return result;
            } catch (RuntimeException failure) {
                System.getLogger(ModelControl.class.getName()).log(System.Logger.Level.WARNING,
                        "Model failure type: " + failure.getClass().getSimpleName());
                throw failure;
            } finally {
                try {
                    var meta=result == null ? null : result.getMetadata();
                    var usage=meta == null ? null : meta.getUsage();
                    String name=meta==null || meta.getModel()==null ? (backup?fallback:"primary") : meta.getModel();
                    if (observer != null) observer.invoked(name, usage == null ? null : usage.getPromptTokens(),
                            usage == null ? null : usage.getCompletionTokens());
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
