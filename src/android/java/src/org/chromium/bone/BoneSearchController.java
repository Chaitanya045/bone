// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsAnimationCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.RecyclerView;

import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.R;
import org.chromium.chrome.browser.app.ChromeActivity;
import org.chromium.chrome.browser.compositor.layouts.LayoutManagerImpl;
import org.chromium.chrome.browser.layouts.LayoutStateProvider.LayoutStateObserver;
import org.chromium.chrome.browser.layouts.LayoutType;
import org.chromium.chrome.browser.omnibox.OmniboxStub;
import org.chromium.chrome.browser.omnibox.UrlFocusChangeListener;
import org.chromium.chrome.browser.omnibox.suggestions.OmniboxSuggestionsContainer;
import org.chromium.chrome.browser.omnibox.suggestions.base.BaseSuggestionView;
import org.chromium.chrome.browser.tab.Tab;
import org.chromium.chrome.browser.tab_ui.TabContentManager;
import org.chromium.chrome.browser.toolbar.ToolbarManager;
import org.chromium.chrome.browser.toolbar.top.ToolbarPhone;
import org.chromium.components.omnibox.AutocompleteInput;
import org.chromium.components.omnibox.OmniboxFocusReason;
import org.chromium.ui.KeyboardVisibilityDelegate;
import org.chromium.ui.insets.InsetObserver;

import java.util.List;

/**
 * Single state machine owning Bone's search lifecycle and Android 15 120Hz keyboard lockstep.
 *
 * <p>Replaces v1's fake-rectangle delay hack: as soon as search opens, upstream's real
 * {@code ToolbarPhone} search bar becomes visible at the bottom and rides the exact top edge of
 * the soft keyboard frame-by-frame via {@link InsetObserver.WindowInsetsAnimationListener} and
 * {@link BoneImeSync}. The reversed suggestions container translates upward in GPU lockstep with
 * zero per-frame relayout.
 */
@NullMarked
final class BoneSearchController {
    private static final long FALLBACK_OPEN_MS = 350;
    private static final long ANIM_WATCHDOG_MS = 550;
    private static final long DISMISS_AFTER_HIDE_MS = 140;
    private static final long ROTATION_GRACE_MS = 650;
    private static final long SUGGESTIONS_LOOKUP_RETRY_MS = 120;

    private static final int STATE_CLOSED = 0;
    private static final int STATE_OPENING = 1;
    private static final int STATE_OPEN = 2;
    private static final int STATE_CLOSING = 3;

    private final ChromeActivity mActivity;
    private final LayoutManagerImpl mLayouts;
    private final View mToolbar;
    private final View mControls;
    private final View mUrlBar;
    private final BoneChromeView mChromeView;
    private final @Nullable InsetObserver mInsetObserver;

    private int mState = STATE_CLOSED;
    private boolean mOmniboxFocused;
    private boolean mSawKeyboard;
    private boolean mAnimatingIme;
    private boolean mAnimatingShow;
    private int mStartImeBottom;
    private @Nullable WindowInsetsAnimationCompat mActiveAnim;
    private @Nullable View mSuggestions;
    private @Nullable View mWiredSuggestions;
    private @Nullable RecyclerView mStyledSuggestionsList;
    private @Nullable FrameLayout mSearchBackdrop;
    private @Nullable ImageView mSearchBlurView;
    private @Nullable View mSearchScrimView;
    private boolean mSearchBackdropActive;
    private boolean mSearchBlurRequested;
    private int mSearchBlurGeneration;
    private static final int TAG_BONE_SUGGESTION_THEME = 0x5B04E001;
    private static final int TAG_BONE_ICON_STATE = 0x5B04E002;
    private boolean mToolbarOutlineInstalled;
    private boolean mOpenedAsNewTab;
    private long mLastSuggestionsScanMs;
    private int mLastChromeWidth;
    private int mLastChromeHeight;
    private long mSuppressDismissUntilMs;
    private long mOpenRequestedAtMs;
    private @Nullable LayoutStateObserver mPendingSearch;
    private @Nullable UrlFocusChangeListener mFocusListener;
    private @Nullable OmniboxStub mOmnibox;
    private KeyboardVisibilityDelegate.@Nullable KeyboardVisibilityListener mKeyboardListener;
    private View.@Nullable OnLayoutChangeListener mPendingResetTx;
    private final View.OnLayoutChangeListener mChromeSizeListener =
            (v, l, t, r, b, ol, ot, or, ob) -> onChromeBoundsChanged(r - l, b - t);

    private final Runnable mFallbackOpen = this::finishOpenWithoutAnimation;
    private final Runnable mDismissAfterHide = this::dismissIfKeyboardStillHidden;
    private final Runnable mClearStrayFocus = this::clearStrayFocusIfUnexpanded;
    private final Runnable mForceResetSuggestionsTx = this::clearPendingSuggestionsTx;
    private final Runnable mFadeOutBackdrop = this::fadeOutSearchBackdrop;

