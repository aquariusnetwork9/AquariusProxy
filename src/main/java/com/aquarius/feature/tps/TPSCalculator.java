package com.aquarius.feature.tps;

import com.aquarius.Proxy;
import com.aquarius.event.client.ClientConnectEvent;
import com.aquarius.event.client.ClientTickEvent;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.CACHE;
import static com.aquarius.Globals.EVENT_BUS;

/**
 * Instances of this class will not be garbage collected by default
 *
 * If you want to dispose of it, you must unsubscribe it from the event bus manually
 */
public class TPSCalculator extends BaseTPSCalculator {
    private long prevWorldTimeUpdate = -1;
    private long prevGameTime = 0;

    public TPSCalculator(int tpsBufferSize) {
        super(tpsBufferSize);
        EVENT_BUS.subscribe(this,
            of(ClientConnectEvent.class, (e) -> reset()),
            of(ClientTickEvent.class, this::onTick),
            of(ClientTickEvent.Starting.class, (e) -> reset()),
            of(ClientTickEvent.Stopped.class, (e) -> reset())
        );
    }

    private void onTick(ClientTickEvent event) {
        if (!Proxy.getInstance().isOnlineForAtLeastDuration(Duration.ofSeconds(1))) return;
        var worldTimeData = CACHE.getChunkCache().getWorldTimeData();
        if (worldTimeData == null) return;
        long lastUpdate = worldTimeData.getLastUpdate();
        if (prevWorldTimeUpdate == -1) {
            prevWorldTimeUpdate = lastUpdate;
            prevGameTime = worldTimeData.getGameTime();
            return;
        }
        if (prevWorldTimeUpdate == lastUpdate) return;
        var msElapsed = lastUpdate - prevWorldTimeUpdate;
        prevWorldTimeUpdate = lastUpdate;
        long ticks = ticksBetween(prevGameTime, worldTimeData.getGameTime());
        prevGameTime = worldTimeData.getGameTime();
        recordTick(TimeUnit.MILLISECONDS.toNanos(msElapsed), ticks);
    }

    /** The server sends the time every 20 ticks, but also in between, for example when a command sets it. */
    static long ticksBetween(long gameTimeBefore, long gameTime) {
        long ticks = gameTime - gameTimeBefore;
        return ticks >= 1 && ticks <= 100 ? ticks : 20; // the server can also send a game time that does not run
    }

    @Override
    public void reset() {
        super.reset();
        prevWorldTimeUpdate = -1;
    }
}
