# Journal — notes between AI sessions

## 📌 Permanent notes (decisions, traps, "don't touch X, use Y") — keep it short
-

## Sessions (newest first — keep the last 20, delete older ones)

### 2026-12-28 · Automatic sync, change-only detail refresh
- `AutoSyncService` keeps periods fresh without clicks: current month every 15 min, 2 previous months hourly, older known periods daily. Recent periods preempt a running scan (`SyncOrchestrator.prioritize`), which resumes at its saved offset. Tunable with `kyntus.auto-sync.*` (defaults in code, not in application.yml).
- Details are refetched only for new EPS or when `etat` / `date_modification_etat` changes (`detail_stale`); failures retry with a backoff (`detail_next_try`). `Intervention` is `@DynamicUpdate` and rows are locked: never `saveAll` detached rows from the Healer again. Every wait goes through `BytelGate` (shared 403 pause).
- Period format is `2026_M12`. `SyncEngineIntegrationTests` truncates tables: it only runs with `GRINGOTTS_TEST_DB_URL` set to a throwaway Postgres.