    private final InsetObserver.WindowInsetsAnimationListener mImeAnimListener =
            new InsetObserver.WindowInsetsAnimationListener() {
                @Override
                public void onPrepare(WindowInsetsAnimationCompat animation) {
                    if ((animation.getTypeMask() & WindowInsetsCompat.Type.ime()) == 0) return;
                    if (mState == STATE_CLOSED) return;
                    mStartImeBottom = currentImeBottom();
                    mActiveAnim = animation;
                    mAnimatingIme = true;
                    mToolbar.removeCallbacks(mFallbackOpen);
                    mToolbar.removeCallbacks(mDismissAfterHide);
                    // Watchdog in case an OEM preempts/drops onEnd so overrideHeight never sticks
                    // at navBarBottom() and pins the search box behind the keyboard.
                    if (mState == STATE_OPENING) {
                        mToolbar.postDelayed(mFallbackOpen, ANIM_WATCHDOG_MS);
                    }
                }

                @Override
                public void onStart(
                        WindowInsetsAnimationCompat animation,
                        WindowInsetsAnimationCompat.BoundsCompat bounds) {
                    if ((animation.getTypeMask() & WindowInsetsCompat.Type.ime()) == 0) return;
                    if (mState == STATE_CLOSED) return;
                    mActiveAnim = animation;
                    mAnimatingIme = true;
                    mToolbar.removeCallbacks(mFallbackOpen);
                    mToolbar.removeCallbacks(mDismissAfterHide);

                    int maxIme = bounds.getUpperBound().bottom;
                    if (maxIme == 0) {
                        // Floating keyboard (no bottom inset): finish open immediately.
                        finishOpenWithoutAnimation();
                        return;
                    }
                    // Determine direction from pre-animation IME inset (captured in onPrepare)
                    // rather than rootWindowInsets.isVisible() which OEMs/consumers may mutate
                    // inconsistently during onStart().
                    mAnimatingShow =
                            mStartImeBottom <= navBarBottom()
                                    || mState == STATE_OPENING
                                    || isInOpenGrace();
                    if (mAnimatingShow) {
                        mSawKeyboard = true;
                        BoneSuggestions.clearKeyboardHiddenByScroll();
                        cancelPendingSuggestionsTxListener();
                        mControls.setVisibility(View.VISIBLE);
                        mControls.setAlpha(1f);
                        mToolbar.setVisibility(View.VISIBLE);
                        mToolbar.setAlpha(1f);
                        if (mSearchBackdrop != null && mSearchBackdropActive) {
                            mSearchBackdrop.setAlpha(1f);
                        }
                        View suggestions = suggestionsView();
                        if (suggestions != null) {
                            clearSuggestionsBackground(suggestions);
                            suggestions.setAlpha(1f);
                        }
                        styleSearchPill();
                        mToolbar.postDelayed(mFallbackOpen, ANIM_WATCHDOG_MS);
                    }
                    // Note: when dismissing (!mAnimatingShow), do NOT immediately kill
                    // mSearchBackdrop here — onProgress() fades backdrop, suggestions, and
                    // toolbar together smoothly, and onOmniboxFocusChanged(false) cleans up.
                }

                @Override
                public void onProgress(
                        WindowInsetsCompat insets,
                        List<WindowInsetsAnimationCompat> runningAnimations) {
                    if (!mAnimatingIme || mState == STATE_CLOSED) return;
                    int ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom;
                    int nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom;
                    float frac = mActiveAnim != null ? mActiveAnim.getInterpolatedFraction() : 1f;

                    // Keep the real search bar glued to the exact top edge of the keyboard,
                    // never dipping into the nav bar below navBottom.
                    BoneImeSync.setOverrideHeight(mControls, Math.max(nav, ime));

                    View suggestions = suggestionsView();
                    int liftAboveNav = Math.max(0, ime - nav);
                    if (mAnimatingShow) {
                        if (suggestions != null) {
                            clearSuggestionsBackground(suggestions);
                            suggestions.setTranslationY(-liftAboveNav);
                            suggestions.setAlpha(1f);
                        }
                        if (mSearchBackdrop != null && mSearchBackdropActive) {
                            mSearchBackdrop.setAlpha(1f);
                        }
                        mToolbar.setAlpha(1f);
                        mChromeView.setSearchProgressImmediate(1f);
                    } else {
                        boolean dismissing =
                                !BoneSuggestions.isKeyboardHiddenByScroll()
                                        && !isInRotationGrace()
                                        && !isInOpenGrace();
                        if (suggestions != null) {
                            suggestions.setTranslationY(0f);
                            suggestions.setAlpha(
                                    dismissing ? Math.max(0f, 1f - frac * 1.4f) : 1f);
                        }
                        if (dismissing) {
                            mToolbar.setAlpha(Math.max(0f, 1f - frac * 1.2f));
                            mChromeView.setSearchProgressImmediate(Math.max(0f, 1f - frac));
                            if (mSearchBackdrop != null && mSearchBackdropActive) {
                                mSearchBackdrop.setAlpha(Math.max(0f, 1f - frac * 1.4f));
                            }
                        }
                    }
                }

                @Override
                public void onEnd(WindowInsetsAnimationCompat animation) {
                    if ((animation.getTypeMask() & WindowInsetsCompat.Type.ime()) == 0) return;
                    if (!mAnimatingIme || (mActiveAnim != null && animation != mActiveAnim)) return;
                    boolean wasShow = mAnimatingShow;
                    mActiveAnim = null;
                    mAnimatingIme = false;
                    BoneImeSync.clearOverride(mControls);

                    if (mState == STATE_CLOSED) {
                        resetSuggestionsImmediate();
                        return;
                    }
                    if (wasShow) {
                        mState = STATE_OPEN;
                        mSawKeyboard = true;
                        mToolbar.setAlpha(1f);
                        mChromeView.setSearchProgressImmediate(1f);
                        View suggestions = suggestionsView();
                        if (suggestions != null) {
                            clearSuggestionsBackground(suggestions);
                            suggestions.setAlpha(1f);
                            // DeferredIMEWindowInsetApplicationCallback.onEnd() shrinks
                            // suggestions' height on this frame's layout pass; clear translationY
                            // on that exact layout change to avoid a 1-frame downward flash.
                            resetSuggestionsAfterRelayout(suggestions);
                        }
                        styleSearchPill();
                    } else {
                        resetSuggestionsImmediate();
                        if (mSawKeyboard
                                && mChromeView.hasWindowFocus()
                                && !isInRotationGrace()
                                && !isInOpenGrace()
                                && !BoneSuggestions.isKeyboardHiddenByScroll()) {
                            // Dismiss immediately at the end of an animated hide so there is no
                            // 140ms dead-touch window where invisible suggestions swallow taps.
                            mToolbar.removeCallbacks(mDismissAfterHide);
                            dismissSearch();
                        } else {
                            // User scrolled suggestions to hide keyboard, rotated screen, or
                            // rapidly reopened search: stay crisp and keep backdrop intact.
                            if (!mSearchBackdropActive) showSearchBackdrop();
                            mToolbar.setAlpha(1f);
                            View suggestions = suggestionsView();
                            if (suggestions != null) suggestions.setAlpha(1f);
                            mChromeView.setSearchProgressImmediate(1f);
                        }
                    }
                }
            };

    BoneSearchController(
            ChromeActivity activity,
            LayoutManagerImpl layouts,
            View toolbar,
            View controls,
            View urlBar,
            BoneChromeView chromeView) {
        mActivity = activity;
        mLayouts = layouts;
        mToolbar = toolbar;
        mControls = controls;
        mUrlBar = urlBar;
        mChromeView = chromeView;
        mInsetObserver =
                activity.getWindowAndroid() != null
                        ? activity.getWindowAndroid().getInsetObserver()
                        : null;
    }

    void attach() {
        ToolbarManager tm = mActivity.getToolbarManager();
        mOmnibox = tm != null ? tm.getOmniboxStub() : null;
        if (mOmnibox != null) {
            mOmniboxFocused = mOmnibox.isUrlBarFocused();
            mFocusListener = this::onOmniboxFocusChanged;
            mOmnibox.addUrlFocusChangeListener(mFocusListener);
        }
        if (mInsetObserver != null) {
            mInsetObserver.addWindowInsetsAnimationListener(mImeAnimListener);
        }
        mKeyboardListener =
                new KeyboardVisibilityDelegate.KeyboardVisibilityListener() {
                    @Override
                    public void keyboardObscuringChanged(boolean isObscuring) {
                        onKeyboardVisibilityChanged(isObscuring);
                    }
                };
        KeyboardVisibilityDelegate.getInstance().addKeyboardVisibilityListener(mKeyboardListener);
        mUrlBar.getViewTreeObserver().addOnGlobalFocusChangeListener(mGlobalFocusListener);
        mToolbar.getViewTreeObserver().addOnPreDrawListener(mToolbarPreDraw);
        mChromeView.addOnLayoutChangeListener(mChromeSizeListener);

        if (mOmniboxFocused) {
            onOmniboxFocusChanged(true);
        } else {
            BoneBar.setSearchVisible(mToolbar, false);
        }
    }

