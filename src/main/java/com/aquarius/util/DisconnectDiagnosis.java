package com.aquarius.util;

import lombok.Builder;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Best guess at why the server or proxy dropped us. Servers don't say, so this goes by what happened just before.
 */
@UtilityClass
public class DisconnectDiagnosis {
    /** This many refusals in a row: tell the owner and slow the retries down. */
    public static final int PROXY_REFUSED_LIMIT = 5;
    public static final int PROXY_REFUSED_DELAY_SECONDS = 300;

    private static final Pattern PROXY_UNPAID = Pattern.compile("status: 402\\b");
    private static final Pattern PROXY_LOGIN = Pattern.compile("status: 40[17]\\b|authstatus");
    private static final Pattern PROXY_FORBIDDEN = Pattern.compile("status: (403|forbidden)");
    private static final Pattern PROXY_NO_ROUTE = Pattern.compile("status: (50[0234]|failure|network_unreachable|host_unreachable|refused|ttl_expired|rejected)");

    @Builder
    public record Snapshot(
        String reason,
        boolean on2b2t,
        boolean prio,
        boolean viaProxy,
        boolean antiAfk,
        // reached the queue or the world
        boolean gotIn,
        boolean inQueue,
        int queuePosition,
        long onlineSeconds,
        long sessionLimitSeconds,
        long idleSeconds,
        long silentSeconds,
        double tps,
        boolean clickedTooFast,
        int setbacks,
        // tries in a row that never got in, this one included
        int failures
    ) {}

    private static boolean isProxyError(String reason) {
        return reason.contains("io.netty.handler.proxy.") || reason.contains("proxyconnectexception");
    }

    /** The proxy itself says no: trying again changes nothing until somebody fixes the plan or the login. */
    public static boolean isProxyRefusal(String reason) {
        var r = reason.toLowerCase(Locale.ROOT);
        return isProxyError(r) && (PROXY_UNPAID.matcher(r).find() || PROXY_LOGIN.matcher(r).find());
    }

    public static boolean isIdleKick(long onlineSeconds, long idleSeconds) {
        return isTwentyMinutes(onlineSeconds) || isTwentyMinutes(idleSeconds);
    }

    // without a queue the clock starts at the login, up to a minute before the bot is in the world
    private static boolean isTwentyMinutes(long seconds) {
        return seconds >= 19 * 60 + 30 && seconds <= 21 * 60 + 30;
    }

    /** One line without a line break, or null when nothing useful is known. */
    public static @Nullable String explain(Snapshot s) {
        var r = s.reason().toLowerCase(Locale.ROOT);
        if (isProxyError(r)) return proxy(r);
        if (r.contains("connection verified")) return "2b2t's connection check. Nothing is wrong, the next try gets in.";
        if (r.startsWith("you have lost connection to the server")) return s.on2b2t() ? kick(s) : null;
        if (r.startsWith("your connection to 2b2t encountered a problem") || r.startsWith("an internal error occurred in your connection"))
            return "a problem on the server's side. There's nothing to fix.";
        if (r.startsWith("you are already connected to this proxy"))
            return s.failures() >= 10
                ? "the account is logged in somewhere else. Check your own game and your other bots."
                : "the server hasn't noticed yet that the bot left. This clears up by itself.";
        if (r.startsWith("authentication servers are down") || r.contains("authentication service unavailable"))
            return "the Minecraft login servers have trouble. This clears up by itself.";
        if (r.contains("unknownhostexception"))
            return "this machine has no internet or its DNS doesn't work. If only this bot says it, check the server address.";
        if (r.contains("connection refused"))
            return s.viaProxy()
                ? "nothing answers at its proxy's address. Check the proxy's address, port and type."
                : "the server is down or restarting.";
        if (r.contains("connection timed out"))
            return s.viaProxy()
                ? "its proxy doesn't answer. If it stays that way, use another one."
                : "the server is down, or this machine's internet is.";
        if (r.startsWith("connection closed") && !s.gotIn())
            return s.failures() >= 2 ? "the server is down or restarting. " + s.failures() + " tries in a row failed." : null;
        if (r.startsWith("read timed out") || r.startsWith("connection closed") || r.contains("connection reset") || r.contains("broken pipe")
            || r.contains("connection was aborted") || r.contains("forcibly closed") || r.contains("closedchannelexception"))
            return cut(s, r.startsWith("read timed out"));
        return null;
    }

    private static @Nullable String proxy(String r) {
        if (PROXY_UNPAID.matcher(r).find()) return "its proxy plan ran out of data or isn't paid. Top it up with your provider.";
        if (PROXY_LOGIN.matcher(r).find()) return "its proxy refused the login. The user name or password is wrong, or the plan ended.";
        if (PROXY_FORBIDDEN.matcher(r).find()) return "its proxy doesn't allow this connection. Ask your provider whether it blocks Minecraft servers.";
        if (PROXY_NO_ROUTE.matcher(r).find()) return "its proxy works but couldn't reach the server. The server may be down, or the provider blocks it.";
        if (r.contains("timeout") || r.contains("timed out")) return "its proxy doesn't answer. If it stays that way, use another one.";
        return null;
    }

    private static @Nullable String kick(Snapshot s) {
        if (!s.prio() && s.onlineSeconds() <= 5)
            return "too many accounts without priority queue on one IP address. " + (s.viaProxy()
                ? "Give the bot a proxy that no other bot uses."
                : "Give the bot its own proxy.");
        if (s.inQueue())
            return !s.prio() && s.queuePosition() <= 1 && s.onlineSeconds() > 60
                ? "2b2t banned this IP address. To check, try the same account from another address."
                : null;
        if (!s.gotIn()) return null;
        if (s.clickedTooFast()) return "clicked faster than 2b2t allows. Slow down macros and inventory mods.";
        if (s.setbacks() >= 3) return "the anti-cheat. 2b2t moved the bot back " + s.setbacks() + " times in the last 10 seconds.";
        if (isIdleKick(s.onlineSeconds(), s.idleSeconds()))
            return "did nothing for 20 minutes, and 2b2t kicks for that. " + (s.antiAfk()
                ? "AntiAFK is on, so check that antiAFK swing or antiAFK walk is on too."
                : "Turn on AntiAFK: antiAFK on");
        if (!s.prio() && Math.abs(s.onlineSeconds() - s.sessionLimitSeconds()) <= 30)
            return "2b2t's " + s.sessionLimitSeconds() / 3600 + " hour limit for players without priority queue. The bot queues again.";
        return lag(s);
    }

    private static @Nullable String lag(Snapshot s) {
        if (s.inQueue() || !s.gotIn()) return null;
        if (s.silentSeconds() >= 10) return "server lag. Nothing came from the server for " + s.silentSeconds() + " seconds.";
        if (s.tps() < 8) return "server lag. The server ran at " + Math.round(s.tps()) + " of 20 ticks per second.";
        return null;
    }

    private static String cut(Snapshot s, boolean silent) {
        var lag = silent ? null : lag(s);
        if (lag != null) return lag;
        var what = silent ? "the line went dead. " : "the line was cut. ";
        return what + (s.viaProxy()
            ? "If only this bot drops, it's its proxy."
            : "If your other bots drop too, it's the server or this machine's internet.");
    }
}
