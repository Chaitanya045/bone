// Self-contained Bone AI Agent Core
// Decoupled from Chromium via SurfaceDriver. Uses just-bash mounted on /memory/
// and exposes a single `sh` tool with `browser` + `js` + 60+ Unix commands.

import { writeFileSync } from "node:fs";
import { join } from "node:path";
import crypto from "node:crypto";
import { Bash, defineCommand, type InMemoryFs } from "just-bash";
import { buildMemoryIndex, createMemoryFs, syncMemoryFsToDisk } from "./memory-fs";
import type { ScreenshotResult, SurfaceDriver, SurfaceModal } from "./surface-driver";

export interface ProviderConfig {
  provider: "opencode-go" | "opencode-zen" | "openrouter";
  apiKey: string;
  model: string;
  baseUrl?: string;
}

export interface AgentTurnLog {
  step: number;
  status: string;
  command: string;
  exitCode: number;
  outputPreview: string;
}

export interface AgentRunResult {
  outcome: "done" | "ask" | "max_steps" | "error";
  modal?: SurfaceModal;
  finalText?: string;
  steps: AgentTurnLog[];
  usage: { promptTokens: number; completionTokens: number; totalTokens: number; estCostUsd: number };
  elapsedMs: number;
}

const SYSTEM_PROMPT = `You are Bone's built-in visual browser agent running on the user's Android phone.
The user watches you act live on screen while the screen stays awake.

## Values & Rules
- Be direct, fast, and reliable. Combine simple commands in one \`sh\` call when safe (e.g. \`cat /memory/values.md && browser snap\`).
- Your private persistent memory lives in \`/memory/\` (mounted on app-private storage):
  - \`/memory/values.md\`: standing user preferences & rules (user's words come first).
  - \`/memory/notes/<topic>.md\`: durable facts or findings you want to remember across sessions.
  - \`/memory/scratch/\`: temporary task files.
  - NEVER store passwords, payment card details, or 2FA codes in \`/memory/\`.
  - Read relevant memory files before acting when preferences or prior notes might apply; update memory immediately when the user tells you to remember something.
- Seeing the page:
  - Use \`browser snap\` to get compact interactive elements (\`@e1\`, \`@e2\`, ...) with bounding boxes \`(x,y,w,h)\` and visible text.
  - Use \`browser screenshot\` whenever layout, colors, images, canvases, or visual ambiguity matter — the screenshot is attached directly for you to see.
- Yielding control:
  - ALWAYS stop and call the \`ask\` tool BEFORE entering passwords, logging in, solving CAPTCHAs/2FA, clicking Pay/Buy/Checkout/Submit Payment, or taking irreversible actions. Never guess credentials or try to bypass logins/CAPTCHAs.
- Finishing:
  - End EVERY completed task by calling the \`done\` tool so a clean result modal is shown and control returns to the user.

## \`browser\` CLI Reference (inside \`sh\`)
- \`browser state\` — current URL, title, tab count, viewport
- \`browser snap [--all]\` — interactive elements (@e1, @e2...) with coords & page text
- \`browser screenshot\` — capture live viewport image so you can see it visually
- \`browser open <url>\` | \`browser newtab [url]\` | \`browser tabs\` | \`browser switch <id>\`
- \`browser back\` | \`browser forward\` | \`browser reload\`
- \`browser tap <@ref | x y>\` — visual tap on an element ref or viewport (x, y) pixel
- \`browser type <@ref> <text> [--submit]\` — type into an input field
- \`browser press <Enter|Escape|Tab|Backspace>\`
- \`browser scroll <up|down|left|right> [px]\`
- \`browser wait <ms | --text "..." | --selector "...">\`
- \`browser js <expr>\` — evaluate JS expression in the active page
- Standard Unix tools (\`cat\`, \`grep\`, \`jq\`, \`sed\`, \`awk\`, \`ls\`, \`echo\`, pipes \`|\`, redirects \`>\`) and \`js -e "<expr>"\` are available in the sandbox.
- Prefer single-quoted heredocs (\`<< 'EOF'\`) when writing markdown notes containing \`$\` prices.

## Memory Index at Session Start
{{MEMORY_INDEX}}`;

