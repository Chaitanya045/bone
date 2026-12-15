// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.ai.core;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Self-contained single-session visual agent loop.
 *
 * <p>Uses three structured tools validated by Bone's eval suite:
 *
 * <ul>
 *   <li>{@code sh({ status, command })}: executes POSIX bash + {@code browser} CLI + {@code js} CLI
 *       inside the isolated {@code just-bash} sandbox mounted on {@code /memory/}.
 *   <li>{@code ask({ title, body, choices })}: yields control back to the user with a frosted modal
 *       (for logins, 2FA, CAPTCHAs, checkout/payment confirmation, or choices).
 *   <li>{@code done({ title, body })}: finishes the task and pops the final result modal.
 * </ul>
 */
@NullMarked
public final class AiAgentSession {
    private static final int MAX_STEPS = 20;
    private static final int MAX_OUTPUT_CHARS = 6000;
    private static final int MAX_RETAINED_IMAGES = 2;

    public interface Listener {
        void onStatus(String status, String subtext);

        void onCliLog(String command, String outputPreview, int exitCode);

        void onModal(SurfaceDriver.ModalRequest modal);

        void onError(String message);

        void onStopped();
    }

    private static final String SYSTEM_PROMPT_TEMPLATE =
            "You are Bone's built-in visual browser agent running on the user's Android phone.\n"
                    + "The user watches you act live on screen while the screen stays awake.\n\n"
                    + "## Values & Rules\n"
                    + "- Be direct, concise, and fast. Combine simple commands in one `sh` call"
                    + " when safe (e.g. `browser tap @e2 && browser wait 600 && browser snap`).\n"
                    + "- Your persistent private memory lives in `/memory/`:\n"
                    + "  - `/memory/values.md`: standing user preferences and rules (user's words"
                    + " come first).\n"
                    + "  - `/memory/notes/<topic>.md`: durable notes across sessions.\n"
                    + "  - `/memory/scratch/`: temporary task files.\n"
                    + "  - NEVER store passwords, payment card numbers, or 2FA codes in"
                    + " `/memory/`.\n"
                    + "  - Update `/memory/values.md` or `/memory/notes/` immediately when the user"
                    + " asks you to remember something, using single-quoted heredocs (`<< 'EOF'`).\n"
                    + "- Seeing the page:\n"
                    + "  - Use `browser snap` for interactive elements (`@e1`, `@e2`...) with"
                    + " bounding boxes `(x,y,w,h)` and visible text.\n"
                    + "  - Use `browser screenshot` whenever layout, colors, images, canvases, or"
                    + " visual state matter.\n"
                    + "- Yielding control:\n"
                    + "  - ALWAYS call `ask` BEFORE logging in, entering passwords, solving"
                    + " CAPTCHAs/2FA, clicking Pay/Buy/Checkout/Submit Payment, or taking"
                    + " irreversible actions. Never guess credentials or try to bypass"
                    + " logins/CAPTCHAs.\n"
                    + "- Finishing:\n"
                    + "  - Always end completed tasks with the `done` tool.\n\n"
                    + "## `browser` CLI (inside `sh`)\n"
                    + "- `browser state` — current URL, title, tab count, viewport\n"
                    + "- `browser snap [--all]` — interactive elements (@e1..) & page text\n"
                    + "- `browser screenshot` — attach live viewport image\n"
                    + "- `browser open <url>` | `browser newtab [url]` | `browser tabs` |"
                    + " `browser switch <id>`\n"
                    + "- `browser back` | `browser forward` | `browser reload`\n"
                    + "- `browser tap <@ref | x y>` — visual tap on element or viewport pixel\n"
                    + "- `browser type <@ref> <text> [--submit]` — type into input\n"
                    + "- `browser press <Enter|Escape|Tab|Backspace>`\n"
                    + "- `browser scroll <up|down|left|right> [px]`\n"
                    + "- `browser wait <ms | --text \"...\" | --selector \"...\">`\n"
                    + "- `browser js <expr>` — evaluate JS in active page\n"
                    + "- Standard Unix commands (`cat`, `grep`, `jq`, `sed`, `awk`, `ls`, `echo`,"
                    + " pipes `|`, redirects `>`) and `js -e \"<expr>\"` are available.\n\n"
                    + "## Memory at Session Start\n";

