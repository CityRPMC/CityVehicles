package com.cityvehicles.integration;

import org.bukkit.Bukkit;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Logs the first reflective failure per bridge/operation at WARNING level so broken hooks
 * (e.g. after an external plugin API update) are immediately visible instead of silently failing,
 * and tracks the latest failure message per bridge.
 */
public final class BridgeLogger {

    private static final Set<String> LOGGED_KEYS = ConcurrentHashMap.newKeySet();
    private static final Map<String, String> LAST_FAILURES = new ConcurrentHashMap<>();

    private BridgeLogger() {}

    public static void logFailureOnce(String bridgeName, String operation, Throwable t) {
        String reason = (t != null ? t.getClass().getSimpleName() + ": " + t.getMessage() : "unknown error");
        LAST_FAILURES.put(bridgeName, operation + " -> " + reason);
        String key = bridgeName + ":" + operation;
        if (!LOGGED_KEYS.add(key)) {
            return;
        }
        Logger logger = (Bukkit.getServer() != null && Bukkit.getLogger() != null)
                ? Bukkit.getLogger()
                : Logger.getLogger("CityVehicles");
        logger.warning("[CityVehicles][" + bridgeName + "] Reflection failure during '" + operation + "': " + reason);
    }

    public static String getLastFailure(String bridgeName) {
        return bridgeName != null ? LAST_FAILURES.get(bridgeName) : null;
    }

    public static Map<String, String> getLastFailures() {
        return Map.copyOf(LAST_FAILURES);
    }

    static void resetForOperation(String bridgeName, String operation) {
        LOGGED_KEYS.remove(bridgeName + ":" + operation);
        if (bridgeName != null) {
            LAST_FAILURES.remove(bridgeName);
        }
    }

    public static void clearAll() {
        LOGGED_KEYS.clear();
        LAST_FAILURES.clear();
    }
}
