package com.cityvehicles.integration;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * Reflection-safe Floodgate/Geyser bridge for detecting Bedrock Edition players
 * with zero hard dependency on Floodgate at compile or runtime.
 */
public final class FloodgateBridge {

    private static final boolean AVAILABLE;
    private static final Method GET_INSTANCE;
    private static final Method IS_FLOODGATE_PLAYER;

    static {
        boolean avail = false;
        Method getInst = null;
        Method isFg = null;
        try {
            Class<?> apiClass = Class.forName("org.geysermc.floodgate.api.FloodgateApi");
            getInst = apiClass.getMethod("getInstance");
            isFg = apiClass.getMethod("isFloodgatePlayer", UUID.class);
            avail = true;
        } catch (Throwable ignored) {
        }
        AVAILABLE = avail;
        GET_INSTANCE = getInst;
        IS_FLOODGATE_PLAYER = isFg;
    }

    private FloodgateBridge() {}

    public static boolean isAvailable() {
        return AVAILABLE;
    }

    public static boolean isBedrockPlayer(UUID uuid) {
        if (!AVAILABLE || uuid == null || GET_INSTANCE == null || IS_FLOODGATE_PLAYER == null) {
            return false;
        }
        try {
            Object api = GET_INSTANCE.invoke(null);
            if (api == null) return false;
            Object result = IS_FLOODGATE_PLAYER.invoke(api, uuid);
            return Boolean.TRUE.equals(result);
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("Floodgate", "isBedrockPlayer", t);
            return false;
        }
    }
}
