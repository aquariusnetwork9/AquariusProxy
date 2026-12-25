package com.aquarius.feature.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

// Must stay byte-for-byte compatible with the ProxyBridge mod (PROTOCOL.md in its repo).
public final class BridgeProtocol {
    private BridgeProtocol() {}

    public static final String CHANNEL_NAMESPACE = "proxybridge";
    public static final String CHANNEL_PATH = "main";
    public static final String CHANNEL_ID = CHANNEL_NAMESPACE + ":" + CHANNEL_PATH;

    public static final int PROTOCOL_VERSION = 1;

    public static final String TOPIC_HELLO = "hello";
    public static final String TOPIC_WP_SYNC = "wp/sync";
    public static final String TOPIC_WP_UPSERT = "wp/upsert";
    public static final String TOPIC_WP_REMOVE = "wp/remove";
    public static final String TOPIC_WP_CLEAR = "wp/clear";
    public static final String TOPIC_CMD_INVOKE = "cmd/invoke";
    public static final String TOPIC_PEARL_PULL = "pearl/pull";
    public static final String TOPIC_TOAST = "toast";

    public static byte[] encodeHello(String side, String version, List<String> features) {
        Writer w = startMessage(TOPIC_HELLO);
        w.writeString(side);
        w.writeString(version);
        w.writeVarInt(features.size());
        for (String f : features) w.writeString(f);
        return w.toByteArray();
    }

    public static byte[] encodeWaypointSync(String group, List<BridgeWaypoint> waypoints) {
        Writer w = startMessage(TOPIC_WP_SYNC);
        w.writeString(group);
        w.writeVarInt(waypoints.size());
        for (BridgeWaypoint wp : waypoints) writeWaypoint(w, wp);
        return w.toByteArray();
    }

    public static byte[] encodeWaypointClear(String group) {
        Writer w = startMessage(TOPIC_WP_CLEAR);
        w.writeString(group);
        return w.toByteArray();
    }

    public static byte[] encodeToast(String message) {
        Writer w = startMessage(TOPIC_TOAST);
        w.writeString(message);
        return w.toByteArray();
    }

    public static byte[] encodeCmdInvoke(String name, String args) {
        Writer w = startMessage(TOPIC_CMD_INVOKE);
        w.writeString(name);
        w.writeString(args == null ? "" : args);
        return w.toByteArray();
    }

    public static byte[] encodePearlPull(String pearlId) {
        Writer w = startMessage(TOPIC_PEARL_PULL);
        w.writeString(pearlId == null ? "" : pearlId);
        return w.toByteArray();
    }

    private static Writer startMessage(String topic) {
        Writer w = new Writer();
        w.writeVarInt(PROTOCOL_VERSION);
        w.writeString(topic);
        return w;
    }

    static void writeWaypoint(Writer w, BridgeWaypoint wp) {
        w.writeString(wp.id());
        w.writeString(wp.name());
        w.writeString(wp.dimension());
        w.writeInt(wp.x());
        w.writeInt(wp.y());
        w.writeInt(wp.z());
        w.writeInt(wp.color());
        w.writeInt(wp.ttlTicks());
    }

    public static BridgeWaypoint readWaypoint(Reader r) {
        String id = r.readString();
        String name = r.readString();
        String dimension = r.readString();
        int x = r.readInt();
        int y = r.readInt();
        int z = r.readInt();
        int color = r.readInt();
        int ttl = r.readInt();
        return new BridgeWaypoint(id, name, dimension, x, y, z, color, ttl);
    }

    public static boolean registerContainsChannel(byte[] data, String channelId) {
        for (String c : new String(data, StandardCharsets.UTF_8).split("\0")) {
            if (c.equals(channelId)) return true;
        }
        return false;
    }

    public static byte[] stripChannelFromRegister(byte[] data, String channelId) {
        String[] parts = new String(data, StandardCharsets.UTF_8).split("\0");
        StringBuilder sb = new StringBuilder();
        boolean found = false;
        for (String p : parts) {
            if (p.equals(channelId)) { found = true; continue; }
            if (p.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\0');
            sb.append(p);
        }
        if (!found) return null;
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    public static final class Writer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream(64);

        public void writeVarInt(int value) {
            while ((value & ~0x7F) != 0) {
                out.write((value & 0x7F) | 0x80);
                value >>>= 7;
            }
            out.write(value & 0x7F);
        }

        public void writeString(String s) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            writeVarInt(b.length);
            out.write(b, 0, b.length);
        }

        public void writeInt(int v) {
            out.write((v >>> 24) & 0xFF);
            out.write((v >>> 16) & 0xFF);
            out.write((v >>> 8) & 0xFF);
            out.write(v & 0xFF);
        }

        public void writeBoolean(boolean b) {
            out.write(b ? 1 : 0);
        }

        public byte[] toByteArray() {
            return out.toByteArray();
        }
    }

    public static final class Reader {
        private final byte[] data;
        private int pos;

        public Reader(byte[] data) {
            this.data = data;
        }

        public int readVarInt() {
            int value = 0;
            int shift = 0;
            byte b;
            do {
                if (pos >= data.length) throw new IndexOutOfBoundsException("VarInt past end of buffer");
                b = data[pos++];
                value |= (b & 0x7F) << shift;
                shift += 7;
                if (shift > 35) throw new IllegalArgumentException("VarInt too big");
            } while ((b & 0x80) != 0);
            return value;
        }

        public String readString() {
            int len = readVarInt();
            if (len < 0 || pos + len > data.length) throw new IndexOutOfBoundsException("String past end of buffer");
            String s = new String(data, pos, len, StandardCharsets.UTF_8);
            pos += len;
            return s;
        }

        public int readInt() {
            if (pos + 4 > data.length) throw new IndexOutOfBoundsException("Int past end of buffer");
            int v = ((data[pos] & 0xFF) << 24)
                | ((data[pos + 1] & 0xFF) << 16)
                | ((data[pos + 2] & 0xFF) << 8)
                | (data[pos + 3] & 0xFF);
            pos += 4;
            return v;
        }

        public boolean readBoolean() {
            if (pos >= data.length) throw new IndexOutOfBoundsException("Boolean past end of buffer");
            return data[pos++] != 0;
        }

        public boolean hasRemaining() {
            return pos < data.length;
        }
    }
}
