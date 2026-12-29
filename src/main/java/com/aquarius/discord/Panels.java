package com.aquarius.discord;

import java.util.List;

public final class Panels {
    private Panels() {}

    public static final TripPanel TRIP = new TripPanel();
    public static final RegearPanel REGEAR = new RegearPanel();
    public static final AquariusMinerPanel MINER = new AquariusMinerPanel();
    public static final EnchanterPanel ENCHANTER = new EnchanterPanel();
    public static final KitMakerPanel KITMAKER = new KitMakerPanel();
    public static final PearlDropPanel PEARLDROP = new PearlDropPanel();
    public static final VillagerTraderPanel TRADER = new VillagerTraderPanel();
    public static final SnifferPanel SNIFFER = new SnifferPanel();
    public static final PermsPanel PERMS = new PermsPanel();
    public static final MembersPanel MEMBERS = new MembersPanel();
    public static final PearlChannelPanel PEARLCHANNEL = new PearlChannelPanel();
    public static final WhisperControlPanel WHISPER = new WhisperControlPanel();
    public static final LitematicaPanel LITEMATICA = new LitematicaPanel();

    public static final List<DiscordPanel> ALL =
        List.of(TRIP, REGEAR, MINER, ENCHANTER, KITMAKER, PEARLDROP, TRADER, SNIFFER, PERMS, MEMBERS, PEARLCHANNEL, WHISPER, LITEMATICA);
}
