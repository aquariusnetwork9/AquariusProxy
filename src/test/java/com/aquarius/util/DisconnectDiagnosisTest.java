package com.aquarius.util;

import com.aquarius.network.client.SessionTrace;
import com.aquarius.util.DisconnectDiagnosis.Snapshot;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.Hand;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundPlaceRecipePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundMovePlayerPosPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundSwingPacket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

public class DisconnectDiagnosisTest {
    private static final String KICK = "You have lost connection to the server";
    private static final String SOCKS = "io.netty.handler.proxy.ProxyConnectException: socks5, password, /192.0.2.1:1407 => connect.2b2t.org/192.0.2.2:25565, ";
    private static final String HTTP = "io.netty.handler.proxy.HttpProxyHandler$HttpProxyConnectException: http, basic, /192.0.2.1:8080 => connect.2b2t.org/192.0.2.2:25565, ";

    // in the world for 50 minutes, last moved a second ago
    private static Snapshot.SnapshotBuilder inGame(String reason) {
        return Snapshot.builder().reason(reason).on2b2t(true).gotIn(true).onlineSeconds(3000).sessionLimitSeconds(8 * 3600)
            .idleSeconds(1).tps(19.8);
    }

    private static Snapshot.SnapshotBuilder atLogin(String reason, int failures) {
        return Snapshot.builder().reason(reason).on2b2t(true).failures(failures).sessionLimitSeconds(8 * 3600).tps(20);
    }

    private static void says(String part, Snapshot.SnapshotBuilder s) {
        var text = DisconnectDiagnosis.explain(s.build());
        assertNotNull(text);
        assertTrue(text.contains(part), text);
        assertFalse(text.contains("\n"));
        assertFalse(text.contains("192.0.2"), text);
    }

