package com.kyntus.gringotts_sync.integration;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BytelThrottleTests {

    private static BytelThrottle throttle() {
        return new BytelThrottle(1, 1000, 2, 25_000, 60_000, 60_000, 6);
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
}
