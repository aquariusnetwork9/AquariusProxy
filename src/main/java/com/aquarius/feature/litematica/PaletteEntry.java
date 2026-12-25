package com.aquarius.feature.litematica;

import com.aquarius.mc.item.ItemData;
import org.jspecify.annotations.Nullable;

import java.util.Map;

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

    public String blockName() { return blockName; }

    public Map<String, String> props() { return props; }

    public boolean isAir() { return air; }

    public boolean isSecondary() { return secondary; }

    public @Nullable ItemData placeItem() { return placeItem; }

    public boolean placeable() { return !air && !secondary && placeItem != null; }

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
