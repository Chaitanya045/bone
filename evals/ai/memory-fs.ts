// Bruv-style filesystem memory: /memory/{values.md, notes/, scratch/}
// Uses just-bash's InMemoryFs hydrated from hostDir and flushed back after each command —
// the exact same pattern that runs cleanly inside Bone's Android Chromium V8 sandbox!

import { existsSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { dirname, join, relative, sep } from "node:path";
import { InMemoryFs } from "just-bash";

const DEFAULT_VALUES = `# Values & Preferences
(User preferences and standing rules go here. Never store passwords, card numbers, or 2FA codes.)
`;

export function ensureMemoryLayout(hostDir: string) {
  mkdirSync(join(hostDir, "notes"), { recursive: true });
  mkdirSync(join(hostDir, "scratch"), { recursive: true });
  const valuesPath = join(hostDir, "values.md");
  if (!existsSync(valuesPath)) {
    writeFileSync(valuesPath, DEFAULT_VALUES, "utf8");
  }
}

function walkFiles(dir: string, root: string): Array<{ rel: string; buf: Uint8Array }> {
  if (!existsSync(dir)) return [];
  const out: Array<{ rel: string; buf: Uint8Array }> = [];
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const full = join(dir, entry.name);
    if (entry.isDirectory()) {
      out.push(...walkFiles(full, root));
    } else if (entry.isFile()) {
      out.push({
        rel: relative(root, full).split(sep).join("/"),
        buf: new Uint8Array(readFileSync(full)),
      });
    }
  }
  return out;
}

export function createMemoryFs(hostDir: string): InMemoryFs {
  ensureMemoryLayout(hostDir);
  const initial: Record<string, string | Uint8Array> = {};
  for (const f of walkFiles(hostDir, hostDir)) {
    initial[`/memory/${f.rel}`] = f.buf;
  }
  const fs = new InMemoryFs(initial);
  fs.mkdirSync("/memory/notes", { recursive: true });
  fs.mkdirSync("/memory/scratch", { recursive: true });
  return fs;
}

/** Persists all files under /memory in the InMemoryFs back to hostDir on disk. */
export async function syncMemoryFsToDisk(fs: InMemoryFs, hostDir: string) {
  ensureMemoryLayout(hostDir);
  const seen = new Set<string>();
  const walk = async (vpath: string) => {
    let entries: string[];
    try {
      entries = await fs.readdir(vpath);
    } catch {
      return;
    }
    for (const name of entries) {
      const child = vpath === "/" ? `/${name}` : `${vpath}/${name}`;
      const st = await fs.stat(child);
      if (st.isDirectory) {
        await walk(child);
      } else if (st.isFile) {
        const rel = child.replace(/^\/memory\/?/, "");
        if (!rel) continue;
        seen.add(rel);
        const dest = join(hostDir, rel);
        mkdirSync(dirname(dest), { recursive: true });
        const bytes = await fs.readFileBuffer(child);
        writeFileSync(dest, bytes);
      }
    }
  };
  await walk("/memory");
  // Remove host files that were deleted in VFS (except scratch shots written externally)
  for (const f of walkFiles(hostDir, hostDir)) {
    if (!seen.has(f.rel) && !f.rel.startsWith("scratch/")) {
      rmSync(join(hostDir, f.rel), { force: true });
    }
  }
}

function listMarkdown(dir: string, root: string): string[] {
  if (!existsSync(dir)) return [];
  const out: string[] = [];
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const full = join(dir, entry.name);
    if (entry.isDirectory()) {
      if (entry.name === "scratch") continue;
      out.push(...listMarkdown(full, root));
    } else if (entry.name.endsWith(".md")) {
      out.push(relative(root, full).split(sep).join("/"));
    }
  }
  return out.sort();
}

/** Builds a compact startup index of /memory (inspired by bruv/src/notes.ts). */
export function buildMemoryIndex(hostDir: string): string {
  ensureMemoryLayout(hostDir);
  const files = listMarkdown(hostDir, hostDir);
  if (!files.length) return "/memory has no notes yet.";
  const lines = files.map((rel) => {
    const content = readFileSync(join(hostDir, rel), "utf8");
    const title = /^#\s+(.+)$/m.exec(content)?.[1]?.trim();
    return `- /memory/${rel}${title ? `: ${title}` : ""}`;
  });
  const values = readFileSync(join(hostDir, "values.md"), "utf8").trim();
  const inline = values && values.length <= 2048 ? `\n\n### Current /memory/values.md\n${values}` : "";
  return lines.join("\n") + inline;
}
