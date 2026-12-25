package com.aquarius.feature.elytra;

import java.util.List;

public record Route(
    String id,
    boolean endInNether,
    int destX, int destY, int destZ,
    List<Leg> legs
) {
    public record Leg(boolean ride, int x, int z, int roadY) {}
}
