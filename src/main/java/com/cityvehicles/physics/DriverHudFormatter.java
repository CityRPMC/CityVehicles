package com.cityvehicles.physics;

import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.prefs.PlayerPrefsManager;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure ActionBar HUD formatter supporting MPH-standardized readouts, visual fuel/battery bar in FULL mode,
 * prioritized max-2 status badges, aircraft telemetry ({@code ALT}, {@code [MAX ALT]}, {@code [STALL]},
 * {@code [TAKEOFF]}), and {@code OFF} mode.
 */
public final class DriverHudFormatter {

    public static final int MAX_STATUS_BADGES = 2;

    private static final Pattern BADGE_TOKEN_PATTERN = Pattern.compile("(?:<[a-z_]+>)?\\[[^\\]]+\\](?:</[a-z_]+>)?");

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
        return formatDriverHud(speedKmh, gear, fuelPct, hpInt, statusBadge,
                cruiseActive, cruiseSpeedKmh, speedZoneLimitKmh, prefs, category,
                altitudeY, maxAltitudeY, liftoffSpeedKmh, onSolidGround, false, false);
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
            boolean onSolidGround,
            boolean humanPowered,
            boolean electric
    ) {
        var safePrefs = prefs != null ? prefs : PlayerPrefsManager.PlayerPrefs.DEFAULT;
        var mode = safePrefs.hudMode();
        if (mode == PlayerPrefsManager.HudMode.OFF) {
            return "";
        }

        double absSpeedKmh = Math.abs(speedKmh);
        int displaySpeed = (int) Math.round(PlayerPrefsManager.convertToDisplaySpeed(absSpeedKmh, PlayerPrefsManager.SpeedUnit.MPH));
        String unitLbl = "mph";
        String energySegment = formatEnergySegment(fuelPct, electric, humanPowered, mode == PlayerPrefsManager.HudMode.FULL);

        boolean isAircraft = category == VehicleCategory.PLANE || category == VehicleCategory.HELICOPTER;
        String altReadout = isAircraft ? " <aqua>ALT " + Math.round(altitudeY) + "m</aqua>" : "";

        String cameraBadge = null;
        if (speedZoneLimitKmh != null && absSpeedKmh > speedZoneLimitKmh) {
            long displayLimit = Math.round(PlayerPrefsManager.convertToDisplaySpeed(speedZoneLimitKmh, PlayerPrefsManager.SpeedUnit.MPH));
            cameraBadge = "<red>[CAMERA " + displayLimit + "]</red>";
        }

        String stallBadge = null;
        String takeoffBadge = null;
        if (category == VehicleCategory.PLANE) {
            if (!onSolidGround && absSpeedKmh < liftoffSpeedKmh * 0.55) {
                stallBadge = "<red>[STALL]</red>";
            } else if (onSolidGround && absSpeedKmh >= liftoffSpeedKmh) {
                takeoffBadge = "<green>[TAKEOFF]</green>";
            }
        }
        String maxAltBadge = (isAircraft && maxAltitudeY > 0.0 && altitudeY >= maxAltitudeY - 1.5)
                ? "<yellow>[MAX ALT]</yellow>" : null;

        String cruiseBadge = null;
        if (cruiseActive) {
            long displayCruise = Math.round(PlayerPrefsManager.convertToDisplaySpeed(cruiseSpeedKmh, PlayerPrefsManager.SpeedUnit.MPH));
            cruiseBadge = "<aqua>[CRUISE " + displayCruise + "]</aqua>";
        }

        List<String> parsedStatusBadges = extractBadges(statusBadge);
        String extra;
        if (mode == PlayerPrefsManager.HudMode.FULL) {
            StringBuilder sb = new StringBuilder();
            String cappedStatus = capStatusBadges(parsedStatusBadges, MAX_STATUS_BADGES);
            if (!cappedStatus.isEmpty()) sb.append(' ').append(cappedStatus);
            if (cruiseBadge != null) sb.append(' ').append(cruiseBadge);
            if (cameraBadge != null) sb.append(' ').append(cameraBadge);
            sb.append(altReadout);
            if (maxAltBadge != null) sb.append(' ').append(maxAltBadge);
            if (stallBadge != null) sb.append(' ').append(stallBadge);
            if (takeoffBadge != null) sb.append(' ').append(takeoffBadge);
            extra = sb.toString();
        } else {
            // COMPACT / MINIMAL: cap all alert/overlay badges strictly to MAX_STATUS_BADGES (2) in priority order
            List<String> prioritized = new ArrayList<>();
            if (cameraBadge != null) prioritized.add(cameraBadge);
            if (stallBadge != null) prioritized.add(stallBadge);
            if (maxAltBadge != null) prioritized.add(maxAltBadge);
            prioritized.addAll(parsedStatusBadges);
            if (cruiseBadge != null) prioritized.add(cruiseBadge);
            if (takeoffBadge != null) prioritized.add(takeoffBadge);
            String capped = capStatusBadges(prioritized, MAX_STATUS_BADGES);
            extra = altReadout + (capped.isEmpty() ? "" : " " + capped);
        }

        return switch (mode) {
            case OFF -> "";
            case MINIMAL -> String.format(
                    "<aqua>⚡ %d %s</aqua> <dark_gray>|</dark_gray> %s%s",
                    displaySpeed, unitLbl, energySegment, extra
            );
            case COMPACT -> humanPowered
                    ? String.format("<aqua>⚡ %d %s</aqua> <dark_gray>|</dark_gray> %s%s",
                    displaySpeed, unitLbl, energySegment, extra)
                    : String.format("<aqua>⚡ %d %s</aqua> <dark_gray>|</dark_gray> <gold>[%s]</gold> <dark_gray>|</dark_gray> %s%s",
                    displaySpeed, unitLbl, gear, energySegment, extra);
            case FULL -> humanPowered
                    ? String.format("<aqua>⚡ %d %s</aqua> <dark_gray>|</dark_gray> %s <dark_gray>|</dark_gray> <red>❤ %d</red>%s",
                    displaySpeed, unitLbl, energySegment, hpInt, extra)
                    : String.format("<aqua>⚡ %d %s</aqua> <dark_gray>|</dark_gray> <gold>⚙ [%s]</gold> <dark_gray>|</dark_gray> %s <dark_gray>|</dark_gray> <red>❤ %d</red>%s",
                    displaySpeed, unitLbl, gear, energySegment, hpInt, extra);
        };
    }

    /** Formats fuel/battery/pedal segment with optional 5-block visual gauge bar (used in FULL mode). */
    public static String formatEnergySegment(int fuelPct, boolean electric, boolean humanPowered, boolean visualBar) {
        if (humanPowered) {
            return "<green>🚲 PEDAL</green>";
        }
        int pct = Math.max(0, Math.min(100, fuelPct));
        String fuelColor = pct > 35 ? "<green>" : (pct > 15 ? "<yellow>" : "<red>");
        String fuelClose = "</" + fuelColor.substring(1);
        String icon = electric ? "🔋" : "⛽";
        if (!visualBar) {
            return String.format("%s%s %d%%%s", fuelColor, icon, pct, fuelClose);
        }
        int filled = (int) Math.round(pct / 20.0);
        StringBuilder bar = new StringBuilder();
        bar.append("▮".repeat(Math.max(0, Math.min(5, filled))));
        int empty = 5 - Math.max(0, Math.min(5, filled));
        if (empty > 0) {
            bar.append("<dark_gray>").append("▯".repeat(empty)).append("</dark_gray>");
        }
        return String.format("%s%s %s %d%%%s", fuelColor, icon, bar, pct, fuelClose);
    }

    /** Keeps at most {@code maxBadges} non-blank badges in order, joined by spaces. */
    public static String capStatusBadges(List<String> orderedBadges, int maxBadges) {
        if (orderedBadges == null || orderedBadges.isEmpty() || maxBadges <= 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (String b : orderedBadges) {
            if (b == null) continue;
            String trimmed = b.trim();
            if (trimmed.isEmpty()) continue;
            if (count > 0) sb.append(' ');
            sb.append(trimmed);
            count++;
            if (count >= maxBadges) break;
        }
        return sb.toString();
    }

    /** Extracts individual bracketed badges from a raw MiniMessage string and caps them to {@code maxBadges}. */
    public static String capStatusBadges(String rawBadges, int maxBadges) {
        return capStatusBadges(extractBadges(rawBadges), maxBadges);
    }

    private static List<String> extractBadges(String rawBadges) {
        List<String> out = new ArrayList<>();
        if (rawBadges == null || rawBadges.isBlank()) {
            return out;
        }
        Matcher m = BADGE_TOKEN_PATTERN.matcher(rawBadges);
        while (m.find()) {
            out.add(m.group());
        }
        if (out.isEmpty()) {
            out.add(rawBadges.trim());
        }
        return out;
    }
}
