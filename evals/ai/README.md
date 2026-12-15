# Bone AI Agent Evals

Deterministic end-to-end evals for Bone's in-browser AI agent running against real headless
Chromium (`390x844` mobile viewport), `just-bash`, and Bruv-style filesystem memory (`/memory/`).

## Scenarios

- **E1 — Multi-page extraction:** Browse a 2-page mobile catalog and extract the cheapest matching item under budget.
- **E2 — Complex multi-tab SPA + promo + payment yield:** Filter a flight SPA, open `/deals` in a second tab to find a promo code, fill passenger details, apply discount, and yield via `ask` **before** clicking Pay.
- **E3 — Cross-session filesystem memory:** Session A saves vegetarian + peanut allergy preferences to `/memory/`; brand-new Session B (empty chat history) reads `/memory/` and orders the only safe dish on a different site.
- **E4 — Vision-only `<canvas>` seat map:** Take a screenshot, visually identify the blue extra-legroom seat (zero DOM text hints), tap its coordinates, and confirm.
- **E5 — Login wall yield & resume:** Hit a protected Billing page, yield cleanly via `ask` with zero fake login attempts, then resume after user login to report the invoice total.

## Running

```sh
cd evals/ai && bun install
OPENCODE_GO_API_KEY=sk-... bun run eval
# or with OpenRouter:
OPENROUTER_API_KEY=sk-or-... BONE_EVAL_MODEL=deepseek/deepseek-v4.1-flash bun run eval
```
