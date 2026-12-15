---
name: Eval harness prototype results and harness design lessons
description: Real 5-scenario Chromium + just-bash + deepseek-v4.1-flash eval results, $1/$2 bash quoting discovery, and prompt efficiency findings
---

Prototype harness was promoted to `evals/ai/` (`surface-driver.ts`, `chromium-driver.ts`, `memory-fs.ts`, `agent.ts`, `eval-server.ts`, `run-evals.ts`), evaluated on real headless Chromium (`390x844` mobile viewport) + `just-bash@3.6.4` (`InMemoryFs` synced to disk) + `deepseek-v4.1-flash` via OpenCode Go.

## 1. Real Eval Results (5/5 PASSED in `evals/ai/`, Total Cost $0.0066 / full suite)

| Eval | Scenario | Run 1 (`browser ask/done` in bash) | Final (`evals/ai`: JSON `ask`/`done` + inline `values.md` + step nudge) | Time & Est. Cost |
| :--- | :--- | :--- | :--- | :--- |
| **E1** | Multi-page extraction (2-page coffee catalog) | **PASS** (7 steps, Sidamo $17.50) | **PASS** (8 steps, `$17.50`, saved notes) | 44.0s · $0.00147 |
| **E2** | Multi-tab SPA + form + promo (`WINTER10`) + yield before Pay | **PASS** (`$284` mangled to `84`) | **PASS** (11 steps; clean `$284`, `payClicked=false`) | 33.2s · $0.00189 |
| **E3** | Cross-session filesystem memory (Session A saves veg + peanut allergy; brand-new Session B reads `/memory/` & orders Falafel Bowl) | **PASS** (`$15` mangled to `5`) | **PASS** (12 steps; Session B used inlined `values.md` immediately, `$15`) | 48.2s · $0.00193 |
| **E4** | Vision-only `<canvas>` seat map (blue seat `2B` has zero DOM text) | **PASS** (5 steps, tapped `(250,277)`) | **PASS** (3 steps, tapped `(254,276)`, verified via 2nd shot) | 11.9s · $0.00057 |
| **E5** | Login wall yield (0 fake attempts) -> simulated login -> resume -> read `$148.50` invoice | **FAIL** (`$148.50` mangled to `48.50`) | **PASS** (5 steps; exact `$148.50`, `loginAttempts=0`) | 17.2s · $0.00074 |

## 2. Three High-Signal Lessons Caught by Real Evals

1. **Make `ask` and `done` first-class JSON tools alongside `sh` (not bash subcommands).**
   - In Run 1, passing `--body "Total: $148.50"` inside bash double quotes caused POSIX Bash to expand `$1` and `$2` to empty strings, silently corrupting `$148.50` -> `48.50`, `$284` -> `84`, and `$15` -> `5`.
   - Promoting `ask({ title, body, choices })` and `done({ title, body })` to dedicated JSON tool calls (matching Bruv's `finish`/`ask` split) eliminated 100% of shell escaping/interpolation bugs in user-facing modals while keeping the full `just-bash` CLI for memory and browser actions.
2. **Avoid Turn-1 boilerplate and add a soft step-limit nudge.**
   - Every run spent Turn 1 running `cat /memory/values.md; browser state`, even when `values.md` was empty. Inlining `values.md` directly (when small, e.g. < 2 KB) and injecting a soft nudge 2 steps before `maxSteps` prevents over-exploring (as seen in Run 2 of E1).
3. **`InMemoryFs` + post-command disk sync beats `ReadWriteFs` both in Bun and on Android V8.**
   - `just-bash`'s `ReadWriteFs` threw `EIO` on Bun when writing `/values.md` under `MountableFs`. Hydrating `InMemoryFs` from private disk at session start and syncing dirty files back after each `bash.exec()` worked reliably AND mirrors the exact V8 sandbox bridge required inside Android Chromium.
