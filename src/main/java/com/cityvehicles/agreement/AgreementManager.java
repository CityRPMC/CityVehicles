package com.cityvehicles.agreement;

import com.cityvehicles.audit.AuditLog;
import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.integration.CityCorpBridge;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.permission.VehicleAccessPolicy;
import com.cityvehicles.storage.DatabaseManager;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Player-to-player vehicle rental, lease, and financing framework with anti-scam protections:
 * offer fingerprinting, escrowed deposits with damage deduction, title locking, exclusive lessee
 * access, automatic rekeying on start/end, safe trunk item return, and O(active) ticking.
 */
public class AgreementManager implements VehicleAccessPolicy {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    public static final long OFFER_TTL_MS = 120_000L;

    private final VehicleManager vehicleManager;
    private final DatabaseManager database;
    private final EconomyBridge economy;
    private final CityCorpBridge corpBridge;
    private final AuditLog auditLog;
    private final Supplier<FileConfiguration> configSupplier;
    private final Logger logger;
    private CityTaxesBridge taxesBridge;
    private MessageService messageService;

    private final Map<String, VehicleAgreement> agreementsById = new ConcurrentHashMap<>();
    private final Map<UUID, VehicleAgreement> activeByVehicle = new ConcurrentHashMap<>();
    private final Map<UUID, VehicleAgreement> pendingByLessee = new ConcurrentHashMap<>();

    public AgreementManager(
            VehicleManager vehicleManager,
            DatabaseManager database,
            EconomyBridge economy,
            CityCorpBridge corpBridge,
            AuditLog auditLog,
            Supplier<FileConfiguration> configSupplier,
            Logger logger
    ) {
        this.vehicleManager = vehicleManager;
        this.database = database;
        this.economy = economy;
        this.corpBridge = corpBridge;
        this.auditLog = auditLog;
        this.configSupplier = configSupplier;
        this.logger = logger;
    }

    public void setTaxesBridge(CityTaxesBridge taxesBridge) {
        this.taxesBridge = taxesBridge;
    }

    public void setMessageService(MessageService messageService) {
        this.messageService = messageService;
    }

    public void load() {
        agreementsById.clear();
        activeByVehicle.clear();
        pendingByLessee.clear();
        try {
            for (String json : database.loadAgreementJson()) {
                VehicleAgreement a = GSON.fromJson(json, VehicleAgreement.class);
                if (a == null || a.id == null) continue;
                agreementsById.put(a.id, a);
                if (a.isActive() && a.vehicleUuid != null) {
                    activeByVehicle.put(UUID.fromString(a.vehicleUuid), a);
                }
            }
        } catch (Exception e) {
            if (logger != null) logger.warning("Failed to load agreements: " + e.getMessage());
        }
    }

    private void persist(VehicleAgreement a) {
        if (a == null || a.id == null || a.vehicleUuid == null) return;
        agreementsById.put(a.id, a);
        database.upsertAgreementAsync(a.id, UUID.fromString(a.vehicleUuid), a.status.name(), GSON.toJson(a));
    }

    public static String computeFingerprint(OwnedVehicle ov) {
        if (ov == null) return "";
        return String.format("%s|%s|%.1f|%.1f|%.1f|%.1f|%.1f|%s",
                ov.getTemplateId(), ov.getLicensePlate(),
                ov.getCurrentHealth(), ov.getSpeedBonus(), ov.getAccelerationBonus(),
                ov.getFuelTankBonus(), ov.getTurningBonus(), ov.getOwnerUuid());
    }

    @Override
    public Boolean overrideAccess(Player player, OwnedVehicle vehicle, GaragePermission permission) {
        if (player == null || vehicle == null) return null;
        if (CityPermissions.isAdmin(player)) return null;
        VehicleAgreement active = activeByVehicle.get(vehicle.getVehicleUuid());
        if (active == null || !active.isActive()) return null;

        UUID pid = player.getUniqueId();
        boolean isLessee = pid.toString().equals(active.lesseeUuid);

        if (active.isUseAgreement()) {
            if (permission == GaragePermission.DELETE || permission == GaragePermission.TRANSFER_VEHICLE
                    || permission == GaragePermission.UPGRADE || permission == GaragePermission.TUNE
                    || permission == GaragePermission.VEHICLE_RENAME) {
                return Boolean.FALSE;
            }
            if (isLessee) {
                if (permission == GaragePermission.OPEN_TRUNK) return active.trunkAccess;
                return permission == GaragePermission.RIDE || permission == GaragePermission.LOCK
                        || permission == GaragePermission.SPAWN || permission == GaragePermission.REMOVE
                        || permission == GaragePermission.REPAIR;
            }
            return Boolean.FALSE;
        }
        if (permission == GaragePermission.DELETE || permission == GaragePermission.TRANSFER_VEHICLE) {
            return Boolean.FALSE;
        }
        return null;
    }

