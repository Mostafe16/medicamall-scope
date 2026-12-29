package com.medicamall.scope;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.print.PrintAttributes;
import android.print.PrintManager;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;
import androidx.webkit.WebViewAssetLoader;

import com.herohan.uvcapp.CameraHelper;
import com.herohan.uvcapp.ICameraHelper;
import com.herohan.uvcapp.VideoCapture;
import com.herohan.uvcapp.VideoCaptureConfig;
import com.serenegiant.usb.Size;
import com.serenegiant.usb.UVCCamera;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {

    static final String HOST = "appassets.androidplatform.net";
    static final String ORIGIN = "https://" + HOST;
    static final String START_URL = ORIGIN + "/assets/index.html";
    static final int REQ_PERMS = 7, REQ_FILE = 42;
    static final int WIFI_PORT = 8080;
    static final int LIVE_JPEG_QUALITY = 72;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private WebView web;
    private WebViewAssetLoader assets;

    // ---- TV / remote UI ----
    private ImageView tvPreview;
    private FrameLayout liveFrame;
    private android.view.TextureView tvGpu;
    private android.view.Surface gpuSurface;
    private volatile boolean gpuOn;
    private volatile long gpuFrames;

    // ---- software stabilization of the live picture only (saved photos/videos untouched) ----
    private volatile boolean nStab;
    private short[] stabPrev, stabCur;
    private float stabPosX, stabPosY, stabSmX, stabSmY;
    private static final int SW = 160, SH = 90, SR = 6;   // small luma grid, search radius in grid cells
    private static final float STAB_ZOOM = 1.12f;

    /** Runs on the camera callback thread with the NV21 frame. Estimates the global shift and moves the picture back. */
    private void stabilize(byte[] f, int w, int h) {
        if (!nStab || f == null || w <= 0 || h <= 0 || f.length < w * h) return;
        if (stabCur == null) { stabCur = new short[SW * SH]; stabPrev = new short[SW * SH]; }
        int sx = w / SW, sy = h / SH;
        for (int j = 0; j < SH; j++) { int row = j * sy * w; for (int i = 0; i < SW; i++) stabCur[j * SW + i] = (short) (f[row + i * sx] & 0xff); }
        int best = Integer.MAX_VALUE, bx = 0, by = 0;
        for (int dy = -SR; dy <= SR; dy++) for (int dx = -SR; dx <= SR; dx++) {
            int sad = 0;
            for (int j = SR; j < SH - SR; j += 2) {
                int a = j * SW, b = (j + dy) * SW + dx;
                for (int i = SR; i < SW - SR; i += 2) sad += Math.abs(stabCur[b + i] - stabPrev[a + i]);
                if (sad >= best) break;
            }
            if (sad < best) { best = sad; bx = dx; by = dy; }
        }
        short[] t = stabPrev; stabPrev = stabCur; stabCur = t;
        stabPosX += bx * sx; stabPosY += by * sy;               // where the content has drifted (frame pixels)
        stabSmX = stabSmX * 0.88f + stabPosX * 0.12f;           // the slow, intended movement
        stabSmY = stabSmY * 0.88f + stabPosY * 0.12f;
        float cx = stabSmX - stabPosX, cy = stabSmY - stabPosY; // cancel the fast part (tremor)
        float mx = w * (STAB_ZOOM - 1) / 2f, my = h * (STAB_ZOOM - 1) / 2f;
        if (Math.abs(cx) > mx) { stabPosX = stabSmX - Math.signum(cx) * mx; cx = Math.signum(cx) * mx; }
        if (Math.abs(cy) > my) { stabPosY = stabSmY - Math.signum(cy) * my; cy = Math.signum(cy) * my; }
        final float fx = cx, fy = cy;
        ui.post(() -> {
            if (!nStab || tvGpu == null) return;
            float k = tvGpu.getWidth() / (float) Math.max(1, w) * STAB_ZOOM;
            tvGpu.setTranslationX(fx * k); tvGpu.setTranslationY(fy * k);
            tvPreview.setTranslationX(fx * k); tvPreview.setTranslationY(fy * k);
        });
    }

    private void setStab(boolean on) {
        nStab = on;
        stabPosX = stabPosY = stabSmX = stabSmY = 0; stabPrev = null; stabCur = null;
        float z = on ? STAB_ZOOM : 1f;
        for (View v : new View[] { tvGpu, tvPreview }) if (v != null) { v.setScaleX(z); v.setScaleY(z); v.setTranslationX(0); v.setTranslationY(0); }
    }

    private void setLiveVisible(int v) { if (liveFrame != null) liveFrame.setVisibility(v); }

    /** Keep the GPU picture at the camera's aspect ratio, centred (like FIT_CENTER). */
    private void fitGpuView() {
        if (tvGpu == null || liveFrame == null) return;
        int W = liveFrame.getWidth(), H = liveFrame.getHeight();
        int w = fw > 0 ? fw : 1280, h = fh > 0 ? fh : 720;
        if (W <= 0 || H <= 0) return;
        int tw = W, th = (int) ((long) W * h / w);
        if (th > H) { th = H; tw = (int) ((long) H * w / h); }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) tvGpu.getLayoutParams();
        if (lp.width != tw || lp.height != th) { lp.width = tw; lp.height = th; lp.gravity = Gravity.CENTER; tvGpu.setLayoutParams(lp); }
    }

    private void attachGpuSurface() {
        ui.post(() -> {
            if (gpuOn || cam == null || !camOpen || tvGpu == null || !tvGpu.isAvailable()) return;
            try {
                android.graphics.SurfaceTexture st = tvGpu.getSurfaceTexture();
                st.setDefaultBufferSize(fw > 0 ? fw : 1280, fh > 0 ? fh : 720);
                gpuSurface = new android.view.Surface(st);
                cam.addSurface(gpuSurface, false);
                gpuOn = true;
                fitGpuView();
                if (!nFrozen) tvPreview.setImageDrawable(null);
                modeLog.add("preview: GPU surface");
                // if no GPU frame shows up, go back to the CPU picture
                final long f0 = gpuFrames;
                ui.postDelayed(() -> { if (gpuOn && camOpen && gpuFrames == f0) { modeLog.add("GPU surface gave no frames -> CPU"); detachGpuSurface(); } }, 4000);
            } catch (Throwable t) {
                modeLog.add("GPU surface failed: " + t);
                detachGpuSurface();
            }
        });
    }

    private void detachGpuSurface() {
        gpuOn = false;
        try { if (cam != null && gpuSurface != null) cam.removeSurface(gpuSurface); } catch (Throwable ignored) { }
        try { if (gpuSurface != null) gpuSurface.release(); } catch (Throwable ignored) { }
        gpuSurface = null;
    }
    private ImageView photoReview;
    private boolean showingPhotoReview = false;
    private TextView tvStatus;
    private TextView scopeButtonIndicator;
    private int scopeButtonCount = 0;
    private Runnable pendingSingleScopePress;
    private static final long DOUBLE_PRESS_MS = 430;
    private boolean videoRecording = false;
    private boolean videoTransition = false;
    private long videoStartedAt = 0;
    private File activeVideoFile;
    private File lastSavedVideoFile;
    private Runnable recordingTicker;
    private View captureFlash;
    private LinearLayout tvControls;
    private Button qrButton;
    private AlertDialog qrDialog;
    private Button retryButton;
    private Button screenButton;
    private Button wifiButton;
    private Button qualityButton;
    private Button lastPhotoButton;
    private Button rotateButton;
    private Button exitButton;
    private Button reconnectButton;
    private long lastBackAt = 0;
    private long backTapStart = 0;
    private int backTaps = 0;
    private Runnable recordWatchdog;
    private byte[] pressFrame;
    private int pressW, pressH;
    private volatile long lastImportResultAt = 0;
    private final ExecutorService ioExec = Executors.newSingleThreadExecutor();
    private File lastSavedPhotoFile;
    private Uri lastSavedPhotoUri;
    private final List<Size> qualitySizes = new ArrayList<>();
    private int qualityIndex = -1;
    private Size lastGoodQuality = null;
    private long lastFrameAt = 0;
    private int qualityGeneration = 0;
    private String currentQualityMode = "";
    private boolean showWebScreen = false;
    private int previewRotation = 0;
    private Bitmap lastTvBitmap;
    private int[] previewArgb;
    private final ExecutorService previewExec = Executors.newSingleThreadExecutor();
    private final AtomicBoolean previewBusy = new AtomicBoolean(false);
    private long lastPreviewQueued = 0;
    private long fpsWindowStart = 0;
    private long fpsFrames = 0;
    private float lastFps = 0f;

    private WifiStreamServer wifiServer;
    private PatientQrServer qrServer;
    private byte[] wifiJpeg;
    private long lastWifiEncode = 0;

    private final Map<String, NativeSessionFile> nativeSessionFiles =
            Collections.synchronizedMap(new LinkedHashMap<>());

    private static final class NativeSessionFile {
        final File file;
        final String mime;
        NativeSessionFile(File file, String mime) {
            this.file = file;
            this.mime = mime;
        }
    }

    // ---- UVC camera ----
    private ICameraHelper cam;
    private volatile boolean camOpen = false;
    private boolean resized = false;
    private Size bestSize = null;
    private final Object frameLock = new Object();
    private byte[] frame, work;
    private int fw = 1280, fh = 720;
    private long seq = 0, served = 0;
    private long lastButton = 0;

    // ---- web helpers ----
    private PermissionRequest pendingWebPerm;
    private ValueCallback<Uri[]> fileCb;
    private View customView;
    private WebChromeClient.CustomViewCallback customCb;
    private WebView printView;
    private WebChromeClient chrome;
    private final Map<String, File> outFiles = new HashMap<>();
    private final Map<String, String> outMime = new HashMap<>();
    private final Map<String, OutputStream> outStreams = new HashMap<>();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        BoxMode.immersive(this);
        WebView.setWebContentsDebuggingEnabled(true);

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        web = new WebView(this);
        web.setBackgroundColor(Color.WHITE);
        web.setFocusable(false);
        web.setFocusableInTouchMode(false);
        web.setVisibility(View.GONE);
        root.addView(web, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // live picture: the scope is drawn by the GPU on tvGpu (smooth 30 fps); tvPreview sits on top and is
        // only used for a frozen frame, or for the old CPU path if the GPU surface can't be attached
        liveFrame = new FrameLayout(this);
        liveFrame.setBackgroundColor(Color.BLACK);
        tvGpu = new android.view.TextureView(this);
        tvGpu.setSurfaceTextureListener(new android.view.TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(android.graphics.SurfaceTexture st, int w, int h) { attachGpuSurface(); }
            @Override public void onSurfaceTextureSizeChanged(android.graphics.SurfaceTexture st, int w, int h) { }
            @Override public boolean onSurfaceTextureDestroyed(android.graphics.SurfaceTexture st) { detachGpuSurface(); return true; }
            @Override public void onSurfaceTextureUpdated(android.graphics.SurfaceTexture st) { gpuFrames++; }
        });
        liveFrame.addView(tvGpu, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        liveFrame.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> fitGpuView());
        tvPreview = new ImageView(this);
        tvPreview.setBackgroundColor(Color.TRANSPARENT);
        tvPreview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        liveFrame.addView(tvPreview, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        FrameLayout.LayoutParams previewLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
        previewLp.bottomMargin = dp(72);
        root.addView(liveFrame, previewLp);

        photoReview = new ImageView(this);
        photoReview.setBackgroundColor(Color.BLACK);
        photoReview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        photoReview.setVisibility(View.GONE);
        FrameLayout.LayoutParams reviewLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
        reviewLp.bottomMargin = dp(72);
        root.addView(photoReview, reviewLp);

        tvStatus = new TextView(this);
        tvStatus.setText("في انتظار المنظار…");
        tvStatus.setTextColor(Color.WHITE);
        tvStatus.setTextSize(14);
        tvStatus.setPadding(dp(16), dp(9), dp(16), dp(9));
        tvStatus.setBackground(pill(0xB3000000, 0));
        FrameLayout.LayoutParams statusLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        statusLp.setMargins(dp(14), dp(14), dp(14), dp(14));
        root.addView(tvStatus, statusLp);

        scopeButtonIndicator = new TextView(this);
        scopeButtonIndicator.setText("زر المنظار");
        scopeButtonIndicator.setTextColor(Color.WHITE);
        scopeButtonIndicator.setTextSize(15);
        scopeButtonIndicator.setGravity(Gravity.CENTER);
        scopeButtonIndicator.setPadding(dp(18), dp(9), dp(18), dp(9));
        scopeButtonIndicator.setBackgroundColor(0xCC116EB5);
        FrameLayout.LayoutParams buttonIndicatorLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        buttonIndicatorLp.setMargins(dp(14), dp(14), dp(14), dp(14));
        root.addView(scopeButtonIndicator, buttonIndicatorLp);
        scopeButtonIndicator.setVisibility(View.GONE);

        captureFlash = new View(this);
        captureFlash.setBackgroundColor(Color.WHITE);
        captureFlash.setAlpha(0f);
        captureFlash.setVisibility(View.GONE);
        root.addView(captureFlash, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        setupTvControls();
        setContentView(root);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setSupportMultipleWindows(false);
        s.setJavaScriptCanOpenWindowsAutomatically(false);

        assets = new WebViewAssetLoader.Builder()
                .setDomain(HOST)
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (HOST.equals(u.getHost()) && u.getPath() != null && u.getPath().startsWith("/uvc/")) {
                    return frameResponse();
                }
                if (HOST.equals(u.getHost()) && u.getPath() != null
                        && u.getPath().startsWith("/native-media/")) {
                    return nativeSessionMediaResponse(u);
                }
                if (HOST.equals(u.getHost()) && "/assets/index.html".equals(u.getPath())) {
                    File wf = Updates.webFile(MainActivity.this);
                    if (wf.exists() && !Updates.useBundledPageOnly()) {
                        try {
                            Map<String, String> hd = new HashMap<>();
                            hd.put("Cache-Control", "no-cache");
                            String page = Updates.patchExamHtml(new String(Updates.readAll(new FileInputStream(wf)), java.nio.charset.StandardCharsets.UTF_8));
                            return new WebResourceResponse("text/html", "utf-8", 200, "OK", hd,
                                    new ByteArrayInputStream(page.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                        } catch (Exception ignored) { }
                    }
                }
                return assets.shouldInterceptRequest(u);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (HOST.equals(u.getHost())) return false;
                openExternal(u.toString());
                return true;
            }
        });

        chrome = new WebChromeClient() {
            @Override
            public void onPermissionRequest(PermissionRequest request) {
                ui.post(() -> {
                    if (hasCameraPerm()) request.grant(request.getResources());
                    else {
                        pendingWebPerm = request;
                        requestPerms();
                    }
                });
            }

            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                try {
                    startActivityForResult(p.createIntent(), REQ_FILE);
                } catch (Exception e) {
                    fileCb = null;
                    return false;
                }
                return true;
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback cb) {
                if (customView != null) { cb.onCustomViewHidden(); return; }
                customView = view;
                customCb = cb;
                view.setBackgroundColor(Color.BLACK);
                ((FrameLayout) getWindow().getDecorView()).addView(view,
                        new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
                getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            }

            @Override
            public void onHideCustomView() {
                if (customView == null) return;
                ((FrameLayout) getWindow().getDecorView()).removeView(customView);
                customView = null;
                BoxMode.immersive(MainActivity.this);
                if (customCb != null) customCb.onCustomViewHidden();
                customCb = null;
            }
        };
        web.setWebChromeClient(chrome);

        web.addJavascriptInterface(new Bridge(), "BesNative");
        web.loadUrl(START_URL);
        ui.postDelayed(() -> web.evaluateJavascript(
                "window.__mmTvSetVisible&&window.__mmTvSetVisible(" + showWebScreen + ")", null), 1200);

        if (!hasCameraPerm() || needsLegacyWrite()) requestPerms();
        initCam();
        handleUsbIntent(getIntent());
        ui.postDelayed(this::openFirstUvc, 1200);
        Updates.checkWeb(this, () -> js("webupdate"));
        // TV test build: checks its own tv-test release (never the production APK).
        ui.postDelayed(() -> Updates.checkApp(MainActivity.this), 5000);
    }

    // ================= permissions =================
    private boolean hasCameraPerm() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean needsLegacyWrite() {
        return Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED;
    }

    private void requestPerms() {
        List<String> p = new ArrayList<>();
        if (!hasCameraPerm()) p.add(Manifest.permission.CAMERA);
        if (needsLegacyWrite()) p.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        if (!p.isEmpty()) requestPermissions(p.toArray(new String[0]), REQ_PERMS);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code == REQ_HOTSPOT) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) startBoxHotspot();
            else showNoNetworkHelp("من غير الإذن ده البوكس مش هيقدر يطلّع شبكة.");
            return;
        }
        if (pendingWebPerm != null) {
            if (hasCameraPerm()) pendingWebPerm.grant(pendingWebPerm.getResources());
            else pendingWebPerm.deny();
            pendingWebPerm = null;
        }
        if (hasCameraPerm()) ui.postDelayed(this::openFirstUvc, 300);
    }

    // ================= UVC =================
    private static boolean isUvc(UsbDevice d) {
        if (d == null) return false;
        if (d.getDeviceClass() == 14) return true;
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface itf = d.getInterface(i);
            if (itf.getInterfaceClass() == 14) return true;
        }
        return false;
    }

    private static boolean isMjpeg(Size z) {
        return z.type == UVCCamera.UVC_VS_FRAME_MJPEG || z.type == UVCCamera.UVC_VS_FORMAT_MJPEG
                || z.type == UVCCamera.FRAME_FORMAT_MJPEG;
    }

    private Size pickSize() {
        List<Size> list = null;
        try { list = cam.getSupportedSizeList(); } catch (Throwable ignored) { }
        if (list == null || list.isEmpty()) return null;

        Size bestUncompressed = null;
        Size bestMjpeg = null;
        Size bestAny = null;
        for (Size z : list) {
            if (z == null) continue;
            int pixels = z.width * z.height;
            if (!isMjpeg(z) && (bestUncompressed == null
                    || pixels > bestUncompressed.width * bestUncompressed.height
                    || (pixels == bestUncompressed.width * bestUncompressed.height
                    && z.fps > bestUncompressed.fps))) {
                bestUncompressed = z;
            }
            if (isMjpeg(z) && (bestMjpeg == null
                    || pixels > bestMjpeg.width * bestMjpeg.height
                    || (pixels == bestMjpeg.width * bestMjpeg.height
                    && z.fps > bestMjpeg.fps))) {
                bestMjpeg = z;
            }
            if (bestAny == null || pixels > bestAny.width * bestAny.height) bestAny = z;
        }
        // The BESDATA unit tested on the X96 exposes 400x400 as both MJPEG and
        // uncompressed. Prefer uncompressed because it avoids source JPEG artifacts.
        if (bestUncompressed != null) return bestUncompressed;
        if (bestMjpeg != null) return bestMjpeg;
        return bestAny;
    }

    private void initCam() {
        if (cam != null) return;
        cam = new CameraHelper();
        cam.setStateCallback(new ICameraHelper.StateCallback() {
            @Override
            public void onAttach(UsbDevice device) {
                updateTvStatus("تم اكتشاف USB للمنظار • جاري طلب الاتصال");
                if (!camOpen && isUvc(device)) cam.selectDevice(device);
            }

            @Override
            public void onDeviceOpen(UsbDevice device, boolean isFirstOpen) {
                updateTvStatus("تم السماح بالـ USB • جاري فتح الكاميرا");
                bestSize = pickSize();
                resized = bestSize != null;
                try {
                    if (bestSize != null) cam.openCamera(bestSize);
                    else cam.openCamera();
                } catch (Throwable t) {
                    resized = false;
                    cam.openCamera();
                }
            }

            @Override
            public void onCameraOpen(UsbDevice device) {
                try {
                    if (!resized) {
                        resized = true;
                        Size b = pickSize();
                        if (b != null && isMjpeg(b) && b.type != UVCCamera.UVC_VS_FRAME_MJPEG) {
                            // some descriptors report the MJPEG *format* (6); the library only streams MJPEG for 7
                            try { b = new Size(UVCCamera.UVC_VS_FRAME_MJPEG, b.width, b.height, b.fps, new java.util.ArrayList<>()); }
                            catch (Throwable ignored) { }
                        }
                        if (b != null) cam.setPreviewSize(b);
                    }
                } catch (Throwable ignored) { }
                try {
                    Size p = cam.getPreviewSize();
                    if (p != null) synchronized (frameLock) { fw = p.width; fh = p.height; }
                } catch (Throwable ignored) { }
                refreshQualitySizes();
                try {
                    Size current = cam.getPreviewSize();
                    if (current != null) {
                        qualityIndex = findQualityIndex(current);
                        currentQualityMode = qualityLabel(current);
                        if (qualityButton != null) {
                            qualityButton.setText("الجودة " + shortQualityLabel(current));
                        }
                    }
                } catch (Throwable ignored) { }

                // The device is now fully opened; this is the reliable point to ask it
                // for every UVC mode. If a higher mode exists, try one step above the
                // default 400x400 automatically, with watchdog fallback.
                // TV stable build keeps the selected UVC mode fixed after open.

                try {
                    VideoCaptureConfig vc = cam.getVideoCaptureConfig();
                    vc.setAudioCaptureEnable(false)
                            .setVideoFrameRate(30)
                            .setBitRate(Math.max(4 * 1024 * 1024, fw * fh * 10));
                    cam.setVideoCaptureConfig(vc);
                } catch (Throwable ignored) { }
                cam.setFrameCallback(MainActivity.this::onFrame, UVCCamera.PIXEL_FORMAT_NV21);
                try {
                    cam.setButtonCallback((button, st) -> { if (st == 1) onScopeButton(); });
                } catch (Throwable ignored) { }
                cam.startPreview();
                camOpen = true;
                try { Size p0 = cam.getPreviewSize(); modeLog.add("start " + sizeStr(p0)); } catch (Throwable ignored) { }
                ui.post(MainActivity.this::fitGpuView);
                attachGpuSurface();
                final int probeGen = ++probeGeneration;
                ui.postDelayed(() -> probeFasterMode(probeGen, 0), 1500);
                updateTvStatus("المنظار متصل • " + fw + "×" + fh + " • في انتظار أول Frame");
                js("open");
            }

            @Override
            public void onCameraClose(UsbDevice device) {
                camOpen = false;
                detachGpuSurface();
                ui.post(() -> abortRecording("الكاميرا اتقفلت أثناء التسجيل • الجزء المسجّل اتحفظ لو موجود"));
                updateTvStatus("الكاميرا اتقفلت");
                js("closed");
            }

            @Override
            public void onDeviceClose(UsbDevice device) { }

            @Override
            public void onDetach(UsbDevice device) {
                camOpen = false;
                ui.post(() -> abortRecording("المنظار اتفصل أثناء التسجيل"));
                updateTvStatus("المنظار اتفصل • وصّله تاني");
                clearTvPreview();
                js("detached");
            }

            @Override
            public void onCancel(UsbDevice device) {
                updateTvStatus("اتلغت صلاحية USB • اضغط «إعادة توصيل»");
                js("cancel");
            }
        });
    }

    private void openFirstUvc() {
        if (cam == null || camOpen) return;
        try {
            List<UsbDevice> list = cam.getDeviceList();
            if (list == null) return;
            for (UsbDevice d : list) {
                if (isUvc(d)) { cam.selectDevice(d); return; }
            }
        } catch (Throwable ignored) { }
    }

    private void handleUsbIntent(Intent i) {
        if (i == null || !UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(i.getAction())) return;
        UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
        if (d != null && isUvc(d) && cam != null && !camOpen) {
            ui.postDelayed(() -> { if (!camOpen) cam.selectDevice(d); }, 500);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (cam == null) initCam();
        handleUsbIntent(intent);
        if (intent != null
                && UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction())) {
            ui.postDelayed(this::openFirstUvc, 250);
        }
    }

    private void onFrame(ByteBuffer buf) {
        synchronized (frameLock) {
            int n = buf.remaining();
            if (n < fw * fh * 3 / 2) return;
            if (frame == null || frame.length != n) frame = new byte[n];
            buf.get(frame, 0, n);
            seq++;
            if (nStab) stabilize(frame, fw, fh);
            frameLock.notifyAll();
        }

        long now = SystemClock.uptimeMillis();
        lastFrameAt = now;
        if (fpsWindowStart == 0) fpsWindowStart = now;
        fpsFrames++;
        if (now - fpsWindowStart >= 1000) {
            lastFps = fpsFrames * 1000f / Math.max(1, now - fpsWindowStart);
            fpsFrames = 0;
            fpsWindowStart = now;
            if (!videoRecording && !videoTransition) {
                String mode = currentQualityMode == null || currentQualityMode.isEmpty()
                        ? (fw + "×" + fh) : currentQualityMode;
                updateTvStatus("LIVE • " + mode + " • "
                        + String.format(Locale.US, "%.1f", lastFps) + " FPS • v" + Updates.currentVersion(this));
            }
        }
        queueTvPreview();
    }

    private void onScopeButton() {
        long now = SystemClock.uptimeMillis();
        if (now - lastButton < 150) return; // hardware debounce
        lastButton = now;
        ui.post(this::handleScopePressOnUi);
    }

    private void handleScopePressOnUi() {
        scopeButtonCount++;
        final int count = scopeButtonCount;

        if (scopeButtonIndicator != null && !videoRecording) {
            scopeButtonIndicator.setVisibility(View.VISIBLE);
            scopeButtonIndicator.setText("زر المنظار ✓");
            scopeButtonIndicator.setBackgroundColor(0xFF1B8F3A);
            ui.postDelayed(() -> {
                if (!videoRecording && scopeButtonIndicator != null) {
                    scopeButtonIndicator.setVisibility(View.GONE);
                }
            }, 900);
        }

        if (pendingSingleScopePress != null) {
            // Second press inside the window: this is a double press.
            ui.removeCallbacks(pendingSingleScopePress);
            pendingSingleScopePress = null;
            pressFrame = null;
            toggleVideoRecording();
            return;
        }

        // Keep the frame from the moment of the press (not 430 ms later) for the photo.
        synchronized (frameLock) {
            if (frame != null) {
                pressFrame = frame.clone();
                pressW = fw;
                pressH = fh;
            } else {
                pressFrame = null;
            }
        }

        pendingSingleScopePress = () -> {
            pendingSingleScopePress = null;
            captureStillPhoto();
        };
        ui.postDelayed(pendingSingleScopePress, DOUBLE_PRESS_MS);
    }

    private void captureStillPhoto() {
        if (!camOpen || frame == null) {
            updateTvStatus("تعذر التصوير • المنظار غير جاهز");
            return;
        }
        if (videoTransition) return;

        final byte[] copy;
        final int w, h;
        if (pressFrame != null) {
            copy = pressFrame;
            w = pressW;
            h = pressH;
            pressFrame = null;
        } else {
            synchronized (frameLock) {
                copy = frame.clone();
                w = fw;
                h = fh;
            }
        }

        flashCapture();
        runBg(ioExec, () -> {
            String name = "Scope_" + fileStamp() + ".jpg";
            File dir = new File(getFilesDir(), "captures/photos");
            File file = new File(dir, name);
            String err = null;
            Uri gallery = null;
            try {
                if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory()) {
                    throw new Exception("can't create internal photo folder");
                }
                try (OutputStream out = new FileOutputStream(file)) {
                    YuvImage yi = new YuvImage(copy, ImageFormat.NV21, w, h, null);
                    if (!yi.compressToJpeg(new Rect(0, 0, w, h), 100, out)) {
                        throw new Exception("jpeg encode failed");
                    }
                    out.flush();
                }
                if (!file.exists() || file.length() == 0) throw new Exception("empty photo file");
                lastSavedPhotoFile = file;
                try { gallery = publishPhotoToGallery(file, name); } catch (Throwable ignored) { }
            } catch (Throwable t) {
                err = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            }

            final String error = err;
            final Uri published = gallery;
            ui.post(() -> {
                if (file.exists() && file.length() > 0) {
                    lastSavedPhotoFile = file;
                    lastSavedPhotoUri = published;
                    importNativeMediaIntoSession(file, "image/jpeg", "photo", "jpg", 0);
                    updateTvStatus("تم حفظ الصورة ✓ • جاري ربطها بالجلسة...");
                    if (lastPhotoButton != null) lastPhotoButton.setText("آخر صورة ✓");
                } else {
                    updateTvStatus("فشل حفظ الصورة • " + String.valueOf(error));
                }
            });
        });
    }

    private Uri publishPhotoToGallery(File source, String name) throws Exception {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/MedicaMall");
            cv.put(MediaStore.MediaColumns.IS_PENDING, 1);

            Uri uri = getContentResolver().insert(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new Exception("MediaStore insert failed");

            boolean ok = false;
            try (InputStream in = new FileInputStream(source);
                 OutputStream out = getContentResolver().openOutputStream(uri, "w")) {
                if (out == null) throw new Exception("MediaStore output failed");
                copy(in, out);
                out.flush();
                ok = true;
            } finally {
                if (!ok) {
                    try { getContentResolver().delete(uri, null, null); } catch (Throwable ignored) { }
                }
            }

            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            getContentResolver().update(uri, done, null, null);
            return uri;
        }

        if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("Storage permission not granted");
        }

        File dir = new File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                "MedicaMall");
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new Exception("can't create Pictures/MedicaMall");
        }
        File dst = new File(dir, name);
        try (InputStream in = new FileInputStream(source);
             OutputStream out = new FileOutputStream(dst)) {
            copy(in, out);
            out.flush();
        }
        MediaScannerConnection.scanFile(this,
                new String[]{dst.getAbsolutePath()},
                new String[]{"image/jpeg"}, null);
        return Uri.fromFile(dst);
    }

    private void openLastPhoto() {
        File file = lastSavedPhotoFile;
        if (file == null || !file.exists()) file = findLatestInternalPhoto();
        if (file == null || !file.exists()) {
            updateTvStatus("مفيش صور محفوظة لسه");
            return;
        }
        Bitmap bmp = BitmapFactory.decodeFile(file.getAbsolutePath());
        if (bmp == null) {
            updateTvStatus("الصورة موجودة لكن تعذر فتحها");
            return;
        }
        showingPhotoReview = true;
        setLiveVisible(View.GONE);
        web.setVisibility(View.GONE);
        photoReview.setImageBitmap(bmp);
        photoReview.setVisibility(View.VISIBLE);
        updateTvStatus("آخر صورة • اضغط رجوع للعودة");
    }

    private File findLatestInternalPhoto() {
        File dir = new File(getFilesDir(), "captures/photos");
        File[] files = dir.listFiles((d, n) -> n != null && n.toLowerCase(Locale.US).endsWith(".jpg"));
        if (files == null || files.length == 0) return null;
        File best = files[0];
        for (File f : files) if (f.lastModified() > best.lastModified()) best = f;
        return best;
    }

    private void closePhotoReview() {
        if (!showingPhotoReview) return;
        showingPhotoReview = false;
        photoReview.setImageDrawable(null);
        photoReview.setVisibility(View.GONE);
        setLiveVisible(showWebScreen ? View.GONE : View.VISIBLE);
        web.setVisibility(showWebScreen ? View.VISIBLE : View.GONE);
        updateTvStatus(camOpen ? "LIVE • " + fw + "×" + fh : "في انتظار المنظار");
    }

    private void toggleVideoRecording() {
        if (videoTransition) return;
        if (cam == null || !camOpen) {
            updateTvStatus("لا يمكن التسجيل • المنظار غير متصل");
            return;
        }

        if (videoRecording || cam.isRecording()) {
            stopVideoRecording();
        } else {
            startVideoRecording();
        }
    }

    private void startVideoRecording() {
        videoTransition = true;
        updateTvStatus("جاري بدء تسجيل الفيديو...");
        armRecordWatchdog(6000, "تعذر بدء التسجيل • جرّب تاني");

        try {
            String name = "Scope_" + fileStamp() + ".mp4";
            File dir = new File(getFilesDir(), "captures/videos");
            if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory()) {
                throw new Exception("can't create video folder");
            }

            activeVideoFile = new File(dir, name);
            VideoCapture.OutputFileOptions options =
                    new VideoCapture.OutputFileOptions.Builder(activeVideoFile).build();

            cam.startRecording(options, new VideoCapture.OnVideoCaptureCallback() {
                @Override
                public void onStart() {
                    ui.post(() -> {
                        cancelRecordWatchdog();
                        videoTransition = false;
                        videoRecording = true;
                        videoStartedAt = SystemClock.uptimeMillis();
                        startRecordingTicker();
                        updateTvStatus("● REC • " + fw + "×" + fh + " • اضغط مرتين للإيقاف");
                    });
                }

                @Override
                public void onVideoSaved(VideoCapture.OutputFileResults outputFileResults) {
                    final File savedFile = activeVideoFile;
                    activeVideoFile = null;
                    videoTransition = false;
                    videoRecording = false;
                    ui.post(() -> {
                        cancelRecordWatchdog();
                        stopRecordingTicker();
                    });

                    if (savedFile == null || !savedFile.exists() || savedFile.length() == 0) {
                        ui.post(() -> updateTvStatus("التسجيل توقف لكن ملف الفيديو غير موجود"));
                        return;
                    }

                    lastSavedVideoFile = savedFile;
                    final int sessionDur = (int) Math.max(1,
                            Math.round((SystemClock.uptimeMillis() - videoStartedAt) / 1000.0));
                    importNativeMediaIntoSession(
                            savedFile, "video/mp4", "video", "mp4", sessionDur);
                    runBg(ioExec, () -> {
                        Uri gallery = null;
                        String err = null;
                        try {
                            gallery = saveToGallery(savedFile, "video/mp4");
                        } catch (Throwable t) {
                            err = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                        }
                        final Uri g = gallery;
                        final String e = err;
                        ui.post(() -> rememberForOpenPatient(g, savedFile));
                        ui.post(() -> {
                            if (g != null) {
                                updateTvStatus("تم حفظ الفيديو ✓ • Movies/MedicaMall");
                            } else {
                                updateTvStatus("تم حفظ نسخة الفيديو الاحتياطية ✓"
                                        + (e == null ? "" : " • تعذر المعرض: " + e));
                            }
                            if (scopeButtonIndicator != null) {
                                scopeButtonIndicator.setText("🎥 فيديو محفوظ ✓");
                                scopeButtonIndicator.setBackgroundColor(0xFF1B8F3A);
                                ui.postDelayed(MainActivity.this::resetScopeIndicator, 1600);
                            }
                        });
                    });
                }

                @Override
                public void onError(int videoCaptureError, String message, Throwable cause) {
                    final File failedFile = activeVideoFile;
                    activeVideoFile = null;
                    ui.post(() -> {
                        cancelRecordWatchdog();
                        videoTransition = false;
                        videoRecording = false;
                        stopRecordingTicker();
                        String suffix = failedFile != null && failedFile.exists() && failedFile.length() > 0
                                ? " • يوجد ملف جزئي احتياطي" : "";
                        updateTvStatus("خطأ في تسجيل الفيديو • " + message + suffix);
                        if (scopeButtonIndicator != null) {
                            scopeButtonIndicator.setText("خطأ تسجيل");
                            scopeButtonIndicator.setBackgroundColor(0xFFC62828);
                        }
                    });
                }
            });
        } catch (Throwable t) {
            cancelRecordWatchdog();
            activeVideoFile = null;
            videoTransition = false;
            videoRecording = false;
            updateTvStatus("تعذر بدء التسجيل • " + t.getMessage());
        }
    }

    private void stopVideoRecording() {
        if (cam == null) return;
        videoTransition = true;
        updateTvStatus("جاري إيقاف وحفظ الفيديو...");
        armRecordWatchdog(8000, "التسجيل وقف • لو الفيديو ماظهرش في الجلسة جرّب تاني");
        try {
            cam.stopRecording();
        } catch (Throwable t) {
            cancelRecordWatchdog();
            videoTransition = false;
            updateTvStatus("تعذر إيقاف التسجيل • " + t.getMessage());
        }
    }

    private void startRecordingTicker() {
        stopRecordingTicker();
        recordingTicker = new Runnable() {
            @Override
            public void run() {
                if (!videoRecording) return;
                long sec = Math.max(0, (SystemClock.uptimeMillis() - videoStartedAt) / 1000);
                long min = sec / 60;
                sec %= 60;
                if (scopeButtonIndicator != null) {
                    scopeButtonIndicator.setText(String.format(Locale.US,
                            "● REC %02d:%02d", min, sec));
                    scopeButtonIndicator.setBackgroundColor(0xFFD32F2F);
                    if (!showWebScreen) scopeButtonIndicator.setVisibility(View.VISIBLE);
                }
                ui.postDelayed(this, 1000);
            }
        };
        recordingTicker.run();
    }

    private void stopRecordingTicker() {
        if (recordingTicker != null) {
            ui.removeCallbacks(recordingTicker);
            recordingTicker = null;
        }
    }

    private void armRecordWatchdog(long ms, String message) {
        cancelRecordWatchdog();
        recordWatchdog = () -> {
            recordWatchdog = null;
            if (!videoTransition) return;
            videoTransition = false;
            if (cam == null || !cam.isRecording()) {
                videoRecording = false;
                stopRecordingTicker();
                resetScopeIndicator();
            }
            updateTvStatus(message);
        };
        ui.postDelayed(recordWatchdog, ms);
    }

    private void cancelRecordWatchdog() {
        if (recordWatchdog != null) {
            ui.removeCallbacks(recordWatchdog);
            recordWatchdog = null;
        }
    }

    /** Camera closed / unplugged / app hidden while recording: never leave REC stuck on. */
    private void abortRecording(String why) {
        boolean was = videoRecording || videoTransition;
        if (cam != null) {
            try { if (cam.isRecording()) cam.stopRecording(); } catch (Throwable ignored) { }
        }
        cancelRecordWatchdog();
        videoRecording = false;
        videoTransition = false;
        stopRecordingTicker();
        if (scopeButtonIndicator != null) scopeButtonIndicator.setVisibility(View.GONE);
        if (was) updateTvStatus(why);
    }

    private void runBg(ExecutorService ex, Runnable r) {
        if (ex.isShutdown()) return;
        try {
            ex.execute(r);
        } catch (java.util.concurrent.RejectedExecutionException ignored) { }
    }

    private android.graphics.drawable.GradientDrawable pill(int color, int strokeColor) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(14));
        if (strokeColor != 0) g.setStroke(dp(2), strokeColor);
        return g;
    }

    private void resetScopeIndicator() {
        if (scopeButtonIndicator == null || videoRecording) return;
        scopeButtonIndicator.setText("جاهز");
        scopeButtonIndicator.setBackgroundColor(0xCC116EB5);
        scopeButtonIndicator.setVisibility(View.GONE);
    }

    private void flashCapture() {
        if (captureFlash == null) return;
        captureFlash.setVisibility(View.VISIBLE);
        captureFlash.setAlpha(0.65f);
        captureFlash.animate().alpha(0f).setDuration(130)
                .withEndAction(() -> captureFlash.setVisibility(View.GONE)).start();
    }

    private String fileStamp() {
        return new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
    }

    private WebResourceResponse frameResponse() {
        int w, h;
        synchronized (frameLock) {
            long until = SystemClock.uptimeMillis() + 200;
            while (camOpen && seq == served) {
                long wait = until - SystemClock.uptimeMillis();
                if (wait <= 0) break;
                try { frameLock.wait(wait); } catch (InterruptedException e) { break; }
            }
            if (frame == null || seq == served) return empty();
            if (work == null || work.length != frame.length) work = new byte[frame.length];
            System.arraycopy(frame, 0, work, 0, frame.length);
            w = fw; h = fh; served = seq;
        }
        try {
            YuvImage yi = new YuvImage(work, ImageFormat.NV21, w, h, null);
            ByteArrayOutputStream bos = new ByteArrayOutputStream(w * h / 4);
            // live picture only (photos and videos are saved separately at full quality):
            // a lighter JPEG encodes and decodes much faster on the box, so the picture keeps up with the scope
            yi.compressToJpeg(new Rect(0, 0, w, h), LIVE_JPEG_QUALITY, bos);
            Map<String, String> hd = new HashMap<>();
            hd.put("Cache-Control", "no-store");
            hd.put("Access-Control-Allow-Origin", "*");
            return new WebResourceResponse("image/jpeg", null, 200, "OK", hd, new ByteArrayInputStream(bos.toByteArray()));
        } catch (Throwable t) {
            return empty();
        }
    }

    private WebResourceResponse empty() {
        Map<String, String> hd = new HashMap<>();
        hd.put("Cache-Control", "no-store");
        return new WebResourceResponse("image/jpeg", null, 204, "No Content", hd, new ByteArrayInputStream(new byte[0]));
    }

    private void js(String evt) {
        ui.post(() -> {
            if (web != null) web.evaluateJavascript("window.__besNative&&window.__besNative('" + evt + "')", null);
        });
    }


    // ================= TV / remote controls =================
    private void setupTvControls() {
        tvControls = new LinearLayout(this);
        tvControls.setOrientation(LinearLayout.HORIZONTAL);
        tvControls.setGravity(Gravity.CENTER);
        tvControls.setPadding(dp(10), dp(7), dp(10), dp(7));
        tvControls.setBackgroundColor(0xE6111820);

        screenButton = makeTvButton("المرضى");
        lastPhotoButton = makeTvButton("آخر صورة");
        rotateButton = makeTvButton("تدوير");
        wifiButton = makeTvButton("بث Wi-Fi");
        reconnectButton = makeTvButton("إعادة توصيل");
        exitButton = makeTvButton("خروج");
        exitButton.setTag("exit");
        styleTvButton(exitButton, false);

        screenButton.setOnClickListener(v -> toggleScreenMode());
        wifiButton.setOnClickListener(v -> toggleWifiStream());
        lastPhotoButton.setOnClickListener(v -> openLastPhoto());
        rotateButton.setOnClickListener(v -> rotatePreview());
        reconnectButton.setOnClickListener(v -> {
            if (videoRecording || videoTransition) {
                toast("وقّف تسجيل الفيديو الأول (ضغطتين على زر المنظار)");
                return;
            }
            reconnectScope();
        });
        exitButton.setOnClickListener(v -> confirmExit());
        // Scope Box: hidden technician menu (long-press OK on «خروج»)
        exitButton.setOnLongClickListener(v -> {
            BoxMode.askPin(MainActivity.this, MainActivity.this::finish);
            return true;
        });

        // The box shows ONE button under the scope picture: it opens the QR, and everything else
        // (photo, video, rotate, patients screen, Wi-Fi, reconnect, picture tools) is on the doctor's phone.
        // The other buttons stay as objects because the rest of the screen still updates them.
        qrButton = makeTvButton("📱 التحكم وملف المريض من الموبايل (QR)");
        qrButton.setTextSize(19);
        qrButton.setTag("qr");
        styleTvButton(qrButton, false);
        qrButton.setOnClickListener(v -> openNativeQr());
        qrButton.setOnLongClickListener(v -> {   // technician menu (long-press OK)
            BoxMode.askPin(MainActivity.this, MainActivity.this::finish);
            return true;
        });
        qrButton.setId(View.generateViewId());
        qrButton.setNextFocusLeftId(qrButton.getId());
        qrButton.setNextFocusRightId(qrButton.getId());
        qrButton.setNextFocusUpId(qrButton.getId());
        qrButton.setNextFocusDownId(qrButton.getId());
        tvControls.addView(qrButton);

        FrameLayout.LayoutParams controlsLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, dp(72), Gravity.BOTTOM);
        root.addView(tvControls, controlsLp);

        ui.postDelayed(() -> qrButton.requestFocus(), 350);
    }

    private Button makeTvButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(17);
        b.setAllCaps(false);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setMinHeight(dp(52));
        b.setPadding(dp(12), dp(5), dp(12), dp(5));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(54), 1f);
        lp.setMargins(dp(5), 0, dp(5), 0);
        b.setLayoutParams(lp);
        b.setOnFocusChangeListener((v, hasFocus) -> {
            v.setScaleX(hasFocus ? 1.07f : 1f);
            v.setScaleY(hasFocus ? 1.07f : 1f);
            styleTvButton(b, hasFocus);
        });
        b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        b.setStateListAnimator(null);
        styleTvButton(b, false);
        return b;
    }

    private void styleTvButton(Button b, boolean focused) {
        boolean exit = "exit".equals(b.getTag());
        if (focused) {
            b.setBackground(pill(0xFFFFC233, 0xFFFFFFFF));
            b.setTextColor(0xFF0A3F7D);
        } else if ("qr".equals(b.getTag())) {
            b.setBackground(pill(0xFFFFC233, 0));
            b.setTextColor(0xFF0A3F7D);
        } else if (exit) {
            b.setBackground(pill(0xFF2A3038, 0xFFC62828));
            b.setTextColor(0xFFFFB4B4);
        } else {
            b.setBackground(pill(0xFF116EB5, 0));
            b.setTextColor(Color.WHITE);
        }
    }

    /** The web page builds the patient payload (it owns the patient records) and calls qrShow back. */
    private void openNativeQr() {
        if (web == null) return;
        web.evaluateJavascript("window.__mmQrNative?(window.__mmQrNative(),1):0", v -> {
            if (!"1".equals(v)) toast("استنى لحد ما البرنامج يحمّل وجرّب تاني");
        });
    }

    private void showNativeQr(String json) {
        try {
            org.json.JSONObject o = new org.json.JSONObject(json);
            if (qrDialog != null && qrDialog.isShowing()) qrDialog.dismiss();
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.HORIZONTAL);
            box.setGravity(Gravity.CENTER_VERTICAL);
            box.setPadding(dp(20), dp(16), dp(20), dp(8));
            box.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
            TextView t = new TextView(this);
            t.setTextSize(17);
            t.setTextColor(0xFF14324F);
            if (!o.optBoolean("ok") && "hotspot".equals(o.optString("err"))) {
                updateTvStatus("جاري تشغيل شبكة البوكس…");
                toast("مفيش راوتر: البوكس بيشغّل شبكته… ثواني");
                return;
            }
            if (!o.optBoolean("ok")) {
                t.setText("noip".equals(o.optString("err"))
                        ? "البوكس مش متوصل بشبكة واي فاي أو كابل نت."
                        : "مقدرتش أشغّل الرابط. جرّب تاني.");
                box.addView(t);
            } else {
                String qr = o.optString("qr");
                byte[] png = android.util.Base64.decode(qr.substring(qr.indexOf(',') + 1), android.util.Base64.DEFAULT);
                ImageView iv = new ImageView(this);
                iv.setImageBitmap(BitmapFactory.decodeByteArray(png, 0, png.length));
                int side = Math.min(dp(300), (int) (getResources().getDisplayMetrics().heightPixels * 0.55f));
                if (hotspot != null && hotspotSsid != null) {
                    // step 1: join the box's network; step 2: open the page
                    LinearLayout col = new LinearLayout(this);
                    col.setOrientation(LinearLayout.VERTICAL);
                    col.setGravity(Gravity.CENTER_HORIZONTAL);
                    TextView c1 = new TextView(this); c1.setText("1️⃣ صوّر ده الأول: شبكة البوكس"); c1.setTextColor(0xFF0A3F7D); c1.setTextSize(15);
                    col.addView(c1);
                    String wq = PatientQrServer.qrDataUrl("WIFI:T:WPA;S:" + wifiEsc(hotspotSsid) + ";P:" + wifiEsc(hotspotPass) + ";;", 512);
                    byte[] wpng = android.util.Base64.decode(wq.substring(wq.indexOf(',') + 1), android.util.Base64.DEFAULT);
                    ImageView wv = new ImageView(this);
                    wv.setImageBitmap(BitmapFactory.decodeByteArray(wpng, 0, wpng.length));
                    int s2 = Math.min(dp(230), (int) (getResources().getDisplayMetrics().heightPixels * 0.42f));
                    col.addView(wv, new LinearLayout.LayoutParams(s2, s2));
                    TextView c2 = new TextView(this); c2.setText(hotspotSsid + "\n" + hotspotPass); c2.setTextColor(0xFF2B4A66); c2.setTextSize(13);
                    col.addView(c2);
                    box.addView(col);
                    TextView c3 = new TextView(this); c3.setText("2️⃣ وبعدين ده"); c3.setTextColor(0xFF0A3F7D); c3.setTextSize(15);
                    LinearLayout col2 = new LinearLayout(this);
                    col2.setOrientation(LinearLayout.VERTICAL);
                    col2.setGravity(Gravity.CENTER_HORIZONTAL);
                    col2.setPadding(dp(14), 0, 0, 0);
                    col2.addView(c3);
                    col2.addView(iv, new LinearLayout.LayoutParams(s2, s2));
                    box.addView(col2);
                } else {
                    box.addView(iv, new LinearLayout.LayoutParams(side, side));
                }
                String name = o.optString("name");
                t.setTextSize(19);
                t.setText((name.isEmpty() ? "📱 التحكم من الموبايل" : "📱 " + name) + "\n\n"
                        + (hotspot != null
                            ? "1. صوّر كود الشبكة بالموبايل.\n2. صوّر الكود التاني.\n"
                            : "1. الموبايل والبوكس على نفس الشبكة.\n    (مفيش شبكة؟ دوس «📶 الشبكات المتاحة»)\n2. صوّر الكود بكاميرا الموبايل.\n")
                        + "\n" + o.optString("url"));
                LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                tl.setMarginStart(dp(20));
                box.addView(t, tl);
            }
            qrDialog = new AlertDialog.Builder(this)
                    .setView(box)
                    .setPositiveButton("رجوع", null)
                    .setNegativeButton("قفل الرابط", (d, w) -> { stopQr(); toast("الرابط اتقفل على الموبايل"); })
                    .setNeutralButton(hotspot != null ? "📶 قفل شبكة البوكس" : "📶 الشبكات المتاحة",
                            (d, w) -> { if (hotspot != null) { stopBoxHotspot(); toast("شبكة البوكس اتقفلت"); } else openWifiPicker(); })
                    .create();
            qrDialog.show();
        } catch (Exception e) {
            toast("حصلت مشكلة في الـ QR. جرّب تاني.");
        }
    }

    // ---------- the box's own Wi-Fi network (Android local-only hotspot) ----------
    private android.net.wifi.WifiManager.LocalOnlyHotspotReservation hotspot;
    private String hotspotSsid, hotspotPass, hotspotIp;
    private java.util.Set<String> ipsBeforeHotspot;
    private long hotspotAskedAt;
    static final int REQ_HOTSPOT = 9;

    private static String wifiEsc(String v) {
        return v == null ? "" : v.replaceAll("([\\\\;,:\"])", "\\\\$1");
    }

    private java.util.Set<String> currentIps() {
        java.util.Set<String> out = new java.util.HashSet<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses()))
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) out.add(a.getHostAddress());
            }
        } catch (Throwable ignored) { }
        return out;
    }

    private void startBoxHotspot() {
        if (Build.VERSION.SDK_INT < 26) { showNoNetworkHelp("البوكس ده مش بيقدر يطلّع شبكة."); return; }
        String perm = Build.VERSION.SDK_INT >= 33 ? "android.permission.NEARBY_WIFI_DEVICES" : android.Manifest.permission.ACCESS_FINE_LOCATION;
        if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { perm }, REQ_HOTSPOT);
            return;
        }
        android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        if (wm == null) { showNoNetworkHelp("البوكس ده مش بيقدر يطلّع شبكة."); return; }
        ipsBeforeHotspot = currentIps();
        updateTvStatus("جاري تشغيل شبكة البوكس…");
        final long asked = SystemClock.uptimeMillis();
        hotspotAskedAt = asked;
        ui.postDelayed(() -> {   // some boxes never answer at all
            if (hotspot == null && hotspotAskedAt == asked) showNoNetworkHelp("البوكس مردّش لما طلبت منه يطلّع شبكة.");
        }, 15000);
        try {
            wm.startLocalOnlyHotspot(new android.net.wifi.WifiManager.LocalOnlyHotspotCallback() {
                @Override public void onStarted(android.net.wifi.WifiManager.LocalOnlyHotspotReservation r) {
                    hotspot = r;
                    try {
                        if (Build.VERSION.SDK_INT >= 30) {
                            android.net.wifi.SoftApConfiguration c = r.getSoftApConfiguration();
                            hotspotSsid = c.getSsid(); hotspotPass = c.getPassphrase();
                        } else {
                            android.net.wifi.WifiConfiguration c = r.getWifiConfiguration();
                            hotspotSsid = c.SSID; hotspotPass = c.preSharedKey;
                        }
                    } catch (Throwable ignored) { }
                    if (hotspotSsid != null && hotspotSsid.startsWith("\"") && hotspotSsid.endsWith("\""))
                        hotspotSsid = hotspotSsid.substring(1, hotspotSsid.length() - 1);
                    findHotspotIp(0);
                }
                @Override public void onStopped() { hotspot = null; hotspotIp = null; }
                @Override public void onFailed(int reason) {
                    hotspot = null; hotspotIp = null; hotspotAskedAt = 0;
                    showNoNetworkHelp(reason == 2 ? "الواي فاي بتاع البوكس مش بيدعم إنه يطلّع شبكة وهو شغّال كده (كود 2)."
                            : reason == 3 ? "البوكس قافل خاصية الشبكة (كود 3)."
                            : "البوكس مقدرش يطلّع شبكة (كود " + reason + ").");
                }
            }, ui);
        } catch (Throwable t) {
            showNoNetworkHelp("البوكس رفض يطلّع شبكة" + (t instanceof SecurityException ? " (محتاج إذن)." : "."));
        }
    }

    /** No router and the box can't make its own network: the two ways that need no router. */
    private void showNoNetworkHelp(String why) {
        updateTvStatus("مفيش شبكة للموبايل");
        if (qrDialog != null && qrDialog.isShowing()) qrDialog.dismiss();
        TextView t = new TextView(this);
        t.setTextSize(17);
        t.setTextColor(0xFF14324F);
        t.setPadding(dp(22), dp(16), dp(22), dp(4));
        t.setText(why + "\n\n"
                + "الحل الأسهل: هوت سبوت موبايل الدكتور\n"
                + "1. شغّل الهوت سبوت على الموبايل.\n"
                + "2. دوس «📶 الشبكات المتاحة» واختار شبكة الموبايل واكتب الباسورد مرة واحدة. البوكس هيفتكرها بعد كده.\n"
                + "3. دوس رجوع، والكود هيظهر لوحده. صوّره من نفس الموبايل.\n"
                + "وكده الموبايل فاضل عليه نت، فالواتساب شغّال.\n\n"
                + "أو: شغّل هوت سبوت البوكس من إعدادات أندرويد، ووصّل الموبايل بيه، وارجع دوس الزرار الأصفر.");
        qrDialog = new AlertDialog.Builder(this)
                .setView(t)
                .setPositiveButton("📶 الشبكات المتاحة", (d, w) -> openWifiPicker())
                .setNeutralButton("📶 هوت سبوت البوكس", (d, w) -> openSettings("android.settings.TETHER_SETTINGS"))
                .setNegativeButton("رجوع", null)
                .create();
        qrDialog.show();
    }

    /** The box's list of Wi-Fi networks; when the doctor comes back, the QR opens again by itself. */
    private boolean reopenQrOnResume;
    private void openWifiPicker() {
        reopenQrOnResume = true;
        toast("اختار شبكة (مثلاً هوت سبوت موبايلك)، وبعدين دوس رجوع");
        openSettings(Build.VERSION.SDK_INT >= 29 ? android.provider.Settings.Panel.ACTION_WIFI : android.provider.Settings.ACTION_WIFI_SETTINGS);
    }

    private void openSettings(String action) {
        try {
            startActivity(new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable t) {
            try { startActivity(new Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
            catch (Throwable t2) { toast("مقدرتش أفتح الإعدادات"); }
        }
    }

    /** The hotspot interface gets its address a moment after it starts. */
    private void findHotspotIp(int tries) {
        java.util.Set<String> now = currentIps();
        if (ipsBeforeHotspot != null) now.removeAll(ipsBeforeHotspot);
        if (!now.isEmpty()) {
            hotspotIp = now.iterator().next();
            stopQr();               // the link changes to the new address
            openNativeQr();
            return;
        }
        if (tries > 12) { hotspotIp = "192.168.43.1"; stopQr(); openNativeQr(); return; }
        ui.postDelayed(() -> findHotspotIp(tries + 1), 500);
    }

    private void stopBoxHotspot() {
        try { if (hotspot != null) hotspot.close(); } catch (Throwable ignored) { }
        hotspot = null; hotspotIp = null; hotspotSsid = null; hotspotPass = null;
        stopQr();
    }

    /** Support page for the phone: what a technician would otherwise read with adb. */
    // ---- camera mode probe: the scope said MJPEG but the stream came out YUYV at ~10 fps ----
    private final java.util.List<String> modeLog = java.util.Collections.synchronizedList(new ArrayList<>());
    private int probeGeneration = 0;

    private static String sizeStr(Size z) {
        return z == null ? "null" : (z.width + "x" + z.height + " type " + z.type + " fps " + z.fps);
    }

    /** If the live picture stays slow, try the other MJPEG type codes and smaller MJPEG sizes, keep the fastest. */
    private void probeFasterMode(int gen, int step) {
        if (gen != probeGeneration || !camOpen || videoRecording || videoTransition) return;
        Size cur = null;
        try { cur = cam.getPreviewSize(); } catch (Throwable ignored) { }
        modeLog.add("measured " + sizeStr(cur) + " -> " + String.format(Locale.US, "%.1f", lastFps) + " fps");
        if (lastFps >= 18 || cur == null) return;
        java.util.List<Size> tries = new ArrayList<>();
        int[] types = { UVCCamera.UVC_VS_FRAME_MJPEG, UVCCamera.UVC_VS_FORMAT_MJPEG, UVCCamera.FRAME_FORMAT_MJPEG };
        for (int t : types) tries.add(new Size(t, cur.width, cur.height, 30, new ArrayList<>()));
        if (step >= tries.size()) {
            modeLog.add("probe done: still slow at this size; try a smaller size from the phone");
            return;
        }
        Size t = tries.get(step);
        if (t.type == cur.type && step == 0) { probeFasterMode(gen, step + 1); return; }
        modeLog.add("trying " + sizeStr(t));
        try {
            cam.stopPreview();
            cam.setPreviewSize(t);
            cam.startPreview();
        } catch (Throwable e) {
            modeLog.add("  failed: " + e.getMessage());
            try { cam.setPreviewSize(cur); cam.startPreview(); } catch (Throwable ignored) { }
        }
        final Size back = cur;
        final float before = lastFps;
        ui.postDelayed(() -> {
            if (gen != probeGeneration || !camOpen) return;
            modeLog.add("  -> " + String.format(Locale.US, "%.1f", lastFps) + " fps");
            if (lastFps >= 18) { modeLog.add("kept " + sizeStr(t)); return; }
            if (lastFps + 1 < before || SystemClock.uptimeMillis() - lastFrameAt > 1500) {
                try { cam.stopPreview(); cam.setPreviewSize(back); cam.startPreview(); } catch (Throwable ignored) { }
            }
            ui.postDelayed(() -> probeFasterMode(gen, step + 1), 3000);
        }, 4000);
    }

    private String supportInfo() {
        StringBuilder b = new StringBuilder();
        b.append("Medica Mall Scope TV  v").append(Updates.currentVersion(this)).append('\n');
        b.append("Android ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(") • ").append(Build.MODEL).append(" • ").append(Build.HARDWARE).append('\n');
        b.append("camera: ").append(camOpen ? "open " + fw + "x" + fh : "closed").append(" • ").append(currentQualityMode)
         .append(" • callback FPS ").append(String.format(Locale.US, "%.1f", lastFps)).append('\n');
        b.append("screen: ").append(showWebScreen ? "patients (web)" : "scope (native)").append(" • picture: ").append(gpuOn ? "GPU" : "CPU").append('\n');
        try {
            b.append("preview now: ").append(sizeStr(cam == null ? null : cam.getPreviewSize())).append('\n');
            List<Size> all = cam == null ? null : cam.getSupportedSizeList();
            b.append("scope offers:\n");
            if (all != null) for (Size z : all) b.append("  ").append(sizeStr(z)).append(z.fpsList != null ? " " + z.fpsList : "").append('\n');
        } catch (Throwable e) { b.append("sizes: ").append(e).append('\n'); }
        synchronized (modeLog) { b.append("mode probe:\n"); for (String m : modeLog) b.append("  ").append(m).append('\n'); }
        b.append("default home: ").append(BoxMode.isDefaultHome(this)).append(" • guard on: ").append(HomeGuard.isEnabled(this))
         .append(" • overlay allowed: ").append(Build.VERSION.SDK_INT >= 23 && android.provider.Settings.canDrawOverlays(this)).append('\n');
        b.append("ip: ").append(localWifiIpv4()).append(" • box hotspot: ").append(hotspot != null).append('\n');
        try {
            Runtime rt = Runtime.getRuntime();
            b.append("memory: ").append((rt.totalMemory() - rt.freeMemory()) / 1048576).append("/").append(rt.maxMemory() / 1048576).append(" MB\n");
        } catch (Throwable ignored) { }
        b.append("\n--- recent app log ---\n");
        try {
            Process p = Runtime.getRuntime().exec(new String[] { "logcat", "-d", "-t", "400", "--pid=" + android.os.Process.myPid() });
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()));
            String line;
            java.util.ArrayDeque<String> last = new java.util.ArrayDeque<>();
            while ((line = r.readLine()) != null) { last.add(line); if (last.size() > 250) last.poll(); }
            for (String l : last) b.append(l).append('\n');
        } catch (Throwable t) { b.append("log unavailable: ").append(t).append('\n'); }
        return b.toString();
    }

    private void stopQr() {
        if (qrServer != null) { qrServer.stopServer(); qrServer = null; }
    }

    // ---------- picture settings on the box's own scope view (phone scale 0–100, normal 50; zoom 0 = 1x) ----------
    private int nBright = 50, nContrast = 50, nSat = 50, nZoom = 0;
    private boolean nMirror, nFlipV, nFrozen;
    private byte[] previewCopy;
    private boolean nWb;
    private float wbR = 1f, wbG = 1f, wbB = 1f;

    /** Gray-world white balance from the picture on screen right now (works even when the scope has no USB WB control). */
    private boolean measureWhiteBalance() {
        try {
            Bitmap src = null;
            if (gpuOn && tvGpu != null && !nFrozen) src = tvGpu.getBitmap(96, 54);
            else {
                android.graphics.drawable.Drawable d = tvPreview == null ? null : tvPreview.getDrawable();
                if (d instanceof android.graphics.drawable.BitmapDrawable) src = ((android.graphics.drawable.BitmapDrawable) d).getBitmap();
            }
            if (src == null || src.isRecycled()) return false;
            Bitmap small = Bitmap.createScaledBitmap(src, 48, 27, true);
            long r = 0, g = 0, b = 0; int n = 0;
            for (int y = 0; y < small.getHeight(); y++) for (int x = 0; x < small.getWidth(); x++) {
                int c = small.getPixel(x, y);
                int cr = (c >> 16) & 255, cg = (c >> 8) & 255, cb = c & 255;
                int mx = Math.max(cr, Math.max(cg, cb)), mn = Math.min(cr, Math.min(cg, cb));
                if (mx > 245 || mx < 20) continue;          // skip blown-out and black areas
                r += cr; g += cg; b += cb; n++;
            }
            if (small != src) small.recycle();
            if (n < 50) return false;
            float ar = r / (float) n, ag = g / (float) n, ab = b / (float) n, gray = (ar + ag + ab) / 3f;
            wbR = clampGain(gray / Math.max(1f, ar)); wbG = clampGain(gray / Math.max(1f, ag)); wbB = clampGain(gray / Math.max(1f, ab));
            return true;
        } catch (Throwable t) { return false; }
    }

    private static float clampGain(float v) { return Math.max(0.6f, Math.min(1.8f, v)); }

    private void applyNativeView() {
        if (tvPreview == null) return;
        float b = (nBright - 50) * 2.4f;                 // −120…+120 added to each channel
        float c = 0.5f + nContrast / 50f * 0.5f;         // 0.5…1.5
        android.graphics.ColorMatrix m = new android.graphics.ColorMatrix();
        m.setSaturation(nSat / 50f);                     // 0…2
        float t = (1 - c) * 128 + b;
        android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix(new float[] {
                c, 0, 0, 0, t,  0, c, 0, 0, t,  0, 0, c, 0, t,  0, 0, 0, 1, 0 });
        m.postConcat(cm);
        if (nWb) {
            m.postConcat(new android.graphics.ColorMatrix(new float[] {
                    wbR, 0, 0, 0, 0,  0, wbG, 0, 0, 0,  0, 0, wbB, 0, 0,  0, 0, 0, 1, 0 }));
        }
        android.graphics.ColorMatrixColorFilter cf = new android.graphics.ColorMatrixColorFilter(m);
        tvPreview.setColorFilter(cf);
        if (tvGpu != null) {
            android.graphics.Paint lp = new android.graphics.Paint();
            lp.setColorFilter(cf);
            tvGpu.setLayerType(View.LAYER_TYPE_HARDWARE, lp);
        }
        float z = 1f + nZoom / 50f;                      // 1x…3x
        liveFrame.setScaleX(z * (nMirror ? -1 : 1));
        liveFrame.setScaleY(z * (nFlipV ? -1 : 1));
    }

    private org.json.JSONObject nativeState() throws org.json.JSONException {
        org.json.JSONObject o = new org.json.JSONObject();
        o.put("sBright", nBright); o.put("sContrast", nContrast); o.put("sSat", nSat); o.put("sZoom", nZoom);
        o.put("freeze", nFrozen); o.put("rec", videoRecording); o.put("mirror", nMirror); o.put("flipv", nFlipV); o.put("wb", nWb); o.put("stab", nStab);
        return o;
    }

    /** Settings commands for the scope view; returns true when handled here. */
    private boolean nativeSetting(org.json.JSONObject c) {
        if (showWebScreen) return false;
        String a = c.optString("a"), id = c.optString("id");
        if ("step".equals(a)) {
            int d = c.optInt("d");
            switch (id) {
                case "sBright": nBright = Math.max(0, Math.min(100, nBright + d)); break;
                case "sContrast": nContrast = Math.max(0, Math.min(100, nContrast + d)); break;
                case "sSat": nSat = Math.max(0, Math.min(100, nSat + d)); break;
                case "sZoom": nZoom = Math.max(0, Math.min(100, nZoom + d)); break;
                default: return false;
            }
            applyNativeView();
            return true;
        }
        if (!"click".equals(a)) return false;
        switch (id) {
            case "btnFlip": nMirror = !nMirror; break;
            case "btnFlipV": nFlipV = !nFlipV; break;
            case "btnStab": setStab(!nStab); break;
            case "btnFreeze":
                nFrozen = !nFrozen;
                if (gpuOn) {
                    if (nFrozen) { try { tvPreview.setImageBitmap(tvGpu.getBitmap()); } catch (Throwable ignored) { } }
                    else tvPreview.setImageDrawable(null);
                }
                break;
            case "btnWB":
                if (nWb) { nWb = false; wbR = wbG = wbB = 1f; }
                else if (measureWhiteBalance()) { nWb = true; toast("⚪ وايت بالانس اتظبط على الصورة الحالية"); }
                else { toast("وجّه المنظار على حاجة بيضا وجرّب تاني"); }
                break;
            case "btnViewReset":
                nWb = false; wbR = wbG = wbB = 1f; setStab(false);
                nBright = 50; nContrast = 50; nSat = 50; nZoom = 0; nMirror = false; nFlipV = false; nFrozen = false;
                previewRotation = 0; liveFrame.setRotation(0);
                break;
            default: return false;
        }
        applyNativeView();
        return true;
    }

    /** Phone commands that belong to the box's own scope picture (not the web exam screen). */
    private String nativeCmd(String id) {
        switch (id) {
            case "btnSnap":
                if (showWebScreen) return null;
                synchronized (frameLock) { pressFrame = null; }
                captureStillPhoto();
                return "";
            case "btnRec":
                if (showWebScreen) return null;
                toggleVideoRecording();
                return "";
            case "btnRotate":
                if (showWebScreen) return null;
                rotatePreview();
                return "";
            case "n:screen":
                toggleScreenMode();
                return "";
            case "n:live":   // full-screen scope picture on the TV
                closePhotoReview();
                if (showWebScreen) toggleScreenMode();
                return "";
            case "n:reconnect":
                if (videoRecording || videoTransition) toast("وقّف تسجيل الفيديو الأول");
                else reconnectScope();
                return "";
            case "n:wifi":
                toggleWifiStream();
                return "";
            default:
                return null;
        }
    }

    private void confirmExit() {
        if (videoRecording || videoTransition) {
            toast("وقّف تسجيل الفيديو الأول (ضغطتين على زر المنظار)");
            return;
        }
        boolean home = BoxMode.homeMode(this);
        new AlertDialog.Builder(this)
                .setTitle(home ? "الرجوع للشاشة الرئيسية؟" : "الخروج من البرنامج؟")
                .setMessage("المرضى والصور محفوظين على الجهاز.")
                .setPositiveButton(home ? "رجوع" : "خروج", (d, w) -> finish())
                .setNeutralButton("إعدادات الفني", (d, w) ->
                        ui.post(() -> BoxMode.askPin(MainActivity.this, MainActivity.this::finish)))
                .setNegativeButton("إلغاء", null)
                .show();
    }

    private void updateTvStatus(String msg) {
        ui.post(() -> {
            if (tvStatus != null) tvStatus.setText(msg);
        });
    }

    private void queueTvPreview() {
        if (showWebScreen || showingPhotoReview || tvPreview == null || nFrozen || gpuOn) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastPreviewQueued < 50) return; // ~20 fps on the TV box
        if (!previewBusy.compareAndSet(false, true)) return;
        lastPreviewQueued = now;

        byte[] copy;
        int w, h;
        synchronized (frameLock) {
            if (frame == null) {
                previewBusy.set(false);
                return;
            }
            if (previewCopy == null || previewCopy.length != frame.length) previewCopy = new byte[frame.length];
            copy = previewCopy;   // reused: one preview conversion runs at a time (previewBusy)
            System.arraycopy(frame, 0, copy, 0, frame.length);
            w = fw;
            h = fh;
        }

        runBg(previewExec, () -> {
            Bitmap bmp = null;
            try {
                bmp = nv21ToBitmap(copy, w, h);
            } catch (Throwable ignored) { }

            final Bitmap ready = bmp;
            ui.post(() -> {
                if (ready != null && tvPreview != null && !showWebScreen && !showingPhotoReview) {
                    Bitmap old = lastTvBitmap;
                    lastTvBitmap = ready;
                    tvPreview.setImageBitmap(ready);
                    if (old != null && old != ready && !old.isRecycled()) old.recycle();
                } else if (ready != null && !ready.isRecycled()) {
                    ready.recycle();
                }
                previewBusy.set(false);
            });
        });
    }

    /** TV preview at half size for big frames: 4x less work on the box's weak CPU, so the picture stays smooth.
     *  Saved photos and videos still use the full frame. */
    private Bitmap nv21ToBitmapHalf(byte[] data, int width, int height) {
        final int frameSize = width * height;
        if (data == null || data.length < frameSize + frameSize / 2 || width <= 0 || height <= 0) return null;
        final int ow = width / 2, oh = height / 2;
        if (previewArgb == null || previewArgb.length != ow * oh) previewArgb = new int[ow * oh];
        int o = 0;
        for (int j = 0; j < oh; j++) {
            int yRow = (j * 2) * width;
            int uvRow = frameSize + j * width;
            for (int i = 0; i < ow; i++, o++) {
                int y = (data[yRow + i * 2] & 0xff) - 16;
                if (y < 0) y = 0;
                int uvp = uvRow + i * 2;
                int v = (data[uvp] & 0xff) - 128;
                int u = (data[uvp + 1] & 0xff) - 128;
                int y1192 = 1192 * y;
                int r = y1192 + 1634 * v;
                int g = y1192 - 833 * v - 400 * u;
                int b = y1192 + 2066 * u;
                r = r < 0 ? 0 : Math.min(r, 262143);
                g = g < 0 ? 0 : Math.min(g, 262143);
                b = b < 0 ? 0 : Math.min(b, 262143);
                previewArgb[o] = 0xff000000 | ((r << 6) & 0x00ff0000) | ((g >> 2) & 0x0000ff00) | ((b >> 10) & 0x000000ff);
            }
        }
        return Bitmap.createBitmap(previewArgb, ow, oh, Bitmap.Config.ARGB_8888);
    }

    private Bitmap nv21ToBitmap(byte[] data, int width, int height) {
        if (width >= 1280) return nv21ToBitmapHalf(data, width, height);
        final int frameSize = width * height;
        final int need = frameSize + frameSize / 2;
        if (data == null || data.length < need || width <= 0 || height <= 0) return null;
        if (previewArgb == null || previewArgb.length != frameSize) {
            previewArgb = new int[frameSize];
        }

        int yp = 0;
        for (int j = 0; j < height; j++) {
            int uvp = frameSize + (j >> 1) * width;
            int u = 0, v = 0;
            for (int i = 0; i < width; i++, yp++) {
                int y = (data[yp] & 0xff) - 16;
                if (y < 0) y = 0;
                if ((i & 1) == 0) {
                    v = (data[uvp++] & 0xff) - 128;
                    u = (data[uvp++] & 0xff) - 128;
                }

                int y1192 = 1192 * y;
                int r = y1192 + 1634 * v;
                int g = y1192 - 833 * v - 400 * u;
                int b = y1192 + 2066 * u;

                r = r < 0 ? 0 : Math.min(r, 262143);
                g = g < 0 ? 0 : Math.min(g, 262143);
                b = b < 0 ? 0 : Math.min(b, 262143);

                previewArgb[yp] = 0xff000000
                        | ((r << 6) & 0x00ff0000)
                        | ((g >> 2) & 0x0000ff00)
                        | ((b >> 10) & 0x000000ff);
            }
        }
        return Bitmap.createBitmap(previewArgb, width, height, Bitmap.Config.ARGB_8888);
    }

    private void clearTvPreview() {
        ui.post(() -> {
            if (tvPreview != null) tvPreview.setImageDrawable(null);
            Bitmap old = lastTvBitmap;
            lastTvBitmap = null;
            if (old != null && !old.isRecycled()) old.recycle();
        });
    }

    private void toggleScreenMode() {
        closePhotoReview();
        showWebScreen = !showWebScreen;
        web.setVisibility(showWebScreen ? View.VISIBLE : View.GONE);
        setLiveVisible(showWebScreen ? View.GONE : View.VISIBLE);
        screenButton.setText("المرضى");

        if (showWebScreen) {
            web.evaluateJavascript(
                    "window.__mmTvSetVisible&&window.__mmTvSetVisible(true)", null);
            // Patient screen gets the entire TV canvas. The native toolbar/status
            // are useful on the scope preview but only cover clinical UI here.
            if (tvControls != null) tvControls.setVisibility(View.GONE);
            if (tvStatus != null) tvStatus.setVisibility(View.GONE);
            if (scopeButtonIndicator != null) scopeButtonIndicator.setVisibility(View.GONE);

            web.setFocusable(true);
            web.setFocusableInTouchMode(true);
            web.requestFocus();
            ui.postDelayed(() -> {
                if (web != null) {
                    web.evaluateJavascript(
                            "window.__mmTvFocusFirst&&window.__mmTvFocusFirst()", null);
                    toast("الأسهم للتنقل • OK للاختيار • رجوع لصورة المنظار");
                }
            }, 180);
        } else {
            web.evaluateJavascript(
                    "window.__mmTvSetVisible&&window.__mmTvSetVisible(false)", null);
            if (tvControls != null) tvControls.setVisibility(View.VISIBLE);
            if (tvStatus != null) tvStatus.setVisibility(View.VISIBLE);
            if (scopeButtonIndicator != null) {
                scopeButtonIndicator.setVisibility(videoRecording ? View.VISIBLE : View.GONE);
            }

            web.clearFocus();
            web.setFocusable(false);
            web.setFocusableInTouchMode(false);
            if (qrButton != null) qrButton.requestFocus();
            updateTvStatus(camOpen
                    ? "صورة المنظار • " + (currentQualityMode.isEmpty()
                    ? (fw + "×" + fh) : currentQualityMode)
                    : "صورة المنظار • في انتظار الاتصال");
        }
    }

    private void refreshQualitySizes() {
        qualitySizes.clear();
        try {
            List<Size> raw = cam == null ? null : cam.getSupportedSizeList();
            if (raw == null) return;

            // De-duplicate width/height/type/fps combinations while preserving useful modes.
            Map<String, Size> unique = new LinkedHashMap<>();
            for (Size z : raw) {
                if (z == null || z.width <= 0 || z.height <= 0) continue;
                String key = z.width + "x" + z.height + ":" + z.type + ":" + z.fps;
                unique.put(key, z);
            }
            qualitySizes.addAll(unique.values());

            // Lowest -> highest. Prefer MJPEG when two modes have same pixel count.
            Collections.sort(qualitySizes, (a, b) -> {
                int pa = a.width * a.height;
                int pb = b.width * b.height;
                if (pa != pb) return Integer.compare(pa, pb);
                if (isMjpeg(a) != isMjpeg(b)) return isMjpeg(a) ? 1 : -1;
                return Integer.compare(a.fps, b.fps);
            });
        } catch (Throwable ignored) { }

        ui.post(() -> {
            if (qualityButton != null) {
                Size current = null;
                try { current = cam == null ? null : cam.getPreviewSize(); } catch (Throwable ignored) { }
                if (current != null) qualityButton.setText("الجودة " + shortQualityLabel(current));
                else qualityButton.setText("الجودة (" + qualitySizes.size() + ")");
            }
        });
    }

    private int findQualityIndex(Size current) {
        if (current == null) return -1;
        for (int i = 0; i < qualitySizes.size(); i++) {
            Size z = qualitySizes.get(i);
            if (z.width == current.width && z.height == current.height
                    && z.type == current.type && z.fps == current.fps) return i;
        }
        // Fallback: match dimensions only.
        for (int i = 0; i < qualitySizes.size(); i++) {
            Size z = qualitySizes.get(i);
            if (z.width == current.width && z.height == current.height) return i;
        }
        return -1;
    }

    private void tryOneHigherQualityAutomatically() {
        if (!camOpen || qualitySizes.isEmpty()) return;
        Size current = null;
        try { current = cam.getPreviewSize(); } catch (Throwable ignored) { }
        int currentPixels = current == null ? 0 : current.width * current.height;

        // Prefer a clearly better MJPEG mode, but only move one step during auto-upgrade.
        Size candidate = null;
        for (Size z : qualitySizes) {
            int p = z.width * z.height;
            if (p > currentPixels && isMjpeg(z)) {
                candidate = z;
                break;
            }
        }
        if (candidate == null) {
            for (Size z : qualitySizes) {
                if (z.width * z.height > currentPixels) {
                    candidate = z;
                    break;
                }
            }
        }

        // No higher resolution advertised: if the current mode is MJPEG and the
        // scope exposes an uncompressed mode at the same size, test it. Resolution
        // stays 400x400 but compression artifacts may be lower.
        if (candidate == null && current != null && isMjpeg(current)) {
            for (Size z : qualitySizes) {
                if (z.width == current.width && z.height == current.height
                        && !isMjpeg(z)) {
                    candidate = z;
                    break;
                }
            }
        }

        if (candidate != null) switchQuality(candidate, true);
        else showQualityModes();
    }

    private void cycleQuality() {
        if (!camOpen || cam == null) {
            updateTvStatus("الجودة: المنظار غير متصل");
            return;
        }
        refreshQualitySizes();
        if (qualitySizes.isEmpty()) {
            updateTvStatus("المنظار لم يعلن عن دقات إضافية");
            return;
        }

        Size current = null;
        try { current = cam.getPreviewSize(); } catch (Throwable ignored) { }
        int idx = findQualityIndex(current);
        if (idx < 0) idx = qualityIndex;
        int next = (idx + 1) % qualitySizes.size();
        switchQuality(qualitySizes.get(next), false);
    }

    private void switchQuality(Size target, boolean automatic) {
        if (target == null || cam == null || !camOpen) return;
        if (videoRecording || videoTransition || cam.isRecording()) {
            updateTvStatus("أوقف تسجيل الفيديو قبل تغيير الجودة");
            return;
        }

        Size before = null;
        try { before = cam.getPreviewSize(); } catch (Throwable ignored) { }
        final Size previous = before;
        final int generation = ++qualityGeneration;

        updateTvStatus("تجربة جودة " + qualityLabel(target));

        try {
            cam.stopPreview();
            cam.setPreviewSize(target);
            synchronized (frameLock) {
                frame = null;
                work = null;
                seq = 0;
                served = 0;
                fw = target.width;
                fh = target.height;
            }
            lastFrameAt = 0;
            cam.startPreview();

            qualityIndex = findQualityIndex(target);
            currentQualityMode = qualityLabel(target);
            if (qualityButton != null) {
                qualityButton.setText("الجودة " + shortQualityLabel(target));
            }

            // If no frame arrives at the new size, return to the last working size.
            ui.postDelayed(() -> {
                if (generation != qualityGeneration || !camOpen) return;
                long age = lastFrameAt == 0 ? Long.MAX_VALUE
                        : SystemClock.uptimeMillis() - lastFrameAt;
                if (age > 1600 && previous != null) {
                    updateTvStatus("الدقة " + target.width + "×" + target.height
                            + " لم تعمل • رجوع " + previous.width + "×" + previous.height);
                    try {
                        cam.stopPreview();
                        cam.setPreviewSize(previous);
                        synchronized (frameLock) {
                            frame = null;
                            work = null;
                            seq = 0;
                            served = 0;
                            fw = previous.width;
                            fh = previous.height;
                        }
                        cam.startPreview();
                        lastGoodQuality = previous;
                        qualityIndex = findQualityIndex(previous);
                        currentQualityMode = qualityLabel(previous);
                        if (qualityButton != null) {
                            qualityButton.setText("الجودة " + shortQualityLabel(previous));
                        }
                    } catch (Throwable t) {
                        updateTvStatus("فشل الرجوع للدقة السابقة • إعادة توصيل");
                    }
                } else {
                    lastGoodQuality = target;
                    currentQualityMode = qualityLabel(target);
                    updateTvStatus("الجودة تعمل ✓ • " + qualityLabel(target));
                }
            }, automatic ? 2200 : 1800);
        } catch (Throwable t) {
            updateTvStatus("الدقة دي غير مستقرة • " + t.getMessage());
            if (previous != null) {
                try {
                    cam.setPreviewSize(previous);
                    fw = previous.width;
                    fh = previous.height;
                    cam.startPreview();
                } catch (Throwable ignored) { }
            }
        }
    }

    private String qualityLabel(Size z) {
        if (z == null) return "";
        String fmt = isMjpeg(z) ? "MJPEG" :
                (z.type == UVCCamera.UVC_VS_FRAME_UNCOMPRESSED
                        || z.type == UVCCamera.UVC_VS_FORMAT_UNCOMPRESSED
                        || z.type == UVCCamera.FRAME_FORMAT_YUYV ? "Uncompressed" : ("UVC-" + z.type));
        return z.width + "×" + z.height + " • " + fmt + " • " + z.fps + " FPS";
    }

    private String shortQualityLabel(Size z) {
        if (z == null) return "";
        return z.width + "×" + z.height + (isMjpeg(z) ? " M" : " U");
    }

    private void showQualityModes() {
        if (qualitySizes.isEmpty()) return;
        StringBuilder sb = new StringBuilder("الدقات: ");
        int shown = 0;
        for (Size z : qualitySizes) {
            if (shown++ >= 6) {
                sb.append("...");
                break;
            }
            if (shown > 1) sb.append(" | ");
            sb.append(z.width).append("×").append(z.height)
                    .append(isMjpeg(z) ? " M" : " U")
                    .append("@").append(z.fps);
        }
        updateTvStatus(sb.toString());
    }

    private void rotatePreview() {
        previewRotation = (previewRotation + 90) % 360;
        liveFrame.setRotation(previewRotation);
        rotateButton.setText("تدوير " + previewRotation + "°");
    }

    private void reconnectScope() {
        updateTvStatus("إعادة تهيئة USB والكاميرا...");
        if (pendingSingleScopePress != null) {
            ui.removeCallbacks(pendingSingleScopePress);
            pendingSingleScopePress = null;
        }
        if (cam != null && (videoRecording || cam.isRecording())) {
            try { cam.stopRecording(); } catch (Throwable ignored) { }
        }
        videoRecording = false;
        videoTransition = false;
        stopRecordingTicker();
        camOpen = false;
        synchronized (frameLock) {
            frame = null;
            work = null;
            seq = 0;
            served = 0;
        }
        scopeButtonCount = 0;
        if (scopeButtonIndicator != null) scopeButtonIndicator.setText("زر المنظار");
        clearTvPreview();
        if (cam != null) {
            try { cam.release(); } catch (Throwable ignored) { }
            cam = null;
        }
        resized = false;
        bestSize = null;
        qualitySizes.clear();
        qualityIndex = -1;
        lastGoodQuality = null;
        currentQualityMode = "";
        qualityGeneration++;
        initCam();
        ui.postDelayed(this::openFirstUvc, 500);
    }

    // ================= native capture -> patient session =================
    private void importNativeMediaIntoSession(
            File file, String mime, String type, String ext, int durationSeconds) {
        if (file == null || !file.exists() || file.length() <= 0 || web == null) return;

        String token = UUID.randomUUID().toString().replace("-", "");
        nativeSessionFiles.put(token, new NativeSessionFile(file, mime));

        synchronized (nativeSessionFiles) {
            while (nativeSessionFiles.size() > 40) {
                String first = nativeSessionFiles.keySet().iterator().next();
                nativeSessionFiles.remove(first);
            }
        }

        String url = ORIGIN + "/native-media/" + token;
        String script = "(function(){"
                + "var x={url:" + JSONObject.quote(url)
                + ",type:" + JSONObject.quote(type)
                + ",ext:" + JSONObject.quote(ext)
                + ",dur:" + Math.max(0, durationSeconds) + "};"
                + "if(window.__mmImportNativeMedia){window.__mmImportNativeMedia(x);}"
                + "else{(window.__mmPendingNativeMedia=window.__mmPendingNativeMedia||[]).push(x);}"
                + "})()";
        final long startedAt = SystemClock.uptimeMillis();
        ui.post(() -> web.evaluateJavascript(script, null));
        ui.postDelayed(() -> {
            if (lastImportResultAt < startedAt) {
                updateTvStatus(("video".equals(type) ? "الفيديو" : "الصورة")
                        + " محفوظ على الجهاز • الربط بالجلسة ماردش – افتح «المرضى» واتأكد");
            }
        }, 20000);
    }

    private WebResourceResponse nativeSessionMediaResponse(Uri uri) {
        String path = uri == null ? null : uri.getPath();
        if (path == null) return notFoundResponse();
        String token = path.substring(path.lastIndexOf('/') + 1);
        NativeSessionFile entry = nativeSessionFiles.get(token);
        if (entry == null || entry.file == null || !entry.file.exists()) {
            return notFoundResponse();
        }

        try {
            Map<String, String> hd = new HashMap<>();
            hd.put("Cache-Control", "no-store");
            hd.put("Content-Length", String.valueOf(entry.file.length()));
            return new WebResourceResponse(
                    entry.mime, null, 200, "OK", hd, new FileInputStream(entry.file));
        } catch (Throwable ignored) {
            return notFoundResponse();
        }
    }

    private WebResourceResponse notFoundResponse() {
        return new WebResourceResponse(
                "text/plain", "utf-8", 404, "Not Found",
                Collections.singletonMap("Cache-Control", "no-store"),
                new ByteArrayInputStream("not found".getBytes(StandardCharsets.UTF_8)));
    }

    // ================= Wi-Fi live view =================
    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void toggleWifiStream() {
        if (wifiServer != null && wifiServer.isRunning()) {
            stopWifiStream();
            toast("تم إيقاف عرض Wi-Fi");
            return;
        }

        WifiStreamServer server = new WifiStreamServer(WIFI_PORT);
        if (!server.startServer()) {
            toast("مقدرتش أشغل بث Wi-Fi على المنفذ " + WIFI_PORT);
            return;
        }
        wifiServer = server;
        wifiButton.setText("إيقاف البث");

        String ip = localWifiIpv4();
        final String url = ip == null ? null : "http://" + ip + ":" + WIFI_PORT + "/";
        String message;
        if (url == null) {
            message = "البث شغال، لكن مفيش عنوان شبكة محلي واضح.\n"
                    + "اتأكد إن الجهازين على نفس شبكة Wi-Fi ثم اقفل البث وشغله تاني.";
        } else {
            message = "افتح الرابط ده من اللابتوب أو أي جهاز على نفس شبكة Wi-Fi:\n\n"
                    + url
                    + "\n\nالبث محلي داخل الشبكة، والصورة فقط هي اللي بتتعرض.";
        }

        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle("Wi-Fi Live View")
                .setMessage(message)
                .setNegativeButton("إغلاق", null);
        if (url != null) {
            dialog.setPositiveButton("نسخ الرابط", (d, w) -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("Medica Mall Scope Wi-Fi", url));
                toast("تم نسخ الرابط");
            });
        }
        dialog.show();
    }

    private void stopWifiStream() {
        WifiStreamServer s = wifiServer;
        wifiServer = null;
        if (s != null) s.stopServer();
        if (wifiButton != null) wifiButton.setText("بث Wi-Fi");
    }

    private String localWifiIpv4() {
        String fallback = null;
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName() == null ? "" : ni.getName().toLowerCase();
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress() || !a.isSiteLocalAddress()) continue;
                    String host = a.getHostAddress();
                    if (name.startsWith("wlan") || name.startsWith("ap")
                            || name.startsWith("wifi") || name.startsWith("eth")
                            || name.startsWith("rndis")) {
                        return host;
                    }
                    if (fallback == null) fallback = host;
                }
            }
        } catch (Throwable ignored) { }
        return fallback;
    }

    private synchronized byte[] latestWifiJpeg() {
        if (!camOpen) return null;

        long now = SystemClock.uptimeMillis();
        if (wifiJpeg != null && now - lastWifiEncode < 120) return wifiJpeg;

        byte[] copy;
        int w, h;
        synchronized (frameLock) {
            if (frame == null) return null;
            copy = new byte[frame.length];
            System.arraycopy(frame, 0, copy, 0, frame.length);
            w = fw;
            h = fh;
        }

        try {
            YuvImage yi = new YuvImage(copy, ImageFormat.NV21, w, h, null);
            ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.max(64 * 1024, w * h / 6));
            if (!yi.compressToJpeg(new Rect(0, 0, w, h), 76, bos)) return null;
            wifiJpeg = bos.toByteArray();
            lastWifiEncode = now;
            return wifiJpeg;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private class WifiStreamServer extends Thread {
        private final int port;
        private volatile boolean running;
        private ServerSocket server;

        WifiStreamServer(int port) {
            super("MedicaMall-WiFi-Stream");
            this.port = port;
        }

        boolean startServer() {
            try {
                server = new ServerSocket(port);
                server.setReuseAddress(true);
                running = true;
                start();
                return true;
            } catch (Exception e) {
                running = false;
                try { if (server != null) server.close(); } catch (Exception ignored) { }
                return false;
            }
        }

        boolean isRunning() {
            return running;
        }

        void stopServer() {
            running = false;
            try { if (server != null) server.close(); } catch (Exception ignored) { }
            interrupt();
        }

        @Override
        public void run() {
            while (running) {
                try {
                    Socket socket = server.accept();
                    socket.setTcpNoDelay(true);
                    new Thread(() -> handleClient(socket), "MedicaMall-WiFi-Client").start();
                } catch (Exception e) {
                    if (running) ui.post(() -> toast("اتوقف بث Wi-Fi"));
                    break;
                }
            }
            running = false;
            ui.post(() -> {
                if (wifiServer == this) {
                    wifiServer = null;
                    if (wifiButton != null) wifiButton.setText("بث Wi-Fi");
                }
            });
        }

        private void handleClient(Socket socket) {
            try (Socket s = socket) {
                InputStream in = s.getInputStream();
                OutputStream out = s.getOutputStream();

                String first = readRequestLine(in);
                String path = "/";
                if (first != null) {
                    String[] parts = first.split(" ");
                    if (parts.length >= 2) path = parts[1];
                }
                drainHeaders(in);

                if (path.startsWith("/stream.mjpg")) {
                    streamMjpeg(out);
                } else if (path.startsWith("/snapshot.jpg")) {
                    serveSnapshot(out);
                } else {
                    serveViewer(out);
                }
            } catch (Throwable ignored) { }
        }

        private String readRequestLine(InputStream in) throws Exception {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            int prev = -1;
            for (int i = 0; i < 2048; i++) {
                int c = in.read();
                if (c < 0) break;
                if (prev == '\r' && c == '\n') break;
                if (c != '\r') b.write(c);
                prev = c;
            }
            return b.toString("US-ASCII");
        }

        private void drainHeaders(InputStream in) throws Exception {
            int state = 0;
            for (int i = 0; i < 8192; i++) {
                int c = in.read();
                if (c < 0) return;
                if (state == 0 && c == '\r') state = 1;
                else if (state == 1 && c == '\n') state = 2;
                else if (state == 2 && c == '\r') state = 3;
                else if (state == 3 && c == '\n') return;
                else state = 0;
            }
        }

        private void serveViewer(OutputStream out) throws Exception {
            String html = "<!doctype html><html><head><meta charset='utf-8'>"
                    + "<meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1'>"
                    + "<title>Medica Mall Scope</title>"
                    + "<style>html,body{margin:0;width:100%;height:100%;background:#000;overflow:hidden}"
                    + "img{width:100%;height:100%;object-fit:contain;display:block}"
                    + ".tag{position:fixed;top:10px;left:10px;background:#116eb5;color:#fff;"
                    + "font:14px sans-serif;padding:7px 10px;border-radius:8px;opacity:.9}</style></head>"
                    + "<body><img src='/stream.mjpg'><div class='tag'>Medica Mall Scope · Live</div></body></html>";
            byte[] body = html.getBytes(StandardCharsets.UTF_8);
            writeText(out, "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n"
                    + "Cache-Control: no-store\r\nConnection: close\r\nContent-Length: "
                    + body.length + "\r\n\r\n");
            out.write(body);
            out.flush();
        }

        private void serveSnapshot(OutputStream out) throws Exception {
            byte[] jpg = latestWifiJpeg();
            if (jpg == null) {
                writeText(out, "HTTP/1.1 503 Service Unavailable\r\nContent-Type: text/plain; charset=utf-8\r\n"
                        + "Cache-Control: no-store\r\nConnection: close\r\n\r\nWaiting for camera");
                out.flush();
                return;
            }
            writeText(out, "HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nCache-Control: no-store\r\n"
                    + "Connection: close\r\nContent-Length: " + jpg.length + "\r\n\r\n");
            out.write(jpg);
            out.flush();
        }

        private void streamMjpeg(OutputStream out) throws Exception {
            writeText(out, "HTTP/1.1 200 OK\r\nConnection: close\r\nCache-Control: no-store, no-cache\r\n"
                    + "Pragma: no-cache\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\n\r\n");
            while (running) {
                byte[] jpg = latestWifiJpeg();
                if (jpg == null) {
                    SystemClock.sleep(150);
                    continue;
                }
                writeText(out, "--frame\r\nContent-Type: image/jpeg\r\nContent-Length: "
                        + jpg.length + "\r\n\r\n");
                out.write(jpg);
                writeText(out, "\r\n");
                out.flush();
                SystemClock.sleep(120);
            }
        }

        private void writeText(OutputStream out, String text) throws Exception {
            out.write(text.getBytes(StandardCharsets.US_ASCII));
        }
    }

    // ================= misc helpers =================
    private void openExternal(String url) {
        ui.post(() -> {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Exception e) {
                Toast.makeText(this, "مفيش تطبيق يفتح الرابط ده", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private static String safeName(String n) {
        String s = (n == null ? "file" : n).replaceAll("[\\\\/:*?\"<>|]+", "_").trim();
        return s.isEmpty() ? "file" : s;
    }

    // ---- copies of a patient's videos outside the exam page (box gallery + app backup), so deleting the patient removes them ----
    private android.content.SharedPreferences patientMediaPrefs() { return getSharedPreferences("patient_media", MODE_PRIVATE); }

    private void rememberForOpenPatient(Uri gallery, File backup) {
        if (web == null) return;
        web.evaluateJavascript("(function(){try{var p=window.__mmPageApi&&__mmPageApi.current();return p?p.id:''}catch(e){return ''}})()", v -> {
            String pid = v == null ? "" : v.replace("\"", "");
            if (pid.isEmpty() || "null".equals(pid)) return;
            try {
                android.content.SharedPreferences sp = patientMediaPrefs();
                org.json.JSONArray a = new org.json.JSONArray(sp.getString(pid, "[]"));
                if (gallery != null) a.put("uri:" + gallery);
                if (backup != null) a.put("file:" + backup.getAbsolutePath());
                sp.edit().putString(pid, a.toString()).apply();
            } catch (Throwable ignored) { }
        });
    }

    /** Called after the patient's record was deleted on the phone. Returns how many copies were removed. */
    int deletePatientCopies(String pid) {
        int n = 0;
        try {
            android.content.SharedPreferences sp = patientMediaPrefs();
            org.json.JSONArray a = new org.json.JSONArray(sp.getString(pid, "[]"));
            for (int i = 0; i < a.length(); i++) {
                String k = a.optString(i);
                try {
                    if (k.startsWith("uri:")) {
                        Uri u = Uri.parse(k.substring(4));
                        if ("file".equals(u.getScheme())) { if (u.getPath() != null && new File(u.getPath()).delete()) n++; }
                        else if (getContentResolver().delete(u, null, null) > 0) n++;
                    }
                    else if (k.startsWith("file:")) { if (new File(k.substring(5)).delete()) n++; }
                } catch (Throwable ignored) { }
            }
            sp.edit().remove(pid).apply();
        } catch (Throwable ignored) { }
        return n;
    }

    private Uri saveToGallery(File f, String mime) throws Exception {
        String name = f.getName();
        boolean img = mime != null && mime.startsWith("image/");
        boolean vid = mime != null && mime.startsWith("video/");
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            if (mime != null && !mime.isEmpty()) cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            Uri coll;
            if (img) {
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/MedicaMall");
                coll = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            } else if (vid) {
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/MedicaMall");
                coll = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
            } else {
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MedicaMall");
                coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            }
            Uri uri = getContentResolver().insert(coll, cv);
            if (uri == null) throw new Exception("insert failed");
            try (InputStream in = new FileInputStream(f); OutputStream out = getContentResolver().openOutputStream(uri)) {
                copy(in, out);
            }
            return uri;
        } else {
            String dirName = img ? Environment.DIRECTORY_PICTURES : vid ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_DOWNLOADS;
            File dir = new File(Environment.getExternalStoragePublicDirectory(dirName), "MedicaMall");
            dir.mkdirs();
            File dst = new File(dir, name);
            try (InputStream in = new FileInputStream(f); OutputStream out = new FileOutputStream(dst)) {
                copy(in, out);
            }
            MediaScannerConnection.scanFile(this, new String[]{dst.getAbsolutePath()}, new String[]{mime}, null);
            return Uri.fromFile(dst);
        }
    }

    private static void copy(InputStream in, OutputStream out) throws Exception {
        byte[] b = new byte[64 * 1024];
        int r;
        while ((r = in.read(b)) > 0) out.write(b, 0, r);
    }

    private void toast(String msg) {
        ui.post(() -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show());
    }

    // ================= JS bridge =================
    class Bridge {
        @JavascriptInterface
        public boolean isConnected() { return camOpen; }

        @JavascriptInterface
        public String frameSize() { synchronized (frameLock) { return fw + "x" + fh; } }

        @JavascriptInterface
        public String version() { return "android-1"; }

        @JavascriptInterface
        public void fileBegin(String id, String name, String mime) {
            try {
                File dir = new File(getCacheDir(), "out");
                dir.mkdirs();
                File f = new File(dir, safeName(name));
                synchronized (outFiles) {
                    outFiles.put(id, f);
                    outMime.put(id, mime);
                    outStreams.put(id, new FileOutputStream(f));
                }
            } catch (Exception e) { toast("خطأ في حفظ الملف"); }
        }

        @JavascriptInterface
        public void fileChunk(String id, String b64) {
            try {
                OutputStream o;
                synchronized (outFiles) { o = outStreams.get(id); }
                if (o != null) o.write(Base64.decode(b64, Base64.DEFAULT));
            } catch (Exception e) { toast("خطأ في حفظ الملف"); }
        }

        @JavascriptInterface
        public void fileEnd(String id) {
            try {
                OutputStream o;
                synchronized (outFiles) { o = outStreams.remove(id); }
                if (o != null) o.close();
            } catch (Exception ignored) { }
        }

        @JavascriptInterface
        public void saveFiles(String idsCsv) {
            int ok = 0;
            for (String id : idsCsv.split(",")) {
                File f; String mime;
                synchronized (outFiles) { f = outFiles.get(id); mime = outMime.get(id); }
                if (f == null) continue;
                try { saveToGallery(f, mime); ok++; } catch (Exception e) { toast("مقدرتش أحفظ " + f.getName()); }
            }
            if (ok > 0) toast("✔ اتحفظ في المعرض / Download › MedicaMall");
        }

        @JavascriptInterface
        public void shareFiles(String idsCsv, String title) {
            ArrayList<Uri> uris = new ArrayList<>();
            String type = null;
            for (String id : idsCsv.split(",")) {
                File f; String mime;
                synchronized (outFiles) { f = outFiles.get(id); mime = outMime.get(id); }
                if (f == null) continue;
                uris.add(FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".files", f));
                String m = (mime == null || mime.isEmpty()) ? "*/*" : mime;
                if (type == null) type = m;
                else if (!type.equals(m)) type = type.split("/")[0].equals(m.split("/")[0]) ? type.split("/")[0] + "/*" : "*/*";
            }
            if (uris.isEmpty()) return;
            Intent send;
            if (uris.size() == 1) {
                send = new Intent(Intent.ACTION_SEND);
                send.putExtra(Intent.EXTRA_STREAM, uris.get(0));
            } else {
                send = new Intent(Intent.ACTION_SEND_MULTIPLE);
                send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
            }
            send.setType(type);
            if (title != null && !title.isEmpty()) send.putExtra(Intent.EXTRA_TEXT, title);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(send, "مشاركة");
            ui.post(() -> startActivity(chooser));
        }

        @JavascriptInterface
        public void printHtml(String html, String title) {
            ui.post(() -> {
                WebView pv = new WebView(MainActivity.this);
                pv.setWebViewClient(new WebViewClient() {
                    @Override
                    public void onPageFinished(WebView v, String url) {
                        ui.postDelayed(() -> {
                            String job = (title == null || title.isEmpty()) ? "Medica Mall Report" : title;
                            PrintManager pm = (PrintManager) getSystemService(PRINT_SERVICE);
                            pm.print(job, v.createPrintDocumentAdapter(job),
                                    new PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build());
                        }, 400);
                    }
                });
                pv.loadDataWithBaseURL(ORIGIN + "/", html, "text/html", "UTF-8", null);
                printView = pv; // keep a reference until printing is done
            });
        }

        @JavascriptInterface
        public void openExternal(String url) { MainActivity.this.openExternal(url); }

        @JavascriptInterface
        public void reloadWeb() { ui.post(() -> web.reload()); }

        @JavascriptInterface
        public void sessionImportResult(String type, boolean ok, String message) {
            lastImportResultAt = SystemClock.uptimeMillis();
            ui.post(() -> {
                if (ok) {
                    updateTvStatus("video".equals(type)
                            ? "تم حفظ الفيديو وربطه بالجلسة ✓"
                            : "تم حفظ الصورة وربطها بالجلسة ✓");
                } else {
                    updateTvStatus(("video".equals(type) ? "الفيديو" : "الصورة")
                            + " محفوظ على الجهاز • ربط الجلسة فشل"
                            + (message == null || message.isEmpty() ? "" : " • " + message));
                }
            });
        }

        @JavascriptInterface
        public void toast(String msg) { MainActivity.this.toast(msg); }

        @JavascriptInterface
        public int deletePatientCopies(String pid) { return pid == null || pid.isEmpty() ? 0 : MainActivity.this.deletePatientCopies(pid); }

        /**
         * Opens (or refreshes) the patient's QR session for the doctor's phone.
         * json: {name, age, sex, phone, notes, doctor, sign, files:[{id,name,type,mime}]} (files sent first with fileBegin…).
         * Returns {ok, url, qr} or {ok:false, err}.
         */
        @JavascriptInterface
        public String qrOpen(String json) {
            try {
                org.json.JSONObject p = new org.json.JSONObject(json);
                String ip = hotspot != null && hotspotIp != null ? hotspotIp : localWifiIpv4();
                if (ip == null) {
                    // no router: the box makes its own network, then shows the two codes by itself
                    if (hotspot == null) { ui.post(MainActivity.this::startBoxHotspot); return "{\"ok\":false,\"err\":\"hotspot\"}"; }
                    return "{\"ok\":false,\"err\":\"noip\"}";
                }
                PatientQrServer s = qrServer;
                if (s == null || !s.isRunning()) {
                    if (s != null) s.stopServer();
                    s = new PatientQrServer(new PatientQrServer.Host() {
                        @Override public File file(String id) { synchronized (outFiles) { return outFiles.get(id); } }
                        @Override public String mime(String id) { synchronized (outFiles) { return outMime.get(id); } }
                        @Override public void onSave(String data) {
                            ui.post(() -> {
                                if (web != null) web.evaluateJavascript(
                                        "window.__mmQrSave&&window.__mmQrSave(" + org.json.JSONObject.quote(data) + ")", null);
                            });
                        }
                        @Override public String diag() { return supportInfo(); }
                        @Override public String onCmd(String data) {
                            final String[] res = { "{}" };
                            final boolean[] nat = { false };
                            final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
                            ui.post(() -> {
                                if (web == null) { done.countDown(); return; }
                                try {
                                    org.json.JSONObject c = new org.json.JSONObject(data);
                                    if (nativeSetting(c)) nat[0] = true;
                                    else if ("click".equals(c.optString("a")) && nativeCmd(c.optString("id")) != null) nat[0] = true;
                                } catch (Exception ignored) { }
                                web.evaluateJavascript("window.__mmQrCmd?window.__mmQrCmd(" + org.json.JSONObject.quote(nat[0] ? "{\"a\":\"state\"}" : data) + "):'{}'",
                                        v -> {
                                            try { if (v != null && v.startsWith("\"")) res[0] = new org.json.JSONArray("[" + v + "]").getString(0); }
                                            catch (Exception ignored) { }
                                            done.countDown();
                                        });
                            });
                            try { done.await(2, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
                            try {   // the box's own scope view: report its state, not the hidden web camera's
                                org.json.JSONObject st = new org.json.JSONObject(res[0]);
                                st.put("box", showWebScreen ? "web" : "live");
                                st.put("v", Updates.currentVersion(MainActivity.this));
                                if (!showWebScreen) {
                                    org.json.JSONObject ns = nativeState();
                                    for (java.util.Iterator<String> it = ns.keys(); it.hasNext(); ) { String k = it.next(); st.put(k, ns.get(k)); }
                                }
                                return st.toString();
                            } catch (Exception e) { return res[0]; }
                        }
                    }, p);
                    if (!s.startServer()) return "{\"ok\":false,\"err\":\"port\"}";
                    qrServer = s;
                } else {
                    s.update(p);
                }
                String url = "http://" + ip + ":" + PatientQrServer.PORT + "/p/" + s.token();
                org.json.JSONObject r = new org.json.JSONObject();
                r.put("ok", true);
                r.put("url", url);
                r.put("qr", PatientQrServer.qrDataUrl(url, 520));
                return r.toString();
            } catch (Throwable t) {
                return "{\"ok\":false,\"err\":\"fail\"}";
            }
        }

        /** Closes the QR session: the link stops working on the phone. */
        @JavascriptInterface
        public void qrShow(String json) {
            ui.post(() -> showNativeQr(json));
        }

        @JavascriptInterface
        public void qrClose() {
            PatientQrServer s = qrServer;
            qrServer = null;
            if (s != null) s.stopServer();
        }
    }

    // ================= lifecycle =================
    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_FILE && fileCb != null) {
            fileCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
            fileCb = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (showingPhotoReview) {
            closePhotoReview();
            return;
        }
        if (customView != null) {
            chrome.onHideCustomView();
            return;
        }
        if (showWebScreen) {
            // close an open web dialog first; only then go back to the scope picture
            web.evaluateJavascript(
                    "(function(){var d=document.querySelector('dialog[open]');if(d){d.close();return 1}return 0})()",
                    v -> { if (!"1".equals(v)) toggleScreenMode(); });
            return;
        }
        if (tvControls != null && tvControls.getVisibility() != View.VISIBLE) {
            tvControls.setVisibility(View.VISIBLE);
            if (qrButton != null) qrButton.requestFocus();
            return;
        }
        if (videoRecording || videoTransition) {
            toast("وقّف تسجيل الفيديو الأول (ضغطتين على زر المنظار)");
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - lastBackAt < 2000) {
            super.onBackPressed();
            return;
        }
        lastBackAt = now;
        toast(BoxMode.homeMode(this) ? "اضغط رجوع مرة تانية للرجوع للشاشة الرئيسية" : "اضغط رجوع مرة تانية للخروج");
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getKeyCode() == KeyEvent.KEYCODE_MENU) {
                if (tvControls != null) {
                    tvControls.setVisibility(tvControls.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                    if (tvControls.getVisibility() == View.VISIBLE && qrButton != null) qrButton.requestFocus();
                }
                return true;
            }
            if (event.getKeyCode() == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                toggleScreenMode();
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (reopenQrOnResume) {
            reopenQrOnResume = false;
            stopQr();   // the address may have changed with the new network
            ui.postDelayed(() -> { if (!isFinishing()) openNativeQr(); }, 2500);
        }
        BoxMode.immersive(this);
        Updates.onResume(this);
        ui.postDelayed(() -> { if (!isFinishing()) Updates.checkAppSoon(MainActivity.this); }, 6000);
        BoxMode.ensureDefaultHome(this);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) BoxMode.immersive(this);
    }

    @Override
    protected void onStop() {
        super.onStop();
        // HOME / another app while recording: stop and save instead of recording in the background
        if (!isChangingConfigurations() && (videoRecording || videoTransition)) {
            if (videoRecording) stopVideoRecording();
            else abortRecording("التسجيل اتوقف لأن البرنامج اتقفل");
        }
    }

    @Override
    protected void onDestroy() {
        stopWifiStream();
        if (qrServer != null) { qrServer.stopServer(); qrServer = null; }
        try { if (hotspot != null) hotspot.close(); } catch (Throwable ignored) { }
        camOpen = false;
        if (pendingSingleScopePress != null) ui.removeCallbacks(pendingSingleScopePress);
        cancelRecordWatchdog();
        stopRecordingTicker();
        if (cam != null && (videoRecording || cam.isRecording())) {
            try { cam.stopRecording(); } catch (Throwable ignored) { }
        }
        // release the camera first so no frame/video callback reaches a dead executor
        if (cam != null) {
            try { cam.release(); } catch (Throwable ignored) { }
            cam = null;
        }
        previewExec.shutdownNow();
        ioExec.shutdown();
        clearTvPreview();
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
