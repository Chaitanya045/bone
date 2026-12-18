// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Size;
import android.util.SparseArray;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.gms.vision.Frame;
import com.google.android.gms.vision.barcode.Barcode;
import com.google.android.gms.vision.barcode.BarcodeDetector;

import org.chromium.base.ActivityState;
import org.chromium.base.ApplicationStatus;
import org.chromium.base.Log;
import org.chromium.build.annotations.NullMarked;
import org.chromium.build.annotations.Nullable;
import org.chromium.ui.base.WindowAndroid;
import org.chromium.ui.widget.Toast;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.function.Consumer;

/**
 * The bar's QR button: a full-screen camera view that reads the first QR code it sees and hands
 * its text back to {@link BoneBrowser} ({@link BoneQrSheet}).
 * Tap anywhere to close, as in the prototype. It closes too when the activity pauses: the camera
 * is not held in the background, and there is no dead preview to come back to.
 *
 * <p>Decoding uses Google Play services' barcode detector (com.google.android.gms.vision), the
 * one Chromium already ships for the web's Shape Detection API; there is no other QR decoder in
 * the Chromium tree. On a phone without Play services the scanner says so and closes: bundling a
 * decoder (ZXing or similar) is the alternative, and the owner's call.
 */
@NullMarked
public final class BoneQrScanner {
    private static final String TAG = "BoneQrScanner";
    private static final int ANALYSIS_WIDTH = 1280;
    private static final int ANALYSIS_HEIGHT = 720;

    private static @Nullable BoneQrScanner sActive;

    private final Activity mActivity;
    private final Consumer<String> mOnResult;
    private final Dialog mDialog;
    private final TextureView mPreview;
    private final TextView mMessage;
    private final ImageButton mTorchButton;
    private final TorchIcon mTorchIcon;
    private final GradientDrawable mTorchBg;
    private final BarcodeDetector mDetector;
    private final HandlerThread mThread = new HandlerThread("BoneQrScanner");
    private final Handler mHandler;
    private final Handler mUiHandler;

    private volatile @Nullable CameraDevice mCamera;
    private @Nullable CameraCaptureSession mSession;
    private CaptureRequest.@Nullable Builder mPreviewRequest;
    private @Nullable ImageReader mReader;
    private @Nullable Size mPreviewSize;
    private int mSensorOrientation;
    private volatile boolean mDone;
    private volatile boolean mDetectorNotReadyShown;
    private boolean mHasFlash;
    private boolean mTorchOn;
    /** UI thread: the dialog was closed; a code decoded just before is not delivered. */
    private boolean mClosed;
    /** The preview's Surface, made and released on the UI thread with its SurfaceTexture. */
    private @Nullable Surface mPreviewSurface;
    private byte @Nullable [] mBuffer;
    private final ApplicationStatus.ActivityStateListener mActivityListener =
            (activity, state) -> {
                if (state == ActivityState.PAUSED
                        || state == ActivityState.STOPPED
                        || state == ActivityState.DESTROYED) {
                    close();
                }
            };

