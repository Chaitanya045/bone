// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.ai.core;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Self-contained HTTP client for OpenCode Go and OpenRouter.
 *
 * <p>Uses only {@link HttpURLConnection} and {@code org.json} so the agent core stays completely
 * free of Chromium or third-party HTTP library dependencies.
 */
@NullMarked
public final class AiProviderClient {
    private static final String USER_AGENT = "Bone/1.0";
    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 90_000;

    private static final String OPENCODE_GO_MODELS_URL = "https://opencode.ai/zen/go/v1/models";
    private static final String OPENCODE_GO_OPENAI_BASE =
            "https://opencode.ai/inference/go/openai/v1";
    private static final String OPENCODE_GO_ANTHROPIC_BASE =
            "https://opencode.ai/inference/go/anthropic/v1";
    private static final String OPENROUTER_MODELS_URL = "https://openrouter.ai/api/v1/models";
    private static final String OPENROUTER_CHAT_URL =
            "https://openrouter.ai/api/v1/chat/completions";

    public static final class ModelInfo {
        public final String id;
        public final String name;
        public final String protocol; // "chat-completions" or "messages"
        public final String baseUrl;
        public final double inputPricePerMillion;
        public final boolean vision;
        public final boolean tools;

        public ModelInfo(
                String id,
                String name,
                String protocol,
                String baseUrl,
                double inputPricePerMillion,
                boolean vision,
                boolean tools) {
            this.id = id;
            this.name = name;
            this.protocol = protocol;
            this.baseUrl = baseUrl;
            this.inputPricePerMillion = inputPricePerMillion;
            this.vision = vision;
            this.tools = tools;
        }

        public String displayLabel() {
            String price =
                    inputPricePerMillion <= 0.0
                            ? "Free"
                            : String.format(Locale.ROOT, "$%.2f/M", inputPricePerMillion);
            return id + " (" + price + ")";
        }
    }

    public static final class ToolCall {
        public final String id;
        public final String name;
        public final String argumentsJson;

        public ToolCall(String id, String name, String argumentsJson) {
            this.id = id;
            this.name = name;
            this.argumentsJson = argumentsJson;
        }
    }

    public static final class ChatResponse {
        public final @Nullable String content;
        public final @Nullable String reasoningContent;
        public final List<ToolCall> toolCalls;
        public final JSONObject rawAssistantMessage;

        public ChatResponse(
                @Nullable String content,
                @Nullable String reasoningContent,
                List<ToolCall> toolCalls,
                JSONObject rawAssistantMessage) {
            this.content = content;
            this.reasoningContent = reasoningContent;
            this.toolCalls = toolCalls;
            this.rawAssistantMessage = rawAssistantMessage;
        }
    }

    private static final Map<String, List<ModelInfo>> sModelCache = new ConcurrentHashMap<>();
    private final AtomicReference<@Nullable HttpURLConnection> mActiveConn =
            new AtomicReference<>();

    public void cancelActive() {
        HttpURLConnection conn = mActiveConn.getAndSet(null);
        if (conn != null) {
            try {
                conn.disconnect();
            } catch (Throwable ignored) {
            }
        }
    }

    /** Fetches vision + tool-capable models from the provider (cached in memory per process). */
    public List<ModelInfo> fetchModels(String provider, boolean forceRefresh)
            throws IOException, JSONException {
        if (!forceRefresh) {
            List<ModelInfo> cached = sModelCache.get(provider);
            if (cached != null && !cached.isEmpty()) return cached;
        }
        List<ModelInfo> parsed =
                BoneAiPrefs.PROVIDER_OPENROUTER.equals(provider)
                        ? fetchOpenRouterModels()
                        : fetchOpenCodeGoModels();
        if (!parsed.isEmpty()) sModelCache.put(provider, parsed);
        return parsed;
    }

