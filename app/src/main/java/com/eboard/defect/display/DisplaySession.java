package com.eboard.defect.display;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.eboard.defect.common.Boards;
import com.eboard.defect.common.Detection;
import com.eboard.defect.common.ModelInfo;
import com.eboard.defect.common.Prefs;
import com.eboard.defect.common.Protocol;

import org.java_websocket.client.WebSocketClient;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.handshake.ServerHandshake;
import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Everything the display keeps while the app is open: the link to the RealWear, the latest
 * status and video frame, and the inspection recorder. A single instance lives as long as
 * the app process, so rotating the screen or opening History does not drop the connection.
 */
public final class DisplaySession {
    private static final String TAG = "DisplaySession";
    private static final long RECONNECT_MS = 3000;

    public enum Link { DISCONNECTED, CONNECTING, CONNECTED }

    /** All callbacks arrive on the main thread. */
    public interface Listener {
        default void onLinkChanged(Link link, String detail) {}
        default void onStatus(RealWearStatus status) {}
        default void onFrame(Bitmap frame, List<Detection> dets, float fps, boolean detecting) {}
        default void onModelResult(boolean ok, String message) {}
        default void onRecorderChanged() {}
        /** Sending a model started (true) or ended (false). */
        default void onModelSending(boolean sending) {}
    }

    private static DisplaySession instance;

