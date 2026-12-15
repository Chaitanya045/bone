// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.ai.core;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Contract for executing shell commands inside the agent's sandbox, plus the shared {@code browser}
 * CLI command dispatcher used by both the {@code just-bash} V8 sandbox and the lightweight Java
 * fallback shell.
 */
@NullMarked
public interface AiSandboxExecutor {
    final class ExecResult {
        public final String stdout;
        public final String stderr;
        public final int exitCode;
        public final SurfaceDriver.@Nullable ScreenshotData screenshot;
        public final SurfaceDriver.@Nullable ModalRequest modal;

        public ExecResult(
                String stdout,
                String stderr,
                int exitCode,
                SurfaceDriver.@Nullable ScreenshotData screenshot,
                SurfaceDriver.@Nullable ModalRequest modal) {
            this.stdout = stdout;
            this.stderr = stderr;
            this.exitCode = exitCode;
            this.screenshot = screenshot;
            this.modal = modal;
        }

        public static ExecResult ok(String stdout) {
            return new ExecResult(stdout, "", 0, null, null);
        }

        public static ExecResult err(String stderr, int code) {
            return new ExecResult("", stderr, code, null, null);
        }
    }

    ExecResult exec(String command) throws Exception;

    void destroy();

    /**
     * Dispatches {@code browser <subcommand> [args...]} against any {@link SurfaceDriver}.
     * Shared across sandbox backends so command semantics stay identical.
     */
    final class BrowserCli {
        private BrowserCli() {}

        public static ExecResult dispatch(
                SurfaceDriver driver, List<String> args) {
            if (args.isEmpty()) {
                return ExecResult.err("Usage: browser <state|snap|screenshot|open|newtab|tabs|switch|back|forward|reload|tap|type|press|scroll|wait|js>\n", 1);
            }
            String sub = args.get(0);
            List<String> rest = args.subList(1, args.size());
            boolean flagAll = false;
            boolean flagSubmit = false;
            String flagText = null;
            String flagSelector = null;
            List<String> pos = new ArrayList<>();
            for (int i = 0; i < rest.size(); i++) {
                String a = rest.get(i);
                if ("--all".equals(a)) {
                    flagAll = true;
                } else if ("--submit".equals(a)) {
                    flagSubmit = true;
                } else if ("--text".equals(a) && i + 1 < rest.size()) {
                    flagText = rest.get(++i);
                } else if ("--selector".equals(a) && i + 1 < rest.size()) {
                    flagSelector = rest.get(++i);
                } else if (!a.startsWith("--")) {
                    pos.add(a);
                }
            }

            try {
                switch (sub) {
                    case "state": {
                        SurfaceDriver.SurfaceState st = driver.getState();
                        JSONObject j = new JSONObject();
                        j.put("url", st.url);
                        j.put("title", st.title);
                        j.put("tabCount", st.tabCount);
                        j.put("viewport", st.viewportWidth + "x" + st.viewportHeight);
                        return ExecResult.ok(j.toString(2) + "\n");
                    }
                    case "snap": {
                        SurfaceDriver.Snapshot snap = driver.snapshot(flagAll);
                        return ExecResult.ok(formatSnapshot(snap) + "\n");
                    }
                    case "screenshot": {
                        SurfaceDriver.ScreenshotData shot = driver.screenshot();
                        String loc =
                                shot.savedPath != null
                                        ? ", saved to " + shot.savedPath
                                        : "";
                        return new ExecResult(
                                "Screenshot captured ("
                                        + shot.width
                                        + "x"
                                        + shot.height
                                        + loc
                                        + "). Image attached below.\n",
                                "",
                                0,
                                shot,
                                null);
                    }
                    case "open": {
                        if (pos.isEmpty()) return ExecResult.err("Usage: browser open <url>\n", 1);
                        return ExecResult.ok(driver.openUrl(pos.get(0)) + "\n");
                    }
                    case "newtab": {
                        String u = pos.isEmpty() ? null : pos.get(0);
                        return ExecResult.ok(driver.newTab(u) + "\n");
                    }
                    case "tabs": {
                        List<SurfaceDriver.TabInfo> tabs = driver.listTabs();
                        StringBuilder sb = new StringBuilder();
                        for (SurfaceDriver.TabInfo t : tabs) {
                            sb.append(t.active ? "* " : "  ")
                                    .append('#')
                                    .append(t.id)
                                    .append(' ')
                                    .append(t.url)
                                    .append(" — ")
                                    .append(t.title)
                                    .append('\n');
                        }
                        return ExecResult.ok(sb.toString());
                    }
                    case "switch": {
                        if (pos.isEmpty()) return ExecResult.err("Usage: browser switch <id>\n", 1);
                        return ExecResult.ok(driver.switchTab(Integer.parseInt(pos.get(0))) + "\n");
                    }
                    case "back":
                        return ExecResult.ok(driver.back() + "\n");
                    case "forward":
                        return ExecResult.ok(driver.forward() + "\n");
                    case "reload":
                        return ExecResult.ok(driver.reload() + "\n");
                    case "tap": {
                        if (pos.size() == 1 && pos.get(0).startsWith("@")) {
                            return ExecResult.ok(driver.tapRef(pos.get(0)) + "\n");
                        }
                        if (pos.size() >= 2) {
                            int x = (int) Math.round(Double.parseDouble(pos.get(0)));
                            int y = (int) Math.round(Double.parseDouble(pos.get(1)));
                            return ExecResult.ok(driver.tapPoint(x, y) + "\n");
                        }
                        return ExecResult.err("Usage: browser tap <@ref | x y>\n", 1);
                    }
                    case "type": {
                        if (pos.size() < 2) {
                            return ExecResult.err(
                                    "Usage: browser type <@ref> <text> [--submit]\n", 1);
                        }
                        String ref = pos.get(0);
                        String text = joinFrom(pos, 1);
                        return ExecResult.ok(driver.typeInto(ref, text, flagSubmit) + "\n");
                    }
                    case "press": {
                        if (pos.isEmpty()) return ExecResult.err("Usage: browser press <key>\n", 1);
                        return ExecResult.ok(driver.pressKey(pos.get(0)) + "\n");
                    }
                    case "scroll": {
                        String dir = pos.isEmpty() ? "down" : pos.get(0);
                        int px = pos.size() >= 2 ? Integer.parseInt(pos.get(1)) : 450;
                        return ExecResult.ok(driver.scroll(dir, px) + "\n");
                    }
                    case "wait": {
                        int ms = 500;
                        if (!pos.isEmpty()) {
                            try {
                                ms = Integer.parseInt(pos.get(0));
                            } catch (NumberFormatException ignored) {
                            }
                        }
                        return ExecResult.ok(driver.waitFor(ms, flagText, flagSelector) + "\n");
                    }
                    case "js": {
                        if (pos.isEmpty()) return ExecResult.err("Usage: browser js <expr>\n", 1);
                        return ExecResult.ok(driver.evalJs(joinFrom(pos, 0)) + "\n");
                    }
                    default:
                        return ExecResult.err("Unknown browser subcommand: " + sub + "\n", 1);
                }
            } catch (Exception e) {
                return ExecResult.err("browser error: " + e.getMessage() + "\n", 1);
            }
        }

