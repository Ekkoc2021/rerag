package com.rerag.boot.governance;

import com.rerag.service.reasoning.ExperimentPolicy.Expansion;
import com.rerag.service.reasoning.ExperimentPolicy.Strategy;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Immutable configuration. Editing creates another version. Only the published pointer can move. */
public record AgentCatalog(Map<String, Model> models, Map<String, Template> prompts,
                           Map<String, Agent> agents, Map<String, Check> checks, Map<String, String> active) {
    private static final int MAX_VERSIONS = 500;
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9_-]{0,39}");

    public AgentCatalog {
        models = Map.copyOf(models);
        prompts = Map.copyOf(prompts);
        agents = Map.copyOf(agents);
        checks = Map.copyOf(checks);
        active = Map.copyOf(active);
    }

    static AgentCatalog empty() {
        return new AgentCatalog(Map.of(), Map.of(), Map.of(), Map.of(), Map.of());
    }

    public enum Backend {
        ELASTICSEARCH, MILVUS, GRAPH_LOCAL, GRAPH_GLOBAL;

        public boolean graph() { return this == GRAPH_LOCAL || this == GRAPH_GLOBAL; }
        public boolean supports(Strategy strategy) { return !graph() || strategy != Strategy.NAIVE; }
    }

    public record Model(String name, String model, Double temperature, Integer maxTokens) {
        public ChatOptions options() {
            return ChatOptions.builder().model(model).temperature(temperature).maxTokens(maxTokens).build();
        }
    }

    public record Template(String name, String text) {
        public String render(Agent agent) {
            return text.replace("{{agent}}", agent.name()).replace("{{audience}}", agent.audience());
        }
    }

    public record Agent(String name, String audience, String modelRef, String promptRef,
                        Strategy strategy, Expansion expansion, Backend backend) {}

    public record Check(boolean ok, String reportedModel, long elapsedMs, Instant checkedAt) {}
    public record Binding(String ref, Agent agent, Model model, String instruction) {}
    record Change(AgentCatalog next, String target) {}

    private static void require(boolean valid, HttpStatus status) {
        if (!valid) throw new ResponseStatusException(status);
    }

    private static boolean label(String value) {
        return value != null && !value.isBlank() && value.length() <= 60
                && value.codePoints().noneMatch(c -> c == '{' || c == '}' || Character.isISOControl(c));
    }

    private String nextRef(String id, Map<String, ?> versions) {
        require(id != null && ID.matcher(id).matches(), HttpStatus.BAD_REQUEST);
        require(agents.size() + prompts.size() + models.size() < MAX_VERSIONS, HttpStatus.CONFLICT);
        long version = versions.keySet().stream().filter(key -> key.startsWith(id + "@")).count() + 1;
        return id + "@" + version;
    }

    private static <T> Map<String, T> with(Map<String, T> entries, String key, T item) {
        var copy = new HashMap<>(entries);
        copy.put(key, item);
        return copy;
    }

    Change addModel(String id, Model item, Set<String> allowed) {
        require(item != null && label(item.name) && item.model != null && allowed.contains(item.model)
                && item.temperature != null && item.temperature >= 0 && item.temperature <= 1
                && item.maxTokens != null && item.maxTokens >= 512 && item.maxTokens <= 8192, HttpStatus.BAD_REQUEST);
        String ref = nextRef(id, models);
        return new Change(new AgentCatalog(with(models, ref, item), prompts, agents, checks, active), ref);
    }

    Change addPrompt(String id, Template item) {
        require(item != null && label(item.name) && item.text != null && !item.text.isBlank()
                && item.text.length() <= 1500 && item.text.indexOf(0) < 0, HttpStatus.BAD_REQUEST);
        String plain = item.text.replace("{{agent}}", "").replace("{{audience}}", "");
        require(!plain.contains("{") && !plain.contains("}"), HttpStatus.BAD_REQUEST);
        String ref = nextRef(id, prompts);
        return new Change(new AgentCatalog(models, with(prompts, ref, item), agents, checks, active), ref);
    }

    Change addAgent(String id, Agent item) {
        require(item != null && label(item.name) && label(item.audience)
                && item.modelRef != null && models.containsKey(item.modelRef)
                && item.promptRef != null && prompts.containsKey(item.promptRef)
                && item.strategy != null && item.expansion != null && item.backend != null
                && item.backend.supports(item.strategy), HttpStatus.BAD_REQUEST);
        String ref = nextRef(id, agents);
        return new Change(new AgentCatalog(models, prompts, with(agents, ref, item), checks, active), ref);
    }

    Model allowedModel(String ref, Set<String> allowed) {
        Model profile = ref == null ? null : models.get(ref);
        require(profile != null, HttpStatus.NOT_FOUND);
        require(allowed.contains(profile.model), HttpStatus.CONFLICT);
        return profile;
    }

    Change checked(String ref, Check check) {
        require(models.containsKey(ref), HttpStatus.NOT_FOUND);
        return new Change(new AgentCatalog(models, prompts, agents, with(checks, ref, check), active), ref);
    }

    private static String key(String ref) {
        return ref.substring(0, ref.indexOf('@'));
    }

    Change publish(String ref, Set<String> allowed) {
        Agent agent = ref == null ? null : agents.get(ref);
        require(agent != null, HttpStatus.NOT_FOUND);
        allowedModel(agent.modelRef, allowed);
        Check check = checks.get(agent.modelRef);
        require(check != null && check.ok && !ref.equals(active.get(key(ref))), HttpStatus.CONFLICT);
        return new Change(new AgentCatalog(models, prompts, agents, checks, with(active, key(ref), ref)), ref);
    }

    Change withdraw(String ref) {
        require(ref != null && active.containsValue(ref), HttpStatus.CONFLICT);
        var remaining = new HashMap<>(active);
        remaining.remove(key(ref));
        return new Change(new AgentCatalog(models, prompts, agents, checks, remaining), ref);
    }

    /** Resolve only an exact published version. A stale browser must explicitly refresh. */
    Binding resolve(String ref, Set<String> allowed) {
        require(ref != null && active.containsValue(ref), HttpStatus.NOT_FOUND);
        return binding(ref, allowed);
    }

    Binding preview(String ref, Set<String> allowed) {
        Agent agent = ref == null ? null : agents.get(ref);
        require(agent != null, HttpStatus.NOT_FOUND);
        Check check = checks.get(agent.modelRef);
        require(check != null && check.ok, HttpStatus.CONFLICT);
        return binding(ref, allowed);
    }

    private Binding binding(String ref, Set<String> allowed) {
        Agent agent = agents.get(ref);
        return new Binding(ref, agent, allowedModel(agent.modelRef, allowed), prompts.get(agent.promptRef).render(agent));
    }
}
