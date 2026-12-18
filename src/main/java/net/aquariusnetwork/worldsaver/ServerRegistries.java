package net.aquariusnetwork.worldsaver;

import org.geysermc.mcprotocollib.protocol.data.game.RegistryEntry;

import java.util.List;
import java.util.Map;

public record ServerRegistries(List<String> biomes, List<String> enchantments) {
    public static final ServerRegistries EMPTY = new ServerRegistries(List.of(), List.of());

    public static ServerRegistries from(Map<String, List<RegistryEntry>> entries) {
        return new ServerRegistries(ids(entries.get("minecraft:worldgen/biome")), ids(entries.get("minecraft:enchantment")));
    }

    private static List<String> ids(List<RegistryEntry> list) {
        if (list == null) return List.of();
        return list.stream().map(RegistryEntry::getId).toList();
    }

    public String biome(int index) {
        return index >= 0 && index < biomes.size() ? biomes.get(index) : "minecraft:plains";
    }

    public String enchantment(int index) {
        return index >= 0 && index < enchantments.size() ? enchantments.get(index) : null;
    }
}
