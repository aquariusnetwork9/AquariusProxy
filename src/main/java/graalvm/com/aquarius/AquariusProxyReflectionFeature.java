package graalvm.com.aquarius;

import java.util.List;

public class AquariusProxyReflectionFeature extends AbstractGraalVMReflectionFeature {
    public AquariusProxyReflectionFeature() {
        super(List.of(
            "com.viaversion.nbt",
            "com.viaversion.viabackwards.api",
            "com.viaversion.viabackwards.protocol",
            "com.viaversion.viarewind.api",
            "com.viaversion.viarewind.protocol",
            "com.viaversion.viaversion.api",
            "com.viaversion.viaversion.protocols",
            "com.aquarius.database.dto",
            "com.aquarius.event",
            "com.aquarius.feature.api",
            "com.aquarius.feature.elytra",
            "com.aquarius.feature.permissions",
            "com.aquarius.feature.queue.mcping",
            "com.aquarius.terminal",
            "com.aquarius.util.config",
            "com.aquarius.via",
            "com.aquariusnetwork.sentry",
            "net.aquariusnetwork.worldsaver",
            "com.shallowplague.amethyst",
            "com.aquarius.feature.viewer",
            "com.aquarius.feature.chatschema",
            "com.aquarius.feature.tasks",
            "com.aquarius.feature.waypoints",
            "com.aquarius.feature.whitelist",
            "com.aquarius.feature.highways",
            "com.aquarius.feature.litematica",
            "com.aquarius.feature.pearlapi",
            "com.aquarius.feature.replay",
            "com.aquarius.module.impl",
            "com.aquarius.plugin.api"
        ));
    }
}
