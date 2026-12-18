package com.aquariusnetwork.sentry.watch;

import com.aquarius.cache.data.entity.Entity;
import com.aquarius.cache.data.entity.EntityLiving;
import com.aquariusnetwork.sentry.core.Attribution;
import com.aquariusnetwork.sentry.core.Confidence;
import com.aquariusnetwork.sentry.core.Names;
import org.geysermc.mcprotocollib.protocol.data.game.entity.EquipmentSlot;
import org.geysermc.mcprotocollib.protocol.data.game.entity.metadata.EntityMetadata;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;

import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

import static com.aquarius.Globals.CACHE;

/** An entity as it was when a packet about it arrived (captured on the network thread). */
public record Who(int id, String type, String name, UUID uuid, boolean player, boolean self,
                  double x, double y, double z, Map<EquipmentSlot, ItemStack> equipment) {

    public static Who of(int entityId) {
        try {
            int selfId = CACHE.getPlayerCache().getEntityId();
            if (entityId == selfId) {
                Map<EquipmentSlot, ItemStack> eq = new EnumMap<>(EquipmentSlot.class);
                try {
                    eq.putAll(CACHE.getPlayerCache().getEquipment());
                } catch (Throwable ignored) {
                }
                UUID u = null;
                try {
                    u = CACHE.getProfileCache().getProfile().getId();
                } catch (Throwable ignored) {
                }
                return new Who(entityId, "player", Names.selfName(), u, true, true,
                    CACHE.getPlayerCache().getX(), CACHE.getPlayerCache().getY(), CACHE.getPlayerCache().getZ(), eq);
            }
            Entity e = CACHE.getEntityCache().get(entityId);
            if (e == null) return null;
            String type = Names.entityType(e.getEntityType());
            boolean player = type.equals("player");
            String name = player ? Names.playerNameOrUuid(e.getUuid()) : customName(e, type);
            Map<EquipmentSlot, ItemStack> eq = new EnumMap<>(EquipmentSlot.class);
            if (e instanceof EntityLiving l && l.getEquipment() != null) eq.putAll(l.getEquipment());
            return new Who(entityId, type, name, e.getUuid(), player, false, e.getX(), e.getY(), e.getZ(), eq);
        } catch (Throwable t) {
            return null;
        }
    }

    /** "a zombie", or its name tag in quotes */
    private static String customName(Entity e, String type) {
        Object v = meta(e, 2);
        if (v instanceof java.util.Optional<?> o && o.isPresent() && o.get() instanceof net.kyori.adventure.text.Component c) {
            return type + " \"" + Names.plain(c) + "\"";
        }
        return type;
    }

    public static Object meta(Entity e, int index) {
        try {
            EntityMetadata<?, ?> m = e.getMetadata().get(index);
            return m == null ? null : m.getValue();
        } catch (Throwable t) {
            return null;
        }
    }

    public ItemStack mainHand() {
        return equipment == null ? null : equipment.get(EquipmentSlot.MAIN_HAND);
    }

    public Attribution confirmed(String reason) {
        return new Attribution(name, player ? uuid : null, id, self, Confidence.CONFIRMED, reason, -1);
    }

    public String pos() {
        return Names.pos(x, y, z);
    }
}
