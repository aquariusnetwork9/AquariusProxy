package com.aquarius.event.system;

/**
 * Posted when AquariusProxy has completed launching
 */
public record ProxyLaunchedEvent() {
    public static final ProxyLaunchedEvent INSTANCE = new ProxyLaunchedEvent();
}
