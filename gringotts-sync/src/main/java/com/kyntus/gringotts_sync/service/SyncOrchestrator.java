package com.kyntus.gringotts_sync.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kyntus.gringotts_sync.domain.Intervention;
import com.kyntus.gringotts_sync.domain.SyncState;
import com.kyntus.gringotts_sync.dto.ImportResponse;
import com.kyntus.gringotts_sync.integration.PhpApiClient;
import com.kyntus.gringotts_sync.repository.InterventionRepository;
import com.kyntus.gringotts_sync.repository.SyncStateRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClientResponseException;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class SyncOrchestrator {

    private final PhpApiClient phpApiClient;
    private final InterventionRepository interventionRepository;
    private final SyncStateRepository syncStateRepository;
    private final TransactionTemplate transactionTemplate;
    private final BytelGate gate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    private volatile boolean isRunning = false;
    private volatile boolean isHealing = false;
    private volatile String healerMode = "TIME_MACHINE";

    private volatile int healTotal = 0;
    private volatile int healCurrent = 0;
    private volatile long syncStartTime = 0;
    private volatile int totalProcessedSinceStart = 0;
    private volatile String currentEta = "En attente...";

    private volatile String timeMachineStatus = "En veille";
    private volatile String healerStatus = "En veille";
    private final List<String> recentAlerts = new CopyOnWriteArrayList<>();

    private volatile long totalHealerProcessed = 0;
    private volatile long totalPeriodProcessed = 0;

    static final String LAST_SYNC_PREFIX = "last_sync_";
    private static final int TIME_MACHINE_BATCH = 250;
    private static final int HEALER_CHUNK = 60;
    private static final int HEALER_BATCH = 10;
    private static final int MAX_EMPTY_PAGES = 3;
    private static final int MAX_FAILED_ROUNDS = 2;

    private volatile Queue<String> periodQueue = new ConcurrentLinkedQueue<>();
    private volatile String currentPeriod = null;
    private volatile boolean autoRun = false;
    private volatile int passNew = 0;
    private volatile int passChanged = 0;
    private final Map<String, Integer> stuckOffsets = new ConcurrentHashMap<>();

    private Thread timeMachineThread;
    private Thread healerThread;

    private final ForkJoinPool healerThreadPool = new ForkJoinPool(2);

    public boolean isRunning() { return isRunning; }
    public boolean isHealing() { return isHealing; }
    public String getHealerMode() { return healerMode; }
    public int getHealTotal() { return healTotal; }
    public int getHealCurrent() { return healCurrent; }
    public String getCurrentEta() { return currentEta; }
    public String getTimeMachineStatus() { return timeMachineStatus; }
    public String getHealerStatus() { return healerStatus; }
    public List<String> getRecentAlerts() { return recentAlerts; }
    public long getTotalHealerProcessed() { return totalHealerProcessed; }
    public long getTotalPeriodProcessed() { return totalPeriodProcessed; }
    public String getCurrentPeriod() { return currentPeriod; }

    private void addAlert(String message) {
        String time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"));
        recentAlerts.add(0, "[" + time + "] " + message);
        if (recentAlerts.size() > 20) {
            recentAlerts.remove(recentAlerts.size() - 1);
        }
        log.warn("INTERFACE_ALERT: {}", message);
    }

    // 🚀 L'FIX HNA: Fonction jdida kaddir scan b dbt 3la l'mois li 3zelna mn React
    public synchronized int fixPeriodsForMonth(String targetPeriod) {
        log.info("Lancement du nettoyage des intrus pour la période: {}", targetPeriod);
        addAlert("[MAINTENANCE] Scan de " + targetPeriod + " pour trouver les EPS intrus...");

        List<Intervention> interventions = interventionRepository.findByPeriode(targetPeriod);
        int fixedCount = 0;
        List<Intervention> toUpdate = new ArrayList<>();

        for (Intervention inv : interventions) {
            if (inv.getDetailIntervention() != null && !inv.getDetailIntervention().equals("{}")) {
                try {
                    JsonNode root = objectMapper.readTree(inv.getDetailIntervention());
                    if (root.has("periode")) {
                        String realPeriodRaw = root.get("periode").asText("");
                        if (!realPeriodRaw.isEmpty()) {
                            String realPeriod = realPeriodRaw.replace("-", "_");
                            // Yla l9a l'période l'7a9i9ya mkhtalfa 3la l'mois li rahoum fih, kayrigelha
                            if (!realPeriod.equals(targetPeriod)) {
                                inv.setPeriode(realPeriod);
                                toUpdate.add(inv);
                                fixedCount++;
                            }
                        }
                    }
                } catch (Exception e) {
                    // Ignore les JSON lmkhesrin
                }
            }
        }

        if (!toUpdate.isEmpty()) {
            interventionRepository.saveAll(toUpdate);
        }

        addAlert("[MAINTENANCE] " + fixedCount + " EPS intrus trouvés et déplacés depuis " + targetPeriod);
        return fixedCount;
    }

    public void startPeriodSync(List<String> periods) {
        if (start(periods, false)) {
            addAlert("[TIME MACHINE] Démarrage : " + String.join(", ", periods));
        }
    }

    public void startAutoSync(List<String> periods) {
        start(periods, true);
    }

    private synchronized boolean start(List<String> periods, boolean auto) {
        if (isBusyScanning() || periods.isEmpty()) {
            log.warn("🚨 Tentative de démarrage bloquée : Un processus est déjà en cours !");
            return false;
        }
        log.info("Démarrage {} : {}", auto ? "AUTO" : "MANUEL", periods);

        periodQueue.clear();
        periodQueue.addAll(new LinkedHashSet<>(periods));
        currentPeriod = periodQueue.poll();
        totalPeriodProcessed = 0;
        beginPeriod(currentPeriod);

        autoRun = auto;
        isRunning = true;
        currentEta = "Initialisation...";
        timeMachineStatus = "Démarrage en cours";

        timeMachineThread = new Thread(this::timeMachineLoop);
        timeMachineThread.start();
        return true;
    }

    /** Fait passer des périodes devant un scan en cours. La période interrompue reprendra ensuite à son offset. */
    public synchronized void prioritize(List<String> periods) {
        if (!isRunning || currentPeriod == null) return;
        // Le format 2026_M12 est comparable : le plus grand est le plus récent
        LinkedHashSet<String> queue = new LinkedHashSet<>();
        periods.stream().filter(p -> p.compareTo(currentPeriod) > 0).forEach(queue::add);
        boolean preempt = !queue.isEmpty();
        queue.add(currentPeriod);
        queue.addAll(periods);
        queue.addAll(periodQueue);

        periodQueue.clear();
        periodQueue.addAll(queue);
        String next = periodQueue.poll();
        if (preempt) {
            log.info("Priorité à {} (en attente : {})", next, periodQueue);
            beginPeriod(next);
            currentPeriod = next;
        }
    }

    private boolean isBusyScanning() {
        return isRunning || (timeMachineThread != null && timeMachineThread.isAlive());
    }

    public boolean isBusy() {
        return isBusyScanning() || isHealing || (healerThread != null && healerThread.isAlive());
    }

    public synchronized void rescanPeriod(String period) {
        if (isRunning) {
            addAlert("⚠️ Veuillez stopper la synchronisation en cours avant de lancer un Rescan.");
            return;
        }
        log.info("Lancement du Smart Rescan pour la période: {}", period);
        addAlert("[SMART RESCAN] Repassage sur " + period + " pour récupérer les EPS manquants...");

        saveState("offset_" + period, 0);
        startPeriodSync(Collections.singletonList(period));
    }

    public synchronized void stopSync() {
        isRunning = false;
        currentEta = "Arrêté";
        timeMachineStatus = "Arrêt demandé";
        log.info("Arrêt du Daemon demandé.");
        addAlert("[SYSTEM] Arrêt du système demandé");
    }

    public synchronized void startHealer(String mode) {
        if (isHealing || (healerThread != null && healerThread.isAlive())) {
            log.warn("🚨 Healer déjà en cours d'exécution !");
            return;
        }
        isHealing = true;
        healerMode = mode;
        healerStatus = "Démarrage en cours";
        log.info("Démarrage du Healer en mode : {}", mode);
        addAlert("[HEALER] Démarrage en mode " + mode);

        healerThread = new Thread(this::backgroundHealerLoop);
        healerThread.start();
    }

    public synchronized void stopHealer() {
        isHealing = false;
        healerStatus = "Arrêt demandé";
        log.info("Arrêt du Healer demandé.");
        addAlert("[HEALER] Arrêt demandé");
    }

    public synchronized void purgeDatabase() {
        stopSync();
        stopHealer();
        sleep(2000);

        try { phpApiClient.resetIonos(); } catch (Exception e) { log.error("Erreur reset IONOS", e); }

        interventionRepository.truncateInterventions();
        syncStateRepository.deleteAll();

        totalHealerProcessed = 0;
        totalPeriodProcessed = 0;
        currentPeriod = null;
        periodQueue.clear();

        log.warn("PURGE TOTALE effectuée.");
        addAlert("[MAINTENANCE] Base de données purgée avec succès.");
    }

    public synchronized int purgePeriod(String period) {
        String cleanPeriod = period.replace("_", "-");
        String dbPeriod = period;

        interventionRepository.deleteLogsByPeriodNative(cleanPeriod, dbPeriod);
        int deletedCount = interventionRepository.deleteInterventionsByPeriodNative(cleanPeriod, dbPeriod);

        syncStateRepository.deleteById("offset_" + period);
        syncStateRepository.deleteById("total_" + period);
        syncStateRepository.deleteById(LAST_SYNC_PREFIX + period);

        addAlert("[MAINTENANCE] Période " + period + " purgée (" + deletedCount + " supprimées).");
        return deletedCount;
    }

    public void cleanDuplicatesTask() {
        log.info("Smart Clean (Dédoublonnage) démarré.");
        addAlert("[MAINTENANCE] Smart Clean lancé");
        int totalDeleted = 0;
        while (true) {
            List<Long> duplicateIds = interventionRepository.findDuplicateIds();
            if (duplicateIds.isEmpty()) break;
            interventionRepository.deleteLogsByIds(duplicateIds);
            int deleted = interventionRepository.deleteInterventionsByIds(duplicateIds);
            totalDeleted += deleted;
        }
        log.info("Smart Clean terminé : {} doublons supprimés.", totalDeleted);
        addAlert("[MAINTENANCE] Smart Clean terminé. " + totalDeleted + " doublons.");
    }

    public int retryFailedHeals() {
        int count = interventionRepository.resetFailedHeals();
        addAlert("[HEALER] " + count + " EPS Fantômes remis en file d'attente.");
        return count;
    }

    private void timeMachineLoop() {
        log.info("Thread Time Machine Démarré.");
        int failedRounds = 0;
        int emptyPages = 0;
        String previousPeriod = null;

        while (isRunning) {
            final String activePeriod = currentPeriod;
            if (activePeriod == null) break;
            if (!activePeriod.equals(previousPeriod)) {
                previousPeriod = activePeriod;
                failedRounds = 0;
                emptyPages = 0;
            }
            try {
                int offset = getSavedState("offset_" + activePeriod);
                int total = getSavedState("total_" + activePeriod);

                if ((total > 0 && offset >= total) || (total == 0 && emptyPages >= MAX_EMPTY_PAGES)) {
                    completePeriod(activePeriod);
                    continue;
                }

                timeMachineStatus = "Scan [" + activePeriod + "] en cours...";
                Boolean pageHasData = importPageWithRetry(activePeriod, offset, total);

                if (pageHasData == null) {
                    if (!isRunning) break;
                    timeMachineStatus = "Échecs répétés, pause 30s";
                    gate.pause(30000, this::isRunning);
                    if (++failedRounds >= MAX_FAILED_ROUNDS) {
                        postponePeriod(activePeriod, offset);
                        previousPeriod = null;
                    }
                    continue;
                }
                failedRounds = 0;
                emptyPages = pageHasData ? 0 : emptyPages + 1;
                gate.pause(1200, this::isRunning);

            } catch (Exception e) {
                log.error("Exception critique dans la boucle Time Machine", e);
                timeMachineStatus = "Erreur Critique";
                gate.pause(5000, this::isRunning);
            }
        }
        log.info("Thread Time Machine Arrêté.");
    }

    /** Passe à la période suivante. Ne touche pas à currentPeriod si une période prioritaire l'a déjà remplacée. */
    private synchronized void completePeriod(String period) {
        saveStateString(LAST_SYNC_PREFIX + period, Instant.now().toString());
        stuckOffsets.remove(period);
        addAlert("✅ " + period + " à jour : " + passNew + " nouveaux, " + passChanged + " modifiés.");
        nextPeriod(period);
    }

    /** Bouygues ne répond pas : on laisse passer les autres périodes, celle-ci reprendra à son offset. */
    private synchronized void postponePeriod(String period, int offset) {
        if (!autoRun) {
            periodQueue.add(period);
            addAlert("⚠️ " + period + " : interrompue à l'offset " + offset + ", remise en file d'attente.");
        } else if (Objects.equals(stuckOffsets.put(period, offset), offset)) {
            // Deuxième échec sur la même page : on la saute, elle sera relue au prochain passage automatique
            saveState("offset_" + period, offset + TIME_MACHINE_BATCH);
            stuckOffsets.remove(period);
            addAlert("⚠️ " + period + " : page " + offset + " sautée après plusieurs échecs.");
        } else {
            addAlert("⚠️ " + period + " : interrompue à l'offset " + offset + ", reprise automatique.");
        }
        nextPeriod(period);
    }

    private synchronized void nextPeriod(String finished) {
        if (finished.equals(currentPeriod)) {
            currentPeriod = periodQueue.poll();
            if (currentPeriod != null) beginPeriod(currentPeriod);
        } else {
            periodQueue.remove(finished); // une période prioritaire a déjà pris la place
        }
        if (currentPeriod == null) {
            isRunning = false;
            currentEta = "À jour";
            timeMachineStatus = "En veille (à jour)";
        }
    }

    private synchronized void beginPeriod(String period) {
        int offset = getSavedState("offset_" + period);
        int total = getSavedState("total_" + period);
        // Une période déjà terminée est relue depuis le début, une période interrompue reprend à son offset
        if (total > 0 && offset >= total) saveState("offset_" + period, 0);
        totalProcessedSinceStart = 0;
        syncStartTime = System.currentTimeMillis();
        passNew = 0;
        passChanged = 0;
    }

    /** @return true si la page contenait des données, false si elle était vide, null si tous les essais ont échoué. */
    private Boolean importPageWithRetry(String period, int offset, int total) {
        int attempt = 1;
        while (attempt <= 3) {
            if (!gate.awaitOpen(this::isRunning)) return null;
            try {
                return importPage(period, offset, total);
            } catch (RestClientResponseException e) {
                int status = e.getStatusCode().value();
                String body = e.getResponseBodyAsString();
                log.error("Erreur API PHP (HTTP {}): {}", status, body);

                if (BytelGate.isBan(status, body)) {
                    handleTimeMachineBan();
                    continue;
                }
                if (status == 404) {
                    addAlert("[TIME MACHINE] Erreur 404 (URL introuvable)");
                    timeMachineStatus = "Erreur HTTP 404";
                    gate.pause(15000, this::isRunning);
                } else if (status == 500 || status == 504 || body.contains("Timeout")) {
                    addAlert("[TIME MACHINE] Serveur Bouygues Surchargé (HTTP " + status + ")");
                    timeMachineStatus = "Surcharge - Retry...";
                    gate.pause(15000, this::isRunning);
                } else {
                    addAlert("[TIME MACHINE] Erreur HTTP " + status);
                    timeMachineStatus = "Erreur HTTP " + status;
                    gate.pause(10000, this::isRunning);
                }
            } catch (Exception e) {
                if (BytelGate.isBan(0, e.getMessage())) {
                    handleTimeMachineBan();
                    continue;
                }
                log.error("Erreur de connexion inattendue", e);
                timeMachineStatus = "Glitch Bouygues - Retry";
                addAlert("⚠️ " + e.getMessage());
                gate.pause(2000, this::isRunning);
            }
            attempt++;
        }
        return null;
    }

    private void handleTimeMachineBan() {
        gate.ban();
        addAlert("[TIME MACHINE] Bloqué par le Pare-feu Bouygues (Akamai). Veille 15m.");
        timeMachineStatus = "Banni (Pause 15 min)";
    }

    private boolean importPage(String period, int offset, int total) {
        ImportResponse response = phpApiClient.triggerImport(offset, TIME_MACHINE_BATCH, period);
        if (response == null || !response.isOk()) {
            throw new IllegalStateException("Réponse PHP en erreur : " + (response == null ? "vide" : response.getError()));
        }

        int newTotal = response.getTotalApi();
        // Nouveau passage : le total de Bouygues fait foi. En cours de passage : on ignore les totaux aberrants.
        if (newTotal > 0 && (total == 0 || offset == 0 || Math.abs(newTotal - total) < 10000)) {
            total = newTotal;
        }

        if (response.getBatchCount() == 0) {
            // Total connu : on avance pour ne pas rester bloqué. Total inconnu : la période est peut-être vide.
            if (total > 0) saveState("offset_" + period, offset + TIME_MACHINE_BATCH);
            saveState("total_" + period, total);
            return false;
        }

        int newOffset = response.getNextOffset();
        if (newOffset <= 0) newOffset = offset + response.getBatchCount();
        if (newOffset <= offset) {
            throw new IllegalStateException("Glitch API Bouygues (mauvais offset retourné: " + newOffset + "). On force le retry de la page " + offset + " !");
        }

        List<Intervention> incomingData = response.getData();
        if (incomingData != null && !incomingData.isEmpty()) {
            String expectedPeriod = period.replace("_", "-");
            String firstRecordPeriod = incomingData.getFirst().getPeriode();
            if (firstRecordPeriod != null && !firstRecordPeriod.equals(expectedPeriod)) {
                throw new IllegalStateException("Glitch API Bouygues détecté : EPS de " + firstRecordPeriod + " reçu au lieu de " + expectedPeriod + ". Retry forcé de la page !");
            }
            transactionTemplate.executeWithoutResult(status -> upsert(incomingData, period));
        }

        saveState("offset_" + period, newOffset);
        saveState("total_" + period, total);
        totalPeriodProcessed += response.getBatchCount();
        totalProcessedSinceStart += response.getBatchCount();

        long elapsedMillis = System.currentTimeMillis() - syncStartTime;
        currentEta = formatDuration(Math.max(0, total - newOffset) * (elapsedMillis / Math.max(1, totalProcessedSinceStart)));
        timeMachineStatus = "Vitesse: " + TIME_MACHINE_BATCH + " EPS (Offset: " + newOffset + ")";
        return true;
    }

    private void upsert(List<Intervention> incomingData, String period) {
        List<String> epsIds = incomingData.stream().map(Intervention::getIdIntervention).filter(id -> id != null && !id.isEmpty()).toList();
        Map<String, Intervention> known = interventionRepository.lockByIdInterventionIn(epsIds).stream()
                .collect(Collectors.toMap(Intervention::getIdIntervention, i -> i, (i1, i2) -> i1, LinkedHashMap::new));

        for (Intervention incoming : incomingData) {
            if (incoming.getIdIntervention() == null || incoming.getIdIntervention().isEmpty()) continue;
            Intervention existing = known.get(incoming.getIdIntervention());
            String realPeriod = incoming.getPeriode() != null ? incoming.getPeriode().replace("-", "_") : period;

            if (existing == null) {
                incoming.setId(null);
                incoming.setSourceIngestion("TIME_MACHINE");
                incoming.setPeriode(realPeriod);
                known.put(incoming.getIdIntervention(), incoming);
                passNew++;
                continue;
            }
            if (hasChanged(existing, incoming)) {
                // L'ancien détail reste visible jusqu'à l'arrivée du nouveau
                existing.setDetailStale(true);
                existing.setDetailAttempts(0);
                existing.setDetailNextTry(null);
                passChanged++;
            }
            existing.setEtat(incoming.getEtat());
            existing.setDateModificationEtat(incoming.getDateModificationEtat());
            existing.setTypeIntervention(incoming.getTypeIntervention());
            existing.setMainteneur(incoming.getMainteneur());
            existing.setPayloadRecu(incoming.getPayloadRecu());
            existing.setPeriode(realPeriod);
        }
        interventionRepository.saveAll(known.values());
    }

    private boolean hasChanged(Intervention existing, Intervention incoming) {
        return !Objects.equals(existing.getEtat(), incoming.getEtat())
                || !Objects.equals(existing.getDateModificationEtat(), incoming.getDateModificationEtat());
    }

    public boolean hasDetailsToFetch() {
        return interventionRepository.countDetailsToFetch(LocalDateTime.now()) > 0;
    }

    public int refreshDetails(String period) {
        int count = interventionRepository.markDetailsStale(period);
        addAlert("[HEALER] " + count + " détails de " + period + " à rafraîchir.");
        return count;
    }

    /** Les EPS qui ont déjà échoué deux fois partent seuls, pour ne pas faire échouer tout un lot. */
    private List<List<Intervention>> toBatches(List<Intervention> chunk) {
        List<List<Intervention>> batches = new ArrayList<>();
        List<Intervention> batch = new ArrayList<>();
        for (Intervention inv : chunk) {
            if (inv.getDetailAttempts() != null && inv.getDetailAttempts() >= 2) {
                batches.add(List.of(inv));
                continue;
            }
            batch.add(inv);
            if (batch.size() == HEALER_BATCH) {
                batches.add(batch);
                batch = new ArrayList<>();
            }
        }
        if (!batch.isEmpty()) batches.add(batch);
        return batches;
    }

    private void backgroundHealerLoop() {
        healerStatus = "En veille";
        log.info("Thread Background Healer Démarré en mode : {}", healerMode);

        while (isHealing) {
            try {
                LocalDateTime now = LocalDateTime.now();
                long missingCount = interventionRepository.countDetailsToFetch(now);
                healTotal = (int) missingCount;
                healCurrent = 0;
                if (missingCount == 0) {
                    healerStatus = "Base 100% à jour";
                    gate.pause(10000, this::isHealing);
                    continue;
                }

                PageRequest page = PageRequest.of(0, HEALER_CHUNK);
                List<Intervention> chunk = switch (healerMode) {
                    case "TIME_MACHINE" -> interventionRepository.findDetailsToFetchAsc(now, page);
                    case "RADAR" -> interventionRepository.findDetailsToFetchDesc(now, page);
                    default -> interventionRepository.findDetailsToFetchRecentPeriodsFirst(now, page);
                };

                healerStatus = "Récupération détails (" + chunk.size() + " EPS en cours)";
                AtomicInteger healed = new AtomicInteger();
                List<List<Intervention>> batches = toBatches(chunk);
                healerThreadPool.submit(() -> batches.parallelStream().forEach(batch -> healed.addAndGet(healBatch(batch)))).get();

                healCurrent = healed.get();
                totalHealerProcessed += healed.get();
                if (healed.get() == 0 && isHealing) {
                    healerStatus = "Aucun détail reçu, pause 60s";
                    gate.pause(60000, this::isHealing);
                } else {
                    healerStatus = "Lot de " + healed.get() + " sauvegardé (Vitesse Contrôlée)";
                    gate.pause(500, this::isHealing);
                }

            } catch (Exception e) {
                log.error("Exception critique Healer", e);
                healerStatus = "Erreur Critique";
                gate.pause(10000, this::isHealing);
            }
        }
        log.info("Thread Background Healer Arrêté.");
        healerStatus = "Arrêté";
    }

    /** @return le nombre de détails réellement récupérés. */
    private int healBatch(List<Intervention> batch) {
        List<String> epsIds = batch.stream().map(Intervention::getIdIntervention).toList();
        int attempt = 1;
        while (attempt <= 3) {
            if (!gate.awaitOpen(this::isHealing)) return 0;
            try {
                Map<String, Object> response = phpApiClient.healData(epsIds);
                if (response == null || !Boolean.TRUE.equals(response.get("ok"))) {
                    throw new IllegalStateException("Réponse PHP en erreur : " + (response == null ? "vide" : response.get("error")));
                }
                Map<?, ?> details = response.get("data") instanceof Map<?, ?> map ? map : Map.of();
                int healed = saveDetails(batch, details);
                gate.pause(1500, this::isHealing);
                return healed;
            } catch (RestClientResponseException e) {
                int status = e.getStatusCode().value();
                if (BytelGate.isBan(status, e.getResponseBodyAsString())) {
                    handleHealerBan();
                    continue;
                }
                log.warn("Healer : HTTP {} pour {}", status, epsIds);
                gate.pause(status == 500 || status == 504 ? 5000 : 2000, this::isHealing);
            } catch (Exception e) {
                if (BytelGate.isBan(0, e.getMessage())) {
                    handleHealerBan();
                    continue;
                }
                log.warn("Healer : échec pour {} : {}", epsIds, e.getMessage());
                gate.pause(2000, this::isHealing);
            }
            attempt++;
        }
        if (isHealing) saveDetails(batch, Map.of());
        return 0;
    }

    private void handleHealerBan() {
        gate.ban();
        addAlert("[HEALER] Pare-feu Bouygues déclenché. Veille 15m.");
    }

    /** Écrit les détails sur des lignes relues et verrouillées, pour ne jamais écraser un état plus récent. */
    private int saveDetails(List<Intervention> requested, Map<?, ?> details) {
        Map<Long, Intervention> seen = requested.stream().collect(Collectors.toMap(Intervention::getId, i -> i));
        Integer healed = transactionTemplate.execute(status -> {
            int count = 0;
            for (Intervention fresh : interventionRepository.lockByIds(new ArrayList<>(seen.keySet()))) {
                String json = toDetailJson(details.get(fresh.getIdIntervention()));
                if (json != null) {
                    fresh.setDetailIntervention(json);
                    // Si l'EPS a encore changé pendant l'appel, le détail reçu est déjà périmé
                    fresh.setDetailStale(hasChanged(seen.get(fresh.getId()), fresh));
                    fresh.setDetailAttempts(0);
                    fresh.setDetailNextTry(null);
                    count++;
                } else {
                    postponeDetail(fresh);
                }
            }
            return count;
        });
        return healed == null ? 0 : healed;
    }

    /** Réessai automatique après 30 min, 1h, 2h... jusqu'à 7 jours maximum. */
    private void postponeDetail(Intervention inv) {
        int attempts = (inv.getDetailAttempts() == null ? 0 : inv.getDetailAttempts()) + 1;
        long minutes = Math.min(15L << Math.min(attempts, 10), 7 * 24 * 60);
        inv.setDetailAttempts(attempts);
        inv.setDetailNextTry(LocalDateTime.now().plusMinutes(minutes));
        if (!isUsableDetail(inv.getDetailIntervention())) inv.setDetailIntervention("{}");
    }

    private String toDetailJson(Object detail) {
        if (detail == null) return null;
        try {
            String json = detail instanceof String text ? text : objectMapper.writeValueAsString(detail);
            return isUsableDetail(json) ? json : null;
        } catch (Exception e) {
            return null;
        }
    }

    private boolean isUsableDetail(String json) {
        return json != null && !Set.of("", "{}", "[]", "null").contains(json.trim());
    }

    private void sleep(long millis) {
        try { Thread.sleep(millis); } catch (InterruptedException ignored) {}
    }

    private String formatDuration(long millis) {
        long seconds = millis / 1000;
        if (seconds < 60) return seconds + "s";
        long minutes = seconds / 60;
        if (minutes < 60) return minutes + "m " + (seconds % 60) + "s";
        long hours = minutes / 60;
        return hours + "h " + (minutes % 60) + "m";
    }

    private void saveState(String key, int value) {
        SyncState state = syncStateRepository.findById(key).orElse(new SyncState());
        state.setStateKey(key);
        state.setStateValue(value);
        syncStateRepository.save(state);
    }

    private void saveStateString(String key, String value) {
        SyncState state = syncStateRepository.findById(key).orElse(new SyncState());
        state.setStateKey(key);
        state.setStateValueStr(value);
        syncStateRepository.save(state);
    }

    private int getSavedState(String key) {
        return syncStateRepository.findById(key).map(SyncState::getStateValue).orElse(0);
    }
}
