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
            "com.aquarius.via"
        ));
    }
}
