package com.cityvehicles.ops;

import com.cityvehicles.audit.AuditLog;
import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Opt-in periodic vehicle luxury tax collector ({@code integrations.citytaxes.vehicle-tax-enabled}).
 * Deposits collected revenue directly into the CityTaxes treasury.
 */
public class VehicleTaxService {

    private final VehicleManager vehicleManager;
    private final EconomyBridge economy;
    private final CityTaxesBridge taxesBridge;
    private final AuditLog auditLog;
    private final Supplier<FileConfiguration> configSupplier;
    private MessageService messageService;

    public VehicleTaxService(
            VehicleManager vehicleManager,
            EconomyBridge economy,
            CityTaxesBridge taxesBridge,
            AuditLog auditLog,
            Supplier<FileConfiguration> configSupplier
    ) {
        this.vehicleManager = vehicleManager;
        this.economy = economy;
        this.taxesBridge = taxesBridge;
        this.auditLog = auditLog;
        this.configSupplier = configSupplier;
    }

    public void setMessageService(MessageService messageService) {
        this.messageService = messageService;
    }

    /** Pure testable calculation: sums {@code buyPrice * ratePercent / 100} across non-impounded vehicles >= {@code minVehicleValue}. */
    public static double computeFleetLuxuryTax(
            Collection<OwnedVehicle> vehicles,
            Function<String, VehicleTemplate> templateLookup,
            double minVehicleValue,
            double ratePercent
    ) {
        if (vehicles == null || vehicles.isEmpty() || templateLookup == null || ratePercent <= 0.0) {
            return 0.0;
        }
        double total = 0.0;
        double safeMin = Math.max(0.0, minVehicleValue);
        for (OwnedVehicle ov : vehicles) {
            if (ov == null || ov.isImpounded()) continue;
            VehicleTemplate tpl = templateLookup.apply(ov.getTemplateId());
            if (tpl == null || tpl.buyPrice() < safeMin) continue;
            double itemTax = Math.round(tpl.buyPrice() * (ratePercent / 100.0) * 100.0) / 100.0;
            total += itemTax;
        }
        return Math.round(total * 100.0) / 100.0;
    }

    /** Collects luxury tax from online players when {@code integrations.citytaxes.vehicle-tax-enabled} is true. */
    public int collectTaxesForOnlinePlayers() {
        FileConfiguration cfg = configSupplier.get();
        if (!cfg.getBoolean("integrations.citytaxes.vehicle-tax-enabled", false)) {
            return 0;
        }
        if (economy == null || taxesBridge == null || !taxesBridge.isAvailable()) {
            return 0;
        }
        double minVal = cfg.getDouble("integrations.citytaxes.vehicle-tax-min-value", 50000.0);
        double ratePct = cfg.getDouble("integrations.citytaxes.vehicle-tax-rate-percent", 0.5);
        if (ratePct <= 0.0) {
            return 0;
        }

        int taxedPlayers = 0;
        for (Player player : Bukkit.getOnlinePlayers()) {
            List<OwnedVehicle> owned = vehicleManager.getAllOwnedVehicles().stream()
                    .filter(ov -> player.getUniqueId().equals(ov.getOwnerUuid()))
                    .toList();
            if (owned.isEmpty()) continue;
            int eligibleCount = 0;
            for (OwnedVehicle ov : owned) {
                if (ov.isImpounded()) continue;
                VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);
                if (tpl != null && tpl.buyPrice() >= minVal) {
                    eligibleCount++;
                }
            }
            if (eligibleCount == 0) continue;
            double tax = computeFleetLuxuryTax(owned, id -> vehicleManager.getTemplate(id).orElse(null), minVal, ratePct);
            if (tax <= 0.0) continue;
            if (!economy.withdraw(player, tax)) continue;
            taxesBridge.depositToTreasury(player, tax, "Vehicle luxury tax (" + eligibleCount + " vehicles)");
            if (auditLog != null) {
                auditLog.log(player, "LUXURY_TAX_COLLECTED", null,
                        String.format("count=%d amount=%.2f rate=%.2f%%", eligibleCount, tax, ratePct));
            }
            MessageService.sendOrFallback(messageService, player, "vehicle-luxury-tax",
                    Map.of("amount", economy.format(tax), "count", eligibleCount),
                    "<gold>🏛 Vehicle luxury tax of <red>%amount%</red> collected for <yellow>%count%</yellow> vehicle(s).");
            taxedPlayers++;
        }
        return taxedPlayers;
    }
}
