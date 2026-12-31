package com.rerag.boot.api;

import com.rerag.service.reasoning.prompt.AnswerPrompts;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Separate provider, key and bulkheads. No forwarding of vendor options, tools or caller URLs. */
@Component
@Profile("lab")
public final class SecondaryChat {
    private static final URI ENDPOINT = URI.create(
            "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions");
    private static final Object RECEIPT = new Object();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final Semaphore judge = new Semaphore(2);
    private final Semaphore backup = new Semaphore(4);
    private final ObjectMapper json;
    private final String key;
    private final String model;
    private final boolean failover;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ModelAdmission admission;

    public SecondaryChat(ObjectMapper json, @Value("${rerag.secondary.api-key:}") String key,
                         @Value("${rerag.secondary.model:qwen-plus}") String model,
                         @Value("${rerag.secondary.failover:false}") boolean failover) {
        this.json = json;
        this.key = key;
        this.model = model;
        this.failover = failover;
        if (failover && !available()) throw new IllegalArgumentException("Missing secondary configuration");
    }

    public boolean available() { return !key.isBlank() && !model.isBlank(); }
    public boolean enabled() { return failover; }
    public String model() { return model; }
    public record Reply(String text, int input, int output, String id) {
        public Reply(String text, int input, int output) { this(text, input, output, ""); }
    }

    public Reply grade(String system, String data) {
        var messages = List.of(Map.of("role","system","content",system), Map.of("role","user","content",data));
        if (admission == null) return send(messages, 160, true, 15000);
        int output = admission.cap(160);
        long tokens = ModelAdmission.text(system) + ModelAdmission.text(data) + output;
        try (var slot = admission.reserve(ModelAdmission.Provider.SECONDARY, ModelAdmission.Lane.BACKGROUND, tokens)) {
            var reply = send(messages, output, true, 15000);
            slot.receipt(reply.input(), reply.output());
            return reply;
        }
    }

    static boolean trusted(ChatResponse response) {
        return response.getMetadata().get("rerag.receipt") == RECEIPT;
    }

    ChatResponse answer(Prompt prompt) {
        return answer(prompt, 15000);
    }

    ChatResponse answer(Prompt prompt, long timeoutMs) {
        if (!enabled()) throw new IllegalStateException("Secondary disabled");
        var messages = prompt.getInstructions().stream().map(m -> {
            var role = m.getMessageType().name().toLowerCase(Locale.ROOT);
            if (!Set.of("user","system").contains(role)) throw new IllegalArgumentException("Text only");
            String text = m.getText();
            if ("system".equals(role) && text.contains(AnswerPrompts.system())) {
                text += """

                        严格执行双重引用。每个结论的正文在句号前必须含方括号标记，数组也要给出相同来源。
                        仅演示 JSON 结构，示例的事实和编号均不可沿用：
                        {"answer":"原文中的简短事实 [e1]。","evidenceIds":["e1"],"refused":false,"reason":""}
                        作答时把事实、编号全部替换为输入中的真实内容，单位保持原文。不要引言、列表或总结。
                        证据不足仍按原规则拒答。
                        """;
            }
            return Map.of("role",role,"content",text);
        }).toList();
        Integer limit = prompt.getOptions() == null ? null : prompt.getOptions().getMaxTokens();
        var reply = send(messages, limit == null ? 2048 : Math.min(limit,2048), false, timeoutMs);
        var meta = ChatResponseMetadata.builder().id(reply.id()).model(model).keyValue("rerag.receipt", RECEIPT)
                .usage(new DefaultUsage(reply.input(),reply.output())).build();
        return new ChatResponse(List.of(new Generation(new AssistantMessage(reply.text()))), meta);
    }

    private Reply send(List<Map<String,String>> messages, int limit, boolean scoring, long timeoutMs) {
        var permits = scoring ? judge : backup;
        if (!available() || !permits.tryAcquire()) throw new IllegalStateException("Secondary unavailable");
        try {
            var body = new java.util.HashMap<String,Object>();
            body.put("model",model);
            body.put("messages",messages);
            body.put("temperature",0);
            body.put("max_tokens",limit);
            body.put("enable_thinking",false);
            if (scoring) body.put("response_format", Map.of("type","json_object"));
            var request = HttpRequest.newBuilder(ENDPOINT).timeout(Duration.ofMillis(timeoutMs))
                    .header("Content-Type","application/json").header("Authorization","Bearer " + key)
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
            var response = http.send(request,HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) throw new IllegalStateException("Secondary HTTP " + response.statusCode());
            var root = json.readTree(response.body());
            var choice = root.path("choices").path(0);
            var text = choice.path("message").path("content");
            int input = root.path("usage").path("prompt_tokens").asInt(-1);
            int output = root.path("usage").path("completion_tokens").asInt(-1);
            if (!model.equals(root.path("model").asString("")) || !text.isString() || text.asString().isBlank()
                    || !"stop".equals(choice.path("finish_reason").asString("")) || input < 1 || output < 1) {
                throw new IllegalStateException("Invalid secondary receipt");
            }
            return new Reply(text.asString(),input,output,root.path("id").asString(""));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Secondary interrupted");
        } catch (java.io.IOException unavailable) {
            throw new IllegalStateException("Secondary transport failed");
        } finally {
            permits.release();
        }
    }
}
