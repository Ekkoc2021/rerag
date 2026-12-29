package com.rerag.boot.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class OperationsStatusTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final QualityPulse pulse = mock(QualityPulse.class);

    private OperationsStatus status(Optional<MilvusStore> vectors) {
        when(db.queryForObject(anyString(), eq(Boolean.class))).thenReturn(false);
        when(pulse.sample()).thenReturn(new QualityPulse.Window(
                Instant.EPOCH, 0, 0, 0, 0, 0, 0, 0, 0, 0));
        return new OperationsStatus(db, mock(SharedAnswerCache.class), pulse, vectors,
                "test", BigDecimal.ZERO, BigDecimal.ZERO);
    }

    @Test
    void continuesSamplingOnAFreshDatabaseWithoutMilvus() {
        var monitor = status(Optional.empty());
        monitor.scan();
        assertThat(monitor.status().get("vectors")).isEqualTo(List.of());
        verify(pulse).sample();
        verify(db).update(startsWith("update operation_alert"), eq("VECTOR_BEHIND"));
    }

    @Test
    void reportsActiveReleaseAndRaisesLagWhenMilvusIsEnabled() {
        var projection = mock(MilvusStore.class);
        var rows = List.of(Map.<String, Object>of("epoch", 42L, "total", 71));
        when(projection.activeReleases()).thenReturn(rows);
        when(projection.behind()).thenReturn(true);
        var monitor = status(Optional.of(projection));
        monitor.scan();
        verify(db).update(contains("insert into operation_alert"), eq("VECTOR_BEHIND"));
        verify(pulse).sample();
        assertThat(monitor.status().get("vectors")).isEqualTo(rows);
    }
}