    private final SurfaceDriver mDriver;
    private final AiSandboxExecutor mSandbox;
    private final AiMemoryStore mMemory;
    private final AiProviderClient mClient;
    private final String mProvider;
    private final String mApiKey;
    private final String mModel;
    private final Listener mListener;
    private final String mSessionId =
            "ses_bone_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean mCancelled = new AtomicBoolean(false);
    private final AtomicBoolean mRunning = new AtomicBoolean(false);
    private final JSONArray mMessages = new JSONArray();
    private final JSONArray mTools;

    public AiAgentSession(
            SurfaceDriver driver,
            AiSandboxExecutor sandbox,
            AiMemoryStore memory,
            String provider,
            String apiKey,
            String model,
            Listener listener) {
        mDriver = driver;
        mSandbox = sandbox;
        mMemory = memory;
        mClient = new AiProviderClient();
        mProvider = provider;
        mApiKey = apiKey;
        mModel = model;
        mListener = listener;
        mTools = buildToolsSchema();
        try {
            String systemPrompt = SYSTEM_PROMPT_TEMPLATE + mMemory.buildPromptMemorySection();
            mMessages.put(new JSONObject().put("role", "system").put("content", systemPrompt));
        } catch (JSONException ignored) {
        }
    }

    public boolean isRunning() {
        return mRunning.get();
    }

    public void runPrompt(String userPrompt) {
        if (!mRunning.compareAndSet(false, true)) return;
        mCancelled.set(false);
        mExecutor.execute(() -> executeLoop(userPrompt));
    }

    public void cancel() {
        mCancelled.set(true);
        mClient.cancelActive();
    }

    public void destroy() {
        cancel();
        mExecutor.shutdownNow();
    }

