package com.aquariusnetwork.sentry.core;

import com.aquarius.feature.player.World;
import com.aquarius.mc.block.Block;
import com.aquarius.mc.block.BlockRegistry;
import com.aquarius.mc.block.properties.api.Property;
import com.aquarius.mc.dimension.DimensionData;
import com.aquarius.mc.enchantment.EnchantmentData;
import com.aquarius.mc.enchantment.EnchantmentRegistry;
import com.aquarius.mc.item.ItemData;
import com.aquarius.mc.item.ItemRegistry;
import com.aquarius.util.ComponentSerializer;
import net.kyori.adventure.text.Component;
import org.geysermc.mcprotocollib.auth.GameProfile;
import org.geysermc.mcprotocollib.protocol.data.game.PlayerListEntry;
import org.geysermc.mcprotocollib.protocol.data.game.entity.type.EntityType;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentTypes;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponents;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.ItemEnchantments;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.aquarius.Globals.BLOCK_DATA;
import static com.aquarius.Globals.CACHE;

/** Turning ids into readable names. Every method is null-safe and never throws. */
public final class Names {
    private Names() {}

    public static String dimension() {
        try {
            DimensionData d = World.getCurrentDimension();
            if (d == null) return "unknown";
            String n = d.name();
            int i = n.indexOf(':');
            return i >= 0 ? n.substring(i + 1) : n;
        } catch (Throwable t) {
            return "unknown";
        }
    }

    public static Block block(int stateId) {
        try {
            return BLOCK_DATA.getBlockDataFromBlockStateId(stateId);
        } catch (Throwable t) {
            return null;
        }
    }

    public static String blockName(int stateId) {
        Block b = block(stateId);
        return b != null ? b.name() : "state#" + stateId;
    }

    public static String blockNameById(int blockId) {
        try {
            Block b = BlockRegistry.REGISTRY.get(blockId);
            if (b != null) return b.name();
        } catch (Throwable ignored) {
        }
        return "block#" + blockId;
    }

    public static boolean isAir(String name) {
        return name.equals("air") || name.equals("cave_air") || name.equals("void_air");
    }

    /** Offset of this state from its block's first state; for water/lava this is the fluid level (0 = source). */
    public static int stateOffset(int stateId) {
        Block b = block(stateId);
        return b == null ? 0 : stateId - b.minStateId();
    }

    /** "open: false→true, powered: false→true" for two states of the same block. */
    public static String stateDiff(int oldState, int newState) {
        try {
            List<String> parts = new ArrayList<>();
            for (Property<?> p : World.getBlockStateProperties(newState)) {
                String a = propValue(oldState, p);
                String b = propValue(newState, p);
                if (a != null && b != null && !a.equals(b)) parts.add(p.getName() + ": " + a + "→" + b);
            }
            return String.join(", ", parts);
        } catch (Throwable t) {
            return "";
        }
    }

