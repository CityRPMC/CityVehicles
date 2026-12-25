package com.cityvehicles.prefs;

import com.cityvehicles.storage.DatabaseManager;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Per-player driver preferences (MPH-standardized speed/distance units, ActionBar HUD verbosity,
 * personal car radio/engine mutes, control hints, and low-fuel warnings), backed by SQLite when a
 * {@link DatabaseManager} is supplied (null-safe for unit tests).
 */
public class PlayerPrefsManager {

    public static final double KMH_TO_MPH = 0.621371;

    public enum SpeedUnit {
        MPH;

        public static SpeedUnit fromString(String raw) {
            return MPH;
        }
    }

    public enum HudMode {
        FULL, COMPACT, MINIMAL, OFF;

        public static HudMode fromString(String raw) {
            if (raw == null) return FULL;
            return switch (raw.trim().toUpperCase(Locale.ROOT)) {
                case "COMPACT" -> COMPACT;
                case "MINIMAL" -> MINIMAL;
                case "OFF", "NONE", "DISABLED" -> OFF;
                default -> FULL;
            };
        }
    }

    public record PlayerPrefs(
            SpeedUnit speedUnit,
            HudMode hudMode,
            boolean radioMuted,
            boolean engineMuted,
            boolean showControlHints,
            boolean lowFuelWarnings,
            boolean lowFpsMode
    ) {
        public static final PlayerPrefs DEFAULT = new PlayerPrefs(SpeedUnit.MPH, HudMode.FULL, false, false, true, true, false);

        public PlayerPrefs(SpeedUnit speedUnit, HudMode hudMode, boolean radioMuted) {
            this(speedUnit, hudMode, radioMuted, false, true, true, false);
        }

        public PlayerPrefs(SpeedUnit speedUnit, HudMode hudMode, boolean radioMuted, boolean engineMuted) {
            this(speedUnit, hudMode, radioMuted, engineMuted, true, true, false);
        }

        public PlayerPrefs(SpeedUnit speedUnit, HudMode hudMode, boolean radioMuted, boolean engineMuted,
                           boolean showControlHints, boolean lowFuelWarnings) {
            this(speedUnit, hudMode, radioMuted, engineMuted, showControlHints, lowFuelWarnings, false);
        }

        public PlayerPrefs {
            speedUnit = SpeedUnit.MPH;
            if (hudMode == null) hudMode = HudMode.FULL;
        }
    }

    private final DatabaseManager database;
    private final Logger logger;
    private final Map<UUID, PlayerPrefs> cache = new ConcurrentHashMap<>();

    public PlayerPrefsManager(DatabaseManager database) {
        this(database, Logger.getLogger(PlayerPrefsManager.class.getName()));
    }

