package com.tomato.common;

public final class RedisKeys {

    public static final String RIDERS_GEO = "riders:geo";
    public static final String RIDERS_HEARTBEAT = "riders:heartbeat";
    public static final String DISPATCH_QUEUE = "dispatch:queue";
    public static final String DISPATCH_RETRY = "dispatch:retry";
    public static final String DISPATCH_TIMEOUTS = "dispatch:timeouts";
    public static final String TRACK_CHANNEL_PREFIX = "order:track:";
    public static final String TRACK_CHANNEL_PATTERN = "order:track:*";

    private RedisKeys() {
    }

    public static String riderActiveOrders(String riderId) {
        return "rider:active_orders:" + riderId;
    }

    public static String orderTrackChannel(String orderId) {
        return TRACK_CHANNEL_PREFIX + orderId;
    }
}
