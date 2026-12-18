package com.aquarius.feature.api.mcstatus.model;

public record MCStatusMotdData(
    String raw,
    String clean,
    String html
) {
}
