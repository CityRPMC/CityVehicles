package com.cityvehicles.economy;

import com.cityvehicles.integration.CityCorpBridge;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.permission.CityPermissions;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Manages timed vehicle rentals and recurring vehicle leases/financing with CityCorp
 * revenue routing, CityTaxes treasury support, and default/repossession flagging.
 */
public class RentalLeaseManager {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    private final VehicleManager vehicleManager;
    private final EconomyBridge economy;
    private final CityCorpBridge corpBridge;
    private final CityTaxesBridge taxesBridge;
    private final Supplier<FileConfiguration> configSupplier;

    private final Set<UUID> warned5Min = ConcurrentHashMap.newKeySet();
    private final Set<UUID> warned1Min = ConcurrentHashMap.newKeySet();

    public RentalLeaseManager(
            VehicleManager vehicleManager,
            EconomyBridge economy,
            CityCorpBridge corpBridge,
            CityTaxesBridge taxesBridge,
            Supplier<FileConfiguration> configSupplier
    ) {
        this.vehicleManager = vehicleManager;
        this.economy = economy;
        this.corpBridge = corpBridge;
        this.taxesBridge = taxesBridge;
        this.configSupplier = configSupplier;
    }

    public double calculateRentalPrice(VehicleTemplate tpl, int minutes) {
        FileConfiguration cfg = configSupplier.get();
        double hourlyPct = cfg.getDouble("rentals.hourly-rate-percent", 3.5);
        double minPrice = cfg.getDouble("rentals.min-price", 50.0);
        double raw = tpl.buyPrice() * (hourlyPct / 100.0) * (Math.max(5, minutes) / 60.0);
        return Math.max(minPrice, Math.round(raw * 100.0) / 100.0);
    }

