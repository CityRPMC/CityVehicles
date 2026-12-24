package com.cityvehicles.transfer;

import com.cityvehicles.api.event.VehicleDespawnEvent;
import com.cityvehicles.audit.AuditLog;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.permission.VehicleAccessPolicy;
import com.cityvehicles.storage.DatabaseManager;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Manages permanent title transfers ({@code /v transfer}) and timed rental/loan transfers
 * ({@code /v temptransfer}) with recipient confirmation, anti bait-and-switch fingerprinting,
 * non-transferability while lended, owner recall, lessee early return, and bound Smart Key issuance.
 */
public class TransferManager implements VehicleAccessPolicy {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Pattern DURATION_PATTERN = Pattern.compile("^\\s*(\\d+)\\s*(mo|months?|w|wk|wks|weeks?|d|days?|h|hr|hrs|hours?|m|min|mins|minutes?)\\s*$");

    public record PendingTransferOffer(
            UUID senderUuid,
            UUID recipientUuid,
            UUID vehicleUuid,
            String plate,
            String templateName,
            boolean temporary,
            long durationMs,
            String fingerprint,
            long expiresAtMs
    ) {}

    private final VehicleManager vehicleManager;
    private final VehicleItemManager itemManager;
    private final DatabaseManager database;
    private final AuditLog auditLog;
    private final Supplier<FileConfiguration> configSupplier;
    private final Logger logger;

    private MessageService messageService;
    private Predicate<UUID> forSaleCheck = uuid -> false;

    private final Map<String, TempTransfer> byId = new ConcurrentHashMap<>();
    private final Map<UUID, TempTransfer> activeByVehicle = new ConcurrentHashMap<>();
    private final Map<UUID, PendingTransferOffer> pendingByRecipient = new ConcurrentHashMap<>();

    public TransferManager(
            VehicleManager vehicleManager,
            VehicleItemManager itemManager,
            DatabaseManager database,
            AuditLog auditLog,
            Supplier<FileConfiguration> configSupplier,
            Logger logger
    ) {
        this.vehicleManager = vehicleManager;
        this.itemManager = itemManager;
        this.database = database;
        this.auditLog = auditLog;
        this.configSupplier = configSupplier;
        this.logger = logger;
    }

    public void setMessageService(MessageService messageService) {
        this.messageService = messageService;
    }

    public void setForSaleCheck(Predicate<UUID> forSaleCheck) {
        this.forSaleCheck = forSaleCheck != null ? forSaleCheck : uuid -> false;
    }

    public void load() {
        byId.clear();
        activeByVehicle.clear();
        pendingByRecipient.clear();
        try {
            for (String json : database.loadAgreementJson()) {
                // Skip legacy contract JSON documents that lack "endsAtMs" / "ownerUuid"
                if (json == null || !json.contains("\"ownerUuid\"") || !json.contains("\"endsAtMs\"")) continue;
                TempTransfer t = GSON.fromJson(json, TempTransfer.class);
                if (t == null || t.id == null || t.vehicleUuid == null || t.status == null) continue;
                byId.put(t.id, t);
                if (t.isActive()) {
                    activeByVehicle.put(UUID.fromString(t.vehicleUuid), t);
                }
            }
        } catch (Exception e) {
            if (logger != null) logger.warning("Failed to load temp transfers: " + e.getMessage());
        }
    }

    private void persist(TempTransfer t) {
        if (t == null || t.id == null || t.vehicleUuid == null) return;
        byId.put(t.id, t);
        database.upsertAgreementAsync(t.id, UUID.fromString(t.vehicleUuid), t.status.name(), GSON.toJson(t));
    }

    /**
     * Pure testable duration parser supporting {@code m/min/mins}, {@code h/hr/hrs}, {@code d/day/days},
     * {@code w/wk/weeks}, and {@code mo/month/months} (30 days). Returns {@code -1L} on invalid input.
     */
    public static long parseDurationMs(String raw) {
        if (raw == null || raw.isBlank()) return -1L;
        Matcher m = DURATION_PATTERN.matcher(raw.toLowerCase(Locale.ROOT));
        if (!m.matches()) return -1L;
        long amount;
        try {
            amount = Long.parseLong(m.group(1));
        } catch (NumberFormatException e) {
            return -1L;
        }
        if (amount <= 0L) return -1L;
        String unit = m.group(2);
        long unitMs = switch (unit) {
            case "m", "min", "mins", "minute", "minutes" -> 60_000L;
            case "h", "hr", "hrs", "hour", "hours" -> 3_600_000L;
            case "d", "day", "days" -> 86_400_000L;
            case "w", "wk", "wks", "week", "weeks" -> 7L * 86_400_000L;
            case "mo", "month", "months" -> 30L * 86_400_000L;
            default -> -1L;
        };
        if (unitMs <= 0L) return -1L;
        try {
            return Math.multiplyExact(amount, unitMs);
        } catch (ArithmeticException e) {
            return -1L;
        }
    }

