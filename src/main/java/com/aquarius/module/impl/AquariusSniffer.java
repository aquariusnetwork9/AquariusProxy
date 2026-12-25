package com.aquarius.module.impl;

import com.github.rfresh2.EventConsumer;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.module.api.Module;
import com.aquarius.network.codec.PacketHandlerCodec;

import java.util.List;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.MODULE_LOG;

public class AquariusSniffer extends Module {
    private final AquariusSnifferCodec.Buffer buffer = new AquariusSnifferCodec.Buffer();

    private long captureDeadlineMs = 0;

    @Override
    public boolean enabledSetting() {
        return CONFIG.client.extra.aquariusMiner.sniffEnabled;
    }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(of(ClientBotTick.class, this::onTick));
    }

    @Override
    public PacketHandlerCodec registerClientPacketHandlerCodec() {
        return new AquariusSnifferCodec(buffer);
    }

    @Override
    public void onDisable() {
        captureDeadlineMs = 0;
    }

    private void onTick(ClientBotTick event) {
        if (captureDeadlineMs > 0 && System.currentTimeMillis() >= captureDeadlineMs) {
            captureDeadlineMs = 0;
            info("Timed packet capture finished - dumping {} lines.", buffer.size());
            dump();
            CONFIG.client.extra.aquariusMiner.sniffEnabled = false;
            syncEnabledFromConfig();
        }
    }

    public void startTimed(int seconds) {
        var cfg = CONFIG.client.extra.aquariusMiner;
        cfg.sniffLive = true;
        cfg.sniffBody = true;
        cfg.sniffEnabled = true;
        buffer.clear();
        captureDeadlineMs = System.currentTimeMillis() + seconds * 1000L;
        syncEnabledFromConfig();
        info("Capturing packets verbosely for {}s (filter='{}', template='{}').",
            seconds, cfg.sniffFilter, cfg.sniffTemplate);
    }

    public void dump() {
        List<String> lines = buffer.snapshot();
        if (lines.isEmpty()) { info("Packet sniffer buffer is empty."); return; }
        MODULE_LOG.info("--- Aquarius packet sniffer dump ({} lines) ---", lines.size());
        for (String l : lines) MODULE_LOG.info("[sniff] {}", l);
        MODULE_LOG.info("--- end dump ---");
        info("Dumped {} packet lines to console.", lines.size());
    }

    public void clearBuffer() { buffer.clear(); }
    public int bufferSize() { return buffer.size(); }
}
