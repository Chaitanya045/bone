// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone.qr;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Insets;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import com.google.android.gms.vision.CameraSource;
import com.google.android.gms.vision.Detector;
import com.google.android.gms.vision.barcode.Barcode;
import com.google.android.gms.vision.barcode.BarcodeDetector;

import org.chromium.base.ActivityState;
import org.chromium.base.ApplicationStatus;
import org.chromium.base.Log;
import org.chromium.bone.ui.BoneIconDrawable.Glyph;
import org.chromium.bone.ui.BoneTheme;
import org.chromium.bone.ui.BoneUiKit;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.ui.base.WindowAndroid;
import org.chromium.ui.widget.Toast;

import java.util.function.Consumer;

/** Full-screen QR scanner backed by Play Services {@link CameraSource} and {@link BarcodeDetector}. */
@NullMarked
public final class BoneQrScanner {
    private static final String TAG = "BoneQrScanner";
    private static @Nullable BoneQrScanner sActive;

    private final Activity mActivity;
    private final Consumer<String> mOnResult;
    private final Dialog mDialog;
    private final SurfaceView mPreview;
    private final TextView mMessage;
    private final BarcodeDetector mDetector;
    private @Nullable CameraSource mCamera;
    private volatile boolean mDone;
    private boolean mClosed;

    private final ApplicationStatus.ActivityStateListener mActivityListener = (a, state) -> {
        if (state == ActivityState.PAUSED || state == ActivityState.STOPPED || state == ActivityState.DESTROYED) {
            close();
        }
    };

