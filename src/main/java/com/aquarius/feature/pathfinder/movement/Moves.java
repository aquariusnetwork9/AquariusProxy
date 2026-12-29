package com.aquarius.feature.pathfinder.movement;

import com.aquarius.feature.pathfinder.MutableMoveResult;
import com.aquarius.feature.pathfinder.movement.movements.*;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.block.Direction;

public enum Moves {
    DOWNWARD(0, -1, 0) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            return new MovementDownward(src, src.below());
        }

        @Override
        public double cost(CalculationContext context, int x, int y, int z) {
            return MovementDownward.cost(context, x, y, z);
        }
    },

    PILLAR(0, +1, 0) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            return new MovementPillar(src, src.above());
        }

        @Override
        public double cost(CalculationContext context, int x, int y, int z) {
            return MovementPillar.cost(context, x, y, z);
        }
    },

    BUBBLE_UP(0, +1, 0) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            return new MovementBubbleAscend(src, src.above());
        }

        @Override
        public double cost(CalculationContext context, int x, int y, int z) {
            return MovementBubbleAscend.cost(context, x, y, z);
        }
    },

    BUBBLE_DOWN(0, -1, 0) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            return new MovementBubbleDescend(src, src.below());
        }

        @Override
        public double cost(CalculationContext context, int x, int y, int z) {
            return MovementBubbleDescend.cost(context, x, y, z);
        }
    },

    TRAVERSE_NORTH(0, 0, -1) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            return new MovementTraverse(src, src.north());
        }

        @Override
        public double cost(CalculationContext context, int x, int y, int z) {
            return MovementTraverse.cost(context, x, y, z, x, z - 1);
        }
    },

    TRAVERSE_SOUTH(0, 0, +1) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            return new MovementTraverse(src, src.south());
        }

        @Override
        public double cost(CalculationContext context, int x, int y, int z) {
            return MovementTraverse.cost(context, x, y, z, x, z + 1);
        }
    },

    TRAVERSE_EAST(+1, 0, 0) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            return new MovementTraverse(src, src.east());
        }

        @Override
        public double cost(CalculationContext context, int x, int y, int z) {
            return MovementTraverse.cost(context, x, y, z, x + 1, z);
        }
    },

    TRAVERSE_WEST(-1, 0, 0) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            return new MovementTraverse(src, src.west());
        }

        @Override
        public double cost(CalculationContext context, int x, int y, int z) {
            return MovementTraverse.cost(context, x, y, z, x - 1, z);
        }
    },

    ASCEND_NORTH(0, +1, -1) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            return new MovementAscend(src, new BlockPos(src.x(), src.y() + 1, src.z() - 1));
        }

        @Override
        public double cost(CalculationContext context, int x, int y, int z) {
            return MovementAscend.cost(context, x, y, z, x, z - 1);
        }
    },

    ASCEND_SOUTH(0, +1, +1) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            return new MovementAscend(src, new BlockPos(src.x(), src.y() + 1, src.z() + 1));
        }

        @Override
        public double cost(CalculationContext context, int x, int y, int z) {
            return MovementAscend.cost(context, x, y, z, x, z + 1);
        }
    },

    ASCEND_EAST(+1, +1, 0) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            return new MovementAscend(src, new BlockPos(src.x() + 1, src.y() + 1, src.z()));
        }

        @Override
        public double cost(CalculationContext context, int x, int y, int z) {
            return MovementAscend.cost(context, x, y, z, x + 1, z);
        }
    },

    ASCEND_WEST(-1, +1, 0) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            return new MovementAscend(src, new BlockPos(src.x() - 1, src.y() + 1, src.z()));
        }

        @Override
        public double cost(CalculationContext context, int x, int y, int z) {
            return MovementAscend.cost(context, x, y, z, x - 1, z);
        }
    },

    DESCEND_EAST(+1, -1, 0, false, true) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            MutableMoveResult res = new MutableMoveResult();
            apply(context, src.x(), src.y(), src.z(), res);
            if (res.y == src.y() - 1) {
                return new MovementDescend(src, new BlockPos(res.x, res.y, res.z));
            } else {
                return new MovementFall(src, new BlockPos(res.x, res.y, res.z));
            }
        }

        @Override
        public void apply(CalculationContext context, int x, int y, int z, MutableMoveResult result) {
            MovementDescend.cost(context, x, y, z, x + 1, z, result);
        }
    },

    DESCEND_WEST(-1, -1, 0, false, true) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            MutableMoveResult res = new MutableMoveResult();
            apply(context, src.x(), src.y(), src.z(), res);
            if (res.y == src.y() - 1) {
                return new MovementDescend(src, new BlockPos(res.x, res.y, res.z));
            } else {
                return new MovementFall(src, new BlockPos(res.x, res.y, res.z));
            }
        }

        @Override
        public void apply(CalculationContext context, int x, int y, int z, MutableMoveResult result) {
            MovementDescend.cost(context, x, y, z, x - 1, z, result);
        }
    },

    DESCEND_NORTH(0, -1, -1, false, true) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            MutableMoveResult res = new MutableMoveResult();
            apply(context, src.x(), src.y(), src.z(), res);
            if (res.y == src.y() - 1) {
                return new MovementDescend(src, new BlockPos(res.x, res.y, res.z));
            } else {
                return new MovementFall(src, new BlockPos(res.x, res.y, res.z));
            }
        }

        @Override
        public void apply(CalculationContext context, int x, int y, int z, MutableMoveResult result) {
            MovementDescend.cost(context, x, y, z, x, z - 1, result);
        }
    },

    DESCEND_SOUTH(0, -1, +1, false, true) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            MutableMoveResult res = new MutableMoveResult();
            apply(context, src.x(), src.y(), src.z(), res);
            if (res.y == src.y() - 1) {
                return new MovementDescend(src, new BlockPos(res.x, res.y, res.z));
            } else {
                return new MovementFall(src, new BlockPos(res.x, res.y, res.z));
            }
        }

        @Override
        public void apply(CalculationContext context, int x, int y, int z, MutableMoveResult result) {
            MovementDescend.cost(context, x, y, z, x, z + 1, result);
        }
    },

    DIAGONAL_NORTHEAST(+1, 0, -1, false, true) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            MutableMoveResult res = new MutableMoveResult();
            apply(context, src.x(), src.y(), src.z(), res);
            return new MovementDiagonal(src, Direction.NORTH, Direction.EAST, res.y - src.y());
        }

        @Override
        public void apply(CalculationContext context, int x, int y, int z, MutableMoveResult result) {
            MovementDiagonal.cost(context, x, y, z, x + 1, z - 1, result);
        }
    },

    DIAGONAL_NORTHWEST(-1, 0, -1, false, true) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            MutableMoveResult res = new MutableMoveResult();
            apply(context, src.x(), src.y(), src.z(), res);
            return new MovementDiagonal(src, Direction.NORTH, Direction.WEST, res.y - src.y());
        }

        @Override
        public void apply(CalculationContext context, int x, int y, int z, MutableMoveResult result) {
            MovementDiagonal.cost(context, x, y, z, x - 1, z - 1, result);
        }
    },

    DIAGONAL_SOUTHEAST(+1, 0, +1, false, true) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            MutableMoveResult res = new MutableMoveResult();
            apply(context, src.x(), src.y(), src.z(), res);
            return new MovementDiagonal(src, Direction.SOUTH, Direction.EAST, res.y - src.y());
        }

        @Override
        public void apply(CalculationContext context, int x, int y, int z, MutableMoveResult result) {
            MovementDiagonal.cost(context, x, y, z, x + 1, z + 1, result);
        }
    },

    DIAGONAL_SOUTHWEST(-1, 0, +1, false, true) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            MutableMoveResult res = new MutableMoveResult();
            apply(context, src.x(), src.y(), src.z(), res);
            return new MovementDiagonal(src, Direction.SOUTH, Direction.WEST, res.y - src.y());
        }

        @Override
        public void apply(CalculationContext context, int x, int y, int z, MutableMoveResult result) {
            MovementDiagonal.cost(context, x, y, z, x - 1, z + 1, result);
        }
    },

    PARKOUR_NORTH(0, 0, -4, true, true) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            return MovementParkour.cost(context, src, Direction.NORTH);
        }

        @Override
        public void apply(CalculationContext context, int x, int y, int z, MutableMoveResult result) {
            MovementParkour.cost(context, x, y, z, Direction.NORTH, result);
        }
    },

    PARKOUR_SOUTH(0, 0, +4, true, true) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            return MovementParkour.cost(context, src, Direction.SOUTH);
        }

        @Override
        public void apply(CalculationContext context, int x, int y, int z, MutableMoveResult result) {
            MovementParkour.cost(context, x, y, z, Direction.SOUTH, result);
        }
    },

    PARKOUR_EAST(+4, 0, 0, true, true) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            return MovementParkour.cost(context, src, Direction.EAST);
        }

        @Override
        public void apply(CalculationContext context, int x, int y, int z, MutableMoveResult result) {
            MovementParkour.cost(context, x, y, z, Direction.EAST, result);
        }
    },

    PARKOUR_WEST(-4, 0, 0, true, true) {
        @Override
        public Movement apply0(CalculationContext context, BlockPos src) {
            return MovementParkour.cost(context, src, Direction.WEST);
        }

        @Override
        public void apply(CalculationContext context, int x, int y, int z, MutableMoveResult result) {
            MovementParkour.cost(context, x, y, z, Direction.WEST, result);
        }
    },

    SWIM_UP(0, 1, 0, true),
    SWIM_DOWN(0, -1, 0, true),
    SWIM_NORTH(0, 0, -1, true),
    SWIM_NORTH_UP(0, 1, -1, true),
    SWIM_NORTH_DOWN(0, -1, -1, true),
    SWIM_SOUTH(0, 0, 1, true),
    SWIM_SOUTH_UP(0, 1, 1, true),
    SWIM_SOUTH_DOWN(0, -1, 1, true),
    SWIM_EAST(1, 0, 0, true),
    SWIM_EAST_UP(1, 1, 0, true),
    SWIM_EAST_DOWN(1, -1, 0, true),
    SWIM_WEST(-1, 0, 0, true),
    SWIM_WEST_UP(-1, 1, 0, true),
    SWIM_WEST_DOWN(-1, -1, 0, true),
    SWIM_NORTHEAST(1, 0, -1, true),
    SWIM_NORTHWEST(-1, 0, -1, true),
    SWIM_SOUTHEAST(1, 0, 1, true),
    SWIM_SOUTHWEST(-1, 0, 1, true);

    /** No move of this kind is ever cheaper; zero when the landing spot is not known up front. */
    public final float leastCost;
    public final boolean dynamicXZ;
    public final boolean dynamicY;

    public final int xOffset;
    public final int yOffset;
    public final int zOffset;

    public final boolean swim;

    Moves(int x, int y, int z, boolean dynamicXZ, boolean dynamicY) {
        this(x, y, z, dynamicXZ, dynamicY, false);
    }

    Moves(int x, int y, int z, boolean swim) {
        this(x, y, z, false, false, swim);
    }

    Moves(int x, int y, int z, boolean dynamicXZ, boolean dynamicY, boolean swim) {
        this.swim = swim;
        this.xOffset = x;
        this.yOffset = y;
        this.zOffset = z;
        this.dynamicXZ = dynamicXZ;
        this.dynamicY = dynamicY;
        this.leastCost = dynamicXZ || dynamicY || x == 0 && z == 0 ? 0 : (float) ActionCosts.SPRINT_ONE_BLOCK_COST;
    }

    Moves(int x, int y, int z) {
        this(x, y, z, false, false);
    }

    public Movement apply0(CalculationContext context, BlockPos src) {
        return new MovementSwim(src, new BlockPos(src.x() + xOffset, src.y() + yOffset, src.z() + zOffset));
    }

    public void apply(CalculationContext context, int x, int y, int z, MutableMoveResult result) {
        if (dynamicXZ || dynamicY) {
            throw new UnsupportedOperationException();
        }
        result.x = x + xOffset;
        result.y = y + yOffset;
        result.z = z + zOffset;
        result.cost = cost(context, x, y, z);
    }

    public double cost(CalculationContext context, int x, int y, int z) {
        if (swim) return MovementSwim.cost(context, x, y, z, x + xOffset, y + yOffset, z + zOffset);
        throw new UnsupportedOperationException();
    }
}
