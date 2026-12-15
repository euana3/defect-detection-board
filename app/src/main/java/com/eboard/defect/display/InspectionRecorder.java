package com.eboard.defect.display;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.eboard.defect.common.Boards;
import com.eboard.defect.common.BoxPainter;
import com.eboard.defect.common.Detection;
import com.eboard.defect.common.ModelInfo;
import com.eboard.defect.common.Prefs;

import org.json.JSONArray;

import java.io.File;
import java.io.FileOutputStream;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Saves defects into the history while the RealWear is detecting.
 *
 * - An inspection starts when the RealWear reports it is running (Start from the display,
 *   or "Start detection" said on the RealWear) and ends when it stops.
 * - A frame with defects is saved as an image with boxes drawn on it, but the same defect
 *   class is saved at most once every N seconds (Settings), so one defect in view
 *   does not produce hundreds of identical images.
 * - "Capture" saves the current frame straight away.
 *
 * All methods are called on the main thread; image writing happens in the background.
 */
public final class InspectionRecorder {
    private static final String TAG = "InspectionRecorder";

    private final Context app;
    private final Runnable onChanged;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Map<Integer, Long> lastSavedByClass = new HashMap<>();
    private final BoxPainter painter = new BoxPainter(3f, 22f);

    private long inspectionId = -1;
    private int savedCount = 0;
    private final Map<String, Integer> totals = new LinkedHashMap<>();

    InspectionRecorder(Context app, Runnable onChanged) {
        this.app = app;
        this.onChanged = onChanged;
    }

    public boolean isActive() { return inspectionId >= 0; }
    public long inspectionId() { return inspectionId; }
    public int savedCount() { return savedCount; }
    public Map<String, Integer> totals() { return totals; }

    void onRealWearRunning(RealWearStatus s) {
        if (inspectionId >= 0) return;
        // stored as e.g. "Board A · pcb_defects_v3" so the history shows which board was inspected
        String model = Boards.label(s.board) + (s.model != null ? " · " + s.model.name : "");
        inspectionId = InspectionDb.get(app).startInspection(model, s.device);
        savedCount = 0;
        totals.clear();
        lastSavedByClass.clear();
        onChanged.run();
    }

    void onRealWearStopped() {
        if (inspectionId < 0) return;
        final long id = inspectionId;
        inspectionId = -1;
        io.execute(() -> InspectionDb.get(app).endInspection(id));
        onChanged.run();
    }

    void onFrame(Bitmap frame, List<Detection> dets, ModelInfo model) {
        if (inspectionId < 0 || dets.isEmpty()) return;
        long now = System.currentTimeMillis();
        long interval = new Prefs(app).saveIntervalSec() * 1000L;
        boolean save = false;
        for (Detection d : dets) {
            Long last = lastSavedByClass.get(d.label);
            if (last == null || now - last >= interval) {
                save = true;
                break;
            }
        }
        if (!save) return;
        for (Detection d : dets) lastSavedByClass.put(d.label, now);
        saveSnapshot(frame, dets, model, false);
    }

    /** Saves the current frame now. Returns false when no inspection is running. */
    public boolean capture(Bitmap frame, List<Detection> dets, ModelInfo model) {
        if (inspectionId < 0 || frame == null) return false;
        saveSnapshot(frame, dets, model, true);
        return true;
    }

    private void saveSnapshot(Bitmap frame, List<Detection> dets, ModelInfo model, boolean manual) {
        final long id = inspectionId;

        // Count boxes per class name, e.g. {"PCB Damage": 2}
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Detection d : dets) {
            String n = d.name(model);     // includes the sub-category, e.g. "PCB Damage · resistor"
            Integer c = counts.get(n);
            counts.put(n, c == null ? 1 : c + 1);
        }
        StringBuilder summary = new StringBuilder();
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            if (summary.length() > 0) summary.append('|');
            summary.append(e.getKey()).append(':').append(e.getValue());
            Integer t = totals.get(e.getKey());
            totals.put(e.getKey(), t == null ? e.getValue() : t + e.getValue());
        }
        JSONArray boxes = new JSONArray();
        for (Detection d : dets) boxes.put(d.toJson());
        savedCount++;
        onChanged.run();

        final String summaryStr = summary.toString();
        final String boxesStr = boxes.toString();
        io.execute(() -> {
            try {
                File dir = InspectionDb.get(app).imageDir(id);
                if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("cannot create " + dir);
                String stem = System.currentTimeMillis() + (manual ? "_manual" : "");

                // 1) the original picture, untouched - for saving / re-labelling / training
                File raw = new File(dir, stem + "_original.jpg");
                try (FileOutputStream fo = new FileOutputStream(raw)) {
                    frame.compress(Bitmap.CompressFormat.JPEG, 95, fo);
                }
                // 2) the same picture with the boxes and labels drawn on
                Bitmap out = frame.copy(Bitmap.Config.ARGB_8888, true);
                painter.draw(new Canvas(out), dets, model, 1f, 0f, 0f);
                File f = new File(dir, stem + ".jpg");
                try (FileOutputStream fo = new FileOutputStream(f)) {
                    out.compress(Bitmap.CompressFormat.JPEG, 90, fo);
                }
                out.recycle();
                InspectionDb.get(app).addFinding(id, f.getPath(), raw.getPath(), summaryStr, boxesStr, manual);
            } catch (Exception e) {
                Log.e(TAG, "could not save snapshot", e);
                main.post(() -> {
                    savedCount = Math.max(0, savedCount - 1);
                    onChanged.run();
                });
            }
        });
    }
}