    private BoneQrScanner(Activity activity, Consumer<String> onResult) {
        mActivity = activity;
        mOnResult = onResult;
        mThread.start();
        mHandler = new Handler(mThread.getLooper());
        mUiHandler = new Handler(activity.getMainLooper());
        mDetector =
                new BarcodeDetector.Builder(activity.getApplicationContext())
                        .setBarcodeFormats(Barcode.QR_CODE)
                        .build();

        float dp = activity.getResources().getDisplayMetrics().density;
        FrameLayout root = new FrameLayout(activity);
        root.setBackgroundColor(0xFF0A0A0C);
        mPreview = new TextureView(activity);
        root.addView(mPreview, new FrameLayout.LayoutParams(-1, -1));
        root.addView(new Viewfinder(activity), new FrameLayout.LayoutParams(-1, -1));

        LinearLayout labels = new LinearLayout(activity);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setGravity(Gravity.CENTER_HORIZONTAL);
        mMessage = label(activity, "Point at a QR code", 16, 0xFFFFFFFF);
        labels.addView(mMessage);
        labels.addView(label(activity, "Tap anywhere to close", 13, 0x8CFFFFFF));
        // Centred, then pushed down by half the margin: just under the viewfinder (216 dp tall,
        // 40 dp above the centre), so it stays on screen in landscape too.
        FrameLayout.LayoutParams labelParams =
                new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
        labelParams.topMargin = Math.round(2 * (216 / 2f - 40 + 36) * dp);
        root.addView(labels, labelParams);

        mTorchIcon = new TorchIcon(dp);
        mTorchBg = new GradientDrawable();
        mTorchBg.setShape(GradientDrawable.OVAL);
        mTorchBg.setColor(0x9916161B);
        mTorchBg.setStroke(Math.max(1, Math.round(dp)), 0x38FFFFFF);
        mTorchButton = new ImageButton(activity);
        mTorchButton.setImageDrawable(mTorchIcon);
        mTorchButton.setScaleType(ImageView.ScaleType.CENTER);
        mTorchButton.setBackground(mTorchBg);
        mTorchButton.setContentDescription("Toggle flashlight");
        mTorchButton.setTooltipText("Toggle flashlight");
        mTorchButton.setVisibility(View.GONE);
        mTorchButton.setOnClickListener(v -> toggleTorch());
        int torchSize = Math.round(52 * dp);
        FrameLayout.LayoutParams torchLp =
                new FrameLayout.LayoutParams(
                        torchSize, torchSize, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        torchLp.bottomMargin = Math.round(40 * dp);
        root.addView(mTorchButton, torchLp);
        root.setOnApplyWindowInsetsListener(
                (v, insets) -> {
                    int navBottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
                    FrameLayout.LayoutParams lp =
                            (FrameLayout.LayoutParams) mTorchButton.getLayoutParams();
                    int margin = navBottom + Math.round(32 * dp);
                    if (lp.bottomMargin != margin) {
                        lp.bottomMargin = margin;
                        mTorchButton.setLayoutParams(lp);
                    }
                    return insets;
                });

        root.setOnClickListener(v -> close());

        mDialog = new Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        mDialog.setContentView(root);
        mDialog.setOnDismissListener(d -> release());
        Window window = mDialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            window.setDecorFitsSystemWindows(false);
            window.setNavigationBarContrastEnforced(false);
            WindowManager.LayoutParams attrs = window.getAttributes();
            attrs.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            window.setAttributes(attrs);
        }
    }