    private List<ModelInfo> fetchOpenCodeGoModels() throws IOException, JSONException {
        String raw = httpGet(OPENCODE_GO_MODELS_URL);
        JSONArray data = new JSONObject(raw).optJSONArray("data");
        List<ModelInfo> out = new ArrayList<>();
        if (data == null) return out;
        for (int i = 0; i < data.length(); i++) {
            JSONObject m = data.optJSONObject(i);
            if (m == null) continue;
            String id = m.optString("id", "");
            if (id.isEmpty()) continue;
            JSONObject mods = m.optJSONObject("modalities");
            JSONArray inputs = mods != null ? mods.optJSONArray("input") : null;
            boolean vision = false;
            if (inputs != null) {
                for (int j = 0; j < inputs.length(); j++) {
                    if (inputs.optString(j, "").contains("image")) {
                        vision = true;
                        break;
                    }
                }
            }
            JSONObject caps = m.optJSONObject("capabilities");
            JSONObject toolsObj = caps != null ? caps.optJSONObject("tools") : null;
            boolean tools = toolsObj != null && toolsObj.optBoolean("supported", false);
            if (!vision || !tools) continue;

            JSONObject api = m.optJSONObject("api");
            String protocol;
            String baseUrl;
            if (api != null && api.has("chat-completions")) {
                protocol = "chat-completions";
                baseUrl =
                        api.getJSONObject("chat-completions")
                                .optString("base_url", OPENCODE_GO_OPENAI_BASE);
            } else if (api != null && api.has("messages")) {
                protocol = "messages";
                baseUrl =
                        api.getJSONObject("messages")
                                .optString("base_url", OPENCODE_GO_ANTHROPIC_BASE);
            } else {
                continue;
            }

            double price = 0.0;
            JSONObject cost = m.optJSONObject("cost");
            if (cost != null) {
                JSONObject text = cost.optJSONObject("text");
                JSONObject in = text != null ? text.optJSONObject("input") : null;
                if (in != null) price = in.optDouble("price", 0.0);
            }
            out.add(
                    new ModelInfo(
                            id,
                            m.optString("name", id),
                            protocol,
                            baseUrl,
                            price,
                            true,
                            true));
        }
        Collections.sort(
                out,
                Comparator.comparingDouble((ModelInfo m) -> m.inputPricePerMillion)
                        .thenComparing(m -> m.id));
        return out;
    }

    private List<ModelInfo> fetchOpenRouterModels() throws IOException, JSONException {
        String raw = httpGet(OPENROUTER_MODELS_URL);
        JSONArray data = new JSONObject(raw).optJSONArray("data");
        List<ModelInfo> out = new ArrayList<>();
        if (data == null) return out;
        for (int i = 0; i < data.length(); i++) {
            JSONObject m = data.optJSONObject(i);
            if (m == null) continue;
            String id = m.optString("id", "");
            if (id.isEmpty()) continue;
            JSONObject arch = m.optJSONObject("architecture");
            JSONArray inMods = arch != null ? arch.optJSONArray("input_modalities") : null;
            boolean vision = false;
            if (inMods != null) {
                for (int j = 0; j < inMods.length(); j++) {
                    if ("image".equals(inMods.optString(j))) {
                        vision = true;
                        break;
                    }
                }
            }
            JSONArray supp = m.optJSONArray("supported_parameters");
            boolean tools = false;
            if (supp != null) {
                for (int j = 0; j < supp.length(); j++) {
                    if ("tools".equals(supp.optString(j))) {
                        tools = true;
                        break;
                    }
                }
            }
            if (!vision || !tools) continue;
            double price = 999.0;
            JSONObject pricing = m.optJSONObject("pricing");
            if (pricing != null) {
                try {
                    double p = Double.parseDouble(pricing.optString("prompt", "999"));
                    if (p >= 0) price = p * 1_000_000.0;
                } catch (NumberFormatException ignored) {
                }
            }
            out.add(
                    new ModelInfo(
                            id,
                            m.optString("name", id),
                            "chat-completions",
                            "https://openrouter.ai/api/v1",
                            price,
                            true,
                            true));
        }
        Collections.sort(
                out,
                Comparator.comparingDouble((ModelInfo m) -> m.inputPricePerMillion)
                        .thenComparing(m -> m.id));
        return out;
    }

