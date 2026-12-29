---
description: Pull, refresh the AI map, write the journal, commit and push to main
---
<!-- ai-context-kit -->
Ship the current work to `main`:
1. `git status` — if nothing changed, say so and stop.
2. `git pull --rebase origin main`. If a conflict touches only generated `.context/` files (INDEX.md, FEATURES.md, ARCHITECTURE.md, modules/), keep either side, `git add` them and `git rebase --continue` — step 3 rewrites them. Any other conflict: stop and explain.
3. Run `python3 .context/tools/setup_ai_context.py . --refresh` (or `python …`).
4. Add 2–3 lines at the top of "Sessions" in `.context/JOURNAL.md`: date · what changed · what the next agent must know.
5. `git add -A`, then commit with a conventional message (`feat:`, `fix:`, `refactor:`, `docs:`, `chore:`) that sums up the change.
6. `git push origin main`. If it is rejected, `git pull --rebase origin main` and push once more.
7. Answer with the commit hash and a one-line summary.
Extra instructions from the user: $ARGUMENTS
