package com.eboard.defect.display;

import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.button.MaterialButtonToggleGroup;

import com.eboard.defect.LauncherActivity;
import com.eboard.defect.R;
import com.eboard.defect.common.Boards;
import com.eboard.defect.common.Detection;
import com.eboard.defect.common.ModelInfo;
import com.eboard.defect.common.Prefs;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Display mode: connect to the RealWear, import/send the model, start/stop, live view, history. */
public class DisplayActivity extends AppCompatActivity implements DisplaySession.Listener {

    private DisplaySession session;
    private Prefs prefs;
    private final ExecutorService bg = Executors.newSingleThreadExecutor();

    private View linkDot, header, cardConnection, cardModel, controls;
    private TextView linkText, modelText, countsText;
    private Button btnConnect, btnSend;
    private ImageButton btnMaximise;
    private LiveView liveView;
    private MaterialButtonToggleGroup boardToggle;
    /** Toggle button ids, in the order of Boards.KEYS */
    private static final int[] BOARD_BUTTONS = {R.id.btnBoardA, R.id.btnBoardB};

    private boolean maximised = false;

    private final ActivityResultLauncher<String[]> pickZip =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::onZipPicked);

    private final OnBackPressedCallback backMinimises = new OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
            setMaximised(false);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_display);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getOnBackPressedDispatcher().addCallback(this, backMinimises);

        session = DisplaySession.get(this);
        prefs = new Prefs(this);

        header = findViewById(R.id.header);
        linkDot = findViewById(R.id.linkDot);
        cardConnection = findViewById(R.id.cardConnection);
        cardModel = findViewById(R.id.cardModel);
        controls = findViewById(R.id.controls);
        linkText = findViewById(R.id.linkText);
        modelText = findViewById(R.id.modelText);
        countsText = findViewById(R.id.countsText);
        btnConnect = findViewById(R.id.btnConnect);
        btnSend = findViewById(R.id.btnSend);
        btnMaximise = findViewById(R.id.btnMaximise);
        liveView = findViewById(R.id.liveView);
        boardToggle = findViewById(R.id.boardToggle);
        setupBoardToggle();
        findViewById(R.id.btnHistory).setOnClickListener(v ->
                startActivity(new Intent(this, HistoryActivity.class)));
        findViewById(R.id.btnMore).setOnClickListener(this::showMoreMenu);

        btnConnect.setOnClickListener(v -> {
            if (session.link() == DisplaySession.Link.DISCONNECTED) showConnectDialog();
            else session.disconnect();
        });
        findViewById(R.id.btnImport).setOnClickListener(v -> pickZip.launch(new String[]{
                "application/zip", "application/x-zip-compressed", "application/octet-stream"}));
        btnSend.setOnClickListener(v -> sendModel());
        findViewById(R.id.btnStart).setOnClickListener(v -> start());
        findViewById(R.id.btnStop).setOnClickListener(v -> {
            if (!session.sendStop()) toast(R.string.not_connected);
        });
        findViewById(R.id.btnCapture).setOnClickListener(v -> capture());
        findViewById(R.id.btnFocus).setOnClickListener(v -> {
            if (session.sendFocus()) toast(R.string.focusing);
            else toast(R.string.not_connected);
        });
        btnMaximise.setOnClickListener(v -> setMaximised(!maximised));
        liveView.setOnClickListener(v -> setMaximised(!maximised));

        // Reconnect to the last RealWear automatically
        if (session.link() == DisplaySession.Link.DISCONNECTED && !prefs.lastHost().isEmpty()) {
            session.connect(prefs.lastHost());
        }
    }

    private void setupBoardToggle() {
        boardToggle.check(BOARD_BUTTONS[Boards.indexOf(session.selectedBoard())]);
        boardToggle.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) return;
            int idx = -1;
            for (int i = 0; i < BOARD_BUTTONS.length; i++) if (BOARD_BUTTONS[i] == checkedId) idx = i;
            if (idx < 0 || idx >= Boards.KEYS.length) return;
            String key = Boards.KEYS[idx];
            if (key.equals(session.selectedBoard())) return;
            if (!session.selectBoard(key)) {
                group.check(BOARD_BUTTONS[Boards.indexOf(session.selectedBoard())]);
                toast(R.string.stop_before_switch);
                return;
            }
            renderModel();
            updateLiveCaption();
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        session.addListener(this);
        boardToggle.check(BOARD_BUTTONS[Boards.indexOf(session.selectedBoard())]);
        renderLink();
        renderModel();
        renderCounts();
        if (session.lastFrame() != null) {
            liveView.setFrame(session.lastFrame(), session.lastDetections(), session.realWearModel());
        } else {
            liveView.clear(getString(R.string.no_video));
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        session.removeListener(this);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        bg.shutdown();
    }

    // ------------------------------------------------------------------ menu

    private void showMoreMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenuInflater().inflate(R.menu.display_menu, menu.getMenu());
        menu.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == R.id.menu_history) {
                startActivity(new Intent(this, HistoryActivity.class));
                return true;
            } else if (id == R.id.menu_settings) {
                showSettingsDialog();
                return true;
            } else if (id == R.id.menu_mode) {
                new AlertDialog.Builder(this)
                        .setTitle(R.string.change_mode)
                        .setMessage(R.string.change_mode_msg)
                        .setPositiveButton(R.string.yes_change, (d, w) -> {
                            session.disconnect();
                            prefs.setRole("");
                            startActivity(new Intent(this, LauncherActivity.class));
                            finish();
                        })
                        .setNegativeButton(R.string.cancel, null)
                        .show();
                return true;
            }
            return false;
        });
        menu.show();
    }

    // ------------------------------------------------------------------ session callbacks

    @Override
    public void onLinkChanged(DisplaySession.Link link, String detail) {
        renderLink();
        renderModel();
        if (link != DisplaySession.Link.CONNECTED) {
            liveView.clear(getString(R.string.no_video));
        }
    }

    @Override
    public void onStatus(RealWearStatus status) {
        updateLiveCaption();
        renderModel();
        renderCounts();
        renderLink();
    }

    @Override
    public void onFrame(Bitmap frame, List<Detection> dets, float fps, boolean detecting) {
        liveView.setStatus(detecting, fps, liveCaption());
        liveView.setFrame(frame, dets, session.realWearModel());
    }

    @Override
    public void onModelSending(boolean sending) {
        renderModel();
    }

    @Override
    public void onModelResult(boolean ok, String message) {
        renderModel();
        new AlertDialog.Builder(this)
                .setTitle(ok ? R.string.model_sent : R.string.model_failed)
                .setMessage(message)
                .setPositiveButton(R.string.ok, null)
                .show();
    }

    @Override
    public void onRecorderChanged() {
        renderCounts();
        // no board switching in the middle of an inspection
        boolean free = !session.recorder.isActive();
        for (int id : BOARD_BUTTONS) findViewById(id).setEnabled(free);
    }

    // ------------------------------------------------------------------ actions

    private void start() {
        if (session.link() != DisplaySession.Link.CONNECTED) {
            toast(R.string.not_connected);
            return;
        }
        RealWearStatus s = session.status();
        String sel = session.selectedBoard();
        if (session.isSendingModel()) {
            toast(R.string.wait_for_model);
            return;
        }
        if (s != null && (!s.modelReady || !sel.equals(s.board))) {
            toast(getString(R.string.realwear_needs_model, Boards.label(sel)));
            session.syncBoard();
            return;
        }
        session.sendStart();
    }

    private void capture() {
        DisplaySession.Link l = session.link();
        if (l != DisplaySession.Link.CONNECTED) {
            toast(R.string.not_connected);
            return;
        }
        if (session.recorder.capture(session.lastFrame(), session.lastDetections(), session.realWearModel())) {
            toast(R.string.captured);
        } else {
            toast(R.string.capture_needs_start);
        }
    }

    private void sendModel() {
        if (session.link() != DisplaySession.Link.CONNECTED) {
            toast(R.string.not_connected);
            return;
        }
        String sel = session.selectedBoard();
        if (session.modelStore.info(sel) == null) {
            toast(getString(R.string.import_first, Boards.label(sel)));
            return;
        }
        if (session.recorder.isActive()) {
            toast(R.string.stop_before_switch);
            return;
        }
        session.sendModel(sel);
    }

    private void onZipPicked(Uri uri) {
        if (uri == null) return;
        toast(R.string.reading_zip);
        bg.execute(() -> {
            try {
                DisplayModelStore.Parsed p = session.modelStore.parseZip(this, uri);
                runOnUiThread(() -> showImportDialog(p));
            } catch (Exception e) {
                runOnUiThread(() -> new AlertDialog.Builder(this)
                        .setTitle(R.string.import_failed)
                        .setMessage(e.getMessage())
                        .setPositiveButton(R.string.ok, null).show());
            }
        });
    }

    private void showImportDialog(DisplayModelStore.Parsed p) {
        View v = LayoutInflater.from(this).inflate(R.layout.dialog_import, null);
        EditText name = v.findViewById(R.id.editName);
        EditText classes = v.findViewById(R.id.editClasses);
        EditText size = v.findViewById(R.id.editSize);
        CheckBox gpu = v.findViewById(R.id.checkGpu);
        TextView note = v.findViewById(R.id.importNote);

        name.setText(p.info.name);
        classes.setText(String.join("\n", p.info.classes));
        size.setText(String.valueOf(p.info.imgsz));
        gpu.setChecked(p.info.useGpu);
        String info = getString(R.string.import_summary,
                (p.param.length + p.bin.length) / 1048576.0, p.info.classes.size());
        if (!p.info.subs.isEmpty()) info += "\n\n" + getString(R.string.import_subs, subsText(p.info));
        note.setText(p.note.isEmpty() ? info : info + "\n\n" + p.note);

        final String board = session.selectedBoard();
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.import_title, Boards.label(board)))
                .setView(v)
                .setPositiveButton(R.string.save_model, (d, w) -> {
                    p.info.name = name.getText().toString().trim().isEmpty()
                            ? "model" : name.getText().toString().trim();
                    p.info.classes = new ArrayList<>();
                    for (String line : classes.getText().toString().split("[\\n,]")) {
                        if (!line.trim().isEmpty()) p.info.classes.add(line.trim());
                    }
                    try {
                        p.info.imgsz = Integer.parseInt(size.getText().toString().trim());
                    } catch (NumberFormatException e) {
                        p.info.imgsz = 640;
                    }
                    p.info.useGpu = gpu.isChecked();
                    // class names may have been edited: classifiers stay on their class number
                    for (int i = p.info.subs.size() - 1; i >= 0; i--) {
                        ModelInfo.Sub sub = p.info.subs.get(i);
                        if (sub.targetId < p.info.classes.size()) {
                            sub.target = p.info.classes.get(sub.targetId);
                        } else {
                            p.info.subs.remove(i);
                            p.subParam.remove(i);
                            p.subBin.remove(i);
                        }
                    }
                    bg.execute(() -> {
                        try {
                            session.modelStore.save(board, p);
                            runOnUiThread(() -> {
                                renderModel();
                                // connected: the new model goes to the RealWear straight away
                                if (session.link() == DisplaySession.Link.CONNECTED) session.syncBoard();
                                else toast(R.string.model_saved_connect);
                            });
                        } catch (Exception e) {
                            runOnUiThread(() -> toast(getString(R.string.import_failed) + ": " + e.getMessage()));
                        }
                    });
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** "PCB Damage (3), Missing Component (5)" */
    private static String subsText(ModelInfo m) {
        StringBuilder sb = new StringBuilder();
        for (ModelInfo.Sub sub : m.subs) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(sub.target).append(" (").append(sub.classes.size()).append(')');
        }
        return sb.toString();
    }

    private void showConnectDialog() {
        View v = LayoutInflater.from(this).inflate(R.layout.dialog_connect, null);
        ListView list = v.findViewById(R.id.foundList);
        TextView searching = v.findViewById(R.id.searchingText);
        EditText ip = v.findViewById(R.id.editIp);
        ip.setText(prefs.lastHost());
        ip.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);

        List<String> names = new ArrayList<>();
        List<String> addrs = new ArrayList<>();
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, names);
        list.setAdapter(adapter);

        NsdBrowser browser = new NsdBrowser(this);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.connect_title)
                .setView(v)
                .setPositiveButton(R.string.connect, (d, w) -> {
                    String h = ip.getText().toString().trim();
                    if (!h.isEmpty()) session.connect(h);
                })
                .setNegativeButton(R.string.cancel, null)
                .create();
        dialog.setOnDismissListener(d -> browser.stop());

        list.setOnItemClickListener((parent, view, pos, id) -> {
            session.connect(addrs.get(pos));
            dialog.dismiss();
        });
        browser.start((name, address) -> {
            if (addrs.contains(address)) return;
            names.add(name + "\n" + address);
            addrs.add(address);
            adapter.notifyDataSetChanged();
            searching.setText(R.string.tap_to_connect);
        });
        dialog.show();
    }

    private void showSettingsDialog() {
        View v = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null);
        SeekBar conf = v.findViewById(R.id.seekConf);
        TextView confLabel = v.findViewById(R.id.confLabel);
        SeekBar interval = v.findViewById(R.id.seekInterval);
        TextView intervalLabel = v.findViewById(R.id.intervalLabel);
        CheckBox gpu = v.findViewById(R.id.checkGpuSetting);
        CheckBox fixed = v.findViewById(R.id.checkFixedFocus);
        CheckBox synced = v.findViewById(R.id.checkSynced);
        CheckBox centre = v.findViewById(R.id.checkCentre);
        centre.setChecked(prefs.centreArea());
        synced.setChecked(prefs.syncedView());
        SeekBar focus = v.findViewById(R.id.seekFocus);
        TextView focusLabel = v.findViewById(R.id.focusLabel);
        fixed.setChecked(prefs.fixedFocus());
        focus.setProgress(prefs.focusCm() - 10);                // range 10..100 cm
        focusLabel.setText(getString(R.string.focus_cm_label, prefs.focusCm()));
        focus.setEnabled(fixed.isChecked());
        fixed.setOnCheckedChangeListener((b, on) -> focus.setEnabled(on));
        focus.setOnSeekBarChangeListener(new SimpleSeek(p ->
                focusLabel.setText(getString(R.string.focus_cm_label, p + 10))));

        int confPct = Math.round(prefs.conf() * 100);
        conf.setProgress(confPct - 5);                       // range 5..95
        confLabel.setText(getString(R.string.conf_label, confPct));
        conf.setOnSeekBarChangeListener(new SimpleSeek(p ->
                confLabel.setText(getString(R.string.conf_label, p + 5))));

        interval.setProgress(prefs.saveIntervalSec() - 1);   // range 1..30
        intervalLabel.setText(getString(R.string.interval_label, prefs.saveIntervalSec()));
        interval.setOnSeekBarChangeListener(new SimpleSeek(p ->
                intervalLabel.setText(getString(R.string.interval_label, p + 1))));

        ModelInfo mi = session.modelStore.info(session.selectedBoard());
        gpu.setEnabled(mi != null);
        gpu.setChecked(mi == null || mi.useGpu);

        new AlertDialog.Builder(this)
                .setTitle(R.string.settings)
                .setView(v)
                .setPositiveButton(R.string.ok, (d, w) -> {
                    float c = (conf.getProgress() + 5) / 100f;
                    prefs.setConf(c);
                    prefs.setSaveIntervalSec(interval.getProgress() + 1);
                    session.sendSettings(c, prefs.iou());
                    prefs.setFixedFocus(fixed.isChecked());
                    prefs.setFocusCm(focus.getProgress() + 10);
                    prefs.setSyncedView(synced.isChecked());
                    prefs.setCentreArea(centre.isChecked());
                    session.sendCamera();
                    if (mi != null && mi.useGpu != gpu.isChecked()) {
                        mi.useGpu = gpu.isChecked();
                        try {
                            session.modelStore.saveInfo(mi);   // new id -> re-sent to the RealWear
                            session.syncBoard();
                        } catch (Exception e) {
                            toast(e.getMessage());
                        }
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    // ------------------------------------------------------------------ rendering

    private void renderLink() {
        DisplaySession.Link l = session.link();
        int color;
        String text;
        if (l == DisplaySession.Link.CONNECTED) {
            color = getColor(R.color.ebox_green);
            RealWearStatus s = session.status();
            String dev = s != null && !s.device.isEmpty() ? s.device : getString(R.string.realwear);
            text = getString(R.string.link_connected, dev, session.host());
            btnConnect.setText(R.string.disconnect);
        } else if (l == DisplaySession.Link.CONNECTING) {
            color = getColor(R.color.ebox_amber);
            text = session.linkDetail().isEmpty()
                    ? getString(R.string.link_connecting, session.host()) : session.linkDetail();
            btnConnect.setText(R.string.cancel);
        } else {
            color = getColor(R.color.ebox_muted);
            text = session.linkDetail().isEmpty() ? getString(R.string.link_disconnected) : session.linkDetail();
            btnConnect.setText(R.string.connect);
        }
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(color);
        // a soft ring around the status dot
        dot.setStroke(Math.round(3 * getResources().getDisplayMetrics().density), (color & 0x00FFFFFF) | 0x55000000);
        linkDot.setBackground(dot);
        linkText.setText(text);
    }

    private void renderModel() {
        String sel = session.selectedBoard();
        String selLabel = Boards.label(sel);
        StringBuilder sb = new StringBuilder();
        ModelInfo displayModel = session.modelStore.info(sel);
        if (displayModel == null) {
            sb.append(getString(R.string.display_no_model, selLabel));
        } else {
            sb.append(getString(R.string.display_model, displayModel.name, displayModel.classes.size(),
                    String.join(", ", displayModel.classes), displayModel.imgsz,
                    session.modelStore.sizeBytes(sel) / 1048576.0));
            if (!displayModel.subs.isEmpty()) {
                sb.append('\n').append(getString(R.string.subs_line, subsText(displayModel)));
            }
        }
        sb.append('\n');
        RealWearStatus s = session.status();
        boolean sending = session.isSendingModel();
        if (sending) {
            sb.append(getString(R.string.sending_model, selLabel));
        } else if (session.link() != DisplaySession.Link.CONNECTED || s == null) {
            sb.append(getString(R.string.realwear_unknown));
        } else if (!sel.equals(s.board) && (displayModel != null || s.boardIds.containsKey(sel))) {
            sb.append(getString(R.string.realwear_other_board, Boards.label(s.board)));
        } else if (!sel.equals(s.board)) {
            sb.append(getString(R.string.realwear_no_model, selLabel));
        } else if ("TESTING".equals(s.engine)) {
            sb.append(getString(R.string.realwear_tuning));
        } else if (s.modelReady && s.model != null) {
            sb.append(getString(R.string.realwear_model, Boards.label(s.board), s.model.name, s.engine));
            if (!s.model.bench.isEmpty()) sb.append('\n').append(getString(R.string.speed_line, s.model.bench));
        } else if (!s.error.isEmpty()) {
            sb.append(getString(R.string.realwear_model_error, s.error));
        } else {
            sb.append(getString(R.string.realwear_no_model, selLabel));
        }
        if (s != null && s.modelReady && !s.error.isEmpty()) {
            sb.append('\n').append(getString(R.string.realwear_model_error, s.error));
        }
        modelText.setText(sb.toString());
        btnSend.setEnabled(!sending);
    }

    private void renderCounts() {
        InspectionRecorder r = session.recorder;
        if (!r.isActive()) {
            countsText.setText(R.string.not_recording);
            return;
        }
        StringBuilder sb = new StringBuilder(getString(R.string.recording, r.savedCount()));
        for (Map.Entry<String, Integer> e : r.totals().entrySet()) {
            sb.append("  ·  ").append(e.getKey()).append(' ').append(e.getValue());
        }
        countsText.setText(sb.toString());
    }

    // ------------------------------------------------------------------ maximise / minimise

    private void setMaximised(boolean on) {
        maximised = on;
        backMinimises.setEnabled(on);
        int vis = on ? View.GONE : View.VISIBLE;
        header.setVisibility(vis);
        cardConnection.setVisibility(vis);
        cardModel.setVisibility(vis);
        countsText.setVisibility(vis);
        btnMaximise.setImageResource(on ? R.drawable.ic_fullscreen_exit : R.drawable.ic_fullscreen);

        WindowInsetsControllerCompat ctl = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (on) {
            ctl.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            ctl.hide(WindowInsetsCompat.Type.systemBars());
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        } else {
            ctl.show(WindowInsetsCompat.Type.systemBars());
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        }
        // keep Start / Stop / Capture reachable in both modes
        controls.setVisibility(View.VISIBLE);
    }

    // ------------------------------------------------------------------ helpers

    /** e.g. "BOARD A · boardA_v1" for the live view's bottom-left readout. */
    private String liveCaption() {
        RealWearStatus s = session.status();
        String board = s != null ? s.board : session.selectedBoard();
        String text = Boards.label(board).toUpperCase(java.util.Locale.US);
        if (s != null && s.model != null) text += " · " + s.model.name;
        return text;
    }

    private void updateLiveCaption() {
        RealWearStatus s = session.status();
        liveView.setStatus(s != null && s.running, 0f, liveCaption());
    }

    private void toast(int res) {
        Toast.makeText(this, res, Toast.LENGTH_SHORT).show();
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private static final class SimpleSeek implements SeekBar.OnSeekBarChangeListener {
        interface OnChange { void run(int progress); }
        private final OnChange onChange;
        SimpleSeek(OnChange c) { onChange = c; }
        @Override public void onProgressChanged(SeekBar s, int p, boolean user) { onChange.run(p); }
        @Override public void onStartTrackingTouch(SeekBar s) { }
        @Override public void onStopTrackingTouch(SeekBar s) { }
    }
}