    public static String computeFingerprint(OwnedVehicle ov) {
        if (ov == null) return "";
        return String.format(Locale.ROOT, "%s|%s|%.1f|%.1f|%.1f|%.1f|%.1f|%s",
                ov.getTemplateId(), ov.getLicensePlate(),
                ov.getCurrentHealth(), ov.getSpeedBonus(), ov.getAccelerationBonus(),
                ov.getFuelTankBonus(), ov.getTurningBonus(), ov.getOwnerUuid());
    }

    public static String formatTimeRemaining(long endsAtMs, long nowMs) {
        long secs = Math.max(0L, (endsAtMs - nowMs) / 1000L);
        long mins = secs / 60L;
        if (mins >= 1440L) return (mins / 1440L) + "d" + ((mins % 1440L) / 60L) + "h";
        if (mins >= 60L) return (mins / 60L) + "h" + (mins % 60L) + "m";
        return mins > 0L ? mins + "m" : secs + "s";
    }

    @Override
    public Boolean overrideAccess(Player player, OwnedVehicle vehicle, GaragePermission permission) {
        if (player == null || vehicle == null) return null;
        if (CityPermissions.isAdmin(player)) return null;
        TempTransfer active = activeByVehicle.get(vehicle.getVehicleUuid());
        if (active == null || !active.isActive()) return null;

        // Rental rules: cannot delete, transfer, sell, rename, upgrade, or tune while lended
        if (permission == GaragePermission.DELETE
                || permission == GaragePermission.TRANSFER_VEHICLE
                || permission == GaragePermission.UPGRADE
                || permission == GaragePermission.TUNE
                || permission == GaragePermission.VEHICLE_RENAME) {
            return Boolean.FALSE;
        }
        boolean isLessee = player.getUniqueId().toString().equals(active.lesseeUuid);
        if (isLessee) {
            return permission == GaragePermission.RIDE
                    || permission == GaragePermission.LOCK
                    || permission == GaragePermission.SPAWN
                    || permission == GaragePermission.REMOVE
                    || permission == GaragePermission.REPAIR
                    || permission == GaragePermission.OPEN_TRUNK;
        }
        // Owner uses /v recall to take it back rather than silently taking over mid-rental
        return Boolean.FALSE;
    }

    @Override
    public Boolean overrideDrive(Player player, OwnedVehicle vehicle) {
        if (player == null || vehicle == null) return null;
        if (CityPermissions.isAdmin(player)) return null;
        TempTransfer active = activeByVehicle.get(vehicle.getVehicleUuid());
        if (active == null || !active.isActive()) return null;
        return player.getUniqueId().toString().equals(active.lesseeUuid);
    }

    @Override
    public boolean isTitleLocked(OwnedVehicle vehicle) {
        if (vehicle == null) return false;
        TempTransfer active = activeByVehicle.get(vehicle.getVehicleUuid());
        return active != null && active.isActive();
    }

    @Override
    public String describeLock(OwnedVehicle vehicle) {
        TempTransfer active = vehicle != null ? activeByVehicle.get(vehicle.getVehicleUuid()) : null;
        if (active == null || !active.isActive()) return "Vehicle is not currently lended.";
        return "Vehicle is lended out (rental #" + active.shortId() + ", "
                + formatTimeRemaining(active.endsAtMs, System.currentTimeMillis()) + " left). Owner must /v recall or wait for return.";
    }

    public Optional<TempTransfer> getActiveForVehicle(UUID vehicleUuid) {
        if (vehicleUuid == null) return Optional.empty();
        TempTransfer t = activeByVehicle.get(vehicleUuid);
        return (t != null && t.isActive()) ? Optional.of(t) : Optional.empty();
    }