    @Override
    public Boolean overrideDrive(Player player, OwnedVehicle vehicle) {
        if (player == null || vehicle == null) return null;
        if (CityPermissions.isAdmin(player)) return null;
        VehicleAgreement active = activeByVehicle.get(vehicle.getVehicleUuid());
        if (active == null || !active.isActive()) return null;
        if (active.isUseAgreement()) {
            return player.getUniqueId().toString().equals(active.lesseeUuid);
        }
        return null;
    }

    @Override
    public boolean isTitleLocked(OwnedVehicle vehicle) {
        if (vehicle == null) return false;
        VehicleAgreement active = activeByVehicle.get(vehicle.getVehicleUuid());
        return active != null && active.isActive();
    }

    @Override
    public String describeLock(OwnedVehicle vehicle) {
        VehicleAgreement active = vehicle != null ? activeByVehicle.get(vehicle.getVehicleUuid()) : null;
        if (active == null || !active.isActive()) return "Vehicle is not locked by a contract.";
        return switch (active.type) {
            case RENTAL -> "Vehicle is currently rented out (contract #" + active.shortId() + ").";
            case LEASE -> "Vehicle is currently leased out (contract #" + active.shortId() + ").";
            case FINANCE -> "Vehicle has an active financing lien (remaining: " + economy.format(active.remainingBalance) + ", contract #" + active.shortId() + ").";
        };
    }

    public Optional<VehicleAgreement> getActiveForVehicle(UUID vehicleUuid) {
        if (vehicleUuid == null) return Optional.empty();
        VehicleAgreement a = activeByVehicle.get(vehicleUuid);
        return (a != null && a.isActive()) ? Optional.of(a) : Optional.empty();
    }

    public List<VehicleAgreement> getAgreementsForPlayer(UUID playerUuid) {
        List<VehicleAgreement> out = new ArrayList<>();
        if (playerUuid == null) return out;
        String id = playerUuid.toString();
        for (VehicleAgreement a : agreementsById.values()) {
            if (a.isActive() && (id.equals(a.lessorUuid) || id.equals(a.lesseeUuid))) {
                out.add(a);
            }
        }
        return out;
    }

    public Collection<VehicleAgreement> getActiveAgreements() {
        return Collections.unmodifiableCollection(activeByVehicle.values());
    }

    public Optional<VehicleAgreement> createOffer(
            Player lessor,
            Player lessee,
            OwnedVehicle ov,
            VehicleAgreement.Type type,
            double upfrontPrice,
            double depositAmount,
            double installmentAmount,
            long intervalMs,
            int terms,
            long durationMs,
            boolean trunkAccess
    ) {
        if (lessor == null || lessee == null || ov == null || lessor.getUniqueId().equals(lessee.getUniqueId())) {
            return Optional.empty();
        }
        if (!lessor.getUniqueId().equals(ov.getOwnerUuid()) && !CityPermissions.isAdmin(lessor)) {
            lessor.sendMessage(MM.deserialize("<red>Only the vehicle owner can offer a contract."));
            return Optional.empty();
        }
        if (isTitleLocked(ov)) {
            lessor.sendMessage(MM.deserialize("<red>" + describeLock(ov)));
            return Optional.empty();
        }
        if (ov.isImpounded()) {
            lessor.sendMessage(MM.deserialize("<red>Cannot contract an impounded vehicle."));
            return Optional.empty();
        }
        if (upfrontPrice < 0.0 || depositAmount < 0.0 || installmentAmount < 0.0) {
            lessor.sendMessage(MM.deserialize("<red>Contract amounts cannot be negative."));
            return Optional.empty();
        }

        FileConfiguration cfg = configSupplier.get();
        long now = System.currentTimeMillis();
        VehicleAgreement a = new VehicleAgreement();
        a.id = UUID.randomUUID().toString();
        a.type = type;
        a.status = VehicleAgreement.Status.PENDING;
        a.vehicleUuid = ov.getVehicleUuid().toString();
        a.lessorUuid = lessor.getUniqueId().toString();
        a.lesseeUuid = lessee.getUniqueId().toString();
        a.plate = ov.getLicensePlate();
        a.templateId = ov.getTemplateId();
        a.createdAt = now;
        a.offerExpiresAt = now + OFFER_TTL_MS;
        a.upfrontPrice = Math.round(upfrontPrice * 100.0) / 100.0;
        a.depositAmount = type == VehicleAgreement.Type.FINANCE ? 0.0 : Math.round(depositAmount * 100.0) / 100.0;
        a.installmentAmount = Math.round(installmentAmount * 100.0) / 100.0;
        a.intervalMs = Math.max(60_000L, intervalMs);
        a.installmentsRemaining = Math.max(0, terms);
        a.remainingBalance = type == VehicleAgreement.Type.FINANCE ? Math.round(installmentAmount * terms * 100.0) / 100.0 : 0.0;
        a.endsAt = (type == VehicleAgreement.Type.RENTAL || type == VehicleAgreement.Type.LEASE) ? Math.max(60_000L, durationMs) : 0L;
        a.gracePeriods = Math.max(1, cfg.getInt("agreements.grace-periods", 2));
        a.trunkAccess = trunkAccess;
        a.damageRatePerHp = Math.max(0.0, cfg.getDouble("agreements.damage-rate-per-hp", 5.0));
        a.startHealth = ov.getCurrentHealth();
        a.fingerprint = computeFingerprint(ov);

        pendingByLessee.put(lessee.getUniqueId(), a);
        if (auditLog != null) {
            auditLog.log(lessor, "CONTRACT_OFFER_" + type.name(), ov,
                    String.format("id=%s lessee=%s upfront=%.2f dep=%.2f inst=%.2f terms=%d",
                            a.shortId(), lessee.getName(), a.upfrontPrice, a.depositAmount, a.installmentAmount, a.installmentsRemaining));
        }
        return Optional.of(a);
    }

