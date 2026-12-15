package com.eboard.defect.display;

import com.eboard.defect.common.ModelInfo;

import org.json.JSONObject;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/** The latest "status" message from the RealWear. */
public final class RealWearStatus {
    public boolean running;
    public boolean modelReady;
    public ModelInfo model;      // null when no model is loaded on the RealWear
    public String engine = "";
    public String error = "";
    public String device = "";
    public float conf = 0.4f;
    /** The board whose model is active on the RealWear. */
    public String board = "A";
    /** Model id stored on the RealWear per board ("A" -> id); a board with no model is absent. */
    public final Map<String, String> boardIds = new HashMap<>();
    public final Map<String, String> boardNames = new HashMap<>();

    static RealWearStatus fromJson(JSONObject o) {
        RealWearStatus s = new RealWearStatus();
        s.running = o.optBoolean("running");
        s.modelReady = o.optBoolean("model_ready");
        JSONObject m = o.optJSONObject("model");
        if (m != null) {
            try {
                s.model = ModelInfo.fromJson(m);
            } catch (Exception ignored) {
                s.model = null;
            }
        }
        s.engine = o.optString("engine");
        s.error = o.optString("error");
        s.device = o.optString("device");
        s.conf = (float) o.optDouble("conf", 0.4);
        s.board = o.optString("board", "A");
        JSONObject boards = o.optJSONObject("boards");
        if (boards != null) {
            Iterator<String> keys = boards.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                JSONObject b = boards.optJSONObject(k);
                if (b == null) continue;
                s.boardIds.put(k, b.optString("id"));
                s.boardNames.put(k, b.optString("name"));
            }
        }
        return s;
    }
}
