package com.aquarius.feature.litematica;

import com.aquarius.mc.block.Direction;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

// Based on vanilla 1.21.4 getStateForPlacement. Grim's RotationPlace accepts the rotation before or after the place,
// so the bot places with the orientation rotation, then looks at the block in the same tick.
public final class PlacementSolver {
    private PlacementSolver() {}

    public enum LookRule { NONE, HORIZONTAL, NEAREST, ROTATION16, DOWNWARD, UPWARD }

    public record Recipe(Direction face, FaceMode mode, LookRule rule, @Nullable Direction dir, int seg, float segOffset,
                         int clicks) {
        Recipe withClicks(int n) { return new Recipe(face, mode, rule, dir, seg, segOffset, n); }

        public boolean lookOk(double dx, double dy, double dz) {
            return switch (rule) {
                case NONE -> true;
                case HORIZONTAL -> horizontalOf(dx, dz) == dir;
                case NEAREST -> nearestOf(dx, dy, dz) == dir;
                case ROTATION16 -> {
                    float yaw = yawOf(dx, dz) + segOffset;
                    int s = Math.floorMod(Math.round(yaw * 16f / 360f), 16);
                    yield s == seg && nearestOf(dx, dy, dz) == Direction.DOWN;
                }
                case DOWNWARD -> nearestOf(dx, dy, dz) == Direction.DOWN && (dir == null || horizontalOf(dx, dz) == dir);
                case UPWARD -> nearestOf(dx, dy, dz) == Direction.UP && (dir == null || horizontalOf(dx, dz) == dir);
            };
        }

        boolean neighbourOk(Direction d) {
            if (rule == LookRule.DOWNWARD || rule == LookRule.ROTATION16) return d == Direction.UP;
            if (rule == LookRule.UPWARD) return d == Direction.DOWN;
            if (mode == FaceMode.NOT_UP) return d == Direction.DOWN;
            return true;
        }

        public boolean rotationOk(float yaw, float pitch) {
            double y = Math.toRadians(yaw), p = Math.toRadians(pitch);
            return lookOk(-Math.sin(y) * Math.cos(p), -Math.sin(p), Math.cos(y) * Math.cos(p));
        }

        public @Nullable Click clickFrom(double ex, double ey, double ez, int bx, int by, int bz) {
            return clickFrom(ex, ey, ez, bx, by, bz, false, null);
        }

        public @Nullable Click clickFrom(double ex, double ey, double ez, int bx, int by, int bz, boolean singleOnly) {
            return clickFrom(ex, ey, ez, bx, by, bz, singleOnly, null);
        }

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
                        if (o != null && o[0] == wrap(yaw) && o[1] == pitch) return new Click(d, cx, cyy, cz, yaw, pitch, yaw, pitch, neighbour);
                        if (anyLookInRule && lookOk(dx, dy, dz)) return new Click(d, cx, cyy, cz, yaw, pitch, yaw, pitch, neighbour);
                        if (needLook) continue;
                        return o == null ? null : new Click(d, cx, cyy, cz, yaw, pitch, o[0], o[1], neighbour);
                    }
                }
            }
            return null;
        }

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

    public record Click(Direction face, float cx, float cy, float cz, float yaw, float pitch, float oyaw, float opitch,
                        boolean neighbour) {
        public boolean split() { return yaw != oyaw || pitch != opitch; }
    }

    public interface NeighbourProbe {
        boolean clickable(int x, int y, int z, Direction face);
    }

    static float yawOfDir(@Nullable Direction d) {
        if (d == null) return 0f;
        return switch (d) {
            case WEST -> 90f;
            case NORTH -> 180f;
            case EAST -> -90f;
            default -> 0f;
        };
    }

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

    public enum FaceMode {
        EXACT,
        AXIS,
        ANY,
        TOP,
        BOTTOM,
        UP_ONLY,
        NOT_UP;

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
        } else if (n.endsWith("anvil") && f != null) {
            out.add(rec(Direction.UP, FaceMode.ANY, LookRule.HORIZONTAL, counterClockwise(f)));
        } else if ((n.equals("chest") || n.equals("trapped_chest")) && f != null) {
            out.add(rec(Direction.UP, FaceMode.AXIS, LookRule.HORIZONTAL, f.invert()));
        } else if (n.equals("crafter") && t.prop("orientation") != null) {
            String[] ft = t.prop("orientation").split("_");
            Direction front = dir(ft[0]), top = dir(ft.length > 1 ? ft[1] : "up");
            if (front.getAxis().isHorizontal()) out.add(rec(Direction.UP, FaceMode.ANY, LookRule.NEAREST, front.invert()));
            else if (front == Direction.DOWN) out.add(rec(Direction.UP, FaceMode.ANY, LookRule.UPWARD, top.invert()));
            else out.add(rec(Direction.UP, FaceMode.ANY, LookRule.DOWNWARD, top));
        } else if ((FACE_OPPOSITE_PLAYER.contains(n) || n.endsWith("_glazed_terracotta")) && f != null) {
            out.add(rec(Direction.UP, FaceMode.ANY, LookRule.HORIZONTAL, f.invert()));
        } else if (n.equals("observer") && f != null) {
            out.add(rec(Direction.UP, FaceMode.ANY, LookRule.NEAREST, f));
        } else if (SIX_WAY_OPPOSITE_LOOK.contains(n) && f != null) {
            out.add(rec(Direction.UP, FaceMode.ANY, LookRule.NEAREST, f.invert()));
        } else if ((CLICKED_FACE.contains(n) || n.endsWith("_shulker_box")) && f != null) {
            out.add(rec(f, FaceMode.EXACT, LookRule.NONE, null));
        } else if (n.equals("hopper") && f != null) {
            out.add(f == Direction.DOWN ? rec(Direction.UP, FaceMode.AXIS, LookRule.NONE, null)
                : rec(f.invert(), FaceMode.EXACT, LookRule.NONE, null));
        } else if ((n.endsWith("_button") || FACE_ATTACHED.contains(n)) && face != null && f != null) {
            switch (face) {
                case "floor" -> out.add(rec(Direction.UP, FaceMode.ANY, LookRule.DOWNWARD, f));
                case "ceiling" -> out.add(rec(Direction.DOWN, FaceMode.ANY, LookRule.UPWARD, f));
                default -> out.add(rec(f, FaceMode.EXACT, LookRule.HORIZONTAL, f.invert()));
            }
        } else if ((n.contains("wall_") || n.equals("ladder") || n.equals("cocoa") || n.equals("tripwire_hook"))
                   && f != null && f.getAxis().isHorizontal()) {
            out.add(rec(f, FaceMode.EXACT, LookRule.HORIZONTAL, f.invert()));
        } else if (STANDING_OR_WALL.contains(n) || n.endsWith("_coral_fan")) {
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
        } else if (f != null) {
            out.add(f.getAxis().isHorizontal()
                ? rec(Direction.UP, FaceMode.ANY, LookRule.HORIZONTAL, f.invert())
                : rec(Direction.UP, FaceMode.ANY, LookRule.NEAREST, f.invert()));
        } else {
            out.add(rec(Direction.UP, FaceMode.ANY, LookRule.NONE, null));
        }

        for (String c : COUNTS) {
            String v = t.prop(c);
            if (v != null) out.set(0, out.get(0).withClicks(Math.max(1, parse(v))));
        }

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

    public static Recipe chestPair(Direction partnerDir) {
        return rec(partnerDir.invert(), FaceMode.EXACT, LookRule.NONE, null);
    }

    private static Recipe rec(Direction face, FaceMode mode, LookRule rule, @Nullable Direction dir) {
        return new Recipe(face, mode, rule, dir, 0, 0f, 1);
    }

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

    static Direction nearestOf(double dx, double dy, double dz) {
        double ax = Math.abs(dx), ay = Math.abs(dy), az = Math.abs(dz);
        if (ay >= ax && ay >= az) return dy > 0 ? Direction.UP : Direction.DOWN;
        if (ax >= az) return dx > 0 ? Direction.EAST : Direction.WEST;
        return dz > 0 ? Direction.SOUTH : Direction.NORTH;
    }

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
