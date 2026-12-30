package com.rerag.boot.api;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.List;
import java.util.Set;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Only final generation uses the provider stream. Reasoning content is discarded on receipt. */
@Component
@Profile("lab")
@ConditionalOnProperty(name="rerag.live.enabled", havingValue="true")
final class StreamingChat {
    private final URI endpoint;
    private final String key;
    private final String model;
    private final ObjectMapper json;
    @Value("${rerag.live.primary-ms:14000}")
    private int primaryMs = 14000;
    @Value("${rerag.live.idle-ms:5500}")
    private int idleMs = 5500;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

    StreamingChat(@Value("${spring.ai.openai.chat.base-url}") String base,
                  @Value("${spring.ai.openai.chat.api-key}") String key,
                  @Value("${spring.ai.openai.chat.options.model}") String model, ObjectMapper json) {
        String root = base.replaceFirst("/+$", "");
        endpoint = URI.create(root + (root.endsWith("/v1") ? "" : "/v1") + "/chat/completions");
        if (!"https".equals(endpoint.getScheme()) || endpoint.getUserInfo() != null
                || endpoint.getQuery() != null || endpoint.getFragment() != null)
            throw new IllegalArgumentException("HTTPS chat endpoint required");
        this.model = model;
        this.key = key;
        this.json = json;
    }

    Map<String,Object> payload(Prompt prompt, LiveTurn.Mode mode) {
        var options = prompt.getOptions();
        String selected = options == null || options.getModel() == null ? model : options.getModel();
        int budget = switch (mode) { case FAST -> 2048; case DEEP -> 2560; case MAX -> 3072; };
        if (options != null && options.getMaxTokens() != null) budget = Math.min(budget, options.getMaxTokens());
        var messages = prompt.getInstructions().stream().map(m -> {
            var role = m.getMessageType().name().toLowerCase(Locale.ROOT);
            if (!Set.of("user","system").contains(role)) throw new IllegalArgumentException("Text only");
            String text = m.getText();
            if (role.equals("system") && mode != LiveTurn.Mode.FAST)
                text += "\n先在内部逐项复核问题、来源与证据。最终只给指定结构，不展示思考过程。每个结论尽量摘取所引正文的原词，避免使用未在该条来源出现的英文缩写、序号、数字、示例或技术标识符。对比问题按对象分别陈述并单独引用，保留问题中的技术名称。直接按材料逐项作答，推理简短，不做多轮自我辩论，正文限三句。";
            return Map.of("role", role, "content", text);
        }).toList();
        var body = new HashMap<String,Object>();
        body.put("model", selected);
        body.put("messages", messages);
        body.put("stream", true);
        body.put("stream_options", Map.of("include_usage", true));
        body.put("max_tokens", budget);
        body.put("thinking", Map.of("type", mode == LiveTurn.Mode.FAST ? "disabled" : "enabled"));
        if (mode == LiveTurn.Mode.FAST) {
            body.put("temperature", options == null || options.getTemperature() == null ? 0.1 : options.getTemperature());
        } else {
            body.put("reasoning_effort", mode == LiveTurn.Mode.MAX ? "max" : "high");
        }
        return body;
    }

    /** Keep the time, idle and token limits independent. A long but busy stream still has a deadline. */
    ChatResponse call(Prompt prompt, LiveTurn turn) {
        var effort = turn.nextGeneration();
        try {
            return attempt(prompt, turn, effort);
        } catch (BudgetExceeded limited) {
            turn.check();
            if (effort == LiveTurn.Mode.FAST || turn.available() < 2000) throw limited;
            // A local budget limit is not a provider outage. No second reasoning allowance.
            turn.reduce();
            return attempt(prompt, turn, LiveTurn.Mode.FAST);
        }
    }

    static final class BudgetExceeded extends IllegalStateException {}

    private static final class Reading {
        volatile long last;
        volatile String timeout;
        String result = "TRANSPORT";
        Integer input, output, reasoning;
        boolean sawThinking;

        LiveReceipts.Entry entry(String route, long elapsed) {
            boolean complete = input != null && output != null && (!sawThinking || (reasoning != null && reasoning > 0));
            return new LiveReceipts.Entry(route, result, elapsed, input, output, reasoning, complete);
        }
    }

