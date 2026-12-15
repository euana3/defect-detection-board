package com.eboard.defect.common;

import android.graphics.Bitmap;

import java.util.ArrayList;
import java.util.List;

/** Thin Java wrapper around the C++ ncnn detector (app/src/main/cpp/native-lib.cpp). */
public final class NcnnDetector {

    static {
        System.loadLibrary("eboxdetect");
    }

    private NcnnDetector() {}

    private static native String nativeLoad(String paramPath, String binPath, int targetSize,
                                            int numClasses, boolean useGpu, boolean gpuSafe);
    private static native boolean nativeIsLoaded();
    private static native String nativeLastError();
    private static native void nativeRelease();
    private static native float[] nativeDetect(Bitmap bitmap, float conf, float iou, int target);
    private static native String nativeLoadClassifier(int label, String paramPath, String binPath, int size);
    private static native void nativeReleaseClassifiers();
    private static native float[] nativeClassify(Bitmap bitmap, int label, float x1, float y1,
                                                 float x2, float y2, float pad);

    /** Loads a model. Returns "OK GPU", "OK GPU-SAFE", "OK CPU" or "ERR reason". */
    public static String load(String paramPath, String binPath, int targetSize, int numClasses,
                              boolean useGpu, boolean gpuSafe) {
        return nativeLoad(paramPath, binPath, targetSize, numClasses, useGpu, gpuSafe);
    }

    public static boolean isLoaded() {
        return nativeIsLoaded();
    }

    public static String lastError() {
        return nativeLastError();
    }

    public static void release() {
        nativeRelease();
    }

    /**
     * Runs detection on an ARGB_8888 bitmap. Box coordinates are in the bitmap's pixels.
     * Returns null when no model is loaded or the model output could not be decoded
     * (see {@link #lastError()}).
     */
    public static List<Detection> detect(Bitmap bitmap, float conf, float iou) {
        return detect(bitmap, conf, iou, 0);
    }

    /** As {@link #detect(Bitmap, float, float)}, with the model input size for this call (0 = the model's own). */
    public static List<Detection> detect(Bitmap bitmap, float conf, float iou, int target) {
        float[] r = nativeDetect(bitmap, conf, iou, target);
        if (r == null) return null;
        List<Detection> out = new ArrayList<>(r.length / 6);
        for (int i = 0; i + 5 < r.length; i += 6) {
            out.add(new Detection(r[i], r[i + 1], r[i + 2], r[i + 3], r[i + 4], (int) r[i + 5]));
        }
        return out;
    }

    // ------------------------------------------------------------ sub-category classifiers

    /** Loads the classifier that refines detection class {@code label}. Returns "OK" or "ERR reason". */
    public static String loadClassifier(int label, String paramPath, String binPath, int size) {
        return nativeLoadClassifier(label, paramPath, binPath, size);
    }

    /** Unloads all classifiers. */
    public static void releaseClassifiers() {
        nativeReleaseClassifiers();
    }

    /**
     * Probabilities of each sub-category for one detected box, or null when its class has
     * no classifier loaded (or the box could not be classified).
     */
    public static float[] classify(Bitmap bitmap, Detection d, float pad) {
        return nativeClassify(bitmap, d.label, d.x1, d.y1, d.x2, d.y2, pad);
    }
}
