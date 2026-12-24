package com.cityvehicles.integration;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Zero-hard-dependency reflective soft-hook bridge to the real {@code CityRPMC/CityPolice}
 * ({@code com.wesleyneuhaus.cityPolice.CityPolice}) API.
 * Syncs police authorization, handcuffed suspect transport, station detection, wanted/warrant lookups,
 * and traffic citation logging directly into CityPolice's crime/citation ledger.
 */
public class CityPoliceBridge {

    private Plugin plugin;
    private Method getPermissionsManagerMethod;
    private Method hasPolicePermissionMethod;
    private Method isCuffedPlayerMethod;
    private Method getCuffedFromOfficerMethod;
    private Method getOfficerCuffingMethod;
    private Method unCuffPlayerMethod;
    private Method cuffPlayerMethod;
    private Method isInStationMethod;
    private Method getWantedLevelMethod;
    private Method allWarrantsMethod;
    private Method reportCrimeMethod;
    private Method isIdentityObscuredMethod;
    private boolean initialized;

    private boolean ensureHooked() {
        if (initialized && plugin != null && plugin.isEnabled()) {
            return true;
        }
        Plugin candidate = Bukkit.getServer() != null ? Bukkit.getPluginManager().getPlugin("CityPolice") : null;
        if (candidate == null || !candidate.isEnabled()) {
            plugin = null;
            initialized = false;
            return false;
        }
        try {
            Class<?> cls = candidate.getClass();
            getPermissionsManagerMethod = findMethod(cls, "getPermissionsManager");
            isCuffedPlayerMethod = findMethod(cls, "isCuffed", Player.class);
            getCuffedFromOfficerMethod = findMethod(cls, "getCuffedPlayerFromOfficer", Entity.class);
            getOfficerCuffingMethod = findMethod(cls, "getOfficerCuffingPlayer", Player.class);
            unCuffPlayerMethod = findMethod(cls, "unCuffPlayer", Player.class, boolean.class, boolean.class, boolean.class);
            cuffPlayerMethod = findMethod(cls, "cuffPlayer", Entity.class, Player.class);
            isInStationMethod = findMethod(cls, "isPlayerInStation", Player.class);
            getWantedLevelMethod = findMethod(cls, "getWantedLevel", Player.class);
            allWarrantsMethod = findMethod(cls, "allWarrants", UUID.class);
            reportCrimeMethod = findMethod(cls, "reportCrime",
                    UUID.class, UUID.class, String.class, String.class, String.class, Location.class, boolean.class);
            // Optional legacy/future obscured identity check — do NOT log warnings when absent
            isIdentityObscuredMethod = findMethod(cls, "isSuspectIdentityObscured", UUID.class);

            if (getPermissionsManagerMethod != null) {
                Object pm = getPermissionsManagerMethod.invoke(candidate);
                if (pm != null) {
                    hasPolicePermissionMethod = findMethod(pm.getClass(), "hasPolicePermission", UUID.class);
                }
            }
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

    private static Method findMethod(Class<?> cls, String name, Class<?>... params) {
        try {
            return cls.getMethod(name, params);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    public boolean isAvailable() {
        return ensureHooked();
    }

    public boolean isPolice(Player player) {
        if (player == null) return false;
        if (player.hasPermission("citypolice.police")) return true;
        if (!ensureHooked() || getPermissionsManagerMethod == null || hasPolicePermissionMethod == null) return false;
        try {
            Object pm = getPermissionsManagerMethod.invoke(plugin);
            if (pm == null) return false;
            return Boolean.TRUE.equals(hasPolicePermissionMethod.invoke(pm, player.getUniqueId()));
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityPolice", "isPolice", t);
            return false;
        }
    }

    /** CityPolice has no on-duty toggle; kept for source compatibility and always returns {@code true}. */
    public boolean isOnDuty(UUID playerId) {
        return true;
    }

    public boolean isAuthorizedOfficer(Player player, boolean requireOnDuty) {
        return isPolice(player);
    }

    public boolean isCuffed(Player player) {
        if (player == null || !ensureHooked() || isCuffedPlayerMethod == null) return false;
        try {
            return Boolean.TRUE.equals(isCuffedPlayerMethod.invoke(plugin, player));
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityPolice", "isCuffed", t);
            return false;
        }
    }

    public boolean isCuffed(UUID playerId) {
        if (playerId == null || Bukkit.getServer() == null) return false;
        return isCuffed(Bukkit.getPlayer(playerId));
    }

    public Optional<Player> getEscortedSuspect(Player officer) {
        if (officer == null || !ensureHooked() || getCuffedFromOfficerMethod == null) return Optional.empty();
        try {
            Object res = getCuffedFromOfficerMethod.invoke(plugin, officer);
            return res instanceof Player p && p.isOnline() ? Optional.of(p) : Optional.empty();
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityPolice", "getEscortedSuspect", t);
            return Optional.empty();
        }
    }

    public Optional<Player> getOfficerCuffing(Player suspect) {
        if (suspect == null || !ensureHooked() || getOfficerCuffingMethod == null) return Optional.empty();
        try {
            Object res = getOfficerCuffingMethod.invoke(plugin, suspect);
            return res instanceof Player p && p.isOnline() ? Optional.of(p) : Optional.empty();
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityPolice", "getOfficerCuffing", t);
            return Optional.empty();
        }
    }

    /** Silently detaches a cuffed suspect's cuff anchor so they can sit inside a vehicle seat (preserves struggle state). */
    public boolean detachCuffedForVehicle(Player suspect) {
        if (suspect == null || !ensureHooked() || unCuffPlayerMethod == null) return false;
        try {
            return Boolean.TRUE.equals(unCuffPlayerMethod.invoke(plugin, suspect, false, true, false));
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityPolice", "detachCuffedForVehicle", t);
            return false;
        }
    }

    /** Re-attaches a suspect to the escorting officer via CityPolice handcuffs. */
    public boolean recuffSuspect(Player officer, Player suspect) {
        if (officer == null || suspect == null || !ensureHooked() || cuffPlayerMethod == null) return false;
        try {
            return Boolean.TRUE.equals(cuffPlayerMethod.invoke(plugin, officer, suspect));
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityPolice", "recuffSuspect", t);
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

    public int getWantedLevel(Player player) {
        if (player == null || !ensureHooked() || getWantedLevelMethod == null) return 0;
        try {
            Object res = getWantedLevelMethod.invoke(plugin, player);
            return res instanceof Number n ? Math.max(0, n.intValue()) : 0;
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityPolice", "getWantedLevel", t);
            return 0;
        }
    }

    public int getActiveWarrantCount(UUID playerId) {
        if (playerId == null || !ensureHooked() || allWarrantsMethod == null) return 0;
        try {
            Object res = allWarrantsMethod.invoke(plugin, playerId);
            return res instanceof List<?> list ? list.size() : 0;
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityPolice", "allWarrants", t);
            return 0;
        }
    }

    /** Logs a manual traffic citation directly into CityPolice's crime/citation ledger. */
    public boolean reportTrafficCitation(
            UUID officerUuid,
            UUID criminalUuid,
            String plate,
            double amount,
            String reason,
            Location loc,
            String status
    ) {
        if (officerUuid == null || criminalUuid == null || !ensureHooked() || reportCrimeMethod == null) return false;
        try {
            String safePlate = (plate == null || plate.isBlank()) ? "UNKNOWN" : plate;
            String safeReason = (reason == null || reason.isBlank()) ? "Traffic violation" : reason;
            String safeStatus = (status == null || status.isBlank()) ? "citation" : status;
            String msg = String.format("Plate %s ($%.2f): %s", safePlate, Math.max(0.0, amount), safeReason);
            Object res = reportCrimeMethod.invoke(plugin, officerUuid, criminalUuid, "Traffic Citation", msg, safeStatus, loc, false);
            return Boolean.TRUE.equals(res);
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityPolice", "reportTrafficCitation", t);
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
