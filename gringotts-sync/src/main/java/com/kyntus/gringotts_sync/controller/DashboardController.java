package com.kyntus.gringotts_sync.controller;

import com.kyntus.gringotts_sync.domain.Intervention;
import com.kyntus.gringotts_sync.domain.SyncState;
import com.kyntus.gringotts_sync.repository.InterventionRepository;
import com.kyntus.gringotts_sync.repository.SyncStateRepository;
import com.kyntus.gringotts_sync.service.AutoSyncService;
import com.kyntus.gringotts_sync.service.SyncOrchestrator;
import com.kyntus.gringotts_sync.service.ExportExcelService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/dashboard")
@RequiredArgsConstructor
public class DashboardController {

    private final InterventionRepository interventionRepository;
    private final SyncStateRepository syncStateRepository;
    private final SyncOrchestrator syncOrchestrator;
    private final ExportExcelService exportExcelService;
    private final AutoSyncService autoSyncService;

    @GetMapping("/stats")
    public ResponseEntity<Map<String, Object>> getStats() {
        Map<String, Object> stats = new HashMap<>();
        stats.put("total_interventions_local", interventionRepository.count());

        String currentPeriod = syncOrchestrator.getCurrentPeriod();
        if (currentPeriod != null) {
            stats.put("period_offset", syncStateRepository.findById("offset_" + currentPeriod).map(SyncState::getStateValue).orElse(0));
            stats.put("period_total", syncStateRepository.findById("total_" + currentPeriod).map(SyncState::getStateValue).orElse(0));
        } else {
            stats.put("period_offset", 0);
            stats.put("period_total", 0);
        }

        stats.put("period_processed_total", syncOrchestrator.getTotalPeriodProcessed());
        stats.put("current_period", currentPeriod);

        stats.put("is_running", syncOrchestrator.isRunning());
        stats.put("eta", syncOrchestrator.getCurrentEta());
        stats.put("is_healing", syncOrchestrator.isHealing());
        stats.put("healer_mode", syncOrchestrator.getHealerMode());
        stats.put("heal_total", syncOrchestrator.getHealTotal());
        stats.put("heal_current", syncOrchestrator.getHealCurrent());
        stats.put("time_machine_status", syncOrchestrator.getTimeMachineStatus());
        stats.put("healer_status", syncOrchestrator.getHealerStatus());
        stats.put("alerts", syncOrchestrator.getRecentAlerts());
        stats.put("healer_processed_total", syncOrchestrator.getTotalHealerProcessed());

        stats.put("auto_sync_enabled", autoSyncService.isEnabled());
        stats.put("auto_sync_periods", autoSyncService.getFreshness());

        return ResponseEntity.ok(stats);
    }

    @GetMapping("/period-info")
    public ResponseEntity<Map<String, Object>> getPeriodInfo(@RequestParam String period) {
        int offset = syncStateRepository.findById("offset_" + period).map(SyncState::getStateValue).orElse(0);
        int total = syncStateRepository.findById("total_" + period).map(SyncState::getStateValue).orElse(0);
        return ResponseEntity.ok(Map.of(
                "period", period,
                "offset", offset,
                "total", total
        ));
    }

