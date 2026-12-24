package com.cityvehicles.command;

import com.cityvehicles.CityVehiclesPlugin;
import com.cityvehicles.audit.AuditLog;
import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.enforcement.EnforcementManager;
import com.cityvehicles.enforcement.TicketManager;
import com.cityvehicles.integration.CityPoliceBridge;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.LicensePlateStyle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.showroom.ShowroomListingManager;
import com.cityvehicles.storage.DatabaseManager.TicketRow;
import com.cityvehicles.transfer.TempTransfer;
import com.cityvehicles.transfer.TransferManager;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Police enforcement commands extracted cleanly from {@link CityCommands}:
 * physical Nexo wheel clamps, manual citations synced to {@code CityPolice},
 * impound &amp; configurable tow dropoff reward, clean DMV plate lookup,
 * cruiser speed radar, and prisoner load/unload transport.
 */
public final class PoliceCommands {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    static final List<String> PRESET_REASONS = List.of(
            "illegal_parking", "speeding", "reckless_driving",
            "expired_registration", "no_insurance", "blocking_road"
    );

    private final CityCommands parent;
    private final CityVehiclesPlugin plugin;
    private final VehicleManager vehicleManager;
    private final VehicleItemManager itemManager;
    private final EconomyBridge economy;

    private EnforcementManager enforcementManager;
    private TicketManager ticketManager;
    private AuditLog auditLog;
    private TransferManager transferManager;
    private ShowroomListingManager showroomListingManager;
    private MessageService messageService;

    PoliceCommands(
            CityCommands parent,
            CityVehiclesPlugin plugin,
            VehicleManager vehicleManager,
            VehicleItemManager itemManager,
            EconomyBridge economy
    ) {
        this.parent = parent;
        this.plugin = plugin;
        this.vehicleManager = vehicleManager;
        this.itemManager = itemManager;
        this.economy = economy;
    }

    void setServices(
            EnforcementManager enforcementManager,
            TicketManager ticketManager,
            AuditLog auditLog,
            TransferManager transferManager,
            ShowroomListingManager showroomListingManager,
            MessageService messageService
    ) {
        this.enforcementManager = enforcementManager;
        this.ticketManager = ticketManager;
        this.auditLog = auditLog;
        this.transferManager = transferManager;
        this.showroomListingManager = showroomListingManager;
        this.messageService = messageService;
    }

    void handleClamp(Player player) {
        if (!CityPermissions.hasPoliceAction(player, CityPermissions.POLICE_CLAMP)) {
            player.sendMessage(MM.deserialize("<red>Only police officers can apply or remove wheel clamps."));
            return;
        }
        ActiveVehicle target = parent.findNearestAnyVehicle(player, 6.0);
        if (target == null) {
            player.sendMessage(MM.deserialize("<yellow>Stand within 6 blocks of a vehicle to apply or remove a wheel clamp."));
            return;
        }
        OwnedVehicle ov = target.getOwnedVehicle();
        String plate = ov.getLicensePlate() != null ? ov.getLicensePlate() : ov.getTemplateId();
        String nexoId = plugin.getConfig().getString("enforcement.wheel-clamp.nexo-item-id", "wheel_clamp");
        boolean requireItem = plugin.getConfig().getBoolean("enforcement.wheel-clamp.require-physical-item", true);
        boolean returnItem = plugin.getConfig().getBoolean("enforcement.wheel-clamp.return-item-on-unclamp", true);

        if (!ov.isWheelClamped()) {
            if (requireItem && !CityPermissions.isAdmin(player)) {
                ItemStack consumed = itemManager.findAndConsumeWheelClamp(player, nexoId);
                if (consumed == null) {
                    MessageService.sendOrFallback(messageService, player, "clamp-item-required",
                            Map.of("id", nexoId),
                            "<red>🔒 You must hold a crafted <gold>Wheel Clamp</gold> (<gray>nexo:%id%</gray>) to clamp a vehicle.");
                    return;
                }
            }
            vehicleManager.setWheelClamped(ov, true);
            if (auditLog != null) auditLog.log(player, "WHEEL_CLAMP_APPLY", ov, "Applied via /v clamp");
            player.getWorld().playSound(target.getLocation(), Sound.BLOCK_IRON_TRAPDOOR_CLOSE, 1.0f, 0.7f);
            MessageService.sendOrFallback(messageService, player, "clamp-applied",
                    Map.of("plate", plate),
                    "<gold>🚓 Applied Wheel Clamp to <white>%plate%</white>!");
            if (ov.getOwnerUuid() != null) {
                Player owner = Bukkit.getPlayer(ov.getOwnerUuid());
                if (owner != null && owner.isOnline() && !owner.equals(player)) {
                    owner.sendMessage(MM.deserialize("<red>🔒 Your vehicle (<white>" + MessageService.escape(plate) + "</white>) was wheel-clamped by Police!"));
                }
            }
        } else {
            vehicleManager.setWheelClamped(ov, false);
            if (returnItem && !CityPermissions.isAdmin(player)) {
                VehicleItemManager.giveItemOrDrop(player, itemManager.createWheelClamp());
            }
            if (auditLog != null) auditLog.log(player, "WHEEL_CLAMP_REMOVE", ov, "Removed via /v clamp");
            player.getWorld().playSound(target.getLocation(), Sound.BLOCK_IRON_TRAPDOOR_OPEN, 1.0f, 1.2f);
            MessageService.sendOrFallback(messageService, player, "clamp-removed",
                    Map.of("plate", plate),
                    "<green>🚓 Removed Wheel Clamp from <white>%plate%</white>.");
        }
    }

