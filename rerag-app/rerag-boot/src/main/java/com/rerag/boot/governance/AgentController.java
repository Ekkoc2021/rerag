package com.rerag.boot.governance;

import com.rerag.boot.governance.AgentCatalog.*;
import com.rerag.boot.governance.AgentRegistry.Receipt;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("lab")
@RequestMapping("/api/v1")
public class AgentController {
    private final AgentRegistry registry;

    public AgentController(AgentRegistry registry) {
        this.registry = registry;
    }

    public record Create<T>(@Positive long revision, @NotBlank String id, @NotNull T item) {}
    public record Action(@Positive long revision, @NotBlank String ref) {}

    @GetMapping("/agents")
    public List<AgentRegistry.Published> published() {
        return registry.published();
    }

    @GetMapping("/governance")
    public AgentRegistry.View view() {
        return registry.view();
    }

    @PostMapping("/governance/models")
    public Receipt model(@RequestHeader("X-User-Id") String actor,
                           @Valid @RequestBody Create<Model> body) {
        return registry.model(actor, body.revision(), body.id(), body.item());
    }

    @PostMapping("/governance/prompts")
    public Receipt prompt(@RequestHeader("X-User-Id") String actor,
                           @Valid @RequestBody Create<Template> body) {
        return registry.prompt(actor, body.revision(), body.id(), body.item());
    }

    @PostMapping("/governance/agents")
    public Receipt agent(@RequestHeader("X-User-Id") String actor,
                           @Valid @RequestBody Create<Agent> body) {
        return registry.agent(actor, body.revision(), body.id(), body.item());
    }

    @PostMapping("/governance/probe")
    public Receipt probe(@RequestHeader("X-User-Id") String actor,
                           @Valid @RequestBody Action body) {
        return registry.probe(actor, body.revision(), body.ref());
    }

    @PostMapping("/governance/publish")
    public Receipt publish(@RequestHeader("X-User-Id") String actor,
                           @Valid @RequestBody Action body) {
        return registry.publish(actor, body.revision(), body.ref());
    }

    @PostMapping("/governance/withdraw")
    public Receipt withdraw(@RequestHeader("X-User-Id") String actor,
                           @Valid @RequestBody Action body) {
        return registry.withdraw(actor, body.revision(), body.ref());
    }
}
