package com.eboard.defect.realwear;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureRequest;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.util.Size;
import android.view.WindowManager;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.annotation.OptIn;
import androidx.camera.camera2.interop.Camera2CameraControl;
import androidx.camera.camera2.interop.Camera2CameraInfo;
import androidx.camera.camera2.interop.CaptureRequestOptions;
import androidx.camera.camera2.interop.ExperimentalCamera2Interop;
import androidx.camera.core.Camera;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.FocusMeteringAction;
import androidx.camera.core.MeteringPoint;
import androidx.camera.core.SurfaceOrientedMeteringPointFactory;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.core.resolutionselector.AspectRatioStrategy;
import androidx.camera.core.resolutionselector.ResolutionSelector;
import androidx.camera.core.resolutionselector.ResolutionStrategy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.eboard.defect.LauncherActivity;
import com.eboard.defect.R;
import com.eboard.defect.common.Boards;
import com.eboard.defect.common.Detection;
import com.eboard.defect.common.ModelInfo;
import com.eboard.defect.common.NcnnDetector;
import com.eboard.defect.common.Prefs;
import com.eboard.defect.common.Protocol;
import com.google.common.util.concurrent.ListenableFuture;

import org.java_websocket.WebSocket;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * RealWear mode: camera + detection + boxes on screen, controlled by the display.
 * Also listens for the voice commands "Start detection" / "Stop detection"
 * (RealWear turns visible button text into voice commands).
 */
public class RealWearActivity extends AppCompatActivity implements RealWearServer.Listener {
    private static final String TAG = "RealWearActivity";
    /** Shown in load errors, so it is clear which version of the app the RealWear runs. */
    static final String APP_BUILD = "2026-11-19 classifiers + fixed-size";
    private static final int REQ_CAMERA = 1;
    private static final int STREAM_MAX_WIDTH = 960;
    private static final long IDLE_STREAM_INTERVAL_MS = 100;   // ~10 fps preview when not detecting

    private PreviewView previewView;
    private OverlayView overlay;
    private TextView statusText, bannerText;

    private RealWearServer server;
    private RealWearModelStore store;
    private NsdManager nsd;
    private NsdManager.RegistrationListener nsdListener;

    private final ExecutorService analysisExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService modelExecutor = Executors.newSingleThreadExecutor();
    // JPEG-encoding frames for the display runs here, so it never delays the next detection
    private final ExecutorService streamExecutor = Executors.newSingleThreadExecutor();
    // detection runs here, so the camera thread never waits for the model
    private final ExecutorService inferExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean inferBusy = new AtomicBoolean(false);
    private final MotionTracker motion = new MotionTracker();
    // reusable screen buffers for the live view (a few, so one is never overwritten while shown)
    private final Bitmap[] displayPool = new Bitmap[4];
    private int displayIdx = 0;
    private final AtomicBoolean streamBusy = new AtomicBoolean(false);
    private ImageView syncedView;
    private volatile long inferMs = 0;