    void handleCite(Player player, String[] args, int offset) {
        if (!CityPermissions.hasPoliceAction(player, CityPermissions.POLICE_TICKET)) {
            player.sendMessage(MM.deserialize("<red>Only police officers can issue vehicle citations."));
            return;
        }
        if (ticketManager == null) {
            player.sendMessage(MM.deserialize("<red>Ticket system is currently unavailable."));
            return;
        }
        if (args.length < offset + 3) {
            player.sendMessage(MM.deserialize("<yellow>Usage: /v ticket <plate|nearby> <amount> <reason>"));
            return;
        }
        String targetToken = args[offset].trim();
        OwnedVehicle ov;
        Location loc = player.getLocation();
        if ("nearby".equalsIgnoreCase(targetToken)) {
            ActiveVehicle near = parent.findNearestAnyVehicle(player, 8.0);
            if (near == null) {
                player.sendMessage(MM.deserialize("<red>Stand within 8 blocks of a vehicle or specify a license plate."));
                return;
            }
            ov = near.getOwnedVehicle();
            loc = near.getLocation();
        } else {
            ov = vehicleManager.findVehicleByPlate(targetToken).orElse(null);
            if (ov == null) {
                player.sendMessage(MM.deserialize("<red>No registered vehicle found with plate <white>" + MessageService.escape(targetToken) + "</white>."));
                return;
            }
            ActiveVehicle live = vehicleManager.getActiveVehicle(ov.getVehicleUuid()).orElse(null);
            if (live != null && live.getLocation().getWorld() != null) {
                loc = live.getLocation();
            }
        }
        double amount;
        try {
            amount = Double.parseDouble(args[offset + 1]);
        } catch (NumberFormatException e) {
            player.sendMessage(MM.deserialize("<red>Invalid fine amount."));
            return;
        }
        double maxFine = Math.max(1.0, plugin.getConfig().getDouble("enforcement.tickets.max-fine", 5000.0));
        if (!Double.isFinite(amount) || amount <= 0.0 || amount > maxFine) {
            player.sendMessage(MM.deserialize("<red>Fine amount must be between <gold>$0.01</gold> and <gold>" + economy.format(maxFine) + "</gold>."));
            return;
        }
        String reason = String.join(" ", Arrays.copyOfRange(args, offset + 2, args.length)).trim();
        if (reason.isEmpty()) reason = "Traffic citation";
        String plate = ov.getLicensePlate() != null ? ov.getLicensePlate() : ov.getTemplateId();

        TicketRow row = ticketManager.issue(ov, "Officer:" + player.getName(), amount, reason, false);
        boolean syncedPolice = false;
        CityPoliceBridge pb = CityPermissions.getPoliceBridge();
        if (pb != null && pb.isAvailable() && ov.getOwnerUuid() != null
                && plugin.getConfig().getBoolean("integrations.citypolice.log-citations", true)) {
            String status = plugin.getConfig().getString("integrations.citypolice.citation-status", "citation");
            syncedPolice = pb.reportTrafficCitation(player.getUniqueId(), ov.getOwnerUuid(), plate, amount, reason, loc, status);
        }

        MessageService.sendOrFallback(messageService, player, "citation-issued",
                Map.of("id", row.id(), "plate", plate, "amount", economy.format(amount), "reason", reason),
                "<green>📋 Issued citation <gold>#%id%</gold> to <white>%plate%</white> for <gold>%amount%</gold> (<gray>%reason%</gray>).");
        if (syncedPolice) {
            player.sendMessage(MM.deserialize("<dark_gray>↳ Logged to CityPolice citation ledger."));
        }
        if (ov.getOwnerUuid() != null) {
            Player owner = Bukkit.getPlayer(ov.getOwnerUuid());
            if (owner != null && owner.isOnline()) {
                String payBtn = MessageService.clickableButton(
                        "<green>[💳 Pay Ticket]</green>", "/cv tickets pay " + row.id(),
                        "<green>Pay ticket #" + row.id() + " (" + economy.format(amount) + ")");
                MessageService.sendOrFallback(messageService, owner, "citation-received",
                        Map.of("id", row.id(), "plate", plate, "amount", economy.format(amount), "reason", reason, "button", payBtn),
                        "<red>📋 You received citation <gold>#%id%</gold> on <white>%plate%</white>: <gold>%amount%</gold> (<gray>%reason%</gray>) %button%");
            }
        }
    }

