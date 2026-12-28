package com.rerag.boot.api;

import static org.mockito.Mockito.*;

import com.rerag.boot.iam.DirectoryPolicy;
import com.rerag.boot.iam.Permission;
import com.rerag.boot.iam.TenantDirectory;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class IngestionQueueTest {
    @Test void workerChecksPublicationRightsAgainAfterClaimingAJob() {
        var db = mock(JdbcTemplate.class);
        var catalog = mock(DocumentCatalogService.class);
        var directory = mock(TenantDirectory.class);
        var queue = new IngestionQueue(db, catalog, null, directory, null);
        var id = UUID.randomUUID();
        var access = new DirectoryPolicy.Access(true, Set.of(), Set.of(Permission.READ),
                Set.of("course"), Set.of(), Instant.EPOCH);
        when(directory.current("lee")).thenReturn(
                new TenantDirectory.Session("primary", 2, "lee", false, false, access));
        when(db.queryForList(contains("skip locked"), any(UUID.class)))
                .thenReturn(List.of(Map.of("id", id, "actor", "lee", "space", "course")));
        queue.poll();
        verify(db).update(contains("ACCESS_REVOKED"), eq(id), any(UUID.class));
        verifyNoInteractions(catalog);
    }
}
