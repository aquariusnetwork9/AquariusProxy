package com.aquarius.feature.stash;

import org.jspecify.annotations.Nullable;

import java.util.List;

public final class StashModel {
    private StashModel() {}

    public record ContentItem(String item, int count) {}

    public record KitType(
        int id,
        String name,
        @Nullable String displayName,
        @Nullable String color,
        String matchStrictness,
        @Nullable String signature,
        List<ContentItem> contents
    ) {}

    public record KitStock(int kitTypeId, String name, int onHand, int available) {}

    public record ChestRow(
        int id, @Nullable String label, String dimension,
        int x, int y, int z, boolean isDouble, String role, boolean reachable
    ) {}

    public record ReservedShulker(
        int id, int chestId, int slot,
        @Nullable Integer kitTypeId, @Nullable String kitName,
        @Nullable String customName, @Nullable String color,
        int x, int y, int z, boolean isDouble
    ) {}

    public record Classification(@Nullable Integer kitTypeId, String classification, double confidence, String contentHash) {}

    public record ManifestLine(String kitName, int requested, int filled) {
        public int shortQty() { return Math.max(0, requested - filled); }
    }

    public record OrderSummary(
        int id, String discordUserId, @Nullable String discordChannelId, String status,
        @Nullable Integer outgoingChestId, @Nullable String paymentRef
    ) {}
}
