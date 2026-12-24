package com.cityvehicles.integration;

import org.bukkit.Bukkit;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Logs the first reflective failure per bridge/operation at WARNING level so broken hooks
 * (e.g. after an external plugin API update) are immediately visible instead of silently failing.
 */
public final class BridgeLogger {

    private static final Set<String> LOGGED_KEYS = ConcurrentHashMap.newKeySet();

    private BridgeLogger() {}

    public static void logFailureOnce(String bridgeName, String operation, Throwable t) {
        String key = bridgeName + ":" + operation;
        if (!LOGGED_KEYS.add(key)) {
            return;
        }
        Logger logger = (Bukkit.getServer() != null && Bukkit.getLogger() != null)
                ? Bukkit.getLogger()
                : Logger.getLogger("CityVehicles");
        logger.warning("[CityVehicles][" + bridgeName + "] Reflection failure during '" + operation + "': "
                + (t != null ? t.getClass().getSimpleName() + ": " + t.getMessage() : "unknown error"));
    }

    static void resetForOperation(String bridgeName, String operation) {
        LOGGED_KEYS.remove(bridgeName + ":" + operation);
    }
}