    public boolean acceptPendingOffer(Player lessee) {
        if (lessee == null) return false;
        VehicleAgreement offer = pendingByLessee.remove(lessee.getUniqueId());
        long now = System.currentTimeMillis();
        if (offer == null || now > offer.offerExpiresAt) {
            lessee.sendMessage(MM.deserialize("<gray>No active vehicle contract offer to accept."));
            return false;
        }
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(UUID.fromString(offer.vehicleUuid)).orElse(null);
        if (ov == null || ov.isImpounded() || isTitleLocked(ov)) {
            lessee.sendMessage(MM.deserialize("<red>That vehicle is no longer eligible for this contract."));
            return false;
        }
        if (!offer.fingerprint.equals(computeFingerprint(ov))) {
            lessee.sendMessage(MM.deserialize("<red>⚠ Contract rejected: the vehicle changed after the offer was sent (anti-scam protection)."));
            return false;
        }
        if (offer.type == VehicleAgreement.Type.FINANCE) {
            int limit = CityPermissions.resolveGarageVehicleLimit(lessee, configSupplier.get().getInt("limits.default-garage-vehicles", 10));
            long owned = vehicleManager.countOwnedVehicles(lessee.getUniqueId());
            if (owned >= limit) {
                lessee.sendMessage(MM.deserialize("<red>Your garage is full (<yellow>" + owned + "/" + limit + "</yellow>)."));
                return false;
            }
        }
        double totalDueNow = offer.upfrontPrice + offer.depositAmount;
        if (totalDueNow > 0.0 && !economy.withdraw(lessee, totalDueNow)) {
            lessee.sendMessage(MM.deserialize("<red>Insufficient funds! Need <gold>" + economy.format(totalDueNow)
                    + "</gold> (upfront " + economy.format(offer.upfrontPrice)
                    + (offer.depositAmount > 0.0 ? " + escrowed deposit " + economy.format(offer.depositAmount) : "") + ")."));
            return false;
        }
        OfflinePlayer lessor = Bukkit.getOfflinePlayer(UUID.fromString(offer.lessorUuid));
        if (offer.upfrontPrice > 0.0) {
            PaymentKind upfrontKind = switch (offer.type) {
                case RENTAL -> PaymentKind.RENTAL_UPFRONT;
                case LEASE -> PaymentKind.LEASE_UPFRONT;
                case FINANCE -> PaymentKind.FINANCE_UPFRONT;
            };
            creditLessor(lessor, ov, offer.upfrontPrice, "Contract #" + offer.shortId(), upfrontKind);
        }
        offer.escrowHeld = offer.depositAmount;
        offer.status = VehicleAgreement.Status.ACTIVE;
        offer.startedAt = now;
        if (offer.isUseAgreement()) {
            long dur = offer.endsAt;
            offer.endsAt = now + dur;
            if (offer.type == VehicleAgreement.Type.LEASE && offer.installmentAmount > 0.0) {
                offer.nextDueAt = now + offer.intervalMs;
            }
            ov.rekey();
            vehicleManager.saveOwnedVehicle(ov);
        } else {
            offer.nextDueAt = now + offer.intervalMs;
            transferTitleInternal(ov, lessee.getUniqueId());
        }
        activeByVehicle.put(ov.getVehicleUuid(), offer);
        persist(offer);
        if (auditLog != null) {
            auditLog.log(lessee, "CONTRACT_ACCEPT_" + offer.type.name(), ov,
                    String.format("id=%s upfront=%.2f escrow=%.2f", offer.shortId(), offer.upfrontPrice, offer.escrowHeld));
        }

        lessee.playSound(lessee.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.9f, 1.2f);
        lessee.sendMessage(MM.deserialize("<green>✔ Accepted " + offer.type.name() + " contract <gold>#" + offer.shortId()
                + "</gold> for <white>" + com.cityvehicles.message.MessageService.escape(ov.getLicensePlate()) + "</white>!"));
        Player lessorOnline = lessor.getPlayer();
        if (lessorOnline != null) {
            lessorOnline.sendMessage(MM.deserialize("<green>✔ <white>" + com.cityvehicles.message.MessageService.escape(lessee.getName()) + "</white> accepted contract <gold>#"
                    + offer.shortId() + "</gold> (" + com.cityvehicles.message.MessageService.escape(ov.getLicensePlate()) + ")."));
        }
        return true;
    }

