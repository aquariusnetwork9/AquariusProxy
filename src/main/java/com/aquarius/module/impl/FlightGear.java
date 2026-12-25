package com.aquarius.module.impl;

import com.aquarius.cache.data.inventory.Container;
import com.aquarius.mc.item.ItemData;
import com.aquarius.mc.item.ItemRegistry;
import org.geysermc.mcprotocollib.protocol.data.game.entity.EquipmentSlot;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;

import java.util.List;

import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.CONFIG;

final class FlightGear {
    private FlightGear() {}

    private static com.aquarius.util.config.Config.Client.Extra.ElytraPilot cfg() {
        return CONFIG.client.extra.elytraPilot;
    }

    static double directLegDistance() {
        var c = cfg();
        var p = CACHE.getPlayerCache();
        return Math.hypot(c.tripTargetX - p.getX(), c.tripTargetZ - p.getZ());
    }

    static boolean isElytra(ItemStack s)   { return is(s, "elytra"); }
    static boolean isTotem(ItemStack s)    { return is(s, "totem_of_undying"); }
    static boolean isFirework(ItemStack s) { return is(s, "firework_rocket"); }
    static boolean isEgap(ItemStack s)     { return is(s, "enchanted_golden_apple"); }
    static boolean isEchest(ItemStack s)   { return is(s, "ender_chest"); }
    static boolean isPickaxe(ItemStack s)  { String n = name(s); return n != null && n.endsWith("pickaxe"); }
    static boolean isWeapon(ItemStack s)   { String n = name(s); return n != null && (n.endsWith("sword") || n.endsWith("_axe")); }
    static boolean isOtherArmor(ItemStack s) {
        String n = name(s);
        return n != null && (n.endsWith("_helmet") || n.endsWith("_leggings") || n.endsWith("_boots"));
    }

    private static boolean is(ItemStack s, String name) {
        String n = name(s);
        return n != null && n.equals(name);
    }
    private static String name(ItemStack s) {
        if (s == null || s == Container.EMPTY_STACK) return null;
        ItemData d = ItemRegistry.REGISTRY.get(s.getId());
        return d == null ? null : d.name();
    }

    private static List<ItemStack> inv() { return CACHE.getPlayerCache().getPlayerInventory(); }
    private static ItemStack worn(EquipmentSlot slot) { return CACHE.getPlayerCache().getEquipment(slot); }

    static boolean elytraWorn() { return isElytra(worn(EquipmentSlot.CHESTPLATE)); }
    static int elytraCount() { return (elytraWorn() ? 1 : 0) + countItems(FlightGear::isElytra, false); }

    static int armorPiecesAnywhere() {
        int n = 0;
        for (EquipmentSlot s : new EquipmentSlot[]{EquipmentSlot.HELMET, EquipmentSlot.LEGGINGS, EquipmentSlot.BOOTS})
            if (worn(s) != Container.EMPTY_STACK) n++;
        n += countItems(FlightGear::isOtherArmor, false);
        return n;
    }

    static boolean offhandTotem() { return isTotem(worn(EquipmentSlot.OFF_HAND)); }
    static int totemCount()       { return countItems(FlightGear::isTotem, true); }
    static int fireworkCount()    { return countItems(FlightGear::isFirework, false); }
    static int egapCount()        { return countItems(FlightGear::isEgap, false); }
    static int echestCount()      { return countItems(FlightGear::isEchest, false); }
    static boolean hasPickaxe()   { return countItems(FlightGear::isPickaxe, false) > 0; }
    static boolean hasWeapon()    { return countItems(FlightGear::isWeapon, false) > 0; }
    static boolean elytraAnywhere() { return elytraWorn() || countItems(FlightGear::isElytra, false) > 0; }

    static boolean egapCountSatisfied()  { return egapCount() >= minEgaps(); }
    static boolean totemCountSatisfied() { return totemCount() >= minTotems(); }

    private static int countItems(java.util.function.Predicate<ItemStack> pred, boolean includeOffhand) {
        int n = 0;
        List<ItemStack> inv = inv();
        for (int i = 9; i <= 44; i++) {
            ItemStack s = inv.get(i);
            if (s != Container.EMPTY_STACK && pred.test(s)) n += s.getAmount();
        }
        if (includeOffhand) {
            ItemStack off = worn(EquipmentSlot.OFF_HAND);
            if (off != Container.EMPTY_STACK && pred.test(off)) n += off.getAmount();
        }
        return n;
    }

