package com.kyntus.gringotts_sync.integration;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BytelThrottleTests {

    private static BytelThrottle throttle() {
        return throttle(900);
    }

    private static BytelThrottle throttle(int quota) {
        return new BytelThrottle(1, 1, 2, 25_000, 60_000, 60_000, 6, quota);
    }

    @Test
    void scanKeepsItsPlaceWhenHealerIsFull() throws Exception {
        BytelThrottle t = throttle();
        assertTrue(t.acquire(() -> true)); // le Healer démarre avec 1 place sur 2
        Thread scan = new Thread(() -> { if (t.acquireScan(() -> true)) t.release(); });
        scan.start();
        scan.join(5_000);
        assertFalse(scan.isAlive(), "la Time Machine ne doit pas attendre le Healer");
    }

    @Test
    void blockedByBytelPausesBothLanes() {
        BytelThrottle t = throttle();
        t.onBlocked();
        long end = System.currentTimeMillis() + 300;
        assertFalse(t.acquire(() -> System.currentTimeMillis() < end));
        assertFalse(t.acquireScan(() -> System.currentTimeMillis() < end));
    }

    /** keepGoing = false rend acquire() non bloquant, mais annule aussi l'appel : on compte donc le quota dépensé. */
    private static int quotaTaken(BytelThrottle t, boolean scan, int cost) {
        int before = t.getQuotaUsed();
        for (int i = 0; i < 300; i++) if (scan) t.acquireScan(() -> false); else t.acquire(() -> false, cost);
        return t.getQuotaUsed() - before;
    }

    @Test
    void neverExceedsTheHourlyQuota() {
        BytelThrottle t = throttle(100);
        assertEquals(100, quotaTaken(t, false, 10)); // 10 lots de 10 détails
        assertEquals(0, quotaTaken(t, true, 1));
    }

    @Test
    void healerLeavesHalfOfTheQuotaToAnActiveScan() {
        BytelThrottle t = throttle(100);
        assertTrue(t.acquireScan(() -> true));
        t.release();
        assertEquals(50, quotaTaken(t, false, 10));
        assertEquals(49, quotaTaken(t, true, 1)); // 1 déjà pris
    }

    @Test
    void usageSurvivesARestart() {
        BytelThrottle t = throttle(100);
        quotaTaken(t, false, 10);
        BytelThrottle restarted = throttle(100);
        restarted.importUsage(t.exportUsage());
        assertEquals(100, restarted.getQuotaUsed());
        assertTrue(t.exportUsage().length() <= 255);
    }

    @Test
    void gatewayRefusalsPauseEverythingUntilBytelAnswers() {
        BytelThrottle t = throttle();
        for (int i = 0; i < 3; i++) t.onGatewayRefusal("504");
        assertTrue(t.isPaused());
        assertFalse(t.acquireScan(() -> false));
        assertTrue(t.acquireManual(), "le bouton Vérifier peut tester pendant la pause");
        t.onSuccess(100);
        assertFalse(t.isPaused());
    }

    @Test
    void manualCheckNeverBypassesA403() {
        BytelThrottle t = throttle();
        t.onBlocked();
        assertFalse(t.acquireManual());
    }
}
