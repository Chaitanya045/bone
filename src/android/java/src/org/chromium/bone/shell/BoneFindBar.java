// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.shell;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Insets;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import androidx.core.view.WindowInsetsAnimationCompat;
import androidx.core.view.WindowInsetsCompat;

import org.chromium.bone.BoneBar;
import org.chromium.bone.ui.BoneIconDrawable;
import org.chromium.bone.ui.BoneIconDrawable.Glyph;
import org.chromium.bone.ui.BoneTheme;
import org.chromium.bone.ui.BoneUiKit;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.browser.app.ChromeActivity;
import org.chromium.chrome.browser.tab.Tab;
import org.chromium.chrome.browser.tab.TabObserver;
import org.chromium.components.find_in_page.FindInPageBridge;
import org.chromium.components.find_in_page.FindNotificationDetails;
import org.chromium.content_public.browser.WebContents;
import org.chromium.ui.base.WindowAndroid;
import org.chromium.ui.insets.InsetObserver;

import java.util.List;
import java.util.Locale;

/**
 * 100% Bone-owned Find-in-Page floating liquid-glass bar synced 1:1 above the keyboard.
 * Backed directly by Chromium's {@link FindInPageBridge}.
 */
@NullMarked
public final class BoneFindBar {
    private final ChromeActivity mActivity;
    private final BoneChromeView mChromeView;
    private final InputMethodManager mImm;

    private BoneTheme mTheme;
    private boolean mOpen, mBackRegistered, mSuppressText;
    private int mImeBottomPx;
    private @Nullable Tab mTab;
    private @Nullable FindInPageBridge mBridge;

    private @Nullable FrameLayout mOverlay;
    private @Nullable LinearLayout mPill;
    private @Nullable ImageView mLeadIcon, mPrevBtn, mNextBtn, mCloseBtn;
    private @Nullable EditText mInput;
    private @Nullable TextView mCount;

    private @Nullable InsetObserver mInsetObserver;
    private InsetObserver.@Nullable WindowInsetsAnimationListener mImeAnimListener;
    private InsetObserver.@Nullable WindowInsetObserver mInsetListener;

    private final OnBackInvokedCallback mBackCb = this::dismiss;

    private final TabObserver mTabObserver = new TabObserver() {
        @Override public void onFindResultAvailable(FindNotificationDetails result) {
            onFindResult(result);
        }
        @Override public void onClosingStateChanged(Tab tab, boolean closing) {
            if (closing) dismiss();
        }
        @Override public void onDestroyed(Tab tab) {
            dismiss();
        }
        @Override public void onContentChanged(Tab tab) {
            if (mOpen && tab.getWebContents() == null) dismiss();
        }
    };

    public BoneFindBar(ChromeActivity ca, BoneChromeView chromeView) {
        mActivity = ca;
        mChromeView = chromeView;
        mImm = (InputMethodManager) ca.getSystemService(Context.INPUT_METHOD_SERVICE);
        mTheme = BoneTheme.resolve(ca, false);
    }

    public boolean isOpen() { return mOpen; }

    public void open(@Nullable Tab tab) {
        if (mActivity.isActivityFinishingOrDestroyed() || tab == null || tab.isDestroyed()) return;
        WebContents wc = tab.getWebContents();
        if (wc == null) return;

        if (mOpen) {
            if (mTab == tab) {
                requestKeyboard();
                return;
            }
            dismiss();
        }

        mTab = tab;
        mBridge = new FindInPageBridge(wc);
        tab.addObserver(mTabObserver);
        mOpen = true;
        mTheme = BoneTheme.resolve(mActivity, tab.isIncognitoBranded());

        ensureViews();
        applyTheme();
        mChromeView.setFindActive(true);
        registerBack();

        String prev = mBridge.getPreviousFindText();
        if (mInput != null) {
            mSuppressText = true;
            mInput.setText(prev != null ? prev : "");
            mInput.selectAll();
            mSuppressText = false;
        }
        setCountState(0, 0, false);

        if (mOverlay != null && mPill != null) {
            mOverlay.setVisibility(View.VISIBLE);
            updatePillPosition(currentImeBottomPx());
            mPill.animate().cancel();
            mPill.setAlpha(0f);
            mPill.setTranslationY(mTheme.dp(14));
            mPill.animate().alpha(1f).translationY(0f).setDuration(170L).start();
        }

        if (!TextUtils.isEmpty(prev)) {
            mBridge.startFinding(prev, true, false);
        }
        requestKeyboard();
        if (mOverlay != null) mOverlay.postDelayed(this::requestKeyboard, 80L);
    }

