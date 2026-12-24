package com.cityvehicles.physics;

import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.prefs.PlayerPrefsManager;

/**
 * Pure ActionBar HUD formatter supporting land, marine, and airborne flight readouts
 * ({@code ALT}, {@code [MAX ALT]}, {@code [STALL]}, {@code [TAKEOFF]}), plus per-player units and verbosity.
 */
public final class DriverHudFormatter {

    private DriverHudFormatter() {}

    public static String formatDriverHud(
            double speedKmh,
            String gear,
            int fuelPct,
            int hpInt,
            String statusBadge,
            boolean cruiseActive,
            double cruiseSpeedKmh,
            Double speedZoneLimitKmh,
            PlayerPrefsManager.PlayerPrefs prefs
    ) {
        return formatDriverHud(speedKmh, gear, fuelPct, hpInt, statusBadge,
                cruiseActive, cruiseSpeedKmh, speedZoneLimitKmh, prefs, null, 0.0, 0.0, 0.0, true);
    }

    public static String formatDriverHud(
            double speedKmh,
            String gear,
            int fuelPct,
            int hpInt,
            String statusBadge,
            boolean cruiseActive,
            double cruiseSpeedKmh,
            Double speedZoneLimitKmh,
            PlayerPrefsManager.PlayerPrefs prefs,
            VehicleCategory category,
            double altitudeY,
            double maxAltitudeY,
            double liftoffSpeedKmh,
            boolean onSolidGround
    ) {
        var safePrefs = prefs != null ? prefs : PlayerPrefsManager.PlayerPrefs.DEFAULT;
        var unit = safePrefs.speedUnit();
        var mode = safePrefs.hudMode();
        double absSpeedKmh = Math.abs(speedKmh);
        int displaySpeed = (int) Math.round(PlayerPrefsManager.convertToDisplaySpeed(absSpeedKmh, unit));
        String unitLbl = PlayerPrefsManager.unitLabel(unit);
        String fuelColor = fuelPct > 35 ? "<green>" : (fuelPct > 15 ? "<yellow>" : "<red>");
        String fuelClose = "</" + fuelColor.substring(1);

        String extra = statusBadge != null ? statusBadge : "";
        if (cruiseActive) {
            long displayCruise = Math.round(PlayerPrefsManager.convertToDisplaySpeed(cruiseSpeedKmh, unit));
            extra += " <aqua>[CRUISE " + displayCruise + "]</aqua>";
        }
        if (speedZoneLimitKmh != null && absSpeedKmh > speedZoneLimitKmh) {
            long displayLimit = Math.round(PlayerPrefsManager.convertToDisplaySpeed(speedZoneLimitKmh, unit));
            extra += " <red>[CAMERA " + displayLimit + "]</red>";
        }

        if (category == VehicleCategory.PLANE || category == VehicleCategory.HELICOPTER) {
            int altInt = (int) Math.round(altitudeY);
            extra += " <aqua>ALT " + altInt + "m</aqua>";
            if (maxAltitudeY > 0.0 && altitudeY >= maxAltitudeY - 1.5) {
                extra += " <yellow>[MAX ALT]</yellow>";
            }
            if (category == VehicleCategory.PLANE) {
                if (!onSolidGround && absSpeedKmh < liftoffSpeedKmh * 0.55) {
                    extra += " <red>[STALL]</red>";
                } else if (onSolidGround && absSpeedKmh >= liftoffSpeedKmh) {
                    extra += " <green>[TAKEOFF]</green>";
                }
            }
        }

        return switch (mode) {
            case MINIMAL -> String.format(
                    "<aqua>⚡ %d %s</aqua> <dark_gray>|</dark_gray> %s⛽ %d%%%s%s",
                    displaySpeed, unitLbl, fuelColor, fuelPct, fuelClose, extra
            );
            case COMPACT -> String.format(
                    "<aqua>⚡ %d %s</aqua> <dark_gray>|</dark_gray> <gold>[%s]</gold> <dark_gray>|</dark_gray> %s⛽ %d%%%s%s",
                    displaySpeed, unitLbl, gear, fuelColor, fuelPct, fuelClose, extra
            );
            case FULL -> String.format(
                    "<aqua>⚡ %d %s</aqua> <dark_gray>|</dark_gray> <gold>⚙ [%s]</gold> <dark_gray>|</dark_gray> %s⛽ %d%%%s <dark_gray>|</dark_gray> <red>❤ %d</red>%s",
                    displaySpeed, unitLbl, gear, fuelColor, fuelPct, fuelClose, hpInt, extra
            );
        };
    }
}
