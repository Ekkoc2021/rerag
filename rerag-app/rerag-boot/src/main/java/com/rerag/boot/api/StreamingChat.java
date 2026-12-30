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
        int budget = switch (mode) { case FAST -> 2048; case DEEP -> 4096; case MAX -> 8192; };
        if (options != null && options.getMaxTokens() != null) budget = Math.min(budget, options.getMaxTokens());
        var messages = prompt.getInstructions().stream().map(m -> {
            var role = m.getMessageType().name().toLowerCase(Locale.ROOT);
            if (!Set.of("user","system").contains(role)) throw new IllegalArgumentException("Text only");
            String text = m.getText();
            if (role.equals("system") && mode != LiveTurn.Mode.FAST)
                text += "\n先在内部逐项复核问题、来源与证据。最终只给指定结构，不展示思考过程。每个结论尽量摘取所引正文的原词，避免使用未在该条来源出现的英文缩写、序号、数字、示例或技术标识符。对比问题按对象分别陈述并单独引用。";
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

    ChatResponse call(Prompt prompt, LiveTurn turn) {
        long start = turn.millis();
        var effort = turn.nextGeneration();
        var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(25))
                .header("Authorization", "Bearer " + key).header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload(prompt, effort)))).build();
        var pending = http.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream());
        turn.onAbort(() -> pending.cancel(true));
        try {
            var response = pending.join();
            try (var input = response.body()) {
                if (response.statusCode() != 200 || !response.headers().firstValue("Content-Type")
                        .orElse("").startsWith("text/event-stream")) throw new IOException("Chat protocol");
                Runnable abort = () -> {
                    try { input.close(); } catch (IOException ignored) { /* closed */ }
                };
                turn.onAbort(abort);
                // ofInputStream completes at headers. Bound the body separately even if no event arrives.
                Thread watchdog = Thread.startVirtualThread(() -> {
                    try {
                        Thread.sleep(effort == LiveTurn.Mode.FAST ? 25000 : 65000);
                        abort.run();
                    } catch (InterruptedException finished) { /* completed */ }
                });
                try {
                    return read(new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8)), turn, start);
                } finally {
                    watchdog.interrupt();
                }
            }
        } catch (IOException | RuntimeException failure) {
            turn.missingUsage();
            turn.check();
            throw new IllegalStateException("Incomplete generation stream");
        } finally {
            turn.detach();
        }
    }

    ChatResponse read(BufferedReader lines, LiveTurn turn, long start) throws IOException {
        StringBuilder draft = new StringBuilder();
        String modelName = "";
        int in = 0, out = 0, thinking = 0, bytes = 0;
        boolean done = false, stop = false;
        for (String line; (line = lines.readLine()) != null;) {
            turn.check();
            if ((bytes += line.length()) > 4_000_000) throw new IOException("Response limit");
            if (line.isBlank() || line.startsWith(":")) continue;
            if (!line.startsWith("data:")) throw new IOException("Unexpected provider event");
            String data = line.substring(5).strip();
            if ("[DONE]".equals(data)) { done = true; break; }
            var frame = json.readTree(data);
            if (frame.has("error")) throw new IOException("Provider error");
            if (frame.has("model")) modelName = frame.path("model").asString("");
            var choice = frame.path("choices").path(0);
            var delta = choice.path("delta");
            if (!delta.path("reasoning_content").asString("").isBlank()) {
                turn.piece(true);
            }
            String content = delta.path("content").asString("");
            if (!content.isEmpty()) {
                if (stop) throw new IOException("Late content");
                turn.piece(false);
                draft.append(content);
            }
            var finish = choice.path("finish_reason");
            if (finish.isString()) {
                if (!"stop".equals(finish.asString())) throw new IOException("Truncated answer");
                stop = true;
            }
            var usage = frame.path("usage");
            if (usage.isObject()) {
                in = usage.path("prompt_tokens").asInt();
                out = usage.path("completion_tokens").asInt();
                thinking = usage.path("completion_tokens_details").path("reasoning_tokens").asInt(0);
            }
        }
        if (!done || !stop || draft.isEmpty() || modelName.isBlank() || in < 1 || out < 1)
            throw new IOException("Invalid generation receipt");
        turn.receipt(out, thinking, turn.millis() - start);
        var meta = ChatResponseMetadata.builder().model(modelName).usage(new DefaultUsage(in, out)).build();
        return new ChatResponse(List.of(new Generation(new AssistantMessage(draft.toString()))), meta);
    }
}