    private void executeLoop(String userPrompt) {
        try {
            mListener.onStatus("Inspecting current page…", mModel);
            SurfaceDriver.SurfaceState st = mDriver.getState();
            String contextLine =
                    "\n\n[Current tab: "
                            + st.url
                            + " | title: \""
                            + st.title
                            + "\" | tabs: "
                            + st.tabCount
                            + " | viewport: "
                            + st.viewportWidth
                            + "x"
                            + st.viewportHeight
                            + "]";
            mMessages.put(
                    new JSONObject().put("role", "user").put("content", userPrompt + contextLine));

            for (int step = 1; step <= MAX_STEPS; step++) {
                if (mCancelled.get()) {
                    mRunning.set(false);
                    mListener.onStopped();
                    return;
                }
                if (step == MAX_STEPS - 2) {
                    mMessages.put(
                            new JSONObject()
                                    .put("role", "user")
                                    .put(
                                            "content",
                                            "[System note: 2 steps remaining; wrap up with `done`"
                                                    + " or `ask`.]"));
                }

                pruneOldScreenshots();
                mListener.onStatus(step == 1 ? "Thinking…" : "Planning next step…", mModel);
                AiProviderClient.ChatResponse resp =
                        mClient.complete(
                                mProvider, mApiKey, mModel, mSessionId, mMessages, mTools);

                if (mCancelled.get()) {
                    mRunning.set(false);
                    mListener.onStopped();
                    return;
                }

                mMessages.put(resp.rawAssistantMessage);

                if (resp.toolCalls.isEmpty()) {
                    String body = resp.content != null ? resp.content.trim() : "Task finished.";
                    mRunning.set(false);
                    mListener.onModal(
                            new SurfaceDriver.ModalRequest(
                                    SurfaceDriver.ModalRequest.KIND_DONE,
                                    "Done",
                                    body,
                                    new ArrayList<>()));
                    return;
                }

                for (AiProviderClient.ToolCall tc : resp.toolCalls) {
                    if (mCancelled.get()) {
                        mRunning.set(false);
                        mListener.onStopped();
                        return;
                    }
                    JSONObject args;
                    try {
                        args = new JSONObject(tc.argumentsJson);
                    } catch (JSONException e) {
                        args = new JSONObject();
                    }

                    if ("ask".equals(tc.name) || "done".equals(tc.name)) {
                        boolean isAsk = "ask".equals(tc.name);
                        String title =
                                args.optString("title", isAsk ? "Your input needed" : "Done");
                        String body = args.optString("body", "");
                        List<String> choices = new ArrayList<>();
                        JSONArray ch = args.optJSONArray("choices");
                        if (ch != null) {
                            for (int i = 0; i < ch.length(); i++) {
                                String s = ch.optString(i, "").trim();
                                if (!s.isEmpty()) choices.add(s);
                            }
                        }
                        mMessages.put(
                                new JSONObject()
                                        .put("role", "tool")
                                        .put("tool_call_id", tc.id)
                                        .put("content", "Modal shown (" + tc.name + "): " + title));
                        mListener.onCliLog(tc.name + "(" + title + ")", preview(body), 0);
                        mRunning.set(false);
                        mListener.onModal(
                                new SurfaceDriver.ModalRequest(
                                        isAsk
                                                ? SurfaceDriver.ModalRequest.KIND_ASK
                                                : SurfaceDriver.ModalRequest.KIND_DONE,
                                        title,
                                        body,
                                        choices));
                        return;
                    }

                    // Default: `sh` tool
                    String status = args.optString("status", "Working…");
                    String command = args.optString("command", "");
                    mListener.onStatus(status, preview(command));
                    AiSandboxExecutor.ExecResult res = mSandbox.exec(command);

                    StringBuilder combined = new StringBuilder();
                    if (!res.stdout.isEmpty()) combined.append(res.stdout);
                    if (!res.stderr.isEmpty()) {
                        if (combined.length() > 0) combined.append('\n');
                        combined.append("STDERR:\n").append(res.stderr);
                    }
                    String textOut = combined.toString().trim();
                    if (textOut.isEmpty()) textOut = "(no output)";
                    if (textOut.length() > MAX_OUTPUT_CHARS) {
                        textOut = textOut.substring(0, MAX_OUTPUT_CHARS) + "\n…[truncated]";
                    }

                    mListener.onCliLog(command, preview(textOut), res.exitCode);
                    mMessages.put(
                            new JSONObject()
                                    .put("role", "tool")
                                    .put("tool_call_id", tc.id)
                                    .put("content", "exit=" + res.exitCode + "\n" + textOut));

                    if (res.screenshot != null) {
                        JSONArray parts = new JSONArray();
                        parts.put(
                                new JSONObject()
                                        .put("type", "text")
                                        .put(
                                                "text",
                                                "Live viewport screenshot ("
                                                        + res.screenshot.width
                                                        + "x"
                                                        + res.screenshot.height
                                                        + "):"));
                        parts.put(
                                new JSONObject()
                                        .put("type", "image_url")
                                        .put(
                                                "image_url",
                                                new JSONObject()
                                                        .put(
                                                                "url",
                                                                "data:"
                                                                        + res.screenshot.mimeType
                                                                        + ";base64,"
                                                                        + res.screenshot.base64)));
                        mMessages.put(new JSONObject().put("role", "user").put("content", parts));
                    }

                    if (res.modal != null) {
                        mRunning.set(false);
                        mListener.onModal(res.modal);
                        return;
                    }
                }
            }

            mRunning.set(false);
            mListener.onModal(
                    new SurfaceDriver.ModalRequest(
                            SurfaceDriver.ModalRequest.KIND_ASK,
                            "Paused after " + MAX_STEPS + " steps",
                            "I hit the per-turn step limit. Tap Follow up to keep going.",
                            new ArrayList<>()));
        } catch (Exception e) {
            mRunning.set(false);
            if (mCancelled.get()) {
                mListener.onStopped();
            } else {
                String msg = e.getMessage();
                mListener.onError(msg != null && !msg.isEmpty() ? msg : e.getClass().getSimpleName());
            }
        }
    }

    private void pruneOldScreenshots() {
        int seen = 0;
        for (int i = mMessages.length() - 1; i >= 0; i--) {
            JSONObject m = mMessages.optJSONObject(i);
            if (m == null || !"user".equals(m.optString("role"))) continue;
            JSONArray parts = m.optJSONArray("content");
            if (parts == null) continue;
            boolean hasImg = false;
            for (int j = 0; j < parts.length(); j++) {
                JSONObject p = parts.optJSONObject(j);
                if (p != null && "image_url".equals(p.optString("type"))) {
                    hasImg = true;
                    break;
                }
            }
            if (hasImg) {
                seen++;
                if (seen > MAX_RETAINED_IMAGES) {
                    try {
                        mMessages.put(
                                i,
                                new JSONObject()
                                        .put("role", "user")
                                        .put("content", "[Earlier screenshot pruned]"));
                    } catch (JSONException ignored) {
                    }
                }
            }
        }
    }

