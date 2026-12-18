package com.aquarius.feature.pearlapi;

import com.aquarius.Proxy;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandOutputHelper;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.gson.Gson;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.*;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static com.aquarius.Globals.*;

/** Routes for the PearlPlus web API. Same paths, bodies and status codes as PearlPlusWebAPI 1.3.0. */
public class PearlApiHandler extends SimpleChannelInboundHandler<FullHttpRequest> {
    private static final Gson GSON = new Gson();
    private static final Pattern PEARL_ID = Pattern.compile("^[^\\s\"'\\\\]{1,64}$");
    private static final Cache<String, Integer> RATE = CacheBuilder.newBuilder()
        .expireAfterWrite(1, TimeUnit.MINUTES)
        .build();

    public record ErrorResponse(String error) { }
    public record StatusRequest(String playerName) { }
    public record StatusResponse(List<String> pearls, List<String> output, String minecraftServer, String botUsername,
                                 boolean botConnected, String loadCommand, String defaultPearlId) { }
    public record LoadRequest(String playerName, String pearlId) { }
    public record LoadResponse(String status, String pearlId, List<String> output) { }
    public record AuthChallengeRequest(String playerName) { }
    public record AuthChallengeResponse(String serverId) { }
    public record AuthVerifyRequest(String playerName, String serverId) { }
    public record AuthTokenResponse(String playerName, String token) { }

    private record Reply(int status, Object body) { }

    @Override
    protected void channelRead0(final ChannelHandlerContext nettyCtx, final FullHttpRequest req) {
        final String path = req.uri().split("\\?", 2)[0];
        final String ip = clientIp(nettyCtx, req);
        final String body = req.content().toString(StandardCharsets.UTF_8);
        final String auth = req.headers().get(HttpHeaderNames.AUTHORIZATION);
        if (req.method() != HttpMethod.POST) {
            respond(nettyCtx, new Reply(404, new ErrorResponse("Not found")));
            return;
        }
        EXECUTOR.execute(() -> {
            Reply reply;
            try {
                reply = route(path, body, auth, ip);
            } catch (final Exception e) {
                MODULE_LOG.warn("PearlPlus web API error on {}", path, e);
                reply = new Reply(400, new ErrorResponse("Bad request"));
            }
            respond(nettyCtx, reply);
        });
    }

    private Reply route(final String path, final String body, final String auth, final String ip) {
        final var cfg = CONFIG.client.extra.pearlPlus.webApi;
        switch (path) {
            case "/pearlplus/auth/challenge", "/pearlplus/auth/verify" -> {
                if (!cfg.selfServiceEnabled)
                    return new Reply(403, new ErrorResponse("Self-service tokens are turned off on this bot. Ask its owner for a token"));
                if (isLimited("auth-ip:" + ip, 10))
                    return new Reply(429, new ErrorResponse("Too many token requests, try again in a minute"));
                return path.endsWith("challenge") ? challenge(body) : verify(body, ip);
            }
            case "/pearlplus/status", "/pearlplus/load" -> {
                final var identity = UserTokens.authenticate(auth);
                final var rateKey = identity != null ? identity.rateLimitKey() : "ip:" + ip;
                if (cfg.rateLimiter && isLimited(rateKey, cfg.rateLimitRequestsPerMinute)) {
                    MODULE_LOG.warn("PearlPlus web API rate limit exceeded for {} ({})", rateKey, ip);
                    return new Reply(429, new ErrorResponse("Rate limit exceeded"));
                }
                if (identity == null) {
                    if (cfg.authFailuresPerMinute > 0 && isLimited("authfail", cfg.authFailuresPerMinute)) {
                        MODULE_LOG.warn("PearlPlus web API failed-login limit reached; rejected request from {}", ip);
                        return new Reply(429, new ErrorResponse("Too many failed logins, try again in a minute"));
                    }
                    final String reason = auth == null ? "Authorization header missing" : "Invalid auth token";
                    MODULE_LOG.warn("PearlPlus web API denied request from {}: {}", ip, reason);
                    return new Reply(401, new ErrorResponse(reason));
                }
                return path.endsWith("status") ? status(body, identity, ip) : load(body, identity, ip);
            }
            default -> {
                return new Reply(404, new ErrorResponse("Not found"));
            }
        }
    }

