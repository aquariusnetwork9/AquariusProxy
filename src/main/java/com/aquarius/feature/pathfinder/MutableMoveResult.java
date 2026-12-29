package com.aquarius.feature.pathfinder;

import com.aquarius.feature.pathfinder.movement.ActionCosts;

public class MutableMoveResult {
    public int x;
    public int y;
    public int z;
    public double cost;
    /** Health this move takes. */
    public float harm;

    public MutableMoveResult() {
        reset();
    }

    public final void reset() {
        x = 0;
        y = 0;
        z = 0;
        cost = ActionCosts.COST_INF;
        harm = 0;
    }
}