    public List<TempTransfer> getActiveForPlayer(UUID playerUuid) {
        if (playerUuid == null) return List.of();
        String uid = playerUuid.toString();
        List<TempTransfer> out = new ArrayList<>();
        for (TempTransfer t : activeByVehicle.values()) {
            if (t.isActive() && (uid.equals(t.ownerUuid) || uid.equals(t.lesseeUuid))) {
                out.add(t);
            }
        }
        return out;
    }

    public Collection<TempTransfer> getActiveTransfers() {
        return Collections.unmodifiableCollection(activeByVehicle.values());
    }

    public boolean hasPendingOffer(UUID recipientUuid) {
        return getPendingOffer(recipientUuid).isPresent();
    }

    public Optional<PendingTransferOffer> getPendingOffer(UUID recipientUuid) {
        if (recipientUuid == null) return Optional.empty();
        PendingTransferOffer offer = pendingByRecipient.get(recipientUuid);
        if (offer == null) return Optional.empty();
        if (System.currentTimeMillis() > offer.expiresAtMs()) {
            pendingByRecipient.remove(recipientUuid);
            return Optional.empty();
        }
        return Optional.of(offer);
    }

    public void cleanupPlayer(UUID playerUuid) {
        if (playerUuid == null) return;
        pendingByRecipient.remove(playerUuid);
        pendingByRecipient.entrySet().removeIf(e -> playerUuid.equals(e.getValue().senderUuid()));
    }

    public void cancelPendingOffersForVehicle(UUID vehicleUuid) {
        if (vehicleUuid == null) return;
        pendingByRecipient.entrySet().removeIf(e -> vehicleUuid.equals(e.getValue().vehicleUuid()));
    }

    public boolean offerTransfer(Player sender, Player recipient, OwnedVehicle ov) {
        return sendOffer(sender, recipient, ov, false, 0L);
    }

    public boolean offerTempTransfer(Player sender, Player recipient, OwnedVehicle ov, long durationMs) {
        if (durationMs <= 0L) {
            sender.sendMessage(MM.deserialize("<red>Invalid duration! Examples: <yellow>30m</yellow>, <yellow>12h</yellow>, <yellow>7d</yellow>, <yellow>2w</yellow>, <yellow>1mo</yellow>."));
            return false;
        }
        return sendOffer(sender, recipient, ov, true, durationMs);
    }

    private boolean sendOffer(Player sender, Player recipient, OwnedVehicle ov, boolean temporary, long durationMs) {
        if (sender == null || recipient == null || ov == null) return false;
        if (sender.getUniqueId().equals(recipient.getUniqueId())) {
            sender.sendMessage(MM.deserialize("<red>You cannot transfer a vehicle to yourself."));
            return false;
        }
        if (!sender.getUniqueId().equals(ov.getOwnerUuid()) && !CityPermissions.isAdmin(sender)) {
            sender.sendMessage(MM.deserialize("<red>Only the vehicle owner can transfer this vehicle."));
            return false;
        }
        if (isTitleLocked(ov)) {
            sender.sendMessage(MM.deserialize("<red>" + MessageService.escape(describeLock(ov))));
            return false;
        }
        if (ov.isImpounded()) {
            sender.sendMessage(MM.deserialize("<red>Cannot transfer an impounded vehicle."));
            return false;
        }
        if (forSaleCheck.test(ov.getVehicleUuid())) {
            sender.sendMessage(MM.deserialize("<red>Cancel the For-Sale listing (<white>/v forsale cancel</white>) before transferring."));
            return false;
        }
        VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);
        String tplName = ov.getCustomName() != null ? ov.getCustomName() : (tpl != null ? tpl.displayName() : ov.getTemplateId());
        long timeoutSec = configSupplier.get() != null ? Math.max(15L, configSupplier.get().getLong("transfers.offer-timeout-seconds", 60L)) : 60L;
        PendingTransferOffer offer = new PendingTransferOffer(
                sender.getUniqueId(),
                recipient.getUniqueId(),
                ov.getVehicleUuid(),
                ov.getLicensePlate(),
                tplName,
                temporary,
                durationMs,
                computeFingerprint(ov),
                System.currentTimeMillis() + timeoutSec * 1000L
        );
        pendingByRecipient.put(recipient.getUniqueId(), offer);

