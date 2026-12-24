package com.cityvehicles.integration;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * Zero-hard-dependency reflective soft-hook bridge to {@code CityPolice}.
 * Syncs on-duty officer status, handcuffed suspect restrictions, police station zones,
 * and masked-identity speed camera awareness.
 */
public class CityPoliceBridge {

    private Plugin plugin;
    private Method isPoliceMethod;
    private Method isOnDutyMethod;
    private Method isCuffedMethod;
    private Method isInStationMethod;
    private Method isIdentityObscuredMethod;
    private boolean initialized;

    private boolean ensureHooked() {
        if (initialized && plugin != null && plugin.isEnabled()) {
            return true;
        }
        Plugin candidate = Bukkit.getPluginManager().getPlugin("CityPolice");
        if (candidate == null || !candidate.isEnabled()) {
            plugin = null;
            initialized = false;
            return false;
        }
        try {
            Class<?> cls = candidate.getClass();
            isPoliceMethod = cls.getMethod("isPolice", Player.class);
            isOnDutyMethod = cls.getMethod("isPlayerOnDuty", UUID.class);
            isCuffedMethod = cls.getMethod("isPlayerCuffed", UUID.class);
            isInStationMethod = cls.getMethod("isInPoliceStation", Player.class);
            isIdentityObscuredMethod = cls.getMethod("isSuspectIdentityObscured", UUID.class);
            plugin = candidate;
            initialized = true;
            return true;
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityPolice", "ensureHooked", t);
            plugin = null;
            initialized = false;
            return false;
        }
    }

    public boolean isAvailable() {
        return ensureHooked();
    }

    public boolean isPolice(Player player) {
        if (player == null || !ensureHooked() || isPoliceMethod == null) return false;
        try {
            return Boolean.TRUE.equals(isPoliceMethod.invoke(plugin, player));
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityPolice", "isPolice", t);
            return false;
        }
    }

    public boolean isOnDuty(UUID playerId) {
        if (playerId == null || !ensureHooked() || isOnDutyMethod == null) return false;
        try {
            return Boolean.TRUE.equals(isOnDutyMethod.invoke(plugin, playerId));
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityPolice", "isOnDuty", t);
            return false;
        }
    }

    public boolean isAuthorizedOfficer(Player player, boolean requireOnDuty) {
        if (!isPolice(player)) return false;
        return !requireOnDuty || isOnDuty(player.getUniqueId());
    }

    public boolean isCuffed(UUID playerId) {
        if (playerId == null || !ensureHooked() || isCuffedMethod == null) return false;
        try {
            return Boolean.TRUE.equals(isCuffedMethod.invoke(plugin, playerId));
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityPolice", "isCuffed", t);
            return false;
        }
    }

    public boolean isInPoliceStation(Player player) {
        if (player == null || !ensureHooked() || isInStationMethod == null) return false;
        try {
            return Boolean.TRUE.equals(isInStationMethod.invoke(plugin, player));
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityPolice", "isInPoliceStation", t);
            return false;
        }
    }

    public boolean isIdentityObscured(UUID playerId) {
        if (playerId == null || !ensureHooked() || isIdentityObscuredMethod == null) return false;
        try {
            return Boolean.TRUE.equals(isIdentityObscuredMethod.invoke(plugin, playerId));
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityPolice", "isIdentityObscured", t);
            return false;
        }
    }
}
