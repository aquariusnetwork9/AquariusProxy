package com.aquarius.feature.litematica;

import com.aquarius.mc.block.Block;
import com.aquarius.mc.block.BlockRegistry;
import com.aquarius.mc.block.BlockStatePropertyDefinition;
import com.aquarius.mc.block.BlockStatePropertyRegistry;
import com.aquarius.mc.block.properties.api.Property;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The exact block state a schematic cell wants: block + its schematic properties, resolved to a state id. Matching a
 * placed block against it ignores the properties the world derives on its own (connections, power, water, ages...),
 * so a correctly placed stair still matches when its {@code shape} is computed from neighbours, and a fence matches
 * whatever it connects to.
 */
public final class TargetState {
    /** Properties the game derives from neighbours / runtime, never from how the block was placed. */
    static final Set<String> DERIVED = Set.of(
        "shape",                                     // stairs (from neighbours), rails are placed by neighbours too
        "north", "south", "east", "west", "up", "down", // fences, walls, panes, vines, mushroom blocks, redstone wire
        "waterlogged", "powered", "power", "lit", "triggered", "enabled", "snowy", "persistent", "distance",
        "age", "stage", "moisture", "in_wall", "occupied", "extended", "short", "attached", "disarmed",
        "has_book", "has_record", "bottom", "drag", "unstable", "honey_level", "signal_fire", "locked",
        "conditional", "instrument", "level", "hatch", "eggs_bottom", "berries", "inverted", "has_bottle_0",
        "has_bottle_1", "has_bottle_2", "candles_lit", "cracked", "bloom", "can_summon", "shrieking", "tip",
        "thickness", "sculk_sensor_phase", "ominous", "trial_spawner_state", "vault_state", "crafting",
        "natural", "tilt", "slot_0_occupied", "slot_1_occupied", "slot_2_occupied",
        "slot_3_occupied", "slot_4_occupied", "slot_5_occupied", "flower_amount", "segment_amount",
        "dusted", "leaves", "hinge", "type_chest");

    /** Properties set by right-clicking the placed block (handled as a follow-up, not at placement). */
    static final Set<String> TOGGLED = Set.of("open", "delay", "mode", "note");

    private final Block block;
    private final Map<String, String> props;    // schematic properties, sorted by name
    private final int stateId;                  // -1 when no state matched exactly

    private TargetState(Block block, Map<String, String> props, int stateId) {
        this.block = block;
        this.props = props;
        this.stateId = stateId;
    }

    /** Resolve a schematic block name + properties, or {@code null} if the block isn't in the registry. */
    public static @Nullable TargetState resolve(String blockName, Map<String, String> props) {
        Block b = BlockRegistry.REGISTRY.get(BlockItemMapping.strip(blockName));
        if (b == null) return null;
        Map<String, String> sorted = Collections.unmodifiableMap(new TreeMap<>(props));
        return new TargetState(b, sorted, findState(b, sorted));
    }

    private static int findState(Block b, Map<String, String> props) {
        BlockStatePropertyDefinition def = BlockStatePropertyRegistry.STATES.get(b.id());
        if (def == null) return b.minStateId();
        int best = -1, bestScore = -1;
        for (int off = 0; off <= b.maxStateId() - b.minStateId(); off++) {
            IdentityHashMap<Property<?>, Comparable<?>> vals = def.getStates().get(off);
            if (vals == null) continue;
            int score = 0;
            boolean ok = true;
            for (var e : vals.entrySet()) {
                String want = props.get(e.getKey().getName());
                if (want == null) continue;
                if (want.equals(valueName(e.getKey(), e.getValue()))) score++;
                else { ok = false; break; }
            }
            if (ok && score > bestScore) { best = b.minStateId() + off; bestScore = score; }
        }
        return best;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static String valueName(Property p, Comparable v) {
        return p.getName(v);
    }

    public Block block() { return block; }
    public String blockName() { return block.name(); }
    public Map<String, String> props() { return props; }
    public int stateId() { return stateId; }
    public @Nullable String prop(String name) { return props.get(name); }

    /** Value of property {@code name} in world state {@code stateId}, or {@code null} if that state lacks it. */
    public static @Nullable String propOf(int stateId, Block block, String name) {
        BlockStatePropertyDefinition def = BlockStatePropertyRegistry.STATES.get(block.id());
        if (def == null || stateId < block.minStateId() || stateId > block.maxStateId()) return null;
        var vals = def.getStates().get(stateId - block.minStateId());
        if (vals == null) return null;
        for (var e : vals.entrySet()) if (e.getKey().getName().equals(name)) return valueName(e.getKey(), e.getValue());
        return null;
    }

    /** True when the world block (id + state) is this target, ignoring derived properties. With {@code withToggles}
     *  false, right-click properties (open, repeater delay, ...) are ignored too — "placed correctly, adjust next". */
    public boolean matches(int worldStateId, @Nullable Block worldBlock, boolean withToggles) {
        if (worldBlock == null || worldBlock.id() != block.id()) return false;
        if (stateId == worldStateId) return true;
        for (var e : props.entrySet()) {
            String k = e.getKey();
            if (derived(k)) continue;
            if (!withToggles && toggled(k)) continue;
            if (k.equals("type") && block.name().endsWith("chest")) continue;   // left/right join is automatic
            String actual = propOf(worldStateId, worldBlock, k);
            if (actual != null && !actual.equals(e.getValue())) return false;
        }
        return true;
    }

    /** The first right-click property whose value still differs in the world, or {@code null} when none does. */
    public @Nullable String pendingToggle(int worldStateId, Block worldBlock) {
        for (String k : props.keySet()) {
            if (!toggled(k)) continue;
            String want = props.get(k);
            if (want == null) continue;
            String actual = propOf(worldStateId, worldBlock, k);
            if (actual != null && !actual.equals(want)) return k;
        }
        return null;
    }

    /** A lever's "powered" is its on/off switch (set by right-clicking it), not something the world derives. */
    private boolean leverPowered(String k) { return k.equals("powered") && block.name().equals("lever"); }

    boolean derived(String k) { return DERIVED.contains(k) && !leverPowered(k); }

    boolean toggled(String k) { return TOGGLED.contains(k) || leverPowered(k); }

    @Override
    public String toString() {
        return props.isEmpty() ? block.name() : block.name() + props;
    }
}
