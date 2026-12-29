<!-- >>> AI_CONTEXT_MAP_RULE >>> -->
# gringotte — AI navigation rules (ai-context-kit 4.0)

This repo has an auto-generated map in `.context/` (rewritten on every commit and by CI on `main`):
- `.context/INDEX.md` — **read first**: about, stack, apps, commands, modules, conventions, 🔴 red zones, big files.
- `.context/FEATURES.md` — business word → files. Search it before the code: `grep -i "<word>" .context/FEATURES.md` (words are lowercase, no accents, singular).
- `.context/modules/<module>.md` — one module in detail: endpoints, flows (controller → service → repository → entity), front → back calls, file list, signatures.
- `.context/ARCHITECTURE.md` — diagram of modules and their links (architecture questions only).
- `.context/JOURNAL.md` — notes left by previous sessions: read "Permanent notes" and the last 3 sessions.

## How to work (save tokens)
1. INDEX.md → FEATURES.md → the 1–2 module files you need → only the source files you need. No recursive listing / grep of the whole repo unless the map has no answer.
2. Files listed under "Big files" in INDEX.md: grep inside them or read a line range, never the whole file.
3. Files on disk beat the map (the map can lag behind your own edits).
4. 🔴 Red zones (INDEX.md): do not modify them without the user's explicit OK — first say what you want to change and why.
5. Follow the conventions in INDEX.md (where each kind of file goes, naming). Reuse existing services / components before creating new ones.
6. Never edit generated files (`.context/INDEX.md`, `FEATURES.md`, `ARCHITECTURE.md`, `modules/`). `.context/JOURNAL.md` is yours to write.

## Ship (when the user says push / ship / commit / pushi)
1. `git pull --rebase origin main` — conflict only in generated `.context/` files? keep any side, `git add` them, `git rebase --continue` (step 2 rewrites them). Any other conflict: stop and ask the user.
2. `python3 .context/tools/setup_ai_context.py . --refresh` (use `python` if `python3` is missing).
3. Add 2–3 lines at the top of "Sessions" in `.context/JOURNAL.md`: date · what changed · what the next agent must know.
4. `git add -A`, commit with a conventional message (`feat: …`, `fix: …`, `refactor: …`, `docs: …`), then `git push origin main`. The user wants `main`, not a new branch.
<!-- <<< AI_CONTEXT_MAP_RULE <<< -->
