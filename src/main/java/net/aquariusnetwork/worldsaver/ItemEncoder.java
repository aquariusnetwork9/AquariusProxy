package net.aquariusnetwork.worldsaver;

import com.viaversion.nbt.tag.CompoundTag;
import com.viaversion.nbt.tag.ListTag;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import net.kyori.adventure.text.Component;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentTypes;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponents;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.ItemEnchantments;

import java.util.List;
import java.util.Optional;

public final class ItemEncoder {
    private final GameData data;
    private final ServerRegistries registries;

    public ItemEncoder(GameData data, ServerRegistries registries) {
        this.data = data;
        this.registries = registries;
    }

    public CompoundTag encode(ItemStack stack) {
        if (stack == null || stack.getAmount() <= 0) return null;
        String id = data.itemName(stack.getId());
        if (id == null || id.equals("minecraft:air")) return null;
        CompoundTag tag = new CompoundTag();
        tag.putString("id", id);
        tag.putInt("count", stack.getAmount());
        CompoundTag components = components(stack.getDataComponents());
        if (components != null && components.size() > 0) tag.put("components", components);
        return tag;
    }

    public ListTag<CompoundTag> encodeSlots(ItemStack[] items) {
        ListTag<CompoundTag> list = new ListTag<>(CompoundTag.class);
        for (int i = 0; i < items.length; i++) {
            CompoundTag item = encode(items[i]);
            if (item == null) continue;
            item.putByte("Slot", (byte) i);
            list.add(item);
        }
        return list;
    }

    private CompoundTag components(DataComponents dc) {
        if (dc == null) return null;
        CompoundTag out = new CompoundTag();
        Integer damage = dc.get(DataComponentTypes.DAMAGE);
        if (damage != null && damage > 0) out.putInt("minecraft:damage", damage);
        Component name = dc.get(DataComponentTypes.CUSTOM_NAME);
        if (name != null) out.put("minecraft:custom_name", TextNbt.encode(name, data.modern));
        enchantments(out, "minecraft:enchantments", dc.get(DataComponentTypes.ENCHANTMENTS));
        enchantments(out, "minecraft:stored_enchantments", dc.get(DataComponentTypes.STORED_ENCHANTMENTS));
        List<?> container = dc.get(DataComponentTypes.CONTAINER);
        if (container != null) {
            ListTag<CompoundTag> list = new ListTag<>(CompoundTag.class);
            for (int i = 0; i < container.size(); i++) {
                Object o = container.get(i);
                if (o instanceof Optional<?> opt) o = opt.orElse(null);
                if (!(o instanceof ItemStack stack)) continue;
                CompoundTag item = encode(stack);
                if (item == null) continue;
                CompoundTag slot = new CompoundTag();
                slot.putInt("slot", i);
                slot.put("item", item);
                list.add(slot);
            }
            if (list.size() > 0) out.put("minecraft:container", list);
        }
        return out;
    }

    private void enchantments(CompoundTag out, String key, ItemEnchantments ench) {
        if (ench == null || ench.getEnchantments().isEmpty()) return;
        CompoundTag levels = new CompoundTag();
        for (Int2IntMap.Entry e : ench.getEnchantments().int2IntEntrySet()) {
            String id = registries.enchantment(e.getIntKey());
            if (id != null) levels.putInt(id, e.getIntValue());
        }
        if (levels.size() == 0) return;
        if (data.modern) {
            out.put(key, levels);
        } else {
            CompoundTag wrap = new CompoundTag();
            wrap.put("levels", levels);
            out.put(key, wrap);
        }
    }
}
