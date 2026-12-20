package com.aquarius.feature.litematica;

import com.aquarius.mc.item.ItemData;
import org.jspecify.annotations.Nullable;

import java.util.Map;

/**
 * One resolved entry of a schematic's block-state palette: the (namespace-stripped) block name, its schematic
 * properties resolved to an exact {@link TargetState}, and the {@link ItemData} needed to place it. An entry is
 * {@link #placeable()} when it is not air, has a placement item, and is not the second half of a two-block block
 * (door / bed / tall-plant top halves come with their bottom half).
 */
public final class PaletteEntry {
    private final String blockName;
    private final Map<String, String> props;
    private final boolean air;
    private final boolean secondary;
    private final @Nullable ItemData placeItem;
    private volatile @Nullable TargetState target;
    private volatile boolean resolved;

    public PaletteEntry(String rawName) {
        this(rawName, Map.of());
    }

    public PaletteEntry(String rawName, Map<String, String> props) {
        this.blockName = BlockItemMapping.canonical(rawName);
        this.props = props;
        this.air = blockName.equals("air") || blockName.equals("cave_air") || blockName.equals("void_air");
        this.secondary = "upper".equals(props.get("half")) && !blockName.endsWith("_stairs") && !blockName.endsWith("_trapdoor")
            || "head".equals(props.get("part"))
            || blockName.equals("piston_head") || blockName.startsWith("attached_");
        this.placeItem = BlockItemMapping.itemFor(rawName);
    }

    /** Namespace-stripped block name, matching {@code World.getBlock(...).name()}. */
    public String blockName() { return blockName; }

    /** Schematic block-state properties (facing, half, axis, ...). */
    public Map<String, String> props() { return props; }

    public boolean isAir() { return air; }

    /** Top half of a door / tall plant, bed head, piston head: placed together with its main part. */
    public boolean isSecondary() { return secondary; }

    /** The item to hold to place this block, or {@code null} if it is not placeable. */
    public @Nullable ItemData placeItem() { return placeItem; }

    /** True when this block should be built. */
    public boolean placeable() { return !air && !secondary && placeItem != null; }

    /** The exact state to build (resolved lazily: needs the block registry). */
    public @Nullable TargetState target() {
        if (!resolved) {
            target = TargetState.resolve(blockName, props);
            resolved = true;
        }
        return target;
    }

    @Override
    public String toString() {
        return props.isEmpty() ? blockName : blockName + props;
    }
}