    private final ViewTreeObserver.OnGlobalFocusChangeListener mGlobalFocusListener =
            this::onGlobalFocusChanged;

    private final ViewTreeObserver.OnPreDrawListener mToolbarPreDraw = this::onToolbarPreDraw;

    private boolean onToolbarPreDraw() {
        if (mState != STATE_CLOSED && mToolbar instanceof ToolbarPhone tp) {
            var bg = tp.getBackgroundDrawable();
            if (bg.getColor() != Color.TRANSPARENT) {
                bg.setColor(Color.TRANSPARENT);
            }
            enforceSearchPillInsets();
            styleVisibleSuggestionCards();
        }
        return true;
    }

    private void onGlobalFocusChanged(@Nullable View oldFocus, @Nullable View newFocus) {
        if (!mOmniboxFocused && mUrlBar.hasFocus()) {
            mToolbar.removeCallbacks(mClearStrayFocus);
            mToolbar.post(mClearStrayFocus);
        }
    }

    void destroy() {
        cancelPendingSearch();
        mToolbar.removeCallbacks(mFallbackOpen);
        mToolbar.removeCallbacks(mDismissAfterHide);
        mToolbar.removeCallbacks(mClearStrayFocus);
        mToolbar.removeCallbacks(mFadeOutBackdrop);
        hideSearchBackdropImmediate();
        if (mSearchBackdrop != null && mSearchBackdrop.getParent() instanceof ViewGroup parent) {
            parent.removeView(mSearchBackdrop);
            mSearchBackdrop = null;
            mSearchBlurView = null;
            mSearchScrimView = null;
        }
        clearPendingSuggestionsTx();
        BoneImeSync.clearOverride(mControls);
        if (mOmnibox != null && mFocusListener != null) {
            mOmnibox.removeUrlFocusChangeListener(mFocusListener);
            mFocusListener = null;
        }
        if (mInsetObserver != null) {
            mInsetObserver.removeWindowInsetsAnimationListener(mImeAnimListener);
        }
        if (mKeyboardListener != null) {
            KeyboardVisibilityDelegate.getInstance()
                    .removeKeyboardVisibilityListener(mKeyboardListener);
            mKeyboardListener = null;
        }
        var vto = mUrlBar.getViewTreeObserver();
        if (vto.isAlive()) vto.removeOnGlobalFocusChangeListener(mGlobalFocusListener);
        var tbVto = mToolbar.getViewTreeObserver();
        if (tbVto.isAlive()) tbVto.removeOnPreDrawListener(mToolbarPreDraw);
        mChromeView.removeOnLayoutChangeListener(mChromeSizeListener);
        BoneImeSync.unbind(mControls);
    }

    boolean isOpen() {
        return mState != STATE_CLOSED;
    }

    void cancelPendingSearch() {
        clearPendingObserver();
        if (mState == STATE_CLOSED) hideSearchBackdropImmediate();
    }

    private void clearPendingObserver() {
        if (mPendingSearch == null) return;
        mLayouts.removeObserver(mPendingSearch);
        mPendingSearch = null;
    }

    /**
     * Opens search cleanly. Captures a clean thumbnail of the current tab FIRST so switching to a
     * new tab via "+" never leaves the old tab blank on horizontal swipe.
     */
    void openSearch(boolean newTab, @Nullable String text) {
        ToolbarManager tm = mActivity.getToolbarManager();
        if (tm == null) return;
        mOpenedAsNewTab = newTab;
        mOpenRequestedAtMs = SystemClock.uptimeMillis();
        mToolbar.removeCallbacks(mDismissAfterHide);
        showSearchBackdrop();
        if (mLayouts.getActiveLayoutType() != LayoutType.BROWSING
                || mLayouts.isLayoutStartingToShow(LayoutType.BROWSING)) {
            if (mLayouts.getActiveLayoutType() == LayoutType.BONE_SWITCHER) {
                BoneSwitcherLayout.exitImmediatelyForSearch(mLayouts);
            }
            clearPendingObserver();
            LayoutStateObserver pending =
                    new LayoutStateObserver() {
                        @Override
                        public void onFinishedShowing(@LayoutType int layoutType) {
                            if (layoutType != LayoutType.BROWSING) return;
                            clearPendingObserver();
                            beginSearchNow(newTab, text);
                        }
                    };
            mPendingSearch = pending;
            mLayouts.addObserver(pending);
            return;
        }
        clearPendingObserver();
        beginSearchNow(newTab, text);
    }

    private void beginSearchNow(boolean newTab, @Nullable String text) {
        ToolbarManager tm = mActivity.getToolbarManager();
        if (tm == null || !mActivity.areTabModelsInitialized()) {
            hideSearchBackdropImmediate();
            return;
        }
        mOpenRequestedAtMs = SystemClock.uptimeMillis();
        var selector = mActivity.getTabModelSelector();
        Tab tab = selector.getCurrentTab();
        if (tab == null) {
            // Never flip a regular-mode "+" search back into Incognito: create an empty-state tab
            // in the regular model when regular is selected and empty.
            if (selector.getCurrentModel().isIncognito() && selector.getModel(false).getCount() > 0) {
                selector.selectModel(false);
                tab = selector.getCurrentTab();
            }
            if (tab == null) {
                BoneBrowser.openEmptyState(selector);
                tab = selector.getCurrentTab();
                if (tab == null) {
                    hideSearchBackdropImmediate();
                    return;
                }
            }
        }

        boolean inNewTab = newTab && !BoneBrowser.isEmptyState(tab);
        if (inNewTab) {
            // Defer thumbnail capture off the tap frame so keyboard launch is instantaneous.
            Tab captured = tab;
            mToolbar.post(() -> BoneThumbnails.capture(mActivity.getTabContentManager(), captured));
        }

        BoneOmnibox.setNewTabSearch(inNewTab);
        AutocompleteInput input = new AutocompleteInput(OmniboxFocusReason.OMNIBOX_TAP);
        if (text != null) {
            input.setUserText(text);
        } else if (inNewTab) {
            input.setUserText("");
        }

        // Reveal styled glass search bar and request IME synchronously on the tap frame for
        // zero-delay keyboard presentation.
        mState = STATE_OPENING;
        BoneBar.setSearchVisible(mToolbar, true);
        mChromeView.setSearchActive(true);
        mControls.setVisibility(View.VISIBLE);
        mControls.setAlpha(1f);
        mToolbar.setVisibility(View.VISIBLE);
        mToolbar.setAlpha(1f);
        styleSearchPill();

        if (!keyboardShowing()) {
            BoneImeSync.setOverrideHeight(mControls, navBarBottom());
            mToolbar.removeCallbacks(mFallbackOpen);
            mToolbar.postDelayed(mFallbackOpen, FALLBACK_OPEN_MS);
        }
        tm.beginFuseboxInput(input);
        mUrlBar.requestFocus();
        KeyboardVisibilityDelegate.getInstance().showKeyboard(mUrlBar);
    }

