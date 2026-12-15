package com.eboard.defect.display;

import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.eboard.defect.R;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The saved images of one inspection, as a grid. Tap an image to view it full screen. */
public class InspectionActivity extends AppCompatActivity {
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final List<InspectionDb.Finding> items = new ArrayList<>();
    private long inspectionId;
    private TextView header, empty;
    private InspectionDb.Inspection inspection;
    private static final int REQ_STORAGE = 7;
    private Adapter adapter;
    private int thumbPx;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_inspection);
        if (getSupportActionBar() != null) getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        setTitle(R.string.inspection);

        inspectionId = getIntent().getLongExtra("id", -1);
        header = findViewById(R.id.header);
        empty = findViewById(R.id.emptyText);
        thumbPx = getResources().getDisplayMetrics().widthPixels / 3;

        findViewById(R.id.btnSaveAll).setOnClickListener(v -> saveAllOriginals());

        RecyclerView grid = findViewById(R.id.grid);
        grid.setLayoutManager(new GridLayoutManager(this, 3));
        adapter = new Adapter();
        grid.setAdapter(adapter);
    }

    @Override
    protected void onResume() {
        super.onResume();
        reload();
    }

    @Override
    public boolean onSupportNavigateUp() {
        finish();
        return true;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        bg.shutdown();
    }

    private void reload() {
        bg.execute(() -> {
            InspectionDb db = InspectionDb.get(this);
            InspectionDb.Inspection insp = db.getInspection(inspectionId);
            List<InspectionDb.Finding> all = db.listFindings(inspectionId);
            runOnUiThread(() -> {
                inspection = insp;
                if (insp != null) {
                    header.setText(HistoryActivity.timeRange(this, insp) + "\n"
                            + HistoryActivity.totalsText(this, insp));
                }
                items.clear();
                items.addAll(all);
                adapter.notifyDataSetChanged();
                empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
            });
        });
    }

    static String caption(InspectionDb.Finding f) {
        String time = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(new Date(f.createdAt));
        String what = f.summary == null || f.summary.isEmpty() ? "no defect"
                : f.summary.replace("|", ", ").replace(":", " ×");
        return time + (f.manual ? "  (captured)" : "") + "\n" + what;
    }

    private void openViewer(int position) {
        ArrayList<String> paths = new ArrayList<>();
        ArrayList<String> raws = new ArrayList<>();
        ArrayList<String> names = new ArrayList<>();
        ArrayList<String> captions = new ArrayList<>();
        for (InspectionDb.Finding f : items) {
            paths.add(f.image);
            raws.add(f.raw == null ? "" : f.raw);
            names.add(galleryName(inspection, f));
            captions.add(caption(f));
        }
        startActivity(new Intent(this, ImageViewerActivity.class)
                .putStringArrayListExtra("paths", paths)
                .putStringArrayListExtra("raws", raws)
                .putStringArrayListExtra("names", names)
                .putStringArrayListExtra("captions", captions)
                .putExtra("index", position));
    }

    /** e.g. "BoardA_boardA_v1_insp12_20261116-110402_PCB-Damage_original" (".jpg" is added when saving). */
    static String galleryName(InspectionDb.Inspection insp, InspectionDb.Finding f) {
        String when = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                .format(new Date(f.createdAt));
        String what = f.summary == null || f.summary.isEmpty() ? "nodefect"
                : f.summary.split("\\|")[0].split(":")[0].replace(' ', '-');
        String board = insp != null ? GallerySaver.slug(insp.model) : "";
        return (board.isEmpty() ? "" : board + "_") + "insp" + f.inspectionId + "_" + when + "_"
                + GallerySaver.slug(what) + (f.manual ? "_captured" : "");
    }

    /** Saves the original (label-free) picture of every image in this inspection to the gallery. */
    private void saveAllOriginals() {
        if (GallerySaver.needsPermission(this)) {
            requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
            return;
        }
        final List<InspectionDb.Finding> list = new ArrayList<>(items);
        final InspectionDb.Inspection insp = inspection;
        android.widget.Toast.makeText(this, R.string.saving_originals, android.widget.Toast.LENGTH_SHORT).show();
        bg.execute(() -> {
            int ok = 0, missing = 0;
            for (InspectionDb.Finding f : list) {
                java.io.File raw = f.raw == null ? null : new java.io.File(f.raw);
                if (raw == null || !raw.exists()) {
                    missing++;
                    continue;
                }
                try {
                    GallerySaver.save(this, raw, galleryName(insp, f) + "_original.jpg");
                    ok++;
                } catch (Exception e) {
                    android.util.Log.w("InspectionActivity", "save failed", e);
                }
            }
            final int fOk = ok, fMissing = missing;
            runOnUiThread(() -> new AlertDialog.Builder(this)
                    .setTitle(R.string.saved_to_gallery)
                    .setMessage(getString(R.string.saved_originals_msg, fOk, GallerySaver.ALBUM)
                            + (fMissing > 0 ? "\n\n" + getString(R.string.no_original_older, fMissing) : ""))
                    .setPositiveButton(R.string.ok, null)
                    .show());
        });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_STORAGE && grantResults.length > 0
                && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            saveAllOriginals();
        }
    }

    private void confirmDelete(InspectionDb.Finding f) {
        new AlertDialog.Builder(this)
                .setMessage(R.string.delete_image)
                .setPositiveButton(R.string.delete, (d, w) -> bg.execute(() -> {
                    InspectionDb.get(this).deleteFinding(f);
                    reload();
                }))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private final class Adapter extends RecyclerView.Adapter<Holder> {
        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_finding, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            InspectionDb.Finding f = items.get(position);
            ThumbLoader.load(h.image, f.image, thumbPx);
            h.caption.setText(caption(f));
            h.itemView.setOnClickListener(v -> openViewer(h.getBindingAdapterPosition()));
            h.itemView.setOnLongClickListener(v -> {
                confirmDelete(f);
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }

    private static final class Holder extends RecyclerView.ViewHolder {
        final ImageView image;
        final TextView caption;

        Holder(View v) {
            super(v);
            image = v.findViewById(R.id.image);
            caption = v.findViewById(R.id.caption);
        }
    }
}