    // State shared between threads
    private volatile boolean running = false;
    private volatile boolean modelReady = false;
    private volatile ModelInfo model;
    private volatile String engine = "";
    private volatile String lastError = "";
    private volatile float conf, iou;
    private volatile int clients = 0;
    private volatile float fps = 0f;
    private volatile String board = "A";          // which board's model is active
    private volatile boolean fallingBack = false;
    private volatile boolean syncedMode = false;
    private volatile boolean tuning = false;
    private volatile boolean centreArea = false;
    /** Centre-area mode: the middle 60% of the width and height. Defects keep the same size to the
     *  model because the input size shrinks by the same factor (640 -> 384). 60% rather than 65%
     *  because 416 (a 13x13 grid) crashes the ncnn engine on the RealWear; 384 does not. */
    static final float CENTRE_FRACTION = 0.60f;
    private Camera camera;
    private long lastFrameMs = 0, lastStreamMs = 0;
    private String cachedIp;
    private long ipCheckedMs = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_realwear);

        previewView = findViewById(R.id.preview);
        overlay = findViewById(R.id.overlay);
        syncedView = findViewById(R.id.syncedView);
        statusText = findViewById(R.id.statusText);
        bannerText = findViewById(R.id.bannerText);
        previewView.setScaleType(PreviewView.ScaleType.FIT_CENTER);

        Button start = findViewById(R.id.btnStart);
        Button stop = findViewById(R.id.btnStop);
        Button mode = findViewById(R.id.btnMode);
        start.setOnClickListener(v -> setRunning(true));
        stop.setOnClickListener(v -> setRunning(false));
        mode.setOnClickListener(v -> confirmChangeMode());
        // say "Focus" on the RealWear to focus on the centre straight away
        findViewById(R.id.btnFocus).setOnClickListener(v -> focusNow());

        Prefs prefs = new Prefs(this);
        conf = prefs.conf();
        iou = prefs.iou();
        board = Boards.isValid(prefs.board()) ? prefs.board() : Boards.KEYS[0];
        syncedMode = prefs.syncedView();
        centreArea = prefs.centreArea();
        overlay.setArea(centreArea ? CENTRE_FRACTION : 0f);

        store = new RealWearModelStore(this);
        loadStoredModel();
        startServer();
        refreshUi();

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            startCamera();
        } else {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemBars();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CAMERA) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startCamera();
            } else {
                bannerText.setText(R.string.camera_permission_needed);
            }
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            if (nsd != null && nsdListener != null) nsd.unregisterService(nsdListener);
        } catch (Exception ignored) {
            // already unregistered
        }
        try {
            if (server != null) server.stop(500);
        } catch (Exception ignored) {
            // shutting down anyway
        }
        analysisExecutor.shutdown();
        modelExecutor.shutdown();
        streamExecutor.shutdown();
        inferExecutor.shutdown();
    }

    // ------------------------------------------------------------------ camera

    private void startCamera() {
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            try {
                ProcessCameraProvider provider = future.get();

                ResolutionSelector previewSel = new ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                        .build();
                Preview preview = new Preview.Builder().setResolutionSelector(previewSel).build();
                preview.setSurfaceProvider(previewView.getSurfaceProvider());

                ResolutionSelector analysisSel = new ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                        .setResolutionStrategy(new ResolutionStrategy(new Size(960, 720),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                        .build();
                ImageAnalysis analysis = new ImageAnalysis.Builder()
                        .setResolutionSelector(analysisSel)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build();
                analysis.setAnalyzer(analysisExecutor, this::analyze);

                provider.unbindAll();
                camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis);
                applyFocusMode();
            } catch (Exception e) {
                Log.e(TAG, "camera start failed", e);
                bannerText.setText(getString(R.string.camera_failed, e.getMessage()));
            }
        }, ContextCompat.getMainExecutor(this));
    }

    /**
     * Runs on analysisExecutor for EVERY camera frame (~30 fps), so it must stay quick:
     *  1. measures head movement (about 1 ms) and moves the current boxes with it,
     *  2. hands a frame to the detector whenever the detector is free (it runs on its own thread),
     *  3. when not detecting, sends a preview frame to the display now and then.
     */
    private void analyze(ImageProxy image) {
        boolean claimed = false, dispatched = false;
        try {
            boolean detect = running && modelReady;
            long now = SystemClock.uptimeMillis();
            int rot = image.getImageInfo().getRotationDegrees();
            int iw = image.getWidth(), ih = image.getHeight();

            float mx = 0, my = 0;
            long brk = 0;
            if (detect) {
                ImageProxy.PlaneProxy plane = image.getPlanes()[0];
                motion.update(plane.getBuffer(), plane.getRowStride(), iw, ih);
                // movement in the upright (displayed) picture
                double dx = motion.x(), dy = motion.y();
                if (rot == 90) { mx = (float) -dy; my = (float) dx; }
                else if (rot == 180) { mx = (float) -dx; my = (float) -dy; }
                else if (rot == 270) { mx = (float) dy; my = (float) -dx; }
                else { mx = (float) dx; my = (float) dy; }
                brk = motion.breaks();
            }

            boolean infer = detect && inferBusy.compareAndSet(false, true);
            claimed = infer;
            boolean preview = !detect && clients > 0 && server != null && server.wantsFrame()
                    && now - lastStreamMs >= IDLE_STREAM_INTERVAL_MS && !streamBusy.get();
            boolean live = detect && !syncedMode;

            // While detecting, the RealWear shows THESE frames (not the separate preview stream):
            // picture, boxes and movement tracking then come from the very same pixels, so the
            // boxes sit exactly on the defect.
            Bitmap shown = null;
            if (live) {
                shown = displayFrame(image, rot);
                final Bitmap fs = shown;
                final float fx = mx, fy = my;
                final long fb = brk;
                // faster than ~5% of the picture per frame = a real head turn: the camera image
                // is smeared and old boxes would point at the wrong place, so they are hidden
                final boolean fast = motion.speed() > 0.05;
                runOnUiThread(() -> {
                    if (!running) return;
                    syncedView.setImageBitmap(fs);
                    syncedView.setVisibility(View.VISIBLE);
                    overlay.setMotion(fx, fy, fb, fast);
                });
            }
            if (!infer && !preview) return;

            Bitmap bmp;
            if (shown != null) {
                bmp = shown.copy(Bitmap.Config.ARGB_8888, false);   // the display buffer gets reused
            } else {
                bmp = image.toBitmap();
                if (rot != 0) {
                    Matrix m = new Matrix();
                    m.postRotate(rot);
                    bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                }
            }
            final Bitmap frame = bmp;

            if (infer) {
                final float bx = mx, by = my;           // movement at the moment this frame was taken
                final long bb = brk;
                inferExecutor.execute(() -> runDetection(frame, bx, by, bb));
                dispatched = true;
            } else if (streamBusy.compareAndSet(false, true)) {
                lastStreamMs = now;
                streamExecutor.execute(() -> {
                    try {
                        sendFrame(frame, Collections.emptyList(), 0);
                    } finally {
                        streamBusy.set(false);
                    }
                });
            }
        } catch (Throwable e) {              // never let one bad frame close the app
            Log.e(TAG, "analyze failed", e);
        } finally {
            image.close();
            if (claimed && !dispatched) inferBusy.set(false);     // conversion failed: free the detector
        }
    }

    /**
     * The camera frame as an upright bitmap for the screen. Uses a small ring of reusable bitmaps
     * and a straight memory copy (no new 2.7 MB bitmap every frame) when the frame is upright and
     * tightly packed, which is the normal case; otherwise falls back to a regular conversion.
     */
    private Bitmap displayFrame(ImageProxy image, int rot) {
        ImageProxy.PlaneProxy p = image.getPlanes()[0];
        int w = image.getWidth(), h = image.getHeight();
        if (rot == 0 && p.getPixelStride() == 4 && p.getRowStride() == w * 4) {
            Bitmap b = displayPool[displayIdx];
            if (b == null || b.getWidth() != w || b.getHeight() != h) {
                b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                displayPool[displayIdx] = b;
            }
            displayIdx = (displayIdx + 1) % displayPool.length;
            java.nio.ByteBuffer buf = p.getBuffer();
            buf.rewind();
            b.copyPixelsFromBuffer(buf);       // RGBA bytes = ARGB_8888 memory layout
            return b;
        }
        Bitmap b = image.toBitmap();
        if (rot != 0) {
            Matrix m = new Matrix();
            m.postRotate(rot);
            b = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        }
        return b;
    }

    /** Runs on inferExecutor: one detection, then shows it and sends it to the display. */
    private void runDetection(Bitmap bmp, float baseX, float baseY, long baseBreaks) {
        try {
            if (!(running && modelReady)) return;
            long t0 = SystemClock.uptimeMillis();
            List<Detection> r;
            ModelInfo mi = model;
            if (centreArea && mi != null) {
                // centre-area mode: look only at the middle of the picture, at a smaller input size
                // in the same proportion, so defects appear the same size to the model as before
                int w = bmp.getWidth(), h = bmp.getHeight();
                int cw = Math.round(w * CENTRE_FRACTION), ch = Math.round(h * CENTRE_FRACTION);
                int ox = (w - cw) / 2, oy = (h - ch) / 2;
                // multiple of 64 (640 -> 384): sizes like 416 crash ncnn on the RealWear
                int target = Math.max(192, Math.round(mi.imgsz * CENTRE_FRACTION / 64f) * 64);
                Bitmap crop = Bitmap.createBitmap(bmp, ox, oy, cw, ch);
                r = NcnnDetector.detect(crop, conf, iou, target);
                if (r != null) {
                    List<Detection> moved = new java.util.ArrayList<>(r.size());
                    for (Detection d : r) {
                        moved.add(d.moved(ox, oy));
                    }
                    r = moved;
                }
            } else {
                r = NcnnDetector.detect(bmp, conf, iou);
            }
            // sub-categories: each box of a class with a classifier is cropped and classified
            if (r != null && !r.isEmpty() && mi != null && !mi.subs.isEmpty()) {
                r = classifyAll(bmp, r, mi);
            }
            long ms = SystemClock.uptimeMillis() - t0;
            List<Detection> dets = Collections.emptyList();
            if (r == null) {
                String err = NcnnDetector.lastError();
                if (err.startsWith("IMPLAUSIBLE") && engine.startsWith("GPU")) {
                    fallBack();                       // garbage from the GPU: GPU safe mode, then CPU
                    return;
                }
                if (!err.equals(lastError)) {
                    lastError = err;
                    sendStatus();
                }
            } else {
                dets = r;
                if (!lastError.isEmpty()) {
                    lastError = "";
                    sendStatus();
                }
            }
            long t = SystemClock.uptimeMillis();
            if (lastFrameMs > 0) {
                float inst = 1000f / Math.max(1, t - lastFrameMs);
                fps = fps == 0 ? inst : fps * 0.8f + inst * 0.2f;
            }
            lastFrameMs = t;
            inferMs = ms;

            final List<Detection> found = dets;
            final int w = bmp.getWidth(), h = bmp.getHeight();
            final boolean synced = syncedMode;
            // What the RealWear shows: this result, plus boxes from the previous result that were
            // missed once (moved along with the head movement since then). A defect near the
            // confidence threshold then stays on screen instead of blinking on and off.
            final List<Detection> show = synced ? found : withHeld(found, w, h, baseX, baseY, baseBreaks);
            runOnUiThread(() -> {
                if (!running) return;
                if (synced) {
                    // synced: show the very frame the boxes belong to
                    syncedView.setImageBitmap(bmp);
                    syncedView.setVisibility(View.VISIBLE);
                }
                // live mode: analyze() keeps the screen updated with every camera frame; the boxes
                // follow the head movement measured on those same frames until the next result
                // no time limit: boxes stay until the next result replaces them
                overlay.setDetections(show, w, h, model, baseX, baseY, baseBreaks, !synced, Long.MAX_VALUE);
                showBanner(show);
                refreshStatusLine();
            });

            // the display gets this exact frame with its boxes (always aligned there)
            if (clients > 0 && server != null && server.wantsFrame() && streamBusy.compareAndSet(false, true)) {
                final long fms = ms;
                streamExecutor.execute(() -> {
                    try {
                        sendFrame(bmp, found, fms);   // the display gets only what was really found
                    } finally {
                        streamBusy.set(false);
                    }
                });
            }
        } catch (Throwable e) {              // report instead of closing the app
            Log.e(TAG, "detection failed", e);
            lastError = "detection error: " + e;
            sendStatus();
        } finally {
            inferBusy.set(false);
        }
    }

    // ---- one-miss hold: boxes of the previous result, in that result's picture position
    private static final int HOLD_MISSES = 1;
    private final List<Detection> heldDets = new java.util.ArrayList<>();
    private final List<Integer> heldMisses = new java.util.ArrayList<>();
    private float heldBaseX, heldBaseY;
    private long heldBreaks = -1;

    private static float iouOf(Detection a, Detection b) {
        float ix = Math.max(0, Math.min(a.x2, b.x2) - Math.max(a.x1, b.x1));
        float iy = Math.max(0, Math.min(a.y2, b.y2) - Math.max(a.y1, b.y1));
        float inter = ix * iy;
        float u = (a.x2 - a.x1) * (a.y2 - a.y1) + (b.x2 - b.x1) * (b.y2 - b.y1) - inter;
        return u <= 0 ? 0 : inter / u;
    }

    /** Adds the previous result's boxes that this result missed (once), shifted by the head movement. */
    private synchronized List<Detection> withHeld(List<Detection> found, int w, int h, float baseX,
                                                  float baseY, long baseBreaks) {
        List<Detection> show = new java.util.ArrayList<>(found);
        List<Detection> nextDets = new java.util.ArrayList<>(found);
        List<Integer> nextMisses = new java.util.ArrayList<>();
        for (int i = 0; i < found.size(); i++) nextMisses.add(0);
        // only when movement was tracked without a break between the two results
        if (baseBreaks == heldBreaks) {
            float dx = baseX - heldBaseX, dy = baseY - heldBaseY;
            for (int i = 0; i < heldDets.size(); i++) {
                int misses = heldMisses.get(i);
                if (misses >= HOLD_MISSES) continue;
                Detection p = heldDets.get(i);
                Detection s = p.moved(dx, dy);
                if (s.x2 <= 0 || s.y2 <= 0 || s.x1 >= w || s.y1 >= h) continue;   // moved out of view
                boolean seen = false;
                for (Detection f : found) {
                    if (f.label == s.label && iouOf(f, s) > 0.2f) {
                        seen = true;
                        break;
                    }
                }
                if (!seen) {
                    show.add(s);
                    nextDets.add(s);
                    nextMisses.add(misses + 1);
                }
            }
        }
        heldDets.clear();
        heldDets.addAll(nextDets);
        heldMisses.clear();
        heldMisses.addAll(nextMisses);
        heldBaseX = baseX;
        heldBaseY = baseY;
        heldBreaks = baseBreaks;
        return show;
    }

    private void sendFrame(Bitmap bmp, List<Detection> dets, long ms) {
        try {
            Bitmap small = bmp;
            float s = 1f;
            if (bmp.getWidth() > STREAM_MAX_WIDTH) {
                s = STREAM_MAX_WIDTH / (float) bmp.getWidth();
                small = Bitmap.createScaledBitmap(bmp, STREAM_MAX_WIDTH,
                        Math.round(bmp.getHeight() * s), true);
            }
            ByteArrayOutputStream jpg = new ByteArrayOutputStream();
            small.compress(Bitmap.CompressFormat.JPEG, 70, jpg);

            JSONArray boxes = new JSONArray();
            for (Detection d : dets) boxes.put(d.scaled(s, s).toJson());
            JSONObject h = new JSONObject();
            h.put("w", small.getWidth());
            h.put("h", small.getHeight());
            h.put("ms", ms);
            h.put("fps", Math.round(fps * 10) / 10.0);
            h.put("detecting", running && modelReady);
            h.put("boxes", boxes);
            server.sendFrame(Protocol.pack(Protocol.BIN_FRAME, h, jpg.toByteArray()));
        } catch (Exception e) {
            Log.w(TAG, "sendFrame failed", e);
        }
    }

    // ------------------------------------------------------------------ focus

    /**
     * Auto: continuous autofocus tuned for stills (reacts faster than the video mode).
     * Fixed: the lens is set once to a distance and never hunts - best when boards are
     * always inspected at roughly the same distance.
     */
    @OptIn(markerClass = ExperimentalCamera2Interop.class)
    private void applyFocusMode() {
        if (camera == null) return;
        Prefs p = new Prefs(this);
        try {
            CaptureRequestOptions.Builder b = new CaptureRequestOptions.Builder();
            Float minFocus = Camera2CameraInfo.from(camera.getCameraInfo())
                    .getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
            boolean canFocus = minFocus != null && minFocus > 0f;
            if (p.fixedFocus() && canFocus) {
                // focus distance is in dioptres (1 / metres); keep it within what the lens can do
                float d = Math.min(minFocus, 100f / Math.max(5, p.focusCm()));
                b.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF);
                b.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, d);
            } else if (canFocus) {
                b.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE,
                        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            }
            Camera2CameraControl.from(camera.getCameraControl()).setCaptureRequestOptions(b.build());
            Log.i(TAG, "focus: " + (p.fixedFocus() ? "fixed " + p.focusCm() + " cm" : "auto")
                    + " (min focus " + minFocus + " dioptres)");
        } catch (Exception e) {
            Log.w(TAG, "could not set focus mode", e);
        }
    }

    /** Focus on the centre now (auto mode). In fixed mode the lens is already set, so nothing to do. */
    private void focusNow() {
        if (camera == null) return;
        if (new Prefs(this).fixedFocus()) {
            applyFocusMode();
            return;
        }
        try {
            MeteringPoint centre = new SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(0.5f, 0.5f);
            FocusMeteringAction action = new FocusMeteringAction.Builder(centre,
                    FocusMeteringAction.FLAG_AF | FocusMeteringAction.FLAG_AE)
                    .setAutoCancelDuration(4, TimeUnit.SECONDS)   // then back to continuous AF
                    .build();
            camera.getCameraControl().startFocusAndMetering(action);
        } catch (Exception e) {
            Log.w(TAG, "focus failed", e);
        }
    }

    // ------------------------------------------------------------------ model

    /** Loads the stored model of the active board (or shows "no model" if it has none). */
    private void loadStoredModel() {
        modelExecutor.execute(() -> {
            String b = board;
            ModelInfo m = store.load(b);
            if (m == null) {
                NcnnDetector.release();
                NcnnDetector.releaseClassifiers();
                subsLoadedFor = null;
                model = null;
                modelReady = false;
                engine = "";
                lastError = "";
                runOnUiThread(this::refreshUi);
                sendStatus();
                return;
            }
            String r;
            if (!m.tuned || m.tuneVersion < ModelInfo.TUNE_VERSION) {
                r = tuneAndLoad(m, store.param(b).getPath(), store.bin(b).getPath());
                store.saveInfo(b, m);
            } else {
                r = NcnnDetector.load(store.param(b).getPath(), store.bin(b).getPath(),
                        m.imgsz, m.classes.size(), m.useGpu, m.gpuSafe);
            }
            applyLoadResult(m, r);
        });
    }

    /**
     * Tries the engines this model may use (GPU, GPU-SAFE, CPU), times each on a test picture,
     * rejects any that gives broken output, and loads the fastest. Runs once per model (a few
     * seconds); the choice and the timings are stored with the model and shown on the display.
     */
    private String tuneAndLoad(ModelInfo m, String param, String bin) {
        tuning = true;
        engine = "TESTING";
        modelReady = false;
        runOnUiThread(this::refreshUi);
        sendStatus();

        Bitmap test = testFrame();
        boolean[][] options = m.useGpu
                ? new boolean[][]{{true, false}, {true, true}, {false, false}, {false, true}}
                : new boolean[][]{{false, false}, {false, true}};
        // GPU, GPU-SAFE, CPU, CPU-SAFE (CPU with 32-bit numbers only: tried only if CPU fails)
        StringBuilder report = new StringBuilder();
        java.util.Set<String> tried = new java.util.HashSet<>();
        String bestEngine = null;
        boolean bestGpu = false, bestSafe = false;
        long bestMs = Long.MAX_VALUE;
        boolean gpuWorked = false, cpuWorked = false;

        for (boolean[] o : options) {
            if (o[0] && o[1] && gpuWorked) continue;      // plain GPU works: safe mode would only be slower
            if (!o[0] && o[1] && cpuWorked) continue;     // plain CPU works: same for the CPU
            String r = NcnnDetector.load(param, bin, m.imgsz, m.classes.size(), o[0], o[1]);
            if (!r.startsWith("OK")) {
                if (!o[0] && !o[1]) {                      // even the CPU cannot load it: give up
                    tuning = false;
                    return r;
                }
                continue;
            }
            String actual = r.substring(3);              // a device without a usable GPU reports CPU
            if (!tried.add(actual)) continue;
            if (report.length() > 0) report.append(" · ");
            if (NcnnDetector.detect(test, conf, iou) == null) {   // warm-up run + validity check
                String why = NcnnDetector.lastError();
                report.append(actual).append(" broken");
                if (!why.isEmpty()) report.append(" [").append(why).append(']');
                Log.w(TAG, "speed test: " + actual + " broken: " + why);
                continue;
            }
            long ms = Long.MAX_VALUE;
            int runs = 3;
            for (int i = 0; i < runs; i++) {
                long t0 = SystemClock.uptimeMillis();
                NcnnDetector.detect(test, conf, iou);
                long t = SystemClock.uptimeMillis() - t0;
                ms = Math.min(ms, t);
                if (t > 800) break;                       // slow engine: one timing is enough
            }
            report.append(actual).append(' ').append(ms).append(" ms");
            if (actual.startsWith("GPU")) gpuWorked = true;
            else cpuWorked = true;
            if (ms < bestMs) {
                bestMs = ms;
                bestEngine = actual;
                bestGpu = o[0] && actual.startsWith("GPU");
                bestSafe = actual.endsWith("-SAFE");
            }
        }
        tuning = false;
        if (bestEngine == null) {
            m.bench = report.toString();
            return "ERR no engine gave valid results (" + m.bench + ")";
        }
        m.useGpu = bestGpu;
        m.gpuSafe = bestSafe;
        m.tuned = true;
        m.tuneVersion = ModelInfo.TUNE_VERSION;
        m.bench = report.toString();
        Log.i(TAG, "speed test: " + m.bench + " -> using " + bestEngine);
        return NcnnDetector.load(param, bin, m.imgsz, m.classes.size(), m.useGpu, m.gpuSafe);
    }

    /** A camera-sized test picture with texture (deterministic noise) for the speed test. */
    private static Bitmap testFrame() {
        int w = 960, h = 720;
        int[] px = new int[w * h];
        java.util.Random rnd = new java.util.Random(1);
        for (int i = 0; i < px.length; i++) {
            int g = 60 + rnd.nextInt(120);
            px[i] = 0xFF000000 | (g << 16) | (g << 8) | g;
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
    }

    /** Switches to another board's model. Detection stops; start it again afterwards. */
    private void selectBoard(String b) {
        if (!Boards.isValid(b)) return;
        if (b.equals(board) && modelReady) {
            sendStatus();
            return;
        }
        running = false;
        modelReady = false;
        board = b;
        new Prefs(this).setBoard(b);
        runOnUiThread(() -> {
            overlay.setDetections(null, 1, 1, null);
            refreshUi();
        });
        loadStoredModel();
    }

    /**
     * The GPU produced garbage (seen on some chips with ncnn Vulkan): reload the same model on
     * the CPU, remember that for this board's model, and keep detecting.
     */
    private void fallBack() {
        if (fallingBack) return;
        fallingBack = true;
        final boolean wasRunning = running;
        running = false;
        modelReady = false;
        runOnUiThread(() -> {
            overlay.setDetections(null, 1, 1, null);
            syncedView.setVisibility(View.GONE);
        });
        modelExecutor.execute(() -> {
            String b = board;
            ModelInfo m = store.load(b);
            if (m != null) {
                if (m.useGpu && !m.gpuSafe) {
                    m.gpuSafe = true;             // 1st step: GPU with 32-bit numbers (keeps GPU speed)
                } else {
                    m.useGpu = false;             // 2nd step: CPU
                    m.gpuSafe = false;
                }
                store.saveInfo(b, m);
                String r = NcnnDetector.load(store.param(b).getPath(), store.bin(b).getPath(),
                        m.imgsz, m.classes.size(), m.useGpu, m.gpuSafe);
                applyLoadResult(m, r);
                Log.w(TAG, "GPU output was invalid - " + b + " now runs on " + r);
            }
            if (wasRunning && modelReady) running = true;
            fallingBack = false;
            sendStatus();
            runOnUiThread(this::refreshUi);
        });
    }

    private void applyLoadResult(ModelInfo m, String r) {
        if (r.startsWith("OK")) {
            String subErr = loadSubs(m);
            model = m;
            engine = r.substring(3);
            modelReady = true;
            lastError = subErr;
        } else {
            modelReady = false;
            lastError = r.length() > 4 ? r.substring(4) : r;
        }
        runOnUiThread(this::refreshUi);
        sendStatus();
    }

    /** board/id of the model whose classifiers are loaded (they are kept across GPU/CPU reloads). */
    private String subsLoadedFor = null;

    /**
     * Loads the sub-category classifiers stored with this model (if any). Returns "" or an error
     * text; a classifier that fails to load only means its boxes show no sub-category.
     */
    private String loadSubs(ModelInfo m) {
        String key = m.board + "/" + m.id + "/" + m.subs.size();
        if (key.equals(subsLoadedFor)) return "";
        NcnnDetector.releaseClassifiers();
        List<String> failed = new java.util.ArrayList<>();
        for (ModelInfo.Sub sub : m.subs) {
            String r = NcnnDetector.loadClassifier(sub.targetId, store.subParam(m.board, sub).getPath(),
                    store.subBin(m.board, sub).getPath(), sub.size);
            if (!r.startsWith("OK")) {
                failed.add(sub.target + ": " + (r.length() > 4 ? r.substring(4) : r));
                Log.w(TAG, "classifier for " + sub.target + " not loaded: " + r);
            }
        }
        subsLoadedFor = key;
        return failed.isEmpty() ? "" : "sub-category classifier not loaded (" + String.join("; ", failed) + ")";
    }

    /** Adds the sub-category (e.g. "resistor") to every box whose class has a classifier. */
    private static List<Detection> classifyAll(Bitmap bmp, List<Detection> dets, ModelInfo m) {
        List<Detection> out = new java.util.ArrayList<>(dets.size());
        for (Detection d : dets) {
            ModelInfo.Sub sub = m.subFor(d.label);
            float[] p = sub == null ? null : NcnnDetector.classify(bmp, d, m.cropPad);
            if (p == null || p.length == 0) {
                out.add(d);
                continue;
            }
            int best = 0;
            for (int i = 1; i < p.length; i++) if (p[i] > p[best]) best = i;
            String name = best < sub.classes.size() ? sub.classes.get(best) : "type " + (best + 1);
            out.add(d.withSub(p[best] >= m.unknownThresh ? name : Detection.UNKNOWN, p[best]));
        }
        return out;
    }

    @Override
    public void onModelReceived(WebSocket from, Protocol.Binary msg) {
        modelExecutor.execute(() -> {
            JSONObject res = Protocol.obj("model_result");
            boolean wasRunning = running;
            try {
                ModelInfo info = ModelInfo.fromJson(msg.header);
                int pl = msg.header.getInt("param_len");
                int bl = msg.header.getInt("bin_len");
                // file sizes: detection .param, .bin, then each classifier's .param, .bin
                org.json.JSONArray sl = msg.header.optJSONArray("subs_len");
                int n = 2 + 2 * info.subs.size();
                if (info.subs.size() > 0 && (sl == null || sl.length() != info.subs.size())) {
                    throw new IllegalArgumentException("classifier data is incomplete");
                }
                int[] lens = new int[n], offs = new int[n];
                lens[0] = pl;
                lens[1] = bl;
                for (int i = 0; i < info.subs.size(); i++) {
                    lens[2 + 2 * i] = sl.getJSONArray(i).getInt(0);
                    lens[3 + 2 * i] = sl.getJSONArray(i).getInt(1);
                }
                long total = 0;
                for (int i = 0; i < n; i++) {
                    if (lens[i] <= 0) throw new IllegalArgumentException("model data is incomplete");
                    offs[i] = msg.payloadOffset + (int) total;
                    total += lens[i];
                }
                if (total != msg.payloadLength) {
                    throw new IllegalArgumentException("model data is incomplete");
                }
                if (!Boards.isValid(info.board)) throw new IllegalArgumentException("unknown board " + info.board);
                if (!info.board.equals(board)) wasRunning = false;   // another board: start again by hand
                // A model sent for a board makes that board the active one
                board = info.board;
                new Prefs(this).setBoard(board);
                running = false;
                modelReady = false;
                runOnUiThread(() -> {
            overlay.setDetections(null, 1, 1, null);
            syncedView.setVisibility(View.GONE);
        });

                store.writeIncoming(info, msg.data, offs, lens);
                info.tuned = false;
                String r = tuneAndLoad(info, store.incomingParam().getPath(),
                        store.incomingBin().getPath());
                if (r.startsWith("OK")) {
                    store.commitIncoming(info.board);
                    store.saveInfo(info.board, info);     // remember the speed test result
                    applyLoadResult(info, r);
                    res.put("ok", true);
                    res.put("message", Boards.label(info.board) + " model \"" + info.name
                            + "\" loaded on the RealWear.\nSpeed test: " + info.bench
                            + "\nUsing the fastest: " + engine);
                } else {
                    store.discardIncoming();
                    res.put("ok", false);
                    res.put("message", "RealWear could not load the model: " + r.substring(4)
                            + "\n(app build " + APP_BUILD + ")");
                    loadStoredModel();      // go back to the previous model
                }
            } catch (Exception e) {
                Log.e(TAG, "model receive failed", e);
                store.discardIncoming();
                try {
                    res.put("ok", false);
                    res.put("message", "RealWear could not save the model: " + e.getMessage());
                } catch (Exception ignored) {
                    // JSON put with a String never fails
                }
                loadStoredModel();
            }
            if (wasRunning && modelReady) running = true;
            try {
                from.send(res.toString());
            } catch (Exception ignored) {
                // display went away
            }
            sendStatus();
            runOnUiThread(this::refreshUi);
        });
    }

    // ------------------------------------------------------------------ display link

    private void startServer() {
        try {
            server = new RealWearServer(Protocol.PORT, this);
            server.start();
        } catch (Exception e) {
            Log.e(TAG, "server start failed", e);
            lastError = "Could not start the link to the display: " + e.getMessage();
        }
        try {
            nsd = (NsdManager) getSystemService(NSD_SERVICE);
            NsdServiceInfo si = new NsdServiceInfo();
            si.setServiceName("E Board " + Build.MODEL);
            si.setServiceType(Protocol.NSD_TYPE);
            si.setPort(Protocol.PORT);
            nsdListener = new NsdManager.RegistrationListener() {
                @Override public void onServiceRegistered(NsdServiceInfo s) { Log.i(TAG, "NSD registered " + s.getServiceName()); }
                @Override public void onRegistrationFailed(NsdServiceInfo s, int err) { Log.w(TAG, "NSD failed " + err); }
                @Override public void onServiceUnregistered(NsdServiceInfo s) { }
                @Override public void onUnregistrationFailed(NsdServiceInfo s, int err) { }
            };
            nsd.registerService(si, NsdManager.PROTOCOL_DNS_SD, nsdListener);
        } catch (Exception e) {
            Log.w(TAG, "NSD registration failed", e);
        }
    }

    @Override
    public void onClientsChanged(int count) {
        clients = count;
        sendStatus();
        runOnUiThread(this::refreshStatusLine);
    }

    @Override
    public void onCommand(WebSocket from, JSONObject msg) {
        String type = msg.optString("type");
        switch (type) {
            case "start":
                runOnUiThread(() -> setRunning(true));
                break;
            case "stop":
                runOnUiThread(() -> setRunning(false));
                break;
            case "focus":
                runOnUiThread(this::focusNow);
                break;
            case "camera":
                Prefs cp = new Prefs(this);
                cp.setFixedFocus(msg.optBoolean("fixed_focus", cp.fixedFocus()));
                cp.setFocusCm(msg.optInt("focus_cm", cp.focusCm()));
                cp.setSyncedView(msg.optBoolean("synced_view", cp.syncedView()));
                syncedMode = cp.syncedView();
                cp.setCentreArea(msg.optBoolean("centre_area", cp.centreArea()));
                centreArea = cp.centreArea();
                runOnUiThread(() -> overlay.setArea(centreArea ? CENTRE_FRACTION : 0f));
                runOnUiThread(this::applyFocusMode);
                break;
            case "select_board":
                selectBoard(msg.optString("board"));
                break;
            case "settings":
                conf = (float) msg.optDouble("conf", conf);
                iou = (float) msg.optDouble("iou", iou);
                Prefs p = new Prefs(this);
                p.setConf(conf);
                p.setIou(iou);
                sendStatus();
                break;
            case "hello":
            default:
                sendStatus();
                break;
        }
    }

    private void sendStatus() {
        if (server == null) return;
        try {
            JSONObject s = Protocol.obj("status");
            s.put("running", running);
            s.put("model_ready", modelReady);
            ModelInfo m = model;
            s.put("model", m != null && modelReady ? m.toJson() : JSONObject.NULL);
            s.put("engine", engine);
            s.put("error", lastError);
            s.put("device", Build.MANUFACTURER + " " + Build.MODEL);
            s.put("conf", conf);
            s.put("iou", iou);
            s.put("board", board);
            // which model each board has stored here, so the display only sends what is missing or outdated
            JSONObject boards = new JSONObject();
            for (String b : Boards.KEYS) {
                ModelInfo bm = store.load(b);
                if (bm != null) {
                    JSONObject o = new JSONObject();
                    o.put("name", bm.name);
                    o.put("id", bm.id);
                    boards.put(b, o);
                }
            }
            s.put("boards", boards);
            server.sendText(s.toString());
        } catch (Exception e) {
            Log.w(TAG, "status failed", e);
        }
    }

    // ------------------------------------------------------------------ UI

    private void setRunning(boolean on) {
        if (on && !modelReady) {
            bannerText.setText(getString(R.string.no_model_yet, Boards.label(board)));
            bannerText.setBackgroundColor(0xCC5D4037);
            sendStatus();
            return;
        }
        if (on && !running) {
            motion.reset();
            synchronized (this) {           // same lock as withHeld()
                heldDets.clear();
                heldMisses.clear();
                heldBreaks = -1;
            }
        }
        running = on;
        fps = 0;
        lastFrameMs = 0;
        if (!on) {
            overlay.setDetections(null, 1, 1, null);
            syncedView.setVisibility(View.GONE);
        }
        refreshUi();
        sendStatus();
    }

    private void refreshUi() {
        if (tuning) {
            bannerText.setText(R.string.tuning_speed);
            bannerText.setBackgroundColor(0xCC37474F);
        } else if (!modelReady) {
            bannerText.setText(lastError.isEmpty() ? getString(R.string.no_model_yet, Boards.label(board))
                    : getString(R.string.model_error, lastError));
            bannerText.setBackgroundColor(0xCC5D4037);
        } else if (!running) {
            bannerText.setText(R.string.detection_stopped);
            bannerText.setBackgroundColor(0xCC37474F);
        } else {
            showBanner(Collections.emptyList());
        }
        refreshStatusLine();
    }

    private void showBanner(List<Detection> dets) {
        if (dets.isEmpty()) {
            bannerText.setText(lastError.isEmpty() ? getString(R.string.scanning)
                    : getString(R.string.model_error, lastError));
            bannerText.setBackgroundColor(0xCC1B5E20);
            return;
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        ModelInfo m = model;
        for (Detection d : dets) {
            String n = d.name(m);
            Integer c = counts.get(n);
            counts.put(n, c == null ? 1 : c + 1);
        }
        StringBuilder sb = new StringBuilder(getString(R.string.defect_prefix));
        boolean first = true;
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            if (!first) sb.append(", ");
            sb.append(e.getKey()).append(" ×").append(e.getValue());
            first = false;
        }
        bannerText.setText(sb.toString());
        bannerText.setBackgroundColor(Color.argb(220, 198, 40, 40));
    }

    private void refreshStatusLine() {
        long now = SystemClock.uptimeMillis();
        if (cachedIp == null || now - ipCheckedMs > 5000) {
            cachedIp = localIp();
            ipCheckedMs = now;
        }
        String display = clients > 0 ? getString(R.string.display_connected)
                : getString(R.string.display_waiting, cachedIp, Protocol.PORT);
        ModelInfo m = model;
        String modelPart = Boards.label(board) + "  ·  " + (modelReady && m != null
                ? getString(R.string.status_model, m.name, m.classes.size(), engine)
                : getString(R.string.status_no_model));
        String fpsPart = running ? String.format(Locale.US, "  ·  %.1f fps  ·  %d ms", fps, inferMs) : "";
        statusText.setText(display + "\n" + modelPart + fpsPart);
    }

    private void confirmChangeMode() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.change_mode)
                .setMessage(R.string.change_mode_msg)
                .setPositiveButton(R.string.yes_change, (d, w) -> {
                    new Prefs(this).setRole("");
                    startActivity(new Intent(this, LauncherActivity.class));
                    finish();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void hideSystemBars() {
        WindowInsetsControllerCompat ctl =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        ctl.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        ctl.hide(WindowInsetsCompat.Type.systemBars());
    }

    /** The RealWear's Wi-Fi IPv4 address, shown so the display can connect by typing it. */
    static String localIp() {
        try {
            String fallback = null;
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address) {
                        if (ni.getName().startsWith("wlan")) return a.getHostAddress();
                        if (fallback == null) fallback = a.getHostAddress();
                    }
                }
            }
            return fallback != null ? fallback : "no Wi-Fi";
        } catch (Exception e) {
            return "no Wi-Fi";
        }
    }
}
