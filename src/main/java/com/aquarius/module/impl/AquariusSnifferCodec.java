package com.aquarius.module.impl;

import com.aquarius.network.codec.PacketHandlerCodec;
import org.geysermc.mcprotocollib.network.Session;
import org.geysermc.mcprotocollib.network.packet.Packet;
import org.geysermc.mcprotocollib.protocol.data.ProtocolState;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.MODULE_LOG;

public class AquariusSnifferCodec extends PacketHandlerCodec {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    static final Map<String, List<String>> TEMPLATES = Map.of(
        "movement",  List.of("playerposition", "moveplayer", "moveentity", "teleport", "rotate", "velocity", "vehiclemove", "setentitymotion"),
        "combat",    List.of("damage", "hurt", "interact", "sethealth", "entityevent", "removeentities", "attack"),
        "inventory", List.of("container", "setslot", "setcontent", "openscreen", "carrieditem", "creativemodeslot", "setheldslot"),
        "blocks",    List.of("blockupdate", "blockdestruction", "playeraction", "useitem", "blockchangedack", "blockevent", "sectionblocks"),
        "chunks",    List.of("levelchunk", "forgetlevelchunk", "chunkcachecenter", "chunkcacheradius", "lightupdate"),
        "chat",      List.of("chat", "systemchat", "disguised", "playerinfo"),
        "entities",  List.of("addentity", "removeentities", "setentitydata", "moveentity", "teleportentity", "entityevent"),
        "keepalive", List.of("keepalive", "ping", "pong")
    );

    public static List<String> templateNames() {
        List<String> names = new ArrayList<>(TEMPLATES.keySet());
        names.sort(String::compareTo);
        return names;
    }

    public static List<String> templateSubs(String name) {
        return TEMPLATES.getOrDefault(name, List.of());
    }

    public static String resolveTemplate(String input) {
        if (input == null) return null;
        String n = input.trim().toLowerCase();
        if (n.isEmpty()) return null;
        if (TEMPLATES.containsKey(n)) return n;
        String match = null;
        for (String key : TEMPLATES.keySet()) {
            if (key.startsWith(n) || n.startsWith(key)) {
                if (match != null && !match.equals(key)) return null;
                match = key;
            }
        }
        return match;
    }

    public static final class Buffer {
        private final ArrayDeque<String> lines = new ArrayDeque<>();

        synchronized void add(String line, int cap) {
            lines.addLast(line);
            int max = Math.max(1, cap);
            while (lines.size() > max) lines.pollFirst();
        }

        public synchronized List<String> snapshot() { return new ArrayList<>(lines); }
        public synchronized int size() { return lines.size(); }
        public synchronized void clear() { lines.clear(); }
    }

    private final Buffer buffer;

    public AquariusSnifferCodec(Buffer buffer) {
        super(Integer.MAX_VALUE, "aquarius-sniffer", new java.util.EnumMap<>(ProtocolState.class), s -> true);
        this.buffer = buffer;
    }

    @Override
    public <P extends Packet, S extends Session> P handleInbound(P packet, S session) {
        record("IN ", packet);
        return packet;
    }

    @Override
    public <P extends Packet, S extends Session> P handleOutgoing(P packet, S session) {
        record("OUT", packet);
        return packet;
    }

    private void record(String dir, Packet packet) {
        var cfg = CONFIG.client.extra.aquariusMiner;
        if (dir.charAt(0) == 'I' && "out".equalsIgnoreCase(cfg.sniffDir)) return;
        if (dir.charAt(0) == 'O' && "in".equalsIgnoreCase(cfg.sniffDir)) return;
        String name = packet.getClass().getSimpleName();
        if (!passes(name.toLowerCase())) return;
        String line = LocalTime.now().format(TS) + "  " + dir + "  " + (cfg.sniffBody ? packet : name);
        buffer.add(line, cfg.sniffBufferLines);
        if (cfg.sniffLive) MODULE_LOG.info("[sniff] {}", line);
    }

    static boolean passes(String nameLower) {
        var cfg = CONFIG.client.extra.aquariusMiner;
        String tmpl = cfg.sniffTemplate == null ? "" : cfg.sniffTemplate.trim().toLowerCase();
        if (!tmpl.isEmpty() && !tmpl.equals("all")) {
            List<String> subs = TEMPLATES.get(tmpl);
            if (subs != null) {
                boolean any = false;
                for (String s : subs) if (nameLower.contains(s)) { any = true; break; }
                if (!any) return false;
            }
        }
        String f = cfg.sniffFilter == null ? "" : cfg.sniffFilter.trim().toLowerCase();
        return f.isEmpty() || nameLower.contains(f);
    }
}
