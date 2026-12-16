// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import org.jni_zero.JNINamespace;
import org.jni_zero.NativeMethods;

import org.chromium.build.annotations.NullMarked;
import org.chromium.chrome.browser.layouts.scene_layer.SceneLayer;
import org.chromium.chrome.browser.tab_ui.TabContentManager;

/**
 * The compositor side of Bone's card switcher: draws any number of tabs as rounded, scaled cards
 * on a solid background. Each card shows the tab's live content when it has one (the current
 * tab) and its cached thumbnail otherwise. Native code: //bone/android/switcher.
 *
 * <p>Each frame the layout calls {@link #beginFrame}, then {@link #putCard} once per visible card
 * in drawing order (last on top), then {@link #endFrame}, which drops the cards not put.
 */
@JNINamespace("bone")
@NullMarked
class BoneSwitcherSceneLayer extends SceneLayer {
    private long mNativePtr;

    BoneSwitcherSceneLayer(TabContentManager tabContentManager) {
        BoneSwitcherSceneLayerJni.get().setTabContentManager(mNativePtr, tabContentManager);
    }

    void beginFrame(int backgroundColor) {
        BoneSwitcherSceneLayerJni.get().beginFrame(mNativePtr, backgroundColor);
    }

    /**
     * Places one card. Position and size are in px in the compositor's coordinates; {@code scaleX}
     * and {@code scaleY} shrink the page ({@code width} x {@code height}, unscaled) about its top
     * left corner (supporting 2D horizontal foreshortening for the fanned deck), {@code radius} is
     * the on-screen corner radius, and {@code dimAlpha} darkens background cards in depth order.
     */
    void putCard(
            int tabId,
            boolean canUseLiveLayer,
            boolean hasContent,
            int cardColor,
            float x,
            float y,
            float width,
            float height,
            float scaleX,
            float scaleY,
            float radius,
            float alpha,
            float dimAlpha) {
        BoneSwitcherSceneLayerJni.get()
                .putCard(
                        mNativePtr,
                        tabId,
                        canUseLiveLayer,
                        hasContent,
                        cardColor,
                        x,
                        y,
                        width,
                        height,
                        scaleX,
                        scaleY,
                        radius,
                        alpha,
                        dimAlpha);
    }

    void endFrame() {
        BoneSwitcherSceneLayerJni.get().endFrame(mNativePtr);
    }

    @Override
    protected void initializeNative() {
        if (mNativePtr == 0) {
            mNativePtr = BoneSwitcherSceneLayerJni.get().init(this);
        }
        assert mNativePtr != 0;
    }

    @Override
    public void destroy() {
        super.destroy();
        mNativePtr = 0;
    }

    @NativeMethods
    interface Natives {
        long init(BoneSwitcherSceneLayer self);

        void setTabContentManager(
                long nativeBoneSwitcherSceneLayer, TabContentManager tabContentManager);

        void beginFrame(long nativeBoneSwitcherSceneLayer, int backgroundColor);

        void putCard(
                long nativeBoneSwitcherSceneLayer,
                int tabId,
                boolean canUseLiveLayer,
                boolean hasContent,
                int cardColor,
                float x,
                float y,
                float width,
                float height,
                float scaleX,
                float scaleY,
                float radius,
                float alpha,
                float dimAlpha);

        void endFrame(long nativeBoneSwitcherSceneLayer);
    }
}
