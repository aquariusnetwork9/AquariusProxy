package com.aquarius.discord;

import com.aquarius.util.config.Config;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.aquarius.Globals.CONFIG;
import static org.junit.jupiter.api.Assertions.*;

class PearlChannelPanelTest {
    private final Config.Discord.PearlChannel cfg = CONFIG.discord.pearlChannel;

    @AfterEach
    void reset() {
        cfg.enable = false;
        cfg.channelId = "";
        cfg.roleIds = List.of();
    }

    @Test
    void panelBuildsEmptyAndFilled() {
        var panel = new PearlChannelPanel();
        assertEquals(3, panel.components().size());
        panel.embed().toJDAEmbed();
        cfg.channelId = "123456789012345678";
        cfg.roleIds = List.of("223456789012345678", "323456789012345678");
        assertEquals(3, panel.components().size());
        assertTrue(panel.embed().toJDAEmbed().getFields().stream().anyMatch(f -> f.getValue().contains("<@&323456789012345678>")));
    }

    @Test
    void needsChannelAndRolesFirst() {
        assertNotNull(PearlChannelPanel.setEnabled(true));
        cfg.channelId = "123456789012345678";
        assertNotNull(PearlChannelPanel.setEnabled(true));
        assertFalse(cfg.enable);
    }

    @Test
    void commandsAreValid() {
        assertEquals(List.of("pearl", "pearls", "link", "accounts", "unlink"),
            PearlChannelBot.commands().stream().map(c -> c.toData().getString("name")).toList());
    }
}
