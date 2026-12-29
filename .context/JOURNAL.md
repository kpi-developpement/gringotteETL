# Journal — notes between AI sessions

## 📌 Permanent notes (decisions, traps, "don't touch X, use Y") — keep it short
-

## Sessions (newest first — keep the last 20, delete older ones)

### 2026-12-29 · Hourly Bytel quota and 504 handling
- Bytel documents 1000 requests/hour and 504/429 as its symptom. `BytelThrottle` counts a rolling hour (list = 1, details = 1 per EPS), default 900, editable on Mission Control (`POST /quota`, `sync_state.bytel_quota_hour`); usage is persisted so a restart does not reset it. List and Healer get half each when both are active.
- 504/429 (inside the PHP proxy's HTTP 500 body): pause 10, 20, 40, then 60 min, one try after each. "Vérifier" (`acquireManual`) may test during that pause, never during a 403 pause.
- Unverified: whether `/api/sync/heal` really costs one Bytel request per id. The PHP code is not in this repo.

### 2026-12-29 · Click a month to see what is missing and run it alone
- `PeriodPanel` (Periods.tsx) under the matrix on both pages: verify + single launch, launch disabled while the AutoPilot is on. A single pass no longer changes the tracked scope.
- With the AutoPilot off, `onPeriodComplete` verifies the month right away; otherwise the displayed gap would stay stale. Manual launches reread the whole month unless the last scan was interrupted (`SyncOrchestrator.isScanFinished`).
- Counts in the matrix are cached 30 s (`aggregates`), so "sans détails" can lag behind the Healer.

### 2026-12-29 · Back on the November version + non-stop period selection
- The code base is the November version again (AutoPilot, Explorer, attente-validation). The 2026-12-28 rewrite (`AutoSyncService`, `BytelGate`) was dropped: do not bring it back.
- `AutoPilotService.startSelection(periods, loop)`: scope mode `SELECTION`; loop = re-read each period `kyntus.autopilot.loop-minutes` (5) after its last pass, else a single pass with the AutoPilot off. `SyncOrchestrator.switchTo` replaces what is running.
- `BytelThrottle`: the list has its own slot (`acquireScan`), the Healer has up to 3 (`kyntus.throttle.healer-max-in-flight`); both share the delay and the 403 pause. `KYNTUS_THROTTLE_MAX_IN_FLIGHT` is no longer read.
- `detail_stale_at`: set when `etat` / `date_modification_etat` changes, the Healer refetches and the old detail stays visible meanwhile. The Healer scope is a CSV list of periods.
