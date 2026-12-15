package com.eboard.defect.realwear;

import java.nio.ByteBuffer;

/**
 * Measures how far the whole camera picture moves from one frame to the next (head movement),
 * so boxes from the last detection can be shifted to stay on their defect until the next one.
 *
 * Method: row and column brightness profiles of a sampled grey image, compared by 1-D matching
 * at every shift. Cheap enough to run on every camera frame (about 1-2 ms).
 * Movement is accumulated in source-image pixels; read it with {@link #x()} / {@link #y()}.
 */
public final class MotionTracker {
    private static final int BINS_X = 160, BINS_Y = 120;   // profile resolution
    private static final int SAMPLES = 2;                    // samples per bin per axis

    private float[] prevCol, prevRow;
    private final float[] col = new float[BINS_X], row = new float[BINS_Y];
    private double cumX = 0, cumY = 0;
    private long breaks = 0;          // frames that could not be matched (blur, blank view, big jump)
    private double speed = 0;         // movement of the last frame, as a fraction of the picture size
    private int lastW, lastH;

    /** Accumulated picture movement in source pixels since start (content moving right = +x). */
    public synchronized double x() { return cumX; }
    public synchronized double y() { return cumY; }

    /**
     * Counts frames whose movement could not be measured. If it changed since a detection,
     * the accumulated position is no longer trustworthy for that detection's boxes.
     */
    public synchronized long breaks() { return breaks; }

    /** Movement in the last frame, as a fraction of the picture (0.05 = 5% of the width). */
    public synchronized double speed() { return speed; }

    public synchronized void reset() {
        prevCol = null;
        prevRow = null;
    }

    /**
     * Feeds one RGBA_8888 frame (as delivered by CameraX: pixel stride 4).
     * Uses the green channel as brightness.
     */
    public synchronized void update(ByteBuffer rgba, int rowStride, int w, int h) {
        if (w != lastW || h != lastH) {
            lastW = w;
            lastH = h;
            prevCol = null;
            prevRow = null;
        }
        java.util.Arrays.fill(col, 0f);
        java.util.Arrays.fill(row, 0f);
        int nx = BINS_X * SAMPLES, ny = BINS_Y * SAMPLES;
        float stepX = w / (float) nx, stepY = h / (float) ny;
        for (int j = 0; j < ny; j++) {
            int y = (int) (j * stepY + stepY / 2);
            int base = y * rowStride + 1;                        // +1 = green byte
            int rb = j / SAMPLES;
            for (int i = 0; i < nx; i++) {
                int x = (int) (i * stepX + stepX / 2);
                float g = rgba.get(base + x * 4) & 0xFF;
                col[i / SAMPLES] += g;
                row[rb] += g;
            }
        }
        float[] c = gradient(col), r = gradient(row);
        if (prevCol != null) {
            double sx = bestShift(prevCol, c, BINS_X / 4);
            double sy = bestShift(prevRow, r, BINS_Y / 4);
            if (Double.isNaN(sx) || Double.isNaN(sy)) {
                breaks++;                 // unknown movement: say so instead of assuming "still"
                speed = 1;
            } else {
                cumX += sx * (w / (double) BINS_X);
                cumY += sy * (h / (double) BINS_Y);
                speed = Math.max(Math.abs(sx) / BINS_X, Math.abs(sy) / BINS_Y);
            }
        }
        prevCol = c;
        prevRow = r;
    }

    /** Derivative of a profile, normalised: ignores overall brightness / exposure changes. */
    private static float[] gradient(float[] p) {
        int n = p.length;
        float[] d = new float[n - 1];
        double mean = 0;
        for (int i = 0; i < n - 1; i++) {
            d[i] = p[i + 1] - p[i];
            mean += Math.abs(d[i]);
        }
        mean = mean / (n - 1) + 1e-6;
        for (int i = 0; i < n - 1; i++) d[i] /= (float) mean;
        return d;
    }

    /**
     * Shift s (in bins, sub-bin precise) such that cur[i] ~ prev[i - s], i.e. the content moved by s.
     * Returns NaN when the match is not clearly better than average (blurred or blank picture).
     */
    static double bestShift(float[] prev, float[] cur, int range) {
        int n = cur.length;
        double[] cost = new double[2 * range + 1];
        double sum = 0, min = Double.MAX_VALUE;
        int best = 0;
        for (int s = -range; s <= range; s++) {
            double e = 0;
            int cnt = 0;
            for (int i = Math.max(0, s); i < Math.min(n, n + s); i++) {
                double d = cur[i] - prev[i - s];
                e += d * d;
                cnt++;
            }
            e = cnt > n / 2 ? e / cnt : Double.MAX_VALUE;
            cost[s + range] = e;
            if (e < Double.MAX_VALUE) sum += e;
            if (e < min) {
                min = e;
                best = s;
            }
        }
        double avg = sum / (2 * range + 1);
        if (!(min < avg * 0.6)) return Double.NaN;            // no clear match: movement unknown
        // parabolic refinement around the best shift
        if (best > -range && best < range) {
            double a = cost[best + range - 1], b = min, c = cost[best + range + 1];
            double den = a - 2 * b + c;
            if (den > 1e-9 && a < Double.MAX_VALUE && c < Double.MAX_VALUE) {
                return best + 0.5 * (a - c) / den;
            }
        }
        return best;
    }
}
