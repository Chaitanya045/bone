// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.ai.ui;

import android.os.Handler;
import android.os.Looper;
import android.view.View;

import org.chromium.bone.ai.browser.BoneAiSandboxWebContents;
import org.chromium.bone.ai.browser.BoneBrowserDriver;
import org.chromium.bone.ai.core.AiAgentSession;
import org.chromium.bone.ai.core.AiMemoryStore;
import org.chromium.bone.ai.core.AiSandboxExecutor;
import org.chromium.bone.ai.core.BoneAiPrefs;
import org.chromium.bone.ai.core.SurfaceDriver;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.browser.app.ChromeActivity;
import org.chromium.chrome.browser.profiles.Profile;
import org.chromium.chrome.browser.settings.SettingsNavigationFactory;
import org.chromium.chrome.browser.tab.Tab;
import org.chromium.chrome.browser.ui.messages.snackbar.Snackbar;
import org.chromium.chrome.browser.ui.messages.snackbar.SnackbarManager.SnackbarController;
import org.chromium.ui.base.Clipboard;

/**
 * Coordinates one active AI agent session inside a {@link ChromeActivity}:
 * composer sheet, live visual overlay, {@code just-bash} sandbox, PiP background running, and
 * yield/done modals.
 */
@NullMarked
public final class BoneAiController {
    public interface ChromeHost {
        void setDockHiddenForAi(boolean hidden);
    }

    private final ChromeActivity mActivity;
    private final ChromeHost mChromeHost;
    private final AiMemoryStore mMemory;
    private final Handler mUi = new Handler(Looper.getMainLooper());
    private final @Nullable BoneAiOverlayView mOverlay;
    private final BoneAiPipController mPip;

    private @Nullable BoneAiComposerSheet mComposer;
    private @Nullable BoneAiModalSheet mModal;
    private @Nullable AiSandboxExecutor mSandbox;
    private @Nullable AiAgentSession mSession;
    private SurfaceDriver.@Nullable ModalRequest mPendingPipModal;
    private boolean mHasPausedSession;

    public BoneAiController(
            ChromeActivity activity, View overlayAnchor, ChromeHost chromeHost) {
        mActivity = activity;
        mChromeHost = chromeHost;
        mMemory = AiMemoryStore.forContext(activity);
        mOverlay =
                BoneAiOverlayView.attachAbove(
                        overlayAnchor,
                        new BoneAiOverlayView.Listener() {
                            @Override
                            public void onStopClicked() {
                                stopActiveRun();
                            }

                            @Override
                            public void onResumeClicked() {
                                openComposer();
                            }
                        });
        mPip =
                new BoneAiPipController(
                        activity,
                        new BoneAiPipController.Listener() {
                            @Override
                            public void onPipStopRequested() {
                                mUi.post(BoneAiController.this::stopActiveRun);
                            }

                            @Override
                            public void onPipChanged(boolean inPip) {
                                if (mOverlay != null) mOverlay.setInPipMode(inPip);
                                if (!inPip && mPendingPipModal != null) {
                                    SurfaceDriver.ModalRequest pending = mPendingPipModal;
                                    mPendingPipModal = null;
                                    showModal(pending);
                                }
                            }
                        });
    }

    public void openComposer() {
        if (mActivity.isActivityFinishingOrDestroyed()) return;
        dismissSheets();

        String provider = BoneAiPrefs.getProvider(mActivity);
        String apiKey = BoneAiPrefs.getApiKey(mActivity, provider);
        String model = BoneAiPrefs.getModel(mActivity, provider);
        String ctxLabel = buildContextLabel();

        mComposer =
                BoneAiComposerSheet.show(
                        mActivity,
                        ctxLabel,
                        model,
                        !apiKey.isEmpty(),
                        mHasPausedSession && mSession != null,
                        new BoneAiComposerSheet.Host() {
                            @Override
                            public void onSubmit(String prompt, boolean newSession) {
                                startRun(prompt, newSession);
                            }

                            @Override
                            public void onOpenSettings() {
                                SettingsNavigationFactory.createSettingsNavigation(mActivity)
                                        .startSettings(mActivity, BoneAiSettingsFragment.class);
                            }

                            @Override
                            public void onOpenMemory() {
                                SettingsNavigationFactory.createSettingsNavigation(mActivity)
                                        .startSettings(mActivity, BoneAiMemoryFragment.class);
                            }
                        });
    }

