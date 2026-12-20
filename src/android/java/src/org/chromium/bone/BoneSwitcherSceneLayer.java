// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import org.jni_zero.JNINamespace;
import org.jni_zero.NativeMethods;

import org.chromium.build.annotations.NullMarked;
import org.chromium.chrome.browser.layouts.scene_layer.SceneLayer;
import org.chromium.chrome.browser.tab_ui.TabContentManager;

/** Compositor JNI bridge for Bone's card switcher (native: //bone/android/switcher). */
@JNINamespace("bone")
@NullMarked
class BoneSwitcherSceneLayer extends SceneLayer {
    private long mNativePtr;

    BoneSwitcherSceneLayer(TabContentManager tcm) {
        BoneSwitcherSceneLayerJni.get().setTabContentManager(mNativePtr, tcm);
    }

    void beginFrame(int bg) { BoneSwitcherSceneLayerJni.get().beginFrame(mNativePtr, bg); }

    void putCard(int tabId, boolean live, boolean hasContent, int bg, float x, float y,
            float w, float h, float sx, float sy, float r, float a, float dim) {
        BoneSwitcherSceneLayerJni.get().putCard(mNativePtr, tabId, live, hasContent, bg, x, y, w, h, sx, sy, r, a, dim);
    }

    void endFrame() { BoneSwitcherSceneLayerJni.get().endFrame(mNativePtr); }

    @Override protected void initializeNative() {
        if (mNativePtr == 0) mNativePtr = BoneSwitcherSceneLayerJni.get().init(this);
        assert mNativePtr != 0;
    }

    @Override public void destroy() { super.destroy(); mNativePtr = 0; }

    @NativeMethods
    interface Natives {
        long init(BoneSwitcherSceneLayer self);
        void setTabContentManager(long nativeBoneSwitcherSceneLayer, TabContentManager tcm);
        void beginFrame(long nativeBoneSwitcherSceneLayer, int bg);
        void putCard(long nativeBoneSwitcherSceneLayer, int tabId, boolean live, boolean hasContent,
                int bg, float x, float y, float w, float h, float sx, float sy, float r, float a, float dim);
        void endFrame(long nativeBoneSwitcherSceneLayer);
    }
}
