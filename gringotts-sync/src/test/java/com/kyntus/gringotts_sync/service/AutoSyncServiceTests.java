package com.kyntus.gringotts_sync.service;

import com.kyntus.gringotts_sync.domain.SyncState;
import com.kyntus.gringotts_sync.repository.SyncStateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class AutoSyncServiceTests {

    private static final Instant NOW = Instant.parse("2027-01-10T10:00:00Z");

    private final SyncOrchestrator orchestrator = mock(SyncOrchestrator.class);
    private final SyncStateRepository states = mock(SyncStateRepository.class);
    private final List<SyncState> db = new ArrayList<>();
    private AutoSyncService service;

    @BeforeEach
    void setUp() {
        when(states.findAll()).thenReturn(db);
        when(states.findById(anyString())).thenAnswer(call -> db.stream()
                .filter(s -> s.getStateKey().equals(call.getArgument(0))).findFirst());
        service = new AutoSyncService(orchestrator, states, 3, 15, 60, 24);
    }

    private void synced(String period, Duration ago) {
        db.add(new SyncState("offset_" + period, 100, null));
        db.add(new SyncState("last_sync_" + period, null, NOW.minus(ago).toString()));
    }

    @Test
    void recentPeriodsCrossTheYearBoundary() {
        assertEquals(List.of("2027_M01", "2026_M12", "2026_M11"), service.recentPeriods(NOW));
    }

    @Test
    void neverSyncedRecentPeriodsStartNewestFirst() {
        service.tick(NOW);
        verify(orchestrator).startAutoSync(List.of("2027_M01", "2026_M12", "2026_M11"));
    }

    @Test
    void currentPeriodIsRefreshedMoreOftenThanPreviousOnes() {
        synced("2027_M01", Duration.ofMinutes(20));
        synced("2026_M12", Duration.ofMinutes(20));
        synced("2026_M11", Duration.ofMinutes(20));
        service.tick(NOW);
        verify(orchestrator).startAutoSync(List.of("2027_M01"));
    }

    @Test
    void oldKnownPeriodsAreRefreshedOneByOneOldestFirst() {
        synced("2027_M01", Duration.ofMinutes(1));
        synced("2026_M12", Duration.ofMinutes(1));
        synced("2026_M11", Duration.ofMinutes(1));
        synced("2026_M03", Duration.ofHours(30));
        synced("2026_M02", Duration.ofHours(50));
        synced("2026_M01", Duration.ofHours(2));
        service.tick(NOW);
        verify(orchestrator).startAutoSync(List.of("2026_M02"));
    }

    @Test
    void nothingDueSendsNothing() {
        synced("2027_M01", Duration.ofMinutes(1));
        synced("2026_M12", Duration.ofMinutes(1));
        synced("2026_M11", Duration.ofMinutes(1));
        service.tick(NOW);
        verify(orchestrator, never()).startAutoSync(any());
    }

    @Test
    void runningScanIsPreemptedInsteadOfBlockingRecentPeriods() {
        when(orchestrator.isRunning()).thenReturn(true);
        service.tick(NOW);
        verify(orchestrator).prioritize(List.of("2027_M01", "2026_M12", "2026_M11"));
        verify(orchestrator, never()).startAutoSync(any());
    }

    @Test
    void healerStartsOnlyWhenThereIsWork() {
        when(orchestrator.hasDetailsToFetch()).thenReturn(true);
        service.tick(NOW);
        verify(orchestrator).startHealer("AUTO");
    }

    @Test
    void disabledOrSnoozedDoesNothing() {
        db.add(new SyncState("auto_sync_disabled", 1, null));
        service.tick(NOW);
        db.clear();
        service.snooze(NOW);
        service.tick(NOW.plus(Duration.ofMinutes(5)));
        verify(orchestrator, never()).startAutoSync(any());
        service.tick(NOW.plus(Duration.ofMinutes(16)));
        verify(orchestrator).startAutoSync(any());
    }
}