    public static synchronized DisplaySession get(Context ctx) {
        if (instance == null) instance = new DisplaySession(ctx.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    public final DisplayModelStore modelStore;
    public final InspectionRecorder recorder;

    private Client client;
    private String host = "";
    private boolean wantConnected = false;
    private Link link = Link.DISCONNECTED;
    private String linkDetail = "";
    private RealWearStatus status;
    private Bitmap lastFrame;
    private List<Detection> lastDets = Collections.emptyList();
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private boolean sendingModel = false;
    /** A model id the RealWear failed to load: not re-sent automatically (Send to RealWear still works). */
    private String failedId = "";

    private DisplaySession(Context app) {
        this.app = app;
        modelStore = new DisplayModelStore(app);
        recorder = new InspectionRecorder(app, () -> {
            for (Listener l : listeners) l.onRecorderChanged();
        });
    }

    public void addListener(Listener l) { listeners.add(l); }
    public void removeListener(Listener l) { listeners.remove(l); }

    public Link link() { return link; }
    public String linkDetail() { return linkDetail; }
    public String host() { return host; }
    public RealWearStatus status() { return status; }
    public Bitmap lastFrame() { return lastFrame; }
    public List<Detection> lastDetections() { return lastDets; }

    /** The model the RealWear is running, for class names. */
    public ModelInfo realWearModel() {
        return status != null ? status.model : null;
    }

    public boolean isSendingModel() { return sendingModel; }

    // ------------------------------------------------------------------ boards

    public String selectedBoard() {
        return new Prefs(app).board();
    }

    /** Chooses Board A / B. Refused (returns false) while an inspection is running. */
    public boolean selectBoard(String board) {
        if (!Boards.isValid(board)) return false;
        if (recorder.isActive()) return false;
        new Prefs(app).setBoard(board);
        failedId = "";
        syncBoard();
        return true;
    }

    /**
     * Makes the RealWear run the selected board's model: switches it if the RealWear already
     * has the right copy, otherwise sends the display's model for that board.
     */
    public void syncBoard() {
        RealWearStatus s = status;
        // never swap models in the middle of an inspection; it syncs after STOP
        if (link != Link.CONNECTED || s == null || sendingModel || s.running) return;
        String sel = selectedBoard();
        ModelInfo mine = modelStore.info(sel);
        String theirs = s.boardIds.get(sel);
        if (mine != null && !mine.id.equals(theirs) && !mine.id.equals(failedId)) {
            sendModel(sel);                    // missing or outdated on the RealWear
            return;
        }
        if (!sel.equals(s.board) && theirs != null) {
            try {
                JSONObject o = Protocol.obj("select_board");
                o.put("board", sel);
                send(o.toString());
            } catch (Exception ignored) {
                // put with a String never fails
            }
        }
    }

    // ------------------------------------------------------------------ connection

    /** host is an IP like 192.168.43.20, optionally with :port */
    public void connect(String host) {
        // tolerate what people paste: spaces, "ws://", a trailing ":" or "/"
        String h = host.replaceAll("\\s+", "").replaceFirst("^(?i)wss?://", "");
        while (h.endsWith(":") || h.endsWith("/")) h = h.substring(0, h.length() - 1);
        this.host = h;
        new Prefs(app).setLastHost(this.host);
        wantConnected = true;
        openClient();
    }

    public void disconnect() {
        wantConnected = false;
        main.removeCallbacks(reconnect);
        Client c = client;
        client = null;
        if (c != null) c.close();
        status = null;
        setLink(Link.DISCONNECTED, "");
        recorder.onRealWearStopped();
    }

    private final Runnable reconnect = () -> {
        if (wantConnected && link != Link.CONNECTED) openClient();
    };

    private void openClient() {
        main.removeCallbacks(reconnect);
        Client old = client;
        client = null;
        if (old != null) old.close();
        Client c;
        try {
            String h = host;
            int port = Protocol.PORT;
            int colon = h.lastIndexOf(':');
            if (colon > 0) {
                port = Integer.parseInt(h.substring(colon + 1));
                h = h.substring(0, colon);
            }
            if (h.isEmpty()) throw new IllegalArgumentException("empty");
            c = new Client(new URI("ws://" + h + ":" + port));
            c.setConnectionLostTimeout(10);
        } catch (Exception e) {
            Log.w(TAG, "bad address '" + host + "'", e);
            setLink(Link.DISCONNECTED, "Bad address \"" + host + "\" - type only the numbers, e.g. 10.0.2.2");
            wantConnected = false;
            return;
        }
        client = c;
        lastError = "";
        setLink(Link.CONNECTING, "");
        try {
            c.connect();
        } catch (Exception e) {
            Log.e(TAG, "connect failed", e);
            client = null;
            setLink(Link.DISCONNECTED, "Could not start the connection: " + e);
            wantConnected = false;
        }
    }

    private void setLink(Link l, String detail) {
        link = l;
        linkDetail = detail;
        for (Listener x : listeners) x.onLinkChanged(l, detail);
    }

    public boolean send(String text) {
        Client c = client;
        if (c == null || !c.isOpen()) return false;
        try {
            c.send(text);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public boolean sendFocus() { return send(Protocol.text("focus")); }

    /** Sends the display's focus settings to the RealWear. */
    public void sendCamera() {
        try {
            Prefs p = new Prefs(app);
            JSONObject o = Protocol.obj("camera");
            o.put("fixed_focus", p.fixedFocus());
            o.put("focus_cm", p.focusCm());
            o.put("synced_view", p.syncedView());
            o.put("centre_area", p.centreArea());
            send(o.toString());
        } catch (Exception ignored) {
            // put with simple values never fails
        }
    }

    public boolean sendStart() { return send(Protocol.text("start")); }
    public boolean sendStop() { return send(Protocol.text("stop")); }

    public void sendSettings(float conf, float iou) {
        try {
            JSONObject o = Protocol.obj("settings");
            o.put("conf", conf);
            o.put("iou", iou);
            send(o.toString());
        } catch (Exception ignored) {
            // put with numbers never fails
        }
    }

    /**
     * Sends a board's stored model to the RealWear in the background. The result arrives as
     * onModelResult (from the RealWear, or with the reason it could not be sent).
     */
    public void sendModel(String board) {
        if (sendingModel) return;
        Client c = client;
        if (c == null || !c.isOpen()) {
            for (Listener l : listeners) l.onModelResult(false, "Not connected to the RealWear");
            return;
        }
        setSending(true);
        sender.execute(() -> {
            String err = null;
            try {
                DisplayModelStore.Stored m = modelStore.load(board);
                if (m == null) {
                    err = "Import a model for " + Boards.label(board) + " first";
                } else {
                    JSONObject h = m.info.toJson();
                    h.put("param_len", m.param.length);
                    h.put("bin_len", m.bin.length);
                    // classifiers follow the detection files: .param, .bin of each, in info.subs order
                    org.json.JSONArray lens = new org.json.JSONArray();
                    java.util.List<byte[]> parts = new java.util.ArrayList<>();
                    parts.add(m.param);
                    parts.add(m.bin);
                    for (int i = 0; i < m.info.subs.size(); i++) {
                        lens.put(new org.json.JSONArray().put(m.subParam.get(i).length).put(m.subBin.get(i).length));
                        parts.add(m.subParam.get(i));
                        parts.add(m.subBin.get(i));
                    }
                    h.put("subs_len", lens);
                    c.send(Protocol.pack(Protocol.BIN_MODEL, h, parts.toArray(new byte[0][])));
                }
            } catch (OutOfMemoryError e) {
                err = "Model is too large to send";
            } catch (Exception e) {
                err = "Could not send the model: " + e.getMessage();
            }
            if (err != null) {
                final String msg = err;
                main.post(() -> {
                    setSending(false);
                    for (Listener l : listeners) l.onModelResult(false, msg);
                });
            }
            // on success, sending ends when the RealWear's model_result arrives
        });
    }

    private void setSending(boolean on) {
        sendingModel = on;
        for (Listener l : listeners) l.onModelSending(on);
    }

    // ------------------------------------------------------------------ incoming

    private void handleText(String text) {
        try {
            JSONObject o = new JSONObject(text);
            String type = o.optString("type");
            if ("status".equals(type)) {
                RealWearStatus s = RealWearStatus.fromJson(o);
                main.post(() -> {
                    status = s;
                    if (s.running) recorder.onRealWearRunning(s);
                    else recorder.onRealWearStopped();
                    for (Listener l : listeners) l.onStatus(s);
                    syncBoard();
                });
            } else if ("model_result".equals(type)) {
                boolean ok = o.optBoolean("ok");
                String msg = o.optString("message");
                main.post(() -> {
                    if (!ok) {
                        ModelInfo mine = modelStore.info(selectedBoard());
                        failedId = mine != null ? mine.id : "";
                    }
                    setSending(false);
                    for (Listener l : listeners) l.onModelResult(ok, msg);
                    syncBoard();
                });
            }
        } catch (Exception e) {
            Log.w(TAG, "bad text message", e);
        }
    }

    /** Runs on the WebSocket thread, so JPEG decoding does not block the screen. */
    private void handleBinary(ByteBuffer buf) {
        try {
            Protocol.Binary b = Protocol.unpack(buf);
            if (b.type != Protocol.BIN_FRAME) return;
            Bitmap bmp = BitmapFactory.decodeByteArray(b.data, b.payloadOffset, b.payloadLength);
            if (bmp == null) return;
            JSONArray arr = b.header.optJSONArray("boxes");
            List<Detection> dets = new ArrayList<>();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) dets.add(Detection.fromJson(arr.getJSONArray(i)));
            }
            float fps = (float) b.header.optDouble("fps", 0);
            boolean detecting = b.header.optBoolean("detecting");
            main.post(() -> {
                lastFrame = bmp;
                lastDets = dets;
                if (detecting) recorder.onFrame(bmp, dets, realWearModel());
                for (Listener l : listeners) l.onFrame(bmp, dets, fps, detecting);
            });
        } catch (Exception e) {
            Log.w(TAG, "bad frame", e);
        }
    }

    /** Why the last connection attempt failed, in plain words. */
    private volatile String lastError = "";

    private static String describe(Exception ex) {
        String m = String.valueOf(ex.getMessage());
        String t = ex.getClass().getSimpleName();
        if (m.contains("ECONNREFUSED") || m.contains("refused"))
            return "nothing is listening there - is the app open on the RealWear in RealWear mode? (and the adb forward done?)";
        if (t.contains("Timeout") || m.contains("timed out") || m.contains("ETIMEDOUT"))
            return "no answer - wrong IP, or the Wi-Fi blocks device-to-device traffic";
        if (m.contains("EHOSTUNREACH") || m.contains("ENETUNREACH") || m.contains("unreachable"))
            return "network unreachable - is the device on the same Wi-Fi?";
        if (t.contains("UnknownHost")) return "unknown address";
        return t + ": " + m;
    }

    private final class Client extends WebSocketClient {
        private volatile boolean opened = false;

        Client(URI uri) {
            super(uri, new Draft_6455(), null, 5000);   // give up connecting after 5 s
        }

        @Override
        public void onOpen(ServerHandshake handshake) {
            opened = true;
            main.post(() -> {
                if (client != this) return;
                setLink(Link.CONNECTED, host);
                send(Protocol.text("hello"));
                Prefs p = new Prefs(app);
                sendSettings(p.conf(), p.iou());
                sendCamera();
            });
        }

        @Override
        public void onMessage(String message) {
            if (client == this) handleText(message);
        }

        @Override
        public void onMessage(ByteBuffer bytes) {
            if (client == this) handleBinary(bytes);
        }

        @Override
        public void onClose(int code, String reason, boolean remote) {
            main.post(() -> {
                if (client != this) return;
                status = null;
                recorder.onRealWearStopped();
                if (sendingModel) setSending(false);
                if (wantConnected) {
                    String why = lastError.isEmpty() ? "" : " - " + lastError;
                    setLink(Link.CONNECTING, (opened ? "Lost connection to " : "Can't reach ")
                            + host + why + " (retrying)");
                    main.postDelayed(reconnect, RECONNECT_MS);
                } else {
                    setLink(Link.DISCONNECTED, "");
                }
            });
        }

        @Override
        public void onError(Exception ex) {
            Log.w(TAG, "link error: " + ex);
            lastError = describe(ex);
            // onClose follows and handles reconnecting
        }
    }
}
