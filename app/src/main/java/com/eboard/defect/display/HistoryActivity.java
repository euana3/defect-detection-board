package com.eboard.defect.display;

import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.eboard.defect.R;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** List of all inspections on this display. Tap to open, long-press to delete. */
public class HistoryActivity extends AppCompatActivity {
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final List<InspectionDb.Inspection> items = new ArrayList<>();
    private Adapter adapter;
    private TextView empty;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_history);
        setTitle(R.string.history);
        if (getSupportActionBar() != null) getSupportActionBar().setDisplayHomeAsUpEnabled(true);

        empty = findViewById(R.id.emptyText);
        RecyclerView list = findViewById(R.id.list);
        list.setLayoutManager(new LinearLayoutManager(this));
        adapter = new Adapter();
        list.setAdapter(adapter);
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
            List<InspectionDb.Inspection> all = InspectionDb.get(this).listInspections();
            runOnUiThread(() -> {
                items.clear();
                items.addAll(all);
                adapter.notifyDataSetChanged();
                empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
            });
        });
    }

    private void confirmDelete(InspectionDb.Inspection i) {
        if (DisplaySession.get(this).recorder.inspectionId() == i.id) {
            new AlertDialog.Builder(this).setMessage(R.string.cannot_delete_active)
                    .setPositiveButton(R.string.ok, null).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.delete_inspection)
                .setMessage(getString(R.string.delete_inspection_msg, i.images))
                .setPositiveButton(R.string.delete, (d, w) -> bg.execute(() -> {
                    InspectionDb.get(this).deleteInspection(i.id);
                    reload();
                }))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    static String timeRange(android.content.Context ctx, InspectionDb.Inspection i) {
        DateFormat df = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT);
        DateFormat tf = DateFormat.getTimeInstance(DateFormat.SHORT);
        String s = df.format(new Date(i.startedAt));
        if (i.endedAt > 0) {
            long min = Math.max(0, (i.endedAt - i.startedAt) / 60000);
            s += " – " + tf.format(new Date(i.endedAt)) + "  (" + ctx.getString(R.string.minutes, min) + ")";
        } else if (DisplaySession.get(ctx).recorder.inspectionId() == i.id) {
            s += "  " + ctx.getString(R.string.in_progress);
        }
        return s;
    }

    static String totalsText(android.content.Context ctx, InspectionDb.Inspection i) {
        StringBuilder sb = new StringBuilder(ctx.getString(R.string.images_count, i.images));
        if (i.totals.isEmpty()) sb.append("  ·  ").append(ctx.getString(R.string.no_defects));
        for (Map.Entry<String, Integer> e : i.totals.entrySet()) {
            sb.append("  ·  ").append(e.getKey()).append(' ').append(e.getValue());
        }
        return sb.toString();
    }

    private final class Adapter extends RecyclerView.Adapter<Holder> {
        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_inspection, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            InspectionDb.Inspection i = items.get(position);
            h.title.setText(timeRange(HistoryActivity.this, i));
            h.subtitle.setText(totalsText(HistoryActivity.this, i));
            h.model.setText(getString(R.string.model_and_device,
                    i.model == null || i.model.isEmpty() ? "-" : i.model,
                    i.device == null ? "" : i.device));
            h.itemView.setOnClickListener(v -> startActivity(
                    new Intent(HistoryActivity.this, InspectionActivity.class).putExtra("id", i.id)));
            h.itemView.setOnLongClickListener(v -> {
                confirmDelete(i);
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }

    private static final class Holder extends RecyclerView.ViewHolder {
        final TextView title, subtitle, model;

        Holder(View v) {
            super(v);
            title = v.findViewById(R.id.title);
            subtitle = v.findViewById(R.id.subtitle);
            model = v.findViewById(R.id.model);
        }
    }
}
