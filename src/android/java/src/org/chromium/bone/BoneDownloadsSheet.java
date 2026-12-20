// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.chromium.bone.ui.BoneFormatters;
import org.chromium.bone.ui.BoneIconDrawable.Glyph;
import org.chromium.bone.ui.BoneMenu;
import org.chromium.bone.ui.BoneSheetHost;
import org.chromium.bone.ui.BoneTheme;
import org.chromium.bone.ui.BoneUiKit;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.browser.app.ChromeActivity;
import org.chromium.chrome.browser.download.items.OfflineContentAggregatorFactory;
import org.chromium.chrome.browser.profiles.OtrProfileId;
import org.chromium.chrome.browser.profiles.Profile;
import org.chromium.chrome.browser.profiles.ProfileManager;
import org.chromium.components.offline_items_collection.ContentId;
import org.chromium.components.offline_items_collection.LaunchLocation;
import org.chromium.components.offline_items_collection.OfflineContentProvider;
import org.chromium.components.offline_items_collection.OfflineItem;
import org.chromium.components.offline_items_collection.OfflineItemState;
import org.chromium.components.offline_items_collection.OpenParams;
import org.chromium.components.offline_items_collection.UpdateDelta;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Native Downloads manager page (mounted inside Control Center or standalone via {@link #tryShow}). */
@NullMarked
public final class BoneDownloadsSheet implements BoneSheetHost.Page {
    private static @Nullable BoneSheetHost sStandaloneHost;

    private final ChromeActivity mActivity;
    private final BoneTheme mTheme;
    private final LinearLayout mRoot, mContent;
    private final TextView mSubtitle;
    private final ScrollView mScroll;
    private final Map<ContentId, OfflineItem> mItems = new LinkedHashMap<>();
    private @Nullable OfflineContentProvider mProvider;
    private @Nullable BoneMenu mActiveMenu;
    private boolean mDestroyed, mRenderPending;

    private final OfflineContentProvider.Observer mObserver = new OfflineContentProvider.Observer() {
        @Override public void onItemsAdded(List<OfflineItem> items) {
            boolean dirty = false;
            for (OfflineItem i : items) if (accept(i)) { mItems.put(i.id, i); dirty = true; }
            if (dirty) scheduleRender(true);
        }
        @Override public void onItemRemoved(ContentId id) {
            if (mItems.remove(id) != null) scheduleRender(true);
        }
        @Override public void onItemUpdated(OfflineItem i, UpdateDelta d) {
            if (accept(i)) {
                OfflineItem prev = mItems.put(i.id, i);
                scheduleRender(prev == null || prev.state != i.state);
            } else if (mItems.remove(i.id) != null) {
                scheduleRender(true);
            }
        }
    };

    public static boolean tryShow(@Nullable Activity activity, @Nullable OtrProfileId otrId) {
        if (!(activity instanceof ChromeActivity ca) || ca.isActivityFinishingOrDestroyed()) return false;
        Profile profile = null;
        try {
            Profile reg = ProfileManager.getLastUsedRegularProfile();
            profile = (OtrProfileId.isOffTheRecord(otrId) && otrId != null) ? reg.getOffTheRecordProfile(otrId, false) : reg;
        } catch (Throwable ignored) {}
        if (sStandaloneHost != null) sStandaloneHost.dismissImmediate();
        BoneTheme t = BoneTheme.resolve(ca, profile != null && profile.isOffTheRecord());
        Profile fp = profile;
        BoneSheetHost[] ref = new BoneSheetHost[1];
        ref[0] = BoneSheetHost.showStandalonePage(
                ca, t, host -> new BoneDownloadsSheet(ca, fp, t, false, () -> host.dismissAnimated(null)),
                () -> { if (sStandaloneHost == ref[0]) sStandaloneHost = null; });
        sStandaloneHost = ref[0];
        return true;
    }

    public static BoneSheetHost.Page createPage(ChromeActivity ca, @Nullable Profile profile, Runnable onBack) {
        BoneTheme t = BoneTheme.resolve(ca, profile != null && profile.isOffTheRecord());
        return new BoneDownloadsSheet(ca, profile, t, true, onBack);
    }

    private BoneDownloadsSheet(
            ChromeActivity ca, @Nullable Profile profile, BoneTheme t, boolean showBack, Runnable onAction) {
        mActivity = ca;
        mTheme = t;
        mRoot = BoneUiKit.col(ca);

        TextView[] subRef = new TextView[1];
        mRoot.addView(BoneUiKit.sheetHeader(ca, t, "Downloads", subRef, showBack, onAction), BoneUiKit.lp(-1, -2));
        mSubtitle = subRef[0];

        mScroll = new ScrollView(ca);
        mScroll.setFillViewport(true);
        mScroll.setVerticalScrollBarEnabled(false);
        mContent = BoneUiKit.col(ca);
        mScroll.addView(mContent, new ScrollView.LayoutParams(-1, -2));
        mRoot.addView(mScroll, BoneUiKit.lpWeight(-1, 0, 1f));

        try {
            mProvider = OfflineContentAggregatorFactory.get();
            mProvider.addObserver(mObserver);
            mProvider.getAllItems(items -> {
                if (mDestroyed) return;
                mItems.clear();
                if (items != null) for (OfflineItem i : items) if (accept(i)) mItems.put(i.id, i);
                renderList();
            });
        } catch (Throwable ignored) {
            renderList();
        }
    }

    @Override public View view() { return mRoot; }
    @Override public ScrollView scrollView() { return mScroll; }
    @Override public void setHorizontalPadding(int l, int r) { mRoot.setPadding(l, 0, r, 0); }
    @Override public void setBottomPadding(int b) { mContent.setPadding(0, mTheme.dp(4), 0, b); }

    @Override
    public void destroy() {
        mDestroyed = true;
        if (mActiveMenu != null) { mActiveMenu.dismiss(); mActiveMenu = null; }
        if (mProvider != null) { mProvider.removeObserver(mObserver); mProvider = null; }
    }

    private static boolean accept(@Nullable OfflineItem i) {
        return i != null && i.id != null && !i.isTransient && !i.isSuggested
                && i.state != OfflineItemState.CANCELLED;
    }

    private void scheduleRender(boolean immediate) {
        if (mDestroyed) return;
        if (immediate) { renderList(); return; }
        if (mRenderPending) return;
        mRenderPending = true;
        mRoot.postDelayed(() -> { mRenderPending = false; if (!mDestroyed) renderList(); }, 160L);
    }

    private void renderList() {
        if (mDestroyed) return;
        List<OfflineItem> active = new ArrayList<>(), done = new ArrayList<>();
        for (OfflineItem i : mItems.values()) {
            if (i.state == OfflineItemState.COMPLETE) done.add(i);
            else active.add(i);
        }
        active.sort((a, b) -> Long.compare(itemTime(b), itemTime(a)));
        done.sort((a, b) -> Long.compare(itemTime(b), itemTime(a)));

        long totalBytes = 0L;
        for (OfflineItem i : done) if (i.totalSizeBytes > 0L) totalBytes += i.totalSizeBytes;
        String doneLabel = done.size() + (done.size() == 1 ? " file" : " files")
                + (totalBytes > 0L ? " (" + BoneFormatters.formatBytes(totalBytes) + ")" : "");
        mSubtitle.setText(active.isEmpty() && done.isEmpty()
                ? "Interrupted downloads resume automatically"
                : (!active.isEmpty() ? active.size() + " active" + (done.isEmpty() ? "" : " · " + done.size() + " completed")
                        : doneLabel));

        mContent.removeAllViews();
        if (active.isEmpty() && done.isEmpty()) {
            mContent.addView(BoneUiKit.emptyState(
                    mActivity, mTheme, Glyph.DOWNLOADS, "No downloads yet",
                    "Files you download appear here. Paused or interrupted downloads resume right where they left off."));
            return;
        }
        for (OfflineItem i : active) {
            LinearLayout.LayoutParams lp = BoneUiKit.lp(-1, -2);
            lp.bottomMargin = mTheme.dp(10);
            mContent.addView(buildActiveCard(i), lp);
        }
        BoneUiKit.renderDateGroups(mActivity, mTheme, mContent, done, BoneDownloadsSheet::itemTime, this::buildDoneRow);
    }

    private View buildActiveCard(OfflineItem i) {
        LinearLayout card = BoneUiKit.groupedCard(mActivity, mTheme);
        card.setPadding(mTheme.dp(14), mTheme.dp(12), mTheme.dp(14), mTheme.dp(12));
        card.addView(BoneUiKit.singleLine(mActivity, titleOf(i), 14.5f, mTheme.ink, BoneTheme.TYPE_MEDIUM));

        int statusCol = switch (i.state) {
            case OfflineItemState.FAILED -> mTheme.destructive;
            case OfflineItemState.PAUSED, OfflineItemState.INTERRUPTED -> mTheme.warning;
            default -> mTheme.subInk;
        };
        TextView st = BoneUiKit.singleLine(mActivity, activeStatus(i), 12.5f, statusCol, BoneTheme.TYPE_REGULAR);
        LinearLayout.LayoutParams sLp = BoneUiKit.lp(-1, -2);
        sLp.topMargin = mTheme.dp(2);
        card.addView(st, sLp);

        ProgressBar pb = new ProgressBar(mActivity, null, android.R.attr.progressBarStyleHorizontal);
        boolean det = i.totalSizeBytes > 0L || (i.progress != null && i.progress.max != null && i.progress.max > 0L);
        pb.setIndeterminate(!det && i.state == OfflineItemState.IN_PROGRESS);
        if (det) {
            pb.setMax(1000);
            long cur = i.totalSizeBytes > 0L ? i.receivedBytes : (i.progress != null ? i.progress.value : 0L);
            long tot = i.totalSizeBytes > 0L ? i.totalSizeBytes : (i.progress != null && i.progress.max != null ? i.progress.max : 1L);
            pb.setProgress(Math.round(1000f * Math.max(0f, Math.min(1f, (float) cur / Math.max(1L, tot)))));
        }
        ColorStateList tint = ColorStateList.valueOf(
                i.state == OfflineItemState.FAILED ? mTheme.destructive
                        : BoneTheme.accentHighlight(mActivity, mTheme.dark, mTheme.incognito));
        pb.setProgressTintList(tint);
        pb.setIndeterminateTintList(tint);
        pb.setProgressBackgroundTintList(ColorStateList.valueOf(mTheme.hairline));
        LinearLayout.LayoutParams pLp = BoneUiKit.lp(-1, mTheme.dp(10));
        pLp.topMargin = mTheme.dp(8);
        card.addView(pb, pLp);

        LinearLayout btns = BoneUiKit.row(mActivity, Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams bLp = BoneUiKit.lp(-1, -2);
        bLp.topMargin = mTheme.dp(10);
        boolean inProg = i.state == OfflineItemState.IN_PROGRESS || i.state == OfflineItemState.PENDING;
        TextView act = makePill(inProg ? "Pause" : (i.isResumable ? "Resume" : "Retry"), mTheme.surfaceBg, mTheme.ink, () -> {
            if (mProvider == null) return;
            if (inProg) mProvider.pauseDownload(i.id);
            else mProvider.resumeDownload(i.id);
        });
        LinearLayout.LayoutParams aLp = BoneUiKit.lpWeight(0, mTheme.dp(34), 1f);
        aLp.setMarginEnd(mTheme.dp(8));
        btns.addView(act, aLp);
        btns.addView(makePill("Cancel", mTheme.surfaceBg, mTheme.destructive, () -> {
            if (mProvider != null) mProvider.cancelDownload(i.id);
        }), BoneUiKit.lpWeight(0, mTheme.dp(34), 1f));
        card.addView(btns, bLp);
        return card;
    }

    private View buildDoneRow(OfflineItem i) {
        TextView badge = BoneUiKit.singleLine(mActivity, fileTag(titleOf(i)), 10.5f, mTheme.ink, BoneTheme.TYPE_MEDIUM_BOLD);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(BoneUiKit.roundedRect(mTheme.surfaceBg, mTheme.surfaceBorder, mTheme.hairlinePx(), mTheme.dp(10)));

        String size = i.totalSizeBytes > 0L ? BoneFormatters.formatBytes(i.totalSizeBytes) : "";
        String host = i.url != null && i.url.isValid() ? BoneFormatters.stripWww(i.url.getHost()) : "";
        String time = itemTime(i) > 0L ? DateFormat.getTimeFormat(mActivity).format(itemTime(i)) : "";
        StringBuilder sb = new StringBuilder();
        for (String p : new String[] {size, host, time}) {
            if (!p.isEmpty()) { if (sb.length() > 0) sb.append(" · "); sb.append(p); }
        }
        String meta = sb.toString();

        return BoneUiKit.listRow(mActivity, mTheme, badge, titleOf(i), meta, () -> {
            if (mProvider == null) return;
            OpenParams p = new OpenParams(LaunchLocation.DOWNLOAD_HOME);
            p.openInIncognito = mTheme.incognito;
            mProvider.openItem(p, i.id);
        }, anchor -> {
            if (mActiveMenu != null) mActiveMenu.dismiss();
            BoneMenu m = new BoneMenu(mActivity).incognito(mTheme.incognito).header(titleOf(i));
            if (i.filePath != null && !i.filePath.isEmpty()) {
                m.add(Glyph.SHARE, "Share", () -> shareItem(i));
            }
            if (i.url != null && i.url.isValid()) {
                m.add(Glyph.COPY, "Copy link", () -> {
                    org.chromium.ui.base.Clipboard.getInstance().copyUrlToClipboard(i.url);
                    BoneBrowser.showSnackbarFrom(mActivity, "Link copied");
                });
            }
            m.add(Glyph.CLOSE, "Delete", () -> {
                if (mProvider != null) mProvider.removeItem(i.id);
            }, true, true);
            mActiveMenu = m;
            m.show(anchor);
        });
    }

    private TextView makePill(String label, int bg, int ink, Runnable onClick) {
        TextView tv = BoneUiKit.singleLine(mActivity, label, 13f, ink, BoneTheme.TYPE_MEDIUM);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(BoneUiKit.ripple(bg, mTheme.surfaceBorder, mTheme.hairlinePx(), mTheme.dp(10), mTheme.ripple));
        tv.setClickable(true);
        tv.setFocusable(true);
        tv.setOnClickListener(v -> { BoneUiKit.hapticTick(v); onClick.run(); });
        return tv;
    }

    private void shareItem(OfflineItem i) {
        try {
            Uri uri = i.filePath.startsWith("content://") ? Uri.parse(i.filePath) : Uri.parse("file://" + i.filePath);
            Intent intent = new Intent(Intent.ACTION_SEND)
                    .setType(i.mimeType != null && !i.mimeType.isEmpty() ? i.mimeType : "*/*")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            mActivity.startActivity(Intent.createChooser(intent, titleOf(i)));
        } catch (RuntimeException ignored) {}
    }

    private static String activeStatus(OfflineItem i) {
        String bytes = i.totalSizeBytes > 0L
                ? BoneFormatters.formatBytes(i.receivedBytes) + " / " + BoneFormatters.formatBytes(i.totalSizeBytes)
                : BoneFormatters.formatBytes(i.receivedBytes);
        return switch (i.state) {
            case OfflineItemState.PAUSED -> "Paused · " + bytes;
            case OfflineItemState.INTERRUPTED -> "Interrupted · " + bytes;
            case OfflineItemState.FAILED -> "Failed";
            case OfflineItemState.PENDING -> "Pending…";
            default -> {
                String rem = BoneFormatters.formatRemaining(i.timeRemainingMs);
                yield rem.isEmpty() ? bytes : bytes + " · " + rem;
            }
        };
    }

    private static String titleOf(OfflineItem i) {
        if (i.title != null && !i.title.isEmpty()) return i.title;
        return i.url != null && i.url.isValid() ? BoneFormatters.cleanHost(i.url.getSpec()) : "Download";
    }

    private static long itemTime(OfflineItem i) {
        return i.completionTimeMs > 0L ? i.completionTimeMs : i.creationTimeMs;
    }

    private static String fileTag(String name) {
        int dot = name.lastIndexOf('.');
        if (dot > 0 && dot < name.length() - 1) {
            String ext = name.substring(dot + 1).toUpperCase(Locale.US);
            return ext.length() <= 4 ? ext : ext.substring(0, 4);
        }
        return "FILE";
    }
}
