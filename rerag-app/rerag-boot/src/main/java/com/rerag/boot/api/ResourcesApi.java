package com.rerag.boot.api;

import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import java.util.Optional;

@RestController
@Profile("lab")
@RequestMapping("/api/v1/governance/resources")
final class ResourcesApi {
    private final Optional<ResourceCatalog> catalog;

    ResourcesApi(Optional<ResourceCatalog> catalog) { this.catalog = catalog; }

    @GetMapping
    ResourceCatalog.Snapshot list() {
        return catalog.map(ResourceCatalog::snapshot)
                .orElseGet(() -> new ResourceCatalog.Snapshot(-1, java.util.List.of()));
    }

    @PostMapping
    ResourceCatalog.Snapshot update(@RequestHeader("X-User-Id") String actor,
                                    @RequestBody ResourceCatalog.Change change) {
        catalog.orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.CONFLICT)).save(change, actor);
        return list();
    }
}
