package com.eboard.defect.realwear;

import android.content.Context;

import com.eboard.defect.common.Boards;
import com.eboard.defect.common.Files2;
import com.eboard.defect.common.ModelInfo;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;

/**
 * Keeps one model per board in the app's private storage:
 *   files/models/A/detection.param, detection.bin, detection.txt, model.json
 *                  cls_<class>.param, cls_<class>.bin  (sub-category classifiers, if any)
 *   files/models/B/...
 */
final class RealWearModelStore {
    private final File root;
    private final File incoming;

    RealWearModelStore(Context ctx) {
        root = new File(ctx.getFilesDir(), "models");
        incoming = new File(ctx.getFilesDir(), "model_incoming");
        // Older versions kept a single model in files/model -> it becomes Board A's
        File old = new File(ctx.getFilesDir(), "model");
        File a = dir(Boards.KEYS[0]);
        if (old.isDirectory() && !a.exists()) {
            //noinspection ResultOfMethodCallIgnored
            root.mkdirs();
            //noinspection ResultOfMethodCallIgnored
            old.renameTo(a);
        }
    }

    private File dir(String board) { return new File(root, board); }

    File param(String board) { return new File(dir(board), "detection.param"); }
    File bin(String board) { return new File(dir(board), "detection.bin"); }

    File subParam(String board, ModelInfo.Sub s) { return new File(dir(board), s.fileStem() + ".param"); }
    File subBin(String board, ModelInfo.Sub s) { return new File(dir(board), s.fileStem() + ".bin"); }

    File incomingParam() { return new File(incoming, "detection.param"); }
    File incomingBin() { return new File(incoming, "detection.bin"); }

    /** The stored model of a board, or null if none (or incomplete). */
    ModelInfo load(String board) {
        try {
            File json = new File(dir(board), "model.json");
            if (!json.exists() || !param(board).exists() || !bin(board).exists()) return null;
            ModelInfo m = ModelInfo.fromJson(new JSONObject(Files2.readText(json)));
            m.board = board;
            return m;
        } catch (Exception e) {
            return null;
        }
    }

    /** Updates just the settings of a stored model (e.g. GPU off after a GPU failure). */
    void saveInfo(String board, ModelInfo info) {
        try {
            Files2.writeText(new File(dir(board), "model.json"), info.toJson().toString());
        } catch (IOException ignored) {
            // keeps working this session; it is retried with the GPU after a restart
        }
    }

    /**
     * Writes a newly received model next to the current one, without replacing it yet.
     * offs / lens: detection .param, .bin, then .param, .bin of each classifier in info.subs order.
     */
    void writeIncoming(ModelInfo info, byte[] data, int[] offs, int[] lens) throws IOException {
        Files2.deleteRecursive(incoming);
        Files2.write(incomingParam(), data, offs[0], lens[0]);
        Files2.write(incomingBin(), data, offs[1], lens[1]);
        for (int i = 0; i < info.subs.size(); i++) {
            String st = info.subs.get(i).fileStem();
            Files2.write(new File(incoming, st + ".param"), data, offs[2 + 2 * i], lens[2 + 2 * i]);
            Files2.write(new File(incoming, st + ".bin"), data, offs[3 + 2 * i], lens[3 + 2 * i]);
        }
        Files2.writeText(new File(incoming, "detection.txt"), String.join("\n", info.classes) + "\n");
        Files2.writeText(new File(incoming, "model.json"), info.toJson().toString());
    }

    /** The incoming model loaded fine: make it the board's current one. */
    void commitIncoming(String board) throws IOException {
        File d = dir(board);
        Files2.deleteRecursive(d);
        if (!root.exists() && !root.mkdirs()) throw new IOException("could not create " + root);
        if (!incoming.renameTo(d)) throw new IOException("could not save the model");
    }

    void discardIncoming() {
        Files2.deleteRecursive(incoming);
    }
}
