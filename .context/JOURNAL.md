# Journal — notes between AI sessions

## 📌 Permanent notes (decisions, traps, "don't touch X, use Y") — keep it short
-

## Sessions (newest first — keep the last 20, delete older ones)

### 2026-12-29 · Click a month to see what is missing and run it alone
- `PeriodPanel` (Periods.tsx) under the matrix on both pages: verify + single launch, launch disabled while the AutoPilot is on. A single pass no longer changes the tracked scope.
- With the AutoPilot off, `onPeriodComplete` verifies the month right away; otherwise the displayed gap would stay stale. Manual launches reread the whole month unless the last scan was interrupted (`SyncOrchestrator.isScanFinished`).
- Counts in the matrix are cached 30 s (`aggregates`), so "sans détails" can lag behind the Healer.

### 2026-12-29 · Back on the November version + non-stop period selection
- The code base is the November version again (AutoPilot, Explorer, attente-validation). The 2026-12-28 rewrite (`AutoSyncService`, `BytelGate`) was dropped: do not bring it back.
- `AutoPilotService.startSelection(periods, loop)`: scope mode `SELECTION`; loop = re-read each period `kyntus.autopilot.loop-minutes` (5) after its last pass, else a single pass with the AutoPilot off. `SyncOrchestrator.switchTo` replaces what is running.
- `BytelThrottle`: the list has its own slot (`acquireScan`), the Healer has up to 3 (`kyntus.throttle.healer-max-in-flight`); both share the delay and the 403 pause. `KYNTUS_THROTTLE_MAX_IN_FLIGHT` is no longer read.
- `detail_stale_at`: set when `etat` / `date_modification_etat` changes, the Healer refetches and the old detail stays visible meanwhile. The Healer scope is a CSV list of periods.