    /** Sends one chat turn with OpenAI-format messages & tools, handling OpenCode Go protocol routing. */
    public ChatResponse complete(
            String provider,
            String apiKey,
            String modelId,
            String sessionId,
            JSONArray messages,
            JSONArray tools)
            throws IOException, JSONException {
        if (BoneAiPrefs.PROVIDER_OPENROUTER.equals(provider)) {
            return postOpenAiChat(
                    OPENROUTER_CHAT_URL,
                    provider,
                    apiKey,
                    modelId,
                    sessionId,
                    messages,
                    tools);
        }

        // Resolve OpenCode Go protocol from cached catalog (fallback: chat-completions or messages).
        String protocol = "chat-completions";
        String baseUrl = OPENCODE_GO_OPENAI_BASE;
        List<ModelInfo> cached = sModelCache.get(provider);
        if (cached == null) {
            try {
                cached = fetchModels(provider, false);
            } catch (Exception ignored) {
            }
        }
        if (cached != null) {
            for (ModelInfo info : cached) {
                if (info.id.equals(modelId)) {
                    protocol = info.protocol;
                    baseUrl = info.baseUrl;
                    break;
                }
            }
        } else if (modelId.startsWith("claude-") || modelId.startsWith("qwen")) {
            protocol = "messages";
            baseUrl = OPENCODE_GO_ANTHROPIC_BASE;
        }

        if ("messages".equals(protocol)) {
            return postAnthropicMessages(
                    baseUrl + "/messages", apiKey, modelId, sessionId, messages, tools);
        }
        return postOpenAiChat(
                baseUrl + "/chat/completions",
                provider,
                apiKey,
                modelId,
                sessionId,
                messages,
                tools);
    }

    private ChatResponse postOpenAiChat(
            String urlStr,
            String provider,
            String apiKey,
            String modelId,
            String sessionId,
            JSONArray messages,
            JSONArray tools)
            throws IOException, JSONException {
        JSONObject body = new JSONObject();
        body.put("model", modelId);
        body.put("messages", messages);
        body.put("tools", tools);
        body.put("tool_choice", "auto");
        body.put("max_tokens", 1200);

        String respText = httpPost(urlStr, provider, apiKey, sessionId, false, body.toString());
        JSONObject root = new JSONObject(respText);
        JSONArray choices = root.optJSONArray("choices");
        if (choices == null || choices.length() == 0) {
            throw new IOException("Empty response choices: " + truncate(respText, 240));
        }
        JSONObject msg = choices.getJSONObject(0).getJSONObject("message");
        String content = msg.isNull("content") ? null : msg.optString("content", null);
        String reasoning =
                msg.isNull("reasoning_content") ? null : msg.optString("reasoning_content", null);
        List<ToolCall> calls = new ArrayList<>();
        JSONArray tcArr = msg.optJSONArray("tool_calls");
        if (tcArr != null) {
            for (int i = 0; i < tcArr.length(); i++) {
                JSONObject tc = tcArr.getJSONObject(i);
                JSONObject fn = tc.getJSONObject("function");
                calls.add(
                        new ToolCall(
                                tc.optString("id", "call_" + i),
                                fn.getString("name"),
                                fn.optString("arguments", "{}")));
            }
        }
        return new ChatResponse(content, reasoning, calls, msg);
    }

