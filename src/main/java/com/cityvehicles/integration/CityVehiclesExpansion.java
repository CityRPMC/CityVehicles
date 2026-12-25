package com.cityvehicles.integration;

import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.LicensePlateStyle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.UnderglowPreset;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VipFxWrap;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.prefs.PlayerPrefsManager;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Optional PlaceholderAPI expansion ({@code %cityvehicles_*%}) loaded only when PlaceholderAPI is installed.
 * All speed and distance placeholders are standardized to MPH / miles.
 */
public final class CityVehiclesExpansion extends PlaceholderExpansion {

    private final VehicleManager vehicleManager;
    private final String pluginVersion;
    private com.cityvehicles.enforcement.TicketManager ticketManager;
    private com.cityvehicles.transfer.TransferManager transferManager;
    private PlayerPrefsManager prefsManager;
    private int defaultGarageLimit = 10;

    public void setManagers(com.cityvehicles.enforcement.TicketManager ticketManager, com.cityvehicles.transfer.TransferManager transferManager) {
        this.ticketManager = ticketManager;
        this.transferManager = transferManager;
    }

    public void setPrefsManager(PlayerPrefsManager prefsManager) {
        this.prefsManager = prefsManager;
    }

    public void setDefaultGarageLimit(int defaultGarageLimit) {
        this.defaultGarageLimit = Math.max(1, defaultGarageLimit);
    }

    public CityVehiclesExpansion(VehicleManager vehicleManager, String pluginVersion) {
        this.vehicleManager = vehicleManager;
        this.pluginVersion = pluginVersion;
    }

    @Override
    public @NotNull String getIdentifier() {
        return "cityvehicles";
    }

    @Override
    public @NotNull String getAuthor() {
        return "CityVehicles";
    }

