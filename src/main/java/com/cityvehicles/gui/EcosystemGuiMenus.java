package com.cityvehicles.gui;

import com.cityvehicles.audit.AuditLog;
import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.enforcement.TicketManager;
import com.cityvehicles.gui.GuiManager.CityMenuHolder;
import com.cityvehicles.gui.GuiManager.MenuType;
import com.cityvehicles.integration.CityMarriageBridge;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.interaction.RadioManager;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.prefs.PlayerPrefsManager;
import com.cityvehicles.storage.DatabaseManager.TicketRow;
import com.cityvehicles.transfer.TempTransfer;
import com.cityvehicles.transfer.TransferManager;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.Inventory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;

/**
 * Interactive ecosystem & QOL GUIs extracted from {@link GuiManager}, using strict slot → action tables
 * so filler panes can never trigger actions:
 * Tickets & Fines, Transfers & Rentals, Access & Keys (Shared Drivers + Spouse + Re-Key),
 * Radio Station Picker, Driver Preferences, and Move to Garage.
 */
final class EcosystemGuiMenus {

    private static final int LIST_PAGE_SIZE = 45;

    private final GuiManager gui;
    private final VehicleManager vehicleManager;
    private final VehicleItemManager itemManager;
    private final RadioManager radioManager;
    private final EconomyBridge economy;

    EcosystemGuiMenus(
            GuiManager gui,
            VehicleManager vehicleManager,
            VehicleItemManager itemManager,
            RadioManager radioManager,
            EconomyBridge economy
    ) {
        this.gui = gui;
        this.vehicleManager = vehicleManager;
        this.itemManager = itemManager;
        this.radioManager = radioManager;
        this.economy = economy;
    }

    // =========================================================================
    // 1. TICKETS & FINES GUI
    // =========================================================================

