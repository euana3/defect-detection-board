package com.eboard.defect.common;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.util.List;
import java.util.Locale;

/**
 * Draws detection boxes in a HUD style: a faint tinted area, a thin outline, bold corner
 * brackets and a label tag. Shared by the RealWear, the display live view and saved images.
 */
public final class BoxPainter {

    // Colour per class index. With the class order PCB Damage, Missing component,
    // Surface Damage this gives red, amber, cyan.
    private static final int[] COLORS = {
            0xFFFF2E3F, 0xFFFFB020, 0xFF22D3EE, 0xFFE040FB,
            0xFF2BE38B, 0xFF448AFF, 0xFFFF6E40, 0xFFFFFFFF
    };

    private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint corner = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tint = new Paint();
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float strokeWidth;
    private final float textSize;

    public BoxPainter(float strokeWidth, float textSize) {
        this(strokeWidth, textSize, Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
    }

    public BoxPainter(float strokeWidth, float textSize, Typeface typeface) {
        this.strokeWidth = strokeWidth;
        this.textSize = textSize;
        outline.setStyle(Paint.Style.STROKE);
        corner.setStyle(Paint.Style.STROKE);
        corner.setStrokeCap(Paint.Cap.SQUARE);
        tint.setStyle(Paint.Style.FILL);
        fill.setStyle(Paint.Style.FILL);
        text.setColor(Color.BLACK);
        text.setTypeface(typeface);
        text.setLetterSpacing(0.04f);
    }

    public static int colorFor(int label) {
        return COLORS[Math.floorMod(label, COLORS.length)];
    }

    /**
     * Draws boxes given in image coordinates onto a canvas, where the image is drawn
     * at (offsetX, offsetY) with the given scale.
     */
    public void draw(Canvas c, List<Detection> dets, ModelInfo model,
                     float scale, float offsetX, float offsetY) {
        if (dets == null) return;
        outline.setStrokeWidth(strokeWidth * 0.6f);
        corner.setStrokeWidth(strokeWidth * 1.6f);
        text.setTextSize(textSize);
        Paint.FontMetrics fm = text.getFontMetrics();
        float th = fm.descent - fm.ascent;
        float pad = textSize * 0.45f;

        for (Detection d : dets) {
            int color = colorFor(d.label);
            RectF r = new RectF(offsetX + d.x1 * scale, offsetY + d.y1 * scale,
                    offsetX + d.x2 * scale, offsetY + d.y2 * scale);

            tint.setColor((color & 0x00FFFFFF) | 0x22000000);
            c.drawRect(r, tint);
            outline.setColor((color & 0x00FFFFFF) | 0x99000000);
            c.drawRect(r, outline);

            corner.setColor(color);
            float len = Math.max(6 * strokeWidth, Math.min(r.width(), r.height()) * 0.28f);
            c.drawLine(r.left, r.top, r.left + len, r.top, corner);
            c.drawLine(r.left, r.top, r.left, r.top + len, corner);
            c.drawLine(r.right, r.top, r.right - len, r.top, corner);
            c.drawLine(r.right, r.top, r.right, r.top + len, corner);
            c.drawLine(r.left, r.bottom, r.left + len, r.bottom, corner);
            c.drawLine(r.left, r.bottom, r.left, r.bottom - len, corner);
            c.drawLine(r.right, r.bottom, r.right - len, r.bottom, corner);
            c.drawLine(r.right, r.bottom, r.right, r.bottom - len, corner);

            // "PCB DAMAGE · RESISTOR  87%" (the % is the detection's confidence)
            String label = String.format(Locale.US, "%s  %.0f%%", d.name(model).toUpperCase(Locale.US), d.score * 100);
            float tw = text.measureText(label);
            float h = th + pad;
            float top = r.top - h - strokeWidth < 0 ? r.top + strokeWidth : r.top - h - strokeWidth;
            float left = r.left - strokeWidth * 0.8f;
            fill.setColor(color);
            c.drawRect(left, top, left + tw + 2 * pad, top + h, fill);
            c.drawText(label, left + pad, top + pad / 2 - fm.ascent, text);
        }
    }
}
