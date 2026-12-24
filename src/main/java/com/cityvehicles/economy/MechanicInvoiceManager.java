package com.cityvehicles.economy;

import com.cityvehicles.audit.AuditLog;
import com.cityvehicles.integration.CityCorpBridge;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Customer-pays invoice flow for Mechanics (fixes B8: mechanics no longer pay out of pocket for customers).
 */
public class MechanicInvoiceManager {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    public static final long QUOTE_TTL_MS = 60_000L;

    public enum ServiceType { REPAIR, REPAIR_ENGINE, REPAIR_BODY, REPAIR_TIRES, REPAIR_BATTERY, SPEED, ACCELERATION, HANDLING }

    public record PendingInvoice(
            UUID mechanicUuid,
            UUID customerUuid,
            UUID vehicleUuid,
            ServiceType service,
            double price,
            long expiresAtMs
    ) {}

    private final VehicleManager vehicleManager;
    private final EconomyBridge economy;
    private final CityCorpBridge corpBridge;
    private final AuditLog auditLog;
    private final Supplier<FileConfiguration> configSupplier;
    private final Map<UUID, PendingInvoice> pendingByCustomer = new ConcurrentHashMap<>();
    private com.cityvehicles.message.MessageService messageService;

    public MechanicInvoiceManager(
            VehicleManager vehicleManager,
            EconomyBridge economy,
            CityCorpBridge corpBridge,
            AuditLog auditLog,
            Supplier<FileConfiguration> configSupplier
    ) {
        this.vehicleManager = vehicleManager;
        this.economy = economy;
        this.corpBridge = corpBridge;
        this.auditLog = auditLog;
        this.configSupplier = configSupplier;
    }

    public void setMessageService(com.cityvehicles.message.MessageService messageService) {
        this.messageService = messageService;
    }

    public void cleanupPlayer(UUID playerUuid) {
        if (playerUuid == null) return;
        pendingByCustomer.remove(playerUuid);
        pendingByCustomer.entrySet().removeIf(e -> playerUuid.equals(e.getValue().mechanicUuid()));
    }

    public boolean sendQuote(Player mechanic, ActiveVehicle target, ServiceType service, double price) {
        if (mechanic == null || target == null) return false;
        OwnedVehicle ov = target.getOwnedVehicle();
        if (ov.getOwnerUuid() == null) return false;
        if (com.cityvehicles.permission.CityPermissions.isTitleLocked(ov) && !com.cityvehicles.permission.CityPermissions.isAdmin(mechanic)) {
            mechanic.sendMessage(MM.deserialize("<red>" + com.cityvehicles.message.MessageService.escape(
                    com.cityvehicles.permission.CityPermissions.describeTitleLock(ov))));
            return false;
        }
        if (isUpgradeMaxed(target, service)) {
            mechanic.sendMessage(MM.deserialize("<yellow>That upgrade is already maxed on <white>" + ov.getLicensePlate() + "</white>!"));
            return false;
        }
        if (mechanic.getUniqueId().equals(ov.getOwnerUuid())) {
            if (!economy.withdraw(mechanic, price)) {
                mechanic.sendMessage(MM.deserialize("<red>Insufficient funds! Cost: <gold>" + economy.format(price) + "</gold>."));
                return false;
            }
            applyService(target, service);
            mechanic.playSound(mechanic.getLocation(), Sound.BLOCK_ANVIL_USE, 0.9f, 1.2f);
            mechanic.sendMessage(MM.deserialize("<green>✔ Completed " + service.name() + " on <white>" + ov.getLicensePlate() + "</white>."));
            return true;
        }
        Player customer = Bukkit.getPlayer(ov.getOwnerUuid());
        if (customer == null) {
            mechanic.sendMessage(MM.deserialize("<yellow>The vehicle's owner must be online to approve the mechanic invoice."));
            return false;
        }
        pendingByCustomer.put(customer.getUniqueId(), new PendingInvoice(
                mechanic.getUniqueId(), customer.getUniqueId(), ov.getVehicleUuid(),
                service, price, System.currentTimeMillis() + QUOTE_TTL_MS));
        mechanic.sendMessage(MM.deserialize("<green>🧾 Sent " + service.name() + " quote (<gold>" + economy.format(price)
                + "</gold>) to <white>" + customer.getName() + "</white> (60s)."));
        customer.sendMessage(MM.deserialize("<aqua>🔧 Mechanic <white>" + com.cityvehicles.message.MessageService.escape(mechanic.getName()) + "</white> quoted <gold>"
                + economy.format(price) + "</gold> for <yellow>" + service.name() + "</yellow> on <white>"
                + com.cityvehicles.message.MessageService.escape(ov.getLicensePlate()) + "</white>. "
                + com.cityvehicles.message.MessageService.clickableButton(
                        "<green><bold>[✔ Pay & Approve]</bold></green>", "/cv accept", "<green>Accept and pay mechanic invoice")
                + " "
                + com.cityvehicles.message.MessageService.clickableButton(
                        "<red><bold>[✖ Decline]</bold></red>", "/cv decline", "<red>Decline mechanic invoice")
                + " <gray>(60s)"));
        return true;
    }

    public static boolean isUpgradeMaxed(ActiveVehicle target, ServiceType service) {
        if (target == null || service == null) return false;
        OwnedVehicle ov = target.getOwnedVehicle();
        VehicleStatSpec s = target.getTemplate().stats();
        return switch (service) {
            case SPEED -> ov.getSpeedBonus() >= s.maxSpeedUpgradeBonusKmh();
            case ACCELERATION -> ov.getAccelerationBonus() >= s.maxAccelerationBonus();
            case HANDLING -> ov.getTurningBonus() >= s.maxTurningRadiusBonus();
            default -> false;
        };
    }

