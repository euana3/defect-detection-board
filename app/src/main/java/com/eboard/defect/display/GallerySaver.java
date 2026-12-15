package com.eboard.defect.display;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Copies saved pictures into the device's photo gallery, folder "EBoard Defect"
 * (on the device: DCIM/EBoard Defect/). From there they can be opened in the
 * Photos / Gallery app, shared, or copied to a PC over USB.
 */
public final class GallerySaver {
    /** Folder name inside {@link #BASE}. */
    public static final String ALBUM = "EBoard Defect";
    /** Top-level folder: DCIM (where camera pictures go). Use Environment.DIRECTORY_PICTURES for Pictures/. */
    public static final String BASE = Environment.DIRECTORY_DCIM;

    private GallerySaver() {}

    /** Android 9 and older need the storage permission to write to DCIM/. */
    public static boolean needsPermission(Context ctx) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                && ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED;
    }

    /** Copies a JPEG into the gallery under the given file name (e.g. "BoardA_insp12_..._original.jpg"). */
    public static void save(Context ctx, File src, String displayName) throws IOException {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentResolver cr = ctx.getContentResolver();
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, displayName);
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            v.put(MediaStore.Images.Media.RELATIVE_PATH, BASE + "/" + ALBUM);
            v.put(MediaStore.Images.Media.IS_PENDING, 1);
            Uri uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new IOException("the gallery refused the picture");
            try (InputStream in = new FileInputStream(src); OutputStream out = cr.openOutputStream(uri)) {
                if (out == null) throw new IOException("cannot write to the gallery");
                copy(in, out);
            } catch (IOException e) {
                cr.delete(uri, null, null);
                throw e;
            }
            v.clear();
            v.put(MediaStore.Images.Media.IS_PENDING, 0);
            cr.update(uri, v, null, null);
        } else {
            @SuppressWarnings("deprecation")
            File dir = new File(Environment.getExternalStoragePublicDirectory(
                    BASE), ALBUM);
            if (!dir.exists() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
            File dst = new File(dir, displayName);
            try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
                copy(in, out);
            }
            MediaScannerConnection.scanFile(ctx, new String[]{dst.getPath()}, new String[]{"image/jpeg"}, null);
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    /** File-name friendly text: "Board A · boardA_v1" -> "BoardA_boardA_v1". */
    public static String slug(String s) {
        if (s == null) return "";
        return s.replace(" · ", "_").replaceAll("[^A-Za-z0-9_-]+", "");
    }
}