    void dismissSearch() {
        cancelPendingSearch();
        ToolbarManager tm = mActivity.getToolbarManager();
        if (tm != null) tm.endFuseboxInput();
        if (mUrlBar.hasFocus()) mUrlBar.clearFocus();
        if (!mOmniboxFocused || mState == STATE_CLOSED) {
            mState = STATE_CLOSED;
            hideSearchBackdropImmediate();
            BoneBar.setSearchVisible(mToolbar, false);
            mChromeView.setSearchActive(false);
        }
    }

    private void onOmniboxFocusChanged(boolean hasFocus) {
        mOmniboxFocused = hasFocus;
        mToolbar.removeCallbacks(mDismissAfterHide);
        BoneSuggestions.clearKeyboardHiddenByScroll();
        if (hasFocus) {
            mState = keyboardShowing() ? STATE_OPEN : STATE_OPENING;
            mSawKeyboard = keyboardShowing();
            showSearchBackdrop();
            BoneBar.setSearchVisible(mToolbar, true);
            mChromeView.setSearchActive(true);
            mControls.setVisibility(View.VISIBLE);
            mControls.setAlpha(1f);
            mToolbar.setVisibility(View.VISIBLE);
            mToolbar.setAlpha(1f);
            styleSearchPill();
            View suggestions = suggestionsView();
            if (suggestions != null) {
                clearSuggestionsBackground(suggestions);
            }
            if (mState == STATE_OPEN) {
                BoneImeSync.clearOverride(mControls);
                BoneImeSync.refresh(mControls);
                mToolbar.post(() -> BoneImeSync.refresh(mControls));
                resetSuggestionsImmediate();
            } else {
                BoneImeSync.refresh(mControls);
                mToolbar.post(() -> BoneImeSync.refresh(mControls));
                if (!mAnimatingIme) {
                    resetSuggestionsImmediate();
                }
                mToolbar.removeCallbacks(mFallbackOpen);
                mToolbar.postDelayed(mFallbackOpen, FALLBACK_OPEN_MS);
            }
            mToolbar.post(this::styleSearchPill);
        } else {
            boolean submittedNewTab =
                    mSearchBackdropActive && mOpenedAsNewTab && !BoneOmnibox.isNewTabSearch();
            mOpenedAsNewTab = false;
            mState = STATE_CLOSED;
            mSawKeyboard = false;
            mAnimatingIme = false;
            mActiveAnim = null;
            mToolbar.removeCallbacks(mFallbackOpen);
            BoneOmnibox.setNewTabSearch(false);
            BoneImeSync.clearOverride(mControls);
            resetSuggestionsImmediate();
            BoneBar.setSearchVisible(mToolbar, false);
            mChromeView.setSearchActive(false);
            if (submittedNewTab) {
                // Hold the backdrop briefly across the 1-2 frame handoff while the new tab
                // becomes active so the previous tab never flashes through.
                mToolbar.removeCallbacks(mFadeOutBackdrop);
                mToolbar.postDelayed(mFadeOutBackdrop, 140);
            } else {
                hideSearchBackdropImmediate();
            }
        }
    }

    private void onKeyboardVisibilityChanged(boolean isShowing) {
        if (mState == STATE_CLOSED) return;
        if (isShowing) {
            mSawKeyboard = true;
            BoneSuggestions.clearKeyboardHiddenByScroll();
            mToolbar.removeCallbacks(mDismissAfterHide);
            mControls.setVisibility(View.VISIBLE);
            mControls.setAlpha(1f);
            mToolbar.setVisibility(View.VISIBLE);
            mToolbar.setAlpha(1f);
            if (!mAnimatingIme) {
                finishOpenWithoutAnimation();
            } else {
                // Guarantee override clears shortly after keyboard becomes visible even if onEnd
                // is dropped by the OEM window manager.
                mToolbar.removeCallbacks(mFallbackOpen);
                mToolbar.postDelayed(mFallbackOpen, 220);
            }
        } else if (!mAnimatingIme
                && mSawKeyboard
                && mChromeView.hasWindowFocus()
                && !isInRotationGrace()
                && !isInOpenGrace()
                && !BoneSuggestions.isKeyboardHiddenByScroll()) {
            // Non-animated keyboard hide fallback (e.g. instant hide or reduced motion).
            mToolbar.removeCallbacks(mDismissAfterHide);
            mToolbar.postDelayed(mDismissAfterHide, DISMISS_AFTER_HIDE_MS);
        }
    }

    private boolean isInOpenGrace() {
        return SystemClock.uptimeMillis() - mOpenRequestedAtMs < 320;
    }

    private void onChromeBoundsChanged(int w, int h) {
        if (w <= 0 || h <= 0) return;
        if (mLastChromeWidth > 0 && mLastChromeHeight > 0 && (w != mLastChromeWidth)) {
            // Orientation or split-screen resize temporarily hides/re-shows the IME; keep search open.
            mSuppressDismissUntilMs = SystemClock.uptimeMillis() + ROTATION_GRACE_MS;
            mToolbar.removeCallbacks(mDismissAfterHide);
        }
        mLastChromeWidth = w;
        mLastChromeHeight = h;
        if (mState != STATE_CLOSED) {
            BoneImeSync.refresh(mControls);
        }
    }

    private boolean isInRotationGrace() {
        return SystemClock.uptimeMillis() < mSuppressDismissUntilMs;
    }

    private void finishOpenWithoutAnimation() {
        if (mState == STATE_CLOSED) return;
        mToolbar.removeCallbacks(mFallbackOpen);
        mAnimatingIme = false;
        mActiveAnim = null;
        mState = STATE_OPEN;
        BoneImeSync.clearOverride(mControls);
        mControls.setVisibility(View.VISIBLE);
        mControls.setAlpha(1f);
        mToolbar.setVisibility(View.VISIBLE);
        mToolbar.setAlpha(1f);
        BoneImeSync.refresh(mControls);
        mToolbar.post(() -> BoneImeSync.refresh(mControls));
        mChromeView.setSearchProgressImmediate(1f);
        resetSuggestionsImmediate();
        styleSearchPill();
    }

    private void dismissIfKeyboardStillHidden() {
        if (mState != STATE_CLOSED
                && mSawKeyboard
                && !mAnimatingIme
                && !keyboardShowing()
                && mChromeView.hasWindowFocus()
                && !isInRotationGrace()
                && !BoneSuggestions.isKeyboardHiddenByScroll()) {
            dismissSearch();
        }
    }

    private void clearStrayFocusIfUnexpanded() {
        if (!mOmniboxFocused && mUrlBar.hasFocus()) {
            dismissSearch();
        }
    }

    private void resetSuggestionsImmediate() {
        clearPendingSuggestionsTx();
        View suggestions = suggestionsView();
        if (suggestions != null) {
            suggestions.setTranslationY(0f);
            suggestions.setAlpha(1f);
        }
    }

