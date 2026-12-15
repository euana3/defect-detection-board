package com.eboard.defect.common;

import org.json.JSONArray;
import org.json.JSONException;

/** One detected box. Coordinates are in pixels of the image it was detected on. */
public final class Detection {
    /** Shown instead of a sub-category when the classifier is not sure enough. */
    public static final String UNKNOWN = "unknown";

    public final float x1, y1, x2, y2;
    public final float score;
    public final int label;
    /**
     * Sub-category from the defect's classifier, e.g. "resistor" for a PCB Damage box;
     * {@link #UNKNOWN} when the classifier was not sure; null when this defect class has no classifier.
     */
    public final String sub;
    /** The classifier's probability for {@link #sub} (0 when there is no sub-category). */
    public final float subScore;

    public Detection(float x1, float y1, float x2, float y2, float score, int label) {
        this(x1, y1, x2, y2, score, label, null, 0f);
    }

    public Detection(float x1, float y1, float x2, float y2, float score, int label,
                     String sub, float subScore) {
        this.x1 = x1;
        this.y1 = y1;
        this.x2 = x2;
        this.y2 = y2;
        this.score = score;
        this.label = label;
        this.sub = sub;
        this.subScore = subScore;
    }

    public Detection scaled(float sx, float sy) {
        return new Detection(x1 * sx, y1 * sy, x2 * sx, y2 * sy, score, label, sub, subScore);
    }

    public Detection moved(float dx, float dy) {
        return new Detection(x1 + dx, y1 + dy, x2 + dx, y2 + dy, score, label, sub, subScore);
    }

    public Detection withSub(String sub, float subScore) {
        return new Detection(x1, y1, x2, y2, score, label, sub, subScore);
    }

    /** "PCB Damage · resistor" (or just "PCB Damage" when there is no sub-category). */
    public String name(ModelInfo model) {
        String n = model != null ? model.className(label) : "class " + label;
        return sub == null ? n : n + " · " + sub;
    }

    public JSONArray toJson() {
        JSONArray a = new JSONArray();
        try {
            a.put(round(x1)).put(round(y1)).put(round(x2)).put(round(y2))
                    .put(Math.round(score * 1000) / 1000.0).put(label);
            if (sub != null) a.put(sub).put(Math.round(subScore * 1000) / 1000.0);
        } catch (JSONException ignored) {
            // only thrown for NaN/infinite values
        }
        return a;
    }

    public static Detection fromJson(JSONArray a) throws JSONException {
        String sub = a.length() > 6 && !a.isNull(6) ? a.getString(6) : null;
        float subScore = a.length() > 7 ? (float) a.optDouble(7, 0) : 0f;
        return new Detection((float) a.getDouble(0), (float) a.getDouble(1),
                (float) a.getDouble(2), (float) a.getDouble(3),
                (float) a.getDouble(4), a.getInt(5), sub, subScore);
    }

    private static double round(float v) {
        return Math.round(v * 10) / 10.0;
    }
}
