package com.aquariusnetwork.sentry.watch;

import com.aquarius.cache.data.entity.Entity;
import com.aquarius.cache.data.entity.EntityLiving;
import com.aquariusnetwork.sentry.Category;
import com.aquariusnetwork.sentry.core.Attribution;
import com.aquariusnetwork.sentry.core.Confidence;
import com.aquariusnetwork.sentry.core.Hub;
import com.aquariusnetwork.sentry.core.Names;
import com.aquariusnetwork.sentry.core.SentryEvent;
import com.aquariusnetwork.sentry.track.Attributor;
import com.aquariusnetwork.sentry.track.Cand;
import com.aquariusnetwork.sentry.track.Tracker;
import net.kyori.adventure.text.Component;
import org.cloudburstmc.math.vector.Vector3i;
import org.geysermc.mcprotocollib.protocol.data.game.entity.EntityEvent;
import org.geysermc.mcprotocollib.protocol.data.game.entity.EquipmentSlot;
import org.geysermc.mcprotocollib.protocol.data.game.entity.metadata.EntityMetadata;
import org.geysermc.mcprotocollib.protocol.data.game.entity.metadata.Equipment;
import org.geysermc.mcprotocollib.protocol.data.game.entity.object.ObjectData;
import org.geysermc.mcprotocollib.protocol.data.game.entity.object.ProjectileData;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.Animation;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundSoundEntityPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundAnimatePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundDamageEventPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundEntityEventPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundRemoveEntitiesPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundSetEntityDataPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundSetEquipmentPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundSetPassengersPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundTakeItemEntityPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.spawn.ClientboundAddEntityPacket;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static com.aquarius.Globals.CACHE;

/**
 * Everything about entities: players coming and going, gear, poses, items dropped and picked up, projectiles,
 * hits, kills, totems, pets, item frames, armor stands, crystals and other notable entities.
 */
public final class EntityWatcher {
    private static final Set<String> PROJECTILES = Set.of(
        "ender_pearl", "arrow", "spectral_arrow", "trident", "snowball", "egg", "potion", "splash_potion",
        "lingering_potion", "experience_bottle", "firework_rocket", "fishing_bobber", "wind_charge", "eye_of_ender");
    private static final Set<String> TAMABLE = Set.of(
        "wolf", "cat", "parrot", "horse", "donkey", "mule", "llama", "trader_llama", "skeleton_horse", "zombie_horse",
        "camel", "fox");
    private static final Set<String> CHESTED = Set.of("donkey", "mule", "llama", "trader_llama");
    private static final Set<EquipmentSlot> ARMOR = Set.of(EquipmentSlot.HELMET, EquipmentSlot.CHESTPLATE,
        EquipmentSlot.LEGGINGS, EquipmentSlot.BOOTS, EquipmentSlot.OFF_HAND);

    private final Hub hub;
    private final ExplosionWatcher explosions;
    private final WorldWatcher world;

    /** players in view: entity id -> sighting (network thread writes, worker reads) */
    private final Map<Integer, Sighting> sightings = new ConcurrentHashMap<>();
    private final Map<Integer, Use> using = new ConcurrentHashMap<>();
    /** victim entity id -> last hit by a player */
    private final Map<Integer, Hit> lastHit = new ConcurrentHashMap<>();
    private final Map<Integer, Long> deaths = new ConcurrentHashMap<>();
    private final Map<Integer, String> pearlOwners = new ConcurrentHashMap<>();
    private final Map<Integer, PendingItem> pendingItems = new ConcurrentHashMap<>();
    private final Map<Integer, Long> flightStart = new ConcurrentHashMap<>();
    /** entity id -> when it came into view (the proxy cache does not keep this) */
    private final Map<Integer, Long> spawnTimes = new ConcurrentHashMap<>();
    // worker thread only
    private final Map<String, Fight> fights = new HashMap<>();
    private final Map<String, Integer> totemPops = new HashMap<>();
    private final Set<UUID> seenOnce = new HashSet<>();
    private final Map<String, DeathDrops> deathDrops = new HashMap<>();

    static final class Sighting {
        final UUID uuid;
        final String name;
        final long since;
        volatile boolean finalized;

        Sighting(UUID uuid, String name, long since) {
            this.uuid = uuid;
            this.name = name;
            this.since = since;
        }
    }

    record Use(long start, ItemStack item) {}

    record Hit(String attacker, UUID attackerUuid, String weapon, long time) {}

    record PendingItem(double x, double y, double z, double mx, double my, double mz, long time, String dim, List<Cand> cands) {}

    static final class Fight {
        String attacker, victim, dim;
        double x, y, z;
        int hits;
        long first, last;
    }

    static final class DeathDrops {
        String victim, dim;
        double x, y, z;
        long time;
        final List<String> items = new ArrayList<>();
    }

    public EntityWatcher(Hub hub, ExplosionWatcher explosions, WorldWatcher world) {
        this.hub = hub;
        this.explosions = explosions;
        this.world = world;
    }

    public void reset() {
        sightings.clear();
        using.clear();
        lastHit.clear();
        deaths.clear();
        pearlOwners.clear();
        pendingItems.clear();
        flightStart.clear();
        spawnTimes.clear();
        hub.run(() -> {
            fights.clear();
            deathDrops.clear();
        });
    }

    // ================================================================ network thread

    public void onAnimate(ClientboundAnimatePacket p) {
        Animation a = p.getAnimation();
        if (a == Animation.SWING_ARM || a == Animation.SWING_OFFHAND) hub.tracker.swing(p.getEntityId(), System.currentTimeMillis());
    }