    void handleImpound(Player player, String[] args) {
        if (!CityPermissions.hasPoliceAction(player, CityPermissions.POLICE_IMPOUND)) {
            player.sendMessage(MM.deserialize("<red>Only police officers can use /cv impound."));
            return;
        }
        if (args.length >= 2 && "reward".equalsIgnoreCase(args[1])) {
            handleImpoundReward(player, args, 2);
            return;
        }
        ActiveVehicle target = parent.findNearestAnyVehicle(player, 6.0);
        if (target == null) {
            player.sendMessage(MM.deserialize("<yellow>Stand within 6 blocks of a vehicle to impound it (or use <white>/v impound reward <amount></white>)."));
            return;
        }
        long holdUntil = 0L;
        int reasonIdx = 1;
        if (args.length > 1) {
            long parsed = TransferManager.parseDurationMs(args[1]);
            if (parsed <= 0L) parsed = CityCommands.parseDurationMs(args[1]);
            if (parsed > 0L) {
                holdUntil = System.currentTimeMillis() + parsed;
                reasonIdx = 2;
            }
        }
        String reason = args.length > reasonIdx
                ? String.join(" ", Arrays.copyOfRange(args, reasonIdx, args.length))
                : "Impounded by Police";
        vehicleManager.impoundVehicle(target.getOwnedVehicle(), reason, holdUntil, null);
        if (auditLog != null) auditLog.log(player, "IMPOUND", target.getOwnedVehicle(), reason);
        player.sendMessage(MM.deserialize("<gold>🚓 Impounded vehicle (<reason>)"
                + (holdUntil > 0L ? " <gray>(hold: " + args[1] + ")" : "") + ".", Placeholder.unparsed("reason", reason)));
    }

