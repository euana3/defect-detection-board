package com.eboard.defect.realwear;

import android.content.Context;
import android.graphics.Canvas;
import android.util.AttributeSet;
import android.view.View;

import com.eboard.defect.common.BoxPainter;
import com.eboard.defect.common.Detection;
import com.eboard.defect.common.ModelInfo;

import java.util.Collections;
import java.util.List;

/**
 * Transparent view on top of the camera preview that draws the boxes.
 * The preview uses FIT_CENTER, so the same fit-center mapping is used here.
 */
public class OverlayView extends View {
    private final BoxPainter painter;
    private List<Detection> dets = Collections.emptyList();
    private ModelInfo model;
    private int srcW = 1, srcH = 1;
    // head-movement compensation: boxes were found when the picture had moved (baseX, baseY);
    // now it has moved (curX, curY), so they are drawn shifted by the difference
    private float baseX, baseY, curX, curY;
    private boolean follow = false;
    private long detectedAt = 0;
    private long maxAgeMs = 1200;      // boxes older than this are hidden (set from detection speed)
    private long baseBreaks, curBreaks;
    private boolean fastMoving = false;

    public OverlayView(Context c, AttributeSet a) {
        super(c, a);
        float d = getResources().getDisplayMetrics().density;
        // sized for the RealWear's small display: thinner lines, compact labels
        painter = new BoxPainter(2 * d, 11 * d);
    }

    public void setDetections(List<Detection> dets, int srcW, int srcH, ModelInfo model) {
        setDetections(dets, srcW, srcH, model, 0, 0, 0, false, 1200);
    }

    /** follow = shift the boxes with the head movement reported by {@link #setMotion}. */
    public void setDetections(List<Detection> dets, int srcW, int srcH, ModelInfo model,
                              float baseX, float baseY, long baseBreaks, boolean follow,
                              long maxAgeMs) {
        this.baseBreaks = baseBreaks;
        this.maxAgeMs = maxAgeMs;
        this.dets = dets == null ? Collections.emptyList() : dets;
        this.srcW = Math.max(1, srcW);
        this.srcH = Math.max(1, srcH);
        this.model = model;
        this.baseX = baseX;
        this.baseY = baseY;
        this.follow = follow;
        this.detectedAt = android.os.SystemClock.uptimeMillis();
        invalidate();
    }

    /** Current accumulated picture movement, in source pixels. Called for every camera frame. */
    public void setMotion(float x, float y, long breaks, boolean fastMoving) {
        curX = x;
        curY = y;
        curBreaks = breaks;
        this.fastMoving = fastMoving;
        if (follow && !dets.isEmpty()) invalidate();
    }

    // centre-area mode: fraction of the picture that is checked (0 = whole picture)
    private float area = 0f;
    private final android.graphics.Paint areaPaint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

    public void setArea(float fraction) {
        area = fraction;
        invalidate();
    }

    /** Dashed frame + corner marks showing where defects are looked for. */
    private void drawArea(Canvas c) {
        if (area <= 0f || area >= 1f) return;
        float d = getResources().getDisplayMetrics().density;
        // the picture is 4:3 and fitted to the view; the area is centred in it
        float pw = srcW > 1 ? srcW : 4, ph = srcH > 1 ? srcH : 3;
        float scale = Math.min(getWidth() / pw, getHeight() / ph);
        float iw = pw * scale, ih = ph * scale;
        float l = (getWidth() - iw * area) / 2f, t = (getHeight() - ih * area) / 2f;
        float r = l + iw * area, b = t + ih * area;
        areaPaint.setStyle(android.graphics.Paint.Style.STROKE);
        areaPaint.setColor(0x99FFFFFF);
        areaPaint.setStrokeWidth(1.2f * d);
        areaPaint.setPathEffect(new android.graphics.DashPathEffect(new float[]{8 * d, 6 * d}, 0));
        c.drawRect(l, t, r, b, areaPaint);
        areaPaint.setPathEffect(null);
        areaPaint.setColor(0xFFFF2E3F);
        areaPaint.setStrokeWidth(2.5f * d);
        float k = 16 * d;
        c.drawLine(l, t, l + k, t, areaPaint); c.drawLine(l, t, l, t + k, areaPaint);
        c.drawLine(r, t, r - k, t, areaPaint); c.drawLine(r, t, r, t + k, areaPaint);
        c.drawLine(l, b, l + k, b, areaPaint); c.drawLine(l, b, l, b - k, areaPaint);
        c.drawLine(r, b, r - k, b, areaPaint); c.drawLine(r, b, r, b - k, areaPaint);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        drawArea(canvas);
        if (dets.isEmpty()) return;
        float scale = Math.min(getWidth() / (float) srcW, getHeight() / (float) srcH);
        float ox = (getWidth() - srcW * scale) / 2f;
        float oy = (getHeight() - srcH * scale) / 2f;
        if (follow) {
            float dx = curX - baseX, dy = curY - baseY;
            // Hide the boxes - rather than leave them behind - when they can no longer be trusted:
            // tracking was lost (blur / blank view), the head is turning fast, the picture moved a lot,
            // or the result is older than a few detection cycles. The next detection brings them back.
            if (curBreaks != baseBreaks || fastMoving
                    || Math.abs(dx) > srcW * 0.4f || Math.abs(dy) > srcH * 0.4f) return;
            if (maxAgeMs != Long.MAX_VALUE
                    && android.os.SystemClock.uptimeMillis() - detectedAt > maxAgeMs) return;
            ox += dx * scale;
            oy += dy * scale;
        }
        painter.draw(canvas, dets, model, scale, ox, oy);
    }
}