    public void onAddEntity(ClientboundAddEntityPacket p) {
        long now = System.currentTimeMillis();
        String type = Names.entityType(p.getType());
        int id = p.getEntityId();
        spawnTimes.put(id, now);
        String dim = Names.dimension();
        double x = p.getX(), y = p.getY(), z = p.getZ();

        if (type.equals("player")) {
            UUID u = p.getUuid();
            sightings.put(id, new Sighting(u, Names.playerNameOrUuid(u), now));
            hub.later(1500, () -> playerSeen(id, dim));
            return;
        }
        if (type.equals("item")) {
            pendingItems.put(id, new PendingItem(x, y, z, p.getMotionX(), p.getMotionY(), p.getMotionZ(), now, dim, Tracker.near(x, y, z, 3)));
            hub.later(2000, () -> pendingItems.remove(id));
            return;
        }
        ObjectData data = p.getData();
        if (PROJECTILES.contains(type)) {
            Who owner = data instanceof ProjectileData pd ? Who.of(pd.getOwnerId()) : null;
            if (owner != null && owner.player() && type.equals("ender_pearl")) pearlOwners.put(id, owner.name());
            UUID entityUuid = p.getUuid();
            double mx = p.getMotionX(), my = p.getMotionY(), mz = p.getMotionZ();
            hub.run(() -> projectile(type, owner, entityUuid, dim, x, y, z, mx, my, mz, now));
            return;
        }
        if (hub.cfg().notableEntities.contains(type)) {
            List<Cand> cands = Tracker.near(x, y, z, hub.cfg().reach + 2);
            UUID entityUuid = p.getUuid();
            hub.later(400, () -> notableSpawn(id, type, entityUuid, dim, x, y, z, now, cands));
        }
    }

    public void onRemove(ClientboundRemoveEntitiesPacket p) {
        long now = System.currentTimeMillis();
        String dim = Names.dimension();
        for (int id : p.getEntityIds()) {
            hub.tracker.forget(id);
            using.remove(id);
            flightStart.remove(id);
            spawnTimes.remove(id);
            Sighting s = sightings.remove(id);
            Who w = Who.of(id);
            if (s != null) {
                hub.run(() -> playerLeft(s, w, dim, now));
                continue;
            }
            if (w == null) continue;
            String owner = pearlOwners.remove(id);
            if (w.type().equals("ender_pearl")) {
                if (owner == null) continue;
                hub.run(() -> hub.emit(SentryEvent.of(Category.PROJECTILES, "pearl_gone", now).at(dim, w.x(), w.y(), w.z())
                    .put("owner", owner).put("noAlert", true)
                    .msg(owner + "'s ender pearl landed or left view")));
                continue;
            }
            if (hub.cfg().notableEntities.contains(w.type()) && !w.type().equals("lightning_bolt")) {
                List<Cand> cands = Tracker.near(w.x(), w.y() + 0.5, w.z(), hub.cfg().reach + 2);
                hub.later(150, () -> notableRemoved(w, dim, now, cands));
            }
        }
    }