    void openTicketsMenu(Player player, int page) {
        TicketManager ticketManager = gui.getTicketManager();
        if (ticketManager == null) {
            player.sendMessage(GuiManager.mm("<red>Ticket system is currently unavailable."));
            return;
        }
        List<TicketRow> open = ticketManager.outstandingForOwner(player.getUniqueId());
        int totalPages = Math.max(1, (int) Math.ceil((double) open.size() / LIST_PAGE_SIZE));
        int safePage = Math.max(0, Math.min(page, totalPages - 1));
        int from = safePage * LIST_PAGE_SIZE;
        int to = Math.min(open.size(), from + LIST_PAGE_SIZE);
        List<TicketRow> pageItems = open.subList(from, to);

        List<String> slotIds = pageItems.stream().map(t -> String.valueOf(t.id())).toList();
        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        CityMenuHolder holder = new CityMenuHolder(MenuType.TICKETS, null, null, null, safePage, List.of(), slotIds, actions);
        Inventory inv = Bukkit.createInventory(holder, 54,
                GuiManager.noItalic("<dark_gray>💳 Unpaid Tickets <gray>(" + (safePage + 1) + "/" + totalPages + ")"));

        boolean canWaive = CityPermissions.isAdmin(player) || CityPermissions.isPolice(player);
        CityTaxesBridge taxes = gui.getTaxesBridge();
        MessageService ms = gui.getMessageService();
        if (pageItems.isEmpty()) {
            inv.setItem(22, GuiManager.makeButton(Material.EMERALD_BLOCK,
                    "<green>✔ No Unpaid Tickets!",
                    List.of("<gray>Your driving record is completely clean.")));
        } else {
            int slot = 0;
            for (TicketRow t : pageItems) {
                long ticketId = t.id();
                double ticketAmt = t.amount();
                List<String> lore = new ArrayList<>();
                lore.add("<gray>Plate: <yellow>" + (t.plate() != null ? t.plate() : "N/A"));
                lore.add("<gray>Amount: <red>" + economy.format(ticketAmt));
                lore.add("<gray>Issuer: <white>" + (t.issuer() != null ? t.issuer() : "System"));
                lore.add("<gray>Reason: <white>" + (t.reason() != null ? t.reason() : "Violation"));
                lore.add("<green>Left-Click <gray>to pay ticket");
                if (canWaive) {
                    lore.add("<aqua>Right-Click <gray>to waive (Police/Admin)");
                }
                GuiManager.bind(inv, actions, slot++,
                        GuiManager.makeButton(Material.PAPER, "<gold>Ticket #" + ticketId, lore),
                        (p, clickType) -> {
                            TicketRow row = ticketManager.get(ticketId).orElse(null);
                            if (row == null) {
                                openTicketsMenu(p, safePage);
                                return;
                            }
                            if (clickType.isRightClick() && (CityPermissions.isAdmin(p) || CityPermissions.isPolice(p))) {
                                if (ticketManager.markPaid(ticketId)) {
                                    if (gui.getAuditLog() != null) {
                                        gui.getAuditLog().log(p, "TICKET_WAIVED", null, "#" + ticketId);
                                    }
                                    p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.3f);
                                    MessageService.sendOrFallback(ms, p, "ticket-waived",
                                            Map.of("id", ticketId), "<green>✔ Waived ticket <gold>#%id%</gold>.");
                                }
                            } else if (ticketManager.pay(p, ticketId, economy, taxes)) {
                                p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.9f, 1.25f);
                                MessageService.sendOrFallback(ms, p, "ticket-paid",
                                        Map.of("id", ticketId, "amount", economy.format(row.amount())),
                                        "<green>✔ Paid ticket <gold>#%id%</gold> (<yellow>%amount%</yellow>).");
                            } else {
                                p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.8f, 1.0f);
                                p.sendMessage(GuiManager.mm("<red>Could not pay ticket #" + ticketId + " (insufficient funds or already paid)."));
                            }
                            openTicketsMenu(p, safePage);
                        });
            }
        }

        GuiManager.fillRange(inv, 45, 53);
        GuiManager.bind(inv, actions, 45,
                GuiManager.makeButton(Material.ARROW, "<yellow>⬅ Back to Garage", List.of("<gray>Return to your Personal Garage")),
                () -> gui.openGarageMenu(player, vehicleManager.getOrCreatePersonalGarage(player.getUniqueId())));
        if (safePage > 0) {
            GuiManager.bind(inv, actions, 46,
                    GuiManager.makeButton(Material.SPECTRAL_ARROW, "<yellow>⬅ Previous Page", List.of("<gray>Page " + safePage)),
                    () -> openTicketsMenu(player, safePage - 1));
        }
        inv.setItem(47, GuiManager.makeButton(Material.BOOK,
                "<aqua>ℹ Ticket Policy",
                List.of(
                        "<gray>Unpaid tickets stay with whoever",
                        "<gray>owned the vehicle when issued.",
                        "<gray>Pay tickets here to unlock impound",
                        "<gray>release & vanity plates."
                )));
        if (!open.isEmpty()) {
            double total = ticketManager.outstandingTotal(player.getUniqueId());
            GuiManager.bind(inv, actions, 49,
                    GuiManager.makeButton(Material.GOLD_INGOT,
                            "<gold><bold>💳 Pay All (" + economy.format(total) + ")</bold>",
                            List.of("<gray>Unpaid count: <yellow>" + open.size(), "<green>Click <gray>to pay all tickets at once")),
                    () -> {
                        List<TicketRow> currentOpen = ticketManager.outstandingForOwner(player.getUniqueId());
                        if (currentOpen.isEmpty()) return;
                        int paid = 0;
                        double totalPaid = 0.0;
                        for (TicketRow t : currentOpen) {
                            if (ticketManager.pay(player, t.id(), economy, taxes)) {
                                paid++;
                                totalPaid += t.amount();
                            }
                        }
                        if (paid > 0) {
                            player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.3f);
                            MessageService.sendOrFallback(ms, player, "tickets-paid-all",
                                    Map.of("count", paid, "amount", economy.format(totalPaid)),
                                    "<green>✔ Paid <gold>%count%</gold> ticket(s) totaling <yellow>%amount%</yellow>.");
                        } else {
                            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.8f, 1.0f);
                            player.sendMessage(GuiManager.mm("<red>Could not pay tickets (insufficient funds or economy unavailable)."));
                        }
                        openTicketsMenu(player, 0);
                    });
        }
        if (safePage + 1 < totalPages) {
            GuiManager.bind(inv, actions, 52,
                    GuiManager.makeButton(Material.SPECTRAL_ARROW, "<yellow>➡ Next Page", List.of("<gray>Page " + (safePage + 2))),
                    () -> openTicketsMenu(player, safePage + 1));
        }
        GuiManager.bind(inv, actions, 53,
                GuiManager.makeButton(Material.BARRIER, "<red>✖ Close", List.of("<gray>Close menu")),
                player::closeInventory);
        player.openInventory(inv);
    }

    // =========================================================================
    // 2. TRANSFERS & RENTALS GUI (PENDING OFFER + ACTIVE TEMP TRANSFERS)
    // =========================================================================

    void openTransfersMenu(Player player, int page) {
        TransferManager tm = gui.getTransferManager();
        if (tm == null) {
            player.sendMessage(GuiManager.mm("<red>Transfers are currently unavailable."));
            return;
        }
        TransferManager.PendingTransferOffer pending = tm.getPendingOffer(player.getUniqueId()).orElse(null);
        List<TempTransfer> active = tm.getActiveForPlayer(player.getUniqueId());

        List<String> entries = new ArrayList<>();
        if (pending != null) entries.add("PENDING:" + pending.vehicleUuid());
        for (TempTransfer t : active) entries.add("ACTIVE:" + t.id);

        int totalPages = Math.max(1, (int) Math.ceil((double) entries.size() / LIST_PAGE_SIZE));
        int safePage = Math.max(0, Math.min(page, totalPages - 1));
        int from = safePage * LIST_PAGE_SIZE;
        int to = Math.min(entries.size(), from + LIST_PAGE_SIZE);
        List<String> pageItems = entries.subList(from, to);

        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        CityMenuHolder holder = new CityMenuHolder(MenuType.TRANSFERS, null, null, null, safePage, List.of(), new ArrayList<>(pageItems), actions);
        Inventory inv = Bukkit.createInventory(holder, 54,
                GuiManager.noItalic("<dark_gray>🔑 Transfers & Rentals <gray>(" + (safePage + 1) + "/" + totalPages + ")"));

        long now = System.currentTimeMillis();
        if (pageItems.isEmpty()) {
            inv.setItem(22, GuiManager.makeButton(Material.TRIPWIRE_HOOK,
                    "<gray>No Active Transfers",
                    List.of("<gray>Use <yellow>/v transfer <player></yellow> or",
                            "<yellow>/v temptransfer <player> <time></yellow>.")));
        } else {
            int slot = 0;
            for (String token : pageItems) {
                if (token.startsWith("PENDING:") && pending != null) {
                    List<String> lore = new ArrayList<>();
                    lore.add("<aqua>Type: <white>" + (pending.temporary() ? "TEMP RENTAL" : "PERMANENT TRANSFER"));
                    lore.add("<gray>Vehicle: <gold>" + pending.templateName() + " <yellow>(" + pending.plate() + ")");
                    if (pending.temporary()) {
                        lore.add("<gray>Duration: <aqua>" + TransferManager.formatTimeRemaining(now + pending.durationMs(), now));
                    }
                    lore.add("<green>Left-Click <gray>to ACCEPT & receive Smart Key");
                    lore.add("<red>Right-Click <gray>to DECLINE");
                    GuiManager.bind(inv, actions, slot++,
                            GuiManager.makeButton(Material.NETHER_STAR, "<gold>★ Pending Transfer Offer", lore),
                            (p, clickType) -> {
                                if (clickType.isRightClick()) {
                                    tm.declinePendingOffer(p);
                                } else {
                                    tm.acceptPendingOffer(p);
                                }
                                openTransfersMenu(p, safePage);
                            });
                } else {
                    String id = token.substring("ACTIVE:".length());
                    TempTransfer t = active.stream().filter(x -> x.id.equals(id)).findFirst().orElse(null);
                    if (t == null) continue;
                    boolean isOwner = player.getUniqueId().toString().equals(t.ownerUuid);
                    List<String> lore = new ArrayList<>();
                    lore.add("<gray>Role: <white>" + (isOwner ? "OWNER (Lended Out)" : "LESSEE (Borrowed)"));
                    lore.add("<gray>Plate: <yellow>" + (t.plate != null ? t.plate : "N/A"));
                    lore.add("<gray>Time left: <aqua>" + TransferManager.formatTimeRemaining(t.endsAtMs, now));
                    if (isOwner) {
                        lore.add("<yellow>Click <gray>to RECALL vehicle early");
                    } else {
                        lore.add("<green>Left-Click <gray>to SPAWN vehicle");
                        lore.add("<yellow>Right-Click <gray>to RETURN early to owner");
                    }
                    String transferId = t.id;
                    String vehicleUuidStr = t.vehicleUuid;
                    GuiManager.bind(inv, actions, slot++,
                            GuiManager.makeButton(
                                    isOwner ? Material.GOLD_INGOT : Material.TRIPWIRE_HOOK,
                                    "<aqua>Rental #" + t.shortId() + " (" + (t.plate != null ? t.plate : "") + ")", lore),
                            (p, clickType) -> {
                                TempTransfer cur = tm.getActiveForPlayer(p.getUniqueId()).stream()
                                        .filter(x -> x.id.equals(transferId)).findFirst().orElse(null);
                                if (cur == null) {
                                    openTransfersMenu(p, safePage);
                                    return;
                                }
                                if (p.getUniqueId().toString().equals(cur.ownerUuid)) {
                                    tm.recallVehicle(p, cur.id);
                                } else if (clickType.isRightClick()) {
                                    tm.returnVehicle(p, cur.id);
                                } else {
                                    OwnedVehicle ov = vehicleManager.getOwnedVehicle(UUID.fromString(vehicleUuidStr)).orElse(null);
                                    if (ov != null) {
                                        p.closeInventory();
                                        vehicleManager.spawnVehicle(ov, p.getLocation(), p);
                                    }
                                    return;
                                }
                                openTransfersMenu(p, safePage);
                            });
                }
            }
        }

        GuiManager.fillRange(inv, 45, 53);
        GuiManager.bind(inv, actions, 45,
                GuiManager.makeButton(Material.ARROW, "<yellow>⬅ Back to Garage", List.of("<gray>Return to your Personal Garage")),
                () -> gui.openGarageMenu(player, vehicleManager.getOrCreatePersonalGarage(player.getUniqueId())));
        if (safePage > 0) {
            GuiManager.bind(inv, actions, 46,
                    GuiManager.makeButton(Material.SPECTRAL_ARROW, "<yellow>⬅ Previous Page", List.of("<gray>Page " + safePage)),
                    () -> openTransfersMenu(player, safePage - 1));
        }
        inv.setItem(49, GuiManager.makeButton(Material.PAPER, "<gold>Transfers Summary", List.of(
                "<gray>Active rentals: <white>" + active.size(),
                "<gray>Pending offer: " + (pending != null ? "<green>YES" : "<dark_gray>None"))));
        if (safePage + 1 < totalPages) {
            GuiManager.bind(inv, actions, 52,
                    GuiManager.makeButton(Material.SPECTRAL_ARROW, "<yellow>➡ Next Page", List.of("<gray>Page " + (safePage + 2))),
                    () -> openTransfersMenu(player, safePage + 1));
        }
        GuiManager.bind(inv, actions, 53,
                GuiManager.makeButton(Material.BARRIER, "<red>✖ Close", List.of("<gray>Close menu")),
                player::closeInventory);
        player.openInventory(inv);
    }

    // =========================================================================
    // 3. ACCESS & KEYS GUI (SHARED DRIVERS + SPOUSE STATUS + RE-KEY)
    // =========================================================================

    void openSharedDriversMenu(Player player, OwnedVehicle ov) {
        List<UUID> drivers = new ArrayList<>(ov.getSharedDrivers());
        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.SHARED_DRIVERS, ov.getVehicleUuid(), ov.getGarageName(), null, 0, drivers, List.of(), actions
        );
        Inventory inv = Bukkit.createInventory(holder, 54, GuiManager.noItalic(
                "<dark_gray>🔑 Access & Keys: <gold>" + (ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId())));
        if (drivers.isEmpty()) {
            inv.setItem(22, GuiManager.makeButton(Material.PLAYER_HEAD,
                    "<gray>No Shared Drivers Yet",
                    List.of(
                            "<gray>Click <green>Add Online Player</green> below",
                            "<gray>or run <yellow>/v share <player></yellow>."
                    )));
        } else {
            int slot = 0;
            for (UUID uid : drivers) {
                if (slot >= 45) break;
                var off = Bukkit.getOfflinePlayer(uid);
                String name = off.getName() != null ? off.getName() : uid.toString().substring(0, 8);
                GuiManager.bind(inv, actions, slot++,
                        GuiManager.makePlayerHead(uid, "<green>" + name, List.of(
                                "<gray>Allowed to drive & lock this vehicle",
                                "<red>Click <gray>to remove driver access"
                        )),
                        () -> {
                            OwnedVehicle cur = vehicleManager.getOwnedVehicle(ov.getVehicleUuid()).orElse(null);
                            if (cur == null) { player.closeInventory(); return; }
                            if (cur.removeSharedDriver(uid)) {
                                vehicleManager.saveOwnedVehicle(cur);
                                player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 0.8f);
                                player.sendMessage(GuiManager.mm("<yellow>Removed <white>" + name + "</white> from shared drivers."));
                            }
                            openSharedDriversMenu(player, cur);
                        });
            }
        }

        GuiManager.fillRange(inv, 45, 53);
        GuiManager.bind(inv, actions, 45,
                GuiManager.makeButton(Material.ARROW, "<yellow>⬅ Back", List.of("<gray>Return to Tuning Menu")),
                () -> {
                    OwnedVehicle cur = vehicleManager.getOwnedVehicle(ov.getVehicleUuid()).orElse(null);
                    if (cur != null) gui.openUpgradeTuningMenu(player, cur);
                    else player.closeInventory();
                });
        GuiManager.bind(inv, actions, 47,
                GuiManager.makeButton(ov.isLocked() ? Material.IRON_DOOR : Material.OAK_DOOR,
                        ov.isLocked() ? "<red>🔒 Doors: LOCKED" : "<green>🔓 Doors: UNLOCKED",
                        List.of("<yellow>Click <gray>to toggle vehicle lock")),
                () -> {
                    OwnedVehicle cur = vehicleManager.getOwnedVehicle(ov.getVehicleUuid()).orElse(null);
                    if (cur == null) { player.closeInventory(); return; }
                    if (!player.getUniqueId().equals(cur.getOwnerUuid()) && !CityPermissions.isAdmin(player)) return;
                    cur.setLocked(!cur.isLocked());
                    vehicleManager.saveOwnedVehicle(cur);
                    player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 0.8f, cur.isLocked() ? 0.8f : 1.4f);
                    openSharedDriversMenu(player, cur);
                });

        CityMarriageBridge marriageBridge = gui.getMarriageBridge();
        boolean shareSpouse = CityPermissions.isShareWithSpouse();
        List<String> spouseLore = new ArrayList<>();
        spouseLore.add("<gray>Config sharing: " + (shareSpouse ? "<green>ENABLED" : "<red>DISABLED"));
        if (marriageBridge != null && marriageBridge.isAvailable() && ov.getOwnerUuid() != null) {
            UUID spouseId = marriageBridge.getSpouses(ov.getOwnerUuid()).stream().findFirst().orElse(null);
            if (spouseId != null) {
                var spOff = Bukkit.getOfflinePlayer(spouseId);
                String spName = spOff.getName() != null ? spOff.getName() : spouseId.toString().substring(0, 8);
                spouseLore.add("<light_purple>♥ Married to: <white>" + spName);
                spouseLore.add(shareSpouse ? "<green>Spouse can drive, lock & spawn." : "<gray>Enable in config to share automatically.");
            } else {
                spouseLore.add("<gray>Status: Not married");
            }
        } else {
            spouseLore.add("<gray>MarriagePaper hook not active.");
        }
        inv.setItem(48, GuiManager.makeButton(Material.POPPY, "<light_purple>♥ Spouse Access", spouseLore));
        GuiManager.bind(inv, actions, 49,
                GuiManager.makeButton(Material.EMERALD, "<green>➕ Add Online Player", List.of("<gray>Pick an online player to share this vehicle with")),
                () -> {
                    OwnedVehicle cur = vehicleManager.getOwnedVehicle(ov.getVehicleUuid()).orElse(null);
                    if (cur != null) openAddSharedDriverMenu(player, cur);
                    else player.closeInventory();
                });
        GuiManager.bind(inv, actions, 51,
                GuiManager.makeButton(Material.TRIPWIRE_HOOK, "<gold>🔑 Re-Key Vehicle Locks", List.of(
                        "<gray>Current key gen: <white>#" + ov.getKeyGeneration(),
                        "<gray>Invalidates ALL old keys/keyfobs",
                        "<yellow>Click <gray>to re-key & receive fresh key")),
                () -> {
                    OwnedVehicle cur = vehicleManager.getOwnedVehicle(ov.getVehicleUuid()).orElse(null);
                    if (cur == null) { player.closeInventory(); return; }
                    if (!player.getUniqueId().equals(cur.getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
                        player.sendMessage(GuiManager.mm("<red>Only the owner can re-key this vehicle."));
                        return;
                    }
                    if (CityPermissions.isTitleLocked(cur) && !CityPermissions.isAdmin(player)) {
                        player.sendMessage(GuiManager.mm("<red>⚠ " + CityPermissions.describeTitleLock(cur)));
                        return;
                    }
                    cur.rekey();
                    vehicleManager.saveOwnedVehicle(cur);
                    AuditLog auditLog = gui.getAuditLog();
                    if (auditLog != null) {
                        auditLog.log(player, "VEHICLE_REKEY", cur, "gen=" + cur.getKeyGeneration());
                    }
                    var tpl = vehicleManager.getTemplate(cur.getTemplateId()).orElse(null);
                    VehicleItemManager.giveItemOrDrop(player, itemManager.createUnifiedKey(tpl, cur));
                    player.playSound(player.getLocation(), Sound.BLOCK_IRON_DOOR_CLOSE, 0.9f, 1.3f);
                    MessageService.sendOrFallback(gui.getMessageService(), player, "vehicle-rekeyed",
                            Map.of("plate", cur.getLicensePlate() != null ? cur.getLicensePlate() : cur.getTemplateId()),
                            "<green>🔑 Re-keyed <white>%plate%</white>! All previous keys/keyfobs are now invalid.");
                    openSharedDriversMenu(player, cur);
                });
        GuiManager.bind(inv, actions, 53,
                GuiManager.makeButton(Material.BARRIER, "<red>✖ Close", List.of("<gray>Close menu")),
                player::closeInventory);
        player.openInventory(inv);
    }

    void openAddSharedDriverMenu(Player player, OwnedVehicle ov) {
        List<UUID> candidates = new ArrayList<>();
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (online.getUniqueId().equals(ov.getOwnerUuid())) continue;
            if (ov.isSharedDriver(online.getUniqueId())) continue;
            candidates.add(online.getUniqueId());
        }
        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.ADD_SHARED_DRIVER, ov.getVehicleUuid(), ov.getGarageName(), null, 0, candidates, List.of(), actions
        );
        Inventory inv = Bukkit.createInventory(holder, 54, GuiManager.noItalic("<dark_gray>➕ Add Shared Driver"));
        if (candidates.isEmpty()) {
            inv.setItem(22, GuiManager.makeButton(Material.BARRIER,
                    "<gray>No Online Players Available",
                    List.of(
                            "<gray>All online players already have access",
                            "<gray>or you are the only player online.",
                            "<gray>Try <yellow>/v share <player></yellow> anytime."
                    )));
        } else {
            int slot = 0;
            for (UUID uid : candidates) {
                if (slot >= 45) break;
                Player online = Bukkit.getPlayer(uid);
                String name = online != null ? online.getName() : uid.toString().substring(0, 8);
                GuiManager.bind(inv, actions, slot++,
                        GuiManager.makePlayerHead(uid, "<aqua>" + name, List.of("<yellow>Click <gray>to allow driving this vehicle")),
                        () -> {
                            OwnedVehicle cur = vehicleManager.getOwnedVehicle(ov.getVehicleUuid()).orElse(null);
                            if (cur == null) { player.closeInventory(); return; }
                            if (cur.addSharedDriver(uid)) {
                                vehicleManager.saveOwnedVehicle(cur);
                                player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.9f, 1.3f);
                                Player target = Bukkit.getPlayer(uid);
                                String tName = target != null ? target.getName() : uid.toString().substring(0, 8);
                                player.sendMessage(GuiManager.mm("<green>✔ Added <gold>" + tName + "</gold> as a shared driver on <white>" + cur.getLicensePlate() + "</white>!"));
                                if (target != null) {
                                    target.sendMessage(GuiManager.mm("<green>🔑 <gold>" + player.getName() + "</gold> shared their vehicle (<white>" + cur.getLicensePlate() + "</white>) with you!"));
                                }
                            }
                            openSharedDriversMenu(player, cur);
                        });
            }
        }
        GuiManager.fillRange(inv, 45, 53);
        GuiManager.bind(inv, actions, 45,
                GuiManager.makeButton(Material.ARROW, "<yellow>⬅ Back to Access & Keys", List.of("<gray>Return")),
                () -> {
                    OwnedVehicle cur = vehicleManager.getOwnedVehicle(ov.getVehicleUuid()).orElse(null);
                    if (cur != null) openSharedDriversMenu(player, cur);
                    else player.closeInventory();
                });
        GuiManager.bind(inv, actions, 53,
                GuiManager.makeButton(Material.BARRIER, "<red>✖ Close", List.of("<gray>Close menu")),
                player::closeInventory);
        player.openInventory(inv);
    }

    // =========================================================================
    // 4. RADIO STATION PICKER GUI
    // =========================================================================

    void openRadioPickerMenu(Player player, ActiveVehicle active) {
        OwnedVehicle ov = active.getOwnedVehicle();
        String curStation = ov.getActiveRadioStation();
        List<RadioManager.RadioStation> stations = new ArrayList<>(radioManager.getStations());
        List<String> stationIds = stations.stream().map(RadioManager.RadioStation::id).toList();

        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.RADIO_PICKER, active.getVehicleUuid(), ov.getGarageName(), null, 0, List.of(), stationIds, actions
        );
        Inventory inv = Bukkit.createInventory(holder, 36, GuiManager.noItalic("<dark_gray>Car Radio Stations"));
        GuiManager.fillRange(inv, 0, 35);

        MessageService ms = gui.getMessageService();
        int[] slots = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25};
        int maxPublic = radioManager.supportsMyStation() ? slots.length - 1 : slots.length;
        int placed = Math.min(stations.size(), maxPublic);
        for (int i = 0; i < placed; i++) {
            RadioManager.RadioStation st = stations.get(i);
            String stId = st.id();
            boolean selected = stId.equalsIgnoreCase(curStation);
            Material icon = switch (st.type()) {
                case NBS -> Material.NOTE_BLOCK;
                case DISC -> Material.MUSIC_DISC_PIGSTEP;
                case SYNTH -> Material.JUKEBOX;
            };
            String nowPlaying = radioManager.getNowPlaying(stId);
            GuiManager.bind(inv, actions, slots[i],
                    GuiManager.makeButton(icon,
                            (selected ? "<green>✔ " : "<light_purple>♪ ") + st.displayName(),
                            List.of(
                                    "<gray>Now Playing: <white>" + nowPlaying,
                                    selected ? "<green>Currently tuned" : "<yellow>Click <gray>to tune in"
                            )),
                    () -> {
                        ActiveVehicle cur = vehicleManager.getActiveVehicle(active.getVehicleUuid()).orElse(null);
                        if (cur == null) { player.closeInventory(); return; }
                        if (radioManager.setStation(cur, stId)) {
                            vehicleManager.saveOwnedVehicle(cur.getOwnedVehicle());
                            RadioManager.RadioStation tuned = radioManager.getStation(stId);
                            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.8f, 1.3f);
                            MessageService.sendOrFallback(ms, player, "radio-station-set",
                                    Map.of("station", tuned != null ? tuned.displayName() : stId),
                                    "<light_purple>♪ Radio tuned to <gold>%station%</gold>.");
                        }
                        openRadioPickerMenu(player, cur);
                    });
        }

        // Personal "My Station" button directly after public stations
        if (radioManager.supportsMyStation() && placed < slots.length) {
            int mySlot = slots[placed];
            boolean hasPerm = player.hasPermission("cityradio.mystation");
            String personalId = radioManager.getPersonalStationId(player.getUniqueId());
            boolean selected = personalId != null && personalId.equalsIgnoreCase(curStation);
            if (hasPerm) {
                List<Map<String, String>> saved = radioManager.getSavedTrackDescriptors(player.getUniqueId());
                List<String> lore = new ArrayList<>();
                lore.add("<gray>Saved Songs: <white>" + saved.size());
                if (!saved.isEmpty()) {
                    lore.add("<gray>Now Playing: <white>" + radioManager.getNowPlaying(personalId));
                    lore.add(selected ? "<green>Currently tuned" : "<yellow>Left-Click <gray>to tune in (shuffled)");
                    lore.add("<yellow>Right-Click <gray>to manage saved songs");
                } else {
                    lore.add("<gray>No songs saved yet.");
                    lore.add("<gray>Click Save Song while a NoteBlock song plays.");
                }
                GuiManager.bind(inv, actions, mySlot,
                        GuiManager.makeButton(Material.NETHER_STAR,
                                (selected ? "<green>✔ " : "<gold>★ ") + "My Station",
                                lore),
                        (p, click) -> {
                            ActiveVehicle cur = vehicleManager.getActiveVehicle(active.getVehicleUuid()).orElse(null);
                            if (cur == null) { p.closeInventory(); return; }
                            if (click.isRightClick()) {
                                openMyStationTracksMenu(p, cur);
                                return;
                            }
                            if (personalId != null && radioManager.setStation(cur, personalId)) {
                                vehicleManager.saveOwnedVehicle(cur.getOwnedVehicle());
                                p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.8f, 1.3f);
                                MessageService.sendOrFallback(ms, p, "radio-station-set",
                                        Map.of("station", "My Station"),
                                        "<light_purple>♪ Radio tuned to <gold>%station%</gold>.");
                            } else {
                                p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.7f, 0.7f);
                                p.sendMessage(GuiManager.noItalic("<red>Your My Station is empty. Save a NoteBlock song first."));
                            }
                            openRadioPickerMenu(p, cur);
                        });
            } else {
                GuiManager.bind(inv, actions, mySlot,
                        GuiManager.makeButton(Material.GRAY_DYE, "<gray>★ My Station (Locked)",
                                List.of("<gray>Save songs and shuffle your own station.",
                                        "<gray>Requires permission: <white>cityradio.mystation")),
                        () -> {
                            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.7f, 0.7f);
                            player.sendMessage(GuiManager.noItalic("<red>You need <white>cityradio.mystation</white> to use My Station."));
                        });
            }
        }

        // Row 4 controls
        GuiManager.bind(inv, actions, 27,
                GuiManager.makeButton(Material.ARROW, "<yellow>Back to Dashboard", List.of("<gray>Return")),
                () -> {
                    ActiveVehicle cur = vehicleManager.getActiveVehicle(active.getVehicleUuid()).orElse(null);
                    if (cur != null) gui.openVehicleDashboard(player, cur);
                    else player.closeInventory();
                });

        GuiManager.bind(inv, actions, 29,
                GuiManager.makeButton(Material.BARRIER,
                        curStation == null ? "<green>✔ Radio OFF" : "<red>⏹ Turn Radio OFF",
                        List.of(curStation == null ? "<gray>Already off" : "<yellow>Click <gray>to turn off vehicle radio")),
                () -> {
                    ActiveVehicle cur = vehicleManager.getActiveVehicle(active.getVehicleUuid()).orElse(null);
                    if (cur == null) { player.closeInventory(); return; }
                    radioManager.setStation(cur, null);
                    vehicleManager.saveOwnedVehicle(cur.getOwnedVehicle());
                    player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 0.9f);
                    MessageService.sendOrFallback(ms, player, "radio-turned-off",
                            Map.of(), "<gray>♪ Radio turned OFF.");
                    openRadioPickerMenu(player, cur);
                });

        // Slot 31: Save Song to My Station (permission-gated)
        if (curStation != null && radioManager.supportsMyStation()) {
            String curTrackId = radioManager.getCurrentTrackId(curStation);
            if (curTrackId != null) {
                if (player.hasPermission("cityradio.mystation")) {
                    boolean saved = radioManager.isTrackSaved(player.getUniqueId(), curTrackId);
                    String trackLabel = radioManager.getTrackDisplayLabel(curTrackId);
                    GuiManager.bind(inv, actions, 31,
                            GuiManager.makeButton(saved ? Material.EMERALD : Material.WRITABLE_BOOK,
                                    saved ? "<green>✔ Saved in My Station" : "<gold>★ Save Song",
                                    List.of("<gray>Current: <white>" + trackLabel,
                                            saved ? "<yellow>Click <gray>to remove from My Station"
                                                  : "<yellow>Click <gray>to add to My Station")),
                            () -> {
                                ActiveVehicle cur = vehicleManager.getActiveVehicle(active.getVehicleUuid()).orElse(null);
                                if (cur == null) { player.closeInventory(); return; }
                                if (radioManager.isTrackSaved(player.getUniqueId(), curTrackId)) {
                                    radioManager.removeSavedTrack(player.getUniqueId(), curTrackId);
                                    player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 0.9f);
                                    player.sendMessage(GuiManager.noItalic("<gray>Removed <gold>" + trackLabel + "</gold> from your My Station."));
                                } else if (radioManager.saveTrack(player.getUniqueId(), curTrackId)) {
                                    player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.8f, 1.3f);
                                    player.sendMessage(GuiManager.noItalic("<green>Saved <gold>" + trackLabel + "</gold> to your My Station."));
                                } else {
                                    player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.7f, 0.7f);
                                    player.sendMessage(GuiManager.noItalic("<red>Could not save that song (your My Station may be full)."));
                                }
                                openRadioPickerMenu(player, cur);
                            });
                } else {
                    GuiManager.bind(inv, actions, 31,
                            GuiManager.makeButton(Material.GRAY_DYE, "<gray>★ Save Song (Locked)",
                                    List.of("<gray>Requires permission: <white>cityradio.mystation")),
                            () -> {
                                player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.7f, 0.7f);
                                player.sendMessage(GuiManager.noItalic("<red>You need <white>cityradio.mystation</white> to save songs."));
                            });
                }
            }
        }

        PlayerPrefsManager prefs = gui.getPrefsManager();
        boolean muted = prefs != null && prefs.isRadioMuted(player.getUniqueId());
        GuiManager.bind(inv, actions, 33,
                GuiManager.makeButton(muted ? Material.RED_DYE : Material.LIME_DYE,
                        muted ? "<yellow>Personal Radio: MUTED" : "<green>Personal Radio: ON",
                        List.of("<gray>Only affects what YOU hear", "<yellow>Click <gray>to toggle personal mute")),
                () -> {
                    ActiveVehicle cur = vehicleManager.getActiveVehicle(active.getVehicleUuid()).orElse(null);
                    if (cur == null) { player.closeInventory(); return; }
                    if (gui.getPrefsManager() != null) {
                        boolean nowMuted = gui.getPrefsManager().toggleRadioMuted(player.getUniqueId());
                        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, nowMuted ? 0.8f : 1.3f);
                        MessageService.sendOrFallback(ms, player,
                                nowMuted ? "radio-muted" : "radio-unmuted", Map.of(),
                                nowMuted ? "<yellow>Personal car radio audio MUTED." : "<green>Personal car radio audio UNMUTED.");
                    }
                    openRadioPickerMenu(player, cur);
                });

        GuiManager.bind(inv, actions, 35,
                GuiManager.makeButton(Material.BARRIER, "<red>Close", List.of("<gray>Close menu")),
                player::closeInventory);
        player.openInventory(inv);
    }

    private void openMyStationTracksMenu(Player player, ActiveVehicle active) {
        if (!player.hasPermission("cityradio.mystation")) {
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.7f, 0.7f);
            player.sendMessage(GuiManager.noItalic("<red>You need <white>cityradio.mystation</white> to manage My Station."));
            return;
        }
        OwnedVehicle ov = active.getOwnedVehicle();
        List<Map<String, String>> saved = radioManager.getSavedTrackDescriptors(player.getUniqueId());
        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.RADIO_PICKER, active.getVehicleUuid(), ov.getGarageName(), null, 0, List.of(), List.of(), actions
        );
        Inventory inv = Bukkit.createInventory(holder, 54, GuiManager.noItalic("<dark_gray>My Station — Saved Songs"));
        GuiManager.fillRange(inv, 0, 53);

        if (saved.isEmpty()) {
            inv.setItem(22, GuiManager.makeButton(Material.PAPER, "<gray>No Saved Songs",
                    List.of("<gray>Click Save Song in the Car Radio menu", "<gray>while a NoteBlock song is playing.")));
        } else {
            int max = Math.min(saved.size(), 36);
            for (int i = 0; i < max; i++) {
                Map<String, String> track = saved.get(i);
                String trackId = track.get("id");
                String label = track.get("label");
                GuiManager.bind(inv, actions, 9 + i,
                        GuiManager.makeButton(Material.NOTE_BLOCK, "<light_purple>♪ " + label,
                                List.of("<gray>ID: " + trackId, "<red>Click to remove")),
                        () -> {
                            ActiveVehicle cur = vehicleManager.getActiveVehicle(active.getVehicleUuid()).orElse(null);
                            if (cur == null) { player.closeInventory(); return; }
                            radioManager.removeSavedTrack(player.getUniqueId(), trackId);
                            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 0.9f);
                            player.sendMessage(GuiManager.noItalic("<gray>Removed <gold>" + label + "</gold> from your My Station."));
                            openMyStationTracksMenu(player, cur);
                        });
            }
        }

        GuiManager.bind(inv, actions, 45,
                GuiManager.makeButton(Material.ARROW, "<yellow>Back", List.of("<gray>Return to Car Radio Stations")),
                () -> {
                    ActiveVehicle cur = vehicleManager.getActiveVehicle(active.getVehicleUuid()).orElse(null);
                    if (cur != null) openRadioPickerMenu(player, cur);
                    else player.closeInventory();
                });

        if (!saved.isEmpty()) {
            String personalId = radioManager.getPersonalStationId(player.getUniqueId());
            GuiManager.bind(inv, actions, 49,
                    GuiManager.makeButton(Material.NETHER_STAR, "<green>▶ Play My Station",
                            List.of("<gray>Shuffle all " + saved.size() + " saved songs.")),
                    () -> {
                        ActiveVehicle cur = vehicleManager.getActiveVehicle(active.getVehicleUuid()).orElse(null);
                        if (cur == null) { player.closeInventory(); return; }
                        if (personalId != null && radioManager.setStation(cur, personalId)) {
                            vehicleManager.saveOwnedVehicle(cur.getOwnedVehicle());
                            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.8f, 1.3f);
                            MessageService.sendOrFallback(gui.getMessageService(), player, "radio-station-set",
                                    Map.of("station", "My Station"),
                                    "<light_purple>♪ Radio tuned to <gold>%station%</gold>.");
                        }
                        openRadioPickerMenu(player, cur);
                    });
        }
        player.openInventory(inv);
    }

    // =========================================================================
    // 5. DRIVER PREFERENCES GUI (5 toggles, zero ghost-click filler panes)
    // =========================================================================

    void openPrefsMenu(Player player) {
        openPrefsMenu(player, null);
    }

    void openPrefsMenu(Player player, UUID returnVehicleUuid) {
        PlayerPrefsManager prefsMgr = gui.getPrefsManager();
        PlayerPrefsManager.PlayerPrefs prefs = prefsMgr != null ? prefsMgr.get(player.getUniqueId()) : PlayerPrefsManager.PlayerPrefs.DEFAULT;
        MessageService ms = gui.getMessageService();

        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        CityMenuHolder holder = new CityMenuHolder(MenuType.PREFS, returnVehicleUuid, null, null, 0, List.of(), List.of(), actions);
        Inventory inv = Bukkit.createInventory(holder, 27, GuiManager.noItalic("<dark_gray>⚙ Driver Preferences"));
        GuiManager.fillRange(inv, 0, 26);

        GuiManager.bind(inv, actions, 11,
                GuiManager.makeButton(Material.PAINTING,
                        "<gold>📊 HUD Mode: <white>" + prefs.hudMode().name(),
                        List.of(
                                "<gray>Modes: FULL · COMPACT · MINIMAL · OFF",
                                "<gray>Speed units: <aqua>MPH / miles</aqua>",
                                "<yellow>Click <gray>to cycle HUD style"
                        )),
                () -> {
                    if (prefsMgr == null) return;
                    var next = prefsMgr.cycleHudMode(player.getUniqueId());
                    player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.25f);
                    MessageService.sendOrFallback(ms, player, "prefs-updated",
                            Map.of("summary", "HUD mode → " + next.name()),
                            "<green>✔ Preferences updated: <aqua>%summary%</aqua>");
                    openPrefsMenu(player, returnVehicleUuid);
                });

        GuiManager.bind(inv, actions, 12,
                GuiManager.makeButton(prefs.radioMuted() ? Material.RED_DYE : Material.LIME_DYE,
                        prefs.radioMuted() ? "<yellow>🔇 Car Radio Audio: MUTED" : "<green>🔊 Car Radio Audio: ON",
                        List.of(
                                "<gray>Mute or unmute all nearby vehicle radios",
                                "<yellow>Click <gray>to toggle"
                        )),
                () -> {
                    if (prefsMgr == null) return;
                    boolean muted = prefsMgr.toggleRadioMuted(player.getUniqueId());
                    player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, muted ? 0.8f : 1.3f);
                    MessageService.sendOrFallback(ms, player,
                            muted ? "radio-muted" : "radio-unmuted", Map.of(),
                            muted ? "<yellow>🔇 Personal car radio audio MUTED." : "<green>🔊 Personal car radio audio UNMUTED.");
                    openPrefsMenu(player, returnVehicleUuid);
                });

        GuiManager.bind(inv, actions, 13,
                GuiManager.makeButton(prefs.engineMuted() ? Material.GRAY_DYE : Material.NOTE_BLOCK,
                        prefs.engineMuted() ? "<yellow>🔇 Engine Sounds: MUTED" : "<green>🔊 Engine Sounds: ON",
                        List.of(
                                "<gray>Mute or unmute nearby vehicle engine audio",
                                "<yellow>Click <gray>to toggle"
                        )),
                () -> {
                    if (prefsMgr == null) return;
                    boolean muted = prefsMgr.toggleEngineMuted(player.getUniqueId());
                    player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, muted ? 0.8f : 1.3f);
                    MessageService.sendOrFallback(ms, player, "prefs-engine-toggled",
                            Map.of("state", muted ? "MUTED" : "ON"),
                            "<aqua>🔊 Engine sounds turned <gold>%state%</gold>.");
                    openPrefsMenu(player, returnVehicleUuid);
                });

        GuiManager.bind(inv, actions, 14,
                GuiManager.makeButton(prefs.showControlHints() ? Material.LANTERN : Material.SOUL_LANTERN,
                        prefs.showControlHints() ? "<green>💡 Control Hints: ON" : "<gray>💡 Control Hints: OFF",
                        List.of(
                                "<gray>Show keybind tips when entering vehicles",
                                "<yellow>Click <gray>to toggle"
                        )),
                () -> {
                    if (prefsMgr == null) return;
                    boolean on = prefsMgr.toggleShowControlHints(player.getUniqueId());
                    player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, on ? 1.3f : 0.8f);
                    MessageService.sendOrFallback(ms, player, "prefs-updated",
                            Map.of("summary", "Control hints → " + (on ? "ON" : "OFF")),
                            "<green>✔ Preferences updated: <aqua>%summary%</aqua>");
                    openPrefsMenu(player, returnVehicleUuid);
                });

        GuiManager.bind(inv, actions, 15,
                GuiManager.makeButton(prefs.lowFuelWarnings() ? Material.BLAZE_POWDER : Material.GUNPOWDER,
                        prefs.lowFuelWarnings() ? "<green>⛽ Low-Fuel Warnings: ON" : "<gray>⛽ Low-Fuel Warnings: OFF",
                        List.of(
                                "<gray>Alert at 20% and 10% fuel or battery",
                                "<yellow>Click <gray>to toggle"
                        )),
                () -> {
                    if (prefsMgr == null) return;
                    boolean on = prefsMgr.toggleLowFuelWarnings(player.getUniqueId());
                    player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, on ? 1.3f : 0.8f);
                    MessageService.sendOrFallback(ms, player, "prefs-updated",
                            Map.of("summary", "Low-fuel warnings → " + (on ? "ON" : "OFF")),
                            "<green>✔ Preferences updated: <aqua>%summary%</aqua>");
                    openPrefsMenu(player, returnVehicleUuid);
                });

        GuiManager.bind(inv, actions, 16,
                GuiManager.makeButton(prefs.lowFpsMode() ? Material.FEATHER : Material.IRON_INGOT,
                        prefs.lowFpsMode() ? "<green>⚡ Low-FPS Mode: ON" : "<gray>⚡ Low-FPS Mode: OFF",
                        List.of(
                                "<gray>Shorter draw/detail/sign culling,",
                                "<gray>tighter parked car cap, and hides",
                                "<gray>bystander underglow & headlight beams",
                                "<yellow>Click <gray>to toggle"
                        )),
                () -> {
                    if (prefsMgr == null) return;
                    boolean on = prefsMgr.toggleLowFpsMode(player.getUniqueId());
                    gui.refreshVisibilityForPlayer(player);
                    player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, on ? 1.3f : 0.8f);
                    MessageService.sendOrFallback(ms, player, "prefs-updated",
                            Map.of("summary", "Low-FPS mode → " + (on ? "ON" : "OFF")),
                            "<green>✔ Preferences updated: <aqua>%summary%</aqua>");
                    openPrefsMenu(player, returnVehicleUuid);
                });

        GuiManager.bind(inv, actions, 18,
                GuiManager.makeButton(Material.ARROW,
                        returnVehicleUuid != null ? "<yellow>⬅ Back to Dashboard" : "<yellow>⬅ Back to Garage",
                        List.of("<gray>Return")),
                () -> {
                    if (returnVehicleUuid != null) {
                        ActiveVehicle av = vehicleManager.getActiveVehicle(returnVehicleUuid).orElse(null);
                        if (av != null) {
                            gui.openVehicleDashboard(player, av);
                            return;
                        }
                    }
                    gui.openGarageMenu(player, vehicleManager.getOrCreatePersonalGarage(player.getUniqueId()));
                });
        GuiManager.bind(inv, actions, 22,
                GuiManager.makeButton(Material.BARRIER, "<red>✖ Close", List.of("<gray>Close menu")),
                player::closeInventory);
        player.openInventory(inv);
    }

    // =========================================================================
    // 6. MOVE VEHICLE TO GARAGE GUI
    // =========================================================================

    void openMoveToGarageMenu(Player player, OwnedVehicle ov) {
        List<Garage> targets = new ArrayList<>();
        Garage personal = vehicleManager.getOrCreatePersonalGarage(player.getUniqueId());
        targets.add(personal);
        for (Garage g : vehicleManager.getAccessibleGarages(player.getUniqueId())) {
            if (!g.getName().equalsIgnoreCase(personal.getName())) {
                targets.add(g);
            }
        }
        List<String> garageNames = targets.stream().map(Garage::getName).toList();
        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.MOVE_TO_GARAGE, ov.getVehicleUuid(), ov.getGarageName(), null, 0, List.of(), garageNames, actions
        );
        Inventory inv = Bukkit.createInventory(holder, 36, GuiManager.noItalic("<dark_gray>🏘 Move Vehicle to Garage"));
        int slot = 0;
        for (Garage g : targets) {
            if (slot >= 27) break;
            String destName = g.getName();
            boolean current = destName.equalsIgnoreCase(ov.getGarageName());
            Material mat = current ? Material.LIME_CONCRETE : (g.isPersonal() ? Material.ENDER_CHEST : Material.CHEST);
            GuiManager.bind(inv, actions, slot++,
                    GuiManager.makeButton(mat,
                            (current ? "<green>✔ " : "<aqua>🏘 ") + g.getDisplayName(),
                            List.of(
                                    "<gray>ID: <white>" + destName + " <dark_gray>(" + (g.isPersonal() ? "Personal" : "Shared/Corp") + ")",
                                    "<gray>Vehicles: <white>" + g.getVehicleUuids().size(),
                                    current ? "<green>Current garage" : "<yellow>Click <gray>to move vehicle here"
                            )),
                    () -> {
                        OwnedVehicle cur = vehicleManager.getOwnedVehicle(ov.getVehicleUuid()).orElse(null);
                        if (cur == null) { player.closeInventory(); return; }
                        if (CityPermissions.isTitleLocked(cur) && !CityPermissions.isAdmin(player)) {
                            player.sendMessage(GuiManager.mm("<red>⚠ " + MessageService.escape(CityPermissions.describeTitleLock(cur))));
                            return;
                        }
                        if (!player.getUniqueId().equals(cur.getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
                            player.sendMessage(GuiManager.mm("<red>Only the vehicle owner can transfer it between garages."));
                            return;
                        }
                        Garage dest = vehicleManager.getGarage(destName).orElse(null);
                        if (dest == null) return;
                        if (dest.getName().equalsIgnoreCase(cur.getGarageName())) {
                            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 0.9f);
                            return;
                        }
                        vehicleManager.getGarage(cur.getGarageName()).ifPresent(old -> {
                            old.getVehicleUuids().remove(cur.getVehicleUuid());
                            vehicleManager.saveGarage(old);
                        });
                        cur.setGarageName(dest.getName());
                        dest.getVehicleUuids().add(cur.getVehicleUuid());
                        vehicleManager.saveGarage(dest);
                        vehicleManager.saveOwnedVehicle(cur);
                        player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.3f);
                        String vName = cur.getCustomName() != null ? cur.getCustomName() : cur.getTemplateId();
                        MessageService.sendOrFallback(gui.getMessageService(), player, "garage-moved",
                                Map.of("name", vName, "garage", dest.getDisplayName()),
                                "<green>✔ Moved <gold>%name%</gold> to garage <aqua>%garage%</aqua>.");
                        openMoveToGarageMenu(player, cur);
                    });
        }
        GuiManager.fillRange(inv, 27, 35);
        GuiManager.bind(inv, actions, 31,
                GuiManager.makeButton(Material.ARROW, "<yellow>⬅ Back", List.of("<gray>Return to Upgrades / Garage")),
                () -> {
                    OwnedVehicle cur = vehicleManager.getOwnedVehicle(ov.getVehicleUuid()).orElse(null);
                    if (cur != null) gui.openUpgradeTuningMenu(player, cur);
                    else player.closeInventory();
                });
        GuiManager.bind(inv, actions, 35,
                GuiManager.makeButton(Material.BARRIER, "<red>✖ Close", List.of("<gray>Close menu")),
                player::closeInventory);
        player.openInventory(inv);
    }
}
