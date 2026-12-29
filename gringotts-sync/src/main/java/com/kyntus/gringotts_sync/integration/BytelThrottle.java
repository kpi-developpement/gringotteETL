package com.kyntus.gringotts_sync.integration;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.function.BooleanSupplier;

/**
 * Régulateur adaptatif partagé entre la Time Machine et le Healer.
 *
 * - Espace globalement les appels vers Bytel (délai minimum entre deux requêtes).
 * - Limite le nombre de requêtes simultanées (limite dynamique).
 * - AIMD : succès rapide => on accélère doucement ; 5xx / timeout / réponse lente => on freine fort.
 * - 403 / Akamai => pause globale (les deux moteurs s'arrêtent ensemble).
 * - Trop d'erreurs d'affilée => pause "disjoncteur" pour laisser respirer le serveur.
 */
@Slf4j
@Component
public class BytelThrottle {

    private final long minDelayMs;
    private final long maxDelayMs;
    private final int maxInFlight;
    private final long slowResponseMs;
    private final long blockPauseMs;
    private final long breakerPauseMs;
    private final int breakerThreshold;

    private long delayMs;
    /** Places du Healer (dynamique). La Time Machine a toujours sa propre place : aucun des deux n'étouffe l'autre. */
    private int inFlightLimit;
    private int inFlight = 0;
    private boolean scanInFlight = false;
    private final ThreadLocal<Boolean> scanLane = ThreadLocal.withInitial(() -> false);
    private long nextSlotAt = 0;
    private int consecutiveErrors = 0;
    private int consecutiveFastSuccesses = 0;
    private volatile long pausedUntil = 0;
    private volatile boolean pauseIsBlock = false;
    /** 504/429 d'affilée et niveau de pause atteint (10, 20, 40 puis 60 min). */
    private int gatewayErrors = 0;
    private int gatewayLevel = 0;

    /** Bytel limite à 1000 requêtes par heure (document de passation) : on garde une marge. */
    private int hourlyQuota;
    private final java.util.TreeMap<Long, int[]> usage = new java.util.TreeMap<>();
    private final long[] lastDemandAt = new long[2];
    private volatile String pauseReason = "";

    public BytelThrottle(
            @Value("${kyntus.throttle.min-delay-ms:550}") long minDelayMs,
            @Value("${kyntus.throttle.max-delay-ms:15000}") long maxDelayMs,
            @Value("${kyntus.throttle.healer-max-in-flight:3}") int maxInFlight,
            @Value("${kyntus.throttle.slow-response-ms:25000}") long slowResponseMs,
            @Value("${kyntus.throttle.block-pause-ms:900000}") long blockPauseMs,
            @Value("${kyntus.throttle.breaker-pause-ms:120000}") long breakerPauseMs,
            @Value("${kyntus.throttle.breaker-threshold:6}") int breakerThreshold,
            @Value("${kyntus.throttle.hourly-quota:900}") int hourlyQuota) {
        this.hourlyQuota = hourlyQuota;
        this.minDelayMs = minDelayMs;
        this.maxDelayMs = maxDelayMs;
        this.maxInFlight = Math.max(1, maxInFlight);
        this.slowResponseMs = slowResponseMs;
        this.blockPauseMs = blockPauseMs;
        this.breakerPauseMs = breakerPauseMs;
        this.breakerThreshold = breakerThreshold;
        this.delayMs = Math.min(maxDelayMs, Math.max(minDelayMs, 800));
        this.inFlightLimit = Math.max(1, this.maxInFlight - 1);
    }

    /**
     * Attend un créneau libre. Retourne false si keepGoing devient faux pendant l'attente.
     * Si true est retourné, l'appelant DOIT appeler release() (via onSuccess/onOverload/onBlocked/onError).
     */
    public boolean acquire(BooleanSupplier keepGoing) {
        return acquire(keepGoing, false, 1);
    }

    /** cost = nombre de détails demandés : Bytel n'a pas d'appel groupé, chaque EPS lui coûte une requête. */
    public boolean acquire(BooleanSupplier keepGoing, int cost) {
        return acquire(keepGoing, false, cost);
    }

    /** Place réservée à la Time Machine (et aux sondes de total). */
    public boolean acquireScan(BooleanSupplier keepGoing) {
        return acquire(keepGoing, true, 1);
    }