    void handleImpoundReward(Player player, String[] args, int amountIdx) {
        if (!CityPermissions.hasPoliceAction(player, CityPermissions.POLICE_IMPOUND)) {
            player.sendMessage(MM.deserialize("<red>Only police officers can set the impound tow reward."));
            return;
        }
        if (enforcementManager == null) {
            player.sendMessage(MM.deserialize("<red>Enforcement manager unavailable."));
            return;
        }
        if (args.length <= amountIdx) {
            double cur = enforcementManager.getTowDropoffReward(plugin.getConfig());
            player.sendMessage(MM.deserialize("<aqua>Current tow impound dropoff reward: <gold>" + economy.format(cur)
                    + "</gold>. <gray>Usage: /v impound reward <amount>"));
            return;
        }
        double requested;
        try {
            requested = Double.parseDouble(args[amountIdx]);
        } catch (NumberFormatException e) {
            player.sendMessage(MM.deserialize("<red>Invalid reward amount."));
            return;
        }
        double maxReward = Math.max(0.0, plugin.getConfig().getDouble("impound.max-tow-reward", 2500.0));
        if (!Double.isFinite(requested) || requested < 0.0 || requested > maxReward) {
            player.sendMessage(MM.deserialize("<red>Reward must be between <gold>$0</gold> and <gold>" + economy.format(maxReward) + "</gold>."));
            return;
        }
        enforcementManager.setTowDropoffReward(requested);
        if (auditLog != null) {
            auditLog.log(player, "IMPOUND_REWARD_SET", null, String.format("reward=%.2f", requested));
        }
        MessageService.sendOrFallback(messageService, player, "impound-reward-updated",
                Map.of("amount", economy.format(requested)),
                "<green>💰 Set tow impound dropoff reward to <gold>%amount%</gold>.");
    }

    void handleRelease(Player player, String[] args) {
        if (!CityPermissions.hasPoliceAction(player, CityPermissions.POLICE_RELEASE)) {
            player.sendMessage(MM.deserialize("<red>Only police officers can use /cv release."));
            return;
        }
        if (args.length < 2) {
            player.sendMessage(MM.deserialize("<yellow>Usage: /cv release <licensePlate|vehicleUuid>"));
            return;
        }
        String query = args[1].trim();
        for (OwnedVehicle ov : vehicleManager.getAllOwnedVehicles()) {
            if (ov.isImpounded() && (query.equalsIgnoreCase(ov.getLicensePlate())
                    || ov.getVehicleUuid().toString().equalsIgnoreCase(query))) {
                vehicleManager.releaseFromImpound(ov);
                if (auditLog != null) auditLog.log(player, "IMPOUND_POLICE_RELEASE", ov, "Released via /v release");
                player.sendMessage(MM.deserialize("<green>✔ Released <gold><name></gold> (<plate>) from impound!",
                        Placeholder.unparsed("name", ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId()),
                        Placeholder.unparsed("plate", String.valueOf(ov.getLicensePlate()))));
                return;
            }
        }
        player.sendMessage(MM.deserialize("<red>No impounded vehicle matching '<q>' found.", Placeholder.unparsed("q", query)));
    }