    public PlayerPrefsManager(DatabaseManager database, Logger logger) {
        this.database = database;
        this.logger = logger != null ? logger : Logger.getLogger(PlayerPrefsManager.class.getName());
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
                        row.engineMuted(),
                        row.showControlHints(),
                        row.lowFuelWarnings(),
                        row.lowFpsMode()
                ));
            }
        } catch (Exception e) {
            logger.warning("Failed to load player preferences from SQLite: " + e.getMessage());
        }
    }

    public PlayerPrefs get(UUID playerUuid) {
        if (playerUuid == null) return PlayerPrefs.DEFAULT;
        return cache.getOrDefault(playerUuid, PlayerPrefs.DEFAULT);
    }

    public void setSpeedUnit(UUID playerUuid, SpeedUnit unit) {
        if (playerUuid == null) return;
        PlayerPrefs cur = get(playerUuid);
        update(playerUuid, new PlayerPrefs(SpeedUnit.MPH, cur.hudMode(), cur.radioMuted(), cur.engineMuted(),
                cur.showControlHints(), cur.lowFuelWarnings(), cur.lowFpsMode()));
    }

    public SpeedUnit cycleSpeedUnit(UUID playerUuid) {
        setSpeedUnit(playerUuid, SpeedUnit.MPH);
        return SpeedUnit.MPH;
    }

    public void setHudMode(UUID playerUuid, HudMode mode) {
        if (playerUuid == null) return;
        PlayerPrefs cur = get(playerUuid);
        update(playerUuid, new PlayerPrefs(SpeedUnit.MPH, mode != null ? mode : HudMode.FULL, cur.radioMuted(),
                cur.engineMuted(), cur.showControlHints(), cur.lowFuelWarnings(), cur.lowFpsMode()));
    }

    public HudMode cycleHudMode(UUID playerUuid) {
        HudMode next = switch (get(playerUuid).hudMode()) {
            case FULL -> HudMode.COMPACT;
            case COMPACT -> HudMode.MINIMAL;
            case MINIMAL -> HudMode.OFF;
            case OFF -> HudMode.FULL;
        };
        setHudMode(playerUuid, next);
        return next;
    }

    public void setRadioMuted(UUID playerUuid, boolean muted) {
        if (playerUuid == null) return;
        PlayerPrefs cur = get(playerUuid);
        update(playerUuid, new PlayerPrefs(SpeedUnit.MPH, cur.hudMode(), muted, cur.engineMuted(),
                cur.showControlHints(), cur.lowFuelWarnings(), cur.lowFpsMode()));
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
        update(playerUuid, new PlayerPrefs(SpeedUnit.MPH, cur.hudMode(), cur.radioMuted(), muted,
                cur.showControlHints(), cur.lowFuelWarnings(), cur.lowFpsMode()));
    }

    public boolean toggleEngineMuted(UUID playerUuid) {
        boolean next = !isEngineMuted(playerUuid);
        setEngineMuted(playerUuid, next);
        return next;
    }

    public boolean isEngineMuted(UUID playerUuid) {
        return get(playerUuid).engineMuted();
    }

    public void setShowControlHints(UUID playerUuid, boolean show) {
        if (playerUuid == null) return;
        PlayerPrefs cur = get(playerUuid);
        update(playerUuid, new PlayerPrefs(SpeedUnit.MPH, cur.hudMode(), cur.radioMuted(), cur.engineMuted(),
                show, cur.lowFuelWarnings(), cur.lowFpsMode()));
    }

    public boolean toggleShowControlHints(UUID playerUuid) {
        boolean next = !isShowControlHints(playerUuid);
        setShowControlHints(playerUuid, next);
        return next;
    }

    public boolean isShowControlHints(UUID playerUuid) {
        return get(playerUuid).showControlHints();
    }

    public void setLowFuelWarnings(UUID playerUuid, boolean enabled) {
        if (playerUuid == null) return;
        PlayerPrefs cur = get(playerUuid);
        update(playerUuid, new PlayerPrefs(SpeedUnit.MPH, cur.hudMode(), cur.radioMuted(), cur.engineMuted(),
                cur.showControlHints(), enabled, cur.lowFpsMode()));
    }

    public boolean toggleLowFuelWarnings(UUID playerUuid) {
        boolean next = !isLowFuelWarnings(playerUuid);
        setLowFuelWarnings(playerUuid, next);
        return next;
    }

    public boolean isLowFuelWarnings(UUID playerUuid) {
        return get(playerUuid).lowFuelWarnings();
    }

    public void setLowFpsMode(UUID playerUuid, boolean enabled) {
        if (playerUuid == null) return;
        PlayerPrefs cur = get(playerUuid);
        update(playerUuid, new PlayerPrefs(SpeedUnit.MPH, cur.hudMode(), cur.radioMuted(), cur.engineMuted(),
                cur.showControlHints(), cur.lowFuelWarnings(), enabled));
    }

    public boolean toggleLowFpsMode(UUID playerUuid) {
        boolean next = !isLowFpsMode(playerUuid);
        setLowFpsMode(playerUuid, next);
        return next;
    }

    public boolean isLowFpsMode(UUID playerUuid) {
        return get(playerUuid).lowFpsMode();
    }

    private void update(UUID playerUuid, PlayerPrefs prefs) {
        cache.put(playerUuid, prefs);
        if (database != null) {
            database.upsertPlayerPrefsAsync(new DatabaseManager.PlayerPrefsRow(
                    playerUuid, SpeedUnit.MPH.name(), prefs.hudMode().name(), prefs.radioMuted(), prefs.engineMuted(),
                    prefs.showControlHints(), prefs.lowFuelWarnings(), prefs.lowFpsMode()
            ));
        }
    }

    // -------------------------------------------------------------------------
    // Pure unit-conversion & formatting helpers (MPH / miles only)
    // -------------------------------------------------------------------------

    public static double convertToDisplaySpeed(double kmh, SpeedUnit unit) {
        return kmh * KMH_TO_MPH;
    }

    public static double convertUserSpeedToKmh(double value, SpeedUnit unit) {
        return value / KMH_TO_MPH;
    }

    public static String unitLabel(SpeedUnit unit) {
        return "mph";
    }

    public static String distanceUnitLabel(SpeedUnit unit) {
        return "mi";
    }

    public static String formatSpeed(double kmh, SpeedUnit unit) {
        long rounded = Math.round(convertToDisplaySpeed(kmh, SpeedUnit.MPH));
        return rounded + " mph";
    }

    public static String formatDistance(double km, SpeedUnit unit) {
        double safeKm = (Double.isNaN(km) || km < 0.0) ? 0.0 : km;
        double val = safeKm * KMH_TO_MPH;
        return String.format(Locale.US, "%.1f mi", val);
    }
}