    /**
     * Essai manuel demandé par une personne : passe malgré la pause "Bytel ne répond pas" et le quota,
     * jamais malgré un blocage 403.
     */
    public boolean acquireManual() {
        if (isPaused() && pauseIsBlock) return false;
        long end = System.currentTimeMillis() + 20_000;
        synchronized (this) {
            while (scanInFlight) {
                if (System.currentTimeMillis() > end) return false;
                try { wait(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
            }
            scanLane.set(true);
            scanInFlight = true;
            spend(true, 1);
        }
        return true;
    }

    private boolean acquire(BooleanSupplier keepGoing, boolean scan, int cost) {
        // 1) Pas de pause en cours, une place libre et assez de quota : les trois en même temps
        long waitMs;
        synchronized (this) {
            while (isPaused() || (scan ? scanInFlight : inFlight >= inFlightLimit) || !hasQuota(scan, cost)) {
                if (!keepGoing.getAsBoolean()) return false;
                lastDemandAt[scan ? 0 : 1] = System.currentTimeMillis();
                try { wait(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
            }
            lastDemandAt[scan ? 0 : 1] = System.currentTimeMillis();
            scanLane.set(scan);
            if (scan) scanInFlight = true;
            else inFlight++;
            spend(scan, cost);
            // 2) Espacement global entre requêtes
            long now = System.currentTimeMillis();
            long slot = Math.max(now, nextSlotAt);
            nextSlotAt = slot + delayMs;
            waitMs = slot - now;
        }
        if (waitMs > 0) sleepQuiet(waitMs);
        if (!keepGoing.getAsBoolean()) { release(); return false; }
        return true;
    }

    // ---------------------------------------------------------------- Quota horaire

    private static final long BUCKET_MS = 5 * 60_000L;

    private void spend(boolean scan, int cost) {
        usage.computeIfAbsent(System.currentTimeMillis() / BUCKET_MS, k -> new int[2])[scan ? 0 : 1] += cost;
    }

    /** Requêtes comptées sur l'heure glissante : [liste, détails]. */
    private int[] used() {
        usage.headMap(System.currentTimeMillis() / BUCKET_MS - 12).clear();
        int[] sum = new int[2];
        for (int[] u : usage.values()) { sum[0] += u[0]; sum[1] += u[1]; }
        return sum;
    }

    /** Si la liste et les détails travaillent en même temps, chacun a la moitié du quota. Seul, un moteur prend tout. */
    private boolean hasQuota(boolean scan, int cost) {
        int[] u = used();
        if (u[0] + u[1] + cost > hourlyQuota) return false;
        boolean otherActive = System.currentTimeMillis() - lastDemandAt[scan ? 1 : 0] < 2 * 60_000L;
        return !otherActive || u[scan ? 0 : 1] + cost <= hourlyQuota / 2;
    }

    public synchronized int getQuotaUsed() { int[] u = used(); return u[0] + u[1]; }
    public synchronized int getHourlyQuota() { return hourlyQuota; }

    public synchronized void setHourlyQuota(int quota) {
        hourlyQuota = Math.max(20, quota);
        notifyAll();
    }

    /** Compteur à garder en base : un redémarrage ne remet pas à zéro l'heure de Bytel. */
    public synchronized String exportUsage() {
        used();
        StringBuilder sb = new StringBuilder();
        usage.forEach((k, u) -> sb.append(k).append(':').append(u[0]).append(':').append(u[1]).append(';'));
        return sb.toString();
    }

    public synchronized void importUsage(String saved) {
        if (saved == null) return;
        for (String part : saved.split(";")) {
            String[] f = part.split(":");
            if (f.length == 3) usage.put(Long.parseLong(f[0]), new int[]{Integer.parseInt(f[1]), Integer.parseInt(f[2])});
        }
    }

    public synchronized void onSuccess(long latencyMs) {
        consecutiveErrors = 0;
        gatewayErrors = 0;
        gatewayLevel = 0;
        if (isPaused() && !pauseIsBlock) pausedUntil = 0; // Bytel répond de nouveau
        if (latencyMs > slowResponseMs) {
            // Bytel répond mais rame : on freine avant qu'il tombe.
            consecutiveFastSuccesses = 0;
            delayMs = Math.min(maxDelayMs, (long) (delayMs * 1.5) + 200);
            inFlightLimit = Math.max(1, inFlightLimit - 1);
        } else {
            consecutiveFastSuccesses++;
            delayMs = Math.max(minDelayMs, (long) (delayMs * 0.9)); // -10% par succès : 15 s -> 0,55 s en ~30 requêtes
            if (consecutiveFastSuccesses >= 20 && inFlightLimit < maxInFlight) {
                inFlightLimit++;
                consecutiveFastSuccesses = 0;
            }
        }
        releaseLocked();
    }

    /**
     * 504 / 429 renvoyé par Bytel : panne chez eux ou limite horaire atteinte. Insister prolonge le blocage :
     * 10 min de pause après 3 erreurs, puis UN essai, et 20, 40, 60 min tant que ça échoue.
     */
    public synchronized void onGatewayRefusal(String reason) {
        consecutiveFastSuccesses = 0;
        delayMs = Math.min(maxDelayMs, delayMs * 2);
        inFlightLimit = 1;
        gatewayErrors++;
        if (!isPaused() && (gatewayLevel > 0 || gatewayErrors >= 3)) {
            pause(Math.min(60, 10L << Math.min(gatewayLevel, 3)) * 60_000L, reason);
            gatewayLevel++;
        }
        releaseLocked();
    }

    /** 5xx, timeout, connexion refusée... */
    public synchronized void onOverload(String reason) {
        consecutiveFastSuccesses = 0;
        consecutiveErrors++;
        delayMs = Math.min(maxDelayMs, delayMs * 2);
        inFlightLimit = 1;
        if (consecutiveErrors >= breakerThreshold) {
            pause(breakerPauseMs, "Disjoncteur: " + consecutiveErrors + " erreurs (" + reason + ")");
            consecutiveErrors = 0;
        }
        releaseLocked();
    }

    /**
     * Pré-alerte de ban (lots 100% vides en série) : frein fort (délai x2, 1 requête à la fois) et,
     * si ça continue, courte pause globale — sans libérer de slot (l'appelant n'en tient plus).
     */
    public synchronized void onBanWarning(int streak) {
        consecutiveFastSuccesses = 0;
        delayMs = Math.min(maxDelayMs, Math.max(delayMs * 2, 2000));
        inFlightLimit = 1;
        if (streak >= 4) pause(60_000, "Bytel renvoie des lots vides en série (" + streak + ") : pré-alerte de ban Akamai");
    }

    /**
     * Pression "douce" : Bytel répond vite mais en omettant beaucoup d'IDs (symptôme de surcharge).
     * On ralentit un peu, sans disjoncteur ni libération de slot.
     */
    public synchronized void onSoftPressure() {
        consecutiveFastSuccesses = 0;
        delayMs = Math.min(maxDelayMs, (long) (delayMs * 1.25) + 100);
        if (inFlightLimit > 1) inFlightLimit--;
    }

    /** 403 / Akamai : tout le monde s'arrête. */
    public synchronized void onBlocked() {
        consecutiveFastSuccesses = 0;
        delayMs = maxDelayMs / 2;
        inFlightLimit = 1;
        pause(blockPauseMs, "Pare-feu Bytel (403)");
        pauseIsBlock = true;
        releaseLocked();
    }

    /** Erreur non liée à la charge (glitch de données, 404...). */
    public synchronized void onError() {
        releaseLocked();
    }

    public synchronized void release() {
        releaseLocked();
    }

    private void releaseLocked() {
        if (scanLane.get()) scanInFlight = false;
        else if (inFlight > 0) inFlight--;
        notifyAll();
    }

    private void pause(long ms, String reason) {
        long until = System.currentTimeMillis() + ms;
        if (until > pausedUntil) {
            pausedUntil = until;
            pauseIsBlock = false;
            pauseReason = reason;
            log.warn("[THROTTLE] Pause globale {}s : {}", ms / 1000, reason);
        }
    }

    public boolean isPaused() { return System.currentTimeMillis() < pausedUntil; }

    public synchronized String describe() {
        if (isPaused()) {
            long s = (pausedUntil - System.currentTimeMillis()) / 1000;
            return "PAUSE " + s + "s — " + pauseReason;
        }
        return "Délai " + delayMs + "ms | Parallèle " + inFlightLimit + "/" + maxInFlight + " | En vol " + inFlight
                + " | Quota " + getQuotaUsed() + "/" + hourlyQuota + " par heure";
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
