// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.ai.ui;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.Rational;
import android.view.WindowManager;

import androidx.core.app.PictureInPictureModeChangedInfo;
import androidx.core.util.Consumer;

import org.chromium.base.Log;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.chrome.R;
import org.chromium.chrome.browser.actor.background_tabs.OffscreenRenderingManager;
import org.chromium.chrome.browser.app.ChromeActivity;
import org.chromium.chrome.browser.tab.Tab;

import java.util.Collections;

/**
 * Keeps the screen awake while Bone's AI agent is working, and automatically transitions Bone into
 * an Android Picture-in-Picture mini-window when the user swipes Home so the agent keeps running
 * while the user uses other apps (just like Google Maps navigation).
 *
 * <p>Uses Chromium's {@link OffscreenRenderingManager} during PiP so the active tab continues
 * rendering at full phone resolution for accurate DOM snapshots, taps, and screenshots.
 */
@NullMarked
public final class BoneAiPipController {
    private static final String TAG = "BoneAiPip";
    private static final String ACTION_STOP = "org.chromium.bone.ai.ACTION_PIP_STOP";
    private static final String CHANNEL_ID = "bone_ai_agent";
    private static final int NOTIF_ID = 94101;

    public interface Listener {
        void onPipStopRequested();

        void onPipChanged(boolean inPip);
    }

    private final ChromeActivity mActivity;
    private final Listener mListener;
    private final Consumer<PictureInPictureModeChangedInfo> mPipListener = this::onPipModeChanged;
    private final BroadcastReceiver mStopReceiver =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (ACTION_STOP.equals(intent.getAction())) {
                        mListener.onPipStopRequested();
                    }
                }
            };

    private boolean mAgentActive;
    private boolean mInPip;
    private boolean mReceiverRegistered;
    private @Nullable Tab mOffscreenTab;
    private int mNormalWidth;
    private int mNormalHeight;

    public BoneAiPipController(ChromeActivity activity, Listener listener) {
        mActivity = activity;
        mListener = listener;
        mActivity.addOnPictureInPictureModeChangedListener(mPipListener);
        IntentFilter filter = new IntentFilter(ACTION_STOP);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            mActivity.registerReceiver(mStopReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            mActivity.registerReceiver(mStopReceiver, filter);
        }
        mReceiverRegistered = true;
    }

    public boolean isInPip() {
        return mInPip;
    }

    public void setAgentRunning(boolean running, @Nullable Tab activeTab) {
        mAgentActive = running;
        if (mActivity.isActivityFinishingOrDestroyed()) return;

        if (running) {
            mActivity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            DisplayMetrics dm = mActivity.getResources().getDisplayMetrics();
            mNormalWidth = dm.widthPixels;
            mNormalHeight = dm.heightPixels;
            mOffscreenTab = activeTab;
            updatePipParams(/* autoEnter= */ true);
        } else {
            mActivity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            updatePipParams(/* autoEnter= */ false);
            stopOffscreenIfActive();
        }
    }

    private void updatePipParams(boolean autoEnter) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return;
        try {
            PictureInPictureParams.Builder builder =
                    new PictureInPictureParams.Builder()
                            .setAutoEnterEnabled(autoEnter)
                            .setAspectRatio(new Rational(9, 16));
            if (autoEnter) {
                Intent stopIntent = new Intent(ACTION_STOP).setPackage(mActivity.getPackageName());
                PendingIntent pi =
                        PendingIntent.getBroadcast(
                                mActivity,
                                1,
                                stopIntent,
                                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                RemoteAction stopAction =
                        new RemoteAction(
                                Icon.createWithResource(mActivity, R.drawable.btn_close),
                                "Stop",
                                "Stop Bone AI",
                                pi);
                builder.setActions(Collections.singletonList(stopAction));
            } else {
                builder.setActions(Collections.emptyList());
            }
            mActivity.setPictureInPictureParams(builder.build());
        } catch (Exception e) {
            Log.w(TAG, "Failed to update PiP params", e);
        }
    }

    private void onPipModeChanged(PictureInPictureModeChangedInfo info) {
        boolean inPip = info.isInPictureInPictureMode();
        if (mInPip == inPip) return;
        mInPip = inPip;
        if (inPip && mAgentActive && mOffscreenTab != null && !mOffscreenTab.isDestroyed()) {
            try {
                OffscreenRenderingManager.getInstance()
                        .startOffscreenRendering(
                                mOffscreenTab,
                                Math.max(360, mNormalWidth),
                                Math.max(640, mNormalHeight));
            } catch (Exception e) {
                Log.w(TAG, "Offscreen rendering failed in PiP", e);
            }
        } else if (!inPip) {
            stopOffscreenIfActive();
            cancelNotification();
        }
        mListener.onPipChanged(inPip);
    }

    /** Posts a tap-to-return notification when the agent yields or finishes while minimized. */
    public void notifyIfInPip(String title, String body) {
        if (!mInPip) return;
        try {
            NotificationManager nm =
                    (NotificationManager) mActivity.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch =
                        new NotificationChannel(
                                CHANNEL_ID,
                                "Bone AI Agent",
                                NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("Alerts when Bone AI finishes or needs your input.");
                nm.createNotificationChannel(ch);
            }
            Intent reopen = new Intent(mActivity, mActivity.getClass());
            reopen.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent contentPi =
                    PendingIntent.getActivity(
                            mActivity,
                            2,
                            reopen,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder nb =
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                            ? new Notification.Builder(mActivity, CHANNEL_ID)
                            : new Notification.Builder(mActivity);
            Notification notif =
                    nb.setSmallIcon(R.drawable.ic_chrome)
                            .setContentTitle(title)
                            .setContentText(body)
                            .setAutoCancel(true)
                            .setContentIntent(contentPi)
                            .build();
            nm.notify(NOTIF_ID, notif);
        } catch (Exception e) {
            Log.w(TAG, "Unable to post AI notification", e);
        }
    }

    private void cancelNotification() {
        try {
            NotificationManager nm =
                    (NotificationManager) mActivity.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_ID);
        } catch (Exception ignored) {
        }
    }

    private void stopOffscreenIfActive() {
        Tab tab = mOffscreenTab;
        if (tab != null && !tab.isDestroyed()) {
            try {
                OffscreenRenderingManager.getInstance().stopOffscreenRendering(tab);
            } catch (Exception ignored) {
            }
        }
        mOffscreenTab = null;
    }

    public void destroy() {
        mActivity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        stopOffscreenIfActive();
        cancelNotification();
        mActivity.removeOnPictureInPictureModeChangedListener(mPipListener);
        if (mReceiverRegistered) {
            try {
                mActivity.unregisterReceiver(mStopReceiver);
            } catch (Exception ignored) {
            }
            mReceiverRegistered = false;
        }
    }
}