        private static String joinFrom(List<String> list, int start) {
            StringBuilder sb = new StringBuilder();
            for (int i = start; i < list.size(); i++) {
                if (i > start) sb.append(' ');
                sb.append(list.get(i));
            }
            return sb.toString();
        }

        public static String formatSnapshot(SurfaceDriver.Snapshot snap) {
            StringBuilder sb = new StringBuilder();
            sb.append("URL: ").append(snap.url).append('\n');
            sb.append("Title: ").append(snap.title).append('\n');
            sb.append("Viewport: ")
                    .append(snap.viewportWidth)
                    .append('x')
                    .append(snap.viewportHeight)
                    .append(" (scrollY=")
                    .append(snap.scrollY)
                    .append('/')
                    .append(snap.scrollHeight)
                    .append(")\n\nInteractive Elements (")
                    .append(snap.elements.size())
                    .append("):\n");
            if (snap.elements.isEmpty()) {
                sb.append("(none)\n");
            } else {
                for (SurfaceDriver.ElementInfo e : snap.elements) {
                    sb.append(e.ref)
                            .append(" [")
                            .append(e.role)
                            .append("] \"")
                            .append(e.text)
                            .append("\" (")
                            .append(e.x)
                            .append(',')
                            .append(e.y)
                            .append(',')
                            .append(e.w)
                            .append('x')
                            .append(e.h)
                            .append(')');
                    if (e.value != null && !e.value.isEmpty()) {
                        sb.append(" val=").append(JSONObject.quote(e.value));
                    }
                    if (e.checked != null) sb.append(" checked=").append(e.checked);
                    if (e.disabled) sb.append(" disabled");
                    sb.append('\n');
                }
            }
            sb.append("\nVisible Text:\n").append(snap.textSummary);
            return sb.toString();
        }
    }

    /** Minimal pure-Java fallback shell if the V8 {@code just-bash} sandbox is unavailable. */
    final class FallbackShell implements AiSandboxExecutor {
        private final SurfaceDriver mDriver;
        private final AiMemoryStore mMemory;

        public FallbackShell(SurfaceDriver driver, AiMemoryStore memory) {
            mDriver = driver;
            mMemory = memory;
        }

        @Override
        public ExecResult exec(String command) {
            List<String> tokens = tokenize(command.trim());
            if (tokens.isEmpty()) return ExecResult.ok("");
            String cmd = tokens.get(0);
            if ("browser".equals(cmd)) {
                return BrowserCli.dispatch(mDriver, tokens.subList(1, tokens.size()));
            }
            if ("ls".equals(cmd)) {
                StringBuilder sb = new StringBuilder();
                for (AiMemoryStore.MemoryEntry e : mMemory.listFiles(true)) {
                    sb.append("/memory/").append(e.relativePath).append('\n');
                }
                return ExecResult.ok(sb.toString());
            }
            if ("cat".equals(cmd) && tokens.size() >= 2) {
                try {
                    return ExecResult.ok(mMemory.readText(tokens.get(1)));
                } catch (IOException e) {
                    return ExecResult.err(e.getMessage() + "\n", 1);
                }
            }
            return ExecResult.err("Fallback shell supports browser, ls, cat only.\n", 127);
        }

        @Override
        public void destroy() {}

        private static List<String> tokenize(String s) {
            List<String> out = new ArrayList<>();
            StringBuilder cur = new StringBuilder();
            boolean inSingle = false;
            boolean inDouble = false;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '\'' && !inDouble) {
                    inSingle = !inSingle;
                } else if (c == '"' && !inSingle) {
                    inDouble = !inDouble;
                } else if (Character.isWhitespace(c) && !inSingle && !inDouble) {
                    if (cur.length() > 0) {
                        out.add(cur.toString());
                        cur.setLength(0);
                    }
                } else {
                    cur.append(c);
                }
            }
            if (cur.length() > 0) out.add(cur.toString());
            return out;
        }
    }
}