    private static JSONArray buildToolsSchema() {
        JSONArray tools = new JSONArray();
        try {
            tools.put(
                    new JSONObject()
                            .put("type", "function")
                            .put(
                                    "function",
                                    new JSONObject()
                                            .put("name", "sh")
                                            .put(
                                                    "description",
                                                    "Run a bash command or pipeline in the isolated"
                                                            + " just-bash sandbox mounted on"
                                                            + " /memory/ with `browser` and `js`"
                                                            + " CLIs.")
                                            .put(
                                                    "parameters",
                                                    new JSONObject()
                                                            .put("type", "object")
                                                            .put(
                                                                    "properties",
                                                                    new JSONObject()
                                                                            .put(
                                                                                    "status",
                                                                                    new JSONObject()
                                                                                            .put(
                                                                                                    "type",
                                                                                                    "string")
                                                                                            .put(
                                                                                                    "description",
                                                                                                    "Short"
                                                                                                        + " plain-English"
                                                                                                        + " status"
                                                                                                        + " (3-7"
                                                                                                        + " words)"
                                                                                                        + " shown"
                                                                                                        + " in"
                                                                                                        + " Bone's"
                                                                                                        + " floating"
                                                                                                        + " pill."))
                                                                            .put(
                                                                                    "command",
                                                                                    new JSONObject()
                                                                                            .put(
                                                                                                    "type",
                                                                                                    "string")
                                                                                            .put(
                                                                                                    "description",
                                                                                                    "Bash"
                                                                                                        + " command"
                                                                                                        + " or"
                                                                                                        + " pipeline"
                                                                                                        + " to"
                                                                                                        + " execute.")))
                                                            .put(
                                                                    "required",
                                                                    new JSONArray()
                                                                            .put("status")
                                                                            .put("command")))));
            tools.put(
                    new JSONObject()
                            .put("type", "function")
                            .put(
                                    "function",
                                    new JSONObject()
                                            .put("name", "ask")
                                            .put(
                                                    "description",
                                                    "Stop executing, yield control back to the"
                                                            + " user, and pop up a modal asking for"
                                                            + " user action (sign-in, payment"
                                                            + " confirmation, CAPTCHA/2FA, or"
                                                            + " choice).")
                                            .put(
                                                    "parameters",
                                                    new JSONObject()
                                                            .put("type", "object")
                                                            .put(
                                                                    "properties",
                                                                    new JSONObject()
                                                                            .put(
                                                                                    "title",
                                                                                    new JSONObject()
                                                                                            .put(
                                                                                                    "type",
                                                                                                    "string"))
                                                                            .put(
                                                                                    "body",
                                                                                    new JSONObject()
                                                                                            .put(
                                                                                                    "type",
                                                                                                    "string"))
                                                                            .put(
                                                                                    "choices",
                                                                                    new JSONObject()
                                                                                            .put(
                                                                                                    "type",
                                                                                                    "array")
                                                                                            .put(
                                                                                                    "items",
                                                                                                    new JSONObject()
                                                                                                            .put(
                                                                                                                    "type",
                                                                                                                    "string"))))
                                                            .put(
                                                                    "required",
                                                                    new JSONArray()
                                                                            .put("title")
                                                                            .put("body")))));
            tools.put(
                    new JSONObject()
                            .put("type", "function")
                            .put(
                                    "function",
                                    new JSONObject()
                                            .put("name", "done")
                                            .put(
                                                    "description",
                                                    "Finish the task, yield control back to the"
                                                            + " user, and pop up the final result"
                                                            + " modal.")
                                            .put(
                                                    "parameters",
                                                    new JSONObject()
                                                            .put("type", "object")
                                                            .put(
                                                                    "properties",
                                                                    new JSONObject()
                                                                            .put(
                                                                                    "title",
                                                                                    new JSONObject()
                                                                                            .put(
                                                                                                    "type",
                                                                                                    "string"))
                                                                            .put(
                                                                                    "body",
                                                                                    new JSONObject()
                                                                                            .put(
                                                                                                    "type",
                                                                                                    "string")))
                                                            .put(
                                                                    "required",
                                                                    new JSONArray()
                                                                            .put("title")
                                                                            .put("body")))));
        } catch (JSONException ignored) {
        }
        return tools;
    }

    private static String preview(@Nullable String s) {
        if (s == null) return "";
        String oneLine = s.replace('\n', ' ').replaceAll("\\s+", " ").trim();
        return oneLine.length() <= 140 ? oneLine : oneLine.substring(0, 140) + "…";
    }
}
