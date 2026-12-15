// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.ai.core;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;

import java.util.List;

/**
 * Generic visual surface control contract.
 *
 * <p>Decouples Bone's AI agent core from Chromium so the same session loop, sandbox, providers, and
 * memory store can later drive a standalone Android OS-control app (AccessibilityService) or
 * desktop headless driver.
 */
@NullMarked
public interface SurfaceDriver {
    final class SurfaceState {
        public final String url;
        public final String title;
        public final int tabCount;
        public final int viewportWidth;
        public final int viewportHeight;

        public SurfaceState(
                String url, String title, int tabCount, int viewportWidth, int viewportHeight) {
            this.url = url;
            this.title = title;
            this.tabCount = tabCount;
            this.viewportWidth = viewportWidth;
            this.viewportHeight = viewportHeight;
        }
    }

    final class ElementInfo {
        public final String ref;
        public final String role;
        public final String text;
        public final @Nullable String value;
        public final @Nullable Boolean checked;
        public final boolean disabled;
        public final int x;
        public final int y;
        public final int w;
        public final int h;

        public ElementInfo(
                String ref,
                String role,
                String text,
                @Nullable String value,
                @Nullable Boolean checked,
                boolean disabled,
                int x,
                int y,
                int w,
                int h) {
            this.ref = ref;
            this.role = role;
            this.text = text;
            this.value = value;
            this.checked = checked;
            this.disabled = disabled;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }
    }

    final class Snapshot {
        public final String url;
        public final String title;
        public final int viewportWidth;
        public final int viewportHeight;
        public final int scrollY;
        public final int scrollHeight;
        public final List<ElementInfo> elements;
        public final String textSummary;

        public Snapshot(
                String url,
                String title,
                int viewportWidth,
                int viewportHeight,
                int scrollY,
                int scrollHeight,
                List<ElementInfo> elements,
                String textSummary) {
            this.url = url;
            this.title = title;
            this.viewportWidth = viewportWidth;
            this.viewportHeight = viewportHeight;
            this.scrollY = scrollY;
            this.scrollHeight = scrollHeight;
            this.elements = elements;
            this.textSummary = textSummary;
        }
    }

    final class ScreenshotData {
        public final String mimeType;
        public final String base64;
        public final int width;
        public final int height;
        public final @Nullable String savedPath;

        public ScreenshotData(
                String mimeType,
                String base64,
                int width,
                int height,
                @Nullable String savedPath) {
            this.mimeType = mimeType;
            this.base64 = base64;
            this.width = width;
            this.height = height;
            this.savedPath = savedPath;
        }
    }

    final class TabInfo {
        public final int id;
        public final boolean active;
        public final String title;
        public final String url;

        public TabInfo(int id, boolean active, String title, String url) {
            this.id = id;
            this.active = active;
            this.title = title;
            this.url = url;
        }
    }

    final class ModalRequest {
        public static final int KIND_ASK = 0;
        public static final int KIND_DONE = 1;

        public final int kind;
        public final String title;
        public final String body;
        public final List<String> choices;

        public ModalRequest(int kind, String title, String body, List<String> choices) {
            this.kind = kind;
            this.title = title;
            this.body = body;
            this.choices = choices;
        }
    }

    SurfaceState getState() throws Exception;

    Snapshot snapshot(boolean includeAll) throws Exception;

    ScreenshotData screenshot() throws Exception;

    String tapRef(String ref) throws Exception;

    String tapPoint(int x, int y) throws Exception;

    String typeInto(String ref, String text, boolean submit) throws Exception;

    String pressKey(String key) throws Exception;

    String scroll(String direction, int amountPx) throws Exception;

    String waitFor(int ms, @Nullable String text, @Nullable String selector) throws Exception;

    // Browser-specific extensions (optional for future non-browser drivers).
    String openUrl(String url) throws Exception;

    String newTab(@Nullable String url) throws Exception;

    List<TabInfo> listTabs() throws Exception;

    String switchTab(int index1Based) throws Exception;

    String back() throws Exception;

    String forward() throws Exception;

    String reload() throws Exception;

    String evalJs(String expression) throws Exception;
}
