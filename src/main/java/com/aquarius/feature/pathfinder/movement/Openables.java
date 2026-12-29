package com.aquarius.feature.pathfinder.movement;

import com.aquarius.feature.pathfinder.PathInput;
import com.aquarius.feature.pathfinder.PlayerContext;
import com.aquarius.feature.player.Rotation;
import com.aquarius.feature.player.RotationHelper;
import com.aquarius.feature.player.World;
import com.aquarius.feature.player.raycast.RaycastHelper;
import com.aquarius.mc.block.Block;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.block.BlockRegistry;
import com.aquarius.mc.block.BlockTags;
import com.aquarius.mc.block.Direction;
import com.aquarius.mc.block.properties.api.BlockStateProperties;
import org.jspecify.annotations.Nullable;

import static com.aquarius.Globals.BLOCK_DATA;

/** Hatches over ladders, and iron doors with a button, lever or pressure plate. */
public final class Openables {
    private static final double EYE_HEIGHT = 1.62;
    private static final double REACH = 4.5;

    private Openables() {}

    /** A trapdoor right above a ladder that is open or can be opened by hand. */
    public static boolean isHatch(int x, int y, int z) {
        var block = World.getBlock(x, y, z);
        if (!block.blockTags().contains(BlockTags.TRAPDOORS)) return false;
        return World.getBlock(x, y - 1, z) == BlockRegistry.LADDER && (block != BlockRegistry.IRON_TRAPDOOR || isOpen(x, y, z));
    }

    public static boolean isOpenHatch(int x, int y, int z) {
        return isHatch(x, y, z) && isOpen(x, y, z);
    }

    public static boolean isClosedHatch(int x, int y, int z) {
        return isHatch(x, y, z) && !isOpen(x, y, z);
    }

    /** An open hatch only carries the ladder on when both face the same way. */
    public static boolean climbsOn(int x, int y, int z) {
        return isHatch(x, y, z) && facing(x, y, z) == facing(x, y - 1, z);
    }

    /** Once open, the hatch stands upright on the side it hinges on. */
    public static boolean blocksSide(int x, int y, int z, int dx, int dz) {
        var facing = facing(x, y, z);
        return facing != null && facing.x() == -dx && facing.z() == -dz;
    }

    public static boolean isIronDoor(int x, int y, int z) {
        return World.getBlock(x, y, z) == BlockRegistry.IRON_DOOR;
    }

    public static boolean canEnterIronDoor(BlockPos door, BlockPos standing) {
        return MovementHelper.isDoorPassable(door, standing) || onPlateFor(door, standing) || switchFor(door, standing) != null;
    }

    /** Whether the door leaf is on the side the bot wants to leave through. */
    public static boolean blocksWayOut(BlockPos door, int dx, int dz) {
        for (var box : BLOCK_DATA.getCollisionBoxesFromBlockStateId(World.getBlockStateId(door))) {
            if (dx > 0 && box.minX() > 0.5 || dx < 0 && box.maxX() < 0.5 || dz > 0 && box.minZ() > 0.5 || dz < 0 && box.maxZ() < 0.5) return true;
        }
        return false;
    }

    /** For a rough search, from either side. */
    public static boolean hasOpener(int x, int y, int z) {
        var door = lowerHalf(new BlockPos(x, y, z));
        for (var dir : Direction.HORIZONTALS) {
            var next = door.relative(dir);
            if (canEnterIronDoor(door, next)) return true;
        }
        return false;
    }

    public static boolean onPlateFor(BlockPos door, BlockPos standing) {
        return door.y() == standing.y()
            && Math.abs(door.x() - standing.x()) + Math.abs(door.z() - standing.z()) == 1
            && World.getBlock(standing).blockTags().contains(BlockTags.PRESSURE_PLATES);
    }