    public void onEntityData(ClientboundSetEntityDataPacket p) {
        int id = p.getEntityId();
        Entity e;
        try {
            e = CACHE.getEntityCache().get(id);
        } catch (Throwable t) {
            return;
        }
        if (e == null) return;
        String type = Names.entityType(e.getEntityType());
        long now = System.currentTimeMillis();
        String dim = Names.dimension();
        boolean player = type.equals("player");
        for (EntityMetadata<?, ?> m : p.getMetadata()) {
            int idx = m.getId();
            Object val = m.getValue();
            Object old = Who.meta(e, idx);
            if (type.equals("item") && idx == 8 && val instanceof ItemStack stack) {
                PendingItem pi = pendingItems.remove(id);
                if (pi != null) {
                    UUID u = e.getUuid();
                    hub.run(() -> itemAppeared(pi, stack, u));
                }
            } else if ((type.equals("item_frame") || type.equals("glow_item_frame")) && idx == 8) {
                ItemStack before = old instanceof ItemStack s ? s : null;
                ItemStack after = val instanceof ItemStack s ? s : null;
                if (!Names.isEmpty(after)) world.mapInFrame(Names.mapId(after), e.getX(), e.getY(), e.getZ(), dim);
                if (Names.isEmpty(before) && Names.isEmpty(after)) continue;
                if (!Names.isEmpty(before) && !Names.isEmpty(after) && Names.describe(before).equals(Names.describe(after))) continue;
                if (justAppeared(id, now)) continue; // initial contents of a frame that just came into view
                List<Cand> cands = Tracker.near(e.getX(), e.getY(), e.getZ(), hub.cfg().reach + 2);
                double fx = e.getX(), fy = e.getY(), fz = e.getZ();
                hub.later(150, () -> frameChanged(type, before, after, dim, fx, fy, fz, now, cands));
            } else if (player && idx == 0 && val instanceof Byte nb) {
                byte ob = old instanceof Byte b ? b : 0;
                Sighting s = sightings.get(id);
                if (s == null) continue;
                boolean wasFlying = (ob & 0x80) != 0, flying = (nb & 0x80) != 0;
                boolean wasInvis = (ob & 0x20) != 0, invis = (nb & 0x20) != 0;
                double x = e.getX(), y = e.getY(), z = e.getZ();
                if (flying && !wasFlying) {
                    flightStart.put(id, now);
                    if (hub.rateLimit("fly|" + id, 15_000))
                        hub.run(() -> hub.emit(SentryEvent.of(Category.MOVEMENT, "elytra_start", now).at(dim, x, y, z)
                            .player(s.name, s.uuid, Confidence.CONFIRMED, "entity flags")
                            .put("noAlert", true).msg(s.name + " started flying with an elytra")));
                } else if (!flying && wasFlying) {
                    Long st = flightStart.remove(id);
                    if (st != null && now - st > 5000)
                        hub.run(() -> hub.emit(SentryEvent.of(Category.MOVEMENT, "elytra_stop", now).at(dim, x, y, z)
                            .player(s.name, s.uuid, Confidence.CONFIRMED, "entity flags").put("seconds", (now - st) / 1000)
                            .put("noAlert", true).msg(s.name + " stopped flying after " + duration((now - st) / 1000))));
                }
                if (invis != wasInvis)
                    hub.run(() -> hub.emit(SentryEvent.of(Category.MOVEMENT, invis ? "invisible" : "visible", now).at(dim, x, y, z)
                        .player(s.name, s.uuid, Confidence.CONFIRMED, "entity flags")
                        .msg(s.name + (invis ? " became invisible" : " is visible again"))));
            } else if (player && idx == 8 && val instanceof Byte nb) {
                byte ob = old instanceof Byte b ? b : 0;
                boolean was = (ob & 1) != 0, is = (nb & 1) != 0;
                if (is && !was) {
                    ItemStack held = null;
                    if (e instanceof EntityLiving l && l.getEquipment() != null)
                        held = l.getEquipment().get((nb & 2) != 0 ? EquipmentSlot.OFF_HAND : EquipmentSlot.MAIN_HAND);
                    using.put(id, new Use(now, held));
                } else if (!is && was) {
                    Use u = using.remove(id);
                    Sighting s = sightings.get(id);
                    if (u != null && s != null) {
                        double x = e.getX(), y = e.getY(), z = e.getZ();
                        hub.run(() -> usedItem(s, u, now, dim, x, y, z));
                    }
                }
            } else if (player && idx == 14 && val instanceof Optional<?> o && o.isPresent() && o.get() instanceof Vector3i bed) {
                boolean had = old instanceof Optional<?> oo && oo.isPresent();
                Sighting s = sightings.get(id);
                if (!had && s != null)
                    hub.run(() -> hub.emit(SentryEvent.of(Category.MOVEMENT, "sleep", now).at(dim, bed.getX(), bed.getY(), bed.getZ())
                        .player(s.name, s.uuid, Confidence.CONFIRMED, "sleeping position in entity data")
                        .msg(s.name + " went to sleep in a bed")));
            } else if (player && idx == 9 && val instanceof Float hp && hp <= 0f && !(old instanceof Float of && of <= 0f)) {
                death(id, now, dim);
            } else if (TAMABLE.contains(type) && val instanceof Optional<?> o && o.isPresent() && o.get() instanceof UUID owner) {
                UUID entityUuid = e.getUuid();
                double x = e.getX(), y = e.getY(), z = e.getZ();
                hub.run(() -> pet(type, entityUuid, owner, dim, x, y, z, now));
            } else if (!player && idx == 2 && val instanceof Optional<?> o && o.isPresent() && o.get() instanceof Component c) {
                UUID entityUuid = e.getUuid();
                double x = e.getX(), y = e.getY(), z = e.getZ();
                hub.run(() -> {
                    if (entityUuid != null && !seenOnce.add(entityUuid)) return;
                    hub.emit(SentryEvent.of(Category.ENTITIES, "named_mob", now).at(dim, x, y, z).put("entity", type)
                        .put("name", Names.plain(c)).put("noAlert", true)
                        .msg(article(type) + type + " named \"" + Names.plain(c) + "\""));
                });
            } else if (CHESTED.contains(type) && idx == 18 && Boolean.TRUE.equals(val) && !Boolean.TRUE.equals(old)) {
                if (justAppeared(id, now)) continue;
                List<Cand> cands = Tracker.near(e.getX(), e.getY(), e.getZ(), hub.cfg().reach + 2);
                double x = e.getX(), y = e.getY(), z = e.getZ();
                hub.later(150, () -> {
                    Attribution a = Attributor.blame(hub.tracker, cands, x, y + 1, z, now, hub.cfg().reach, 1500, 300);
                    hub.emit(SentryEvent.of(Category.ENTITIES, "chest_on_animal", now).at(dim, x, y, z).by(a)
                        .put("entity", type).msg(a.who() + " put a chest on a " + type));
                });
            }
        }
    }

    /** Data arriving within 0.8 s of the spawn packet is the entity's initial state, not a change. */
    private boolean justAppeared(int id, long now) {
        Long t = spawnTimes.get(id);
        return t != null && now - t < 800;
    }

    public void onEquipment(ClientboundSetEquipmentPacket p) {
        int id = p.getEntityId();
        Who w = Who.of(id);
        if (w == null || w.self()) return;
        boolean stand = w.type().equals("armor_stand");
        if (!w.player() && !stand) return;
        Sighting s = sightings.get(id);
        if (w.player() && (s == null || !s.finalized)) return; // first equipment after coming into view = snapshot
        long now = System.currentTimeMillis();
        String dim = Names.dimension();
        Map<EquipmentSlot, ItemStack> before = w.equipment();
        List<Equipment> after = p.getEquipment();
        List<Cand> cands = stand ? Tracker.near(w.x(), w.y() + 1, w.z(), hub.cfg().reach + 2) : List.of();
        hub.later(stand ? 150 : 0, () -> gearChanged(w, before, after, dim, now, cands));
    }