    private void resetSuggestionsAfterRelayout(View suggestions) {
        cancelPendingSuggestionsTxListener();
        if (Math.abs(suggestions.getTranslationY()) < 0.5f) return;
        mSuggestions = suggestions;
        mPendingResetTx =
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    if ((b - t) != (ob - ot)) clearPendingSuggestionsTx();
                };
        suggestions.addOnLayoutChangeListener(mPendingResetTx);
        // Safety net in case suggestions' height was already shrunk before onEnd ran.
        mToolbar.postDelayed(mForceResetSuggestionsTx, 60);
    }

    private void cancelPendingSuggestionsTxListener() {
        mToolbar.removeCallbacks(mForceResetSuggestionsTx);
        if (mSuggestions != null && mPendingResetTx != null) {
            mSuggestions.removeOnLayoutChangeListener(mPendingResetTx);
        }
        mPendingResetTx = null;
    }

    private void clearPendingSuggestionsTx() {
        cancelPendingSuggestionsTxListener();
        if (mSuggestions != null) {
            mSuggestions.setTranslationY(0f);
        }
    }

    private @Nullable View suggestionsView() {
        if (mSuggestions != null && mSuggestions.isAttachedToWindow()) {
            return mSuggestions;
        }
        // Fast path: OmniboxSuggestionsContainer is a direct sibling of mControls inside
        // CoordinatorLayout. Checking siblings avoids a 120ms negative-cache miss right after
        // AsyncViewStub inflates it on the first search open.
        if (mControls.getParent() instanceof ViewGroup parent) {
            for (int i = 0; i < parent.getChildCount(); i++) {
                View child = parent.getChildAt(i);
                if (child instanceof OmniboxSuggestionsContainer) {
                    mSuggestions = child;
                    return child;
                }
            }
        }
        long now = SystemClock.uptimeMillis();
        if (now - mLastSuggestionsScanMs < SUGGESTIONS_LOOKUP_RETRY_MS) {
            return mSuggestions;
        }
        mLastSuggestionsScanMs = now;
        mSuggestions = findSuggestions(mToolbar.getRootView());
        return mSuggestions;
    }

    private static @Nullable View findSuggestions(View view) {
        if (view instanceof OmniboxSuggestionsContainer) return view;
        if (!(view instanceof ViewGroup group)) return null;
        for (int i = 0; i < group.getChildCount(); i++) {
            View found = findSuggestions(group.getChildAt(i));
            if (found != null) return found;
        }
        return null;
    }

    private void showSearchBackdrop() {
        mToolbar.removeCallbacks(mFadeOutBackdrop);
        if (!(mControls.getParent() instanceof ViewGroup parent)) return;
        float dp = mActivity.getResources().getDisplayMetrics().density;
        if (mSearchBackdrop == null) {
            FrameLayout backdrop = new FrameLayout(mActivity);
            backdrop.setClickable(true);
            backdrop.setFocusable(false);
            backdrop.setOnClickListener(v -> dismissSearch());
            backdrop.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

            ImageView blurView = new ImageView(mActivity);
            blurView.setScaleType(ImageView.ScaleType.CENTER_CROP);
            blurView.setAlpha(0f);
            blurView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                float radius = 24f * dp;
                blurView.setRenderEffect(
                        RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP));
            }
            backdrop.addView(
                    blurView,
                    new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));

            View scrim = new View(mActivity);
            scrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            backdrop.addView(
                    scrim,
                    new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));

            mSearchBackdrop = backdrop;
            mSearchBlurView = blurView;
            mSearchScrimView = scrim;
        }
        // Keep the backdrop immediately below suggestions (or its uninflated stub) and controls,
        // strictly above compositor content and any scrim anchored to it.
        View anchor = suggestionsView();
        if (anchor == null || anchor.getParent() != parent) {
            View stub = parent.findViewById(R.id.omnibox_suggestions_container_stub);
            if (stub != null && stub.getParent() == parent) anchor = stub;
        }
        int desiredIndex;
        if (anchor != null && anchor.getParent() == parent) {
            desiredIndex = Math.max(1, parent.indexOfChild(anchor));
        } else {
            int controlsIdx = parent.indexOfChild(mControls);
            desiredIndex = controlsIdx >= 1 ? controlsIdx : 1;
        }
        if (mSearchBackdrop.getParent() != parent) {
            if (mSearchBackdrop.getParent() instanceof ViewGroup oldParent) {
                oldParent.removeView(mSearchBackdrop);
            }
            parent.addView(
                    mSearchBackdrop,
                    Math.min(desiredIndex, parent.getChildCount()),
                    new ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            int curIdx = parent.indexOfChild(mSearchBackdrop);
            int targetIdx =
                    anchor != null && anchor.getParent() == parent
                            ? parent.indexOfChild(anchor)
                            : parent.indexOfChild(mControls);
            // Desired position is directly below anchor (index targetIdx - 1 when curIdx < targetIdx,
            // or targetIdx when moving down from above anchor).
            int expectedCurIdx = curIdx < targetIdx ? targetIdx - 1 : targetIdx;
            if (targetIdx > 0 && curIdx != expectedCurIdx) {
                parent.removeView(mSearchBackdrop);
                int insertIdx =
                        anchor != null && anchor.getParent() == parent
                                ? Math.max(1, parent.indexOfChild(anchor))
                                : Math.max(1, parent.indexOfChild(mControls));
                parent.addView(
                        mSearchBackdrop,
                        Math.min(insertIdx, parent.getChildCount()),
                        new ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT));
            }
        }
        mSearchBackdrop.animate().cancel();
        if (mSearchScrimView != null) {
            mSearchScrimView.setBackgroundColor(searchBackdropColor());
        }
        mSearchBackdrop.setAlpha(1f);
        mSearchBackdrop.setVisibility(View.VISIBLE);
        mSearchBackdropActive = true;
        captureSearchBlurIfNeeded();
    }

    private void captureSearchBlurIfNeeded() {
        if (mSearchBlurRequested || mSearchBlurView == null) return;
        mSearchBlurRequested = true;
        int gen = ++mSearchBlurGeneration;
        if (!mActivity.areTabModelsInitialized()) return;
        Tab tab = mActivity.getTabModelSelector().getCurrentTab();
        if (tab == null || tab.isDestroyed() || BoneBrowser.isEmptyState(tab)) return;
        TabContentManager tcm = mActivity.getTabContentManager();
        if (tcm == null) return;
        tcm.cacheTabThumbnailWithCallback(
                tab,
                /* returnBitmap= */ true,
                bitmap -> {
                    if (bitmap == null
                            || !mSearchBackdropActive
                            || gen != mSearchBlurGeneration
                            || mSearchBlurView == null) {
                        return;
                    }
                    mSearchBlurView.setImageBitmap(bitmap);
                    mSearchBlurView.animate().cancel();
                    mSearchBlurView.setAlpha(0f);
                    mSearchBlurView.animate().alpha(1f).setDuration(110).start();
                });
    }

    private void clearSearchBlurBitmap() {
        mSearchBlurRequested = false;
        mSearchBlurGeneration++;
        if (mSearchBlurView != null) {
            mSearchBlurView.animate().cancel();
            mSearchBlurView.setAlpha(0f);
            mSearchBlurView.setImageDrawable(null);
        }
    }

    private void fadeOutSearchBackdrop() {
        if (mSearchBackdrop == null || !mSearchBackdropActive) return;
        mSearchBackdropActive = false;
        View backdrop = mSearchBackdrop;
        backdrop.animate()
                .alpha(0f)
                .setDuration(140)
                .withEndAction(
                        () -> {
                            if (!mSearchBackdropActive) {
                                backdrop.setVisibility(View.GONE);
                                backdrop.setAlpha(1f);
                                clearSearchBlurBitmap();
                            }
                        })
                .start();
    }

    private void hideSearchBackdropImmediate() {
        mToolbar.removeCallbacks(mFadeOutBackdrop);
        mSearchBackdropActive = false;
        if (mSearchBackdrop != null) {
            mSearchBackdrop.animate().cancel();
            mSearchBackdrop.setVisibility(View.GONE);
            mSearchBackdrop.setAlpha(1f);
        }
        clearSearchBlurBitmap();
    }

    /** Rich translucent dimmed veil layered over the live GPU-blurred page snapshot. */
    private int searchBackdropColor() {
        boolean incognito =
                mActivity.areTabModelsInitialized()
                        && mActivity.getTabModelSelector().isIncognitoSelected();
        boolean nightMode =
                (mActivity.getResources().getConfiguration().uiMode
                                & Configuration.UI_MODE_NIGHT_MASK)
                        == Configuration.UI_MODE_NIGHT_YES;
        if (incognito) return 0xC8120B20;
        return nightMode ? 0xBA08080D : 0x8F0A0A10;
    }

    /**
     * Styles the focused search bar as a clean, plain translucent pill (zero top-to-bottom white
     * gloss gradient, zero inner Chromium rectangle, and proper horizontal insets so the leading
     * icon and trailing mic/clear button sit comfortably inside the capsule).
     */
    private void styleSearchPill() {
        float dp = mActivity.getResources().getDisplayMetrics().density;
        boolean incognito =
                mActivity.areTabModelsInitialized()
                        && mActivity.getTabModelSelector().isIncognitoSelected();
        boolean nightMode =
                (mActivity.getResources().getConfiguration().uiMode
                                & Configuration.UI_MODE_NIGHT_MASK)
                        == Configuration.UI_MODE_NIGHT_YES;
        boolean darkPill = incognito || nightMode;
        int fill =
                incognito
                        ? 0xFF231A35
                        : (darkPill ? 0xFF1C1C25 : 0xFFF5F5F8);

        mControls.setBackgroundColor(Color.TRANSPARENT);
        View toolbarContainer = mControls.findViewById(R.id.toolbar_container);
        if (toolbarContainer != null) toolbarContainer.setBackgroundColor(Color.TRANSPARENT);
        View hairline = mControls.findViewById(R.id.toolbar_hairline);
        if (hairline != null) hairline.setAlpha(0f);
        if (mToolbar instanceof ToolbarPhone tp) {
            tp.getBackgroundDrawable().setColor(Color.TRANSPARENT);
        }

        int side = Math.round(12f * dp);
        int vert = Math.round(4f * dp);
        GradientDrawable base = new GradientDrawable();
        base.setCornerRadius(100f * dp);
        base.setColor(fill);
        mToolbar.setBackground(new InsetDrawable(base, side, vert, side, vert));
        mToolbar.setForeground(null);
        mToolbar.setElevation(8f * dp);

        if (!mToolbarOutlineInstalled) {
            mToolbarOutlineInstalled = true;
            mToolbar.setClipToOutline(true);
            mToolbar.setOutlineProvider(
                    new ViewOutlineProvider() {
                        @Override
                        public void getOutline(View view, Outline outline) {
                            int w = view.getWidth();
                            int h = view.getHeight();
                            if (w <= side * 2 || h <= vert * 2) return;
                            outline.setRoundRect(
                                    side, vert, w - side, h - vert, (h - 2f * vert) * 0.5f);
                        }
                    });
        }

        View locBg = mToolbar.findViewById(R.id.location_bar_background_view);
        if (locBg != null) {
            locBg.setAlpha(0f);
            locBg.setVisibility(View.GONE);
        }
        View locBar = mToolbar.findViewById(R.id.location_bar);
        if (locBar != null) {
            locBar.setBackgroundColor(Color.TRANSPARENT);
        }
        enforceSearchPillInsets();

        View suggestions = suggestionsView();
        if (suggestions != null) {
            clearSuggestionsBackground(suggestions);
        }
    }

    /**
     * Aligns location_bar and its leading status icon strictly inside the 12dp-inset search pill so
     * the leading search/site icon sits 16dp from the pill's left edge and 16dp from the URL text —
     * vertically aligned to the pixel with every suggestion card above it — while keeping the
     * trailing mic / clear button symmetrically inset on the right.
     */
    private void enforceSearchPillInsets() {
        View locBar = mToolbar.findViewById(R.id.location_bar);
        if (locBar == null) return;
        float dp = mActivity.getResources().getDisplayMetrics().density;
        int toolbarW = mToolbar.getWidth();
        int locLeft = locBar.getLeft();
        int locRightGap = toolbarW > 0 ? Math.max(0, toolbarW - locBar.getRight()) : 0;

        // Pill visual edge is 12dp from mToolbar's edge. StatusIconView holds a 32dp icon view
        // (24dp glyph centered => 4dp inner pad), so placing StatusIconView at 24dp from mToolbar
        // left yields 12dp + 4dp = 16dp left of the icon glyph — matching SuggestionLayout's 16dp.
        int wantStart = Math.max(0, Math.round(24f * dp) - locLeft);
        // Trailing action buttons (mic / clear) are 48dp wide with 24dp glyph centered (12dp inner
        // pad), so 16dp total from toolbar edge yields 16dp from the pill's right edge.
        int wantEnd = Math.max(0, Math.round(16f * dp) - locRightGap);
        if (locBar.getPaddingStart() != wantStart || locBar.getPaddingEnd() != wantEnd) {
            locBar.setPaddingRelative(
                    wantStart, locBar.getPaddingTop(), wantEnd, locBar.getPaddingBottom());
        }

        View statusIconWrap = locBar.findViewById(R.id.location_bar_status_icon_view);
        if (statusIconWrap != null
                && statusIconWrap.getLayoutParams() instanceof ViewGroup.MarginLayoutParams mlp) {
            int wantIconStart = 0;
            int wantIconEnd = Math.round(12f * dp);
            if (mlp.getMarginStart() != wantIconStart || mlp.getMarginEnd() != wantIconEnd) {
                mlp.setMarginStart(wantIconStart);
                mlp.setMarginEnd(wantIconEnd);
                statusIconWrap.setLayoutParams(mlp);
            }
        }

        View statusIcon = locBar.findViewById(R.id.location_bar_status_icon);
        if (statusIcon instanceof ImageView iv) {
            boolean incognito =
                    mActivity.areTabModelsInitialized()
                            && mActivity.getTabModelSelector().isIncognitoSelected();
            boolean nightMode =
                    (mActivity.getResources().getConfiguration().uiMode
                                    & Configuration.UI_MODE_NIGHT_MASK)
                            == Configuration.UI_MODE_NIGHT_YES;
            fixMonochromeIconContrast(iv, incognito || nightMode);
        }
    }

    private int currentImeBottom() {
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(mChromeView);
        return insets == null ? 0 : insets.getInsets(WindowInsetsCompat.Type.ime()).bottom;
    }

    private void clearSuggestionsBackground(View suggestions) {
        suggestions.setBackgroundColor(Color.TRANSPARENT);
        if (mState != STATE_CLOSED) {
            // Re-verify backdrop placement once AsyncViewStub inflates OmniboxSuggestionsContainer
            // so the dimmed veil always sits directly beneath suggestions and above the webpage.
            showSearchBackdrop();
        }
        RecyclerView rv = null;
        if (suggestions instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child instanceof RecyclerView r) {
                    r.setBackgroundColor(Color.TRANSPARENT);
                    rv = r;
                }
            }
        }
        if (rv != null && mStyledSuggestionsList != rv) {
            mStyledSuggestionsList = rv;
            rv.addOnChildAttachStateChangeListener(
                    new RecyclerView.OnChildAttachStateChangeListener() {
                        @Override
                        public void onChildViewAttachedToWindow(View view) {
                            styleSuggestionCard(view);
                            view.post(() -> styleSuggestionCard(view));
                        }

                        @Override
                        public void onChildViewDetachedFromWindow(View view) {}
                    });
        }
        styleVisibleSuggestionCards();
        if (mWiredSuggestions != suggestions) {
            mWiredSuggestions = suggestions;
            float slop = ViewConfiguration.get(mActivity).getScaledTouchSlop();
            // OmniboxSuggestionsContainer explicitly swallows blank-area touches above the
            // bottom-aligned suggestion list. Detect clean taps on empty dimmed backdrop and
            // dismiss search immediately.
            suggestions.setOnTouchListener(
                    new View.OnTouchListener() {
                        private float mDownX;
                        private float mDownY;
                        private boolean mTracking;

                        @Override
                        public boolean onTouch(View v, MotionEvent e) {
                            switch (e.getActionMasked()) {
                                case MotionEvent.ACTION_DOWN -> {
                                    mDownX = e.getX();
                                    mDownY = e.getY();
                                    mTracking = true;
                                }
                                case MotionEvent.ACTION_MOVE -> {
                                    if (mTracking
                                            && Math.hypot(e.getX() - mDownX, e.getY() - mDownY)
                                                    > slop) {
                                        mTracking = false;
                                    }
                                }
                                case MotionEvent.ACTION_UP -> {
                                    if (mTracking) {
                                        mTracking = false;
                                        dismissSearch();
                                        return true;
                                    }
                                }
                                case MotionEvent.ACTION_CANCEL -> mTracking = false;
                            }
                            return false;
                        }
                    });
            if (rv != null) {
                RecyclerView list = rv;
                list.setOnTouchListener(
                        new View.OnTouchListener() {
                            private float mDownX;
                            private float mDownY;
                            private boolean mTrackingBlank;

                            @Override
                            public boolean onTouch(View v, MotionEvent e) {
                                switch (e.getActionMasked()) {
                                    case MotionEvent.ACTION_DOWN -> {
                                        mDownX = e.getX();
                                        mDownY = e.getY();
                                        mTrackingBlank = isAboveSuggestionItems(list, mDownY);
                                    }
                                    case MotionEvent.ACTION_MOVE -> {
                                        if (mTrackingBlank
                                                && Math.hypot(
                                                                e.getX() - mDownX,
                                                                e.getY() - mDownY)
                                                        > slop) {
                                            mTrackingBlank = false;
                                        }
                                    }
                                    case MotionEvent.ACTION_UP -> {
                                        if (mTrackingBlank && isAboveSuggestionItems(list, e.getY())) {
                                            mTrackingBlank = false;
                                            dismissSearch();
                                            return true;
                                        }
                                        mTrackingBlank = false;
                                    }
                                    case MotionEvent.ACTION_CANCEL -> mTrackingBlank = false;
                                }
                                return false;
                            }
                        });
            }
        }
    }

    /**
     * Harmonizes visible omnibox suggestion cards with Bone's obsidian/alabaster theme: replaces
     * Chromium's near-black dark-mode rectangles and sharp square middle-row corners with calm
     * 16dp rounded cards aligned to the 12dp search pill below, removes black icon boxes, and
     * balances left/right inner spacing for icons and URL text.
     */
    private void styleVisibleSuggestionCards() {
        RecyclerView rv = mStyledSuggestionsList;
        if (rv == null || !rv.isAttachedToWindow()) return;
        for (int i = 0; i < rv.getChildCount(); i++) {
            styleSuggestionCard(rv.getChildAt(i));
        }
    }

    private void styleSuggestionCard(View child) {
        boolean isSuggestion = child instanceof BaseSuggestionView;
        boolean isCarousel = child instanceof RecyclerView;
        if (!isSuggestion && !isCarousel) return;

        float dp = mActivity.getResources().getDisplayMetrics().density;
        boolean incognito =
                mActivity.areTabModelsInitialized()
                        && mActivity.getTabModelSelector().isIncognitoSelected();
        boolean nightMode =
                (mActivity.getResources().getConfiguration().uiMode
                                & Configuration.UI_MODE_NIGHT_MASK)
                        == Configuration.UI_MODE_NIGHT_YES;
        int themeKey = (incognito ? 2 : (nightMode ? 1 : 0));

        // 1. Align outer horizontal margins exactly with the 12dp-inset search pill below and
        // give every suggestion a crisp vertical breathing gap so rows never merge into black
        // square blocks.
        int sideMargin = Math.round(12f * dp);
        int vertMargin = Math.round(3f * dp);
        ViewGroup.LayoutParams lp = child.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams mlp) {
            if (mlp.leftMargin != sideMargin
                    || mlp.rightMargin != sideMargin
                    || mlp.topMargin != vertMargin
                    || mlp.bottomMargin != vertMargin) {
                mlp.setMargins(sideMargin, vertMargin, sideMargin, vertMargin);
                child.setLayoutParams(mlp);
            }
        }

        // 2. Balance left/right inner spacing inside suggestion rows: SuggestionLayout centers the
        // 24dp decoration icon inside its 56dp slot (16dp left of icon, 16dp right to text) when
        // paddingStart is 0 — matching the search pill's 16dp/16dp spacing below to the pixel.
        if (isSuggestion) {
            int wantStart = 0;
            int wantEnd = Math.round(8f * dp);
            if (child.getPaddingStart() != wantStart || child.getPaddingEnd() != wantEnd) {
                child.setPaddingRelative(
                        wantStart, child.getPaddingTop(), wantEnd, child.getPaddingBottom());
            }
            if (child instanceof BaseSuggestionView<?> bsv) {
                // Ensure favicons / site icons never sit on an opaque black square background and
                // monochrome light/dark favicons (e.g., white GitHub mark on light card) stay crisp.
                if (bsv.decorationIcon.getBackground() != null) {
                    bsv.decorationIcon.setBackground(null);
                }
                fixMonochromeIconContrast(bsv.decorationIcon, nightMode || incognito);
            }
        } else if (isCarousel) {
            styleCarouselTiles((RecyclerView) child, nightMode || incognito, dp);
        }

        // 3. Replace Chromium's near-black dark-mode card background with Bone's calm rounded
        // card surface + subtle hairline stroke + ripple (re-applied if BaseSuggestionViewBinder
        // replaced the background drawable or if theme changed).
        Object tagged = child.getTag(TAG_BONE_SUGGESTION_THEME);
        boolean bgMatches =
                tagged instanceof Integer t
                        && t == themeKey
                        && child.getBackground() instanceof RippleDrawable;
        if (!bgMatches) {
            int fill =
                    incognito
                            ? 0xFF231A35
                            : (nightMode ? 0xFF1C1C25 : 0xFFFFFFFF);
            int stroke =
                    incognito
                            ? 0x26C4A7FF
                            : (nightMode ? 0x1AFFFFFF : 0x14000000);
            int ripple =
                    (nightMode || incognito) ? 0x24FFFFFF : 0x14000000;

            GradientDrawable card = new GradientDrawable();
            card.setCornerRadius(16f * dp);
            card.setColor(fill);
            card.setStroke(Math.max(1, Math.round(dp)), stroke);

            GradientDrawable mask = new GradientDrawable();
            mask.setCornerRadius(16f * dp);
            mask.setColor(Color.WHITE);

            child.setClipToOutline(false);
            child.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple), card, mask));
            child.setTag(TAG_BONE_SUGGESTION_THEME, themeKey);
        }
    }

    private static void styleCarouselTiles(RecyclerView carousel, boolean dark, float dp) {
        int tileFill = dark ? 0x16FFFFFF : 0x0C000000;
        int themeKey = dark ? 1 : 0;
        for (int i = 0; i < carousel.getChildCount(); i++) {
            View tile = carousel.getChildAt(i);
            if (tile.getBackground() != null) {
                tile.setBackground(null);
            }
            View iconBg = tile.findViewById(R.id.tile_view_icon_background);
            if (iconBg != null) {
                Object tagged = iconBg.getTag(TAG_BONE_SUGGESTION_THEME);
                if (!(tagged instanceof Integer t && t == themeKey)) {
                    GradientDrawable soft = new GradientDrawable();
                    soft.setCornerRadius(14f * dp);
                    soft.setColor(tileFill);
                    iconBg.setBackground(soft);
                    iconBg.setTag(TAG_BONE_SUGGESTION_THEME, themeKey);
                }
            }
            View icon = tile.findViewById(R.id.tile_view_icon);
            if (icon instanceof ImageView iv) {
                fixMonochromeIconContrast(iv, dark);
            }
        }
    }

    private static @Nullable BitmapDrawable unwrapBitmapDrawable(@Nullable Drawable d) {
        for (int depth = 0; depth < 6 && d != null; depth++) {
            if (d instanceof BitmapDrawable bd) return bd;
            if (d instanceof DrawableWrapper dw) {
                d = dw.getDrawable();
            } else if (d instanceof LayerDrawable ld && ld.getNumberOfLayers() > 0) {
                d = ld.getDrawable(ld.getNumberOfLayers() - 1);
            } else {
                return null;
            }
        }
        return null;
    }

    /**
     * Prevents cached all-white or all-black monochrome favicons (such as GitHub's white dark-mode
     * octocat on a light card) from vanishing against the surface, while leaving two-tone icons
     * with dark ink on white backgrounds (such as Wikipedia's [W]) and colorful favicons untouched.
     */
    private static void fixMonochromeIconContrast(ImageView iv, boolean darkSurface) {
        Drawable d = iv.getDrawable();
        BitmapDrawable bd = unwrapBitmapDrawable(d);
        Bitmap bmp = bd != null ? bd.getBitmap() : null;
        int key =
                (bmp != null ? System.identityHashCode(bmp) : System.identityHashCode(d)) * 31
                        + (darkSurface ? 1 : 0);
        Object prev = iv.getTag(TAG_BONE_ICON_STATE);
        if (prev instanceof Integer p && p == key) return;
        iv.setTag(TAG_BONE_ICON_STATE, key);

        if (bmp == null || bmp.isRecycled() || bmp.getWidth() < 4 || bmp.getHeight() < 4) {
            iv.clearColorFilter();
            return;
        }
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int stepX = Math.max(1, w / 6);
        int stepY = Math.max(1, h / 6);
        int opaqueCount = 0;
        int chromaticCount = 0;
        float lumaSum = 0f;
        float minLuma = 1f;
        float maxLuma = 0f;
        for (int y = stepY / 2; y < h; y += stepY) {
            for (int x = stepX / 2; x < w; x += stepX) {
                int c = bmp.getPixel(x, y);
                int a = Color.alpha(c);
                if (a < 80) continue;
                opaqueCount++;
                int r = Color.red(c);
                int g = Color.green(c);
                int b = Color.blue(c);
                int spread = Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b));
                if (spread > 28) chromaticCount++;
                float luma = (0.299f * r + 0.587f * g + 0.114f * b) / 255f;
                lumaSum += luma;
                if (luma < minLuma) minLuma = luma;
                if (luma > maxLuma) maxLuma = luma;
            }
        }
        if (opaqueCount == 0 || chromaticCount * 5 > opaqueCount) {
            iv.clearColorFilter();
            return;
        }
        float avgLuma = lumaSum / opaqueCount;
        // Only tint uniformly white glyphs (no dark foreground ink like Wikipedia's W) on light
        // surfaces, or uniformly black glyphs on dark surfaces.
        if (!darkSurface && avgLuma > 0.80f && minLuma > 0.60f) {
            iv.setColorFilter(new PorterDuffColorFilter(0xFF18181F, PorterDuff.Mode.SRC_IN));
        } else if (darkSurface && avgLuma < 0.20f && maxLuma < 0.40f) {
            iv.setColorFilter(new PorterDuffColorFilter(0xFFF2F2F7, PorterDuff.Mode.SRC_IN));
        } else {
            iv.clearColorFilter();
        }
    }

    /**
     * Returns true only when {@code y} lies in the empty dimmed backdrop strictly above the topmost
     * rendered suggestion card (so tapping group headers or divider gaps between cards never
     * accidentally dismisses Search).
     */
    private static boolean isAboveSuggestionItems(RecyclerView list, float y) {
        int count = list.getChildCount();
        if (count == 0) return true;
        int minTop = Integer.MAX_VALUE;
        for (int i = 0; i < count; i++) {
            View child = list.getChildAt(i);
            if (child.getVisibility() == View.VISIBLE) {
                minTop = Math.min(minTop, child.getTop());
            }
        }
        return minTop == Integer.MAX_VALUE || y < minTop;
    }

    private boolean keyboardShowing() {
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(mChromeView);
        return insets != null && insets.isVisible(WindowInsetsCompat.Type.ime());
    }

    private int navBarBottom() {
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(mChromeView);
        return insets == null ? 0 : insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom;
    }
}
