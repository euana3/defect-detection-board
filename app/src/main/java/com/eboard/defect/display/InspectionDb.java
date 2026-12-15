package com.eboard.defect.display;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.eboard.defect.common.Files2;

/**
 * Inspection history on the display (SQLite).
 *   inspection : one Start -> Stop session
 *   finding    : one saved snapshot (image + the boxes on it)
 * Images live in files/inspections/<inspection id>/.
 */
public final class InspectionDb extends SQLiteOpenHelper {
    private static InspectionDb instance;
    private final Context app;

    public static synchronized InspectionDb get(Context ctx) {
        if (instance == null) instance = new InspectionDb(ctx.getApplicationContext());
        return instance;
    }

    private InspectionDb(Context ctx) {
        super(ctx, "inspections.db", null, 2);
        app = ctx;
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE inspection (id INTEGER PRIMARY KEY AUTOINCREMENT, "
                + "started_at INTEGER NOT NULL, ended_at INTEGER, model TEXT, device TEXT)");
        db.execSQL("CREATE TABLE finding (id INTEGER PRIMARY KEY AUTOINCREMENT, "
                + "inspection_id INTEGER NOT NULL, created_at INTEGER NOT NULL, image TEXT NOT NULL, "
                + "summary TEXT, boxes TEXT, manual INTEGER DEFAULT 0, raw_image TEXT)");
        db.execSQL("CREATE INDEX idx_finding_insp ON finding(inspection_id)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldV, int newV) {
        // v2: every finding also keeps the original picture without boxes / labels
        if (oldV < 2) db.execSQL("ALTER TABLE finding ADD COLUMN raw_image TEXT");
    }

    // ------------------------------------------------------------------ data classes

    public static final class Inspection {
        public long id, startedAt, endedAt;
        public String model, device;
        public int images;
        public Map<String, Integer> totals = new LinkedHashMap<>();
    }

    public static final class Finding {
        public long id, inspectionId, createdAt;
        public String image, summary, boxes;
        /** The same picture without boxes or labels; null for images saved by older versions. */
        public String raw;
        public boolean manual;
    }

    public File imageDir(long inspectionId) {
        return new File(app.getFilesDir(), "inspections/" + inspectionId);
    }

    // ------------------------------------------------------------------ writes

    public long startInspection(String model, String device) {
        ContentValues v = new ContentValues();
        v.put("started_at", System.currentTimeMillis());
        v.put("model", model);
        v.put("device", device);
        return getWritableDatabase().insert("inspection", null, v);
    }

    public void endInspection(long id) {
        ContentValues v = new ContentValues();
        v.put("ended_at", System.currentTimeMillis());
        getWritableDatabase().update("inspection", v, "id=?", new String[]{String.valueOf(id)});
    }

    public long addFinding(long inspectionId, String imagePath, String rawPath, String summary,
                           String boxesJson, boolean manual) {
        ContentValues v = new ContentValues();
        v.put("inspection_id", inspectionId);
        v.put("created_at", System.currentTimeMillis());
        v.put("image", imagePath);
        v.put("raw_image", rawPath);
        v.put("summary", summary);
        v.put("boxes", boxesJson);
        v.put("manual", manual ? 1 : 0);
        return getWritableDatabase().insert("finding", null, v);
    }

    public void deleteInspection(long id) {
        String[] a = {String.valueOf(id)};
        getWritableDatabase().delete("finding", "inspection_id=?", a);
        getWritableDatabase().delete("inspection", "id=?", a);
        Files2.deleteRecursive(imageDir(id));
    }

    public void deleteFinding(Finding f) {
        getWritableDatabase().delete("finding", "id=?", new String[]{String.valueOf(f.id)});
        //noinspection ResultOfMethodCallIgnored
        new File(f.image).delete();
        if (f.raw != null) {
            //noinspection ResultOfMethodCallIgnored
            new File(f.raw).delete();
        }
    }

    // ------------------------------------------------------------------ reads

    public List<Inspection> listInspections() {
        List<Inspection> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, started_at, ended_at, model, device FROM inspection ORDER BY started_at DESC",
                null)) {
            while (c.moveToNext()) out.add(readInspection(c));
        }
        for (Inspection i : out) fillTotals(i);
        return out;
    }

    public Inspection getInspection(long id) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, started_at, ended_at, model, device FROM inspection WHERE id=?",
                new String[]{String.valueOf(id)})) {
            if (!c.moveToFirst()) return null;
            Inspection i = readInspection(c);
            fillTotals(i);
            return i;
        }
    }

    public List<Finding> listFindings(long inspectionId) {
        List<Finding> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, inspection_id, created_at, image, summary, boxes, manual, raw_image FROM finding "
                        + "WHERE inspection_id=? ORDER BY created_at", new String[]{String.valueOf(inspectionId)})) {
            while (c.moveToNext()) {
                Finding f = new Finding();
                f.id = c.getLong(0);
                f.inspectionId = c.getLong(1);
                f.createdAt = c.getLong(2);
                f.image = c.getString(3);
                f.summary = c.getString(4);
                f.boxes = c.getString(5);
                f.manual = c.getInt(6) != 0;
                f.raw = c.isNull(7) ? null : c.getString(7);
                out.add(f);
            }
        }
        return out;
    }

    private static Inspection readInspection(Cursor c) {
        Inspection i = new Inspection();
        i.id = c.getLong(0);
        i.startedAt = c.getLong(1);
        i.endedAt = c.isNull(2) ? 0 : c.getLong(2);
        i.model = c.getString(3);
        i.device = c.getString(4);
        return i;
    }

    /** Adds up the "Class:count|Class:count" summaries of all findings. */
    private void fillTotals(Inspection i) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT summary FROM finding WHERE inspection_id=?", new String[]{String.valueOf(i.id)})) {
            while (c.moveToNext()) {
                i.images++;
                String s = c.getString(0);
                if (s == null || s.isEmpty()) continue;
                for (String part : s.split("\\|")) {
                    int k = part.lastIndexOf(':');
                    if (k <= 0) continue;
                    String name = part.substring(0, k);
                    int n;
                    try {
                        n = Integer.parseInt(part.substring(k + 1));
                    } catch (NumberFormatException e) {
                        continue;
                    }
                    Integer old = i.totals.get(name);
                    i.totals.put(name, old == null ? n : old + n);
                }
            }
        }
    }
}