    public void onDamage(ClientboundDamageEventPacket p) {
        int victimId = p.getEntityId();
        int causeId = p.getSourceCauseId();
        int directId = p.getSourceDirectId();
        if (causeId < 0) return;
        Who attacker = Who.of(causeId);
        Who victim = Who.of(victimId);
        if (attacker == null || victim == null) return;
        if (!attacker.player() && !victim.player()) return;
        Who direct = directId >= 0 && directId != causeId ? Who.of(directId) : null;
        String weapon = direct != null ? "a " + direct.type().replace('_', ' ') : Names.describe(attacker.mainHand());
        long now = System.currentTimeMillis();
        if (attacker.player()) lastHit.put(victimId, new Hit(attacker.name(), attacker.uuid(), weapon, now));
        String dim = Names.dimension();
        hub.run(() -> hit(attacker, victim, weapon, dim, now));
    }

    public void onEntityEvent(ClientboundEntityEventPacket p) {
        EntityEvent ev = p.getEvent();
        if (ev == null) return;
        int id = p.getEntityId();
        long now = System.currentTimeMillis();
        String dim = Names.dimension();
        if (ev == EntityEvent.TOTEM_OF_UNDYING_MAKE_SOUND) {
            Who w = Who.of(id);
            if (w == null || !w.player()) return;
            hub.run(() -> {
                int n = totemPops.merge(w.name(), 1, Integer::sum);
                hub.emit(SentryEvent.of(Category.COMBAT, "totem_pop", now).at(dim, w.x(), w.y(), w.z())
                    .by(w.confirmed("totem animation on this player")).put("pops_this_session", n)
                    .msg(w.name() + " popped a totem (" + n + " this session)"));
            });
        } else if (ev == EntityEvent.LIVING_DEATH) {
            death(id, now, dim);
        } else if (ev == EntityEvent.TAMEABLE_TAMING_SUCCEEDED) {
            Who w = Who.of(id);
            if (w == null) return;
            List<Cand> cands = Tracker.near(w.x(), w.y(), w.z(), 10);
            hub.later(150, () -> {
                Attribution a = Attributor.blame(hub.tracker, cands, w.x(), w.y() + 0.5, w.z(), now, 8, 3000, 300);
                hub.emit(SentryEvent.of(Category.PETS, "tamed", now).at(dim, w.x(), w.y(), w.z()).by(a)
                    .put("entity", w.type()).msg(a.who() + " tamed a " + w.type()));
            });
        } else if (ev.name().startsWith("LIVING_EQUIPMENT_BREAK_")) {
            Who w = Who.of(id);
            if (w == null || !w.player()) return;
            String slot = ev.name().substring("LIVING_EQUIPMENT_BREAK_".length()).toLowerCase(Locale.ROOT).replace('_', ' ');
            hub.run(() -> hub.emit(SentryEvent.of(Category.GEAR, "item_broke", now).at(dim, w.x(), w.y(), w.z())
                .by(w.confirmed("break animation")).put("noAlert", true).msg(w.name() + "'s " + slot + " item broke")));
        }
    }

    public void onTakeItem(ClientboundTakeItemEntityPacket p) {
        Who collector = Who.of(p.getCollectorEntityId());
        if (collector == null || !collector.player()) return;
        Entity item;
        try {
            item = CACHE.getEntityCache().get(p.getCollectedEntityId());
        } catch (Throwable t) {
            return;
        }
        if (item == null) return;
        String type = Names.entityType(item.getEntityType());
        pendingItems.remove(p.getCollectedEntityId());
        String what;
        if (type.equals("item")) {
            Object v = Who.meta(item, 8);
            if (!(v instanceof ItemStack s)) return;
            what = Names.describe(new ItemStack(s.getId(), p.getItemCount(), s.getDataComponents()));
        } else if (type.equals("arrow") || type.equals("spectral_arrow") || type.equals("trident")) {
            what = "an " + type.replace('_', ' ');
            if (type.equals("trident")) what = "a trident";
        } else {
            return;
        }
        long now = System.currentTimeMillis();
        String dim = Names.dimension();
        double x = item.getX(), y = item.getY(), z = item.getZ();
        String fWhat = what;
        hub.run(() -> hub.emit(SentryEvent.of(Category.ITEMS, "pickup", now).at(dim, x, y, z)
            .by(collector.confirmed("pickup packet names the collector")).put("item", fWhat)
            .msg(collector.name() + " picked up " + fWhat)));
    }

    public void onPassengers(ClientboundSetPassengersPacket p) {
        Entity vehicle;
        try {
            vehicle = CACHE.getEntityCache().get(p.getEntityId());
        } catch (Throwable t) {
            return;
        }
        if (vehicle == null) return;
        Set<Integer> before = new HashSet<>();
        try {
            for (int i : vehicle.getPassengerIds()) before.add(i);
        } catch (Throwable ignored) {
        }
        Set<Integer> after = new HashSet<>();
        for (int i : p.getPassengerIds()) after.add(i);
        String vtype = Names.entityType(vehicle.getEntityType());
        long now = System.currentTimeMillis();
        String dim = Names.dimension();
        double x = vehicle.getX(), y = vehicle.getY(), z = vehicle.getZ();
        for (int id : after) {
            if (before.contains(id)) continue;
            Sighting s = sightings.get(id);
            if (s == null || !s.finalized) continue;
            hub.run(() -> hub.emit(SentryEvent.of(Category.MOVEMENT, "mount", now).at(dim, x, y, z)
                .player(s.name, s.uuid, Confidence.CONFIRMED, "passenger packet").put("vehicle", vtype)
                .put("noAlert", true).msg(s.name + " got on a " + vtype)));
        }
        for (int id : before) {
            if (after.contains(id)) continue;
            Sighting s = sightings.get(id);
            if (s == null) continue;
            hub.run(() -> hub.emit(SentryEvent.of(Category.MOVEMENT, "dismount", now).at(dim, x, y, z)
                .player(s.name, s.uuid, Confidence.CONFIRMED, "passenger packet").put("vehicle", vtype)
                .put("noAlert", true).msg(s.name + " got off a " + vtype)));
        }
    }