    public static void open(Activity activity, @Nullable WindowAndroid window, Consumer<String> onResult) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            show(activity, onResult);
            return;
        }
        if (window == null) { toast(activity, "Camera permission is required"); return; }
        window.requestPermissions(new String[] {Manifest.permission.CAMERA}, (perms, results) -> {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) show(activity, onResult);
            else toast(activity, "Camera permission denied");
        });
    }

    public static void dismissActive() { if (sActive != null) sActive.close(); }

    private static void show(Activity activity, Consumer<String> onResult) {
        dismissActive();
        if (activity.isFinishing() || activity.isDestroyed()) return;
        sActive = new BoneQrScanner(activity, onResult);
        sActive.mDialog.show();
    }

    private static void toast(Activity a, String msg) { Toast.makeText(a, msg, Toast.LENGTH_SHORT).show(); }

    private BoneQrScanner(Activity activity, Consumer<String> onResult) {
        mActivity = activity;
        mOnResult = onResult;
        BoneTheme t = BoneTheme.of(activity, true, false);
        mDetector = new BarcodeDetector.Builder(activity.getApplicationContext())
                .setBarcodeFormats(Barcode.QR_CODE).build();
        mDetector.setProcessor(new Detector.Processor<Barcode>() {
            @Override public void release() {}
            @Override public void receiveDetections(Detector.Detections<Barcode> det) {
                if (mDone) return;
                SparseArray<Barcode> items = det.getDetectedItems();
                for (int i = 0; i < items.size(); i++) {
                    String raw = items.valueAt(i).rawValue;
                    if (raw != null && !raw.trim().isEmpty()) {
                        mDone = true;
                        mPreview.post(() -> {
                            mPreview.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
                            close();
                            mOnResult.accept(raw);
                        });
                        return;
                    }
                }
            }
        });

        FrameLayout root = new FrameLayout(activity);
        root.setBackgroundColor(Color.BLACK);

        mPreview = new SurfaceView(activity);
        root.addView(mPreview, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));

        View frame = new View(activity);
        frame.setBackground(BoneUiKit.roundedRect(0, 0xEBFFFFFF, t.dp(3), t.dp(28)));
        root.addView(frame, new FrameLayout.LayoutParams(t.dp(240), t.dp(240), Gravity.CENTER));

        ImageView closeBtn = BoneUiKit.iconButton(
                activity, t, Glyph.CLOSE, 42, 18f, 2f, 0x7A000000, Color.WHITE, "Close", this::close);
        FrameLayout.LayoutParams closeLp = new FrameLayout.LayoutParams(t.dp(42), t.dp(42), Gravity.TOP | Gravity.END);
        root.addView(closeBtn, closeLp);

        mMessage = BoneUiKit.text(activity, "Point at a QR code", 14.5f, 0xE6FFFFFF, BoneTheme.TYPE_MEDIUM);
        mMessage.setGravity(Gravity.CENTER);
        mMessage.setPadding(t.dp(16), t.dp(9), t.dp(16), t.dp(9));
        mMessage.setBackground(BoneUiKit.roundedRect(0x8A000000, 0x28FFFFFF, t.hairlinePx(), t.dp(20)));
        FrameLayout.LayoutParams msgLp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        root.addView(mMessage, msgLp);

        root.setOnApplyWindowInsetsListener((v, in) -> {
            Insets sys = in.getInsets(WindowInsets.Type.systemBars());
            Insets cut = in.getInsets(WindowInsets.Type.displayCutout());
            closeLp.topMargin = Math.max(sys.top, cut.top) + t.dp(14);
            closeLp.setMarginEnd(Math.max(sys.right, cut.right) + t.dp(16));
            closeBtn.setLayoutParams(closeLp);
            msgLp.bottomMargin = Math.max(sys.bottom, cut.bottom) + t.dp(36);
            mMessage.setLayoutParams(msgLp);
            return in;
        });

        mPreview.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) { startCamera(holder); }
            @Override public void surfaceChanged(SurfaceHolder holder, int fmt, int w, int h) {}
            @Override public void surfaceDestroyed(SurfaceHolder holder) { stopCamera(); }
        });

        mDialog = BoneUiKit.createDialog(
                activity, root, true, WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING,
                this::close, this::cleanup);
        ApplicationStatus.registerStateListenerForActivity(mActivityListener, activity);
    }

    @SuppressLint("MissingPermission")
    private void startCamera(SurfaceHolder holder) {
        if (mClosed) return;
        if (!mDetector.isOperational()) mMessage.setText("Preparing QR scanner...");
        try {
            mCamera = new CameraSource.Builder(mActivity.getApplicationContext(), mDetector)
                    .setFacing(CameraSource.CAMERA_FACING_BACK)
                    .setRequestedPreviewSize(1280, 720)
                    .setRequestedFps(30f)
                    .setAutoFocusEnabled(true)
                    .build();
            mCamera.start(holder);
            var sz = mCamera.getPreviewSize();
            if (sz != null && mPreview.getParent() instanceof View p && p.getWidth() > 0 && p.getHeight() > 0) {
                boolean portrait = p.getHeight() >= p.getWidth();
                float cw = portrait ? Math.min(sz.getWidth(), sz.getHeight()) : Math.max(sz.getWidth(), sz.getHeight());
                float ch = portrait ? Math.max(sz.getWidth(), sz.getHeight()) : Math.min(sz.getWidth(), sz.getHeight());
                float scale = Math.max(p.getWidth() / cw, p.getHeight() / ch);
                mPreview.setLayoutParams(new FrameLayout.LayoutParams(
                        Math.round(cw * scale), Math.round(ch * scale), Gravity.CENTER));
            }
        } catch (Throwable e) {
            Log.w(TAG, "Camera start failed", e);
            mMessage.setText("Camera unavailable");
        }
    }

    private void stopCamera() {
        if (mCamera != null) {
            try { mCamera.release(); } catch (RuntimeException ignored) {}
            mCamera = null;
        }
    }

    private void close() { BoneUiKit.dismissQuietly(mDialog); }

    private void cleanup() {
        if (mClosed) return;
        mClosed = mDone = true;
        if (sActive == this) sActive = null;
        ApplicationStatus.unregisterActivityStateListener(mActivityListener);
        stopCamera();
        try { mDetector.release(); } catch (RuntimeException ignored) {}
    }
}
