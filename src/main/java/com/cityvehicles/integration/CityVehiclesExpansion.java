package com.cityvehicles.integration;

import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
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
    private com.cityvehicles.agreement.AgreementManager agreementManager;

    public void setManagers(com.cityvehicles.enforcement.TicketManager ticketManager, com.cityvehicles.agreement.AgreementManager agreementManager) {
        this.ticketManager = ticketManager;
        this.agreementManager = agreementManager;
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
        if ("agreements_count".equals(key)) {
            return agreementManager != null ? String.valueOf(agreementManager.getAgreementsForPlayer(offlinePlayer.getUniqueId()).size()) : "0";
        }
        if ("owned_count".equals(key)) {
            return String.valueOf(vehicleManager.countOwnedVehicles(offlinePlayer.getUniqueId()));
        }
        if (!(offlinePlayer instanceof Player player) || !player.isOnline()) {
            return "";
        }
        ActiveVehicle active = vehicleManager.getVehicleForPassenger(player).orElse(null);
        if ("riding".equals(key)) {
            return active != null ? "true" : "false";
        }
        if (active == null) {
            return switch (key) {
                case "speed", "fuel_pct", "health" -> "0";
                case "gear", "name", "plate", "fuel" -> "-";
                default -> "";
            };
        }
        OwnedVehicle ov = active.getOwnedVehicle();
        VehicleTemplate tpl = active.getTemplate();
        double maxFuel = Math.max(1.0, ov.getEffectiveFuelTankLiters(tpl));

        return switch (key) {
            case "speed" -> String.valueOf(Math.round(Math.abs(active.getCurrentSpeedKmh())));
            case "gear" -> active.getGearDisplay();
            case "fuel" -> String.format(Locale.US, "%.1f", ov.getCurrentFuel());
            case "fuel_pct" -> String.valueOf(Math.round((ov.getCurrentFuel() / maxFuel) * 100.0));
            case "health" -> String.valueOf(Math.round(ov.getCurrentHealth()));
            case "name" -> ov.getCustomName() != null ? ov.getCustomName() : tpl.displayName();
            case "plate" -> ov.getLicensePlate() != null ? ov.getLicensePlate() : "";
            default -> null;
        };
    }
}
