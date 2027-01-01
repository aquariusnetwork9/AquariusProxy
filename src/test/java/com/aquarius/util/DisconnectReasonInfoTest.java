package com.aquarius.util;

import com.aquarius.util.DisconnectReasonInfo.DisconnectCategory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class DisconnectReasonInfoTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "You have lost connection to the server | KICK",
        "ElytraPilot: out of usable elytra — emergency logout | ZENITH_MODULE",
        "Aquarius Miner: area cleared | ZENITH_MODULE",
        "Pitstop logout | ZENITH_MODULE",
        "[AutoDisconnect] Thunder | ZENITH_MODULE",
        "[Active Hours] Registered Time: 14:42 | ZENITH_MODULE",
        "io.netty.handler.proxy.ProxyConnectException: socks5, password, /1.2.3.4:1080 => connect.2b2t.org/5.6.7.8:25565, status: FAILURE(1) | SOCKS_PROXY",
        "io.netty.handler.proxy.HttpProxyHandler$HttpProxyConnectException: http, basic, /1.2.3.4:80 => connect.2b2t.org/5.6.7.8:25565, status: 402 Payment Required | SOCKS_PROXY",
        "java.net.UnknownHostException: 2b2t.org | CONNECTION_ISSUE_PLAYER",
        "java.net.SocketException: Connection reset | CONNECTION_ISSUE",
        "Login Failed | AUTHENTICATION_FAIL",
        "Cannot join online mode server with offline auth | AUTHENTICATION_FAIL",
        "Login failed: Authentication service unavailable. | AUTHENTICATION_RATE_LIMIT",
        "You are logging in too fast, try again later. | AUTHENTICATION_RATE_LIMIT",
        "You are already connected to this proxy! | ALREADY_CONNECTED",
    })
    public void category(String reason, DisconnectCategory expected) {
        assertEquals(expected, DisconnectReasonInfo.getDisconnectCategory(reason));
    }
}