    public void onSoundEntity(ClientboundSoundEntityPacket p) {
        String sound = p.getSound() == null ? null : p.getSound().getName();
        if (sound == null || !world.interestingSound(sound)) return;
        Who w = Who.of(p.getEntityId());
        if (w == null || !w.player()) return;
        if (!hub.rateLimit("snd|" + w.id() + "|" + sound, 3000)) return;
        long now = System.currentTimeMillis();
        String dim = Names.dimension();
        hub.run(() -> hub.emit(SentryEvent.of(Category.SOUNDS, "entity_sound", now).at(dim, w.x(), w.y(), w.z())
            .by(w.confirmed("sound attached to this player")).put("sound", sound).put("noAlert", true)
            .msg(w.name() + ": " + sound)));
    }

    // ================================================================ worker thread

    private void playerSeen(int id, String dim) {
        Sighting s = sightings.get(id);
        if (s == null) return;
        s.finalized = true;
        Who w = Who.of(id);
        Map<String, Object> gear = new LinkedHashMap<>();
        if (w != null && w.equipment() != null) {
            for (Map.Entry<EquipmentSlot, ItemStack> en : w.equipment().entrySet()) {
                if (!Names.isEmpty(en.getValue())) gear.put(en.getKey().name().toLowerCase(Locale.ROOT), Names.describe(en.getValue()));
            }
        }
        Integer ping = Names.ping(s.uuid);
        String gm = Names.gameMode(s.uuid);
        SentryEvent e = SentryEvent.of(Category.PLAYERS, "player_seen", s.since)
            .player(s.name, s.uuid, Confidence.CONFIRMED, "player entity came into view")
            .put("ping", ping).put("gamemode", gm).put("gear", gear);
        if (w != null) e.at(dim, w.x(), w.y(), w.z());
        List<String> extra = new ArrayList<>();
        if (ping != null) extra.add("ping " + ping + " ms");
        if (gm != null && !gm.equals("survival")) extra.add(gm);
        Object chest = gear.get("chestplate");
        if (chest != null && String.valueOf(chest).contains("elytra")) extra.add("wearing an elytra");
        hub.emit(e.msg(s.name + " came into view" + (extra.isEmpty() ? "" : " (" + String.join(", ", extra) + ")")));
    }

    private void playerLeft(Sighting s, Who w, String dim, long now) {
        long secs = (now - s.since) / 1000;
        SentryEvent e = SentryEvent.of(Category.PLAYERS, "player_left", now)
            .player(s.name, s.uuid, Confidence.CONFIRMED, "player entity removed").put("seconds_in_view", secs)
            .put("noAlert", true);
        if (w != null) e.at(dim, w.x(), w.y(), w.z());
        hub.emit(e.msg(s.name + " left view after " + duration(secs)));
    }

    static String duration(long secs) {
        if (secs < 60) return secs + " s";
        if (secs < 3600) return secs / 60 + " min " + secs % 60 + " s";
        return secs / 3600 + " h " + (secs % 3600) / 60 + " min";
    }

    private void projectile(String type, Who owner, UUID entityUuid, String dim, double x, double y, double z,
                            double mx, double my, double mz, long now) {
        if (owner == null || !owner.player()) {
            if (type.equals("ender_pearl") && entityUuid != null && seenOnce.add(entityUuid)) {
                boolean still = Math.abs(mx) + Math.abs(my) + Math.abs(mz) < 0.05;
                hub.emit(SentryEvent.of(Category.DISCOVERIES, "pearl_no_owner", now).at(dim, x, y, z)
                    .put("moving", !still).put("noAlert", true)
                    .msg("an ender pearl whose owner is not in view" + (still ? " (not moving: likely a stasis chamber)" : "")));
            }
            return;
        }
        String verb = switch (type) {
            case "arrow", "spectral_arrow" -> "shot an arrow";
            case "trident" -> "threw a trident";
            case "firework_rocket" -> "used a firework rocket";
            case "fishing_bobber" -> "cast a fishing rod";
            case "experience_bottle" -> "threw a bottle o' enchanting";
            case "eye_of_ender" -> "threw an eye of ender";
            case "wind_charge" -> "threw a wind charge";
            case "ender_pearl" -> "threw an ender pearl";
            case "egg" -> "threw an egg";
            default -> "threw a " + type.replace('_', ' ');
        };
        if (type.equals("firework_rocket") && !hub.rateLimit("fw|" + owner.name(), 10_000)) return; // elytra boosting
        if ((type.equals("arrow") || type.equals("snowball") || type.equals("egg")) && !hub.rateLimit(type + "|" + owner.name(), 3000)) return;
        hub.emit(SentryEvent.of(Category.PROJECTILES, "projectile", now).at(dim, x, y, z)
            .by(owner.confirmed("projectile spawn packet names its owner")).put("projectile", type)
            .put("motion", List.of(round(mx), round(my), round(mz))).put("noAlert", true)
            .msg(owner.name() + " " + verb));
    }

    private static double round(double d) {
        return Math.round(d * 1000) / 1000.0;
    }