    /** The button or lever that opens the door and can be clicked from where the bot stands. */
    public static @Nullable BlockPos switchFor(BlockPos door, BlockPos standing) {
        var low = lowerHalf(door);
        for (int dy = -2; dy <= 3; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    var pos = low.add(dx, dy, dz);
                    if (isSwitch(World.getBlock(pos)) && powers(pos, low)
                        && aim(pos, standing.x() + 0.5, standing.y() + EYE_HEIGHT, standing.z() + 0.5) != null) return pos;
                }
            }
        }
        return null;
    }

    /** Turns first, the server has to know the look before the click. Returns whether this tick was spent aimed. */
    public static boolean click(MovementState state, BlockPos pos, boolean clickNow) {
        var player = PlayerContext.INSTANCE.player();
        var look = aim(pos, player.getX(), player.getEyeY(), player.getZ());
        if (look == null) {
            MovementHelper.moveToBlockCenter(state, PlayerContext.INSTANCE, PlayerContext.INSTANCE.playerFeet());
            return false;
        }
        state.setTarget(new MovementState.MovementTarget(look, true));
        var current = PlayerContext.INSTANCE.playerRotations();
        if (!hits(pos, player.getX(), player.getEyeY(), player.getZ(), current)) return false;
        if (clickNow) {
            state.setTarget(new MovementState.MovementTarget(current, true));
            state.setInput(PathInput.RIGHT_CLICK_BLOCK, true).setClickTarget(pos);
        }
        return true;
    }

    public static boolean canClick(BlockPos pos) {
        var player = PlayerContext.INSTANCE.player();
        return aim(pos, player.getX(), player.getEyeY(), player.getZ()) != null;
    }

    public static boolean isPressed(BlockPos button) {
        return World.getBlock(button) != BlockRegistry.LEVER
            && Boolean.TRUE.equals(World.getBlockStateProperty(World.getBlockStateId(button), BlockStateProperties.POWERED));
    }

    public static boolean isSwitch(Block block) {
        return block == BlockRegistry.LEVER || block.blockTags().contains(BlockTags.BUTTONS);
    }

    private static boolean powers(BlockPos pos, BlockPos low) {
        var up = low.above();
        if (touches(pos, low) || touches(pos, up)) return true;
        int state = World.getBlockStateId(pos);
        var face = World.getBlockStateProperty(state, BlockStateProperties.ATTACH_FACE);
        var facing = World.getBlockStateProperty(state, BlockStateProperties.HORIZONTAL_FACING);
        if (face == null || facing == null) return false;
        var holder = switch (face) {
            case FLOOR -> pos.below();
            case CEILING -> pos.above();
            case WALL -> pos.add(-facing.x(), 0, -facing.z());
        };
        return MovementHelper.isBlockNormalCube(World.getBlockStateId(holder)) && (touches(holder, low) || touches(holder, up));
    }

    private static boolean touches(BlockPos a, BlockPos b) {
        return Math.abs(a.x() - b.x()) + Math.abs(a.y() - b.y()) + Math.abs(a.z() - b.z()) == 1;
    }

    private static @Nullable Rotation aim(BlockPos pos, double x, double y, double z) {
        var at = World.blockInteractionCenter(pos.x(), pos.y(), pos.z());
        var to = RotationHelper.rotationTo(at.x(), at.y(), at.z(), x, y, z);
        var look = new Rotation(to.getX(), to.getY());
        return hits(pos, x, y, z, look) ? look : null;
    }

    private static boolean hits(BlockPos pos, double x, double y, double z, Rotation look) {
        var hit = RaycastHelper.blockRaycastFromPos(x, y, z, look.yaw(), look.pitch(), REACH, false);
        return hit.hit() && hit.x() == pos.x() && hit.y() == pos.y() && hit.z() == pos.z();
    }

    private static BlockPos lowerHalf(BlockPos door) {
        return isIronDoor(door.x(), door.y() - 1, door.z()) ? door.below() : door;
    }

    private static boolean isOpen(int x, int y, int z) {
        return Boolean.TRUE.equals(World.getBlockStateProperty(World.getBlockStateId(x, y, z), BlockStateProperties.OPEN));
    }

    private static @Nullable Direction facing(int x, int y, int z) {
        return World.getBlockStateProperty(World.getBlockStateId(x, y, z), BlockStateProperties.HORIZONTAL_FACING);
    }
}
