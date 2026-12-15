package com.eboard.defect.common;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Messages between the display and the RealWear, sent over a WebSocket.
 *
 * Text messages are JSON with a "type" field:
 *   display   -> RealWear : start, stop, settings {conf, iou}
 *   RealWear -> display   : status {...}, model_result {ok, message}
 *
 * Binary messages are: [1 byte type][4 byte header length][JSON header][payload]
 *   FRAME (RealWear -> display) : header {w, h, ms, fps, boxes:[[x1,y1,x2,y2,score,label]...]}, payload = JPEG
 *   MODEL (display -> RealWear) : header = ModelInfo + {param_len, bin_len, subs_len: [[param, bin], ...]},
 *                                 payload = .param + .bin bytes, then each classifier's .param + .bin
 */
public final class Protocol {
    public static final int PORT = 8765;
    public static final String NSD_TYPE = "_eboxdetect._tcp.";

    public static final byte BIN_FRAME = 1;
    public static final byte BIN_MODEL = 2;

    private Protocol() {}

    public static String text(String type) {
        return obj(type).toString();
    }

    public static JSONObject obj(String type) {
        JSONObject o = new JSONObject();
        try {
            o.put("type", type);
        } catch (JSONException ignored) {
            // cannot happen
        }
        return o;
    }

    public static ByteBuffer pack(byte type, JSONObject header, byte[]... payloads) {
        byte[] h = header.toString().getBytes(StandardCharsets.UTF_8);
        int len = 1 + 4 + h.length;
        for (byte[] p : payloads) len += p.length;
        ByteBuffer b = ByteBuffer.allocate(len);
        b.put(type).putInt(h.length).put(h);
        for (byte[] p : payloads) b.put(p);
        b.flip();
        return b;
    }

    /** A decoded binary message. The payload is the bytes after the header. */
    public static final class Binary {
        public final byte type;
        public final JSONObject header;
        public final byte[] data;
        public final int payloadOffset;
        public final int payloadLength;

        private Binary(byte type, JSONObject header, byte[] data, int off, int len) {
            this.type = type;
            this.header = header;
            this.data = data;
            this.payloadOffset = off;
            this.payloadLength = len;
        }
    }

    public static Binary unpack(ByteBuffer buf) throws JSONException {
        byte[] all = new byte[buf.remaining()];
        buf.get(all);
        if (all.length < 5) throw new JSONException("message too short");
        byte type = all[0];
        int hl = ByteBuffer.wrap(all, 1, 4).getInt();
        if (hl < 0 || 5 + hl > all.length) throw new JSONException("bad header length");
        JSONObject header = new JSONObject(new String(all, 5, hl, StandardCharsets.UTF_8));
        int off = 5 + hl;
        return new Binary(type, header, all, off, all.length - off);
    }
}
