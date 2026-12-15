package com.eboard.defect.display;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import com.eboard.defect.common.Boards;
import com.eboard.defect.common.Files2;
import com.eboard.defect.common.ModelInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Reads the NCNN model .zip exported by the training platform and keeps it on the display.
 *
 * Accepted zips (from the platform's Models page):
 *   - "Android package":  model/detection.param, .bin, .txt  (+ README files)
 *   - single export:      <name>.param, <name>.bin, <name>.txt (+ <name>.pt, README.txt)
 * The .txt holds the class names, one per line. If it is missing, the class list in
 * README.txt is used.
 *
 * An Android package may also hold sub-category classifiers (one per defect class), listed in
 * model/models.json (or described by README_classify_*.txt). They are kept with the board's
 * model and sent to the RealWear with it.
 */
public final class DisplayModelStore {
    private static final Pattern INPUT_SIZE = Pattern.compile("Input size\\s*:\\s*(\\d+)");
    private static final Pattern CLASSES = Pattern.compile("Classes\\s*\\(\\d+\\)\\s*:\\s*(.+)");
    private static final Pattern CLASSIFIER_README = Pattern.compile("Model\\s*:\\s*classification");
    private static final Pattern README_FILES = Pattern.compile("Files\\s*:\\s*(\\S+)\\.param");
    private static final Pattern README_TARGET = Pattern.compile("detected \"([^\"]+)\"");

    /** phone_models/A/..., phone_models/B/... (folder name kept so existing models still load) */
    private final File root;

    DisplayModelStore(Context ctx) {
        root = new File(ctx.getFilesDir(), "phone_models");
        // Older versions kept a single model in files/phone_model -> it becomes Board A's
        File old = new File(ctx.getFilesDir(), "phone_model");
        if (old.isDirectory() && !dir(Boards.KEYS[0]).exists()) {
            //noinspection ResultOfMethodCallIgnored
            root.mkdirs();
            //noinspection ResultOfMethodCallIgnored
            old.renameTo(dir(Boards.KEYS[0]));
        }
    }

    private File dir(String board) {
        return new File(root, board);
    }

    /** What was found in the zip, before the user confirms it. */
    public static final class Parsed {
        public ModelInfo info;
        public byte[] param, bin;
        public String note = "";
        /** Classifier files, in the same order as info.subs. */
        public List<byte[]> subParam = new ArrayList<>(), subBin = new ArrayList<>();
    }

    /** A model saved on the display. */
    public static final class Stored {
        public ModelInfo info;
        public byte[] param, bin;
        /** Classifier files, in the same order as info.subs. */
        public List<byte[]> subParam = new ArrayList<>(), subBin = new ArrayList<>();
    }

    private static final class Group {
        byte[] param, bin, txt;
    }

    public Parsed parseZip(Context ctx, Uri uri) throws IOException {
        Map<String, Group> groups = new LinkedHashMap<>();
        List<String> readmes = new ArrayList<>();
        String manifest = null;

        try (InputStream raw = ctx.getContentResolver().openInputStream(uri)) {
            if (raw == null) throw new IOException("cannot open the file");
            try (ZipInputStream zin = new ZipInputStream(raw)) {
                ZipEntry e;
                while ((e = zin.getNextEntry()) != null) {
                    if (e.isDirectory()) continue;
                    String path = e.getName().replace('\\', '/');
                    String file = path.substring(path.lastIndexOf('/') + 1);
                    String lower = file.toLowerCase(Locale.US);
                    int dot = file.lastIndexOf('.');
                    if (dot <= 0) continue;
                    String base = file.substring(0, dot);
                    String ext = lower.substring(dot + 1);

                    if (lower.equals("models.json")) {
                        manifest = new String(Files2.readAll(zin), StandardCharsets.UTF_8);
                        continue;
                    }
                    if (lower.startsWith("readme")) {
                        readmes.add(new String(Files2.readAll(zin), StandardCharsets.UTF_8));
                        continue;
                    }
                    if (!ext.equals("param") && !ext.equals("bin") && !ext.equals("txt")) continue;
                    Group g = groups.get(base);
                    if (g == null) {
                        g = new Group();
                        groups.put(base, g);
                    }
                    byte[] data = Files2.readAll(zin);
                    if (ext.equals("param")) g.param = data;
                    else if (ext.equals("bin")) g.bin = data;
                    else g.txt = data;
                }
            }
        }

        // Pick the detection model (the Android package may also contain a classifier)
        String chosen = null;
        for (String k : groups.keySet()) {
            Group g = groups.get(k);
            if (g.param != null && g.bin != null && k.toLowerCase(Locale.US).contains("detect")) {
                chosen = k;
                break;
            }
        }
        if (chosen == null) {
            for (String k : groups.keySet()) {
                Group g = groups.get(k);
                String lk = k.toLowerCase(Locale.US);
                if (g.param != null && g.bin != null && !lk.contains("classif") && !lk.contains("cls")) {
                    chosen = k;
                    break;
                }
            }
        }
        if (chosen == null) {
            throw new IOException("No .param + .bin pair found in this zip. "
                    + "Use the zip from the training platform's Models page.");
        }
        Group g = groups.get(chosen);

        Parsed p = new Parsed();
        p.param = g.param;
        p.bin = g.bin;
        p.info = new ModelInfo();
        p.info.name = displayName(ctx, uri);

        if (g.txt != null) {
            for (String line : new String(g.txt, StandardCharsets.UTF_8).split("\\r?\\n")) {
                String s = line.trim();
                if (!s.isEmpty() && !s.startsWith("#")) p.info.classes.add(s);
            }
        }

        // README: input size, and class names when there is no .txt
        for (String r : readmes) {
            if (CLASSIFIER_README.matcher(r).find()) {
                continue;   // the classifier's readme in an Android package
            }
            Matcher m = INPUT_SIZE.matcher(r);
            if (m.find()) p.info.imgsz = Integer.parseInt(m.group(1));
            if (p.info.classes.isEmpty()) {
                Matcher c = CLASSES.matcher(r);
                if (c.find()) {
                    for (String s : c.group(1).split(",")) {
                        if (!s.trim().isEmpty()) p.info.classes.add(s.trim());
                    }
                }
            }
        }
        if (p.info.classes.isEmpty()) {
            p.note = "No class names were found in the zip - please type them, in training order.";
        } else {
            parseSubs(groups, manifest, readmes, p);
        }
        return p;
    }

    /** Finds the sub-category classifiers in the zip (models.json first, else the READMEs). */
    private static void parseSubs(Map<String, Group> groups, String manifest, List<String> readmes,
                                  Parsed p) {
        List<String> problems = new ArrayList<>();
        if (manifest != null) {
            try {
                JSONObject mj = new JSONObject(manifest);
                p.info.unknownThresh = (float) mj.optDouble("unknown_thresh", 0.7);
                p.info.cropPad = (float) mj.optDouble("crop_pad", 0.05);
                JSONArray cs = mj.optJSONArray("classifiers");
                for (int i = 0; cs != null && i < cs.length(); i++) {
                    JSONObject c = cs.getJSONObject(i);
                    List<String> names = new ArrayList<>();
                    JSONArray cn = c.optJSONArray("classes");
                    for (int k = 0; cn != null && k < cn.length(); k++) names.add(cn.getString(k));
                    addSub(groups, p, stem(c.optString("param", "")), c.optString("target", ""),
                            c.optInt("target_id", -1), c.optInt("input_size", 256), names, problems);
                }
            } catch (Exception e) {
                problems.add("models.json could not be read (" + e.getMessage() + ")");
            }
        } else {
            for (String r : readmes) {
                if (!CLASSIFIER_README.matcher(r).find()) continue;
                Matcher f = README_FILES.matcher(r), t = README_TARGET.matcher(r);
                if (!f.find() || !t.find()) continue;
                Matcher sz = INPUT_SIZE.matcher(r);
                List<String> names = new ArrayList<>();
                Matcher c = CLASSES.matcher(r);
                if (c.find()) for (String n : c.group(1).split(",")) if (!n.trim().isEmpty()) names.add(n.trim());
                addSub(groups, p, f.group(1), t.group(1), -1,
                        sz.find() ? Integer.parseInt(sz.group(1)) : 256, names, problems);
            }
        }
        if (!problems.isEmpty()) {
            p.note = (p.note.isEmpty() ? "" : p.note + "\n") + "Skipped: " + String.join("; ", problems);
        }
    }

    private static void addSub(Map<String, Group> groups, Parsed p, String stem, String target,
                               int targetId, int size, List<String> names, List<String> problems) {
        Group g = groups.get(stem);
        if (g == null || g.param == null || g.bin == null) {
            problems.add("files of the \"" + target + "\" classifier are missing");
            return;
        }
        // match the target by name (safest), else by the index given in the package
        int id = -1;
        for (int i = 0; i < p.info.classes.size(); i++) {
            if (p.info.classes.get(i).equalsIgnoreCase(target.trim())) id = i;
        }
        if (id < 0) id = targetId;
        if (id < 0 || id >= p.info.classes.size()) {
            problems.add("the detection model has no class \"" + target + "\"");
            return;
        }
        if (g.txt != null) {   // the .txt next to the classifier is the most direct source of names
            List<String> fromTxt = new ArrayList<>();
            for (String line : new String(g.txt, StandardCharsets.UTF_8).split("\\r?\\n")) {
                if (!line.trim().isEmpty()) fromTxt.add(line.trim());
            }
            if (!fromTxt.isEmpty()) names = fromTxt;
        }
        if (names.isEmpty()) {
            problems.add("no sub-category names for \"" + target + "\"");
            return;
        }
        // one classifier per detection class: a later one replaces an earlier one
        for (int i = 0; i < p.info.subs.size(); i++) {
            if (p.info.subs.get(i).targetId == id) {
                p.info.subs.remove(i);
                p.subParam.remove(i);
                p.subBin.remove(i);
                break;
            }
        }
        ModelInfo.Sub s = new ModelInfo.Sub();
        s.target = p.info.classes.get(id);
        s.targetId = id;
        s.size = size > 0 ? size : 256;
        s.classes = new ArrayList<>(names);
        p.info.subs.add(s);
        p.subParam.add(g.param);
        p.subBin.add(g.bin);
    }

    private static String stem(String file) {
        String f = file.replace('\\', '/');
        f = f.substring(f.lastIndexOf('/') + 1);
        int dot = f.lastIndexOf('.');
        return dot > 0 ? f.substring(0, dot) : f;
    }

    /** Saves an imported model as the given board's model. */
    public void save(String board, Parsed p) throws IOException {
        File dir = dir(board);
        p.info.board = board;
        p.info.id = newId(p.param.length + p.bin.length);
        Files2.deleteRecursive(dir);
        Files2.write(new File(dir, "detection.param"), p.param);
        Files2.write(new File(dir, "detection.bin"), p.bin);
        for (int i = 0; i < p.info.subs.size(); i++) {
            String st = p.info.subs.get(i).fileStem();
            Files2.write(new File(dir, st + ".param"), p.subParam.get(i));
            Files2.write(new File(dir, st + ".bin"), p.subBin.get(i));
        }
        Files2.writeText(new File(dir, "model.json"), p.info.toJson().toString());
    }

    /** Saves just the settings (e.g. GPU on/off) of a stored model; the RealWear will get it again. */
    public void saveInfo(ModelInfo info) throws IOException {
        info.id = newId(sizeBytes(info.board));
        Files2.writeText(new File(dir(info.board), "model.json"), info.toJson().toString());
    }

    public ModelInfo info(String board) {
        try {
            File f = new File(dir(board), "model.json");
            if (!f.exists()) return null;
            ModelInfo m = ModelInfo.fromJson(new JSONObject(Files2.readText(f)));
            m.board = board;
            if (m.id.isEmpty()) m.id = "legacy-" + sizeBytes(board);
            return m;
        } catch (Exception e) {
            return null;
        }
    }

    public Stored load(String board) throws IOException {
        ModelInfo info = info(board);
        if (info == null) return null;
        Stored s = new Stored();
        s.info = info;
        s.param = Files2.read(new File(dir(board), "detection.param"));
        s.bin = Files2.read(new File(dir(board), "detection.bin"));
        for (ModelInfo.Sub sub : info.subs) {
            s.subParam.add(Files2.read(new File(dir(board), sub.fileStem() + ".param")));
            s.subBin.add(Files2.read(new File(dir(board), sub.fileStem() + ".bin")));
        }
        return s;
    }

    /** Size of the board's model files (detection + classifiers). */
    public long sizeBytes(String board) {
        long n = 0;
        File[] fs = dir(board).listFiles();
        if (fs != null) {
            for (File f : fs) {
                String name = f.getName();
                if (name.endsWith(".param") || name.endsWith(".bin")) n += f.length();
            }
        }
        return n;
    }

    private static String newId(long size) {
        return Long.toString(System.currentTimeMillis(), 36) + "-" + size;
    }

    private static String displayName(Context ctx, Uri uri) {
        String name = null;
        try (Cursor c = ctx.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (Exception ignored) {
            // fall back below
        }
        if (name == null) name = "model";
        if (name.toLowerCase(Locale.US).endsWith(".zip")) name = name.substring(0, name.length() - 4);
        return name;
    }
}