    @Override
    public @NotNull String getVersion() {
        return pluginVersion;
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public @Nullable String onRequest(OfflinePlayer offlinePlayer, @NotNull String params) {
        if (offlinePlayer == null) return "";
        String key = params.toLowerCase(Locale.ROOT);
        if ("tickets_count".equals(key)) {
            return ticketManager != null ? String.valueOf(ticketManager.outstandingCount(offlinePlayer.getUniqueId())) : "0";
        }
        if ("tickets_owed".equals(key)) {
            return ticketManager != null ? String.format(Locale.US, "%.2f", ticketManager.outstandingTotal(offlinePlayer.getUniqueId())) : "0.00";
        }
        if ("agreements_count".equals(key) || "transfers_count".equals(key) || "rentals_count".equals(key)) {
            return transferManager != null ? String.valueOf(transferManager.getActiveForPlayer(offlinePlayer.getUniqueId()).size()) : "0";
        }
        if ("owned_count".equals(key)) {
            return String.valueOf(vehicleManager.countOwnedVehicles(offlinePlayer.getUniqueId()));
        }
        if ("active_count".equals(key)) {
            return String.valueOf(vehicleManager.countActiveOwnedVehicles(offlinePlayer.getUniqueId()));
        }
        if ("impounded_count".equals(key)) {
            return String.valueOf(vehicleManager.countImpoundedVehicles(offlinePlayer.getUniqueId()));
        }
        if ("garage_limit".equals(key)) {
            if (offlinePlayer instanceof Player online && online.isOnline()) {
                int lim = CityPermissions.resolveGarageVehicleLimit(online, defaultGarageLimit);
                return lim == Integer.MAX_VALUE ? "Unlimited" : String.valueOf(lim);
            }
            return String.valueOf(defaultGarageLimit);
        }
        PlayerPrefsManager.PlayerPrefs prefs = prefsManager != null
                ? prefsManager.get(offlinePlayer.getUniqueId())
                : PlayerPrefsManager.PlayerPrefs.DEFAULT;
        if ("speed_unit".equals(key)) {
            return "mph";
        }
        if ("hud_mode".equals(key)) {
            return prefs.hudMode().name();
        }
        if (!(offlinePlayer instanceof Player player) || !player.isOnline()) {
            return "";
        }
        ActiveVehicle active = vehicleManager.getVehicleForPassenger(player).orElse(null);
        if ("riding".equals(key)) {
            return active != null ? "true" : "false";
        }
        return resolveVehiclePlaceholder(active, key, prefs);
    }

    /** Convenience overload using default MPH preferences. */
    public static @Nullable String resolveVehiclePlaceholder(@Nullable ActiveVehicle active, @NotNull String rawKey) {
        return resolveVehiclePlaceholder(active, rawKey, PlayerPrefsManager.PlayerPrefs.DEFAULT);
    }

    /** Pure testable placeholder resolver for the vehicle a player is currently riding (or {@code null}). */
    public static @Nullable String resolveVehiclePlaceholder(
            @Nullable ActiveVehicle active,
            @NotNull String rawKey,
            @Nullable PlayerPrefsManager.PlayerPrefs prefs
    ) {
        String key = rawKey.toLowerCase(Locale.ROOT);
        PlayerPrefsManager.PlayerPrefs safePrefs = prefs != null ? prefs : PlayerPrefsManager.PlayerPrefs.DEFAULT;
        if ("speed_unit".equals(key)) {
            return "mph";
        }
        if ("hud_mode".equals(key)) {
            return safePrefs.hudMode().name();
        }
        if (active == null) {
            return switch (key) {
                case "speed", "speed_mph", "speed_preferred", "fuel_pct", "fuel_max", "health", "health_max", "health_pct",
                     "engine_health", "body_health", "tire_health", "battery_health", "cruise_speed", "cruise_speed_mph" -> "0";
                case "odometer", "odometer_mi" -> "0.0";
                case "vipfx" -> "None";
                case "underglow" -> "Off";
                case "locked", "clamped" -> "false";
                case "gear", "name", "plate", "plate_style", "fuel", "template", "template_id" -> "-";
                default -> "";
            };
        }
        OwnedVehicle ov = active.getOwnedVehicle();
        VehicleTemplate tpl = active.getTemplate();
        double maxFuel = Math.max(1.0, ov.getEffectiveFuelTankLiters(tpl));
        double maxHealth = Math.max(1.0, tpl.stats().maxHealth());
        String mphSpeed = String.valueOf(Math.round(
                PlayerPrefsManager.convertToDisplaySpeed(Math.abs(active.getCurrentSpeedKmh()), PlayerPrefsManager.SpeedUnit.MPH)));
        String mphCruise = active.isCruiseActive()
                ? String.valueOf(Math.round(PlayerPrefsManager.convertToDisplaySpeed(active.getCruiseSpeedKmh(), PlayerPrefsManager.SpeedUnit.MPH)))
                : "0";
        String milesOdo = String.format(Locale.US, "%.1f", ov.getOdometerKm() * PlayerPrefsManager.KMH_TO_MPH);

        return switch (key) {
            case "speed", "speed_mph", "speed_preferred" -> mphSpeed;
            case "cruise_speed", "cruise_speed_mph" -> mphCruise;
            case "odometer", "odometer_mi" -> milesOdo;
            case "gear" -> active.getGearDisplay();
            case "fuel" -> String.format(Locale.US, "%.1f", ov.getCurrentFuel());
            case "fuel_max" -> String.format(Locale.US, "%.1f", ov.getEffectiveFuelTankLiters(tpl));
            case "fuel_pct" -> String.valueOf(Math.round((ov.getCurrentFuel() / maxFuel) * 100.0));
            case "health" -> String.valueOf(Math.round(ov.getCurrentHealth()));
            case "health_max" -> String.valueOf(Math.round(tpl.stats().maxHealth()));
            case "health_pct" -> String.valueOf(Math.round((ov.getCurrentHealth() / maxHealth) * 100.0));
            case "engine_health" -> String.valueOf(Math.round(ov.getEngineHealth()));
            case "body_health" -> String.valueOf(Math.round(ov.getBodyHealth()));
            case "tire_health" -> String.valueOf(Math.round(ov.getTireHealth()));
            case "battery_health" -> String.valueOf(Math.round(ov.getBatteryHealth()));
            case "vipfx" -> ov.getVipFxId() == null ? "None"
                    : VipFxWrap.fromId(ov.getVipFxId()).map(VipFxWrap::displayName).orElse(ov.getVipFxId());
            case "underglow" -> (ov.isUnderglowEnabled() && ov.getUnderglowColor() != null)
                    ? UnderglowPreset.displayNameFor(ov.getUnderglowColor())
                    : "Off";
            case "template" -> tpl.displayName();
            case "template_id" -> tpl.id();
            case "locked" -> ov.isLocked() ? "true" : "false";
            case "clamped" -> ov.isWheelClamped() ? "true" : "false";
            case "name" -> ov.getCustomName() != null ? ov.getCustomName() : tpl.displayName();
            case "plate" -> ov.getLicensePlate() != null ? ov.getLicensePlate() : "";
            case "plate_style" -> LicensePlateStyle.fromId(ov.getPlateStyle()).displayName();
            default -> null;
        };
    }
}
