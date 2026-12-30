package com.rerag.service.reasoning;

import com.rerag.service.reasoning.model.PlanResponse;
import com.rerag.service.reasoning.prompt.PlannerPrompts;
import com.rerag.service.retrieval.EvidenceQuery;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.converter.BeanOutputConverter;

/**
 * LLM-backed {@link QueryPlanner}. The model proposes only sub-question wording; the adapter
 * always initializes every dimension from the server scope and copies the applicability time from
 * that scope, so the model cannot widen what evidence is visible. Malformed or contract-breaking
 * output (empty plan, duplicate ids, blank statements) raises {@link LlmResponseException} instead
 * of turning into a silent refusal.
 */
public final class LlmQueryPlanner implements QueryPlanner {

    private static final Pattern ID_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final ChatClient chatClient;
    private final String outline;
    private final String acceptance;
    private final CourseRouter router;
    private static final Pattern SPECIFIC_SOURCE = Pattern.compile(
            "(?i)\\bch[0-9]+|第[一二三四五六七八九十0-9]+[章节篇]|设计方案|架构设计");
    private static final Pattern IMPLEMENTATION = Pattern.compile("(?i)Java|示例|实战|代码|实践|样例");
    private final Set<String> documents;
    private final BeanOutputConverter<PlanResponse> converter =
            new BeanOutputConverter<>(PlanResponse.class);

    public LlmQueryPlanner(ChatClient chatClient) {
        this(chatClient, "");
    }

    public LlmQueryPlanner(ChatClient chatClient, String outline) {
        this.chatClient = Objects.requireNonNull(chatClient, "chatClient");
        this.outline = outline.strip();
        Set<String> ids = new HashSet<>();
        String authority = null;
        for (String entry : this.outline.lines().toList()) {
            String id = entry.split(" ", 2)[0];
            if (!id.matches("[A-Za-z0-9_.-]{1,128}") || !ids.add(id)) {
                throw new IllegalArgumentException("Invalid course outline entry");
            }
            if (entry.startsWith(id + " [acceptance] ")) {
                if (authority != null) {
                    throw new IllegalArgumentException("Ambiguous acceptance source");
                }
                authority = id;
            }
        }
        this.acceptance = authority;
        this.documents = Set.copyOf(ids);
        this.router = new CourseRouter(this.outline);
    }

    @Override
    public List<SubQuestion> plan(String question, RequestScope scope,
                                  List<EvidenceQuery.Request> supplementalCriteria) {
        if (supplementalCriteria.isEmpty()) {
            var compound = CompoundPlan.split(question, scope, RetrievalDefaults.DEFAULT_LIMIT);
            if (!compound.isEmpty()) return compound;
        }
        boolean routed = !documents.isEmpty() && scope.courseOnly();
        if (routed && supplementalCriteria.isEmpty()) {
            var direct = router.direct(question, scope);
            if (direct.isPresent()) return List.of(direct.get());
        }
        String userPrompt = PlannerPrompts.user(question, scope, supplementalCriteria);
        PlanResponse response = request(userPrompt, routed);
        if (response.subQuestions() == null || response.subQuestions().isEmpty()) {
            throw new LlmResponseException("Query planner returned an empty plan");
        }
        if (response.subQuestions().size() > 5) {
            throw new LlmResponseException("Too many sub-questions");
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
            String document = routed && planned.documentId() != null
                    && documents.contains(planned.documentId()) ? planned.documentId() : null;
            if (document != null && acceptance != null && !SPECIFIC_SOURCE.matcher(question).find()
                    && requiresAcceptance(question)
                    && !IMPLEMENTATION.matcher(text + " " + searchQuestion).find()
                    && (response.subQuestions().size() == 1 || requiresAcceptance(text + " " + searchQuestion)
                        || text.contains("要求") || text.contains("目标"))) {
                document = acceptance;
            }
            // For a single targeted intent preserve the wording on the first pass.
            // Reformulations are still used for decompositions and gap recovery.
            if (document != null && supplementalCriteria.isEmpty() && response.subQuestions().size() == 1) {
                text = question;
                searchQuestion = question;
            }
            // Rank design decisions above generic component overviews for comparisons.
            if (routed && document != null && supplementalCriteria.isEmpty() && response.subQuestions().size() > 1
                    && (text + searchQuestion).matches("(?s).*(设计|架构).*")
                    && !IMPLEMENTATION.matcher(text).find() && searchQuestion.length() < 480) {
                searchQuestion += " 设计决策 方案";
            }
            // Cross-source plans often need the explanatory text next to the example or code.
            int limit = document == null ? RetrievalDefaults.DEFAULT_LIMIT
                    : response.subQuestions().size() > 1 ? 12 : 8;
            plan.add(new SubQuestion(id, text, new EvidenceQuery.Request(searchQuestion,
                    scope.dimensions(), scope.asOf(), limit), document));
        }
        return List.copyOf(plan);
    }

    private static boolean requiresAcceptance(String question) {
        return question.contains("验收") || (question.contains("课程")
                && (question.contains("要求") || question.contains("指标") || question.contains("目标")));
    }

    private PlanResponse request(String userPrompt, boolean routed) {
        String content;
        try {
            content = chatClient.prompt(new Prompt(List.of(
                            new SystemMessage(routed ? PlannerPrompts.course(outline) : PlannerPrompts.system()),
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
}
