package com.kyntus.gringotts_sync.service;

import org.springframework.stereotype.Component;

import java.util.function.BooleanSupplier;

/**
 * Porte unique vers Bouygues, partagée par la Time Machine et le Healer :
 * si l'un des deux est bloqué par le pare-feu, l'autre arrête aussi d'envoyer des requêtes.
 */
@Component
public class BytelGate {

    private static final long BAN_MILLIS = 15 * 60 * 1000L;
    private static final long STEP_MILLIS = 250;

    private volatile long closedUntil = 0;

    public void ban() {
        closedUntil = System.currentTimeMillis() + BAN_MILLIS;
    }

    /** Attend la fin d'un éventuel blocage. Retourne false si le processus a été stoppé entre-temps. */
    public boolean awaitOpen(BooleanSupplier active) {
        while (active.getAsBoolean() && System.currentTimeMillis() < closedUntil) {
            pause(STEP_MILLIS, active);
        }
        return active.getAsBoolean();
    }

    /** Pause interrompue dès que le processus est stoppé. */
    public void pause(long millis, BooleanSupplier active) {
        long end = System.currentTimeMillis() + millis;
        while (active.getAsBoolean()) {
            long left = end - System.currentTimeMillis();
            if (left <= 0) return;
            try {
                Thread.sleep(Math.min(left, STEP_MILLIS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    public static boolean isBan(int status, String body) {
        return status == 403 || (body != null && body.contains("Access Denied"));
    }
}
