package net.aquariusnetwork.worldsaver;

import org.geysermc.mcprotocollib.protocol.data.game.chunk.ChunkSection;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;
import org.geysermc.mcprotocollib.protocol.data.game.level.block.BlockEntityInfo;

import java.util.List;
import java.util.Map;

public record ChunkSnapshot(
    String dimension,
    int x,
    int z,
    int minSection,
    ChunkSection[] sections,
    List<BlockEntityInfo> blockEntities,
    Map<Long, ItemStack[]> containers,
    ServerRegistries registries
) {
}
