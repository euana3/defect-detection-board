package com.eboard.defect.display;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;

import androidx.core.content.res.ResourcesCompat;

import com.eboard.defect.R;
import com.eboard.defect.common.BoxPainter;
import com.eboard.defect.common.Detection;
import com.eboard.defect.common.ModelInfo;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The latest frame from the RealWear with its boxes, inside a HUD:
 * corner brackets, a faint grid, a sweeping scan line while detecting, a LIVE / DETECTING
 * indicator with fps, the board + model, and a defect counter.
 */
public class LiveView extends View {
    private static final int RED = 0xFFFF2E3F;
    private static final int GREEN = 0xFF2BE38B;
    private static final int MUTED = 0xFF8592A0;
    private static final long SCAN_PERIOD_MS = 2400;

    private final float dp;
    private final BoxPainter painter;
    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint bracket = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint();
    private final Paint scan = new Paint();
    private final Paint scanLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chipBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint counterBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chipText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bigText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint smallText = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Bitmap frame;
    private List<Detection> dets = Collections.emptyList();
    private ModelInfo model;
    private String placeholder = "";
    private boolean detecting = false;
    private float fps = 0f;
    private String caption = "";

    public LiveView(Context c, AttributeSet a) {
        super(c, a);
        dp = getResources().getDisplayMetrics().density;
        Typeface mono = font(c, R.font.jetbrains_mono_bold, Typeface.MONOSPACE);
        Typeface brand = font(c, R.font.orbitron_bold, Typeface.DEFAULT_BOLD);
        painter = new BoxPainter(2 * dp, 11 * dp, mono);

        bracket.setStyle(Paint.Style.STROKE);
        bracket.setStrokeWidth(2.5f * dp);
        bracket.setStrokeCap(Paint.Cap.SQUARE);
        grid.setColor(Color.argb(22, 255, 255, 255));
        grid.setStrokeWidth(1);
        scanLine.setColor(RED);
        scanLine.setStrokeWidth(1.5f * dp);
        chipBg.setColor(Color.argb(190, 7, 9, 12));
        chipText.setColor(Color.WHITE);
        chipText.setTypeface(mono);
        chipText.setTextSize(10.5f * dp);
        chipText.setLetterSpacing(0.08f);
        bigText.setColor(0xFFE8EDF2);
        bigText.setTypeface(brand);
        bigText.setTextSize(18 * dp);
        bigText.setLetterSpacing(0.2f);
        bigText.setTextAlign(Paint.Align.CENTER);
        smallText.setColor(MUTED);
        smallText.setTypeface(mono);
        smallText.setTextSize(11 * dp);
        smallText.setTextAlign(Paint.Align.CENTER);
        setBackgroundColor(0xFF020304);
    }