    private static TextView label(Context context, String text, int sp, int color) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextColor(color);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setGravity(Gravity.CENTER);
        view.setPadding(0, 4, 0, 4);
        return view;
    }

    /** Opens the scanner, asking for the camera first if needed. */
    public static void show(
            Activity activity, @Nullable WindowAndroid window, Consumer<String> onResult) {
        if (window == null || activity.isFinishing() || activity.isDestroyed() || sActive != null) {
            return;
        }
        if (window.hasPermission(Manifest.permission.CAMERA)) {
            new BoneQrScanner(activity, onResult).start();
            return;
        }
        if (!window.canRequestPermission(Manifest.permission.CAMERA)) {
            // Denied for good (or by policy): Android shows no prompt any more.
            Toast.makeText(
                            activity,
                            "Allow the camera in Settings > Apps > Bone to scan QR codes",
                            Toast.LENGTH_LONG)
                    .show();
            return;
        }
        window.requestPermissions(
                new String[] {Manifest.permission.CAMERA},
                (permissions, results) -> {
                    // The answer can come after the activity went (recreated while Android's
                    // prompt was up): no dialog on a dead window.
                    if (activity.isFinishing() || activity.isDestroyed() || sActive != null) return;
                    if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
                        new BoneQrScanner(activity, onResult).start();
                    }
                });
    }

    private void start() {
        if (mActivity.isFinishing() || mActivity.isDestroyed()) {
            release();
            return;
        }
        sActive = this;
        try {
            mDialog.show();
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot show QR dialog", e);
            release();
            return;
        }
        ApplicationStatus.registerStateListenerForActivity(mActivityListener, mActivity);
        if (!mDetector.isOperational()) {
            // Play services is missing, or still downloading its barcode module.
            Log.w(TAG, "Barcode detector not operational");
            mDetectorNotReadyShown = true;
            mMessage.setText("QR scanning needs Google Play services");
        }
        // Set either way: the size changes on rotation, and the texture can go before close().
        mPreview.setSurfaceTextureListener(
                new TextureView.SurfaceTextureListener() {
                    @Override
                    public void onSurfaceTextureAvailable(
                            SurfaceTexture surface, int width, int height) {
                        openCamera();
                    }

                    @Override
                    public void onSurfaceTextureSizeChanged(
                            SurfaceTexture surface, int width, int height) {
                        applyTransform();
                    }

                    @Override
                    public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                        close();
                        return true;
                    }

                    @Override
                    public void onSurfaceTextureUpdated(SurfaceTexture surface) {}
                });
        if (mPreview.isAvailable()) openCamera();
    }

    @SuppressLint("MissingPermission")
    private void openCamera() {
        CameraManager manager = (CameraManager) mActivity.getSystemService(Context.CAMERA_SERVICE);
        try {
            String id = backCamera(manager);
            if (id == null) {
                mMessage.setText("No camera");
                return;
            }
            CameraCharacteristics info = manager.getCameraCharacteristics(id);
            Integer orientation = info.get(CameraCharacteristics.SENSOR_ORIENTATION);
            mSensorOrientation = orientation == null ? 90 : orientation;
            Boolean flash = info.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
            mHasFlash = Boolean.TRUE.equals(flash);
            mTorchButton.setVisibility(mHasFlash ? View.VISIBLE : View.GONE);
            StreamConfigurationMap map = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            mPreviewSize = pickSize(map);
            manager.openCamera(
                    id,
                    // On the UI thread, not the camera thread: a camera that opens after the
                    // scanner closed must still reach onOpened to be closed, and the camera
                    // thread's looper may have quit by then (its callback would be dropped and
                    // the camera held open).
                    new CameraDevice.StateCallback() {
                        @Override
                        public void onOpened(CameraDevice camera) {
                            if (mClosed) {
                                camera.close();
                                return;
                            }
                            mCamera = camera;
                            // The preview's Surface comes from the TextureView, on this thread.
                            preparePreview();
                        }

                        @Override
                        public void onDisconnected(CameraDevice camera) {
                            camera.close();
                            mCamera = null;
                        }

                        @Override
                        public void onError(CameraDevice camera, int error) {
                            Log.w(TAG, "Camera error " + error);
                            camera.close();
                            mCamera = null;
                        }
                    },
                    mUiHandler);
        } catch (CameraAccessException | SecurityException e) {
            Log.w(TAG, "Cannot open camera", e);
            mMessage.setText("Camera unavailable");
        }
    }

    private static @Nullable String backCamera(CameraManager manager)
            throws CameraAccessException {
        String fallback = null;
        for (String id : manager.getCameraIdList()) {
            Integer facing =
                    manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
            if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) return id;
            if (fallback == null) fallback = id;
        }
        return fallback;
    }

    private static Size pickSize(@Nullable StreamConfigurationMap map) {
        Size best = new Size(ANALYSIS_WIDTH, ANALYSIS_HEIGHT);
        if (map == null) return best;
        Size[] sizes = map.getOutputSizes(ImageFormat.YUV_420_888);
        if (sizes == null || sizes.length == 0) return best;
        Arrays.sort(sizes, (a, b) -> Long.compare(area(b), area(a)));
        for (Size size : sizes) {
            // Largest 16:9 or 4:3 size no bigger than 1280x720: enough for a QR code, cheap to
            // decode.
            if (size.getWidth() <= ANALYSIS_WIDTH && size.getHeight() <= ANALYSIS_HEIGHT) {
                return size;
            }
        }
        return sizes[sizes.length - 1];
    }

    private static long area(Size size) {
        return (long) size.getWidth() * size.getHeight();
    }

    /** UI thread: the preview Surface for the open camera, then the session on its thread. */
    private void preparePreview() {
        Size size = mPreviewSize;
        SurfaceTexture texture = mPreview.getSurfaceTexture();
        if (mClosed || size == null || texture == null) return;
        texture.setDefaultBufferSize(size.getWidth(), size.getHeight());
        applyTransform();
        Surface preview = new Surface(texture);
        mPreviewSurface = preview;
        mHandler.post(() -> startSession(preview));
    }

    private void startSession(Surface preview) {
        CameraDevice camera = mCamera;
        Size size = mPreviewSize;
        if (mDone || camera == null || size == null) return;
        ImageReader reader =
                ImageReader.newInstance(
                        size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 2);
        reader.setOnImageAvailableListener(this::onImage, mHandler);
        mReader = reader;
        try {
            CaptureRequest.Builder request =
                    camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            request.addTarget(preview);
            request.addTarget(reader.getSurface());
            request.set(
                    CaptureRequest.CONTROL_AF_MODE,
                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            request.set(
                    CaptureRequest.FLASH_MODE,
                    mTorchOn ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
            mPreviewRequest = request;
            camera.createCaptureSession(
                    Arrays.asList(preview, reader.getSurface()),
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession session) {
                            if (mDone) {
                                session.close();
                                return;
                            }
                            mSession = session;
                            try {
                                session.setRepeatingRequest(request.build(), null, mHandler);
                            } catch (CameraAccessException | IllegalStateException e) {
                                Log.w(TAG, "Cannot start preview", e);
                            }
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession session) {
                            Log.w(TAG, "Camera session failed");
                        }
                    },
                    mHandler);
        } catch (CameraAccessException | IllegalStateException e) {
            Log.w(TAG, "Cannot start camera session", e);
        }
    }

    /**
     * Centre-crops the camera's buffer into the view, upright however the screen is turned.
     * TextureView already turns the buffer to the device's natural orientation and stretches it
     * over the view; this undoes the stretch, turns it against the display's rotation and scales
     * it to cover the view.
     */
    private void applyTransform() {
        Size size = mPreviewSize;
        int viewW = mPreview.getWidth();
        int viewH = mPreview.getHeight();
        if (size == null || viewW == 0 || viewH == 0) return;
        boolean swap = mSensorOrientation == 90 || mSensorOrientation == 270;
        float bufW = swap ? size.getHeight() : size.getWidth();
        float bufH = swap ? size.getWidth() : size.getHeight();
        int degrees = displayDegrees();
        boolean turned = degrees == 90 || degrees == 270;
        float shownW = turned ? bufH : bufW;
        float shownH = turned ? bufW : bufH;
        float cx = viewW / 2f;
        float cy = viewH / 2f;
        float scale = Math.max(viewW / shownW, viewH / shownH);
        Matrix matrix = new Matrix();
        matrix.setScale(bufW / viewW, bufH / viewH, cx, cy);
        if (degrees != 0) matrix.postRotate(-degrees, cx, cy);
        matrix.postScale(scale, scale, cx, cy);
        mPreview.setTransform(matrix);
    }

    private int displayDegrees() {
        Display display = mPreview.getDisplay();
        int rotation = display != null ? display.getRotation() : Surface.ROTATION_0;
        return switch (rotation) {
            case Surface.ROTATION_90 -> 90;
            case Surface.ROTATION_180 -> 180;
            case Surface.ROTATION_270 -> 270;
            default -> 0;
        };
    }

    /** On the camera thread: luminance into an NV21 frame, then the detector. */
    private void onImage(ImageReader reader) {
        Image image = reader.acquireLatestImage();
        if (image == null) return;
        try {
            if (mDone || !mDetector.isOperational()) return;
            if (mDetectorNotReadyShown) {
                mDetectorNotReadyShown = false;
                mUiHandler.post(
                        () -> {
                            if (!mClosed) mMessage.setText("Point at a QR code");
                        });
            }
            int w = image.getWidth();
            int h = image.getHeight();
            int size = w * h * 3 / 2;
            byte[] buffer = mBuffer;
            if (buffer == null || buffer.length != size) {
                buffer = new byte[size];
                Arrays.fill(buffer, w * h, size, (byte) 128);
                mBuffer = buffer;
            }
            Image.Plane luma = image.getPlanes()[0];
            ByteBuffer src = luma.getBuffer();
            int rowStride = luma.getRowStride();
            for (int row = 0; row < h; row++) {
                src.position(row * rowStride);
                src.get(buffer, row * w, Math.min(w, src.remaining()));
            }
            Frame frame =
                    new Frame.Builder()
                            .setImageData(ByteBuffer.wrap(buffer), w, h, ImageFormat.NV21)
                            .build();
            SparseArray<Barcode> codes = mDetector.detect(frame);
            for (int i = 0; i < codes.size(); i++) {
                Barcode code = codes.valueAt(i);
                String text = code.rawValue;
                if (text == null || text.isEmpty()) continue;
                mDone = true;
                mUiHandler.post(
                        () -> {
                            // Closed meanwhile (tap, back, the activity paused): nothing opens.
                            if (mClosed) return;
                            mPreview.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
                            dismissSafely();
                            mOnResult.accept(text);
                        });
                return;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Decode failed", e);
        } finally {
            image.close();
        }
    }

    private void toggleTorch() {
        if (!mHasFlash || mClosed) return;
        mTorchOn = !mTorchOn;
        mTorchBg.setColor(mTorchOn ? 0xFFF4F4F6 : 0x9916161B);
        mTorchIcon.setActive(mTorchOn);
        mTorchButton.setContentDescription(
                mTorchOn ? "Turn off flashlight" : "Turn on flashlight");
        mTorchButton.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        boolean on = mTorchOn;
        mHandler.post(
                () -> {
                    CameraCaptureSession session = mSession;
                    CaptureRequest.Builder req = mPreviewRequest;
                    if (mDone || session == null || req == null) return;
                    try {
                        req.set(
                                CaptureRequest.FLASH_MODE,
                                on
                                        ? CaptureRequest.FLASH_MODE_TORCH
                                        : CaptureRequest.FLASH_MODE_OFF);
                        session.setRepeatingRequest(req.build(), null, mHandler);
                    } catch (CameraAccessException | IllegalStateException e) {
                        Log.w(TAG, "Cannot toggle flashlight", e);
                    }
                });
    }

    private void dismissSafely() {
        if (!mDialog.isShowing()) return;
        try {
            mDialog.dismiss();
        } catch (IllegalArgumentException ignored) {
            // Activity window already detached during recreate/finish.
        }
    }

    private void close() {
        mClosed = true;
        mDone = true;
        dismissSafely();
    }

    /** On dismiss (UI thread). */
    private void release() {
        if (sActive == this) sActive = null;
        mClosed = true;
        mDone = true;
        ApplicationStatus.unregisterActivityStateListener(mActivityListener);
        Surface preview = mPreviewSurface;
        mPreviewSurface = null;
        // The camera is opened on this thread; one still opening closes itself in onOpened.
        CameraDevice camera = mCamera;
        mCamera = null;
        mHandler.post(
                () -> {
                    if (mSession != null) mSession.close();
                    if (camera != null) camera.close();
                    if (mReader != null) mReader.close();
                    mSession = null;
                    mPreviewRequest = null;
                    mReader = null;
                    mDetector.release();
                    // After the camera stopped drawing into it.
                    if (preview != null) mUiHandler.post(preview::release);
                    mThread.quitSafely();
                });
    }

    /** The prototype's frame: a rounded square with an accent line across. */
    private static final class Viewfinder extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mRect = new RectF();
        private final float mDp;

        Viewfinder(Context context) {
            super(context);
            mDp = context.getResources().getDisplayMetrics().density;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float side = 216 * mDp;
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f - 40 * mDp;
            mRect.set(cx - side / 2, cy - side / 2, cx + side / 2, cy + side / 2);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeWidth(3 * mDp);
            mPaint.setColor(0xEBFFFFFF);
            canvas.drawRoundRect(mRect, 30 * mDp, 30 * mDp, mPaint);
            mPaint.setStyle(Paint.Style.FILL);
            mPaint.setColor(BoneAccent.highlight(getContext(), true, false));
            canvas.drawRect(mRect.left + 14 * mDp, cy - mDp, mRect.right - 14 * mDp, cy + mDp, mPaint);
        }
    }

    /** Minimalist rounded-stroke flashlight bolt icon for the scanner's torch toggle. */
    private static final class TorchIcon extends Drawable {
        private final float mDp;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mPath = new Path();
        private boolean mActive;

        TorchIcon(float dp) {
            mDp = dp;
            mPaint.setStrokeWidth(1.8f * dp);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
        }

        void setActive(boolean active) {
            mActive = active;
            invalidateSelf();
        }

        @Override
        public int getIntrinsicWidth() {
            return Math.round(22 * mDp);
        }

        @Override
        public int getIntrinsicHeight() {
            return Math.round(22 * mDp);
        }

        @Override
        public void draw(Canvas c) {
            float cx = getBounds().exactCenterX();
            float cy = getBounds().exactCenterY();
            float d = mDp;
            mPath.rewind();
            mPath.moveTo(cx + 1.2f * d, cy - 8.2f * d);
            mPath.lineTo(cx - 5.2f * d, cy + 0.8f * d);
            mPath.lineTo(cx + 0.2f * d, cy + 0.8f * d);
            mPath.lineTo(cx - 1.2f * d, cy + 8.2f * d);
            mPath.lineTo(cx + 5.2f * d, cy - 0.8f * d);
            mPath.lineTo(cx - 0.2f * d, cy - 0.8f * d);
            mPath.close();
            if (mActive) {
                mPaint.setStyle(Paint.Style.FILL);
                mPaint.setColor(0xFF141418);
                c.drawPath(mPath, mPaint);
            } else {
                mPaint.setStyle(Paint.Style.STROKE);
                mPaint.setColor(0xFFF4F4F6);
                c.drawPath(mPath, mPaint);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            mPaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter filter) {}

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