    private static void saysNothing(Snapshot.SnapshotBuilder s) {
        assertNull(DisconnectDiagnosis.explain(s.build()));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "status: 402 Payment Required | ran out of data | true",
        "status: 407 Proxy Authentication Required | refused the login | true",
        "authStatus: UNKNOWN(1) | refused the login | true",
        "authStatus: FAILURE(255) | refused the login | true",
        "status: 403 Forbidden | doesn't allow | false",
        "status: FORBIDDEN(2) | doesn't allow | false",
        "status: FAILURE(1) | couldn't reach the server | false",
        "status: 502 Bad Gateway | couldn't reach the server | false",
        "timeout | doesn't answer | false",
    })
    public void proxy(String end, String part, boolean refusal) {
        for (var start : new String[]{SOCKS, HTTP}) {
            says(part, atLogin(start + end, 1).viaProxy(true));
            assertEquals(refusal, DisconnectDiagnosis.isProxyRefusal(start + end));
        }
    }

    @Test
    public void proxyLookalikes() {
        assertFalse(DisconnectDiagnosis.isProxyRefusal("status: 402"));
        assertFalse(DisconnectDiagnosis.isProxyRefusal("You are already connected to this proxy"));
        saysNothing(atLogin(SOCKS + "disconnected", 1));
    }

    @Test
    public void idleKick() {
        says("antiAFK on", inGame(KICK).onlineSeconds(1255).idleSeconds(1200));
        says("antiAFK swing", inGame(KICK).onlineSeconds(1255).idleSeconds(1200).antiAfk(true));
        says("nothing for 20 minutes", inGame(KICK).onlineSeconds(9000).idleSeconds(1201).prio(true));
        says("nothing for 20 minutes", inGame(KICK).onlineSeconds(1255).idleSeconds(3));
        saysNothing(inGame(KICK).onlineSeconds(1100).idleSeconds(1100));
        saysNothing(inGame(KICK).onlineSeconds(9000).idleSeconds(600));
    }

    @Test
    public void kick() {
        says("its own proxy", atLogin(KICK, 1).onlineSeconds(1));
        says("no other bot", atLogin(KICK, 1).onlineSeconds(1).viaProxy(true));
        saysNothing(atLogin(KICK, 1).onlineSeconds(1).prio(true));
        says("banned", inGame(KICK).inQueue(true).queuePosition(1));
        saysNothing(inGame(KICK).inQueue(true).queuePosition(40));
        saysNothing(inGame(KICK).inQueue(true).queuePosition(0).onlineSeconds(20));
        says("8 hour limit", inGame(KICK).onlineSeconds(28810));
        saysNothing(inGame(KICK).onlineSeconds(28810).prio(true));
        says("faster", inGame(KICK).clickedTooFast(true).onlineSeconds(1255));
        says("back 4 times", inGame(KICK).setbacks(4));
        says("14 seconds", inGame(KICK).silentSeconds(14));
        says("6 of 20", inGame(KICK).tps(6.2));
        saysNothing(inGame(KICK));
        saysNothing(inGame(KICK).onlineSeconds(1255).on2b2t(false));
    }

    @Test
    public void connection() {
        saysNothing(atLogin("Connection closed.", 1));
        says("3 tries in a row", atLogin("Connection closed.", 3));
        says("Nothing is wrong", atLogin("-----\nConnection verified. You may now re-connect.\n-----", 1));
        says("its proxy", inGame("java.net.SocketException: Connection reset").viaProxy(true));
        says("internet", inGame("java.net.SocketException: Connection reset"));
        says("5 of 20", inGame("java.net.SocketException: Connection reset").tps(5));
        says("went dead", inGame("Read timed out.").silentSeconds(60));
        says("clears up", atLogin("You are already connected to this proxy!", 2));
        says("somewhere else", atLogin("You are already connected to this proxy!", 12));
        says("DNS", atLogin("java.net.UnknownHostException: connect.2b2t.org", 1));
        says("login servers", atLogin("Login failed: Authentication service unavailable.", 1));
        says("address, port and type", atLogin("io.netty.channel.AbstractChannel$AnnotatedConnectException: Connection refused: /192.0.2.1:1080", 1).viaProxy(true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Manual Disconnect", "System Disconnect", "Login Failed", "[AutoDisconnect] Health: 4.0 <= 5", "Server restarting", "Server closed.",
        "ElytraPilot: out of usable elytra, emergency logout", "You are logging in too fast, try again later."})
    public void reasonSaysItAll(String reason) {
        saysNothing(inGame(reason));
        saysNothing(atLogin(reason, 5));
    }

    @Test
    public void trace() {
        var t = new SessionTrace(0);
        t.sent(new ServerboundMovePlayerPosPacket(true, false, 10.5, 64, 10.5), 1000);
        for (int i = 2; i < 1000; i++) t.sent(new ServerboundMovePlayerPosPacket(true, false, 10.5, 64 + i % 2, 10.5), i * 1000L);
        assertEquals(999, t.idleSeconds(1_000_000));
        t.sent(new ServerboundSwingPacket(Hand.MAIN_HAND), 1_000_000);
        assertEquals(0, t.idleSeconds(1_000_000));
        t.sent(new ServerboundMovePlayerPosPacket(true, false, 10.8, 64, 10.5), 1_005_000);
        assertEquals(5, t.idleSeconds(1_010_000));
        t.received(1_000_000);
        assertEquals(10, t.silentSeconds(1_010_000));
        for (int i = 0; i < 3; i++) t.setback(1_000_000 + i * 2000);
        assertEquals(3, t.setbacks(1_005_000));
        assertEquals(1, t.setbacks(1_013_000));
    }

    @Test
    public void recipeClicks() {
        var t = new SessionTrace(0);
        for (int i = 0; i < 60; i++) t.sent(new ServerboundPlaceRecipePacket(0, 0, false), i * 250L);
        assertFalse(t.clickedTooFast(15_000));
        for (int i = 0; i < 20; i++) t.sent(new ServerboundPlaceRecipePacket(0, 0, false), 20_000 + i * 50L);
        assertTrue(t.clickedTooFast(22_000));
        assertFalse(t.clickedTooFast(30_000));
    }
}