    private ChatResponse attempt(Prompt prompt, LiveTurn turn, LiveTurn.Mode effort) {
        long start = turn.millis();
        long budget = Math.min(turn.available(), Math.min(Math.max(500, primaryMs),
                effort == LiveTurn.Mode.FAST ? 8500 : 18000));
        if (budget < 500) throw new BudgetExceeded();
        var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofMillis(Math.min(6000, budget)))
                .header("Authorization", "Bearer " + key).header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload(prompt, effort)))).build();
        var reading = new Reading();
        var keyId = turn.beginAttempt(effort.name());
        try {
            var pending = http.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream());
            turn.onAbort(() -> pending.cancel(true));
            var response = pending.join();
            try (var input = response.body()) {
                if (response.statusCode() != 200 || !response.headers().firstValue("Content-Type")
                        .orElse("").startsWith("text/event-stream")) {
                    reading.result = "HTTP_" + response.statusCode();
                    throw new IOException("Chat protocol");
                }
                Runnable abort = () -> {
                    try { input.close(); } catch (IOException ignored) { /* closed */ }
                };
                turn.onAbort(abort);
                reading.last = turn.millis();
                Thread watchdog = Thread.startVirtualThread(() -> {
                    try {
                        while (!Thread.currentThread().isInterrupted()) {
                            long now = turn.millis();
                            if (now - start >= budget || now - reading.last >= Math.max(500, idleMs)) {
                                reading.timeout = now - start >= budget ? "DEADLINE" : "IDLE";
                                abort.run();
                                return;
                            }
                            Thread.sleep(75);
                        }
                    } catch (InterruptedException finished) { /* completed */ }
                });
                try {
                    return parse(new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8)), turn, reading);
                } finally {
                    watchdog.interrupt();
                }
            }
        } catch (IOException | RuntimeException failure) {
            if (turn.stopped()) reading.result = "CANCELLED";
            else if (reading.timeout != null) reading.result = reading.timeout;
            else if (failure.getCause() instanceof HttpTimeoutException) reading.result = "HEADERS_TIMEOUT";
            turn.check();
            if ("LENGTH".equals(reading.result) || "DEADLINE".equals(reading.result)) throw new BudgetExceeded();
            throw new IllegalStateException("Incomplete generation stream");
        } finally {
            turn.detach();
            turn.finishAttempt(keyId, reading.entry(effort.name(), turn.millis() - start));
        }
    }

    // Same parser for byte-level protocol tests without any external HTTP calls.
    ChatResponse read(BufferedReader lines, LiveTurn turn, long start) throws IOException {
        Reading reading = new Reading();
        var id = turn.beginAttempt(turn.mode.name());
        try {
            return parse(lines, turn, reading);
        } finally {
            turn.finishAttempt(id, reading.entry(turn.mode.name(), turn.millis() - start));
        }
    }

    private ChatResponse parse(BufferedReader lines, LiveTurn turn, Reading reading) throws IOException {
        StringBuilder draft = new StringBuilder();
        String modelName = "", finish = "";
        int size = 0;
        boolean done = false;
        reading.result = "PROTOCOL";
        for (String line; (line = lines.readLine()) != null;) {
            turn.check();
            if ((size += line.length()) > 4_000_000) throw new IOException("Response limit");
            if (line.isBlank() || line.startsWith(":")) continue;
            if (!line.startsWith("data:")) throw new IOException("Unexpected provider event");
            String data = line.substring(5).strip();
            if ("[DONE]".equals(data)) { done = true; break; }
            var frame = json.readTree(data);
            if (frame.has("error")) {
                reading.result = "PROVIDER";
                throw new IOException("Provider error");
            }
            if (frame.has("model")) modelName = frame.path("model").asString("");
            var choice = frame.path("choices").path(0);
            var delta = choice.path("delta");
            if (!delta.path("reasoning_content").asString("").isBlank()) {
                if (!finish.isEmpty()) throw new IOException("Late reasoning");
                reading.last = turn.millis();
                reading.sawThinking = true;
                turn.piece(true);
            }
            String content = delta.path("content").asString("");
            if (!content.isEmpty()) {
                if (!finish.isEmpty()) throw new IOException("Late content");
                reading.last = turn.millis();
                turn.piece(false);
                draft.append(content);
            }
            var reason = choice.path("finish_reason");
            if (reason.isString()) {
                if (!finish.isEmpty()) throw new IOException("Duplicate finish");
                finish = reason.asString();
            }
            // A usage-only event can follow finish_reason=length. Drain it even for rejected drafts.
            var usage = frame.path("usage");
            if (usage.isObject()) {
                int in = usage.path("prompt_tokens").asInt(-1);
                int out = usage.path("completion_tokens").asInt(-1);
                int reasoning = usage.path("completion_tokens_details").path("reasoning_tokens").asInt(-1);
                if (in > 0 && out > 0) {
                    reading.input = in;
                    reading.output = out;
                    reading.reasoning = reasoning >= 0 && reasoning <= out ? reasoning : null;
                }
            }
        }
        if ("length".equals(finish)) reading.result = "LENGTH";
        else if (!done) reading.result = "INTERRUPTED";
        else if (reading.input == null || reading.output == null) reading.result = "MISSING_USAGE";
        else if ("stop".equals(finish) && !draft.isEmpty() && !modelName.isBlank()) {
            reading.result = "OK";
            var meta = ChatResponseMetadata.builder().model(modelName)
                    .usage(new DefaultUsage(reading.input, reading.output)).build();
            return new ChatResponse(List.of(new Generation(new AssistantMessage(draft.toString()))), meta);
        }
        throw new IOException("Invalid generation receipt");
    }
}
