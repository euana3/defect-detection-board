package com.eboard.defect.common;

import android.content.Context;
import android.content.SharedPreferences;

/** Small saved settings: which mode this device runs in, last RealWear address, thresholds. */
public final class Prefs {
    public static final String ROLE_REALWEAR = "headset";
    public static final String ROLE_DISPLAY = "phone";

    private final SharedPreferences sp;

    public Prefs(Context ctx) {
        sp = ctx.getSharedPreferences("ebox", Context.MODE_PRIVATE);
    }

    public String role() { return sp.getString("role", ""); }
    public void setRole(String r) { sp.edit().putString("role", r).apply(); }

    public String lastHost() { return sp.getString("last_host", ""); }
    public void setLastHost(String h) { sp.edit().putString("last_host", h).apply(); }

    /** Selected board ("A" or "B"), on the display and the RealWear. */
    public String board() { return sp.getString("board", Boards.KEYS[0]); }
    public void setBoard(String b) { sp.edit().putString("board", b).apply(); }

    /** RealWear camera: fixed-distance focus instead of autofocus, and that distance in cm. */
    public boolean fixedFocus() { return sp.getBoolean("fixed_focus", false); }
    public void setFixedFocus(boolean v) { sp.edit().putBoolean("fixed_focus", v).apply(); }

    public int focusCm() { return sp.getInt("focus_cm", 30); }
    public void setFocusCm(int v) { sp.edit().putInt("focus_cm", v).apply(); }

    /**
     * RealWear display while detecting. Off (default): smooth live camera with boxes that follow
     * head movement. On: the analysed frame with its boxes (updates at detection speed).
     */
    public boolean syncedView() { return sp.getBoolean("synced_view_v2", false); }
    public void setSyncedView(boolean v) { sp.edit().putBoolean("synced_view_v2", v).apply(); }

    /** RealWear: detect only in the centre of the view (marked with a frame) - about 2x faster. */
    public boolean centreArea() { return sp.getBoolean("centre_area", false); }
    public void setCentreArea(boolean v) { sp.edit().putBoolean("centre_area", v).apply(); }

    public float conf() { return sp.getFloat("conf", 0.40f); }
    public void setConf(float v) { sp.edit().putFloat("conf", v).apply(); }

    public float iou() { return sp.getFloat("iou", 0.50f); }
    public void setIou(float v) { sp.edit().putFloat("iou", v).apply(); }

    /** Minimum seconds between two auto-saved images of the same defect class. */
    public int saveIntervalSec() { return sp.getInt("save_interval", 5); }
    public void setSaveIntervalSec(int v) { sp.edit().putInt("save_interval", v).apply(); }
}