    private void notableSpawn(int id, String type, UUID entityUuid, String dim, double x, double y, double z, long now, List<Cand> cands) {
        Entity e = null;
        try {
            e = CACHE.getEntityCache().get(id);
        } catch (Throwable ignored) {
        }
        Attribution a = Attributor.blame(hub.tracker, cands, x, y + 0.5, z, now, hub.cfg().reach, 1500, 300);
        boolean placed = a.confidence() == Confidence.HIGH || a.confidence() == Confidence.MEDIUM;
        if (type.equals("end_crystal") && a.known()) explosions.crystalPlacers.put(id, a);
        if (!placed && entityUuid != null && !seenOnce.add(entityUuid)) return; // already reported this session
        StringBuilder detail = new StringBuilder();
        if (e != null) {
            Object item = Who.meta(e, 8);
            if ((type.equals("item_frame") || type.equals("glow_item_frame")) && item instanceof ItemStack s && !Names.isEmpty(s))
                detail.append(" holding ").append(Names.describe(s));
            if (e instanceof EntityLiving l && type.equals("armor_stand") && l.getEquipment() != null) {
                List<String> parts = new ArrayList<>();
                l.getEquipment().forEach((slot, st) -> {
                    if (!Names.isEmpty(st)) parts.add(Names.describe(st));
                });
                if (!parts.isEmpty()) detail.append(" wearing ").append(String.join(", ", parts));
            }
            if (CHESTED.contains(type) && Boolean.TRUE.equals(Who.meta(e, 18))) detail.append(" carrying a chest");
            Object nm = Who.meta(e, 2);
            if (nm instanceof Optional<?> o && o.isPresent() && o.get() instanceof Component c)
                detail.append(" named \"").append(Names.plain(c)).append('"');
        }
        String what = type.replace('_', ' ');
        SentryEvent ev = SentryEvent.of(Category.ENTITIES, placed ? "entity_placed" : "entity_seen", now).at(dim, x, y, z)
            .put("entity", type);
        if (placed) {
            ev.by(a).msg(a.who() + " placed " + article(what) + what + detail);
        } else {
            if (!type.equals("wither") && !type.equals("ender_dragon")) ev.put("noAlert", true);
            ev.msg(article(what) + what + detail + " came into view");
        }
        hub.emit(ev);
    }

    private static String article(String w) {
        return w.isEmpty() || "aeiou".indexOf(w.charAt(0)) < 0 ? "a " : "an ";
    }

    private void notableRemoved(Who w, String dim, long now, List<Cand> cands) {
        if (w.type().equals("end_crystal")
            && explosions.claim(dim, (int) Math.floor(w.x()), (int) Math.floor(w.y()), (int) Math.floor(w.z()), now)) return;
        Attribution a = Attributor.blame(hub.tracker, cands, w.x(), w.y() + 0.5, w.z(), now, hub.cfg().reach, 1200, 200);
        if (!(a.confidence() == Confidence.HIGH || a.confidence() == Confidence.MEDIUM)) return; // probably just left view
        String what = w.type().replace('_', ' ');
        hub.emit(SentryEvent.of(Category.ENTITIES, "entity_broken", now).at(dim, w.x(), w.y(), w.z()).by(a)
            .put("entity", w.type()).msg(a.who() + " broke " + article(what) + what));
    }

    private void frameChanged(String type, ItemStack before, ItemStack after, String dim, double x, double y, double z, long now, List<Cand> cands) {
        Attribution a = Attributor.blame(hub.tracker, cands, x, y, z, now, hub.cfg().reach, 1500, 300);
        String msg;
        String t;
        if (Names.isEmpty(before)) {
            t = "frame_put";
            msg = a.who() + " put " + Names.describe(after) + " in an item frame";
        } else if (Names.isEmpty(after)) {
            t = "frame_take";
            msg = a.who() + " took " + Names.describe(before) + " out of an item frame";
        } else {
            t = "frame_swap";
            msg = a.who() + " swapped " + Names.describe(before) + " for " + Names.describe(after) + " in an item frame";
        }
        hub.emit(SentryEvent.of(Category.ENTITIES, t, now).at(dim, x, y, z).by(a).put("frame", type)
            .put("before", Names.describe(before)).put("after", Names.describe(after)).msg(msg));
    }

    private void itemAppeared(PendingItem pi, ItemStack stack, UUID entityUuid) {
        // items dropped by a player appear 0.3 below their eyes, inside their body column
        Cand dropper = null;
        double best = Double.MAX_VALUE;
        for (Cand c : pi.cands()) {
            if (c.self()) continue;
            double dx = pi.x() - c.ex(), dz = pi.z() - c.ez();
            double h = Math.sqrt(dx * dx + dz * dz);
            double dy = pi.y() - c.ey();
            if (h <= 0.7 && dy >= -0.8 && dy <= 0.2 && h < best) {
                best = h;
                dropper = c;
            }
        }
        if (dropper != null) {
            Long died = deaths.get(dropper.id());
            if (died != null && pi.time() - died < 2000) {
                deathDrop(dropper, pi, stack);
                return;
            }
            double mh = Math.sqrt(pi.mx() * pi.mx() + pi.mz() * pi.mz());
            double lh = Math.sqrt(dropper.lx() * dropper.lx() + dropper.lz() * dropper.lz());
            boolean aimed = mh > 0.05 && lh > 0.05 && (pi.mx() * dropper.lx() + pi.mz() * dropper.lz()) / (mh * lh) > 0.5;
            Confidence c = aimed ? Confidence.HIGH : Confidence.MEDIUM;
            hub.emit(SentryEvent.of(Category.ITEMS, "drop", pi.time()).at(pi.dim(), pi.x(), pi.y(), pi.z())
                .player(dropper.name(), dropper.uuid(), c, aimed ? "item appeared at their eyes, moving where they look" : "item appeared at their eyes")
                .put("item", Names.describe(stack)).msg(dropper.name() + " dropped " + Names.describe(stack)));
            return;
        }
        if (Names.notableGroundItem(stack) && (entityUuid == null || seenOnce.add(entityUuid))) {
            hub.emit(SentryEvent.of(Category.ITEMS, "item_on_ground", pi.time()).at(pi.dim(), pi.x(), pi.y(), pi.z())
                .put("item", Names.describe(stack)).put("noAlert", true)
                .msg(Names.describe(stack) + " lying on the ground"));
        }
    }

