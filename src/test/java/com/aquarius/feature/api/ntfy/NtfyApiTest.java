package com.aquarius.feature.api.ntfy;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

public class NtfyApiTest {
    private static final long S = TimeUnit.SECONDS.toNanos(1);

    @Test
    public void sameDisconnectIsSentOnceUntilBackInGame() {
        var api = new NtfyApi();
        assertFalse(api.isRepeat(NtfyAlert.OFFLINE, "proxy refused", 0));
        assertTrue(api.isRepeat(NtfyAlert.OFFLINE, "proxy refused", 5 * S));
        assertFalse(api.isRepeat(NtfyAlert.OFFLINE, "kicked", 6 * S));
        assertFalse(api.isRepeat(NtfyAlert.CLIENT_ONLINE, "in game", 7 * S));
        assertFalse(api.isRepeat(NtfyAlert.OFFLINE, "proxy refused", 8 * S));
        assertFalse(api.isRepeat(NtfyAlert.OFFLINE, "proxy refused", 700 * S));
    }

    @Test
    public void everyTotemAndVisitIsSent() {
        var api = new NtfyApi();
        for (int i = 0; i < 3; i++) {
            assertFalse(api.isRepeat(NtfyAlert.TOTEM_POP, "3 left", i * S));
            assertFalse(api.isRepeat(NtfyAlert.VISUAL_RANGE, "Steve entered", i * S));
        }
    }

    @Test
    public void outOfTotemsOncePerTimeItRunsOut() {
        var api = new NtfyApi();
        assertFalse(api.isRepeat(NtfyAlert.NO_TOTEMS, "none", 0));
        assertTrue(api.isRepeat(NtfyAlert.NO_TOTEMS, "none", 3600 * S));
        assertFalse(api.isRepeat(NtfyAlert.TOTEM_POP, "0 left", 3601 * S));
        assertFalse(api.isRepeat(NtfyAlert.NO_TOTEMS, "none", 3602 * S));
    }

    @Test
    public void idsAreUnique() {
        assertEquals(NtfyAlert.values().length, Arrays.stream(NtfyAlert.values()).map(a -> a.id).distinct().count());
    }
}