function parseFlagArgs(args: string[]) {
  const flags: Record<string, string[]> = {};
  const positional: string[] = [];
  for (let i = 0; i < args.length; i++) {
    const a = args[i];
    if (a.startsWith("--")) {
      const key = a.slice(2);
      if (key === "all" || key === "submit" || key === "clear") {
        flags[key] = ["true"];
      } else if (key === "choices") {
        const vals: string[] = [];
        while (i + 1 < args.length && !args[i + 1].startsWith("--")) {
          vals.push(args[++i]);
        }
        flags[key] = vals;
      } else if (i + 1 < args.length) {
        flags[key] = [...(flags[key] ?? []), args[++i]];
      } else {
        flags[key] = ["true"];
      }
    } else {
      positional.push(a);
    }
  }
  return { flags, positional };
}

function formatSnapshot(snap: Awaited<ReturnType<SurfaceDriver["snapshot"]>>): string {
  const header = `URL: ${snap.url}\nTitle: ${snap.title}\nViewport: ${snap.viewport.width}x${snap.viewport.height} (scrollY=${snap.viewport.scrollY}/${snap.viewport.scrollHeight})`;
  const els = snap.elements
    .map((e) => {
      const extras = [
        e.value ? `val=${JSON.stringify(e.value)}` : "",
        e.checked !== undefined ? `checked=${e.checked}` : "",
        e.disabled ? "disabled" : "",
      ]
        .filter(Boolean)
        .join(" ");
      return `${e.ref} [${e.role}] "${e.text}" (${e.rect.x},${e.rect.y},${e.rect.w}x${e.rect.h})${extras ? " " + extras : ""}`;
    })
    .join("\n");
  return `${header}\n\nInteractive Elements (${snap.elements.length}):\n${els || "(none)"}\n\nVisible Text:\n${snap.textSummary}`;
}

export class BoneAgentSession {
  private messages: Array<Record<string, unknown>> = [];
  private readonly sessionId = "ses_bone_" + crypto.randomBytes(8).toString("hex");
  private shotCounter = 0;
  private pendingScreenshot: ScreenshotResult | null = null;
  private pendingModal: SurfaceModal | null = null;
  private bash: Bash;
  private memFs: InMemoryFs;