    private void deathDrop(Cand victim, PendingItem pi, ItemStack stack) {
        DeathDrops d = deathDrops.get(victim.name());
        if (d == null) {
            d = new DeathDrops();
            d.victim = victim.name();
            d.dim = pi.dim();
            d.x = pi.x();
            d.y = pi.y();
            d.z = pi.z();
            d.time = pi.time();
            deathDrops.put(victim.name(), d);
            DeathDrops fd = d;
            hub.later(2000, () -> {
                deathDrops.remove(fd.victim);
                hub.emit(SentryEvent.of(Category.ITEMS, "death_drops", fd.time).at(fd.dim, fd.x, fd.y, fd.z)
                    .put("victim", fd.victim).put("items", fd.items)
                    .msg(fd.victim + " dropped " + fd.items.size() + " stacks on death" + summary(fd.items)));
            });
        }
        d.items.add(Names.describe(stack));
    }

    private static String summary(List<String> items) {
        List<String> notable = new ArrayList<>();
        for (String s : items)
            if (s.contains("totem") || s.contains("netherite") || s.contains("elytra") || s.contains("shulker") || s.contains("enchanted_golden"))
                notable.add(s);
        if (notable.isEmpty()) return "";
        return ": " + String.join(", ", notable.subList(0, Math.min(6, notable.size()))) + (notable.size() > 6 ? ", ..." : "");
    }

    private void usedItem(Sighting s, Use u, long now, String dim, double x, double y, double z) {
        long ms = now - u.start();
        String item = Names.itemName(u.item());
        String type;
        String verb;
        if (item.equals("potion") || item.equals("milk_bucket") || item.equals("honey_bottle") || item.equals("ominous_bottle")) {
            if (ms < 1200) return;
            type = "drink";
            verb = "drank " + Names.describe(u.item());
        } else if (isFood(item)) {
            if (ms < 1200) return;
            type = "eat";
            verb = "ate " + item;
        } else if (item.equals("bow") || item.equals("crossbow") || item.equals("trident") || item.equals("nothing") || item.equals("air")) {
            return; // arrows and tridents are logged as projectiles
        } else if (item.equals("shield")) {
            if (!hub.rateLimit("shield|" + s.name, 30_000)) return;
            type = "shield";
            verb = "blocked with a shield";
        } else {
            type = "use";
            verb = "used " + item + " for " + Math.round(ms / 100.0) / 10.0 + " s";
        }
        if (!hub.rateLimit("use|" + s.name + "|" + item, 2000)) return;
        hub.emit(SentryEvent.of(Category.CONSUMABLES, type, now).at(dim, x, y, z)
            .player(s.name, s.uuid, Confidence.HIGH, "using-item flag and held item").put("item", item)
            .put("seconds", ms / 1000.0).put("noAlert", true).msg(s.name + " " + verb));
    }

    private static boolean isFood(String n) {
        return n.contains("apple") || n.contains("bread") || n.contains("beef") || n.contains("porkchop") || n.contains("chicken")
            || n.contains("mutton") || n.contains("rabbit") || n.contains("cod") || n.contains("salmon") || n.contains("carrot")
            || n.contains("potato") || n.contains("stew") || n.contains("soup") || n.contains("cookie") || n.contains("melon_slice")
            || n.contains("berries") || n.equals("chorus_fruit") || n.equals("dried_kelp") || n.equals("pumpkin_pie")
            || n.equals("beetroot") || n.equals("rotten_flesh") || n.equals("spider_eye") || n.equals("tropical_fish")
            || n.equals("pufferfish");
    }

    private void gearChanged(Who w, Map<EquipmentSlot, ItemStack> before, List<Equipment> after, String dim, long now, List<Cand> cands) {
        boolean stand = w.type().equals("armor_stand");
        for (Equipment eq : after) {
            EquipmentSlot slot = eq.getSlot();
            if (!stand && !ARMOR.contains(slot)) continue;
            ItemStack o = before.get(slot), n = eq.getItem();
            if (Names.isEmpty(o) && Names.isEmpty(n)) continue;
            String od = Names.describe(o), nd = Names.describe(n);
            if (od.equals(nd)) continue;
            if (!Names.isEmpty(o) && !Names.isEmpty(n) && Names.itemName(o).equals(Names.itemName(n))) continue; // same item, wear changed
            String slotName = slot.name().toLowerCase(Locale.ROOT).replace('_', ' ');
            if (stand) {
                Attribution a = Attributor.blame(hub.tracker, cands, w.x(), w.y() + 1, w.z(), now, hub.cfg().reach, 1500, 300);
                String msg = Names.isEmpty(n) ? a.who() + " took " + od + " off an armor stand" : a.who() + " put " + nd + " on an armor stand";
                hub.emit(SentryEvent.of(Category.ENTITIES, "armor_stand", now).at(dim, w.x(), w.y(), w.z()).by(a)
                    .put("slot", slotName).put("before", od).put("after", nd).msg(msg));
                continue;
            }
            if (slot == EquipmentSlot.OFF_HAND
                && (Names.itemName(n).equals("totem_of_undying") || Names.itemName(o).equals("totem_of_undying"))
                && !hub.rateLimit("offhand|" + w.name(), 30_000)) continue; // totem refills in fights
            String msg;
            if (Names.isEmpty(o)) msg = w.name() + " equipped " + nd + " (" + slotName + ")";
            else if (Names.isEmpty(n)) msg = w.name() + " took off " + od + " (" + slotName + ")";
            else msg = w.name() + " swapped " + od + " for " + nd + " (" + slotName + ")";
            hub.emit(SentryEvent.of(Category.GEAR, "gear_change", now).at(dim, w.x(), w.y(), w.z())
                .by(w.confirmed("equipment packet")).put("slot", slotName).put("before", od).put("after", nd)
                .put("noAlert", true).msg(msg));
        }
    }