    public boolean declinePendingOffer(Player lessee) {
        VehicleAgreement offer = pendingByLessee.remove(lessee.getUniqueId());
        if (offer == null) {
            lessee.sendMessage(MM.deserialize("<gray>No pending contract offer to decline."));
            return false;
        }
        offer.status = VehicleAgreement.Status.DECLINED;
        Player lessorOnline = Bukkit.getPlayer(UUID.fromString(offer.lessorUuid));
        if (lessorOnline != null) {
            lessorOnline.sendMessage(MM.deserialize("<yellow>" + lessee.getName() + " declined contract offer #" + offer.shortId() + "."));
        }
        lessee.sendMessage(MM.deserialize("<yellow>Declined contract offer #" + offer.shortId() + "."));
        return true;
    }

    public boolean hasPendingOffer(UUID lessee) {
        return getPendingOffer(lessee).isPresent();
    }

    public Optional<VehicleAgreement> getPendingOffer(UUID lessee) {
        if (lessee == null) return Optional.empty();
        VehicleAgreement a = pendingByLessee.get(lessee);
        return (a != null && System.currentTimeMillis() <= a.offerExpiresAt) ? Optional.of(a) : Optional.empty();
    }

    public boolean returnEarly(Player lessee, String plateOrId) {
        VehicleAgreement a = findActiveByQuery(lessee.getUniqueId(), plateOrId);
        if (a == null || !a.isUseAgreement() || !lessee.getUniqueId().toString().equals(a.lesseeUuid)) {
            lessee.sendMessage(MM.deserialize("<red>No active rental/lease found matching '<white>" + plateOrId + "</white>'."));
            return false;
        }
        settleUseAgreement(a, VehicleAgreement.Status.COMPLETED, "Returned early by lessee", false);
        return true;
    }

    public boolean requestMutualCancel(Player actor, String plateOrId) {
        VehicleAgreement a = findActiveByQuery(actor.getUniqueId(), plateOrId);
        if (a == null) {
            actor.sendMessage(MM.deserialize("<red>No active contract found matching '<white>" + plateOrId + "</white>'."));
            return false;
        }
        String pid = actor.getUniqueId().toString();
        if (pid.equals(a.lessorUuid)) a.lessorCancelRequested = true;
        else if (pid.equals(a.lesseeUuid)) a.lesseeCancelRequested = true;
        else return false;

        if (a.lessorCancelRequested && a.lesseeCancelRequested) {
            if (a.isUseAgreement()) {
                settleUseAgreement(a, VehicleAgreement.Status.CANCELLED, "Mutual cancellation", false);
            } else {
                OwnedVehicle ov = vehicleManager.getOwnedVehicle(UUID.fromString(a.vehicleUuid)).orElse(null);
                if (ov != null) {
                    returnTrunkItemsSafe(ov, UUID.fromString(a.lesseeUuid), "Mutual finance cancellation");
                    transferTitleInternal(ov, UUID.fromString(a.lessorUuid));
                }
                closeAgreement(a, VehicleAgreement.Status.CANCELLED, "Mutual cancellation");
            }
            return true;
        }
        persist(a);
        UUID otherId = UUID.fromString(pid.equals(a.lessorUuid) ? a.lesseeUuid : a.lessorUuid);
        actor.sendMessage(MM.deserialize("<yellow>Cancel requested for contract #" + a.shortId() + ". Waiting for the other party to run <white>/cv contract cancel " + a.plate + "</white>."));
        Player other = Bukkit.getPlayer(otherId);
        if (other != null) {
            other.sendMessage(MM.deserialize("<yellow>" + actor.getName() + " requested mutual cancellation of contract #" + a.shortId()
                    + " (" + a.plate + "). Run <white>/cv contract cancel " + a.plate + "</white> to confirm."));
        }
        return true;
    }

