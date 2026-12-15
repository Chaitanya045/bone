---
name: OpenCode (Zen / Go) and OpenRouter API findings
description: Verified live endpoints, required headers, multi-protocol model routing, and cheap/free vision+tool models
---

All endpoints and headers below were verified with live HTTP probes on 2026-12-14.

## 1. OpenCode (Zen and Go)

- **Dynamic model catalogs (public, no auth required):**
  - Zen (pay-as-you-go + free tier): `GET https://opencode.ai/zen/v1/models` (128 models)
  - Go (flat-fee subscription lane): `GET https://opencode.ai/zen/go/v1/models`
- **CRITICAL header requirements (discovered live):**
  - **Custom `User-Agent` required:** Default generic HTTP clients (e.g. `Python-urllib`) get `HTTP 403` from WAF. Always send `User-Agent: Bone/1.0`.
  - **`x-opencode-session` REQUIRED on OpenCode Go:** Omitting it fails with `HTTP 400 MissingSessionID`. Generate one stable session ID (`ses_bone_<hex>`) per agent session and send it on every turn (also improves prompt cache hit rate). Also send `x-opencode-request: req_<hex>` per request.
- **Single API key UX:**
  - Users can have one OpenCode Console API key field in Settings -> AI, paired with a clean `Go` / `Zen` lane toggle (because Go routes to `/inference/go/...` and Zen routes to `/inference/...`, and rotated/separate keys only authenticate on their active workspace lane).
- **Multi-protocol routing from `/models`:**
  - OpenCode does **not** route all models through `/chat/completions`. Each model entry in `/models` advertises `recommended_api` and `api.<proto>.base_url`:
    - `chat-completions`: `https://opencode.ai/inference/{go/}openai/v1` (DeepSeek, MiMo, GLM, Kimi, MiniMax)
    - `messages` (Anthropic): `https://opencode.ai/inference/{go/}anthropic/v1` (Claude, Qwen)
    - `responses` (OpenAI): `https://opencode.ai/inference/{go/}openai/v1` (GPT, subq, muse)
    - `generate-content` / `interactions` (Google): `https://opencode.ai/inference/{go/}google/v1beta` (Gemini)
  - Filter model picker to `modalities.input` containing an `image/*` type AND `capabilities.tools.supported == true`.
- **Strong cheap/free vision + tool models verified on OpenCode:**
  - `deepseek-v4.1-flash` (Go: `$0.15/M` in, `$0.003/M` cached, `$0.60/M` out; Zen: `$0.12/M` in; 1M context, vision + tools + reasoning).
  - `mimo-v2.6-flash` (Go: `$0.14/M` in; Zen also offers `mimo-v2.6-flash-free` and `deepseek-v4.1-flash-free` at `$0` subject to free-tier limits).
  - `claude-haiku-5-5` (`$0.10/M` in, Anthropic `messages`).

## 2. OpenRouter

- **Model catalog:** `GET https://openrouter.ai/api/v1/models` (466 models; 152 vision+tool models <= `$0.60/M` input).
- **Unified protocol:** All models route through OpenAI-compatible `POST https://openrouter.ai/api/v1/chat/completions` with `Authorization: Bearer <key>`, `HTTP-Referer: https://bone.browser`, `X-Title: Bone Browser`.
- **Strong cheap/free vision + tool models on OpenRouter:**
  - `deepseek/deepseek-v4.1-flash` (`$0.05/$0.48`), `~deepseek/deepseek-flash-latest` (`$0.026/$0.26`)
  - `qwen/qwen3.7-flash` (`$0.03/$0.13`), `qwen/qwen4-35b-a3b` (`$0.024/$0.144`)
  - Free tier: `google/gemma-4-31b-it:free`, `google/gemma-4-26b-a4b-it:free`, `openrouter/free`

## 3. Image attachment convention

- In OpenAI Chat Completions, attach `browser screenshot` images in a follow-up `user` message (`type: "image_url"`, JPEG data URL) right after the `tool` result message, and prune screenshots older than the last 2 turns so context and cost stay small.