    private static Typeface font(Context c, int id, Typeface fallback) {
        try {
            Typeface t = ResourcesCompat.getFont(c, id);
            return t != null ? t : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }

    public void setFrame(Bitmap frame, List<Detection> dets, ModelInfo model) {
        this.frame = frame;
        this.dets = dets == null ? Collections.emptyList() : dets;
        this.model = model;
        invalidate();
    }

    /** detecting / fps for the indicator, caption e.g. "BOARD A · boardA_v1". */
    public void setStatus(boolean detecting, float fps, String caption) {
        boolean changed = this.detecting != detecting;
        this.detecting = detecting;
        this.fps = fps;
        this.caption = caption == null ? "" : caption;
        if (changed || frame == null) invalidate();
    }

    public void clear(String placeholder) {
        this.frame = null;
        this.dets = Collections.emptyList();
        this.placeholder = placeholder;
        this.detecting = false;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth(), h = getHeight();
        if (frame == null || frame.isRecycled()) {
            drawNoSignal(c, w, h);
            return;
        }
        float scale = Math.min(w / (float) frame.getWidth(), h / (float) frame.getHeight());
        float iw = frame.getWidth() * scale, ih = frame.getHeight() * scale;
        RectF img = new RectF((w - iw) / 2f, (h - ih) / 2f, (w + iw) / 2f, (h + ih) / 2f);
        c.drawBitmap(frame, null, img, bmpPaint);

        // faint measurement grid
        float step = 48 * dp;
        for (float x = img.left + step; x < img.right; x += step) c.drawLine(x, img.top, x, img.bottom, grid);
        for (float y = img.top + step; y < img.bottom; y += step) c.drawLine(img.left, y, img.right, y, grid);

        // sweeping scan line while detecting
        if (detecting) {
            float t = (SystemClock.uptimeMillis() % SCAN_PERIOD_MS) / (float) SCAN_PERIOD_MS;
            float y = img.top + t * img.height();
            float tail = 56 * dp;
            scan.setShader(new LinearGradient(0, y - tail, 0, y,
                    Color.argb(0, 255, 46, 63), Color.argb(70, 255, 46, 63), Shader.TileMode.CLAMP));
            c.drawRect(img.left, Math.max(img.top, y - tail), img.right, y, scan);
            c.drawLine(img.left, y, img.right, y, scanLine);
            postInvalidateOnAnimation();
        }

        // frame corners
        bracket.setColor(detecting ? RED : Color.argb(200, 133, 146, 160));
        drawBrackets(c, new RectF(img.left + 6 * dp, img.top + 6 * dp, img.right - 6 * dp, img.bottom - 6 * dp), 22 * dp);

        // top-left: state + fps
        boolean blink = (SystemClock.uptimeMillis() / 500) % 2 == 0;
        String state = detecting ? String.format(Locale.US, "DETECTING  %04.1f FPS", fps) : "LIVE  PREVIEW";
        float chipX = img.left + 14 * dp, chipY = img.top + 14 * dp;
        float tw = chipText.measureText(state);
        RectF chip = new RectF(chipX, chipY, chipX + tw + 30 * dp, chipY + 22 * dp);
        c.drawRoundRect(chip, 6 * dp, 6 * dp, chipBg);
        dot.setColor(detecting ? (blink ? RED : Color.argb(90, 255, 46, 63)) : GREEN);
        c.drawCircle(chip.left + 11 * dp, chip.centerY(), 3.5f * dp, dot);
        c.drawText(state, chip.left + 20 * dp, chip.centerY() + 3.8f * dp, chipText);

        // bottom-left: board + model
        if (!caption.isEmpty()) {
            float cw = chipText.measureText(caption);
            RectF cap = new RectF(img.left + 14 * dp, img.bottom - 36 * dp, img.left + 14 * dp + cw + 20 * dp, img.bottom - 14 * dp);
            c.drawRoundRect(cap, 6 * dp, 6 * dp, chipBg);
            chipText.setColor(0xFFC9D2DC);
            c.drawText(caption, cap.left + 10 * dp, cap.centerY() + 3.8f * dp, chipText);
            chipText.setColor(Color.WHITE);
        }

        // bottom-right: defect counter
        if (detecting) {
            int n = dets.size();
            String cnt = String.format(Locale.US, "DEFECTS %02d", n);
            float cw = chipText.measureText(cnt);
            RectF box = new RectF(img.right - 14 * dp - cw - 20 * dp, img.bottom - 36 * dp, img.right - 14 * dp, img.bottom - 14 * dp);
            counterBg.setColor(n > 0 ? RED : Color.argb(190, 7, 9, 12));
            c.drawRoundRect(box, 6 * dp, 6 * dp, counterBg);
            c.drawText(cnt, box.left + 10 * dp, box.centerY() + 3.8f * dp, chipText);
        }

        // defects last, so nothing in the HUD ever hides them
        painter.draw(c, dets, model, scale, img.left, img.top);
    }

    private void drawNoSignal(Canvas c, int w, int h) {
        float step = 32 * dp;
        for (float x = step; x < w; x += step) c.drawLine(x, 0, x, h, grid);
        for (float y = step; y < h; y += step) c.drawLine(0, y, w, y, grid);
        bracket.setColor(Color.argb(160, 133, 146, 160));
        drawBrackets(c, new RectF(12 * dp, 12 * dp, w - 12 * dp, h - 12 * dp), 26 * dp);
        c.drawText("NO SIGNAL", w / 2f, h / 2f - 4 * dp, bigText);
        if (placeholder != null && !placeholder.isEmpty()) {
            c.drawText(placeholder, w / 2f, h / 2f + 20 * dp, smallText);
        }
    }

    private void drawBrackets(Canvas c, RectF r, float len) {
        c.drawLine(r.left, r.top, r.left + len, r.top, bracket);
        c.drawLine(r.left, r.top, r.left, r.top + len, bracket);
        c.drawLine(r.right, r.top, r.right - len, r.top, bracket);
        c.drawLine(r.right, r.top, r.right, r.top + len, bracket);
        c.drawLine(r.left, r.bottom, r.left + len, r.bottom, bracket);
        c.drawLine(r.left, r.bottom, r.left, r.bottom - len, bracket);
        c.drawLine(r.right, r.bottom, r.right - len, r.bottom, bracket);
        c.drawLine(r.right, r.bottom, r.right, r.bottom - len, bracket);
    }
}