    /** All properties that differ, as name → [old, new]. */
    public static Map<String, String[]> stateChanges(int oldState, int newState) {
        Map<String, String[]> out = new LinkedHashMap<>();
        try {
            for (Property<?> p : World.getBlockStateProperties(newState)) {
                String a = propValue(oldState, p);
                String b = propValue(newState, p);
                if (a != null && b != null && !a.equals(b)) out.put(p.getName(), new String[]{a, b});
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static <T extends Comparable<T>> String propValue(int state, Property<T> p) {
        try {
            T v = World.getBlockStateProperty(state, p);
            return v == null ? null : p.getName(v);
        } catch (Throwable t) {
            return null;
        }
    }

    public static String entityType(EntityType t) {
        return t == null ? "unknown" : t.name().toLowerCase(Locale.ROOT);
    }

    public static String playerName(UUID uuid) {
        if (uuid == null) return null;
        try {
            Optional<PlayerListEntry> e = CACHE.getTabListCache().get(uuid);
            if (e.isPresent() && e.get().getName() != null) return e.get().getName();
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static String playerNameOrUuid(UUID uuid) {
        String n = playerName(uuid);
        return n != null ? n : (uuid == null ? "unknown" : uuid.toString());
    }

    public static Integer ping(UUID uuid) {
        try {
            Optional<PlayerListEntry> e = CACHE.getTabListCache().get(uuid);
            if (e.isPresent()) return e.get().getLatency();
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static String gameMode(UUID uuid) {
        try {
            Optional<PlayerListEntry> e = CACHE.getTabListCache().get(uuid);
            if (e.isPresent() && e.get().getGameMode() != null) return e.get().getGameMode().name().toLowerCase(Locale.ROOT);
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static String selfName() {
        try {
            GameProfile p = CACHE.getProfileCache().getProfile();
            if (p != null) return p.getName();
        } catch (Throwable ignored) {
        }
        return "self";
    }

    public static String plain(Component c) {
        if (c == null) return null;
        try {
            return ComponentSerializer.serializePlain(c);
        } catch (Throwable t) {
            return String.valueOf(c);
        }
    }

    public static String itemName(int itemId) {
        try {
            ItemData d = ItemRegistry.REGISTRY.get(itemId);
            if (d != null) return d.name();
        } catch (Throwable ignored) {
        }
        return "item#" + itemId;
    }

    public static String itemName(ItemStack s) {
        return s == null ? "nothing" : itemName(s.getId());
    }

    public static boolean isEmpty(ItemStack s) {
        return s == null || s.getAmount() <= 0 || itemName(s.getId()).equals("air");
    }

    /** "64x diamond_block", plus custom name, enchantments and container contents when present. */
    public static String describe(ItemStack s) {
        if (isEmpty(s)) return "nothing";
        StringBuilder sb = new StringBuilder();
        if (s.getAmount() > 1) sb.append(s.getAmount()).append("x ");
        sb.append(itemName(s));
        DataComponents dc = s.getDataComponents();
        if (dc != null) {
            try {
                Component custom = dc.get(DataComponentTypes.CUSTOM_NAME);
                if (custom != null) sb.append(" named \"").append(plain(custom)).append('"');
            } catch (Throwable ignored) {
            }
            String ench = enchantments(dc);
            if (!ench.isEmpty()) sb.append(" [").append(ench).append(']');
            String contents = containerSummary(dc, 6);
            if (contents != null) sb.append(" {").append(contents).append('}');
        }
        return sb.toString();
    }

    public static String enchantments(DataComponents dc) {
        try {
            ItemEnchantments e = dc.get(DataComponentTypes.ENCHANTMENTS);
            if (e == null || e.getEnchantments() == null || e.getEnchantments().isEmpty()) return "";
            List<String> parts = new ArrayList<>();
            e.getEnchantments().forEach((id, lvl) -> {
                String n = "enchantment#" + id;
                try {
                    EnchantmentData d = EnchantmentRegistry.REGISTRY.get(id);
                    if (d != null) n = d.name();
                } catch (Throwable ignored) {
                }
                parts.add(n + " " + lvl);
            });
            return String.join(", ", parts);
        } catch (Throwable t) {
            return "";
        }
    }

    /** For shulker boxes and other containers carried as items: "12x diamond_block, 1x totem_of_undying (+3 more)". */
    public static String containerSummary(DataComponents dc, int maxEntries) {
        try {
            List<ItemStack> items = dc.get(DataComponentTypes.CONTAINER);
            if (items == null) return null;
            Map<String, Integer> totals = new LinkedHashMap<>();
            for (ItemStack i : items) {
                if (isEmpty(i)) continue;
                totals.merge(itemName(i), i.getAmount(), Integer::sum);
            }
            if (totals.isEmpty()) return "empty";
            List<String> parts = new ArrayList<>();
            int n = 0;
            for (Map.Entry<String, Integer> e : totals.entrySet()) {
                if (n++ >= maxEntries) break;
                parts.add(e.getValue() + "x " + e.getKey());
            }
            if (totals.size() > maxEntries) parts.add("+" + (totals.size() - maxEntries) + " more kinds");
            return String.join(", ", parts);
        } catch (Throwable t) {
            return null;
        }
    }

    /** True for items worth reporting when seen lying on the ground. */
    public static boolean notableGroundItem(ItemStack s) {
        if (isEmpty(s)) return false;
        String n = itemName(s);
        DataComponents dc = s.getDataComponents();
        if (dc != null) {
            try {
                if (dc.get(DataComponentTypes.CUSTOM_NAME) != null) return true;
                List<ItemStack> c = dc.get(DataComponentTypes.CONTAINER);
                if (c != null && c.stream().anyMatch(i -> !isEmpty(i))) return true;
            } catch (Throwable ignored) {
            }
        }
        return n.endsWith("shulker_box") || n.equals("elytra") || n.equals("totem_of_undying")
            || n.equals("enchanted_golden_apple") || n.startsWith("netherite_") || n.equals("beacon")
            || n.equals("dragon_egg") || n.equals("dragon_head") || n.equals("nether_star") || n.equals("mace")
            || n.equals("filled_map") || n.equals("written_book") || n.equals("player_head") || n.equals("end_crystal");
    }

    public static int mapId(ItemStack s) {
        if (s == null || s.getDataComponents() == null) return -1;
        try {
            Integer id = s.getDataComponents().get(DataComponentTypes.MAP_ID);
            return id == null ? -1 : id;
        } catch (Throwable t) {
            return -1;
        }
    }

    public static String fmt(double d) {
        return String.valueOf((long) Math.floor(d));
    }

    public static String pos(double x, double y, double z) {
        return fmt(x) + " " + fmt(y) + " " + fmt(z);
    }
}
