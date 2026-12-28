package com.kyntus.gringotts_sync.service;

import com.kyntus.gringotts_sync.domain.SyncState;
import com.kyntus.gringotts_sync.repository.SyncStateRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.*;

/**
 * Garde la base à jour sans intervention humaine.
 * Mois en cours : toutes les 15 min. Mois précédents récents : toutes les heures.
 * Anciennes périodes déjà connues : une fois par jour, une par une, quand rien de récent n'attend.
 */
@Slf4j
@Service
public class AutoSyncService {

    private static final ZoneId ZONE = ZoneId.of("Europe/Paris");
    private static final String DISABLED_KEY = "auto_sync_disabled";
    private static final String OFFSET_PREFIX = "offset_";

    private final SyncOrchestrator orchestrator;
    private final SyncStateRepository syncStateRepository;
    private final int recentPeriods;
    private final Duration currentEvery;
    private final Duration recentEvery;
    private final Duration oldEvery;

    @Value("${kyntus.auto-sync.enabled:true}")
    private boolean schedulerEnabled = true;

    private volatile Instant snoozedUntil = Instant.EPOCH;

    public AutoSyncService(SyncOrchestrator orchestrator,
                           SyncStateRepository syncStateRepository,
                           @Value("${kyntus.auto-sync.recent-periods:3}") int recentPeriods,
                           @Value("${kyntus.auto-sync.current-minutes:15}") int currentMinutes,
                           @Value("${kyntus.auto-sync.recent-minutes:60}") int recentMinutes,
                           @Value("${kyntus.auto-sync.old-hours:24}") int oldHours) {
        this.orchestrator = orchestrator;
        this.syncStateRepository = syncStateRepository;
        this.recentPeriods = recentPeriods;
        this.currentEvery = Duration.ofMinutes(currentMinutes);
        this.recentEvery = Duration.ofMinutes(recentMinutes);
        this.oldEvery = Duration.ofHours(oldHours);
    }

    @Scheduled(initialDelay = 30_000, fixedDelay = 30_000)
    public void scheduledTick() {
        if (!schedulerEnabled) return;
        try {
            tick(Instant.now());
        } catch (Exception e) {
            log.error("Erreur dans la synchronisation automatique", e);
        }
    }

    void tick(Instant now) {
        if (!isEnabled() || now.isBefore(snoozedUntil)) return;

        if (!orchestrator.isHealing() && orchestrator.hasDetailsToFetch()) {
            orchestrator.startHealer("AUTO");
        }

        List<String> due = dueRecentPeriods(now);
        if (orchestrator.isRunning()) {
            if (!due.isEmpty()) orchestrator.prioritize(due);
            return;
        }
        if (due.isEmpty()) {
            due = nextOldPeriod(now).map(List::of).orElse(List.of());
        }
        if (!due.isEmpty()) orchestrator.startAutoSync(due);
    }

    /** Du plus récent au plus ancien, ex: 2027_M01, 2026_M12, 2026_M11. */
    List<String> recentPeriods(Instant now) {
        YearMonth current = YearMonth.from(now.atZone(ZONE));
        List<String> periods = new ArrayList<>();
        for (int i = 0; i < recentPeriods; i++) {
            YearMonth month = current.minusMonths(i);
            periods.add(String.format("%d_M%02d", month.getYear(), month.getMonthValue()));
        }
        return periods;
    }

    private List<String> dueRecentPeriods(Instant now) {
        List<String> recent = recentPeriods(now);
        List<String> due = new ArrayList<>();
        for (int i = 0; i < recent.size(); i++) {
            Duration every = i == 0 ? currentEvery : recentEvery;
            if (!lastSync(recent.get(i)).plus(every).isAfter(now)) due.add(recent.get(i));
        }
        return due;
    }

    private Optional<String> nextOldPeriod(Instant now) {
        Set<String> recent = new HashSet<>(recentPeriods(now));
        return syncStateRepository.findAll().stream()
                .map(SyncState::getStateKey)
                .filter(key -> key.startsWith(OFFSET_PREFIX))
                .map(key -> key.substring(OFFSET_PREFIX.length()))
                .filter(period -> !recent.contains(period))
                .filter(period -> !lastSync(period).plus(oldEvery).isAfter(now))
                .min(Comparator.comparing(this::lastSync).thenComparing(Comparator.reverseOrder()));
    }

    private Instant lastSync(String period) {
        String value = syncStateRepository.findById(SyncOrchestrator.LAST_SYNC_PREFIX + period)
                .map(SyncState::getStateValueStr).orElse(null);
        if (value == null) return Instant.EPOCH;
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException e) {
            return Instant.EPOCH;
        }
    }

    public boolean isEnabled() {
        return syncStateRepository.findById(DISABLED_KEY).map(SyncState::getStateValue).orElse(0) == 0;
    }

    public void setEnabled(boolean enabled) {
        syncStateRepository.save(new SyncState(DISABLED_KEY, enabled ? 0 : 1, null));
        snoozedUntil = Instant.EPOCH;
        log.info("Synchronisation automatique {}", enabled ? "activée" : "désactivée");
    }

    /** Un arrêt manuel est respecté pendant un cycle, puis l'automatique reprend. */
    public void snooze() {
        snooze(Instant.now());
    }

    void snooze(Instant now) {
        snoozedUntil = now.plus(currentEvery);
    }

    /** Fraîcheur des périodes récentes pour le dashboard. */
    public List<Map<String, Object>> getFreshness() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (String period : recentPeriods(Instant.now())) {
            Instant last = lastSync(period);
            Map<String, Object> row = new HashMap<>();
            row.put("period", period);
            row.put("last_sync", last.equals(Instant.EPOCH) ? null : last.toString());
            result.add(row);
        }
        return result;
    }
}