    public boolean payFinance(Player buyer, String plateOrId, boolean payoffAll) {
        VehicleAgreement a = findActiveByQuery(buyer.getUniqueId(), plateOrId);
        if (a == null || a.type != VehicleAgreement.Type.FINANCE || !buyer.getUniqueId().toString().equals(a.lesseeUuid)) {
            buyer.sendMessage(MM.deserialize("<red>No active finance contract found matching '<white>" + plateOrId + "</white>'."));
            return false;
        }
        double due = payoffAll ? a.remainingBalance : Math.min(a.remainingBalance, a.installmentAmount);
        if (due <= 0.01) {
            closeAgreement(a, VehicleAgreement.Status.COMPLETED, "Paid in full");
            buyer.sendMessage(MM.deserialize("<green>✔ Finance contract #" + a.shortId() + " is already paid off!"));
            return true;
        }
        if (!economy.withdraw(buyer, due)) {
            buyer.sendMessage(MM.deserialize("<red>Insufficient funds! Due: <gold>" + economy.format(due) + "</gold>."));
            return false;
        }
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(UUID.fromString(a.vehicleUuid)).orElse(null);
        OfflinePlayer lessor = Bukkit.getOfflinePlayer(UUID.fromString(a.lessorUuid));
        creditLessor(lessor, ov, due, "Finance payment #" + a.shortId(), PaymentKind.FINANCE_PAYMENT);

        a.remainingBalance = Math.max(0.0, Math.round((a.remainingBalance - due) * 100.0) / 100.0);
        a.missedPayments = 0;
        a.nextDueAt = System.currentTimeMillis() + a.intervalMs;
        if (a.remainingBalance <= 0.01) {
            closeAgreement(a, VehicleAgreement.Status.COMPLETED, "Paid in full");
            buyer.sendMessage(MM.deserialize("<green>🎉 Finance contract #" + a.shortId() + " PAID OFF! Lien removed on <white>" + a.plate + "</white>."));
        } else {
            persist(a);
            buyer.sendMessage(MM.deserialize("<green>✔ Paid <gold>" + economy.format(due) + "</gold> on #" + a.shortId()
                    + ". Remaining: <yellow>" + economy.format(a.remainingBalance) + "</yellow>."));
        }
        return true;
    }

    public void tick(long nowMs) {
        if (activeByVehicle.isEmpty()) return;
        for (VehicleAgreement a : new ArrayList<>(activeByVehicle.values())) {
            if (!a.isActive()) continue;
            if (a.isUseAgreement() && a.endsAt > 0L) {
                long rem = a.endsAt - nowMs;
                if (rem <= 0L) {
                    settleUseAgreement(a, VehicleAgreement.Status.COMPLETED, "Term expired", false);
                    continue;
                }
                Player lessee = Bukkit.getPlayer(UUID.fromString(a.lesseeUuid));
                if (lessee != null) {
                    if (rem <= 60_000L && !a.warned1Min) {
                        a.warned1Min = true;
                        lessee.sendMessage(MM.deserialize("<red>⏱ Contract #" + a.shortId() + " (" + a.plate + ") ends in 1 minute!"));
                    } else if (rem <= 300_000L && !a.warned5Min) {
                        a.warned5Min = true;
                        lessee.sendMessage(MM.deserialize("<yellow>⏱ Contract #" + a.shortId() + " (" + a.plate + ") ends in 5 minutes."));
                    }
                }
            }
            if (a.nextDueAt > 0L && nowMs >= a.nextDueAt && a.installmentAmount > 0.0) {
                processRecurringInstallment(a, nowMs);
            }
        }
    }

