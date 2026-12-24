package com.cityvehicles.prefs;

import com.cityvehicles.storage.DatabaseManager;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-player driver preferences (speed/distance units, ActionBar HUD verbosity, and personal car radio mute),
 * backed by SQLite when a {@link DatabaseManager} is supplied (null-safe for unit tests).
 */
public class PlayerPrefsManager {

    public static final double KMH_TO_MPH = 0.621371;

    public enum SpeedUnit {
        KMH, MPH;

        public static SpeedUnit fromString(String raw) {
            if (raw == null) return KMH;
            return "MPH".equalsIgnoreCase(raw.trim()) ? MPH : KMH;
        }
    }

    public enum HudMode {
        FULL, COMPACT, MINIMAL;

        public static HudMode fromString(String raw) {
            if (raw == null) return FULL;
            return switch (raw.trim().toUpperCase(Locale.ROOT)) {
                case "COMPACT" -> COMPACT;
                case "MINIMAL" -> MINIMAL;
                default -> FULL;
            };
        }
    }

    public record PlayerPrefs(SpeedUnit speedUnit, HudMode hudMode, boolean radioMuted, boolean engineMuted) {
        public static final PlayerPrefs DEFAULT = new PlayerPrefs(SpeedUnit.KMH, HudMode.FULL, false, false);

        public PlayerPrefs(SpeedUnit speedUnit, HudMode hudMode, boolean radioMuted) {
            this(speedUnit, hudMode, radioMuted, false);
        }

        public PlayerPrefs {
            if (speedUnit == null) speedUnit = SpeedUnit.KMH;
            if (hudMode == null) hudMode = HudMode.FULL;
        }
    }

    private final DatabaseManager database;
    private final Map<UUID, PlayerPrefs> cache = new ConcurrentHashMap<>();

    public PlayerPrefsManager(DatabaseManager database) {
        this.database = database;
    }

    public void load() {
        cache.clear();
        if (database == null) return;
        try {
            for (DatabaseManager.PlayerPrefsRow row : database.loadAllPlayerPrefs()) {
                if (row.playerUuid() == null) continue;
                cache.put(row.playerUuid(), new PlayerPrefs(
                        SpeedUnit.fromString(row.speedUnit()),
                        HudMode.fromString(row.hudMode()),
                        row.radioMuted(),
                        row.engineMuted()
                ));
            }
        } catch (Exception ignored) {
        }
    }

    public PlayerPrefs get(UUID playerUuid) {
        if (playerUuid == null) return PlayerPrefs.DEFAULT;
        return cache.getOrDefault(playerUuid, PlayerPrefs.DEFAULT);
    }

    public void setSpeedUnit(UUID playerUuid, SpeedUnit unit) {
        if (playerUuid == null) return;
        PlayerPrefs cur = get(playerUuid);
        update(playerUuid, new PlayerPrefs(unit != null ? unit : SpeedUnit.KMH, cur.hudMode(), cur.radioMuted(), cur.engineMuted()));
    }

    public SpeedUnit cycleSpeedUnit(UUID playerUuid) {
        SpeedUnit next = get(playerUuid).speedUnit() == SpeedUnit.KMH ? SpeedUnit.MPH : SpeedUnit.KMH;
        setSpeedUnit(playerUuid, next);
        return next;
    }

    public void setHudMode(UUID playerUuid, HudMode mode) {
        if (playerUuid == null) return;
        PlayerPrefs cur = get(playerUuid);
        update(playerUuid, new PlayerPrefs(cur.speedUnit(), mode != null ? mode : HudMode.FULL, cur.radioMuted(), cur.engineMuted()));
    }

    public HudMode cycleHudMode(UUID playerUuid) {
        HudMode next = switch (get(playerUuid).hudMode()) {
            case FULL -> HudMode.COMPACT;
            case COMPACT -> HudMode.MINIMAL;
            case MINIMAL -> HudMode.FULL;
        };
        setHudMode(playerUuid, next);
        return next;
    }

    public void setRadioMuted(UUID playerUuid, boolean muted) {
        if (playerUuid == null) return;
        PlayerPrefs cur = get(playerUuid);
        update(playerUuid, new PlayerPrefs(cur.speedUnit(), cur.hudMode(), muted, cur.engineMuted()));
    }

    public boolean toggleRadioMuted(UUID playerUuid) {
        boolean next = !isRadioMuted(playerUuid);
        setRadioMuted(playerUuid, next);
        return next;
    }

    public boolean isRadioMuted(UUID playerUuid) {
        return get(playerUuid).radioMuted();
    }

    public void setEngineMuted(UUID playerUuid, boolean muted) {
        if (playerUuid == null) return;
        PlayerPrefs cur = get(playerUuid);
        update(playerUuid, new PlayerPrefs(cur.speedUnit(), cur.hudMode(), cur.radioMuted(), muted));
    }

    public boolean toggleEngineMuted(UUID playerUuid) {
        boolean next = !isEngineMuted(playerUuid);
        setEngineMuted(playerUuid, next);
        return next;
    }

    public boolean isEngineMuted(UUID playerUuid) {
        return get(playerUuid).engineMuted();
    }

    private void update(UUID playerUuid, PlayerPrefs prefs) {
        cache.put(playerUuid, prefs);
        if (database != null) {
            database.upsertPlayerPrefsAsync(new DatabaseManager.PlayerPrefsRow(
                    playerUuid, prefs.speedUnit().name(), prefs.hudMode().name(), prefs.radioMuted(), prefs.engineMuted()
            ));
        }
    }

    // -------------------------------------------------------------------------
    // Pure unit-conversion & formatting helpers
    // -------------------------------------------------------------------------

    public static double convertToDisplaySpeed(double kmh, SpeedUnit unit) {
        return (unit == SpeedUnit.MPH) ? kmh * KMH_TO_MPH : kmh;
    }

    public static double convertUserSpeedToKmh(double value, SpeedUnit unit) {
        return (unit == SpeedUnit.MPH) ? value / KMH_TO_MPH : value;
    }

    public static String unitLabel(SpeedUnit unit) {
        return unit == SpeedUnit.MPH ? "mph" : "km/h";
    }

    public static String distanceUnitLabel(SpeedUnit unit) {
        return unit == SpeedUnit.MPH ? "mi" : "km";
    }

    public static String formatSpeed(double kmh, SpeedUnit unit) {
        long rounded = Math.round(convertToDisplaySpeed(kmh, unit));
        return rounded + " " + unitLabel(unit);
    }

    public static String formatDistance(double km, SpeedUnit unit) {
        double safeKm = (Double.isNaN(km) || km < 0.0) ? 0.0 : km;
        double val = unit == SpeedUnit.MPH ? safeKm * KMH_TO_MPH : safeKm;
        return String.format(Locale.US, "%.1f %s", val, distanceUnitLabel(unit));
    }
}