    /** Translates OpenAI-format messages/tools to Anthropic Messages API for Claude/Qwen on Go. */
    private ChatResponse postAnthropicMessages(
            String urlStr,
            String apiKey,
            String modelId,
            String sessionId,
            JSONArray openAiMessages,
            JSONArray openAiTools)
            throws IOException, JSONException {
        String systemText = "";
        JSONArray antMsgs = new JSONArray();

        for (int i = 0; i < openAiMessages.length(); i++) {
            JSONObject m = openAiMessages.getJSONObject(i);
            String role = m.getString("role");
            if ("system".equals(role)) {
                systemText = m.optString("content", "");
                continue;
            }
            if ("user".equals(role)) {
                Object c = m.opt("content");
                JSONObject am = new JSONObject();
                am.put("role", "user");
                if (c instanceof JSONArray arr) {
                    JSONArray blocks = new JSONArray();
                    for (int j = 0; j < arr.length(); j++) {
                        JSONObject part = arr.getJSONObject(j);
                        String type = part.optString("type");
                        if ("text".equals(type)) {
                            blocks.put(
                                    new JSONObject()
                                            .put("type", "text")
                                            .put("text", part.optString("text", "")));
                        } else if ("image_url".equals(type)) {
                            String dataUrl = part.getJSONObject("image_url").optString("url", "");
                            int comma = dataUrl.indexOf(',');
                            if (comma > 0) {
                                String mime = "image/jpeg";
                                if (dataUrl.contains("image/png")) mime = "image/png";
                                String b64 = dataUrl.substring(comma + 1);
                                blocks.put(
                                        new JSONObject()
                                                .put("type", "image")
                                                .put(
                                                        "source",
                                                        new JSONObject()
                                                                .put("type", "base64")
                                                                .put("media_type", mime)
                                                                .put("data", b64)));
                            }
                        }
                    }
                    am.put("content", blocks);
                } else {
                    am.put("content", String.valueOf(c));
                }
                antMsgs.put(am);
            } else if ("assistant".equals(role)) {
                JSONArray blocks = new JSONArray();
                String text = m.isNull("content") ? "" : m.optString("content", "");
                if (!text.isEmpty()) {
                    blocks.put(new JSONObject().put("type", "text").put("text", text));
                }
                JSONArray tcs = m.optJSONArray("tool_calls");
                if (tcs != null) {
                    for (int j = 0; j < tcs.length(); j++) {
                        JSONObject tc = tcs.getJSONObject(j);
                        JSONObject fn = tc.getJSONObject("function");
                        JSONObject inputObj;
                        try {
                            inputObj = new JSONObject(fn.optString("arguments", "{}"));
                        } catch (JSONException e) {
                            inputObj = new JSONObject();
                        }
                        blocks.put(
                                new JSONObject()
                                        .put("type", "tool_use")
                                        .put("id", tc.getString("id"))
                                        .put("name", fn.getString("name"))
                                        .put("input", inputObj));
                    }
                }
                antMsgs.put(new JSONObject().put("role", "assistant").put("content", blocks));
            } else if ("tool".equals(role)) {
                JSONObject block =
                        new JSONObject()
                                .put("type", "tool_result")
                                .put("tool_use_id", m.getString("tool_call_id"))
                                .put("content", m.optString("content", ""));
                // Merge consecutive tool_result blocks into one user message.
                if (antMsgs.length() > 0) {
                    JSONObject prev = antMsgs.getJSONObject(antMsgs.length() - 1);
                    if ("user".equals(prev.optString("role"))
                            && prev.opt("content") instanceof JSONArray prevArr) {
                        prevArr.put(block);
                        continue;
                    }
                }
                antMsgs.put(
                        new JSONObject()
                                .put("role", "user")
                                .put("content", new JSONArray().put(block)));
            }
        }

        JSONArray antTools = new JSONArray();
        for (int i = 0; i < openAiTools.length(); i++) {
            JSONObject fn = openAiTools.getJSONObject(i).getJSONObject("function");
            antTools.put(
                    new JSONObject()
                            .put("name", fn.getString("name"))
                            .put("description", fn.optString("description", ""))
                            .put("input_schema", fn.getJSONObject("parameters")));
        }

        JSONObject body = new JSONObject();
        body.put("model", modelId);
        body.put("max_tokens", 1200);
        if (!systemText.isEmpty()) body.put("system", systemText);
        body.put("messages", antMsgs);
        body.put("tools", antTools);

        String respText =
                httpPost(
                        urlStr,
                        BoneAiPrefs.PROVIDER_OPENCODE_GO,
                        apiKey,
                        sessionId,
                        /* anthropic= */ true,
                        body.toString());
        JSONObject root = new JSONObject(respText);
        JSONArray blocks = root.optJSONArray("content");
        StringBuilder textOut = new StringBuilder();
        List<ToolCall> calls = new ArrayList<>();
        JSONArray openAiToolCalls = new JSONArray();
        if (blocks != null) {
            for (int i = 0; i < blocks.length(); i++) {
                JSONObject b = blocks.getJSONObject(i);
                String type = b.optString("type");
                if ("text".equals(type)) {
                    if (textOut.length() > 0) textOut.append('\n');
                    textOut.append(b.optString("text", ""));
                } else if ("tool_use".equals(type)) {
                    String id = b.optString("id", "toolu_" + i);
                    String name = b.getString("name");
                    String argsJson =
                            b.has("input") ? b.getJSONObject("input").toString() : "{}";
                    calls.add(new ToolCall(id, name, argsJson));
                    openAiToolCalls.put(
                            new JSONObject()
                                    .put("id", id)
                                    .put("type", "function")
                                    .put(
                                            "function",
                                            new JSONObject()
                                                    .put("name", name)
                                                    .put("arguments", argsJson)));
                }
            }
        }
        String content = textOut.length() > 0 ? textOut.toString() : null;
        JSONObject rawAssistant = new JSONObject().put("role", "assistant");
        rawAssistant.put("content", content != null ? content : JSONObject.NULL);
        if (openAiToolCalls.length() > 0) rawAssistant.put("tool_calls", openAiToolCalls);
        return new ChatResponse(content, null, calls, rawAssistant);
    }

