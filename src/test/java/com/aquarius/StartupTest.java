package com.aquarius;

import com.aquarius.feature.queue.mcping.MCPing;
import com.aquarius.util.Wait;
import com.aquarius.util.config.Config;
import com.aquarius.util.config.LaunchConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledInNativeImage;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(TestLogCaptureJunitExtension.class)
@DisabledInNativeImage
public class StartupTest {
    @Test
    public void launchZenithServer() {
        var launchThread = new AtomicReference<Thread>();
        try {
            var config = new Config();
            config.interactiveTerminal.enable = false;
            config.server.bind.port = 0;
            TestUtils.setConfigFile(config);

            var launchConfig = new LaunchConfig();
            launchConfig.auto_update = false;
            launchConfig.auto_update_launcher = false;
            TestUtils.setLaunchConfigFile(launchConfig);

            launchThread.set(Thread.ofPlatform().daemon().start(Proxy::main));

            assertTrue(Wait.waitUntil(() ->
                        !launchThread.get().isAlive()
                            || (Proxy.getInstance().getServer() != null && Proxy.getInstance().getServer().isListening()),
                    10),
                "Failed to start Aquarius server"
            );

            try {
                var response = MCPing.INSTANCE.ping("localhost", Proxy.getInstance().getServer().getPort(), 5000, false);
                assertEquals("AquariusProxy", response.version().name());
            } catch (Exception e) {
                fail("Failed to ping local Aquarius mc server", e);
            }
        } finally {
            var t = launchThread.get();
            if (t != null) {
                t.interrupt();
            }
        }
    }
}