    private static int minArmor()        { var p = flightProfile(); return p != null ? p.minArmor    : cfg().preflightMinArmor; }
    private static int minElytrasBase()  { var p = flightProfile(); return p != null ? p.minElytras  : cfg().preflightMinElytras; }
    private static int minTotems()       { var p = flightProfile(); return p != null ? p.minTotems   : cfg().preflightMinTotems; }
    private static boolean reqOffhand()  { var p = flightProfile(); return p != null ? p.offhandTotemRequired : cfg().preflightOffhandTotem; }
    private static int minFireworksBase(){ var p = flightProfile(); return p != null ? p.minFireworks : cfg().preflightMinFireworks; }
    private static int minEgaps()        { var p = flightProfile(); return p != null ? p.minEgaps     : cfg().preflightMinEgaps; }
    private static boolean reqPickaxe()  { var p = flightProfile(); return p != null ? p.requirePickaxe : cfg().preflightRequirePickaxe; }
    private static boolean wantWeapon()  { var p = flightProfile(); return p != null ? p.wantWeapon   : cfg().preflightWantWeapon; }
    private static int minEchests()      { var p = flightProfile(); return p != null ? p.minEchests   : cfg().preflightMinEchests; }
    private static com.aquarius.util.config.Config.Client.Extra.KitProfile flightProfile() {
        return CONFIG.client.extra.kitProfile(CONFIG.client.extra.elytraPilot.flightKitProfile);
    }

    static int requiredFireworks() {
        var c = cfg();
        int base = minFireworksBase();
        if (!c.tripEstimateFireworks || !c.tripActive || c.tripTargetIsNether) return base;
        double dist = directLegDistance();
        if (dist > c.spawnRegionRadius) return base;
        double perRocket = Math.max(1.0, c.climbAltPerRocket * c.cruiseGlideRatio);
        int est = (int) Math.ceil(dist / perRocket * c.fireworkSafetyMargin);
        return Math.max(base, est);
    }

    static int requiredElytras() {
        var c = cfg();
        int base = Math.max(1, minElytrasBase());
        if (!c.tripEstimateFireworks || !c.tripActive || c.tripTargetIsNether) return base;
        double dist = directLegDistance();
        if (dist > c.spawnRegionRadius) return base;
        int est = (int) Math.ceil(dist / Math.max(1.0, c.elytraBlocksPerElytra) * c.fireworkSafetyMargin);
        return Math.max(base, est);
    }

    static boolean anyDeficit() {
        return elytraCount() < requiredElytras()
            || armorPiecesAnywhere() < minArmor()
            || totemCount() < minTotems()
            || (reqOffhand() && !offhandTotem())
            || fireworkCount() < requiredFireworks()
            || egapCount() < minEgaps()
            || (reqPickaxe() && !hasPickaxe())
            || echestCount() < minEchests();
    }

    static boolean ready() {
        var c = cfg();
        return elytraWorn()
            && elytraCount() >= requiredElytras()
            && armorPiecesAnywhere() >= minArmor()
            && totemCount() >= minTotems()
            && (!reqOffhand() || offhandTotem())
            && fireworkCount() >= requiredFireworks()
            && egapCount() >= minEgaps()
            && (!reqPickaxe() || hasPickaxe())
            && echestCount() >= minEchests();
    }

    static String report() {
        var c = cfg();
        StringBuilder b = new StringBuilder("Pre-flight check:\n");
        int needEl = requiredElytras();
        mark(b, "elytra+armor", elytraWorn() && elytraCount() >= needEl && armorPiecesAnywhere() >= minArmor(),
            (elytraWorn() ? elytraCount() + "/" + needEl + " elytra" : "NO elytra worn")
                + (needEl > minElytrasBase() ? " (trip est.)" : "")
                + " + " + armorPiecesAnywhere() + "/" + minArmor() + " armor");
        mark(b, "totems", totemCount() >= minTotems() && (!reqOffhand() || offhandTotem()),
            totemCount() + "/" + minTotems() + (offhandTotem() ? ", offhand ok" : ", offhand EMPTY"));
        int needFw = requiredFireworks();
        mark(b, "fireworks", fireworkCount() >= needFw, fireworkCount() + "/" + needFw
            + (needFw > minFireworksBase() ? " (trip estimate)" : ""));
        mark(b, "egaps", egapCount() >= minEgaps(), egapCount() + "/" + minEgaps());
        mark(b, "pickaxe", !reqPickaxe() || hasPickaxe(), hasPickaxe() ? "ok" : "missing");
        mark(b, "weapon (opt)", true, hasWeapon() ? "ok" : "MISSING (optional)");
        mark(b, "echests", echestCount() >= minEchests(), echestCount() + "/" + minEchests());
        return b.toString().stripTrailing();
    }

    private static void mark(StringBuilder b, String label, boolean ok, String detail) {
        b.append(ok ? "  [OK] " : "  [X]  ").append(label).append(": ").append(detail).append('\n');
    }

    static boolean stillNeeds(ItemStack candidate) {
        var c = cfg();
        if (isElytra(candidate))   return elytraCount() < requiredElytras();
        if (isOtherArmor(candidate)) return armorPiecesAnywhere() < minArmor();
        if (isTotem(candidate))    return totemCount() < minTotems();
        if (isFirework(candidate)) return fireworkCount() < requiredFireworks();
        if (isEgap(candidate))     return egapCount() < minEgaps();
        if (isPickaxe(candidate))  return reqPickaxe() && !hasPickaxe();
        if (isWeapon(candidate))   return wantWeapon() && !hasWeapon();
        if (isEchest(candidate))   return echestCount() < minEchests();
        return false;
    }
}
