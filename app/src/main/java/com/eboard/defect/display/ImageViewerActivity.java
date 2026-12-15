package com.eboard.defect.display;

import android.Manifest;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.eboard.defect.R;

import java.io.File;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen view of a saved defect: the detected picture (with labels) and the original
 * (no boxes, no labels) side by side - stacked on a portrait screen.
 * Pinch or double-tap to zoom, ‹ › to move between images, "Save original" to copy the clean
 * picture to the gallery, ✕ or Back to close.
 */
public class ImageViewerActivity extends AppCompatActivity {
    private static final int REQ_STORAGE = 8;
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private ArrayList<String> paths, raws, names, captions;
    private int index;
    private ZoomImageView image, rawImage;
    private TextView caption, counter, noRaw;
    private View chrome, btnSaveRaw;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_image_viewer);

        paths = getIntent().getStringArrayListExtra("paths");
        raws = getIntent().getStringArrayListExtra("raws");
        names = getIntent().getStringArrayListExtra("names");
        captions = getIntent().getStringArrayListExtra("captions");
        if (paths == null || paths.isEmpty()) {
            finish();
            return;
        }
        index = savedInstanceState != null ? savedInstanceState.getInt("index")
                : getIntent().getIntExtra("index", 0);

        image = findViewById(R.id.image);
        rawImage = findViewById(R.id.rawImage);
        caption = findViewById(R.id.caption);
        counter = findViewById(R.id.counter);
        noRaw = findViewById(R.id.noRaw);
        chrome = findViewById(R.id.chrome);
        btnSaveRaw = findViewById(R.id.btnSaveRaw);

        // side by side on a wide screen, one above the other on a tall one
        boolean portrait = getResources().getDisplayMetrics().heightPixels
                > getResources().getDisplayMetrics().widthPixels;
        LinearLayout panes = findViewById(R.id.panes);
        View divider = findViewById(R.id.divider);
        if (portrait) {
            panes.setOrientation(LinearLayout.VERTICAL);
            for (int i = 0; i < panes.getChildCount(); i++) {
                View c = panes.getChildAt(i);
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) c.getLayoutParams();
                if (c == divider) {
                    lp.width = LinearLayout.LayoutParams.MATCH_PARENT;
                    lp.height = Math.round(2 * getResources().getDisplayMetrics().density);
                } else {
                    lp.width = LinearLayout.LayoutParams.MATCH_PARENT;
                    lp.height = 0;
                }
                c.setLayoutParams(lp);
            }
        }

        findViewById(R.id.btnClose).setOnClickListener(v -> finish());
        findViewById(R.id.btnPrev).setOnClickListener(v -> show(index - 1));
        findViewById(R.id.btnNext).setOnClickListener(v -> show(index + 1));
        btnSaveRaw.setOnClickListener(v -> saveOriginal());
        // a single tap hides / shows the buttons and caption
        View.OnClickListener toggle = v -> chrome.setVisibility(
                chrome.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
        image.setOnClickListener(toggle);
        rawImage.setOnClickListener(toggle);

        WindowInsetsControllerCompat ctl = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        ctl.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        ctl.hide(WindowInsetsCompat.Type.systemBars());

        show(index);
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("index", index);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        bg.shutdown();
    }

    private String rawAt(int i) {
        if (raws == null || i >= raws.size()) return null;
        String r = raws.get(i);
        return r == null || r.isEmpty() || !new File(r).exists() ? null : r;
    }

    private void show(int i) {
        if (i < 0 || i >= paths.size()) return;
        index = i;
        String path = paths.get(i);
        String raw = rawAt(i);
        counter.setText((i + 1) + " / " + paths.size());
        caption.setText(captions != null && i < captions.size() ? captions.get(i) : "");
        findViewById(R.id.btnPrev).setEnabled(i > 0);
        findViewById(R.id.btnNext).setEnabled(i < paths.size() - 1);
        btnSaveRaw.setEnabled(raw != null);
        noRaw.setVisibility(raw == null ? View.VISIBLE : View.GONE);
        rawImage.setVisibility(raw == null ? View.INVISIBLE : View.VISIBLE);
        bg.execute(() -> {
            Bitmap b = ThumbLoader.decode(path, 2000);
            Bitmap r = raw == null ? null : ThumbLoader.decode(raw, 2000);
            runOnUiThread(() -> {
                if (index != i) return;
                if (b != null) image.setImageBitmap(b);
                if (r != null) rawImage.setImageBitmap(r);
            });
        });
    }

    /** Copies the clean picture of the current image to the gallery. */
    private void saveOriginal() {
        String raw = rawAt(index);
        if (raw == null) return;
        if (GallerySaver.needsPermission(this)) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
            return;
        }
        String name = (names != null && index < names.size() ? names.get(index)
                : "defect_" + System.currentTimeMillis()) + "_original.jpg";
        bg.execute(() -> {
            String msg;
            try {
                GallerySaver.save(this, new File(raw), name);
                msg = getString(R.string.saved_one_original, GallerySaver.ALBUM);
            } catch (Exception e) {
                msg = getString(R.string.save_failed, e.getMessage());
            }
            final String m = msg;
            runOnUiThread(() -> Toast.makeText(this, m, Toast.LENGTH_LONG).show());
        });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_STORAGE && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            saveOriginal();
        }
    }
}
