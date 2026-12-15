package com.eboard.defect.common;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Description of a detection model: its name, class names and input size. */
public final class ModelInfo {
    public String name;
    public List<String> classes = new ArrayList<>();
    public int imgsz = 640;
    public boolean useGpu = true;
    /** GPU with 32-bit numbers only (set automatically when the normal GPU mode gives garbage). */
    public boolean gpuSafe = false;
    /** True once the RealWear has tested GPU / GPU-SAFE / CPU speed for this model and picked the fastest. */
    public boolean tuned = false;
    /** Bumped when the engine changes enough that stored speed tests are out of date. */
    public static final int TUNE_VERSION = 2;
    public int tuneVersion = 0;
    /** Result of that test, e.g. "GPU 140 ms · CPU 2050 ms". */
    public String bench = "";
    /** Which board this model is for ("A" or "B"). */
    public String board = "A";
    /** Changes every time a model is imported or its settings change, so the RealWear knows if its copy is current. */
    public String id = "";

    /** A sub-category classifier: refines the boxes of one detection class, e.g. PCB Damage -> resistor. */
    public static final class Sub {
        /** The detection class this classifier refines, e.g. "PCB Damage". */
        public String target = "";
        /** Index of {@link #target} in {@link ModelInfo#classes}. */
        public int targetId;
        /** Classifier input size (square). */
        public int size = 256;
        /** Sub-category names, in the classifier's output order. */
        public List<String> classes = new ArrayList<>();

        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("target", target);
            o.put("target_id", targetId);
            o.put("size", size);
            o.put("classes", new JSONArray(classes));
            return o;
        }

        static Sub fromJson(JSONObject o) throws JSONException {
            Sub s = new Sub();
            s.target = o.optString("target", "");
            s.targetId = o.optInt("target_id", -1);
            s.size = o.optInt("size", 256);
            JSONArray c = o.optJSONArray("classes");
            if (c != null) for (int i = 0; i < c.length(); i++) s.classes.add(c.getString(i));
            return s;
        }

        /** File name stem used on both devices, e.g. "cls_0" for the classifier of class 0. */
        public String fileStem() {
            return "cls_" + targetId;
        }
    }

    /** Sub-category classifiers that came with this model (empty = detection only). */
    public List<Sub> subs = new ArrayList<>();
    /** Below this classifier probability the sub-category is shown as "unknown". */
    public float unknownThresh = 0.7f;
    /** Each box is expanded by this fraction of its width / height on every side before classifying. */
    public float cropPad = 0.05f;

    /** The classifier for detection class {@code label}, or null if it has none. */
    public Sub subFor(int label) {
        for (Sub s : subs) if (s.targetId == label) return s;
        return null;
    }

    public String className(int label) {
        if (label >= 0 && label < classes.size()) return classes.get(label);
        return "class " + label;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("name", name);
            o.put("classes", new JSONArray(classes));
            o.put("imgsz", imgsz);
            o.put("gpu", useGpu);
            o.put("gpu_safe", gpuSafe);
            o.put("tuned", tuned);
            o.put("tune_version", tuneVersion);
            o.put("bench", bench);
            o.put("board", board);
            o.put("id", id);
            JSONArray a = new JSONArray();
            for (Sub sub : subs) a.put(sub.toJson());
            o.put("subs", a);
            o.put("unknown_thresh", (double) unknownThresh);
            o.put("crop_pad", (double) cropPad);
        } catch (JSONException ignored) {
            // cannot happen with these value types
        }
        return o;
    }

    public static ModelInfo fromJson(JSONObject o) throws JSONException {
        ModelInfo m = new ModelInfo();
        m.name = o.optString("name", "model");
        JSONArray c = o.optJSONArray("classes");
        if (c != null) {
            for (int i = 0; i < c.length(); i++) m.classes.add(c.getString(i));
        }
        m.imgsz = o.optInt("imgsz", 640);
        m.useGpu = o.optBoolean("gpu", true);
        m.gpuSafe = o.optBoolean("gpu_safe", false);
        m.tuned = o.optBoolean("tuned", false);
        m.tuneVersion = o.optInt("tune_version", 0);
        m.bench = o.optString("bench", "");
        m.board = o.optString("board", "A");
        m.id = o.optString("id", "");
        JSONArray a = o.optJSONArray("subs");
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                Sub sub = Sub.fromJson(a.getJSONObject(i));
                if (sub.targetId >= 0 && !sub.classes.isEmpty()) m.subs.add(sub);
            }
        }
        m.unknownThresh = (float) o.optDouble("unknown_thresh", 0.7);
        m.cropPad = (float) o.optDouble("crop_pad", 0.05);
        return m;
    }
}
