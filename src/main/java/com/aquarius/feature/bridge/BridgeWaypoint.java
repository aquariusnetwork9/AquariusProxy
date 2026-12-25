package com.aquarius.feature.bridge;

public record BridgeWaypoint(
    String id,
    String name,
    String dimension,
    int x,
    int y,
    int z,
    int color,
    int ttlTicks
) {
    public static final int COLOR_GREEN = 0x55FF55;
    public static final int COLOR_AQUA = 0x55FFFF;
    public static final int COLOR_YELLOW = 0xFFFF55;
    public static final int COLOR_RED = 0xFF5555;
}