    public boolean startRental(Player player, VehicleTemplate tpl, int minutes, String corpName) {
        if (!player.hasPermission(CityPermissions.RENT) && !CityPermissions.isAdmin(player)) {
            player.sendMessage(MM.deserialize("<red>You do not have permission to rent vehicles."));
            return false;
        }
        double cost = calculateRentalPrice(tpl, minutes);
        if (!economy.withdraw(player, cost)) {
            player.sendMessage(MM.deserialize("<red>Insufficient funds! Renting <gold>" + tpl.displayName()
                    + "</gold> for " + minutes + "m costs <green>" + economy.format(cost) + "</green>."));
            return false;
        }
        routeRevenue(player, cost, corpName, "Rental: " + tpl.id());

        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), tpl.id(), player.getUniqueId());
        ov.setCustomName("[Rental] " + tpl.displayName());
        ov.setCurrentFuel(tpl.stats().baseFuelTankLiters());
        ov.setCurrentHealth(tpl.stats().maxHealth());
        ov.setLocked(false);
        ov.setRentalExpiresAtMs(System.currentTimeMillis() + minutes * 60_000L);
        ov.setRentalCorpName(corpName);
        vehicleManager.registerOwnedVehicle(ov);

        var spawned = vehicleManager.spawnVehicle(ov, player.getLocation(), player);
        if (spawned.isPresent()) {
            vehicleManager.seatInNextAvailableSeat(spawned.get(), player);
        }
        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.3f);
        player.sendMessage(MM.deserialize("<green>🔑 Rented <gold>" + tpl.displayName()
                + "</gold> for <aqua>" + minutes + "m</aqua> (<green>" + economy.format(cost) + "</green>). Return early with <yellow>/cv rent return</yellow>."));
        return true;
    }

    public boolean returnRental(Player player, OwnedVehicle ov) {
        if (ov == null || !ov.isRental()) return false;
        vehicleManager.despawnVehicle(ov.getVehicleUuid());
        vehicleManager.deleteOwnedVehicle(ov.getVehicleUuid());
        warned5Min.remove(ov.getVehicleUuid());
        warned1Min.remove(ov.getVehicleUuid());
        if (player != null) {
            player.sendMessage(MM.deserialize("<green>✔ Returned rental vehicle <gold>" + ov.getCustomName() + "</gold>."));
        }
        return true;
    }

    public boolean startLease(Player player, VehicleTemplate tpl, String corpName) {
        FileConfiguration cfg = configSupplier.get();
        if (!player.hasPermission(CityPermissions.LEASE) && !CityPermissions.isAdmin(player)) {
            player.sendMessage(MM.deserialize("<red>You do not have permission to lease vehicles."));
            return false;
        }
        int maxLeases = CityPermissions.resolveLeaseLimit(player, cfg.getInt("leases.default-limit", 2));
        long activeLeases = vehicleManager.getAllOwnedVehicles().stream()
                .filter(v -> player.getUniqueId().equals(v.getOwnerUuid()) && v.isLeased())
                .count();
        if (activeLeases >= maxLeases) {
            player.sendMessage(MM.deserialize("<red>You have reached your maximum active leases (<yellow>" + activeLeases + "/" + maxLeases + "</yellow>)."));
            return false;
        }

        double downPct = cfg.getDouble("leases.down-payment-percent", 20.0);
        int terms = Math.max(1, cfg.getInt("leases.term-count", 7));
        long intervalMs = Math.max(1L, cfg.getLong("leases.interval-hours", 24L)) * 3_600_000L;

        double downPayment = Math.round(tpl.buyPrice() * (downPct / 100.0) * 100.0) / 100.0;
        double remaining = Math.max(0.0, Math.round((tpl.buyPrice() - downPayment) * 100.0) / 100.0);
        double installment = Math.round((remaining / terms) * 100.0) / 100.0;

        if (!economy.withdraw(player, downPayment)) {
            player.sendMessage(MM.deserialize("<red>Insufficient funds for down payment (<green>" + economy.format(downPayment) + "</green>)."));
            return false;
        }
        routeRevenue(player, downPayment, corpName, "Lease down payment: " + tpl.id());

        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), tpl.id(), player.getUniqueId());
        ov.setCustomName(tpl.displayName());
        ov.setCurrentFuel(tpl.stats().baseFuelTankLiters());
        ov.setCurrentHealth(tpl.stats().maxHealth());
        ov.setLeased(true);
        ov.setLeaseRemainingBalance(remaining);
        ov.setLeaseInstallmentAmount(installment);
        ov.setLeaseNextDueMs(System.currentTimeMillis() + intervalMs);
        ov.setLeaseMissedPayments(0);
        ov.setRepoFlagged(false);
        ov.setLeaseCorpName(corpName);
        vehicleManager.registerOwnedVehicle(ov);

        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.9f, 1.15f);
        player.sendMessage(MM.deserialize("<green>📝 Leased <gold>" + tpl.displayName()
                + "</gold>! Down payment: <green>" + economy.format(downPayment)
                + "</green> | <yellow>" + terms + "</yellow> payments of <gold>" + economy.format(installment) + "</gold>. Pay anytime with <yellow>/cv lease pay " + ov.getLicensePlate() + "</yellow>."));
        return true;
    }

    public boolean makeLeasePayment(Player player, OwnedVehicle ov, boolean payoffAll) {
        if (ov == null || !ov.isLeased()) {
            player.sendMessage(MM.deserialize("<yellow>That vehicle does not have an active lease."));
            return false;
        }
        double due = payoffAll ? ov.getLeaseRemainingBalance() : Math.min(ov.getLeaseRemainingBalance(), ov.getLeaseInstallmentAmount());
        if (due <= 0.0) {
            clearLease(ov);
            player.sendMessage(MM.deserialize("<green>✔ Lease is already paid off!"));
            return true;
        }
        if (!economy.withdraw(player, due)) {
            player.sendMessage(MM.deserialize("<red>Insufficient funds! Payment due: <gold>" + economy.format(due) + "</gold>."));
            return false;
        }
        routeRevenue(player, due, ov.getLeaseCorpName(), "Lease payment: " + ov.getLicensePlate());
        double nextRem = Math.max(0.0, Math.round((ov.getLeaseRemainingBalance() - due) * 100.0) / 100.0);
        applyLeasePaymentState(ov, nextRem, configSupplier.get().getLong("leases.interval-hours", 24L) * 3_600_000L, System.currentTimeMillis());
        vehicleManager.saveOwnedVehicle(ov);

        if (!ov.isLeased()) {
            player.sendMessage(MM.deserialize("<green>🎉 Lease PAID OFF for <gold>" + ov.getCustomName() + "</gold> (" + ov.getLicensePlate() + ")! Full ownership transferred."));
        } else {
            player.sendMessage(MM.deserialize("<green>✔ Paid <gold>" + economy.format(due)
                    + "</gold> on <white>" + ov.getLicensePlate() + "</white>. Remaining: <yellow>" + economy.format(ov.getLeaseRemainingBalance()) + "</yellow>."));
        }
        return true;
    }

    /** Pure testable state transition when a lease payment succeeds. */
    public static void applyLeasePaymentState(OwnedVehicle ov, double newRemaining, long intervalMs, long nowMs) {
        if (newRemaining <= 0.01) {
            clearLease(ov);
        } else {
            ov.setLeaseRemainingBalance(newRemaining);
            ov.setLeaseMissedPayments(0);
            ov.setRepoFlagged(false);
            ov.setLeaseNextDueMs(nowMs + Math.max(60_000L, intervalMs));
        }
    }

    /** Pure testable state transition when a scheduled lease payment is missed. */
    public static boolean applyMissedLeasePayment(OwnedVehicle ov, int gracePeriods, long intervalMs, long nowMs) {
        int missed = ov.getLeaseMissedPayments() + 1;
        ov.setLeaseMissedPayments(missed);
        ov.setLeaseNextDueMs(nowMs + Math.max(60_000L, intervalMs));
        if (missed >= Math.max(1, gracePeriods)) {
            ov.setRepoFlagged(true);
            return true;
        }
        return false;
    }

    public static void clearLease(OwnedVehicle ov) {
        ov.setLeased(false);
        ov.setLeaseRemainingBalance(0.0);
        ov.setLeaseInstallmentAmount(0.0);
        ov.setLeaseNextDueMs(0L);
        ov.setLeaseMissedPayments(0);
        ov.setRepoFlagged(false);
    }

    public void tick(long nowMs) {
        tickRentals(nowMs);
        tickLeases(nowMs);
    }

    private void tickRentals(long nowMs) {
        List<OwnedVehicle> expired = new ArrayList<>();
        for (OwnedVehicle ov : vehicleManager.getAllOwnedVehicles()) {
            if (!ov.isRental()) continue;
            long remainingMs = ov.getRentalExpiresAtMs() - nowMs;
            if (remainingMs <= 0L) {
                expired.add(ov);
                continue;
            }
            Player owner = ov.getOwnerUuid() != null ? Bukkit.getPlayer(ov.getOwnerUuid()) : null;
            if (owner != null) {
                if (remainingMs <= 60_000L && warned1Min.add(ov.getVehicleUuid())) {
                    owner.sendMessage(MM.deserialize("<red>⏱ Rental <gold>" + ov.getCustomName() + "</gold> expires in 1 minute!"));
                } else if (remainingMs <= 300_000L && warned5Min.add(ov.getVehicleUuid())) {
                    owner.sendMessage(MM.deserialize("<yellow>⏱ Rental <gold>" + ov.getCustomName() + "</gold> expires in 5 minutes."));
                }
            }
        }
        for (OwnedVehicle ov : expired) {
            Player owner = ov.getOwnerUuid() != null ? Bukkit.getPlayer(ov.getOwnerUuid()) : null;
            returnRental(owner, ov);
            if (owner != null) {
                owner.sendMessage(MM.deserialize("<red>⏱ Your rental <gold>" + ov.getCustomName() + "</gold> has expired and was returned."));
            }
        }
    }

    private void tickLeases(long nowMs) {
        FileConfiguration cfg = configSupplier.get();
        long intervalMs = Math.max(1L, cfg.getLong("leases.interval-hours", 24L)) * 3_600_000L;
        int gracePeriods = Math.max(1, cfg.getInt("leases.grace-periods", 2));
        boolean autoImpound = cfg.getBoolean("leases.auto-impound-on-default", false);

        for (OwnedVehicle ov : vehicleManager.getAllOwnedVehicles()) {
            if (!ov.isLeased() || ov.getLeaseNextDueMs() <= 0L || nowMs < ov.getLeaseNextDueMs()) continue;
            if (ov.getOwnerUuid() == null) continue;
            OfflinePlayer owner = Bukkit.getOfflinePlayer(ov.getOwnerUuid());
            double due = Math.min(ov.getLeaseRemainingBalance(), ov.getLeaseInstallmentAmount());
            if (economy.withdraw(owner, due)) {
                routeRevenue(owner, due, ov.getLeaseCorpName(), "Auto lease payment: " + ov.getLicensePlate());
                applyLeasePaymentState(ov, Math.max(0.0, ov.getLeaseRemainingBalance() - due), intervalMs, nowMs);
                vehicleManager.saveOwnedVehicle(ov);
                Player online = owner.getPlayer();
                if (online != null) {
                    online.sendMessage(MM.deserialize("<green>💳 Auto-paid lease installment <gold>" + economy.format(due)
                            + "</gold> for <white>" + ov.getLicensePlate() + "</white>."));
                }
            } else {
                boolean defaulted = applyMissedLeasePayment(ov, gracePeriods, intervalMs, nowMs);
                if (defaulted && autoImpound) {
                    vehicleManager.impoundVehicle(ov, "Defaulted lease (" + ov.getLicensePlate() + ")");
                } else {
                    vehicleManager.saveOwnedVehicle(ov);
                }
                Player online = owner.getPlayer();
                if (online != null) {
                    online.sendMessage(MM.deserialize(defaulted
                            ? "<red>⚠ Lease DEFAULTED on <white>" + ov.getLicensePlate() + "</white>! Flagged for repossession."
                            : "<yellow>⚠ Missed lease payment (" + ov.getLeaseMissedPayments() + "/" + gracePeriods + ") on <white>" + ov.getLicensePlate() + "</white>."));
                }
            }
        }
    }

    private void routeRevenue(OfflinePlayer payer, double amount, String corpName, String reason) {
        if (corpName != null && !corpName.isBlank() && corpBridge != null && corpBridge.depositToCorporation(corpName, payer, amount, reason)) {
            return;
        }
        if (taxesBridge != null && configSupplier.get().getBoolean("integrations.citytaxes.route-rentals-to-treasury", false)) {
            taxesBridge.depositToTreasury(payer, amount, reason);
        }
    }

    public static String formatRentalRemaining(OwnedVehicle ov, long nowMs) {
        if (ov == null || !ov.isRental()) return "";
        long secs = Math.max(0L, (ov.getRentalExpiresAtMs() - nowMs) / 1000L);
        long mins = secs / 60L;
        if (mins >= 60L) {
            return (mins / 60L) + "h" + (mins % 60L) + "m";
        }
        return mins > 0L ? mins + "m" : secs + "s";
    }
}
