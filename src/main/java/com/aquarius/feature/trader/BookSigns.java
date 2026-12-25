package com.aquarius.feature.trader;

import com.aquarius.cache.data.chunk.Chunk;
import com.aquarius.feature.litematica.SchematicExtras;
import com.aquarius.feature.litematica.TargetState;
import com.aquarius.feature.player.World;
import com.aquarius.mc.block.BlockPos;
import com.viaversion.nbt.io.MNBTIO;
import com.viaversion.nbt.tag.CompoundTag;
import org.geysermc.mcprotocollib.protocol.data.game.level.block.BlockEntityInfo;
import org.geysermc.mcprotocollib.protocol.data.game.level.block.BlockEntityType;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.aquarius.Globals.CACHE;

/**
 * Finds storage labelled with enchantment signs. A sign labels the container it stands on (standing sign) or hangs on
 * (wall sign). Signs next to each other form a row, because a base often has more than one labelled wall with the same
 * enchantments on it and only one of them is meant.
 */
@NullMarked
public final class BookSigns {
    private BookSigns() {}

    public static final int RADIUS = 48;
    /** Signs at most this far apart (on every axis) belong to the same row. */
    private static final int ROW_GAP = 2;

    public record Label(EnchantSignText.Match match, BlockPos sign, BlockPos container, String containerName) {}

    /** {@code distance} = from the bot to the nearest sign of the row. */
    public record Row(List<Label> labels, double distance) {
        public boolean overlaps(Row other) {
            for (Label a : labels) for (Label b : other.labels) if (a.match.enchantment() == b.match.enchantment()) return true;
            return false;
        }
    }

    /** All rows around the bot, longest first. The order does not depend on where the bot stands. */
    public static List<Row> scan(int radius) {
        double px = CACHE.getPlayerCache().getX(), py = CACHE.getPlayerCache().getY(), pz = CACHE.getPlayerCache().getZ();
        int bx = (int) Math.floor(px), by = (int) Math.floor(py), bz = (int) Math.floor(pz);
        List<Label> labels = new ArrayList<>();
        for (int cx = (bx - radius) >> 4; cx <= (bx + radius) >> 4; cx++) {
            for (int cz = (bz - radius) >> 4; cz <= (bz + radius) >> 4; cz++) {
                Chunk chunk = CACHE.getChunkCache().get(cx, cz);
                if (chunk == null) continue;
                List<BlockEntityInfo> bes;
                synchronized (chunk.getBlockEntities()) {
                    bes = new ArrayList<>(chunk.getBlockEntities());
                }
                for (BlockEntityInfo be : bes) {
                    if (be.getType() != BlockEntityType.SIGN && be.getType() != BlockEntityType.HANGING_SIGN) continue;
                    BlockPos at = new BlockPos((cx << 4) + be.getX(), be.getY(), (cz << 4) + be.getZ());
                    if (Math.abs(at.x() - bx) > radius || Math.abs(at.y() - by) > radius || Math.abs(at.z() - bz) > radius) continue;
                    Label l = label(be, at);
                    if (l != null) labels.add(l);
                }
            }
        }
        labels.sort(Comparator.<Label>comparingInt(l -> l.sign.x()).thenComparingInt(l -> l.sign.z()).thenComparingInt(l -> l.sign.y()));
        List<Row> rows = new ArrayList<>();
        for (List<Label> r : rows(labels)) {
            double d = Double.MAX_VALUE;
            for (Label l : r) d = Math.min(d, Math.sqrt(Math.pow(l.sign.x() + 0.5 - px, 2) + Math.pow(l.sign.y() - py, 2) + Math.pow(l.sign.z() + 0.5 - pz, 2)));
            rows.add(new Row(List.copyOf(r), d));
        }
        rows.sort(Comparator.comparingInt((Row r) -> -r.labels.size()));   // stable, so ties keep position order
        return rows;
    }

    static List<List<Label>> rows(List<Label> labels) {
        List<List<Label>> out = new ArrayList<>();
        Set<Label> seen = new HashSet<>();
        for (Label start : labels) {
            if (!seen.add(start)) continue;
            List<Label> row = new ArrayList<>();
            ArrayDeque<Label> todo = new ArrayDeque<>(List.of(start));
            while (!todo.isEmpty()) {
                Label l = todo.poll();
                row.add(l);
                for (Label o : labels) if (!seen.contains(o) && near(l.sign, o.sign)) { seen.add(o); todo.add(o); }
            }
            row.sort(Comparator.comparingInt(labels::indexOf));
            out.add(row);
        }
        return out;
    }

    private static boolean near(BlockPos a, BlockPos b) {
        return Math.abs(a.x() - b.x()) <= ROW_GAP && Math.abs(a.y() - b.y()) <= ROW_GAP && Math.abs(a.z() - b.z()) <= ROW_GAP;
    }

    private static @Nullable Label label(BlockEntityInfo be, BlockPos at) {
        CompoundTag nbt;
        try {
            nbt = be.getNbt() != null && MNBTIO.read(be.getNbt()) instanceof CompoundTag c ? c : null;
        } catch (Throwable e) {
            return null;
        }
        if (nbt == null) return null;
        EnchantSignText.Match m = EnchantSignText.parse(SchematicExtras.side(nbt.getCompoundTag("front_text")).lines());
        if (m == null) m = EnchantSignText.parse(SchematicExtras.side(nbt.getCompoundTag("back_text")).lines());
        if (m == null) return null;
        BlockPos c = labelledBlock(at);
        String name = World.getBlock(c).name();
        return isStorage(name) ? new Label(m, at, c, name) : null;
    }

    /** The block a sign is attached to: behind a wall sign, below any other. */
    private static BlockPos labelledBlock(BlockPos sign) {
        var block = World.getBlock(sign);
        if (block.name().endsWith("_wall_sign")) {
            String facing = TargetState.propOf(World.getBlockStateId(sign), block, "facing");
            if (facing != null) switch (facing) {
                case "north": return new BlockPos(sign.x(), sign.y(), sign.z() + 1);
                case "south": return new BlockPos(sign.x(), sign.y(), sign.z() - 1);
                case "west": return new BlockPos(sign.x() + 1, sign.y(), sign.z());
                case "east": return new BlockPos(sign.x() - 1, sign.y(), sign.z());
                default: break;
            }
        }
        return new BlockPos(sign.x(), sign.y() - 1, sign.z());
    }

    private static boolean isStorage(String n) {
        return n.equals("chest") || n.equals("trapped_chest") || n.equals("barrel") || n.endsWith("shulker_box");
    }
}
