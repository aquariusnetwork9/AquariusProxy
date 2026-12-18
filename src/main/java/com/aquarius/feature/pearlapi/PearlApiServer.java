package com.aquarius.feature.pearlapi;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;

import static com.aquarius.Globals.CONFIG;
import static com.aquarius.Globals.MODULE_LOG;

/**
 * HTTP API used by the PearlPlus client mod: pearl status, pearl loads and self-service tokens.
 * Ported from PearlPlusWebAPI; reads AquariusProxy's built-in PearlPlus config directly.
 */
public class PearlApiServer {
    private EventLoopGroup bossGroup;
    private EventLoopGroup workerGroup;
    private Channel channel;

    public synchronized void start() {
        if (channel != null) stop();
        final var cfg = CONFIG.client.extra.pearlPlus.webApi;
        bossGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        workerGroup = new MultiThreadIoEventLoopGroup(2, NioIoHandler.newFactory());
        try {
            channel = new ServerBootstrap()
                .group(bossGroup, workerGroup)
                .channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(final SocketChannel ch) {
                        ch.pipeline().addLast(new HttpServerCodec());
                        ch.pipeline().addLast(new HttpObjectAggregator(64 * 1024));
                        ch.pipeline().addLast(new PearlApiHandler());
                    }
                })
                .bind(cfg.bindHost, cfg.port).sync().channel();
            MODULE_LOG.info("PearlPlus web API listening on {}:{}", cfg.bindHost, cfg.port);
            MODULE_LOG.info("PearlPlus web API master token {}; {} per-user token(s) configured",
                cfg.masterTokenEnabled ? "enabled" : "disabled", cfg.users.size());
        } catch (final Exception e) {
            MODULE_LOG.error("Failed to start PearlPlus web API on {}:{}", cfg.bindHost, cfg.port, e);
            stop();
        }
    }

    public synchronized void stop() {
        final boolean wasRunning = channel != null;
        try {
            if (channel != null) {
                channel.close();
                channel = null;
            }
        } finally {
            if (bossGroup != null) {
                bossGroup.shutdownGracefully();
                bossGroup = null;
            }
            if (workerGroup != null) {
                workerGroup.shutdownGracefully();
                workerGroup = null;
            }
        }
        if (wasRunning) MODULE_LOG.info("PearlPlus web API stopped");
    }

    public synchronized boolean isRunning() {
        return channel != null && channel.isActive();
    }
}