    private void processRecurringInstallment(VehicleAgreement a, long nowMs) {
        OfflinePlayer lessee = Bukkit.getOfflinePlayer(UUID.fromString(a.lesseeUuid));
        OfflinePlayer lessor = Bukkit.getOfflinePlayer(UUID.fromString(a.lessorUuid));
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(UUID.fromString(a.vehicleUuid)).orElse(null);
        double due = a.type == VehicleAgreement.Type.FINANCE
                ? Math.min(a.remainingBalance, a.installmentAmount)
                : a.installmentAmount;

        if (due <= 0.01) {
            if (a.type == VehicleAgreement.Type.FINANCE) {
                closeAgreement(a, VehicleAgreement.Status.COMPLETED, "Paid in full");
            }
            return;
        }
        if (economy.withdraw(lessee, due)) {
            PaymentKind instKind = a.type == VehicleAgreement.Type.FINANCE
                    ? PaymentKind.FINANCE_PAYMENT
                    : PaymentKind.LEASE_INSTALLMENT;
            creditLessor(lessor, ov, due, "Installment #" + a.shortId(), instKind);
            a.missedPayments = 0;
            a.nextDueAt = nowMs + a.intervalMs;
            if (a.type == VehicleAgreement.Type.FINANCE) {
                a.remainingBalance = Math.max(0.0, Math.round((a.remainingBalance - due) * 100.0) / 100.0);
                if (a.remainingBalance <= 0.01) {
                    closeAgreement(a, VehicleAgreement.Status.COMPLETED, "Paid in full");
                    return;
                }
            }
            persist(a);
            Player online = lessee.getPlayer();
            if (online != null) {
                online.sendMessage(MM.deserialize("<green>💳 Auto-paid installment <gold>" + economy.format(due) + "</gold> on contract #" + a.shortId() + "."));
            }
            return;
        }

        a.missedPayments++;
        a.nextDueAt = nowMs + a.intervalMs;
        if (a.missedPayments >= Math.max(1, a.gracePeriods)) {
            if (a.isUseAgreement()) {
                settleUseAgreement(a, VehicleAgreement.Status.DEFAULTED, "Missed " + a.missedPayments + " payments", true);
            } else {
                if (ov != null) {
                    returnTrunkItemsSafe(ov, UUID.fromString(a.lesseeUuid), "Finance default repossession");
                    vehicleManager.forceDespawnVehicle(ov.getVehicleUuid(),
                            com.cityvehicles.api.event.VehicleDespawnEvent.DespawnReason.RETURNED_TO_GARAGE, true);
                    transferTitleInternal(ov, UUID.fromString(a.lessorUuid));
                }
                closeAgreement(a, VehicleAgreement.Status.DEFAULTED, "Missed " + a.missedPayments + " payments; title repossessed");
                notifyBoth(a, "<red>⚠ Finance contract #" + a.shortId() + " (" + a.plate + ") DEFAULTED — title returned to seller.");
            }
        } else {
            persist(a);
            Player online = lessee.getPlayer();
            if (online != null) {
                online.sendMessage(MM.deserialize("<yellow>⚠ Missed payment (" + a.missedPayments + "/" + a.gracePeriods
                        + ") on contract #" + a.shortId() + " (" + a.plate + ")."));
            }
        }
    }

    /** Pure testable escrow settlement calculation: returns {toLessor, refundToLessee}. */
    public static double[] computeEscrowSettlement(double escrowHeld, double startHp, double endHp, double damageRatePerHp, boolean forfeitAll) {
        double held = Math.max(0.0, escrowHeld);
        if (forfeitAll) return new double[]{held, 0.0};
        double hpLost = Math.max(0.0, startHp - endHp);
        double damageCharge = Math.min(held, Math.round(hpLost * Math.max(0.0, damageRatePerHp) * 100.0) / 100.0);
        double refund = Math.max(0.0, Math.round((held - damageCharge) * 100.0) / 100.0);
        return new double[]{damageCharge, refund};
    }