    /**
     * Pure testable builder for a modern interactive Adventure license plate pill with rich hover card
     * and click action ({@code /cv plate <PLATE>} for police, {@code /cv find <PLATE>} for owners).
     */
    public static Component buildPlatePillComponent(
            OwnedVehicle ov,
            VehicleTemplate tpl,
            ActiveVehicle live,
            String ownerName,
            TempTransfer activeTransfer,
            ShowroomListingManager.ShowroomListing listing,
            EconomyBridge economy,
            boolean viewerIsPolice,
            boolean viewerIsOwner
    ) {
        String plate = ov.getLicensePlate() != null ? ov.getLicensePlate() : "UNKNOWN";
        String modelLabel = tpl != null ? tpl.displayName() : ov.getTemplateId();
        String safeOwner = (ownerName == null || ownerName.isBlank()) ? "Unknown" : ownerName;
        long now = System.currentTimeMillis();

        String pillColor;
        String statusText;
        String badgePrefix = "";
        if (ov.isImpounded()) {
            pillColor = "<red>";
            badgePrefix = "🔒 ";
            statusText = "<red>Impounded</red>";
        } else if (ov.isWheelClamped()) {
            pillColor = "<red>";
            badgePrefix = "🔒 ";
            statusText = "<red>Wheel-Clamped</red>";
        } else if (activeTransfer != null) {
            pillColor = "<aqua>";
            statusText = "<aqua>Lended (" + TransferManager.formatTimeRemaining(activeTransfer.endsAtMs, now) + " left)</aqua>";
        } else if (listing != null) {
            pillColor = "<gold>";
            String pStr = economy != null ? economy.format(listing.price()) : String.format("$%.2f", listing.price());
            statusText = "<gold>For Sale (" + pStr + ")</gold>";
        } else if (live != null) {
            pillColor = "<green>";
            statusText = "<green>Active (Spawned)</green>";
        } else {
            pillColor = "<gold>";
            statusText = "<gray>Stored in Garage</gray>";
        }

        String garageLabel = ov.getGarageName() == null ? "Personal"
                : (ov.getGarageName().length() >= 32 && ov.getGarageName().contains("-") ? "Personal" : ov.getGarageName());
        String styleLabel = LicensePlateStyle.fromId(ov.getPlateStyle()).displayName();

        StringBuilder hover = new StringBuilder();
        hover.append("<gold><bold>").append(MessageService.escape(plate)).append("</bold></gold>")
                .append(" <dark_gray>—</dark_gray> <white>").append(MessageService.escape(modelLabel)).append("</white>");
        if (ov.getCustomName() != null && !ov.getCustomName().isBlank()
                && !ov.getCustomName().equalsIgnoreCase(ov.getTemplateId())
                && !ov.getCustomName().equalsIgnoreCase(modelLabel)) {
            hover.append("\n<gray>Name:</gray> <white>").append(MessageService.escape(ov.getCustomName())).append("</white>");
        }
        hover.append("\n<gray>Owner:</gray> <white>").append(MessageService.escape(safeOwner)).append("</white>");
        hover.append("\n<gray>Status:</gray> ").append(statusText);
        if (ov.isWheelClamped() && !ov.isImpounded()) {
            hover.append(" <red>(CLAMPED)</red>");
        }
        hover.append("\n<gray>Garage:</gray> <aqua>").append(MessageService.escape(garageLabel)).append("</aqua>");
        hover.append(String.format(Locale.US, "\n<gray>Style:</gray> <white>%s</white> <dark_gray>|</dark_gray> <gray>Odo:</gray> <aqua>%.1f km</aqua>",
                MessageService.escape(styleLabel), ov.getOdometerKm()));

        String clickCmd = null;
        if (viewerIsPolice) {
            clickCmd = "/cv plate " + plate;
            hover.append("\n\n<yellow>▸ Click to inspect full plate record</yellow>");
        } else if (viewerIsOwner) {
            clickCmd = "/cv find " + plate;
            hover.append("\n\n<yellow>▸ Click to locate vehicle</yellow>");
        }

        Component pill = MM.deserialize(pillColor + "[" + badgePrefix + "<bold>" + MessageService.escape(plate) + "</bold>]</" + pillColor.substring(1))
                .hoverEvent(HoverEvent.showText(MM.deserialize(hover.toString())));
        if (clickCmd != null) {
            pill = pill.clickEvent(ClickEvent.runCommand(clickCmd));
        }
        return pill;
    }

