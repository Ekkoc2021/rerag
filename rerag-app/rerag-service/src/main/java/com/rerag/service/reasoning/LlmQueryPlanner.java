package com.rerag.service.reasoning;

import com.rerag.service.reasoning.model.PlanResponse;
import com.rerag.service.reasoning.prompt.PlannerPrompts;
import com.rerag.service.retrieval.Dimensions;
import com.rerag.service.retrieval.EvidenceQuery;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.converter.BeanOutputConverter;

/**
 * LLM-backed {@link QueryPlanner}. The model proposes sub-question wording and an optional product
 * code; the adapter always initializes every dimension from the server scope and copies the
 * applicability time from that scope, so the model cannot widen what evidence is visible. A
 * model-proposed product code is used only as a legacy fallback when the server scope has no
 * {@code product} dimension. Malformed or contract-breaking output (empty plan, duplicate ids,
 * blank statements) raises {@link LlmResponseException} instead of turning into a silent refusal.
 */
public final class LlmQueryPlanner implements QueryPlanner {

    private static final Pattern ID_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final ChatClient chatClient;
    private final BeanOutputConverter<PlanResponse> converter =
            new BeanOutputConverter<>(PlanResponse.class);

    public LlmQueryPlanner(ChatClient chatClient) {
        this.chatClient = Objects.requireNonNull(chatClient, "chatClient");
    }

    @Override
    public List<SubQuestion> plan(String question, RequestScope scope,
                                  List<EvidenceQuery.Request> supplementalCriteria) {
        String userPrompt = PlannerPrompts.user(question, scope, supplementalCriteria);
        PlanResponse response = request(userPrompt, scope.allowsDimension(Dimensions.PRODUCT));
        if (response.subQuestions() == null || response.subQuestions().isEmpty()) {
            throw new LlmResponseException("Query planner returned an empty plan");
        }
        Set<String> ids = new HashSet<>();
        List<SubQuestion> plan = new ArrayList<>(response.subQuestions().size());
        for (PlanResponse.PlannedSubQuestion planned : response.subQuestions()) {
            if (planned == null) {
                throw new LlmResponseException("Query planner returned a null sub-question");
            }
            String id = requireText(planned.id(), "sub-question id");
            if (!ID_PATTERN.matcher(id).matches()) {
                throw new LlmResponseException(
                        "Query planner returned an invalid sub-question id: " + id);
            }
            if (!ids.add(id)) {
                throw new LlmResponseException("Query planner returned duplicate sub-question id: " + id);
            }
            String text = requireText(planned.text(), "sub-question text");
            String searchQuestion = requireText(planned.searchQuestion(),
                    "sub-question searchQuestion");
            Map<String, String> dimensions = criteriaDimensions(scope, planned.productCode());
            plan.add(new SubQuestion(id, text, new EvidenceQuery.Request(searchQuestion,
                    dimensions, scope.asOf(), RetrievalDefaults.DEFAULT_LIMIT)));
        }
        return List.copyOf(plan);
    }

    private PlanResponse request(String userPrompt, boolean allowProduct) {
        String content;
        try {
            content = chatClient.prompt(new Prompt(List.of(
                            new SystemMessage(PlannerPrompts.system(allowProduct)),
                            new UserMessage(userPrompt + "\n\n" + converter.getFormat()))))
                    .call()
                    .content();
        } catch (RuntimeException e) {
            // The call itself failed before any content arrived: this is a transport/gateway
            // problem, not a contract violation, so the orchestration layer must not degrade it.
            throw new ModelInvocationException("Query planner model call failed", e);
        }
        if (content == null || content.isBlank()) {
            throw new LlmResponseException("Query planner returned no content");
        }
        try {
            PlanResponse response = converter.convert(content);
            if (response == null) {
                throw new LlmResponseException("Query planner returned unconvertible content");
            }
            return response;
        } catch (LlmResponseException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new LlmResponseException("Query planner returned malformed JSON", e);
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new LlmResponseException("Query planner returned a blank " + name);
        }
        return value.trim();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static Map<String, String> criteriaDimensions(RequestScope scope,
                                                         String modelProductCode) {
        Map<String, String> dimensions = new LinkedHashMap<>(scope.dimensions());
        if (!dimensions.containsKey(Dimensions.PRODUCT)
                && scope.allowsDimension(Dimensions.PRODUCT)) {
            String productCode = blankToNull(modelProductCode);
            if (productCode != null) {
                dimensions.put(Dimensions.PRODUCT, productCode);
            }
        }
        try {
            return Dimensions.of(dimensions);
        } catch (IllegalArgumentException failure) {
            throw new LlmResponseException(
                    "Query planner returned an invalid productCode: " + failure.getMessage());
        }
    }
}