    private Reply status(final String body, final UserTokens.Identity identity, final String ip) {
        final var req = GSON.fromJson(body, StatusRequest.class);
        final String playerName = req == null || req.playerName() == null ? null : req.playerName().trim();
        if (playerName == null || !UserTokens.MC_NAME.matcher(playerName).matches())
            return new Reply(400, new ErrorResponse("playerName is required and must be a valid Minecraft name"));
        final Reply denied = checkAccess(identity, playerName, ip);
        if (denied != null) return denied;
        final var snap = readPearls(playerName);
        return new Reply(200, new StatusResponse(
            snap.pearls(),
            List.of("Loaded pearls from PearlPlus config"),
            serverAddress(),
            CONFIG.authentication.username,
            Proxy.getInstance().isConnected(),
            snap.loadCommand(),
            snap.resolveDefault()));
    }

    private Reply load(final String body, final UserTokens.Identity identity, final String ip) {
        final var req = GSON.fromJson(body, LoadRequest.class);
        final String playerName = req == null || req.playerName() == null ? null : req.playerName().trim();
        String pearlId = req == null || req.pearlId() == null ? null : req.pearlId().trim();
        if (pearlId != null && pearlId.isEmpty()) pearlId = null;
        if (playerName == null || !UserTokens.MC_NAME.matcher(playerName).matches()
            || (pearlId != null && !PEARL_ID.matcher(pearlId).matches()))
            return new Reply(400, new ErrorResponse("playerName is required; pearlId must have no spaces or quotes"));
        final Reply denied = checkAccess(identity, playerName, ip);
        if (denied != null) return denied;
        final var snap = readPearls(playerName);
        if (!Proxy.getInstance().isConnected())
            return new Reply(503, new ErrorResponse("Bot is not connected to the server (offline or in queue)"));
        if (snap.pearls().isEmpty())
            return new Reply(404, new ErrorResponse("No pearls registered for " + playerName));
        if (pearlId == null) {
            pearlId = snap.resolveDefault();
            if (pearlId == null)
                return new Reply(400, new ErrorResponse("You have several pearls, pick one: " + String.join(", ", snap.pearls())));
        } else {
            final String wanted = pearlId;
            final var match = snap.pearls().stream().filter(x -> x.equalsIgnoreCase(wanted)).findFirst();
            if (match.isEmpty())
                return new Reply(404, new ErrorResponse("No pearl named " + wanted + ". Your pearls: " + String.join(", ", snap.pearls())));
            pearlId = match.get();
        }
        final String command = "pp load " + playerName + " " + pearlId;
        final var context = CommandContext.create(command, PearlApiCommandSource.INSTANCE);
        MODULE_LOG.info("PearlPlus web API executed command: {} (token: {}, ip: {})", command,
            identity.isMaster() ? "master" : identity.playerName(), ip);
        COMMAND.execute(context);
        context.getSource().logEmbed(context, context.getEmbed());
        CommandOutputHelper.logMultiLineOutputToTerminal(context.getMultiLineOutput());
        CommandOutputHelper.logMultiLineOutputToDiscord(context.getMultiLineOutput());
        final List<String> output = new ArrayList<>(context.getMultiLineOutput());
        if (context.getEmbed().title() != null) output.addFirst(context.getEmbed().title());
        return new Reply(200, new LoadResponse("queued", pearlId, output));
    }

    private Reply challenge(final String body) {
        final var req = GSON.fromJson(body, AuthChallengeRequest.class);
        final String playerName = req == null || req.playerName() == null ? null : req.playerName().trim();
        if (playerName == null || !UserTokens.MC_NAME.matcher(playerName).matches())
            return new Reply(400, new ErrorResponse("playerName is required and must be a valid Minecraft name"));
        return new Reply(200, new AuthChallengeResponse(SelfService.newChallenge(playerName)));
    }

    private Reply verify(final String body, final String ip) {
        final var req = GSON.fromJson(body, AuthVerifyRequest.class);
        final String playerName = req == null || req.playerName() == null ? null : req.playerName().trim();
        if (playerName == null || !UserTokens.MC_NAME.matcher(playerName).matches()
            || req.serverId() == null || req.serverId().isBlank())
            return new Reply(400, new ErrorResponse("playerName and serverId are required"));
        final var result = SelfService.verifyAndIssue(playerName, req.serverId().trim(),
            name -> !readPearls(name).pearls().isEmpty());
        if (result.error() != null) {
            MODULE_LOG.warn("PearlPlus web API self-service token refused for {} from {}: {}", playerName, ip, result.error());
            return new Reply(result.status(), new ErrorResponse(result.error()));
        }
        return new Reply(200, new AuthTokenResponse(result.playerName(), result.token()));
    }

