package com.eboard.defect.realwear;

import android.util.Log;

import com.eboard.defect.common.Protocol;

import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;
import org.json.JSONObject;

import java.net.InetSocketAddress;
import java.nio.ByteBuffer;

/** WebSocket server running on the RealWear. The display connects to it. */
final class RealWearServer extends WebSocketServer {
    private static final String TAG = "RealWearServer";

    interface Listener {
        void onClientsChanged(int count);
        void onCommand(WebSocket from, JSONObject msg);
        void onModelReceived(WebSocket from, Protocol.Binary msg);
    }

    private final Listener listener;

    RealWearServer(int port, Listener listener) {
        super(new InetSocketAddress(port));
        this.listener = listener;
        setReuseAddr(true);
        setConnectionLostTimeout(15);
    }

    int clientCount() {
        return getConnections().size();
    }

    /** True if at least one display is ready for another frame (nothing still queued for it). */
    boolean wantsFrame() {
        for (WebSocket c : getConnections()) {
            if (c.isOpen() && !c.hasBufferedData()) return true;
        }
        return false;
    }

    /** Sends a frame only to displays that have received the previous one, so slow Wi-Fi never piles up. */
    void sendFrame(ByteBuffer frame) {
        byte[] bytes = new byte[frame.remaining()];
        frame.get(bytes);
        for (WebSocket c : getConnections()) {
            if (c.isOpen() && !c.hasBufferedData()) {
                try {
                    c.send(bytes);
                } catch (Exception e) {
                    Log.w(TAG, "frame send failed", e);
                }
            }
        }
    }

    void sendText(String text) {
        try {
            broadcast(text);
        } catch (Exception e) {
            Log.w(TAG, "broadcast failed", e);
        }
    }

    @Override
    public void onOpen(WebSocket conn, ClientHandshake handshake) {
        Log.i(TAG, "display connected: " + conn.getRemoteSocketAddress());
        listener.onClientsChanged(clientCount());
    }

    @Override
    public void onClose(WebSocket conn, int code, String reason, boolean remote) {
        Log.i(TAG, "display disconnected: " + reason);
        listener.onClientsChanged(clientCount());
    }

    @Override
    public void onMessage(WebSocket conn, String message) {
        try {
            listener.onCommand(conn, new JSONObject(message));
        } catch (Exception e) {
            Log.w(TAG, "bad command: " + message, e);
        }
    }

    @Override
    public void onMessage(WebSocket conn, ByteBuffer message) {
        try {
            Protocol.Binary b = Protocol.unpack(message);
            if (b.type == Protocol.BIN_MODEL) listener.onModelReceived(conn, b);
        } catch (Exception e) {
            Log.w(TAG, "bad binary message", e);
        }
    }

    @Override
    public void onError(WebSocket conn, Exception ex) {
        Log.e(TAG, "server error", ex);
    }

    @Override
    public void onStart() {
        Log.i(TAG, "server listening on port " + getPort());
    }
}