        String durText = temporary ? " for <gold>" + formatTimeRemaining(System.currentTimeMillis() + durationMs, System.currentTimeMillis()) + "</gold>" : " <gold>(permanent title transfer)</gold>";
        sender.sendMessage(MM.deserialize("<green>🔑 Sent " + (temporary ? "temp transfer" : "transfer")
                + " offer for <gold>" + MessageService.escape(tplName) + "</gold> (<white>" + MessageService.escape(ov.getLicensePlate())
                + "</white>) to <white>" + MessageService.escape(recipient.getName()) + "</white>" + durText + "."));
        recipient.sendMessage(MM.deserialize("<aqua>🔑 <white>" + MessageService.escape(sender.getName())
                + "</white> offered to " + (temporary ? "lend" : "transfer") + " <gold>" + MessageService.escape(tplName)
                + "</gold> (<white>" + MessageService.escape(ov.getLicensePlate()) + "</white>)" + durText + ". "
                + MessageService.acceptDeclineButtons("/cv accept", "/cv decline",
                        "<green>Accept vehicle transfer", "<red>Decline transfer offer")
                + " <gray>(" + timeoutSec + "s)"));
        return true;
    }

    public boolean acceptPendingOffer(Player recipient) {
        if (recipient == null) return false;
        PendingTransferOffer offer = pendingByRecipient.remove(recipient.getUniqueId());
        long now = System.currentTimeMillis();
        if (offer == null || now > offer.expiresAtMs()) {
            recipient.sendMessage(MM.deserialize("<gray>No pending vehicle transfer offer to accept."));
            return false;
        }
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(offer.vehicleUuid()).orElse(null);
        if (ov == null || ov.isImpounded() || isTitleLocked(ov) || forSaleCheck.test(ov.getVehicleUuid())) {
            recipient.sendMessage(MM.deserialize("<red>That vehicle is no longer eligible for transfer."));
            return false;
        }
        if (ov.getOwnerUuid() == null || !offer.senderUuid().equals(ov.getOwnerUuid())) {
            recipient.sendMessage(MM.deserialize("<red>That offer expired — the sender no longer owns this vehicle."));
            return false;
        }
        if (!offer.fingerprint().equals(computeFingerprint(ov))) {
            recipient.sendMessage(MM.deserialize("<red>⚠ Transfer cancelled: the vehicle changed after the offer was sent."));
            return false;
        }

        VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);
        if (!offer.temporary()) {
            int limit = CityPermissions.resolveGarageVehicleLimit(recipient,
                    configSupplier.get() != null ? configSupplier.get().getInt("limits.default-garage-vehicles", 10) : 10);
            long owned = vehicleManager.countOwnedVehicles(recipient.getUniqueId());
            if (owned >= limit) {
                recipient.sendMessage(MM.deserialize("<red>Your garage is full (<yellow>" + owned + "/" + limit + "</yellow>)."));
                return false;
            }
            UUID oldOwner = ov.getOwnerUuid();
            returnTrunkItemsSafe(ov, oldOwner, "Vehicle transferred to " + recipient.getName());
            vehicleManager.forceDespawnVehicle(ov.getVehicleUuid(), VehicleDespawnEvent.DespawnReason.RETURNED_TO_GARAGE, true);
            transferTitleInternal(ov, recipient.getUniqueId());
            cancelPendingOffersForVehicle(ov.getVehicleUuid());
            if (itemManager != null) {
                VehicleItemManager.giveItemOrDrop(recipient, itemManager.createUnifiedKey(tpl, ov));
            }
            if (auditLog != null) {
                auditLog.log(recipient, "VEHICLE_TRANSFER", ov, "from=" + oldOwner + " to=" + recipient.getUniqueId());
            }
            recipient.playSound(recipient.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.9f, 1.25f);
            MessageService.sendOrFallback(messageService, recipient, "transfer-accepted",
                    Map.of("plate", ov.getLicensePlate() != null ? ov.getLicensePlate() : ov.getTemplateId(), "name", offer.templateName()),
                    "<green>🔑 Accepted permanent transfer of <gold>%name%</gold> (<white>%plate%</white>)! Smart Key added to your inventory.");
            Player senderOnline = Bukkit.getPlayer(offer.senderUuid());
            if (senderOnline != null) {
                senderOnline.sendMessage(MM.deserialize("<green>✔ Transferred <gold>" + MessageService.escape(offer.templateName())
                        + "</gold> (<white>" + MessageService.escape(ov.getLicensePlate()) + "</white>) to <white>"
                        + MessageService.escape(recipient.getName()) + "</white>."));
            }
            return true;
        }

        // Temporary transfer (rental): owner keeps title, lessee gets Smart Key & exclusive access
        cancelPendingOffersForVehicle(ov.getVehicleUuid());
        ov.rekey();
        vehicleManager.saveOwnedVehicle(ov);

        TempTransfer t = new TempTransfer();
        t.id = UUID.randomUUID().toString();
        t.vehicleUuid = ov.getVehicleUuid().toString();
        t.ownerUuid = offer.senderUuid().toString();
        t.lesseeUuid = recipient.getUniqueId().toString();
        t.plate = ov.getLicensePlate();
        t.templateId = ov.getTemplateId();
        t.startedAtMs = now;
        t.endsAtMs = now + offer.durationMs();
        t.status = TempTransfer.Status.ACTIVE;

        activeByVehicle.put(ov.getVehicleUuid(), t);
        persist(t);
        if (itemManager != null) {
            VehicleItemManager.giveItemOrDrop(recipient, itemManager.createUnifiedKey(tpl, ov));
        }
        if (auditLog != null) {
            auditLog.log(recipient, "TEMP_TRANSFER_START", ov, "id=" + t.shortId() + " owner=" + t.ownerUuid + " durMs=" + offer.durationMs());
        }
        recipient.playSound(recipient.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.9f, 1.3f);
        MessageService.sendOrFallback(messageService, recipient, "temptransfer-accepted",
                Map.of("plate", ov.getLicensePlate() != null ? ov.getLicensePlate() : ov.getTemplateId(),
                        "name", offer.templateName(),
                        "time", formatTimeRemaining(t.endsAtMs, now)),
                "<green>🔑 Borrowed <gold>%name%</gold> (<white>%plate%</white>) for <aqua>%time%</aqua>! Smart Key issued.");
        Player senderOnline = Bukkit.getPlayer(offer.senderUuid());
        if (senderOnline != null) {
            senderOnline.sendMessage(MM.deserialize("<green>✔ <white>" + MessageService.escape(recipient.getName())
                    + "</white> accepted temp transfer of <gold>" + MessageService.escape(offer.templateName())
                    + "</gold> (" + formatTimeRemaining(t.endsAtMs, now) + "). Use <white>/v recall " + t.plate + "</white> anytime."));
        }
        return true;
    }

    public boolean declinePendingOffer(Player recipient) {
        if (recipient == null) return false;
        PendingTransferOffer offer = pendingByRecipient.remove(recipient.getUniqueId());
        if (offer == null) return false;
        recipient.sendMessage(MM.deserialize("<yellow>✖ Declined transfer offer for " + MessageService.escape(offer.templateName()) + "."));
        Player senderOnline = Bukkit.getPlayer(offer.senderUuid());
        if (senderOnline != null) {
            senderOnline.sendMessage(MM.deserialize("<yellow>" + MessageService.escape(recipient.getName())
                    + " declined your transfer offer for " + MessageService.escape(offer.templateName()) + "."));
        }
        return true;
    }

    /** Original owner recalls a temporarily transferred vehicle anytime. */
    public boolean recallVehicle(Player owner, String plateOrId) {
        if (owner == null) return false;
        TempTransfer t = findActiveByQuery(owner.getUniqueId(), plateOrId, true, CityPermissions.isAdmin(owner));
        if (t == null) {
            owner.sendMessage(MM.deserialize("<red>No lended vehicle found matching '<white>" + MessageService.escape(plateOrId) + "</white>'."));
            return false;
        }
        endTempTransfer(t, TempTransfer.Status.RECALLED, "Recalled by owner");
        return true;
    }

    /** Lessee returns a temporarily transferred vehicle early to the owner. */
    public boolean returnVehicle(Player lessee, String plateOrId) {
        if (lessee == null) return false;
        TempTransfer t = findActiveByQuery(lessee.getUniqueId(), plateOrId, false, false);
        if (t == null) {
            lessee.sendMessage(MM.deserialize("<red>No borrowed vehicle found matching '<white>" + MessageService.escape(plateOrId) + "</white>'."));
            return false;
        }
        endTempTransfer(t, TempTransfer.Status.RETURNED, "Returned early by lessee");
        return true;
    }

    public void tick(long nowMs) {
        if (activeByVehicle.isEmpty()) return;
        for (TempTransfer t : new ArrayList<>(activeByVehicle.values())) {
            if (!t.isActive()) continue;
            long rem = t.endsAtMs - nowMs;
            if (rem <= 0L) {
                endTempTransfer(t, TempTransfer.Status.EXPIRED, "Rental time expired");
                continue;
            }
            Player lessee = Bukkit.getServer() != null ? Bukkit.getPlayer(UUID.fromString(t.lesseeUuid)) : null;
            if (lessee != null) {
                if (rem <= 60_000L && !t.warned1Min) {
                    t.warned1Min = true;
                    lessee.sendMessage(MM.deserialize("<red>⏱ Borrowed vehicle <white>" + MessageService.escape(t.plate) + "</white> returns to owner in 1 minute!"));
                } else if (rem <= 300_000L && !t.warned5Min) {
                    t.warned5Min = true;
                    lessee.sendMessage(MM.deserialize("<yellow>⏱ Borrowed vehicle <white>" + MessageService.escape(t.plate) + "</white> returns to owner in 5 minutes."));
                }
            }
        }
    }

    private void endTempTransfer(TempTransfer t, TempTransfer.Status finalStatus, String reason) {
        UUID vehicleUuid = UUID.fromString(t.vehicleUuid);
        UUID lesseeId = UUID.fromString(t.lesseeUuid);
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(vehicleUuid).orElse(null);
        if (ov != null) {
            returnTrunkItemsSafe(ov, lesseeId, "Rental ended: " + reason);
            vehicleManager.forceDespawnVehicle(vehicleUuid, VehicleDespawnEvent.DespawnReason.RETURNED_TO_GARAGE, true);
            ov.rekey();
            vehicleManager.saveOwnedVehicle(ov);
        }
        t.status = finalStatus;
        t.closedAtMs = System.currentTimeMillis();
        t.closeReason = reason;
        activeByVehicle.remove(vehicleUuid);
        persist(t);
        if (auditLog != null) {
            auditLog.log("SYSTEM", "TEMP_TRANSFER_" + finalStatus.name(), ov, "id=" + t.shortId() + " " + reason);
        }
        if (Bukkit.getServer() != null) {
            String msg = "<aqua>🔑 Rental #" + t.shortId() + " (<white>" + MessageService.escape(t.plate) + "</white>) "
                    + finalStatus.name() + ": " + MessageService.escape(reason) + ". Previous Smart Key invalidated.";
            Player owner = Bukkit.getPlayer(UUID.fromString(t.ownerUuid));
            Player lessee = Bukkit.getPlayer(lesseeId);
            if (owner != null) owner.sendMessage(MM.deserialize(msg));
            if (lessee != null) lessee.sendMessage(MM.deserialize(msg));
        }
    }

    public void transferTitleInternal(OwnedVehicle ov, UUID newOwner) {
        Garage oldG = vehicleManager.getGarage(ov.getGarageName()).orElse(null);
        if (oldG != null) {
            oldG.getVehicleUuids().remove(ov.getVehicleUuid());
            database.queueSaveGarage(oldG);
        }
        Garage nextG = vehicleManager.getOrCreatePersonalGarage(newOwner);
        ov.resetForNewOwner(newOwner);
        ov.setGarageName(nextG.getName());
        nextG.getVehicleUuids().add(ov.getVehicleUuid());
        database.queueSaveGarage(nextG);
        vehicleManager.saveOwnedVehicle(ov);
    }

    public void returnTrunkItemsSafe(OwnedVehicle ov, UUID recipient, String reason) {
        ActiveVehicle active = vehicleManager.getActiveVehicle(ov.getVehicleUuid()).orElse(null);
        if (active != null) active.closeAndSyncTrunk();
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

    private TempTransfer findActiveByQuery(UUID actorId, String plateOrId, boolean asOwner, boolean isAdmin) {
        String aid = actorId.toString();
        String q = plateOrId != null ? plateOrId.trim() : "";
        for (TempTransfer t : activeByVehicle.values()) {
            if (!t.isActive()) continue;
            boolean roleOk = isAdmin || (asOwner ? aid.equals(t.ownerUuid) : aid.equals(t.lesseeUuid));
            if (!roleOk) continue;
            if (q.isEmpty() || q.equalsIgnoreCase(t.plate) || q.equalsIgnoreCase(t.id) || q.equalsIgnoreCase(t.shortId())) {
                return t;
            }
        }
        return null;
    }
}