    private String httpGet(String urlStr) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(20_000);
        conn.setRequestProperty("User-Agent", USER_AGENT);
        conn.setRequestProperty("Accept", "application/json");
        try {
            int code = conn.getResponseCode();
            String body = readStream(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            if (code >= 400) throw new IOException("HTTP " + code + ": " + truncate(body, 220));
            return body;
        } finally {
            conn.disconnect();
        }
    }

    private String httpPost(
            String urlStr,
            String provider,
            String apiKey,
            String sessionId,
            boolean anthropic,
            String jsonBody)
            throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        mActiveConn.set(conn);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("User-Agent", USER_AGENT);
        if (anthropic) {
            conn.setRequestProperty("x-api-key", apiKey);
            conn.setRequestProperty("anthropic-version", "2023-06-01");
        } else {
            conn.setRequestProperty("Authorization", "Bearer " + apiKey);
        }
        if (BoneAiPrefs.PROVIDER_OPENROUTER.equals(provider)) {
            conn.setRequestProperty("HTTP-Referer", "https://bone.browser");
            conn.setRequestProperty("X-Title", "Bone Browser");
        } else {
            conn.setRequestProperty("x-opencode-session", sessionId);
            conn.setRequestProperty(
                    "x-opencode-request", "req_" + UUID.randomUUID().toString().replace("-", ""));
        }
        try {
            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }
            int code = conn.getResponseCode();
            String body = readStream(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            if (code >= 400) {
                throw new IOException("HTTP " + code + ": " + truncate(body, 280));
            }
            return body;
        } finally {
            mActiveConn.compareAndSet(conn, null);
            conn.disconnect();
        }
    }

    private static String readStream(@Nullable InputStream in) throws IOException {
        if (in == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br =
                new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
