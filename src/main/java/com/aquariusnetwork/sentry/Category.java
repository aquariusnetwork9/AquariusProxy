package com.aquariusnetwork.sentry;

/**
 * Every logged event belongs to one category. Each category can be logged or not, and alerted or not.
 */
public enum Category {
    BLOCKS("Blocks broken, placed, replaced; planting, tilling, buckets", true, true, false),
    CONTAINERS("Chests, barrels, shulkers, ender chests opened and closed", true, true, false),
    INTERACTIONS("Doors, levers, repeaters, bone meal, anvils, eyes of ender, jukeboxes...", true, false, false),
    SENSORS("Pressure plates, tripwires, sculk sensors, doors etc. changing with nobody in sight", true, true, false),
    REDSTONE("Pistons and note blocks firing", true, false, false),
    ITEMS("Items picked up, dropped, thrown; notable items lying on the ground", true, false, false),
    COMBAT("Hits, kills, totem pops", true, false, false),
    PROJECTILES("Pearls, arrows, tridents, fireworks, potions and other thrown things", true, false, false),
    CONSUMABLES("Eating, drinking, using items", true, false, false),
    GEAR("Armor and off-hand changes, gear snapshots", true, false, false),
    MOVEMENT("Elytra flight, sleeping, riding, invisibility", true, false, false),
    ENTITIES("End crystals, item frames, armor stands, boats, minecarts, chested animals", true, true, false),
    PETS("Tamed animals and their owners", true, false, false),
    DISCOVERIES("Signs, banners, player heads, spawners, portals found in loaded chunks", true, false, false),
    MAPS("Map art seen in item frames (saved as PNG)", true, false, false),
    SOUNDS("Located sounds: enchanting, beacons, respawn anchors, elytra equip...", true, false, false),
    WORLD_EVENTS("Server-wide events: wither spawn, dragon death, end portal opening", true, true, true),
    EXPLOSIONS("Explosions and what caused them", true, true, false),
    CHUNKS("Chunk generation era (old/new), new-chunk liquid hints", true, false, false),
    AWAY("Blocks that changed in zones while the bot was away", true, true, false),
    PLAYERS("Players coming into and leaving range, gamemode changes, death messages", true, false, false);

    public final String description;
    public final boolean defaultLog;
    public final boolean defaultAlert;
    /** Alert even when alerts are limited to zones (the event has no meaningful zone). */
    public final boolean alertsIgnoreZones;

    Category(String description, boolean defaultLog, boolean defaultAlert, boolean alertsIgnoreZones) {
        this.description = description;
        this.defaultLog = defaultLog;
        this.defaultAlert = defaultAlert;
        this.alertsIgnoreZones = alertsIgnoreZones;
    }

    public static Category parse(String s) {
        for (Category c : values()) if (c.name().equalsIgnoreCase(s)) return c;
        return null;
    }
}