    void handlePlatesList(Player viewer, String targetNameOrNull) {
        UUID targetUuid;
        String targetName;
        if (targetNameOrNull == null || targetNameOrNull.isBlank()) {
            targetUuid = viewer.getUniqueId();
            targetName = viewer.getName();
        } else {
            Player online = Bukkit.getPlayerExact(targetNameOrNull.trim());
            if (online != null) {
                targetUuid = online.getUniqueId();
                targetName = online.getName();
            } else {
                OfflinePlayer offline = Bukkit.getOfflinePlayer(targetNameOrNull.trim());
                targetUuid = offline.getUniqueId();
                targetName = offline.getName() != null ? offline.getName() : targetNameOrNull.trim();
            }
        }

        List<OwnedVehicle> owned = new ArrayList<>();
        for (OwnedVehicle ov : vehicleManager.getAllOwnedVehicles()) {
            if (targetUuid.equals(ov.getOwnerUuid())) {
                owned.add(ov);
            }
        }
        owned.sort(Comparator.comparing(ov -> ov.getLicensePlate() != null ? ov.getLicensePlate() : "", String.CASE_INSENSITIVE_ORDER));

        if (owned.isEmpty()) {
            viewer.sendMessage(MM.deserialize("<gray>" + MessageService.escape(targetName) + " has no registered license plates."));
            return;
        }

        boolean viewerIsPolice = CityPermissions.hasPoliceAction(viewer, CityPermissions.POLICE_PLATE);
        boolean viewerIsOwner = viewer.getUniqueId().equals(targetUuid);

        viewer.sendMessage(MM.deserialize("<dark_gray>━━━</dark_gray> <aqua><bold>🪪 License Plates — "
                + MessageService.escape(targetName) + "</bold></aqua> <gray>(" + owned.size() + ")</gray> <dark_gray>━━━</dark_gray>"));

        Component row = Component.empty();
        int col = 0;
        for (OwnedVehicle ov : owned) {
            if (col > 0) row = row.append(Component.text(" "));
            VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);
            ActiveVehicle live = vehicleManager.getActiveVehicle(ov.getVehicleUuid()).orElse(null);
            TempTransfer tr = transferManager != null ? transferManager.getActiveForVehicle(ov.getVehicleUuid()).orElse(null) : null;
            ShowroomListingManager.ShowroomListing listing = showroomListingManager != null
                    ? showroomListingManager.getListing(ov.getVehicleUuid()).orElse(null) : null;
            row = row.append(buildPlatePillComponent(ov, tpl, live, targetName, tr, listing, economy, viewerIsPolice, viewerIsOwner));
            col++;
            if (col >= 6) {
                viewer.sendMessage(row);
                row = Component.empty();
                col = 0;
            }
        }
        if (col > 0) {
            viewer.sendMessage(row);
        }
        viewer.sendMessage(MM.deserialize("<dark_gray>Hover any plate to see what they own.</dark_gray>"));
    }

    void handlePlateLookup(Player player, String plateQuery) {
        if (!CityPermissions.hasPoliceAction(player, CityPermissions.POLICE_PLATE)) {
            player.sendMessage(MM.deserialize("<red>Only police officers can run plate lookups."));
            return;
        }
        OwnedVehicle ov = vehicleManager.findVehicleByPlate(plateQuery).orElse(null);
        if (ov == null) {
            player.sendMessage(MM.deserialize("<red>No registered vehicle found with plate <white>" + MessageService.escape(plateQuery) + "</white>."));
            return;
        }
        VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);
        String modelLabel = tpl != null ? tpl.displayName() : ov.getTemplateId();
        String ownerName = ov.getOwnerUuid() != null
                ? String.valueOf(Bukkit.getOfflinePlayer(ov.getOwnerUuid()).getName())
                : "Server/City";
        long now = System.currentTimeMillis();

        String statusStr = "<green>ACTIVE";
        if (ov.isImpounded()) {
            statusStr = "<red>IMPOUNDED" + (ov.getImpoundReason() != null ? " <gray>(" + MessageService.escape(ov.getImpoundReason()) + ")" : "");
        } else if (transferManager != null) {
            TempTransfer tt = transferManager.getActiveForVehicle(ov.getVehicleUuid()).orElse(null);
            if (tt != null) {
                String lesseeName = tt.lesseeUuid != null
                        ? String.valueOf(Bukkit.getOfflinePlayer(UUID.fromString(tt.lesseeUuid)).getName())
                        : "Unknown";
                statusStr = "<aqua>LENDED <gray>(" + MessageService.escape(lesseeName) + ", " + TransferManager.formatTimeRemaining(tt.endsAtMs, now) + ")";
            } else if (showroomListingManager != null && showroomListingManager.isListed(ov.getVehicleUuid())) {
                var listing = showroomListingManager.getListing(ov.getVehicleUuid()).orElse(null);
                statusStr = "<gold>FOR SALE" + (listing != null ? " <gray>(" + economy.format(listing.price()) + ")" : "");
            }
        }

        String clampStr = ov.isWheelClamped() ? "<red>🔒 CLAMPED</red>" : "<gray>None</gray>";

        int openTickets = 0;
        double ticketTotal = 0.0;
        if (ticketManager != null) {
            for (TicketRow t : ticketManager.forPlate(ov.getLicensePlate())) {
                if (!t.isPaid()) {
                    openTickets++;
                    ticketTotal += t.amount();
                }
            }
        }

        ActiveVehicle live = vehicleManager.getActiveVehicle(ov.getVehicleUuid()).orElse(null);
        String locStr = live != null && live.getLocation().getWorld() != null
                ? String.format("%s (%.0f, %.0f, %.0f)", live.getLocation().getWorld().getName(),
                live.getLocation().getX(), live.getLocation().getY(), live.getLocation().getZ())
                : "Stored in garage";

        Component ownerComp = MM.deserialize("<white>" + MessageService.escape(ownerName) + "</white>")
                .hoverEvent(HoverEvent.showText(MM.deserialize("<yellow>Click to view all license plates owned by <white>" + MessageService.escape(ownerName) + "</white>")))
                .clickEvent(ClickEvent.runCommand("/cv plates " + ownerName));

        Component header = MM.deserialize("<dark_gray>━━━</dark_gray> <aqua><bold>🪪 Plate Lookup: </bold></aqua><gold><bold>"
                + MessageService.escape(ov.getLicensePlate()) + "</bold></gold> <dark_gray>━━━</dark_gray>");
        Component line1 = MM.deserialize("<gray>Model: <white>" + MessageService.escape(modelLabel) + "</white> <dark_gray>|</dark_gray> <gray>Owner: </gray>").append(ownerComp);
        Component line2 = MM.deserialize("<gray>Status: " + statusStr + " <dark_gray>|</dark_gray> <gray>Clamp: " + clampStr);
        Component line3 = MM.deserialize("<gray>Tickets: <yellow>" + openTickets + " (" + economy.format(ticketTotal) + ")</yellow> <dark_gray>|</dark_gray> <gray>Lock: "
                + (ov.isLocked() ? "<red>LOCKED" : "<green>OPEN"));

        player.sendMessage(header);
        player.sendMessage(line1);
        player.sendMessage(line2);
        player.sendMessage(line3);

        CityPoliceBridge pb = CityPermissions.getPoliceBridge();
        if (pb != null && pb.isAvailable() && ov.getOwnerUuid() != null) {
            Player onlineOwner = Bukkit.getPlayer(ov.getOwnerUuid());
            int wanted = onlineOwner != null ? pb.getWantedLevel(onlineOwner) : 0;
            int warrants = pb.getActiveWarrantCount(ov.getOwnerUuid());
            player.sendMessage(MM.deserialize("<gray>CityPolice: <gold>Wanted ★" + wanted
                    + "</gold> <dark_gray>|</dark_gray> <gray>Warrants: <red>" + warrants + "</red>"));
        }
        player.sendMessage(MM.deserialize("<gray>Location: <white>" + MessageService.escape(locStr)));
    }

    void handleRadar(Player player) {
        if (!CityPermissions.hasPoliceAction(player, CityPermissions.POLICE_RADAR)) {
            player.sendMessage(MM.deserialize("<red>Only police officers can toggle cruiser speed radar."));
            return;
        }
        if (enforcementManager == null) return;
        boolean on = enforcementManager.toggleRadar(player.getUniqueId());
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, on ? 1.4f : 0.7f);
        MessageService.sendOrFallback(messageService, player, "radar-toggled",
                Map.of("state", on ? "ON" : "OFF"),
                "<aqua>📡 Cruiser Speed Radar: <gold>%state%</gold>.");
    }

    void handleLoadPrisoner(Player player) {
        if (!CityPermissions.isPolice(player)) {
            player.sendMessage(MM.deserialize("<red>Only police officers can load prisoners."));
            return;
        }
        ActiveVehicle cruiser = parent.findNearestAnyVehicle(player, 6.0);
        if (cruiser == null || !"police".equalsIgnoreCase(cruiser.getTemplate().requiredRoleGroup())) {
            player.sendMessage(MM.deserialize("<yellow>Stand within 6 blocks of a police vehicle."));
            return;
        }
        CityPoliceBridge pb = CityPermissions.getPoliceBridge();
        if (pb == null || !pb.isAvailable()) {
            player.sendMessage(MM.deserialize("<red>CityPolice is not hooked."));
            return;
        }
        Player target = pb.getEscortedSuspect(player).orElse(null);
        if (target == null) {
            for (Player nearby : player.getWorld().getPlayers()) {
                if (nearby.equals(player)) continue;
                if (nearby.getLocation().distanceSquared(player.getLocation()) <= 25.0
                        && pb.isCuffed(nearby)
                        && vehicleManager.getVehicleForPassenger(nearby).isEmpty()) {
                    target = nearby;
                    break;
                }
            }
        }
        if (target == null) {
            player.sendMessage(MM.deserialize("<yellow>No handcuffed suspect within 5 blocks."));
            return;
        }
        pb.detachCuffedForVehicle(target);
        if (vehicleManager.seatPrisonerInRear(cruiser, target)) {
            cruiser.trackEscortedPrisoner(player.getUniqueId(), target.getUniqueId());
            player.sendMessage(MM.deserialize("<gold>🚓 Loaded handcuffed suspect <white>" + MessageService.escape(target.getName()) + "</white> into the locked rear seat."));
            target.sendMessage(MM.deserialize("<red>🔒 You were placed in the locked back seat of a police vehicle."));
        } else {
            pb.recuffSuspect(player, target);
            player.sendMessage(MM.deserialize("<red>No open rear seat available in this cruiser."));
        }
    }

    void handleUnloadPrisoner(Player player) {
        if (!CityPermissions.isPolice(player)) {
            player.sendMessage(MM.deserialize("<red>Only police officers can unload prisoners."));
            return;
        }
        ActiveVehicle cruiser = vehicleManager.getVehicleForPassenger(player)
                .orElseGet(() -> parent.findNearestAnyVehicle(player, 6.0));
        if (cruiser == null) {
            player.sendMessage(MM.deserialize("<yellow>Sit in or stand within 6 blocks of a police vehicle."));
            return;
        }
        CityPoliceBridge pb = CityPermissions.getPoliceBridge();
        int unloaded = 0;
        for (var entry : List.copyOf(cruiser.getSeatedPlayers().entrySet())) {
            int seatIdx = entry.getKey();
            UUID passengerUuid = entry.getValue();
            if (passengerUuid.equals(player.getUniqueId())) continue;
            if (!cruiser.isSeatLocked(seatIdx)) continue;
            Player suspect = Bukkit.getPlayer(passengerUuid);
            cruiser.setSeatLocked(seatIdx, false);
            cruiser.removeEscortedPrisoner(passengerUuid);
            if (suspect != null && suspect.isOnline()) {
                suspect.leaveVehicle();
                vehicleManager.handlePassengerDismount(cruiser, suspect);
                suspect.teleport(player.getLocation());
                if (pb != null && pb.isAvailable()) {
                    pb.recuffSuspect(player, suspect);
                }
                suspect.sendMessage(MM.deserialize("<gold>🚓 You were removed from the police vehicle."));
                unloaded++;
            }
        }
        if (unloaded > 0) {
            player.sendMessage(MM.deserialize("<green>🚓 Unloaded <gold>" + unloaded + "</gold> prisoner(s) and re-cuffed onto you."));
        } else {
            player.sendMessage(MM.deserialize("<yellow>No locked prisoner seated in that vehicle."));
        }
    }
}