  constructor(
    private readonly driver: SurfaceDriver,
    private readonly memoryDir: string,
    private readonly provider: ProviderConfig,
  ) {
    const fs = createMemoryFs(memoryDir);
    this.memFs = fs;
    const browserCmd = defineCommand("browser", async (args) => {
      try {
        const sub = args[0];
        const rest = args.slice(1);
        const { flags, positional } = parseFlagArgs(rest);

        switch (sub) {
          case "state": {
            const st = await this.driver.getState();
            return { stdout: JSON.stringify(st, null, 2) + "\n", stderr: "", exitCode: 0 };
          }
          case "snap": {
            const snap = await this.driver.snapshot({ all: Boolean(flags.all) });
            return { stdout: formatSnapshot(snap) + "\n", stderr: "", exitCode: 0 };
          }
          case "screenshot": {
            const shot = await this.driver.screenshot();
            this.shotCounter++;
            const fname = `shot-${String(this.shotCounter).padStart(2, "0")}.jpg`;
            writeFileSync(join(this.memoryDir, "scratch", fname), Buffer.from(shot.base64, "base64"));
            this.pendingScreenshot = shot;
            return {
              stdout: `Screenshot captured (${shot.width}x${shot.height}, saved to /memory/scratch/${fname}). Image attached below.\n`,
              stderr: "",
              exitCode: 0,
            };
          }
          case "open": {
            const url = positional[0];
            if (!url) return { stdout: "", stderr: "Usage: browser open <url>\n", exitCode: 1 };
            const out = await this.driver.openUrl!(url);
            return { stdout: out + "\n", stderr: "", exitCode: 0 };
          }
          case "newtab": {
            const out = await this.driver.newTab!(positional[0]);
            return { stdout: out + "\n", stderr: "", exitCode: 0 };
          }
          case "tabs": {
            const tabs = await this.driver.listTabs!();
            const out = tabs.map((t) => `${t.active ? "*" : " "} #${t.id} ${t.url} — ${t.title}`).join("\n");
            return { stdout: out + "\n", stderr: "", exitCode: 0 };
          }
          case "switch": {
            const id = Number(positional[0]);
            if (!Number.isFinite(id)) return { stdout: "", stderr: "Usage: browser switch <tab_id>\n", exitCode: 1 };
            const out = await this.driver.switchTab!(id);
            return { stdout: out + "\n", stderr: "", exitCode: 0 };
          }
          case "back":
            return { stdout: (await this.driver.back!()) + "\n", stderr: "", exitCode: 0 };
          case "forward":
            return { stdout: (await this.driver.forward!()) + "\n", stderr: "", exitCode: 0 };
          case "reload":
            return { stdout: (await this.driver.reload!()) + "\n", stderr: "", exitCode: 0 };
          case "tap": {
            if (positional.length === 1 && positional[0].startsWith("@")) {
              const out = await this.driver.tapRef(positional[0]);
              return { stdout: out + "\n", stderr: "", exitCode: 0 };
            }
            if (positional.length >= 2) {
              const x = Number(positional[0]);
              const y = Number(positional[1]);
              if (Number.isFinite(x) && Number.isFinite(y)) {
                const out = await this.driver.tapPoint(x, y);
                return { stdout: out + "\n", stderr: "", exitCode: 0 };
              }
            }
            return { stdout: "", stderr: "Usage: browser tap <@ref | x y>\n", exitCode: 1 };
          }
          case "type": {
            const ref = positional[0];
            const text = positional.slice(1).join(" ");
            if (!ref || !text) return { stdout: "", stderr: "Usage: browser type <@ref> <text> [--submit]\n", exitCode: 1 };
            const out = await this.driver.typeInto(ref, text, { submit: Boolean(flags.submit) });
            return { stdout: out + "\n", stderr: "", exitCode: 0 };
          }
          case "press": {
            const key = positional[0];
            if (!key) return { stdout: "", stderr: "Usage: browser press <key>\n", exitCode: 1 };
            return { stdout: (await this.driver.pressKey(key)) + "\n", stderr: "", exitCode: 0 };
          }
          case "scroll": {
            const dir = (positional[0] || "down") as "up" | "down" | "left" | "right";
            const px = positional[1] ? Number(positional[1]) : 450;
            return { stdout: (await this.driver.scroll(dir, px)) + "\n", stderr: "", exitCode: 0 };
          }
          case "wait": {
            const ms = positional[0] ? Number(positional[0]) : undefined;
            const out = await this.driver.wait({
              ms: Number.isFinite(ms) ? ms : undefined,
              text: flags.text?.[0],
              selector: flags.selector?.[0],
            });
            return { stdout: out + "\n", stderr: "", exitCode: 0 };
          }
          case "js": {
            const expr = positional.join(" ");
            if (!expr) return { stdout: "", stderr: "Usage: browser js <expression>\n", exitCode: 1 };
            const out = await this.driver.evalJs!(expr);
            return { stdout: out + "\n", stderr: "", exitCode: 0 };
          }
          case "ask":
          case "done": {
            const title = flags.title?.[0] || positional[0] || (sub === "ask" ? "Your input needed" : "Done");
            const body = flags.body?.[0] || positional.slice(1).join(" ") || "";
            this.pendingModal = {
              kind: sub,
              title,
              body,
              choices: flags.choices,
            };
            return { stdout: `Modal queued (${sub}): ${title}\n`, stderr: "", exitCode: 0 };
          }
          default:
            return {
              stdout: "",
              stderr: `Unknown browser subcommand: ${sub || "(none)"}\n`,
              exitCode: 1,
            };
        }
      } catch (err) {
        return { stdout: "", stderr: `browser error: ${(err as Error).message}\n`, exitCode: 1 };
      }
    });

    const jsCmd = defineCommand("js", async (args) => {
      try {
        const code = args[0] === "-e" ? args.slice(1).join(" ") : args.join(" ");
        if (!code) return { stdout: "", stderr: "Usage: js -e <expression>\n", exitCode: 1 };
        const fn = new Function(`"use strict"; return (${code});`);
        const val = fn();
        return {
          stdout: (typeof val === "string" ? val : JSON.stringify(val, null, 2)) + "\n",
          stderr: "",
          exitCode: 0,
        };
      } catch (err) {
        return { stdout: "", stderr: `js error: ${(err as Error).message}\n`, exitCode: 1 };
      }
    });

    this.bash = new Bash({
      fs,
      cwd: "/memory",
      customCommands: [browserCmd, jsCmd],
    });

    const sys = SYSTEM_PROMPT.replace("{{MEMORY_INDEX}}", buildMemoryIndex(memoryDir));
    this.messages.push({ role: "system", content: sys });
  }

