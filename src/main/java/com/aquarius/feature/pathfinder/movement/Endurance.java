package com.aquarius.feature.pathfinder.movement;

import com.aquarius.mc.enchantment.EnchantmentData;
import com.aquarius.mc.enchantment.EnchantmentRegistry;
import org.geysermc.mcprotocollib.protocol.data.game.entity.Effect;
import org.geysermc.mcprotocollib.protocol.data.game.entity.EquipmentSlot;
import org.geysermc.mcprotocollib.protocol.data.game.entity.metadata.MetadataTypes;

import static com.aquarius.Globals.*;

/** What the bot can take right now, from its health and what it wears. Health is counted in points, two to a heart. */
public final class Endurance {
    private static final EquipmentSlot[] ARMOR = {EquipmentSlot.HELMET, EquipmentSlot.CHESTPLATE, EquipmentSlot.LEGGINGS, EquipmentSlot.BOOTS};

    /** Health one path may cost, zero when damage is not allowed. */
    public final float budget;
    private final float fallShare;

    public static final int FULL_AIR = 300;
    public final boolean canSwim;
    public final double swimCost;
    /** Ticks under water before it starts to hurt, starting with full lungs, and with what is left now. */
    public final float dive, diveNow;
    private final float drownPerTick;
    private final double costPerPoint;

    Endurance(boolean allowed) {
        var pf = CONFIG.client.extra.pathfinder;
        var player = CACHE.getPlayerCache().getThePlayer();
        costPerPoint = pf.damageCost;
        float spare = allowed && pf.maxDamage > 0 && pf.maxFallHeightNoWater >= 3 ? Math.min((float) pf.maxDamage, player.getHealth() - (float) pf.minHealth) : 0;
        budget = Math.max(0, spare);
        canSwim = pf.allowSwim && player.getFood() > 6;
        swimCost = canSwim ? Math.max(ActionCosts.SPRINT_ONE_BLOCK_COST, swimTicks()) : ActionCosts.COST_INF;
        var effects = player.getPotionEffectMap();
        boolean gills = effects.containsKey(Effect.WATER_BREATHING) || effects.containsKey(Effect.CONDUIT_POWER);
        int slower = canSwim ? breathSlowdown() : 1;
        dive = gills ? Float.MAX_VALUE : FULL_AIR * slower * AIR_SHARE;
        diveNow = gills ? Float.MAX_VALUE : air() * slower * AIR_SHARE;
        // two points of health every twenty breaths
        drownPerTick = 0.1f / slower;
        if (budget == 0) {
            fallShare = 1;
            return;
        }
        int protection = 0;
        for (var slot : ARMOR) protection += level(slot, EnchantmentRegistry.PROTECTION.get());
        protection += 3 * level(EquipmentSlot.BOOTS, EnchantmentRegistry.FEATHER_FALLING.get());
        var resistance = player.getPotionEffectMap().get(Effect.RESISTANCE);
        float share = 1 - Math.min(20, protection) / 25f;
        if (resistance != null) share *= Math.max(0, 1 - 0.2f * (resistance.getAmplifier() + 1));
        fallShare = share;
    }

    private static final float AIR_SHARE = 0.8f;

    /** What the server last said, out of {@link #FULL_AIR}. */
    public static int air() {
        var air = CACHE.getPlayerCache().getThePlayer().getMetadataValue(1, MetadataTypes.INT, Integer.class);
        return air == null ? FULL_AIR : Math.clamp(air, 0, FULL_AIR);
    }

    private static int breathSlowdown() {
        return 1 + level(EquipmentSlot.HELMET, EnchantmentRegistry.RESPIRATION.get());
    }

    /** Air to have before going under for this long. */
    public static double airFor(double ticks) {
        return ticks / breathSlowdown() / AIR_SHARE;
    }

    /** Ticks to swim one block with these boots. */
    public static double swimTicks() {
        double grip = BOT.getWaterMovementEfficiency() * 0.5;
        double slowdown = 0.9 + (0.546 - 0.9) * grip, push = 0.02 + (0.13 - 0.02) * grip;
        return (1 - slowdown) / (push * 0.98) * 1.1;
    }

    private static int level(EquipmentSlot slot, EnchantmentData enchantment) {
        var item = CACHE.getPlayerCache().getEquipment(slot);
        return item == null || enchantment == null ? 0 : BOT.getInteractions().getEnchantmentLevel(item, enchantment);
    }

    /** Health lost by dropping this many blocks onto solid ground. */
    public float fall(int blocks) {
        return Math.max(0, blocks - 3) * fallShare;
    }

    /** The longest drop the budget pays for. */
    public int longestFall() {
        return budget == 0 ? 3 : 3 + (int) Math.min(400, budget / Math.max(fallShare, 0.01f));
    }

    /** Ticks' worth of air already used up. */
    public float held() {
        return dive == Float.MAX_VALUE ? 0 : dive - diveNow;
    }

    /** Health lost by staying down this long. */
    public float drown(float ticks) {
        return Math.max(0, ticks - dive) * drownPerTick;
    }

    /** Ticks at the surface until the lungs are full again. */
    public float breathe(float ticks) {
        return dive == Float.MAX_VALUE ? 0 : Math.min(1, ticks / dive) * FULL_AIR / 4;
    }

    public double cost(float damage) {
        return damage * costPerPoint;
    }
}