    public void dismiss() {
        if (!mOpen) return;
        mOpen = false;
        unregisterBack();
        hideKeyboard();
        if (mInput != null) mInput.clearFocus();

        if (mBridge != null) {
            try { mBridge.stopFinding(true); } catch (RuntimeException ignored) {}
            try { mBridge.destroy(); } catch (RuntimeException ignored) {}
            mBridge = null;
        }
        if (mTab != null) {
            mTab.removeObserver(mTabObserver);
            mTab = null;
        }
        if (mOverlay != null) {
            mOverlay.setVisibility(View.GONE);
        }
        mChromeView.setFindActive(false);
    }

    public void destroy() {
        dismiss();
        detachInsets();
        if (mOverlay != null && mOverlay.getParent() instanceof ViewGroup p) {
            p.removeView(mOverlay);
            mOverlay = null;
        }
    }

    private void ensureViews() {
        if (mOverlay != null) return;
        View content = mActivity.findViewById(android.R.id.content);
        if (!(content instanceof ViewGroup parent)) return;

        FrameLayout overlay = new FrameLayout(mActivity);
        overlay.setVisibility(View.GONE);
        overlay.setClipChildren(false);
        overlay.setClipToPadding(false);
        overlay.setElevation(mTheme.dp(14));

        LinearLayout pill = BoneUiKit.row(mActivity, Gravity.CENTER_VERTICAL);
        pill.setClickable(true);
        pill.setPaddingRelative(mTheme.dp(14), 0, mTheme.dp(6), 0);
        pill.setElevation(mTheme.dp(BoneTheme.PILL_ELEVATION_DP));
        pill.setOutlineProvider(BoneUiKit.PILL_OUTLINE);
        pill.setClipToOutline(true);

        ImageView lead = new ImageView(mActivity);
        lead.setScaleType(ImageView.ScaleType.CENTER);
        LinearLayout.LayoutParams leadLp = BoneUiKit.lp(mTheme.dp(22), mTheme.dp(22));
        leadLp.setMarginEnd(mTheme.dp(10));
        pill.addView(lead, leadLp);

        EditText input = new EditText(mActivity);
        input.setBackground(null);
        input.setPadding(0, 0, mTheme.dp(6), 0);
        input.setSingleLine(true);
        input.setHint("Find in page");
        input.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        input.setTypeface(BoneTheme.TYPE_MEDIUM);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) {}
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                if (mSuppressText || !mOpen || mBridge == null) return;
                String q = s.toString();
                if (q.isEmpty()) {
                    mBridge.stopFinding(true);
                    setCountState(0, 0, false);
                } else {
                    mBridge.startFinding(q, true, false);
                }
            }
        });
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN)) {
                stepMatch(true);
                return true;
            }
            return false;
        });
        pill.addView(input, BoneUiKit.lpWeight(0, -1, 1f));

        TextView count = BoneUiKit.singleLine(mActivity, "", 12.5f, mTheme.subInk, BoneTheme.TYPE_MEDIUM);
        count.setPaddingRelative(mTheme.dp(4), 0, mTheme.dp(4), 0);
        count.setVisibility(View.GONE);
        pill.addView(count, BoneUiKit.lp(-2, -2));

        ImageView prev = BoneUiKit.iconButton(
                mActivity, mTheme, Glyph.CHEVRON_UP, 36, 16f, 2f, 0, mTheme.ink, "Previous match", () -> {
                    BoneUiKit.hapticTick(pill);
                    stepMatch(false);
                });
        ImageView next = BoneUiKit.iconButton(
                mActivity, mTheme, Glyph.CHEVRON_DOWN, 36, 16f, 2f, 0, mTheme.ink, "Next match", () -> {
                    BoneUiKit.hapticTick(pill);
                    stepMatch(true);
                });
        ImageView close = BoneUiKit.iconButton(
                mActivity, mTheme, Glyph.CLOSE, 38, 16f, 2f, 0, mTheme.ink, "Close find", () -> {
                    BoneUiKit.hapticTick(pill);
                    dismiss();
                });
        pill.addView(prev);
        pill.addView(next);
        pill.addView(close);

        FrameLayout.LayoutParams pLp = new FrameLayout.LayoutParams(-1, mTheme.dp(BoneBar.PILL_DP), Gravity.BOTTOM);
        overlay.addView(pill, pLp);
        parent.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        mOverlay = overlay;
        mPill = pill;
        mLeadIcon = lead;
        mInput = input;
        mCount = count;
        mPrevBtn = prev;
        mNextBtn = next;
        mCloseBtn = close;
        attachInsets();
    }

    private void applyTheme() {
        BoneTheme t = mTheme;
        if (mPill != null) {
            mPill.setBackground(BoneUiKit.roundedRect(t.cardBg, t.dockRim, t.hairlinePx(), 100f * t.dp));
        }
        if (mLeadIcon != null) {
            mLeadIcon.setImageDrawable(new BoneIconDrawable(t.dp, Glyph.FIND, 19f, 1.9f).setColor(t.subInk));
        }
        if (mInput != null) {
            mInput.setTextColor(t.ink);
            mInput.setHintTextColor(t.subInk);
        }
        if (mCount != null) mCount.setTextColor(t.subInk);
        if (mPrevBtn != null) mPrevBtn.setImageDrawable(new BoneIconDrawable(t.dp, Glyph.CHEVRON_UP, 16f, 2f).setColor(t.ink));
        if (mNextBtn != null) mNextBtn.setImageDrawable(new BoneIconDrawable(t.dp, Glyph.CHEVRON_DOWN, 16f, 2f).setColor(t.ink));
        if (mCloseBtn != null) mCloseBtn.setImageDrawable(new BoneIconDrawable(t.dp, Glyph.CLOSE, 16f, 2f).setColor(t.ink));
    }

    private void stepMatch(boolean forward) {
        if (!mOpen || mBridge == null || mInput == null) return;
        String q = mInput.getText().toString();
        if (q.isEmpty()) return;
        hideKeyboard();
        mBridge.startFinding(q, forward, false);
        mBridge.activateFindInPageResultForAccessibility();
    }

    private void onFindResult(FindNotificationDetails r) {
        if (!mOpen) return;
        boolean hasQuery = mInput != null && !mInput.getText().toString().isEmpty();
        setCountState(Math.max(0, r.activeMatchOrdinal), Math.max(0, r.numberOfMatches), hasQuery);
    }

    private void setCountState(int active, int total, boolean show) {
        if (mCount != null) {
            if (!show) {
                mCount.setVisibility(View.GONE);
            } else {
                mCount.setVisibility(View.VISIBLE);
                mCount.setText(String.format(Locale.US, "%d/%d", total > 0 ? active : 0, total));
                mCount.setTextColor(total == 0 ? mTheme.destructive : mTheme.subInk);
            }
        }
        boolean navEnabled = show && total > 0;
        if (mPrevBtn != null) { mPrevBtn.setEnabled(navEnabled); mPrevBtn.setAlpha(navEnabled ? 1f : 0.32f); }
        if (mNextBtn != null) { mNextBtn.setEnabled(navEnabled); mNextBtn.setAlpha(navEnabled ? 1f : 0.32f); }
    }

    private void updatePillPosition(int imeBottomScreenPx) {
        if (mPill == null || mOverlay == null) return;
        WindowInsets in = mOverlay.getRootWindowInsets();
        if (in == null) in = mChromeView.getRootWindowInsets();
        Insets sys = in != null ? in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()) : Insets.NONE;
        int sideL = mTheme.dp(12) + sys.left;
        int sideR = mTheme.dp(12) + sys.right;
        int[] loc = new int[2];
        mOverlay.getLocationInWindow(loc);
        View root = mOverlay.getRootView();
        int gapBelow = (root != null && root.getHeight() > 0 && mOverlay.getHeight() > 0)
                ? Math.max(0, root.getHeight() - (loc[1] + mOverlay.getHeight())) : 0;
        int imeOverlap = Math.max(0, imeBottomScreenPx - gapBelow);
        int restBot = Math.max(
                mTheme.dp(4), BoneBar.dockInsets(mChromeView).navBottom() + mTheme.dp(4) - gapBelow);
        int bot = imeBottomScreenPx > 0 ? Math.max(mTheme.dp(10), imeOverlap + mTheme.dp(10)) : restBot;

        if (mPill.getLayoutParams() instanceof FrameLayout.LayoutParams lp) {
            if (lp.leftMargin != sideL || lp.rightMargin != sideR || lp.bottomMargin != bot) {
                lp.leftMargin = sideL;
                lp.rightMargin = sideR;
                lp.bottomMargin = bot;
                mPill.setLayoutParams(lp);
            }
        }
    }

    private void attachInsets() {
        if (mInsetObserver != null) return;
        WindowAndroid wa = mActivity.getWindowAndroid();
        InsetObserver io = wa != null ? wa.getInsetObserver() : null;
        if (io == null) return;
        mInsetObserver = io;
        mImeAnimListener = new InsetObserver.WindowInsetsAnimationListener() {
            @Override public void onPrepare(WindowInsetsAnimationCompat anim) {}
            @Override public void onStart(WindowInsetsAnimationCompat anim, WindowInsetsAnimationCompat.BoundsCompat b) {}
            @Override public void onProgress(WindowInsetsCompat insets, List<WindowInsetsAnimationCompat> running) {
                if (!mOpen) return;
                for (WindowInsetsAnimationCompat a : running) {
                    if ((a.getTypeMask() & WindowInsetsCompat.Type.ime()) != 0) {
                        mImeBottomPx = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom;
                        updatePillPosition(mImeBottomPx);
                        break;
                    }
                }
            }
            @Override public void onEnd(WindowInsetsAnimationCompat anim) {
                if (!mOpen) return;
                mImeBottomPx = currentImeBottomPx();
                updatePillPosition(mImeBottomPx);
            }
        };
        mInsetListener = new InsetObserver.WindowInsetObserver() {
            @Override public void onKeyboardInsetChanged(int inset) {
                if (!mOpen) return;
                mImeBottomPx = currentImeBottomPx();
                updatePillPosition(mImeBottomPx);
            }
            @Override public void onInsetChanged() {
                if (mOpen) updatePillPosition(currentImeBottomPx());
            }
        };
        io.addWindowInsetsAnimationListener(mImeAnimListener);
        io.addObserver(mInsetListener);
    }

    private void detachInsets() {
        if (mInsetObserver != null) {
            if (mImeAnimListener != null) mInsetObserver.removeWindowInsetsAnimationListener(mImeAnimListener);
            if (mInsetListener != null) mInsetObserver.removeObserver(mInsetListener);
        }
        mInsetObserver = null;
        mImeAnimListener = null;
        mInsetListener = null;
    }

    private void requestKeyboard() {
        if (!mOpen || mInput == null) return;
        mInput.requestFocus();
        android.view.WindowInsetsController ic = mInput.getWindowInsetsController();
        if (ic != null) ic.show(WindowInsets.Type.ime());
        if (mImm != null) mImm.showSoftInput(mInput, InputMethodManager.SHOW_IMPLICIT);
    }

    private void hideKeyboard() {
        if (mInput != null && mImm != null) mImm.hideSoftInputFromWindow(mInput.getWindowToken(), 0);
    }

    private int currentImeBottomPx() {
        WindowInsets in = mChromeView.getRootWindowInsets();
        return in != null ? in.getInsets(WindowInsets.Type.ime()).bottom : mImeBottomPx;
    }

    private void registerBack() {
        if (mBackRegistered) return;
        try {
            mActivity.getOnBackInvokedDispatcher()
                    .registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, mBackCb);
            mBackRegistered = true;
        } catch (RuntimeException ignored) {}
    }

    private void unregisterBack() {
        if (!mBackRegistered) return;
        mBackRegistered = false;
        try { mActivity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(mBackCb); }
        catch (RuntimeException ignored) {}
    }
}