  private resolveEndpoint(): { url: string; headers: Record<string, string> } {
    if (this.provider.provider === "openrouter") {
      return {
        url: `${this.provider.baseUrl || "https://openrouter.ai/api/v1"}/chat/completions`,
        headers: {
          Authorization: `Bearer ${this.provider.apiKey}`,
          "Content-Type": "application/json",
          "HTTP-Referer": "https://bone.browser",
          "X-Title": "Bone Browser",
          "User-Agent": "Bone/1.0",
        },
      };
    }
    const base =
      this.provider.baseUrl ||
      (this.provider.provider === "opencode-go"
        ? "https://opencode.ai/inference/go/openai/v1"
        : "https://opencode.ai/inference/openai/v1");
    return {
      url: `${base}/chat/completions`,
      headers: {
        Authorization: `Bearer ${this.provider.apiKey}`,
        "Content-Type": "application/json",
        "User-Agent": "Bone/1.0",
        "x-opencode-session": this.sessionId,
        "x-opencode-request": "req_" + crypto.randomBytes(6).toString("hex"),
      },
    };
  }

  /** Keep only the latest 2 screenshots in message history so token cost stays tiny. */
  private pruneOldScreenshots() {
    let seen = 0;
    for (let i = this.messages.length - 1; i >= 0; i--) {
      const m = this.messages[i];
      if (m.role === "user" && Array.isArray(m.content)) {
        const hasImg = (m.content as Array<{ type?: string }>).some((p) => p.type === "image_url");
        if (hasImg) {
          seen++;
          if (seen > 2) {
            this.messages[i] = { role: "user", content: "[Earlier screenshot pruned from context]" };
          }
        }
      }
    }
  }

