package com.aquariusnetwork.sentry;

import com.aquarius.event.chat.DeathMessageChatEvent;
import com.aquarius.event.client.ClientDisconnectEvent;
import com.aquarius.module.api.Module;
import com.aquarius.network.client.ClientSession;
import com.aquarius.network.codec.PacketHandler;
import com.aquarius.network.codec.PacketHandlerCodec;
import com.aquarius.network.codec.PacketHandlerStateCodec;
import com.aquariusnetwork.sentry.core.Hub;
import com.aquariusnetwork.sentry.core.Log;
import com.aquariusnetwork.sentry.watch.BlockWatcher;
import com.aquariusnetwork.sentry.watch.ChunkWatcher;
import com.aquariusnetwork.sentry.watch.EntityWatcher;
import com.aquariusnetwork.sentry.watch.ExplosionWatcher;
import com.aquariusnetwork.sentry.watch.WorldWatcher;
import com.github.rfresh2.EventConsumer;
import org.geysermc.mcprotocollib.network.packet.Packet;
import org.geysermc.mcprotocollib.protocol.data.ProtocolState;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.PlayerAction;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundPlayerInfoRemovePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundPlayerInfoUpdatePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundRespawnPacket;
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
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundBlockDestructionPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundBlockEntityDataPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundBlockEventPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundBlockUpdatePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundExplodePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundForgetLevelChunkPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundLevelChunkWithLightPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundLevelEventPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundMapItemDataPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundSectionBlocksUpdatePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundSoundPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundPlayerActionPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundSwingPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundUseItemOnPacket;
import org.geysermc.mcprotocollib.protocol.data.game.level.block.BlockChangeEntry;

import java.util.List;
import java.util.function.Consumer;

import static com.github.rfresh2.EventConsumer.of;

/**
 * Hooks the bot's connection to the server. Every handler runs before the proxy updates its own cache
 * (high codec priority), so "what was there before" is still readable; handlers only capture data and
 * pass the work to the sentry worker thread. Handlers never change or drop packets.
 */
public class SentryModule extends Module {
    /** Inbound codecs with a higher priority run first; the proxy's own cache handlers use 0. */
    private static final int PRIORITY = 1000;

    private Hub hub;
    private ExplosionWatcher explosions;
    private ChunkWatcher chunks;
    private BlockWatcher blocks;
    private WorldWatcher world;
    private EntityWatcher entities;

    @Override
    public boolean enabledSetting() {
        return SentryPlugin.CONFIG.enabled;
    }

    @Override
    public void onEnable() {
        hub = new Hub();
        explosions = new ExplosionWatcher(hub);
        chunks = new ChunkWatcher(hub);
        blocks = new BlockWatcher(hub, explosions, chunks);
        world = new WorldWatcher(hub);
        entities = new EntityWatcher(hub, explosions, world);
        world.setEntities(entities);
        chunks.open();
        hub.every(1000, () -> {
            long now = System.currentTimeMillis();
            hub.tracker.expire(now);
            entities.tick(now);
            hub.alerts.tick();
            hub.log.flush();
            chunks.catalog.flush();
        });
        hub.every(10_000, world::saveMaps);
        hub.every(120_000, chunks::flushSnapshots);
        Log.info("AquariusSentry watching (" + SentryPlugin.CONFIG.zones.size() + " zones)");
    }

    @Override
    public void onDisable() {
        Hub h = hub;
        if (h == null) return;
        try {
            chunks.flushSnapshots(); // reads the cache here, queues the file writes on the worker
            h.run(() -> {
                world.saveMaps();
                chunks.catalog.close();
            });
        } finally {
            h.shutdown(); // queued work still runs before the worker stops
        }
    }

    public Hub hub() {
        return hub;
    }

    public EntityWatcher entities() {
        return entities;
    }

    public ChunkWatcher chunks() {
        return chunks;
    }