    private Reply checkAccess(final UserTokens.Identity identity, final String playerName, final String ip) {
        if (identity.mayAccess(playerName)) return null;
        MODULE_LOG.warn("PearlPlus web API denied request from {}: token for {} tried to access {}", ip, identity.playerName(), playerName);
        return new Reply(403, new ErrorResponse("This token can only access pearls for " + identity.playerName()));
    }

    private record PearlSnapshot(List<String> pearls, String playerDefault, String globalDefault, String loadCommand) {
        String resolveDefault() {
            for (String candidate : new String[] {playerDefault, globalDefault}) {
                if (candidate == null || candidate.isBlank()) continue;
                for (String p : pearls) if (p.equalsIgnoreCase(candidate)) return p;
            }
            return pearls.size() == 1 ? pearls.getFirst() : null;
        }
    }

    private static PearlSnapshot readPearls(final String playerName) {
        final var pp = CONFIG.client.extra.pearlPlus;
        final Set<String> pearls = new LinkedHashSet<>();
        String playerDefault = null;
        for (var entry : pp.players.values()) {
            if (entry == null || entry.playerName == null || !entry.playerName.equalsIgnoreCase(playerName)) continue;
            if (playerDefault == null && entry.defaultPearlId != null && !entry.defaultPearlId.isBlank())
                playerDefault = entry.defaultPearlId;
            for (var e : entry.pearls.entrySet()) {
                final String id = e.getValue() != null && e.getValue().pearlId != null && !e.getValue().pearlId.isBlank()
                    ? e.getValue().pearlId : e.getKey();
                if (id != null) pearls.add(id);
            }
        }
        final List<String> sorted = new ArrayList<>(pearls);
        sorted.sort(String.CASE_INSENSITIVE_ORDER);
        final String loadCommand = pp.autoLoad.loadCommand == null || pp.autoLoad.loadCommand.isBlank() ? "load" : pp.autoLoad.loadCommand;
        return new PearlSnapshot(sorted, playerDefault, pp.defaultPearlId, loadCommand);
    }

    private static String serverAddress() {
        final var address = CONFIG.client.server.address;
        return address == null || address.isBlank() ? null : address;
    }

    private static synchronized boolean isLimited(final String key, final int perMinute) {
        final Integer count = RATE.getIfPresent(key);
        final int n = count == null ? 0 : count;
        RATE.put(key, n + 1);
        return n >= perMinute;
    }

    /** Behind cloudflared every request comes from loopback, so CF-Connecting-IP is trusted only then. */
    private static String clientIp(final ChannelHandlerContext ctx, final FullHttpRequest req) {
        String ip = ctx.channel().remoteAddress() instanceof InetSocketAddress a ? a.getAddress().getHostAddress() : "?";
        if (ip.equals("127.0.0.1") || ip.equals("0:0:0:0:0:0:0:1") || ip.equals("::1")) {
            final String cf = req.headers().get("CF-Connecting-IP");
            if (cf != null && !cf.isBlank()) return cf.trim();
        }
        return ip;
    }

    private static void respond(final ChannelHandlerContext nettyCtx, final Reply reply) {
        final ByteBuf content = Unpooled.copiedBuffer(GSON.toJson(reply.body()), StandardCharsets.UTF_8);
        final FullHttpResponse resp = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.valueOf(reply.status()), content);
        resp.headers().set(HttpHeaderNames.CONTENT_TYPE, "application/json");
        resp.headers().setInt(HttpHeaderNames.CONTENT_LENGTH, content.readableBytes());
        resp.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
        nettyCtx.writeAndFlush(resp).addListener(ChannelFutureListener.CLOSE);
    }

    @Override
    public void exceptionCaught(final ChannelHandlerContext nettyCtx, final Throwable cause) {
        MODULE_LOG.debug("PearlPlus web API connection error", cause);
        nettyCtx.close();
    }
}