  async run(userPrompt: string, maxSteps = 12): Promise<AgentRunResult> {
    const t0 = performance.now();
    const state = await this.driver.getState();
    this.messages.push({
      role: "user",
      content: `${userPrompt}\n\n[Current tab: ${state.url} | title: "${state.title}" | tabs: ${state.tabCount} | viewport: ${state.viewport.w}x${state.viewport.h}]`,
    });

    const steps: AgentTurnLog[] = [];
    const usage = { promptTokens: 0, completionTokens: 0, totalTokens: 0, estCostUsd: 0 };

    const tools = [
      {
        type: "function",
        function: {
          name: "sh",
          description:
            "Execute a shell command in the isolated just-bash sandbox mounted on /memory/ with the `browser` CLI and `js` CLI.",
          parameters: {
            type: "object",
            properties: {
              status: {
                type: "string",
                description: "Short plain-English status shown in Bone's floating pill (3-7 words).",
              },
              command: {
                type: "string",
                description: "Bash command or pipeline to run.",
              },
            },
            required: ["status", "command"],
          },
        },
      },
      {
        type: "function",
        function: {
          name: "ask",
          description:
            "Stop executing, yield control back to the user, and pop up a modal asking the user to take action (e.g. sign in, confirm payment, solve CAPTCHA, or choose).",
          parameters: {
            type: "object",
            properties: {
              title: { type: "string", description: "Short modal headline." },
              body: { type: "string", description: "Clear explanation of what you did and what you need from the user." },
              choices: {
                type: "array",
                items: { type: "string" },
                description: "Optional quick-reply choice buttons.",
              },
            },
            required: ["title", "body"],
          },
        },
      },
      {
        type: "function",
        function: {
          name: "done",
          description:
            "Finish the task, yield control back to the user, and pop up the final result modal.",
          parameters: {
            type: "object",
            properties: {
              title: { type: "string", description: "Short result headline." },
              body: { type: "string", description: "Concise summary of the result or actions taken." },
            },
            required: ["title", "body"],
          },
        },
      },
    ];

    for (let step = 1; step <= maxSteps; step++) {
      if (step === maxSteps - 1) {
        this.messages.push({
          role: "user",
          content: "[System note: 2 steps remaining; wrap up now with `done` or `ask`.]",
        });
      }
      this.pruneOldScreenshots();
      const { url, headers } = this.resolveEndpoint();
      const resp = await fetch(url, {
        method: "POST",
        headers,
        signal: AbortSignal.timeout(45_000),
        body: JSON.stringify({
          model: this.provider.model,
          messages: this.messages,
          tools,
          tool_choice: "auto",
          max_tokens: 1024,
        }),
      });

      if (!resp.ok) {
        const errText = await resp.text();
        return {
          outcome: "error",
          finalText: `HTTP ${resp.status}: ${errText.slice(0, 300)}`,
          steps,
          usage,
          elapsedMs: Math.round(performance.now() - t0),
        };
      }

      const data = (await resp.json()) as {
        choices: Array<{
          message: {
            role: string;
            content?: string | null;
            reasoning_content?: string | null;
            tool_calls?: Array<{
              id: string;
              type: string;
              function: { name: string; arguments: string };
            }>;
          };
        }>;
        usage?: { prompt_tokens?: number; completion_tokens?: number; total_tokens?: number; opencode?: { list_cost?: number } };
      };

      if (data.usage) {
        usage.promptTokens += data.usage.prompt_tokens ?? 0;
        usage.completionTokens += data.usage.completion_tokens ?? 0;
        usage.totalTokens += data.usage.total_tokens ?? 0;
        usage.estCostUsd += data.usage.opencode?.list_cost ?? 0;
      }

      const msg = data.choices[0].message;
      this.messages.push(msg);

      const toolCalls = msg.tool_calls;
      if (!toolCalls || toolCalls.length === 0) {
        // Model replied with plain text without calling browser done — treat as done
        return {
          outcome: "done",
          modal: { kind: "done", title: "Done", body: msg.content || "" },
          finalText: msg.content || "",
          steps,
          usage,
          elapsedMs: Math.round(performance.now() - t0),
        };
      }

      for (const tc of toolCalls) {
        const fnName = tc.function.name;
        let parsed: Record<string, unknown> = {};
        try {
          parsed = JSON.parse(tc.function.arguments || "{}");
        } catch {
          parsed = {};
        }

        if (fnName === "ask" || fnName === "done") {
          const modal: SurfaceModal = {
            kind: fnName,
            title: String(parsed.title || (fnName === "ask" ? "Your input needed" : "Done")),
            body: String(parsed.body || ""),
            choices: Array.isArray(parsed.choices) ? parsed.choices.map(String) : undefined,
          };
          steps.push({
            step,
            status: fnName === "ask" ? "Yielding to user" : "Done",
            command: `${fnName}(${JSON.stringify(modal.title)})`,
            exitCode: 0,
            outputPreview: modal.body.slice(0, 200),
          });
          this.messages.push({
            role: "tool",
            tool_call_id: tc.id,
            content: `Modal shown (${fnName}): ${modal.title}`,
          });
          return {
            outcome: modal.kind,
            modal,
            finalText: `${modal.title}\n${modal.body}`,
            steps,
            usage,
            elapsedMs: Math.round(performance.now() - t0),
          };
        }

        const status = String(parsed.status || "Working…");
        const command = String(parsed.command || tc.function.arguments || "");

        const res = await this.bash.exec(command);
        await syncMemoryFsToDisk(this.memFs, this.memoryDir);
        const combined = [res.stdout, res.stderr ? `STDERR:\n${res.stderr}` : ""].filter(Boolean).join("\n").trim();
        const clipped = combined.slice(0, 6000) || "(no output)";

        steps.push({
          step,
          status,
          command,
          exitCode: res.exitCode,
          outputPreview: clipped.slice(0, 200),
        });

        this.messages.push({
          role: "tool",
          tool_call_id: tc.id,
          content: `exit=${res.exitCode}\n${clipped}`,
        });

        if (this.pendingScreenshot) {
          const shot = this.pendingScreenshot;
          this.pendingScreenshot = null;
          this.messages.push({
            role: "user",
            content: [
              { type: "text", text: `Live viewport screenshot (${shot.width}x${shot.height}):` },
              { type: "image_url", image_url: { url: `data:${shot.mimeType};base64,${shot.base64}` } },
            ],
          });
        }

        if (this.pendingModal) {
          const modal = this.pendingModal;
          this.pendingModal = null;
          return {
            outcome: modal.kind,
            modal,
            finalText: `${modal.title}\n${modal.body}`,
            steps,
            usage,
            elapsedMs: Math.round(performance.now() - t0),
          };
        }
      }
    }

    return {
      outcome: "max_steps",
      finalText: "Reached max steps without calling browser done/ask",
      steps,
      usage,
      elapsedMs: Math.round(performance.now() - t0),
    };
  }
}
