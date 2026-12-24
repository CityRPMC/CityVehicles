package com.cityvehicles.integration;

import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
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
        if ("agreements_count".equals(key) || "transfers_count".equals(key)) {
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
            return PlayerPrefsManager.unitLabel(prefs.speedUnit());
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

    /** Backward-compatible overload defaulting to {@code KM/H} preferences. */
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
            return PlayerPrefsManager.unitLabel(safePrefs.speedUnit());
        }
        if (active == null) {
            return switch (key) {
                case "speed", "speed_preferred", "fuel_pct", "fuel_max", "health", "health_max", "health_pct",
                     "engine_health", "body_health", "tire_health", "battery_health", "cruise_speed" -> "0";
                case "odometer", "odometer_mi" -> "0.0";
                case "vipfx" -> "None";
                case "locked" -> "false";
                case "gear", "name", "plate", "fuel", "template", "template_id" -> "-";
                default -> "";
            };
        }
        OwnedVehicle ov = active.getOwnedVehicle();
        VehicleTemplate tpl = active.getTemplate();
        double maxFuel = Math.max(1.0, ov.getEffectiveFuelTankLiters(tpl));
        double maxHealth = Math.max(1.0, tpl.stats().maxHealth());

        return switch (key) {
            case "speed" -> String.valueOf(Math.round(Math.abs(active.getCurrentSpeedKmh())));
            case "speed_preferred" -> String.valueOf(Math.round(
                    PlayerPrefsManager.convertToDisplaySpeed(Math.abs(active.getCurrentSpeedKmh()), safePrefs.speedUnit())));
            case "odometer" -> String.format(Locale.US, "%.1f", ov.getOdometerKm());
            case "odometer_mi" -> String.format(Locale.US, "%.1f", ov.getOdometerKm() * PlayerPrefsManager.KMH_TO_MPH);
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
            case "template" -> tpl.displayName();
            case "template_id" -> tpl.id();
            case "locked" -> ov.isLocked() ? "true" : "false";
            case "cruise_speed" -> active.isCruiseActive() ? String.valueOf(Math.round(active.getCruiseSpeedKmh())) : "0";
            case "name" -> ov.getCustomName() != null ? ov.getCustomName() : tpl.displayName();
            case "plate" -> ov.getLicensePlate() != null ? ov.getLicensePlate() : "";
            default -> null;
        };
    }
}
