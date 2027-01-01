package com.rerag.boot.api;

import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import java.util.Optional;

@RestController
@Profile("lab")
@RequestMapping("/api/v1/governance/resources")
final class ResourcesApi {
    private final Optional<ResourceCatalog> catalog;

    private final Optional<ResourceRouter> router;
    ResourcesApi(Optional<ResourceCatalog> catalog, Optional<ResourceRouter> router) {
        this.catalog = catalog;
        this.router = router;
    }

    @org.springframework.beans.factory.annotation.Value("${rerag.live.node:local}")
    private String node;

    record View(String node, java.util.Map<String,ModelWindow.Report> reports, JvmSample jvm, long revision, java.util.List<ResourceCatalog.Resource> resources,
                java.util.Map<String,String> health, java.util.Map<String,ResourceRouter.Load> loads) {}

    @GetMapping
    View list() {
        var snapshot = catalog.map(ResourceCatalog::snapshot)
                .orElseGet(() -> new ResourceCatalog.Snapshot(-1, java.util.List.of()));
        var states = new java.util.HashMap<String,String>();
        router.ifPresent(pool -> {
            var paused = pool.health.paused();
            snapshot.resources().forEach(r -> states.put(r.id(),pool.health.state(r,paused)));
        });
        return new View(node,router.map(pool -> pool.window.reports()).orElse(java.util.Map.of()),JvmSample.now(),snapshot.revision(),snapshot.resources(),states,
                router.map(ResourceRouter::loads).orElse(java.util.Map.of()));
    }

    record ProbeRequest(String id) {}

    @PostMapping("/probe")
    View probe(@RequestBody ProbeRequest request) {
        var pool = router.orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.CONFLICT));
        try {
            pool.probe(request.id());
        } catch (org.springframework.web.server.ResponseStatusException denied) {
            throw denied;
        } catch (RuntimeException failed) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_GATEWAY);
        }
        return list();
    }

    @PostMapping
    View update(@RequestHeader("X-User-Id") String actor,
                                    @RequestBody ResourceCatalog.Change change) {
        catalog.orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.CONFLICT)).save(change, actor);
        return list();
    }
}