    private void hit(Who attacker, Who victim, String weapon, String dim, long now) {
        if (attacker.self() && !hub.cfg().logSelf) return; // the bot's own fights (e.g. a mob farm) are not tracked
        boolean ordinaryMob = !victim.player() && victim.name().equals(victim.type()) && !TAMABLE.contains(victim.type());
        if (ordinaryMob) {
            // players farming or fighting mobs: one log-only line per attacker and mob type per minute, no fight tracking
            if (!hub.rateLimit("mobhit|" + attacker.name() + "|" + victim.type(), 60_000)) return;
            hub.emit(SentryEvent.of(Category.COMBAT, "attack", now).at(dim, victim.x(), victim.y(), victim.z())
                .by(attacker.confirmed("damage packet names the attacker")).put("victim", victim.type()).put("weapon", weapon)
                .put("noAlert", true).msg(attacker.name() + " is attacking " + victim.type() + "s with " + weapon
                    + " (repeats hidden for 1 min)"));
            return;
        }
        String key = attacker.name() + "|" + victim.id();
        Fight f = fights.get(key);
        if (f == null || now - f.last > 30_000) {
            f = new Fight();
            f.attacker = attacker.name();
            f.victim = victim.player() ? victim.name() : article(victim.name()) + victim.name();
            f.dim = dim;
            f.x = victim.x();
            f.y = victim.y();
            f.z = victim.z();
            f.first = now;
            fights.put(key, f);
            SentryEvent e = SentryEvent.of(Category.COMBAT, "attack", now).at(dim, victim.x(), victim.y(), victim.z())
                .by(attacker.confirmed("damage packet names the attacker")).put("victim", f.victim).put("weapon", weapon)
                .msg(attacker.name() + " attacked " + f.victim + " with " + weapon);
            if (!attacker.player()) e.put("noAlert", true);
            hub.emit(e);
        }
        f.hits++;
        f.last = now;
    }

    /** Once a second: close fights that went quiet. */
    public void tick(long now) {
        for (Iterator<Fight> it = fights.values().iterator(); it.hasNext(); ) {
            Fight f = it.next();
            if (now - f.last < 30_000) continue;
            it.remove();
            if (f.hits > 1) {
                hub.emit(SentryEvent.of(Category.COMBAT, "fight_summary", f.last).at(f.dim, f.x, f.y, f.z)
                    .player(f.attacker, null, Confidence.CONFIRMED, "damage packets").put("victim", f.victim)
                    .put("hits", f.hits).put("seconds", (f.last - f.first) / 1000).put("noAlert", true)
                    .msg(f.attacker + " hit " + f.victim + " " + f.hits + " times over " + duration((f.last - f.first) / 1000)));
            }
        }
        lastHit.values().removeIf(h -> now - h.time() > 60_000);
        deaths.values().removeIf(t -> now - t > 60_000);
    }

    private void death(int id, long now, String dim) {
        Long prev = deaths.get(id);
        if (prev != null && now - prev < 5000) return;
        Who victim = Who.of(id);
        if (victim == null) return;
        if (!victim.player() && victim.name().equals(victim.type()) && !TAMABLE.contains(victim.type())) return;
        deaths.put(id, now);
        Hit h = lastHit.get(id);
        hub.run(() -> {
            String vname = victim.player() ? victim.name() : article(victim.name()) + victim.name();
            if (h != null && now - h.time() < 15_000) {
                hub.emit(SentryEvent.of(Category.COMBAT, "kill", now).at(dim, victim.x(), victim.y(), victim.z())
                    .player(h.attacker(), h.attackerUuid(), Confidence.CONFIRMED, "last damage packet before the death")
                    .put("victim", vname).put("weapon", h.weapon())
                    .msg(h.attacker() + " killed " + vname + " with " + h.weapon()));
            } else {
                hub.emit(SentryEvent.of(Category.COMBAT, "death", now).at(dim, victim.x(), victim.y(), victim.z())
                    .put("victim", vname).msg(vname + " died"));
            }
        });
    }

    private void pet(String type, UUID entityUuid, UUID owner, String dim, double x, double y, double z, long now) {
        if (entityUuid != null && !seenOnce.add(entityUuid)) return;
        String ownerName = Names.playerNameOrUuid(owner);
        boolean fox = type.equals("fox");
        hub.emit(SentryEvent.of(Category.PETS, fox ? "fox_trusts" : "pet", now).at(dim, x, y, z)
            .put("entity", type).put("owner", ownerName).put("owner_uuid", owner.toString()).put("noAlert", true)
            .msg(fox ? "a fox that trusts " + ownerName : article(type) + type + " owned by " + ownerName));
    }

    public int playersInView() {
        return sightings.size();
    }

    public List<String> playerNamesInView() {
        List<String> l = new ArrayList<>();
        for (Sighting s : sightings.values()) l.add(s.name);
        return l;
    }

    public boolean inView(String name) {
        for (Sighting s : sightings.values()) if (s.name != null && s.name.equalsIgnoreCase(name)) return true;
        return false;
    }
}
