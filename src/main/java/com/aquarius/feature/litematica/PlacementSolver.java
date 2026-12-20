package com.aquarius.feature.litematica;

import com.aquarius.mc.block.Direction;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Works out HOW to place a block so it lands in the schematic's exact state, from vanilla 1.21.4's
 * {@code getStateForPlacement} rules (read from the game's own bytecode). Every placement is an airplace into the
 * target cell, which vanilla treats as "replacing the clicked block": the state then depends on the clicked face, the
 * cursor height on it, and where the player looks.
 *
 * <p>Anticheats: Grim's PositionPlace needs the clicked face on the player's side of the block. Grim's RotationPlace
 * (checked against GrimAC 2.3.75's bytecode) ray-traces the clicked block after the NEXT movement packet and passes if
 * either the rotation before the place (the one the server orients the block by) or the one after it hits the block
 * (no wall check, 4.5 reach). So any orientation can be placed from any side, like a full client does: the bot turns
 * to the orientation rotation, places, and in the same tick's movement packet looks at the block. A recipe states a
 * {@link FaceMode} (which faces give the same state; limited by where the bot stands) and a {@link LookRule} (which
 * rotation gives the right orientation; free). When looking at the block already satisfies the rule, one rotation
 * does both.
 *
 * <ul>
 *   <li>pillars: axis = clicked face's axis · slabs/stairs half: DOWN face or upper half of a side = top</li>
 *   <li>stairs, doors, gates, beds, campfires: look quadrant = facing · trapdoors, furnace-likes: look = opposite</li>
 *   <li>anvils: look quadrant = facing counter-clockwise</li>
 *   <li>pistons, dispensers, droppers, barrels: dominant look axis = opposite of facing · observers: = facing</li>
 *   <li>shulker boxes, rods, amethyst: facing = clicked face · hoppers: clicked face opposite (down if vertical)</li>
 *   <li>wall torches/signs/heads/banners, ladders: look quadrant = toward the wall (opposite of facing)</li>
 *   <li>16-way rotation: signs + banners from yaw+180, heads from yaw</li>
 * </ul>
 * Each target yields candidates (best guess first); the builder checks each result and moves on to the next
 * candidate (and remembers the one that worked) if the state came out wrong.
 */
public final class PlacementSolver {
    private PlacementSolver() {}

    /** Constraint on the look direction (from the eyes to the aim point) for the placed state to come out right. */
    public enum LookRule { NONE, HORIZONTAL, NEAREST, ROTATION16, DOWNWARD, UPWARD }

    /**
     * One way to place. {@code clicks} = total clicks into the cell (2 for a double slab, N for N layers / pickles).
     * {@code dir} is the {@link LookRule}'s direction; {@code seg}/{@code segOffset} the 16-way rotation target.
     */
    public record Recipe(Direction face, FaceMode mode, LookRule rule, @Nullable Direction dir, int seg, float segOffset,
                         int clicks) {
        Recipe withClicks(int n) { return new Recipe(face, mode, rule, dir, seg, segOffset, n); }

        /** True when the look from the eyes along (dx,dy,dz) satisfies this recipe's look rule. */
        public boolean lookOk(double dx, double dy, double dz) {
            return switch (rule) {
                case NONE -> true;
                case HORIZONTAL -> horizontalOf(dx, dz) == dir;
                case NEAREST -> nearestOf(dx, dy, dz) == dir;
                case ROTATION16 -> {             // standing sign/banner/head: looking mostly down, or it goes on a wall
                    float yaw = yawOf(dx, dz) + segOffset;
                    int s = Math.floorMod(Math.round(yaw * 16f / 360f), 16);
                    yield s == seg && nearestOf(dx, dy, dz) == Direction.DOWN;
                }
                // floor / ceiling variants (vanilla walks the nearest-looking directions: the first one decides)
                case DOWNWARD -> nearestOf(dx, dy, dz) == Direction.DOWN && (dir == null || horizontalOf(dx, dz) == dir);
                case UPWARD -> nearestOf(dx, dy, dz) == Direction.UP && (dir == null || horizontalOf(dx, dz) == dir);
            };
        }

        /**
         * Faces where clicking the block behind gives the same state as airplacing. Vanilla treats a normal click
         * differently in a few blocks: standing/wall variants (torches, signs, heads, banners, floor/ceiling buttons,
         * lanterns) attach to the clicked block — so the floor version must be clicked on the block below and the
         * hanging one on the block above; trapdoors take the clicked side as their facing, so only top/bottom clicks.
         */
        boolean neighbourOk(Direction d) {
            if (rule == LookRule.DOWNWARD || rule == LookRule.ROTATION16) return d == Direction.UP;
            if (rule == LookRule.UPWARD) return d == Direction.DOWN;
            if (mode == FaceMode.NOT_UP) return d == Direction.DOWN;     // trapdoor top half
            return true;
        }

        /** True when a rotation (yaw/pitch, degrees) satisfies this recipe's look rule. */
        public boolean rotationOk(float yaw, float pitch) {
            double y = Math.toRadians(yaw), p = Math.toRadians(pitch);
            return lookOk(-Math.sin(y) * Math.cos(p), -Math.sin(p), Math.cos(y) * Math.cos(p));
        }

        /**
         * Where to click from eyes (ex,ey,ez) for target cell (bx,by,bz): a face that gives this recipe's state and is
         * on the bot's side (the only constraint on where the bot stands), a point on it, the look at that point, and
         * the orientation rotation. Prefers a point whose look already satisfies the rule (one rotation); otherwise the
         * orientation rotation is separate ({@link Click#split()}). {@code null} only if no allowed face faces the bot.
         */
        public @Nullable Click clickFrom(double ex, double ey, double ez, int bx, int by, int bz) {
            return clickFrom(ex, ey, ez, bx, by, bz, false, null);
        }

        public @Nullable Click clickFrom(double ex, double ey, double ez, int bx, int by, int bz, boolean singleOnly) {
            return clickFrom(ex, ey, ez, bx, by, bz, singleOnly, null);
        }

        /**
         * As above. {@code singleOnly} = only a point whose look itself gives the orientation (no separate facing turn)
         * — the fallback after a wrong-facing result. {@code neighbours} (may be null) says which existing blocks can be
         * clicked: clicking face d of the block behind the cell (cell - d) places into the cell exactly like clicking the
         * cell's own face d in the air, but it's what a normal client does (no Grim AirLiquidPlace) and the side it
         * must be clicked from is a block further back. Preferred over airplace whenever there is one.
         */
        public @Nullable Click clickFrom(double ex, double ey, double ez, int bx, int by, int bz, boolean singleOnly,
                                         @Nullable NeighbourProbe neighbours) {
            Click best = null;
            int bestRank = -1;
            double bestGap = 0;
            for (Direction d : Direction.values()) {
                float[] cys = mode.cursorYs(d, face);
                if (cys == null) continue;
                double gap = switch (d) {
                    case UP -> ey - (by + 1);
                    case DOWN -> by - ey;
                    case EAST -> ex - (bx + 1);
                    case WEST -> bx - ex;
                    case SOUTH -> ez - (bz + 1);
                    case NORTH -> bz - ez;
                };
                int nx = bx - d.x(), ny = by - d.y(), nz = bz - d.z();
                boolean nb = neighbours != null && neighbourOk(d) && neighbours.clickable(nx, ny, nz, d) && gap + 1 > 0.05;
                double g = nb ? gap + 1 : gap;
                if (g <= 0.05) continue;
                int qx = nb ? nx : bx, qy = nb ? ny : by, qz = nb ? nz : bz;
                // rank: neighbour+single 3, neighbour+split 2, air+single 1, air+split 0; larger gap breaks ties
                Click c = aimOn(d, cys, ex, ey, ez, qx, qy, qz, true, singleOnly, nb);
                int rank = (nb ? 2 : 0) + 1;
                if (c == null && !singleOnly) { c = aimOn(d, cys, ex, ey, ez, qx, qy, qz, false, false, nb); rank--; }
                if (c == null) continue;
                if (rank > bestRank || rank == bestRank && g > bestGap) { best = c; bestRank = rank; bestGap = g; }
            }
            return best;
        }

        private @Nullable Click aimOn(Direction d, float[] cys, double ex, double ey, double ez, int bx, int by, int bz,
                                      boolean needLook, boolean anyLookInRule, boolean neighbour) {
            float[] grid = needLook ? new float[] {0.5f, 0.2f, 0.8f, 0.35f, 0.65f} : new float[] {0.5f};
            for (float cy : cys) {
                for (float u : grid) {
                    for (float v : grid) {
                        float cx, cyy, cz;
                        switch (d) {
                            case UP -> { cx = u; cyy = 1f; cz = v; }
                            case DOWN -> { cx = u; cyy = 0f; cz = v; }
                            case EAST -> { cx = 1f; cyy = cy == 0.5f ? v : cy; cz = u; }
                            case WEST -> { cx = 0f; cyy = cy == 0.5f ? v : cy; cz = u; }
                            case SOUTH -> { cx = u; cyy = cy == 0.5f ? v : cy; cz = 1f; }
                            default -> { cx = u; cyy = cy == 0.5f ? v : cy; cz = 0f; }
                        }
                        double dx = bx + cx - ex, dy = by + cyy - ey, dz = bz + cz - ez;
                        double h = Math.sqrt(dx * dx + dz * dz);
                        float yaw = yawOf(dx, dz);
                        float pitch = (float) Math.toDegrees(-Math.atan2(dy, h));
                        float[] o = orientation(yaw, pitch);
                        // one rotation does both only if the look is well inside the rule (not near a quadrant edge)
                        if (o != null && o[0] == wrap(yaw) && o[1] == pitch) return new Click(d, cx, cyy, cz, yaw, pitch, yaw, pitch, neighbour);
                        if (anyLookInRule && lookOk(dx, dy, dz)) return new Click(d, cx, cyy, cz, yaw, pitch, yaw, pitch, neighbour);
                        if (needLook) continue;
                        return o == null ? null : new Click(d, cx, cyy, cz, yaw, pitch, o[0], o[1], neighbour);
                    }
                }
            }
            return null;
        }

        /**
         * A rotation that satisfies the look rule, as close to the current look (yaw/pitch) as the rule allows, so the
         * turn is small; {@code null} if none could be built (shouldn't happen).
         */
        float @Nullable [] orientation(float lookYaw, float lookPitch) {
            float[] o = switch (rule) {
                case NONE -> new float[] {lookYaw, lookPitch};
                case HORIZONTAL -> new float[] {clampYaw(lookYaw, yawOfDir(dir), 25f), lookPitch};
                case NEAREST -> dir == Direction.UP ? new float[] {lookYaw, -85f}
                    : dir == Direction.DOWN ? new float[] {lookYaw, 85f}
                    : new float[] {clampYaw(lookYaw, yawOfDir(dir), 25f), Math.max(-30f, Math.min(30f, lookPitch))};
                case ROTATION16 -> new float[] {seg * 22.5f - segOffset, 75f};
                case DOWNWARD -> new float[] {dir != null ? clampYaw(lookYaw, yawOfDir(dir), 25f) : lookYaw, 80f};
                case UPWARD -> new float[] {dir != null ? clampYaw(lookYaw, yawOfDir(dir), 25f) : lookYaw, -80f};
            };
            o[0] = wrap(o[0]);
            return rotationOk(o[0], o[1]) ? o : null;
        }
    }

    /**
     * A face to click and the cursor point on it; {@code yaw/pitch} look at that point, {@code oyaw/opitch} is the
     * rotation the server must have when the place packet arrives (it orients the block by it). Equal unless split.
     */
    public record Click(Direction face, float cx, float cy, float cz, float yaw, float pitch, float oyaw, float opitch,
                        boolean neighbour) {
        public boolean split() { return yaw != oyaw || pitch != opitch; }
    }

    /** Whether face {@code face} of the existing block at (x,y,z) can be clicked to place against it. */
    public interface NeighbourProbe {
        boolean clickable(int x, int y, int z, Direction face);
    }

    /** Minecraft yaw facing a horizontal direction. */
    static float yawOfDir(@Nullable Direction d) {
        if (d == null) return 0f;
        return switch (d) {
            case WEST -> 90f;
            case NORTH -> 180f;
            case EAST -> -90f;
            default -> 0f;
        };
    }

    /** The yaw within {@code half} degrees of {@code center} that is nearest to {@code yaw}. */
    static float clampYaw(float yaw, float center, float half) {
        float delta = wrap(yaw - center);
        return center + Math.max(-half, Math.min(half, delta));
    }

    static float wrap(float a) {
        a %= 360f;
        if (a >= 180f) a -= 360f;
        if (a < -180f) a += 360f;
        return a;
    }

    /** Which faces give the same placed state as the recipe's face. */
    public enum FaceMode {
        /** Only the recipe's face (the block faces the clicked face: shulker boxes, rods, hoppers, wall mounts...). */
        EXACT,
        /** Any face on the same axis (pillars: axis = clicked face's axis). */
        AXIS,
        /** Any face. */
        ANY,
        /** Stairs / slabs top half: the DOWN face, or a side face clicked in its upper half. */
        TOP,
        /** Stairs / slabs bottom half: the UP face, or a side face clicked in its lower half. */
        BOTTOM,
        /** Only the UP face (trapdoor bottom half; second click of a double slab). */
        UP_ONLY,
        /** Any face but UP (trapdoor top half). */
        NOT_UP;

        /** Allowed cursor heights on face {@code d} (0.5 = anywhere), or {@code null} if clicking {@code d} gives another state. */
        float @Nullable [] cursorYs(Direction d, Direction recipeFace) {
            boolean side = d.getAxis().isHorizontal();
            return switch (this) {
                case EXACT -> d == recipeFace ? new float[] {0.5f} : null;
                case AXIS -> d.getAxis() == recipeFace.getAxis() ? new float[] {0.5f} : null;
                case ANY -> new float[] {0.5f};
                case TOP -> d == Direction.DOWN ? new float[] {0.5f} : side ? new float[] {0.75f, 0.9f, 0.6f} : null;
                case BOTTOM -> d == Direction.UP ? new float[] {0.5f} : side ? new float[] {0.25f, 0.1f, 0.4f} : null;
                case UP_ONLY -> d == Direction.UP ? new float[] {0.5f} : null;
                case NOT_UP -> d == Direction.UP ? null : new float[] {0.5f};
            };
        }
    }

    private static final Set<String> FACE_OPPOSITE_PLAYER = Set.of(
        "furnace", "smoker", "blast_furnace", "carved_pumpkin", "jack_o_lantern", "lectern", "stonecutter", "loom",
        "beehive", "bee_nest", "ender_chest", "chest", "trapped_chest", "repeater", "comparator", "chiseled_bookshelf",
        "decorated_pot", "vault", "calibrated_sculk_sensor", "crafter");
    private static final Set<String> FACE_PLAYER = Set.of("campfire", "soul_campfire");
    private static final Set<String> SIX_WAY_OPPOSITE_LOOK = Set.of("piston", "sticky_piston", "dispenser", "dropper", "barrel");
    private static final Set<String> CLICKED_FACE = Set.of(
        "end_rod", "lightning_rod", "amethyst_cluster", "large_amethyst_bud", "medium_amethyst_bud", "small_amethyst_bud",
        "shulker_box");
    private static final Set<String> FACE_ATTACHED = Set.of("lever", "grindstone");
    private static final Set<String> STANDING_OR_WALL = Set.of("torch", "soul_torch", "redstone_torch");
    private static final Set<String> COUNTS = Set.of("layers", "pickles", "candles", "eggs", "flower_amount", "segment_amount");

    /** Ordered candidate recipes for a target state. Never empty. */
    public static List<Recipe> recipes(TargetState t) {
        String n = t.blockName();
        List<Recipe> out = new ArrayList<>(4);
        String axis = t.prop("axis"), facing = t.prop("facing"), half = t.prop("half"), type = t.prop("type");
        String rotation = t.prop("rotation"), face = t.prop("face");
        Direction f = facing != null ? dir(facing) : null;

        if (n.endsWith("_slab")) {
            if ("top".equals(type)) out.add(rec(Direction.DOWN, FaceMode.TOP, LookRule.NONE, null));
            else if ("double".equals(type)) out.add(rec(Direction.UP, FaceMode.UP_ONLY, LookRule.NONE, null).withClicks(2));
            else out.add(rec(Direction.UP, FaceMode.BOTTOM, LookRule.NONE, null));
        } else if (n.endsWith("_stairs") && f != null) {
            boolean top = "top".equals(half);
            out.add(rec(top ? Direction.DOWN : Direction.UP, top ? FaceMode.TOP : FaceMode.BOTTOM, LookRule.HORIZONTAL, f));
        } else if (n.endsWith("_trapdoor") && f != null) {
            boolean top = "top".equals(half);
            out.add(rec(top ? Direction.DOWN : Direction.UP, top ? FaceMode.NOT_UP : FaceMode.UP_ONLY, LookRule.HORIZONTAL, f.invert()));
        } else if ((n.endsWith("_door") || n.endsWith("_fence_gate") || n.endsWith("_bed") || FACE_PLAYER.contains(n)) && f != null) {
            out.add(rec(Direction.UP, FaceMode.ANY, LookRule.HORIZONTAL, f));
        } else if (n.endsWith("anvil") && f != null) {                // facing = player direction clockwise
            out.add(rec(Direction.UP, FaceMode.ANY, LookRule.HORIZONTAL, counterClockwise(f)));
        } else if ((n.equals("chest") || n.equals("trapped_chest")) && f != null) {
            // top/bottom face only: a side face clicked while sneaking would join whatever chest is behind it
            out.add(rec(Direction.UP, FaceMode.AXIS, LookRule.HORIZONTAL, f.invert()));
        } else if (n.equals("crafter") && t.prop("orientation") != null) {
            // orientation = <front>_<top>: front = nearest look direction, opposite; top = up for a sideways front,
            // else from the horizontal look (front down: top = look opposite; front up: top = look)
            String[] ft = t.prop("orientation").split("_");
            Direction front = dir(ft[0]), top = dir(ft.length > 1 ? ft[1] : "up");
            if (front.getAxis().isHorizontal()) out.add(rec(Direction.UP, FaceMode.ANY, LookRule.NEAREST, front.invert()));
            else if (front == Direction.DOWN) out.add(rec(Direction.UP, FaceMode.ANY, LookRule.UPWARD, top.invert()));
            else out.add(rec(Direction.UP, FaceMode.ANY, LookRule.DOWNWARD, top));
        } else if ((FACE_OPPOSITE_PLAYER.contains(n) || n.endsWith("_glazed_terracotta")) && f != null) {
            out.add(rec(Direction.UP, FaceMode.ANY, LookRule.HORIZONTAL, f.invert()));
        } else if (n.equals("observer") && f != null) {               // faces where the player looks
            out.add(rec(Direction.UP, FaceMode.ANY, LookRule.NEAREST, f));
        } else if (SIX_WAY_OPPOSITE_LOOK.contains(n) && f != null) {
            out.add(rec(Direction.UP, FaceMode.ANY, LookRule.NEAREST, f.invert()));
        } else if ((CLICKED_FACE.contains(n) || n.endsWith("_shulker_box")) && f != null) {
            out.add(rec(f, FaceMode.EXACT, LookRule.NONE, null));
        } else if (n.equals("hopper") && f != null) {
            // facing = clicked face opposite, and a vertical result is always down: top OR bottom face gives "down"
            out.add(f == Direction.DOWN ? rec(Direction.UP, FaceMode.AXIS, LookRule.NONE, null)
                : rec(f.invert(), FaceMode.EXACT, LookRule.NONE, null));
        } else if ((n.endsWith("_button") || FACE_ATTACHED.contains(n)) && face != null && f != null) {
            switch (face) {
                case "floor" -> out.add(rec(Direction.UP, FaceMode.ANY, LookRule.DOWNWARD, f));
                case "ceiling" -> out.add(rec(Direction.DOWN, FaceMode.ANY, LookRule.UPWARD, f));
                default -> out.add(rec(f, FaceMode.EXACT, LookRule.HORIZONTAL, f.invert()));   // wall: look at the wall
            }
        } else if ((n.contains("wall_") || n.equals("ladder") || n.equals("cocoa") || n.equals("tripwire_hook"))
                   && f != null && f.getAxis().isHorizontal()) {
            out.add(rec(f, FaceMode.EXACT, LookRule.HORIZONTAL, f.invert()));   // look toward the supporting wall
        } else if (STANDING_OR_WALL.contains(n) || n.endsWith("_coral_fan")) {   // floor variant: look down at it
            out.add(rec(Direction.UP, FaceMode.ANY, LookRule.DOWNWARD, null));
        } else if (rotation != null) {
            boolean head = n.endsWith("_head") || n.endsWith("_skull");
            out.add(new Recipe(Direction.UP, FaceMode.ANY, LookRule.ROTATION16, null, parse(rotation), head ? 0f : 180f, 1));
        } else if (axis != null) {
            out.add(rec(switch (axis) { case "x" -> Direction.EAST; case "z" -> Direction.SOUTH; default -> Direction.UP; },
                FaceMode.AXIS, LookRule.NONE, null));
        } else if (n.endsWith("lantern") && t.prop("hanging") != null) {
            out.add("true".equals(t.prop("hanging"))
                ? rec(Direction.DOWN, FaceMode.ANY, LookRule.UPWARD, null)
                : rec(Direction.UP, FaceMode.ANY, LookRule.DOWNWARD, null));
        } else if (f != null) {                                        // unknown directional block: best generic guess
            out.add(f.getAxis().isHorizontal()
                ? rec(Direction.UP, FaceMode.ANY, LookRule.HORIZONTAL, f.invert())
                : rec(Direction.UP, FaceMode.ANY, LookRule.NEAREST, f.invert()));
        } else {
            out.add(rec(Direction.UP, FaceMode.ANY, LookRule.NONE, null));
        }

        for (String c : COUNTS) {                                     // multi-count blocks: N clicks into the cell
            String v = t.prop(c);
            if (v != null) out.set(0, out.get(0).withClicks(Math.max(1, parse(v))));
        }

        // fallbacks for directional rules, so the check-and-retry loop converges if a rule above is wrong
        Recipe first = out.get(0);
        if (first.rule() == LookRule.HORIZONTAL || first.rule() == LookRule.NEAREST) {
            for (Direction d : Direction.values()) {
                if (d == first.dir()) continue;
                if (first.rule() == LookRule.HORIZONTAL && !d.getAxis().isHorizontal()) continue;
                out.add(new Recipe(first.face(), first.mode(), first.rule(), d, 0, 0f, first.clicks()));
            }
        }
        return out;
    }

    /**
     * Second half of a double chest whose partner is already down (a single chest, same facing) in direction
     * {@code partnerDir}: sneak-click the face pointing away from the partner — vanilla then joins exactly that chest
     * (and takes its facing), and the partner turns into the other half on its own.
     */
    public static Recipe chestPair(Direction partnerDir) {
        return rec(partnerDir.invert(), FaceMode.EXACT, LookRule.NONE, null);
    }

    private static Recipe rec(Direction face, FaceMode mode, LookRule rule, @Nullable Direction dir) {
        return new Recipe(face, mode, rule, dir, 0, 0f, 1);
    }

    /** Player-facing direction for a horizontal look (vanilla Direction.fromYRot). */
    static Direction horizontalOf(double dx, double dz) {
        float yaw = yawOf(dx, dz);
        int q = Math.floorMod(Math.round(yaw / 90f), 4);
        return switch (q) {
            case 0 -> Direction.SOUTH;
            case 1 -> Direction.WEST;
            case 2 -> Direction.NORTH;
            default -> Direction.EAST;
        };
    }

    /** Vanilla "nearest looking direction": the dominant axis of the look vector. */
    static Direction nearestOf(double dx, double dy, double dz) {
        double ax = Math.abs(dx), ay = Math.abs(dy), az = Math.abs(dz);
        if (ay >= ax && ay >= az) return dy > 0 ? Direction.UP : Direction.DOWN;
        if (ax >= az) return dx > 0 ? Direction.EAST : Direction.WEST;
        return dz > 0 ? Direction.SOUTH : Direction.NORTH;
    }

    /** Minecraft yaw of a horizontal direction vector: south 0, west 90, north 180, east -90. */
    static float yawOf(double dx, double dz) {
        return (float) Math.toDegrees(Math.atan2(-dx, dz));
    }

    private static Direction counterClockwise(Direction d) {
        return switch (d) {
            case NORTH -> Direction.WEST;
            case WEST -> Direction.SOUTH;
            case SOUTH -> Direction.EAST;
            case EAST -> Direction.NORTH;
            default -> d;
        };
    }

    static Direction dir(String s) {
        return switch (s) {
            case "down" -> Direction.DOWN;
            case "up" -> Direction.UP;
            case "north" -> Direction.NORTH;
            case "south" -> Direction.SOUTH;
            case "west" -> Direction.WEST;
            default -> Direction.EAST;
        };
    }

    private static int parse(String v) {
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