    private void startRun(String prompt, boolean newSession) {
        if (mActivity.isActivityFinishingOrDestroyed()) return;
        String provider = BoneAiPrefs.getProvider(mActivity);
        String apiKey = BoneAiPrefs.getApiKey(mActivity, provider);
        String model = BoneAiPrefs.getModel(mActivity, provider);
        if (apiKey.isEmpty()) {
            openComposer();
            return;
        }

        if (newSession || mSession == null) {
            resetSession();
            BoneBrowserDriver driver =
                    new BoneBrowserDriver(
                            mActivity,
                            mMemory,
                            new BoneBrowserDriver.VisualFeedback() {
                                @Override
                                public void onTapVisual(float screenX, float screenY) {
                                    if (mOverlay != null) mOverlay.showTapRipple(screenX, screenY);
                                }

                                @Override
                                public void onScreenshotFlash() {
                                    if (mOverlay != null) mOverlay.showScreenshotFlash();
                                }
                            });
            Profile profile = resolveProfile();
            mSandbox =
                    profile != null
                            ? new BoneAiSandboxWebContents(
                                    mActivity,
                                    profile,
                                    mActivity.getWindowAndroid(),
                                    driver,
                                    mMemory)
                            : new AiSandboxExecutor.FallbackShell(driver, mMemory);
            mSession =
                    new AiAgentSession(
                            driver,
                            mSandbox,
                            mMemory,
                            provider,
                            apiKey,
                            model,
                            new AiAgentSession.Listener() {
                                @Override
                                public void onStatus(String status, String subtext) {
                                    mUi.post(
                                            () -> {
                                                if (mOverlay != null) {
                                                    mOverlay.setStatus(status, subtext);
                                                }
                                            });
                                }

                                @Override
                                public void onCliLog(
                                        String command, String outputPreview, int exitCode) {
                                    mUi.post(
                                            () -> {
                                                if (mOverlay != null) {
                                                    mOverlay.appendCliLog(
                                                            command, outputPreview, exitCode);
                                                }
                                            });
                                }

                                @Override
                                public void onModal(SurfaceDriver.ModalRequest modal) {
                                    mUi.post(() -> handleModal(modal));
                                }

                                @Override
                                public void onError(String message) {
                                    mUi.post(() -> handleError(message));
                                }

                                @Override
                                public void onStopped() {
                                    mUi.post(() -> finishRunningVisuals(/* keepPaused= */ false));
                                }
                            });
            if (mOverlay != null) mOverlay.resetCliLog();
        }

        mHasPausedSession = false;
        mPendingPipModal = null;
        Tab currentTab =
                mActivity.areTabModelsInitialized()
                        ? mActivity.getTabModelSelector().getCurrentTab()
                        : null;
        mChromeHost.setDockHiddenForAi(true);
        if (mOverlay != null) {
            mOverlay.setShowResumeChip(false);
            mOverlay.setStatus("Starting agent…", model);
            mOverlay.setRunning(true);
        }
        mPip.setAgentRunning(true, currentTab);
        mSession.runPrompt(prompt);
    }

    private void handleModal(SurfaceDriver.ModalRequest modal) {
        boolean isAsk = modal.kind == SurfaceDriver.ModalRequest.KIND_ASK;
        finishRunningVisuals(/* keepPaused= */ isAsk);
        if (mPip.isInPip()) {
            mPendingPipModal = modal;
            if (mOverlay != null) mOverlay.setPipNotice(modal.title, isAsk);
            mPip.notifyIfInPip(modal.title, modal.body);
            return;
        }
        showModal(modal);
    }

    private void showModal(SurfaceDriver.ModalRequest modal) {
        dismissSheets();
        mModal =
                BoneAiModalSheet.show(
                        mActivity,
                        modal,
                        new BoneAiModalSheet.Host() {
                            @Override
                            public void onChoiceSelected(String choice) {
                                startRun("User chose: " + choice, /* newSession= */ false);
                            }

                            @Override
                            public void onLetMeHandleIt() {
                                mHasPausedSession = true;
                                if (mOverlay != null) mOverlay.setShowResumeChip(true);
                            }

                            @Override
                            public void onFollowUp() {
                                mHasPausedSession = true;
                                openComposer();
                            }

                            @Override
                            public void onCopy(String text) {
                                Clipboard.getInstance()
                                        .setText("Bone AI", text, /* notifyOnSuccess= */ true);
                            }

                            @Override
                            public void onDismissEndSession() {
                                resetSession();
                            }
                        });
    }

    private void handleError(String message) {
        finishRunningVisuals(/* keepPaused= */ false);
        Snackbar bar =
                Snackbar.make(
                                "AI error: " + message,
                                new SnackbarController() {},
                                Snackbar.TYPE_NOTIFICATION,
                                Snackbar.UMA_UNKNOWN)
                        .setDuration(4000);
        mActivity.getSnackbarManager().showSnackbar(bar);
    }

    public void stopActiveRun() {
        if (mSession != null) mSession.cancel();
        finishRunningVisuals(/* keepPaused= */ false);
        Snackbar bar =
                Snackbar.make(
                                "Stopped — you have control",
                                new SnackbarController() {},
                                Snackbar.TYPE_NOTIFICATION,
                                Snackbar.UMA_UNKNOWN)
                        .setDuration(2000);
        mActivity.getSnackbarManager().showSnackbar(bar);
    }

    private void finishRunningVisuals(boolean keepPaused) {
        mHasPausedSession = keepPaused;
        mPip.setAgentRunning(false, null);
        mChromeHost.setDockHiddenForAi(false);
        if (mOverlay != null) {
            mOverlay.setRunning(false);
            mOverlay.setShowResumeChip(false);
        }
    }

    private void resetSession() {
        mHasPausedSession = false;
        mPendingPipModal = null;
        if (mOverlay != null) mOverlay.setShowResumeChip(false);
        if (mSession != null) {
            mSession.destroy();
            mSession = null;
        }
        if (mSandbox != null) {
            mSandbox.destroy();
            mSandbox = null;
        }
    }

    private void dismissSheets() {
        if (mComposer != null) {
            mComposer.dismiss();
            mComposer = null;
        }
        if (mModal != null) {
            mModal.dismiss();
            mModal = null;
        }
    }

    private @Nullable Profile resolveProfile() {
        if (!mActivity.areTabModelsInitialized()) return null;
        return mActivity.getTabModelSelector().getModel(false).getProfile();
    }

    private String buildContextLabel() {
        if (!mActivity.areTabModelsInitialized()) return "Bone";
        Tab tab = mActivity.getTabModelSelector().getCurrentTab();
        int count = mActivity.getTabModelSelector().getCurrentModel().getCount();
        String host = tab != null ? tab.getUrl().getHost() : "";
        if (host.startsWith("www.")) host = host.substring(4);
        if (host.isEmpty()) host = "New task";
        return host + " · " + count + (count == 1 ? " tab" : " tabs");
    }

    public void destroy() {
        dismissSheets();
        resetSession();
        mPip.destroy();
        if (mOverlay != null) mOverlay.destroy();
    }
}