    private void settleUseAgreement(VehicleAgreement a, VehicleAgreement.Status finalStatus, String reason, boolean forfeitDeposit) {
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(UUID.fromString(a.vehicleUuid)).orElse(null);
        UUID lesseeId = UUID.fromString(a.lesseeUuid);
        UUID lessorId = UUID.fromString(a.lessorUuid);
        OfflinePlayer lessee = Bukkit.getOfflinePlayer(lesseeId);
        OfflinePlayer lessor = Bukkit.getOfflinePlayer(lessorId);

        if (ov != null) {
            returnTrunkItemsSafe(ov, lesseeId, "Contract #" + a.shortId() + " ended");
            vehicleManager.forceDespawnVehicle(ov.getVehicleUuid(),
                    com.cityvehicles.api.event.VehicleDespawnEvent.DespawnReason.RETURNED_TO_GARAGE, true);
            ov.rekey();
            vehicleManager.saveOwnedVehicle(ov);
        }
        double endHp = ov != null ? ov.getCurrentHealth() : a.startHealth;
        double[] split = computeEscrowSettlement(a.escrowHeld, a.startHealth, endHp, a.damageRatePerHp, forfeitDeposit);
        if (split[0] > 0.0) {
            creditLessor(lessor, ov, split[0], "Deposit deduction #" + a.shortId(), PaymentKind.DEPOSIT_DEDUCTION);
        }
        boolean refundOk = true;
        if (split[1] > 0.0) {
            refundOk = economy.deposit(lessee, split[1]);
            if (!refundOk && logger != null) {
                logger.warning(String.format(
                        "Failed to refund escrow %.2f to lessee %s for contract #%s — retaining on agreement for admin payout!",
                        split[1], lesseeId, a.shortId()));
            }
        }
        // Retain unpaid escrow refund on the agreement record so nothing silently vanishes
        a.escrowHeld = refundOk ? 0.0 : split[1];

        closeAgreement(a, finalStatus, reason + String.format(" (escrow -> lessor %.2f, lessee %.2f)", split[0], split[1]));
        notifyBoth(a, "<aqua>📄 Contract #" + a.shortId() + " (" + com.cityvehicles.message.MessageService.escape(a.plate) + ") " + finalStatus.name() + ": "
                + com.cityvehicles.message.MessageService.escape(reason)
                + (split[1] > 0.0 ? " | Deposit refunded: <green>" + economy.format(split[1]) + "</green>" : "")
                + (split[0] > 0.0 ? " | Damage/forfeit to owner: <gold>" + economy.format(split[0]) + "</gold>" : ""));
    }

    private void closeAgreement(VehicleAgreement a, VehicleAgreement.Status status, String reason) {
        a.status = status;
        a.closedAt = System.currentTimeMillis();
        a.closeReason = reason;
        if (a.vehicleUuid != null) {
            activeByVehicle.remove(UUID.fromString(a.vehicleUuid));
        }
        persist(a);
        if (auditLog != null) {
            OwnedVehicle ov = a.vehicleUuid != null ? vehicleManager.getOwnedVehicle(UUID.fromString(a.vehicleUuid)).orElse(null) : null;
            auditLog.log("SYSTEM", "CONTRACT_" + status.name(), ov, "id=" + a.shortId() + " " + reason);
        }
    }

    private void transferTitleInternal(OwnedVehicle ov, UUID newOwner) {
        Garage oldG = vehicleManager.getGarage(ov.getGarageName()).orElse(null);
        if (oldG != null) {
            oldG.getVehicleUuids().remove(ov.getVehicleUuid());
            database.queueSaveGarage(oldG);
        }
        Garage nextG = vehicleManager.getOrCreatePersonalGarage(newOwner, newOwner.toString());
        ov.resetForNewOwner(newOwner);
        ov.setGarageName(nextG.getName());
        nextG.getVehicleUuids().add(ov.getVehicleUuid());
        database.queueSaveGarage(nextG);
        vehicleManager.saveOwnedVehicle(ov);
    }

    private void returnTrunkItemsSafe(OwnedVehicle ov, UUID recipient, String reason) {
        ActiveVehicle active = vehicleManager.getActiveVehicle(ov.getVehicleUuid()).orElse(null);
        if (active != null) active.syncTrunkToOwnedVehicle();
        ItemStack[] contents = ov.getTrunkContents();
        if (contents == null) return;
        boolean any = false;
        for (ItemStack it : contents) {
            if (it != null && !it.getType().isAir()) { any = true; break; }
        }
        if (!any) return;
        ov.setTrunkContents(new ItemStack[contents.length]);
        if (active != null && active.getTrunkInventory() != null) {
            active.getTrunkInventory().clear();
        }
        vehicleManager.deliverItemsOrQueue(recipient, contents, reason);
    }

    public enum PayoutTarget { CORP, TREASURY, PLAYER }

