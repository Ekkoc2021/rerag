package com.rerag.boot.quality;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("lab")
@RequestMapping("/api/v1/improvement/ranker")
public final class RankController {
    private final RankRegistry registry;
    public record Train(@NotNull UUID dataset) {}
    public record Publish(@NotNull @Min(0) Integer previous, UUID id, @NotNull @Min(0) @Max(10) Integer percent) {}

    public RankController(RankRegistry registry) { this.registry=registry; }

    @GetMapping
    public RankRegistry.Board board(@RequestHeader("X-User-Id") String actor) {
        return registry.board(actor);
    }

    @PostMapping("/train")
    public RankRegistry.Entry train(@RequestHeader("X-User-Id") String actor,@Valid @RequestBody Train body) {
        return registry.train(actor,body.dataset());
    }

    @PostMapping("/rollout")
    public RankRegistry.Release rollout(@RequestHeader("X-User-Id") String actor,@Valid @RequestBody Publish body) {
        return registry.rollout(actor,body.previous(),body.id(),body.percent());
    }
}