    public WorldWatcher world() {
        return world;
    }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            // priority 10: run before the proxy resets its cache, so zone chunks can still be saved
            of(ClientDisconnectEvent.class, 10, e -> resetSession()),
            of(DeathMessageChatEvent.class, e -> {
                if (world != null) world.onDeathMessage(e);
            })
        );
    }

    private void resetSession() {
        if (hub == null) return;
        chunks.flushSnapshots();
        hub.tracker.reset();
        entities.reset();
        chunks.reset();
    }

    /** Wraps a handler so it can never throw into the proxy and always passes the packet on unchanged. */
    private <P extends Packet> PacketHandler<P, ClientSession> watch(Consumer<P> c) {
        return (packet, session) -> {
            try {
                if (hub != null && SentryPlugin.CONFIG.enabled) c.accept(packet);
            } catch (Throwable t) {
                if (hub != null) hub.error(t);
            }
            return packet;
        };
    }

    @Override
    public PacketHandlerCodec registerClientPacketHandlerCodec() {
        return PacketHandlerCodec.clientBuilder()
            .setId("aquarius-sentry")
            .setPriority(PRIORITY)
            .state(ProtocolState.GAME, PacketHandlerStateCodec.clientBuilder()
                // blocks
                .inbound(ClientboundBlockUpdatePacket.class, watch(p -> blocks.onBlockChanges(new BlockChangeEntry[]{p.getEntry()})))
                .inbound(ClientboundSectionBlocksUpdatePacket.class, watch(p -> blocks.onBlockChanges(p.getEntries())))
                .inbound(ClientboundBlockDestructionPacket.class, watch(p -> blocks.onDestruction(p)))
                .inbound(ClientboundBlockEventPacket.class, watch(p -> blocks.onBlockEvent(p)))
                .inbound(ClientboundLevelEventPacket.class, watch(p -> blocks.onLevelEvent(p)))
                .inbound(ClientboundExplodePacket.class, watch(p -> explosions.onExplode(p)))
                // chunks
                .inbound(ClientboundLevelChunkWithLightPacket.class, watch(p -> chunks.onChunk(p)))
                .inbound(ClientboundForgetLevelChunkPacket.class, watch(p -> chunks.onForget(p.getX(), p.getZ())))
                .inbound(ClientboundBlockEntityDataPacket.class, watch(p -> chunks.onBlockEntity(p)))
                .inbound(ClientboundRespawnPacket.class, watch(p -> resetSession()))
                // entities
                .inbound(ClientboundAnimatePacket.class, watch(p -> entities.onAnimate(p)))
                .inbound(ClientboundAddEntityPacket.class, watch(p -> entities.onAddEntity(p)))
                .inbound(ClientboundRemoveEntitiesPacket.class, watch(p -> entities.onRemove(p)))
                .inbound(ClientboundSetEntityDataPacket.class, watch(p -> entities.onEntityData(p)))
                .inbound(ClientboundSetEquipmentPacket.class, watch(p -> entities.onEquipment(p)))
                .inbound(ClientboundDamageEventPacket.class, watch(p -> entities.onDamage(p)))
                .inbound(ClientboundEntityEventPacket.class, watch(p -> entities.onEntityEvent(p)))
                .inbound(ClientboundTakeItemEntityPacket.class, watch(p -> entities.onTakeItem(p)))
                .inbound(ClientboundSetPassengersPacket.class, watch(p -> entities.onPassengers(p)))
                .inbound(ClientboundSoundEntityPacket.class, watch(p -> entities.onSoundEntity(p)))
                // world
                .inbound(ClientboundSoundPacket.class, watch(p -> world.onSound(p)))
                .inbound(ClientboundPlayerInfoUpdatePacket.class, watch(p -> world.onPlayerInfoUpdate(p)))
                .inbound(ClientboundPlayerInfoRemovePacket.class, watch(p -> world.onPlayerInfoRemove(p)))
                .inbound(ClientboundMapItemDataPacket.class, watch(p -> world.onMapData(p)))
                // the bot's own actions (also those of a player controlling it), so they are not blamed on others
                .outbound(ServerboundSwingPacket.class, (p, s) -> {
                    if (hub != null) hub.tracker.selfSwing = System.currentTimeMillis();
                    return p;
                })
                .outbound(ServerboundUseItemOnPacket.class, (p, s) -> {
                    if (hub != null) hub.tracker.selfUse(p.getX(), p.getY(), p.getZ(), System.currentTimeMillis());
                    return p;
                })
                .outbound(ServerboundPlayerActionPacket.class, (p, s) -> {
                    if (hub != null && (p.getAction() == PlayerAction.START_DESTROY_BLOCK || p.getAction() == PlayerAction.STOP_DESTROY_BLOCK))
                        hub.tracker.selfDig(p.getX(), p.getY(), p.getZ(), System.currentTimeMillis());
                    return p;
                })
                .build())
            .build();
    }
}