    public enum PaymentKind {
        RENTAL_UPFRONT,
        LEASE_UPFRONT,
        LEASE_INSTALLMENT,
        FINANCE_UPFRONT,
        FINANCE_PAYMENT,
        DEPOSIT_DEDUCTION
    }

    /** Pure testable routing decision: corp garage > CityTaxes treasury (when opted in) > player lessor. */
    public static PayoutTarget resolvePayoutTarget(
            String garageName,
            boolean corpAvailable,
            boolean routeRentalsToTreasury,
            boolean taxesAvailable
    ) {
        return resolvePayoutTarget(garageName, corpAvailable, routeRentalsToTreasury, taxesAvailable, PaymentKind.RENTAL_UPFRONT);
    }

    /**
     * Pure testable routing decision respecting {@link PaymentKind}:
     * {@code route-rentals-to-treasury} only redirects {@link PaymentKind#RENTAL_UPFRONT} payments,
     * never lease installments, finance payments, or damage/deposit deductions.
     */
    public static PayoutTarget resolvePayoutTarget(
            String garageName,
            boolean corpAvailable,
            boolean routeRentalsToTreasury,
            boolean taxesAvailable,
            PaymentKind kind
    ) {
        if (garageName != null && garageName.toLowerCase(java.util.Locale.ROOT).startsWith("corp:") && corpAvailable) {
            return PayoutTarget.CORP;
        }
        if (routeRentalsToTreasury && taxesAvailable && kind == PaymentKind.RENTAL_UPFRONT) {
            return PayoutTarget.TREASURY;
        }
        return PayoutTarget.PLAYER;
    }

    private void creditLessor(OfflinePlayer lessor, OwnedVehicle ov, double amount, String reason, PaymentKind kind) {
        FileConfiguration cfg = configSupplier != null ? configSupplier.get() : null;
        boolean routeTreasury = cfg != null && cfg.getBoolean("integrations.citytaxes.route-rentals-to-treasury", false);
        String gName = ov != null ? ov.getGarageName() : null;
        PayoutTarget target = resolvePayoutTarget(
                gName,
                corpBridge != null,
                routeTreasury,
                taxesBridge != null && taxesBridge.isAvailable(),
                kind
        );
        if (target == PayoutTarget.CORP && gName != null) {
            String corp = gName.substring(5).trim();
            if (corpBridge.depositToCorporation(corp, lessor, amount, reason)) return;
            if (logger != null) {
                logger.warning("CityCorp deposit failed for corp=" + corp + " amount=" + amount + " reason=" + reason + "; falling back to player lessor.");
            }
        } else if (target == PayoutTarget.TREASURY) {
            if (taxesBridge.depositToTreasury(lessor, amount, reason)) return;
            if (logger != null) {
                logger.warning("CityTaxes treasury deposit failed for amount=" + amount + " reason=" + reason + "; falling back to player lessor.");
            }
        }
        com.cityvehicles.economy.Payments.depositOrLog(
                economy.deposit(lessor, amount),
                logger,
                "creditLessor lessor=" + lessor.getUniqueId() + " amount=" + amount + " reason=" + reason);
    }

    private void notifyBoth(VehicleAgreement a, String msg) {
        Player p1 = Bukkit.getPlayer(UUID.fromString(a.lessorUuid));
        Player p2 = Bukkit.getPlayer(UUID.fromString(a.lesseeUuid));
        if (p1 != null) p1.sendMessage(MM.deserialize(msg));
        if (p2 != null) p2.sendMessage(MM.deserialize(msg));
    }

    private VehicleAgreement findActiveByQuery(UUID actorId, String plateOrId) {
        if (plateOrId == null) return null;
        String q = plateOrId.trim();
        String aid = actorId.toString();
        for (VehicleAgreement a : activeByVehicle.values()) {
            if (!a.isActive()) continue;
            if (!aid.equals(a.lessorUuid) && !aid.equals(a.lesseeUuid)) continue;
            if (q.equalsIgnoreCase(a.plate) || q.equalsIgnoreCase(a.id) || q.equalsIgnoreCase(a.shortId())) {
                return a;
            }
        }
        return null;
    }

    public static String formatTimeRemaining(long endsAtMs, long nowMs) {
        long secs = Math.max(0L, (endsAtMs - nowMs) / 1000L);
        long mins = secs / 60L;
        if (mins >= 1440L) return (mins / 1440L) + "d" + ((mins % 1440L) / 60L) + "h";
        if (mins >= 60L) return (mins / 60L) + "h" + (mins % 60L) + "m";
        return mins > 0L ? mins + "m" : secs + "s";
    }
}