    public boolean declineInvoice(Player customer) {
        if (customer == null) return false;
        PendingInvoice inv = pendingByCustomer.remove(customer.getUniqueId());
        if (inv == null || System.currentTimeMillis() > inv.expiresAtMs()) {
            return false;
        }
        com.cityvehicles.message.MessageService.sendOrFallback(messageService, customer, "mechanic-quote-declined",
                Map.of(), "<yellow>✖ Declined mechanic quote.");
        Player mech = Bukkit.getPlayer(inv.mechanicUuid());
        if (mech != null) {
            mech.sendMessage(MM.deserialize("<yellow>" + customer.getName() + " declined your " + inv.service().name() + " quote."));
        }
        return true;
    }

    public boolean hasPendingInvoice(UUID customerId) {
        PendingInvoice inv = pendingByCustomer.get(customerId);
        return inv != null && System.currentTimeMillis() <= inv.expiresAtMs();
    }

    public boolean acceptInvoice(Player customer) {
        PendingInvoice inv = pendingByCustomer.remove(customer.getUniqueId());
        if (inv == null || System.currentTimeMillis() > inv.expiresAtMs()) {
            return false;
        }
        ActiveVehicle target = vehicleManager.getActiveVehicle(inv.vehicleUuid()).orElse(null);
        if (target == null) {
            customer.sendMessage(MM.deserialize("<red>Your vehicle must be spawned to complete the mechanic service."));
            return true;
        }
        if (com.cityvehicles.permission.CityPermissions.isTitleLocked(target.getOwnedVehicle())) {
            customer.sendMessage(MM.deserialize("<red>" + com.cityvehicles.message.MessageService.escape(
                    com.cityvehicles.permission.CityPermissions.describeTitleLock(target.getOwnedVehicle()))));
            return true;
        }
        if (isUpgradeMaxed(target, inv.service())) {
            customer.sendMessage(MM.deserialize("<yellow>That upgrade is already maxed — no charge applied."));
            return true;
        }
        double payoutRatio = Math.max(0.0, Math.min(1.0, configSupplier.get().getDouble("mechanic.payout-ratio", 0.85)));
        double payout = Math.round(inv.price() * payoutRatio * 100.0) / 100.0;
        if (inv.price() > 0.0) {
            if (!economy.withdraw(customer, inv.price())) {
                customer.sendMessage(MM.deserialize("<red>Insufficient funds! Invoice total: <gold>" + economy.format(inv.price()) + "</gold>."));
                return true;
            }
            if (payout > 0.0) {
                boolean paid = Payments.depositOrLog(
                        economy.deposit(Bukkit.getOfflinePlayer(inv.mechanicUuid()), payout),
                        null, "mechanic payout " + inv.service().name());
                if (!paid) {
                    economy.deposit(customer, inv.price());
                    customer.sendMessage(MM.deserialize("<red>Payment failed — refunded <gold>" + economy.format(inv.price()) + "</gold>."));
                    return true;
                }
            }
        }
        applyService(target, inv.service());
        if (auditLog != null) {
            auditLog.log(customer, "MECHANIC_" + inv.service().name(), target.getOwnedVehicle(),
                    String.format("price=%.2f payout=%.2f", inv.price(), payout));
        }
        customer.playSound(customer.getLocation(), Sound.BLOCK_ANVIL_USE, 0.9f, 1.25f);
        customer.sendMessage(MM.deserialize("<green>✔ Paid <gold>" + economy.format(inv.price()) + "</gold> — "
                + inv.service().name() + " completed on <white>" + target.getOwnedVehicle().getLicensePlate() + "</white>!"));
        Player mech = Bukkit.getPlayer(inv.mechanicUuid());
        if (mech != null) {
            mech.playSound(mech.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.9f, 1.2f);
            mech.sendMessage(MM.deserialize("<green>💰 Customer paid! Earned <gold>" + economy.format(payout) + "</gold> for " + inv.service().name() + "."));
        }
        return true;
    }

    private void applyService(ActiveVehicle target, ServiceType service) {
        OwnedVehicle ov = target.getOwnedVehicle();
        VehicleTemplate tpl = target.getTemplate();
        VehicleStatSpec s = tpl.stats();
        switch (service) {
            case REPAIR -> {
                ov.restoreAllComponents(s.maxHealth());
                target.setWaterStalled(false);
                target.setEngineOnFire(false);
            }
            case REPAIR_ENGINE -> {
                ov.setEngineHealth(100.0);
                ov.syncOverallHealth(s.maxHealth());
                target.setWaterStalled(false);
                target.setEngineOnFire(false);
            }
            case REPAIR_BODY -> {
                ov.setBodyHealth(100.0);
                ov.syncOverallHealth(s.maxHealth());
            }
            case REPAIR_TIRES -> {
                ov.setTireHealth(100.0);
                ov.syncOverallHealth(s.maxHealth());
            }
            case REPAIR_BATTERY -> {
                ov.setBatteryHealth(100.0);
                ov.syncOverallHealth(s.maxHealth());
            }
            case SPEED -> ov.setSpeedBonus(Math.min(s.maxSpeedUpgradeBonusKmh(), ov.getSpeedBonus() + s.maxSpeedUpgradeStepKmh()));
            case ACCELERATION -> ov.setAccelerationBonus(Math.min(s.maxAccelerationBonus(), ov.getAccelerationBonus() + s.accelerationUpgradeStep()));
            case HANDLING -> ov.setTurningBonus(Math.min(s.maxTurningRadiusBonus(), ov.getTurningBonus() + s.turningUpgradeStep()));
        }
        vehicleManager.saveOwnedVehicle(ov);
    }
}