    @GetMapping("/interventions")
    public ResponseEntity<Page<Intervention>> getInterventions(
            @RequestParam(required = false) String search,
            @RequestParam(required = false, defaultValue = "ALL") String source,
            @RequestParam(required = false) String period,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {

        String cleanPeriod = "";
        String dbPeriod = "";
        if (period != null && !period.trim().isEmpty()) {
            cleanPeriod = period.replace("_", "-");
            dbPeriod = period.replace("-", "_");
        }

        String cleanSearch = "";
        if (search != null && !search.trim().isEmpty()) {
            cleanSearch = search.trim();
        }

        Page<Intervention> result = interventionRepository.findFilteredInterventions(
                cleanSearch, source, cleanPeriod, dbPeriod, PageRequest.of(page, size)
        );
        return ResponseEntity.ok(result);
    }

    @GetMapping("/export")
    public ResponseEntity<byte[]> exportExcel(
            @RequestParam(required = false, defaultValue = "ALL") String source,
            @RequestParam(required = false) String period,
            @RequestParam(required = false, defaultValue = "ALL") String type) {

        try {
            byte[] excelData = exportExcelService.generateExcelExport(source, period, type);
            String filename = "Export_Gringotts_" + (type.equals("ALL") ? "Global" : type) +
                    "_" + (source.equals("ALL") ? "ToutesSources" : source) +
                    ((period == null || period.isEmpty()) ? "" : "_" + period) + ".xlsx";

            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                    .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .body(excelData);
        } catch (Throwable t) {
            System.err.println("❌ ERREUR CRITIQUE DANS LE CONTROLEUR EXPORT : " + t.getMessage());
            t.printStackTrace();
            return ResponseEntity.internalServerError().build();
        }
    }

    @PostMapping("/start-periods")
    public ResponseEntity<Map<String, String>> startPeriods(@RequestBody Map<String, String> body) {
        String periodsStr = body.get("periods");
        if (periodsStr == null || periodsStr.trim().isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Aucune période."));
        }
        List<String> periods = Arrays.stream(periodsStr.split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).toList();
        syncOrchestrator.startPeriodSync(periods);
        return ResponseEntity.ok(Map.of("message", "Sync par période démarrée"));
    }

    @PostMapping("/rescan-period")
    public ResponseEntity<Map<String, Object>> rescanPeriod(@RequestBody Map<String, String> body) {
        String period = body.get("period");
        if (period == null || period.trim().isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Période invalide."));
        }
        if (syncOrchestrator.isRunning()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Arrêtez d'abord la Time Machine."));
        }
        syncOrchestrator.rescanPeriod(period);
        return ResponseEntity.ok(Map.of("ok", true, "message", "Smart Rescan lancé pour la période " + period));
    }

    @PostMapping("/stop")
    public ResponseEntity<Map<String, String>> stopSync() {
        autoSyncService.snooze();
        syncOrchestrator.stopSync();
        return ResponseEntity.ok(Map.of("message", "Arrêté."));
    }

    @PostMapping("/auto-sync")
    public ResponseEntity<Map<String, Object>> setAutoSync(@RequestBody Map<String, Boolean> body) {
        boolean enabled = Boolean.TRUE.equals(body.get("enabled"));
        autoSyncService.setEnabled(enabled);
        return ResponseEntity.ok(Map.of("ok", true, "message", "Synchronisation automatique " + (enabled ? "activée." : "désactivée.")));
    }

    @PostMapping("/refresh-details")
    public ResponseEntity<Map<String, Object>> refreshDetails(@RequestBody Map<String, String> body) {
        String period = body.get("period");
        if (period == null || period.trim().isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Période invalide."));
        }
        int count = syncOrchestrator.refreshDetails(period);
        return ResponseEntity.ok(Map.of("ok", true, "message", count + " détails de " + period + " remis en file d'attente."));
    }

    @PostMapping("/start-healer")
    public ResponseEntity<Map<String, String>> startHealer(@RequestBody Map<String, String> body) {
        String mode = body.getOrDefault("mode", "TIME_MACHINE");
        syncOrchestrator.startHealer(mode);
        return ResponseEntity.ok(Map.of("message", "Healer démarré en mode " + mode));
    }

    @PostMapping("/stop-healer")
    public ResponseEntity<Map<String, String>> stopHealer() {
        autoSyncService.snooze();
        syncOrchestrator.stopHealer();
        return ResponseEntity.ok(Map.of("message", "Healer arrêté."));
    }

    @PostMapping("/reset")
    public ResponseEntity<Map<String, String>> resetSync() {
        new Thread(syncOrchestrator::purgeDatabase).start();
        return ResponseEntity.ok(Map.of("message", "Purge en cours..."));
    }

    @PostMapping("/purge-period")
    public ResponseEntity<Map<String, Object>> purgePeriod(@RequestBody Map<String, String> body) {
        String period = body.get("period");
        if (period == null || period.trim().isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Période invalide."));
        }
        int deleted = syncOrchestrator.purgePeriod(period);
        return ResponseEntity.ok(Map.of("ok", true, "message", deleted + " interventions supprimées pour la période " + period));
    }

    @PostMapping("/clean-duplicates")
    public ResponseEntity<Map<String, Object>> cleanDuplicates() {
        new Thread(syncOrchestrator::cleanDuplicatesTask).start();
        return ResponseEntity.ok(Map.of("ok", true, "message", "Nettoyage lancé en arrière-plan."));
    }

    @PostMapping("/trim/{keepCount}")
    public ResponseEntity<Map<String, Object>> trimDatabase(@PathVariable int keepCount) {
        int deleted = interventionRepository.deleteExcessRecords(keepCount);
        return ResponseEntity.ok(Map.of("ok", true, "message", deleted + " anciennes interventions supprimées."));
    }

    @PostMapping("/offset/{value}")
    public ResponseEntity<Map<String, Object>> setManualOffset(@PathVariable int value) {
        String currentPeriod = syncOrchestrator.getCurrentPeriod();
        if (currentPeriod != null) {
            SyncState state = syncStateRepository.findById("offset_" + currentPeriod).orElse(new SyncState("offset_" + currentPeriod, value, null));
            state.setStateValue(value);
            syncStateRepository.save(state);
            return ResponseEntity.ok(Map.of("ok", true, "message", "Offset forcé à " + value));
        }
        return ResponseEntity.badRequest().body(Map.of("error", "Aucune période en cours."));
    }

    @PostMapping("/retry-failed-heals")
    public ResponseEntity<Map<String, Object>> retryFailedHeals() {
        int count = syncOrchestrator.retryFailedHeals();
        return ResponseEntity.ok(Map.of("ok", true, "message", count + " EPS Fantômes remis en file d'attente pour le Healer."));
    }

    // 🚀 L'FIX HNA: Zidna String period f request body bash Java ydirha 3la l'mois li 3zelti nti b dbt
    @PostMapping("/fix-periods")
    public ResponseEntity<Map<String, Object>> fixPeriods(@RequestBody Map<String, String> body) {
        String period = body.get("period");
        if (period == null || period.trim().isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Période invalide."));
        }
        int fixed = syncOrchestrator.fixPeriodsForMonth(period);
        return ResponseEntity.ok(Map.of("ok", true, "message", fixed + " EPS intrus ont été trouvés dans " + period + " et déplacés vers leur vrai mois."));
    }
}