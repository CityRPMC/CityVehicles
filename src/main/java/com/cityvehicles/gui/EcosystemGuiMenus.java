package com.cityvehicles.gui;

import com.cityvehicles.agreement.AgreementManager;
import com.cityvehicles.agreement.VehicleAgreement;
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
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.Inventory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Interactive ecosystem & QOL GUIs extracted from {@link GuiManager}:
 * Tickets & Fines, Contracts (Rent/Lease/Finance), Access & Keys (Shared Drivers + Spouse + Re-Key),
 * Radio Station Picker, and Driver Preferences.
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
        CityMenuHolder holder = new CityMenuHolder(MenuType.TICKETS, null, null, null, safePage, List.of(), slotIds);
        Inventory inv = Bukkit.createInventory(holder, 54,
                GuiManager.noItalic("<dark_gray>💳 Unpaid Tickets <gray>(" + (safePage + 1) + "/" + totalPages + ")"));

        boolean canWaive = CityPermissions.isAdmin(player) || CityPermissions.isPolice(player);
        if (pageItems.isEmpty()) {
            inv.setItem(22, GuiManager.makeButton(Material.EMERALD_BLOCK,
                    "<green>✔ No Unpaid Tickets!",
                    List.of("<gray>Your driving record is completely clean.")));
        } else {
            int slot = 0;
            for (TicketRow t : pageItems) {
                List<String> lore = new ArrayList<>();
                lore.add("<gray>Plate: <yellow>" + (t.plate() != null ? t.plate() : "N/A"));
                lore.add("<gray>Amount: <red>" + economy.format(t.amount()));
                lore.add("<gray>Issuer: <white>" + (t.issuer() != null ? t.issuer() : "System"));
                lore.add("<gray>Reason: <white>" + (t.reason() != null ? t.reason() : "Violation"));
                lore.add("<green>Left-Click <gray>to pay ticket");
                if (canWaive) {
                    lore.add("<aqua>Right-Click <gray>to waive (Police/Admin)");
                }
                inv.setItem(slot++, GuiManager.makeButton(Material.PAPER, "<gold>Ticket #" + t.id(), lore));
            }
        }

        GuiManager.fillRange(inv, 45, 53);
        inv.setItem(45, GuiManager.makeButton(Material.ARROW, "<yellow>⬅ Back to Garage", List.of("<gray>Return to your Personal Garage")));
        if (safePage > 0) {
            inv.setItem(46, GuiManager.makeButton(Material.SPECTRAL_ARROW, "<yellow>⬅ Previous Page", List.of("<gray>Page " + safePage)));
        }
        if (!open.isEmpty()) {
            double total = ticketManager.outstandingTotal(player.getUniqueId());
            inv.setItem(49, GuiManager.makeButton(Material.GOLD_INGOT,
                    "<gold><bold>💳 Pay All (" + economy.format(total) + ")</bold>",
                    List.of("<gray>Unpaid count: <yellow>" + open.size(), "<green>Click <gray>to pay all tickets at once")));
        }
        if (safePage + 1 < totalPages) {
            inv.setItem(52, GuiManager.makeButton(Material.SPECTRAL_ARROW, "<yellow>➡ Next Page", List.of("<gray>Page " + (safePage + 2))));
        }
        inv.setItem(53, GuiManager.makeButton(Material.BARRIER, "<red>✖ Close", List.of("<gray>Close menu")));
        player.openInventory(inv);
    }

    void handleTicketsClick(Player player, CityMenuHolder holder, int slot, ClickType clickType) {
        TicketManager ticketManager = gui.getTicketManager();
        CityTaxesBridge taxes = gui.getTaxesBridge();
        MessageService ms = gui.getMessageService();
        if (slot == 45) {
            Garage g = vehicleManager.getOrCreatePersonalGarage(player.getUniqueId());
            gui.openGarageMenu(player, g);
            return;
        }
        if (slot == 46 && holder.page() > 0) {
            openTicketsMenu(player, holder.page() - 1);
            return;
        }
        if (slot == 52) {
            openTicketsMenu(player, holder.page() + 1);
            return;
        }
        if (slot == 53) {
            player.closeInventory();
            return;
        }
        if (ticketManager == null) return;
        if (slot == 49) {
            List<TicketRow> open = ticketManager.outstandingForOwner(player.getUniqueId());
            if (open.isEmpty()) return;
            int paid = 0;
            double totalPaid = 0.0;
            for (TicketRow t : open) {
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
            return;
        }
        if (slot < holder.slotTemplates().size()) {
            long id;
            try {
                id = Long.parseLong(holder.slotTemplates().get(slot));
            } catch (NumberFormatException ignored) {
                return;
            }
            TicketRow row = ticketManager.get(id).orElse(null);
            if (row == null) {
                openTicketsMenu(player, holder.page());
                return;
            }
            if (clickType.isRightClick() && (CityPermissions.isAdmin(player) || CityPermissions.isPolice(player))) {
                if (ticketManager.markPaid(id)) {
                    if (gui.getAuditLog() != null) {
                        gui.getAuditLog().log(player, "TICKET_WAIVED", null, "#" + id);
                    }
                    player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.3f);
                    MessageService.sendOrFallback(ms, player, "ticket-waived",
                            Map.of("id", id), "<green>✔ Waived ticket <gold>#%id%</gold>.");
                }
            } else if (ticketManager.pay(player, id, economy, taxes)) {
                player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.9f, 1.25f);
                MessageService.sendOrFallback(ms, player, "ticket-paid",
                        Map.of("id", id, "amount", economy.format(row.amount())),
                        "<green>✔ Paid ticket <gold>#%id%</gold> (<yellow>%amount%</yellow>).");
            } else {
                player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.8f, 1.0f);
                player.sendMessage(GuiManager.mm("<red>Could not pay ticket #" + id + " (insufficient funds or already paid)."));
            }
            openTicketsMenu(player, holder.page());
        }
    }

    // =========================================================================
    // 2. CONTRACTS GUI (PENDING OFFER + ACTIVE RENT / LEASE / FINANCE)
    // =========================================================================

    void openContractsMenu(Player player, int page) {
        AgreementManager agm = gui.getAgreementManager();
        if (agm == null) {
            player.sendMessage(GuiManager.mm("<red>Contracts are currently disabled."));
            return;
        }
        VehicleAgreement pending = agm.getPendingOffer(player.getUniqueId()).orElse(null);
        List<VehicleAgreement> active = agm.getAgreementsForPlayer(player.getUniqueId());

        List<String> entries = new ArrayList<>();
        if (pending != null) entries.add("PENDING:" + pending.id);
        for (VehicleAgreement a : active) entries.add("ACTIVE:" + a.id);

        int totalPages = Math.max(1, (int) Math.ceil((double) entries.size() / LIST_PAGE_SIZE));
        int safePage = Math.max(0, Math.min(page, totalPages - 1));
        int from = safePage * LIST_PAGE_SIZE;
        int to = Math.min(entries.size(), from + LIST_PAGE_SIZE);
        List<String> pageItems = entries.subList(from, to);

        CityMenuHolder holder = new CityMenuHolder(MenuType.CONTRACTS, null, null, null, safePage, List.of(), new ArrayList<>(pageItems));
        Inventory inv = Bukkit.createInventory(holder, 54,
                GuiManager.noItalic("<dark_gray>📄 Vehicle Contracts <gray>(" + (safePage + 1) + "/" + totalPages + ")"));

        long now = System.currentTimeMillis();
        if (pageItems.isEmpty()) {
            inv.setItem(22, GuiManager.makeButton(Material.BOOK,
                    "<gray>No Active Contracts",
                    List.of("<gray>Offer one with <yellow>/v contract <rent|lease|finance></yellow>.")));
        } else {
            int slot = 0;
            for (String token : pageItems) {
                if (token.startsWith("PENDING:") && pending != null) {
                    List<String> lore = new ArrayList<>();
                    lore.add("<aqua>Type: <white>" + pending.type.name() + " <gold>#" + pending.shortId());
                    lore.add("<gray>Plate: <yellow>" + (pending.plate != null ? pending.plate : "N/A"));
                    lore.add("<gray>Upfront: <green>" + economy.format(pending.upfrontPrice)
                            + (pending.depositAmount > 0 ? " <dark_gray>| <gray>Deposit: <gold>" + economy.format(pending.depositAmount) : ""));
                    if (pending.installmentAmount > 0) {
                        lore.add("<gray>Installment: <yellow>" + economy.format(pending.installmentAmount)
                                + (pending.type == VehicleAgreement.Type.FINANCE ? " x" + pending.installmentsRemaining : ""));
                    }
                    lore.add("<green>Left-Click <gray>to ACCEPT offer");
                    lore.add("<red>Right-Click <gray>to DECLINE offer");
                    inv.setItem(slot++, GuiManager.makeButton(Material.NETHER_STAR, "<gold>★ Pending Contract Offer", lore));
                } else {
                    String id = token.substring("ACTIVE:".length());
                    VehicleAgreement a = active.stream().filter(x -> x.id.equals(id)).findFirst().orElse(null);
                    if (a == null) continue;
                    boolean isLessor = player.getUniqueId().toString().equals(a.lessorUuid);
                    List<String> lore = new ArrayList<>();
                    lore.add("<gray>Role: <white>" + (isLessor ? "OWNER (Lessor)" : "LESSEE"));
                    lore.add("<gray>Plate: <yellow>" + (a.plate != null ? a.plate : "N/A"));
                    if (a.type == VehicleAgreement.Type.FINANCE) {
                        lore.add("<gray>Balance: <gold>" + economy.format(a.remainingBalance)
                                + " <dark_gray>(" + a.installmentsRemaining + " left)");
                        if (!isLessor) {
                            lore.add("<green>Left-Click <gray>to pay next installment");
                            lore.add("<aqua>Right-Click <gray>to pay full balance");
                        } else {
                            lore.add("<yellow>Left-Click <gray>to request mutual cancel");
                        }
                    } else {
                        lore.add("<gray>Time left: <aqua>" + AgreementManager.formatTimeRemaining(a.endsAt, now));
                        if (a.escrowHeld > 0) {
                            lore.add("<gray>Escrow deposit: <gold>" + economy.format(a.escrowHeld));
                        }
                        if (!isLessor) {
                            lore.add("<yellow>Left-Click <gray>to return vehicle early");
                            lore.add("<red>Right-Click <gray>to request mutual cancel");
                        } else {
                            lore.add("<yellow>Left-Click <gray>to request mutual cancel");
                        }
                    }
                    Material mat = a.type == VehicleAgreement.Type.FINANCE ? Material.GOLD_BLOCK : Material.WRITABLE_BOOK;
                    inv.setItem(slot++, GuiManager.makeButton(mat, "<aqua>" + a.type.name() + " #" + a.shortId(), lore));
                }
            }
        }

        GuiManager.fillRange(inv, 45, 53);
        inv.setItem(45, GuiManager.makeButton(Material.ARROW, "<yellow>⬅ Back to Garage", List.of("<gray>Return to your Personal Garage")));
        if (safePage > 0) {
            inv.setItem(46, GuiManager.makeButton(Material.SPECTRAL_ARROW, "<yellow>⬅ Previous Page", List.of("<gray>Page " + safePage)));
        }
        inv.setItem(49, GuiManager.makeButton(Material.PAPER, "<gold>Contract Summary", List.of(
                "<gray>Active: <white>" + active.size(),
                "<gray>Pending offer: " + (pending != null ? "<green>YES" : "<dark_gray>None"))));
        if (safePage + 1 < totalPages) {
            inv.setItem(52, GuiManager.makeButton(Material.SPECTRAL_ARROW, "<yellow>➡ Next Page", List.of("<gray>Page " + (safePage + 2))));
        }
        inv.setItem(53, GuiManager.makeButton(Material.BARRIER, "<red>✖ Close", List.of("<gray>Close menu")));
        player.openInventory(inv);
    }

    void handleContractsClick(Player player, CityMenuHolder holder, int slot, ClickType clickType) {
        AgreementManager agm = gui.getAgreementManager();
        if (slot == 45) {
            Garage g = vehicleManager.getOrCreatePersonalGarage(player.getUniqueId());
            gui.openGarageMenu(player, g);
            return;
        }
        if (slot == 46 && holder.page() > 0) {
            openContractsMenu(player, holder.page() - 1);
            return;
        }
        if (slot == 52) {
            openContractsMenu(player, holder.page() + 1);
            return;
        }
        if (slot == 53) {
            player.closeInventory();
            return;
        }
        if (agm == null || slot >= holder.slotTemplates().size()) return;
        String token = holder.slotTemplates().get(slot);
        if (token.startsWith("PENDING:")) {
            if (clickType.isRightClick()) {
                agm.declinePendingOffer(player);
            } else {
                agm.acceptPendingOffer(player);
            }
            openContractsMenu(player, holder.page());
            return;
        }
        if (token.startsWith("ACTIVE:")) {
            String id = token.substring("ACTIVE:".length());
            VehicleAgreement a = agm.getAgreementsForPlayer(player.getUniqueId()).stream()
                    .filter(x -> x.id.equals(id)).findFirst().orElse(null);
            if (a == null) {
                openContractsMenu(player, holder.page());
                return;
            }
            boolean isLessor = player.getUniqueId().toString().equals(a.lessorUuid);
            if (isLessor) {
                agm.requestMutualCancel(player, a.id);
            } else if (a.type == VehicleAgreement.Type.FINANCE) {
                agm.payFinance(player, a.id, clickType.isRightClick());
            } else if (clickType.isRightClick()) {
                agm.requestMutualCancel(player, a.id);
            } else {
                agm.returnEarly(player, a.id);
            }
            openContractsMenu(player, holder.page());
        }
    }

    // =========================================================================
    // 3. ACCESS & KEYS GUI (SHARED DRIVERS + SPOUSE STATUS + RE-KEY)
    // =========================================================================

    void openSharedDriversMenu(Player player, OwnedVehicle ov) {
        List<UUID> drivers = new ArrayList<>(ov.getSharedDrivers());
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.SHARED_DRIVERS, ov.getVehicleUuid(), ov.getGarageName(), null, 0, drivers, List.of()
        );
        Inventory inv = Bukkit.createInventory(holder, 54, GuiManager.noItalic(
                "<dark_gray>🔑 Access & Keys: <gold>" + (ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId())));
        int slot = 0;
        for (UUID uid : drivers) {
            if (slot >= 45) break;
            var off = Bukkit.getOfflinePlayer(uid);
            String name = off.getName() != null ? off.getName() : uid.toString().substring(0, 8);
            inv.setItem(slot++, GuiManager.makePlayerHead(uid, "<green>" + name, List.of(
                    "<gray>Allowed to drive & lock this vehicle",
                    "<red>Click <gray>to remove driver access"
            )));
        }

        GuiManager.fillRange(inv, 45, 53);
        inv.setItem(45, GuiManager.makeButton(Material.ARROW, "<yellow>⬅ Back", List.of("<gray>Return to Tuning Menu")));
        inv.setItem(47, GuiManager.makeButton(ov.isLocked() ? Material.IRON_DOOR : Material.OAK_DOOR,
                ov.isLocked() ? "<red>🔒 Doors: LOCKED" : "<green>🔓 Doors: UNLOCKED",
                List.of("<yellow>Click <gray>to toggle vehicle lock")));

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
        inv.setItem(49, GuiManager.makeButton(Material.EMERALD, "<green>➕ Add Online Player", List.of("<gray>Pick an online player to share this vehicle with")));
        inv.setItem(51, GuiManager.makeButton(Material.TRIPWIRE_HOOK, "<gold>🔑 Re-Key Vehicle Locks", List.of(
                "<gray>Current key gen: <white>#" + ov.getKeyGeneration(),
                "<gray>Invalidates ALL old keys/keyfobs",
                "<yellow>Click <gray>to re-key & receive fresh key")));
        inv.setItem(53, GuiManager.makeButton(Material.BARRIER, "<red>✖ Close", List.of("<gray>Close menu")));
        player.openInventory(inv);
    }

    void openAddSharedDriverMenu(Player player, OwnedVehicle ov) {
        List<UUID> candidates = new ArrayList<>();
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (online.getUniqueId().equals(ov.getOwnerUuid())) continue;
            if (ov.isSharedDriver(online.getUniqueId())) continue;
            candidates.add(online.getUniqueId());
        }
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.ADD_SHARED_DRIVER, ov.getVehicleUuid(), ov.getGarageName(), null, 0, candidates, List.of()
        );
        Inventory inv = Bukkit.createInventory(holder, 54, GuiManager.noItalic("<dark_gray>➕ Add Shared Driver"));
        int slot = 0;
        for (UUID uid : candidates) {
            if (slot >= 45) break;
            Player online = Bukkit.getPlayer(uid);
            String name = online != null ? online.getName() : uid.toString().substring(0, 8);
            inv.setItem(slot++, GuiManager.makePlayerHead(uid, "<aqua>" + name, List.of("<yellow>Click <gray>to allow driving this vehicle")));
        }
        GuiManager.fillRange(inv, 45, 53);
        inv.setItem(45, GuiManager.makeButton(Material.ARROW, "<yellow>⬅ Back to Access & Keys", List.of("<gray>Return")));
        player.openInventory(inv);
    }

    void handleSharedDriversClick(Player player, CityMenuHolder holder, int slot) {
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(holder.targetVehicleUuid()).orElse(null);
        if (ov == null) {
            player.closeInventory();
            return;
        }
        if (slot == 45) {
            gui.openUpgradeTuningMenu(player, ov);
            return;
        }
        if (slot == 47) {
            if (!player.getUniqueId().equals(ov.getOwnerUuid()) && !CityPermissions.isAdmin(player)) return;
            ov.setLocked(!ov.isLocked());
            vehicleManager.saveOwnedVehicle(ov);
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 0.8f, ov.isLocked() ? 0.8f : 1.4f);
            openSharedDriversMenu(player, ov);
            return;
        }
        if (slot == 49) {
            openAddSharedDriverMenu(player, ov);
            return;
        }
        if (slot == 51) {
            if (!player.getUniqueId().equals(ov.getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
                player.sendMessage(GuiManager.mm("<red>Only the owner can re-key this vehicle."));
                return;
            }
            if (CityPermissions.isTitleLocked(ov) && !CityPermissions.isAdmin(player)) {
                player.sendMessage(GuiManager.mm("<red>⚠ " + CityPermissions.describeTitleLock(ov)));
                return;
            }
            ov.rekey();
            vehicleManager.saveOwnedVehicle(ov);
            AuditLog auditLog = gui.getAuditLog();
            if (auditLog != null) {
                auditLog.log(player, "VEHICLE_REKEY", ov, "gen=" + ov.getKeyGeneration());
            }
            var tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);
            VehicleItemManager.giveItemOrDrop(player, itemManager.createUnifiedKey(tpl, ov));
            player.playSound(player.getLocation(), Sound.BLOCK_IRON_DOOR_CLOSE, 0.9f, 1.3f);
            MessageService.sendOrFallback(gui.getMessageService(), player, "vehicle-rekeyed",
                    Map.of("plate", ov.getLicensePlate() != null ? ov.getLicensePlate() : ov.getTemplateId()),
                    "<green>🔑 Re-keyed <white>%plate%</white>! All previous keys/keyfobs are now invalid.");
            openSharedDriversMenu(player, ov);
            return;
        }
        if (slot == 53) {
            player.closeInventory();
            return;
        }
        if (slot < holder.slotVehicles().size()) {
            UUID targetUid = holder.slotVehicles().get(slot);
            if (ov.removeSharedDriver(targetUid)) {
                vehicleManager.saveOwnedVehicle(ov);
                player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 0.8f);
                var off = Bukkit.getOfflinePlayer(targetUid);
                player.sendMessage(GuiManager.mm("<yellow>Removed <white>" + (off.getName() != null ? off.getName() : targetUid) + "</white> from shared drivers."));
            }
            openSharedDriversMenu(player, ov);
        }
    }

    void handleAddSharedDriverClick(Player player, CityMenuHolder holder, int slot) {
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(holder.targetVehicleUuid()).orElse(null);
        if (ov == null) {
            player.closeInventory();
            return;
        }
        if (slot == 45) {
            openSharedDriversMenu(player, ov);
            return;
        }
        if (slot < holder.slotVehicles().size()) {
            UUID targetUid = holder.slotVehicles().get(slot);
            if (ov.addSharedDriver(targetUid)) {
                vehicleManager.saveOwnedVehicle(ov);
                player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.9f, 1.3f);
                var target = Bukkit.getPlayer(targetUid);
                String name = target != null ? target.getName() : targetUid.toString().substring(0, 8);
                player.sendMessage(GuiManager.mm("<green>✔ Added <gold>" + name + "</gold> as a shared driver on <white>" + ov.getLicensePlate() + "</white>!"));
                if (target != null) {
                    target.sendMessage(GuiManager.mm("<green>🔑 <gold>" + player.getName() + "</gold> shared their vehicle (<white>" + ov.getLicensePlate() + "</white>) with you!"));
                }
            }
            openSharedDriversMenu(player, ov);
        }
    }

    // =========================================================================
    // 4. RADIO STATION PICKER GUI
    // =========================================================================

    void openRadioPickerMenu(Player player, ActiveVehicle active) {
        OwnedVehicle ov = active.getOwnedVehicle();
        String curStation = ov.getActiveRadioStation();
        List<RadioManager.RadioStation> stations = new ArrayList<>(radioManager.getStations());
        List<String> stationIds = stations.stream().map(RadioManager.RadioStation::id).toList();

        CityMenuHolder holder = new CityMenuHolder(
                MenuType.RADIO_PICKER, active.getVehicleUuid(), ov.getGarageName(), null, 0, List.of(), stationIds
        );
        Inventory inv = Bukkit.createInventory(holder, 27, GuiManager.noItalic("<dark_gray>📻 Car Radio Stations"));
        GuiManager.fillRange(inv, 0, 26);

        int[] slots = {10, 11, 12, 13, 14};
        for (int i = 0; i < stations.size() && i < slots.length; i++) {
            RadioManager.RadioStation st = stations.get(i);
            boolean selected = st.id().equalsIgnoreCase(curStation);
            Material icon = switch (st.type()) {
                case NBS -> Material.NOTE_BLOCK;
                case DISC -> Material.MUSIC_DISC_PIGSTEP;
                case SYNTH -> Material.JUKEBOX;
            };
            String nowPlaying = radioManager.getNowPlaying(st.id());
            inv.setItem(slots[i], GuiManager.makeButton(icon,
                    (selected ? "<green>✔ " : "<light_purple>♪ ") + st.displayName(),
                    List.of(
                            "<gray>Now Playing: <white>" + nowPlaying,
                            selected ? "<green>Currently tuned" : "<yellow>Click <gray>to tune in"
                    )));
        }

        if (curStation != null) {
            inv.setItem(20, GuiManager.makeButton(Material.SPECTRAL_ARROW, "<aqua>⏭ Skip Track",
                    List.of("<gray>Current: <white>" + radioManager.getNowPlaying(curStation),
                            "<yellow>Click <gray>to skip to the next track")));
        }

        inv.setItem(15, GuiManager.makeButton(Material.BARRIER,
                curStation == null ? "<green>✔ Radio OFF" : "<red>⏹ Turn Radio OFF",
                List.of(curStation == null ? "<gray>Already off" : "<yellow>Click <gray>to turn off vehicle radio")));

        PlayerPrefsManager prefs = gui.getPrefsManager();
        boolean muted = prefs != null && prefs.isRadioMuted(player.getUniqueId());
        inv.setItem(16, GuiManager.makeButton(muted ? Material.RED_DYE : Material.LIME_DYE,
                muted ? "<yellow>🔇 Personal Radio: MUTED" : "<green>🔊 Personal Radio: ON",
                List.of("<gray>Only affects what YOU hear", "<yellow>Click <gray>to toggle personal mute")));

        inv.setItem(22, GuiManager.makeButton(Material.ARROW, "<yellow>⬅ Back to Dashboard", List.of("<gray>Return")));
        player.openInventory(inv);
    }

    void handleRadioPickerClick(Player player, CityMenuHolder holder, int slot) {
        ActiveVehicle active = vehicleManager.getActiveVehicle(holder.targetVehicleUuid()).orElse(null);
        if (active == null) {
            player.closeInventory();
            return;
        }
        OwnedVehicle ov = active.getOwnedVehicle();
        MessageService ms = gui.getMessageService();
        if (slot == 22) {
            gui.openVehicleDashboard(player, active);
            return;
        }
        if (slot == 20 && ov.getActiveRadioStation() != null) {
            String nextTrack = radioManager.skipTrack(ov.getActiveRadioStation());
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.35f);
            MessageService.sendOrFallback(ms, player, "radio-skipped",
                    Map.of("track", nextTrack != null ? nextTrack : "Next"),
                    "<light_purple>⏭ Now Playing: <gold>%track%</gold>");
            openRadioPickerMenu(player, active);
            return;
        }
        if (slot >= 10 && slot <= 14) {
            int idx = slot - 10;
            if (idx < holder.slotTemplates().size()) {
                String stId = holder.slotTemplates().get(idx);
                if (radioManager.setStation(active, stId)) {
                    vehicleManager.saveOwnedVehicle(ov);
                    RadioManager.RadioStation st = radioManager.getStation(stId);
                    player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.8f, 1.3f);
                    MessageService.sendOrFallback(ms, player, "radio-station-set",
                            Map.of("station", st != null ? st.displayName() : stId),
                            "<light_purple>♪ Radio tuned to <gold>%station%</gold>.");
                }
            }
            openRadioPickerMenu(player, active);
            return;
        }
        if (slot == 15) {
            radioManager.setStation(active, null);
            vehicleManager.saveOwnedVehicle(ov);
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 0.9f);
            MessageService.sendOrFallback(ms, player, "radio-turned-off",
                    Map.of(), "<gray>♪ Radio turned OFF.");
            openRadioPickerMenu(player, active);
            return;
        }
        if (slot == 16 && gui.getPrefsManager() != null) {
            boolean nowMuted = gui.getPrefsManager().toggleRadioMuted(player.getUniqueId());
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, nowMuted ? 0.8f : 1.3f);
            MessageService.sendOrFallback(ms, player,
                    nowMuted ? "radio-muted" : "radio-unmuted", Map.of(),
                    nowMuted ? "<yellow>🔇 Personal car radio audio MUTED." : "<green>🔊 Personal car radio audio UNMUTED.");
            openRadioPickerMenu(player, active);
        }
    }

    // =========================================================================
    // 5. DRIVER PREFERENCES GUI
    // =========================================================================

    void openPrefsMenu(Player player) {
        PlayerPrefsManager prefsMgr = gui.getPrefsManager();
        PlayerPrefsManager.PlayerPrefs prefs = prefsMgr != null ? prefsMgr.get(player.getUniqueId()) : PlayerPrefsManager.PlayerPrefs.DEFAULT;

        CityMenuHolder holder = new CityMenuHolder(MenuType.PREFS, null, null, null, 0, List.of(), List.of());
        Inventory inv = Bukkit.createInventory(holder, 27, GuiManager.noItalic("<dark_gray>⚙ Driver Preferences"));
        GuiManager.fillRange(inv, 0, 26);

        inv.setItem(10, GuiManager.makeButton(Material.CLOCK,
                "<aqua>⏱ Speed Units: <gold>" + PlayerPrefsManager.unitLabel(prefs.speedUnit()),
                List.of(
                        "<gray>Applies to HUD, Cruise Control,",
                        "<gray>Odometer, and Speed Camera alerts.",
                        "<yellow>Click <gray>to toggle km/h ↔ mph")));
        inv.setItem(12, GuiManager.makeButton(Material.PAINTING,
                "<gold>📊 HUD Verbosity: <white>" + prefs.hudMode().name(),
                List.of(
                        "<gray>Modes: FULL · COMPACT · MINIMAL",
                        "<yellow>Click <gray>to cycle HUD style")));
        inv.setItem(14, GuiManager.makeButton(prefs.radioMuted() ? Material.RED_DYE : Material.LIME_DYE,
                prefs.radioMuted() ? "<yellow>🔇 Car Radio Audio: MUTED" : "<green>🔊 Car Radio Audio: ON",
                List.of(
                        "<gray>Mute or unmute all nearby vehicle radios",
                        "<yellow>Click <gray>to toggle")));
        inv.setItem(16, GuiManager.makeButton(prefs.engineMuted() ? Material.GRAY_DYE : Material.NOTE_BLOCK,
                prefs.engineMuted() ? "<yellow>🔇 Engine Sounds: MUTED" : "<green>🔊 Engine Sounds: ON",
                List.of(
                        "<gray>Mute or unmute nearby vehicle engine audio",
                        "<yellow>Click <gray>to toggle")));
        inv.setItem(22, GuiManager.makeButton(Material.BARRIER, "<red>✖ Close", List.of("<gray>Close menu")));
        player.openInventory(inv);
    }

    void handlePrefsClick(Player player, int slot) {
        PlayerPrefsManager prefsMgr = gui.getPrefsManager();
        if (slot == 22) {
            player.closeInventory();
            return;
        }
        if (prefsMgr == null) return;
        MessageService ms = gui.getMessageService();
        if (slot == 10 || slot == 11) {
            var next = prefsMgr.cycleSpeedUnit(player.getUniqueId());
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.25f);
            MessageService.sendOrFallback(ms, player, "prefs-updated",
                    Map.of("summary", "Speed units → " + PlayerPrefsManager.unitLabel(next)),
                    "<green>✔ Preferences updated: <aqua>%summary%</aqua>");
            openPrefsMenu(player);
        } else if (slot == 12 || slot == 13) {
            var next = prefsMgr.cycleHudMode(player.getUniqueId());
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.25f);
            MessageService.sendOrFallback(ms, player, "prefs-updated",
                    Map.of("summary", "HUD mode → " + next.name()),
                    "<green>✔ Preferences updated: <aqua>%summary%</aqua>");
            openPrefsMenu(player);
        } else if (slot == 14 || slot == 15) {
            boolean muted = prefsMgr.toggleRadioMuted(player.getUniqueId());
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, muted ? 0.8f : 1.3f);
            MessageService.sendOrFallback(ms, player,
                    muted ? "radio-muted" : "radio-unmuted", Map.of(),
                    muted ? "<yellow>🔇 Personal car radio audio MUTED." : "<green>🔊 Personal car radio audio UNMUTED.");
            openPrefsMenu(player);
        } else if (slot == 16) {
            boolean muted = prefsMgr.toggleEngineMuted(player.getUniqueId());
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, muted ? 0.8f : 1.3f);
            MessageService.sendOrFallback(ms, player, "prefs-engine-toggled",
                    Map.of("state", muted ? "MUTED" : "ON"),
                    "<aqua>🔊 Engine sounds turned <gold>%state%</gold>.");
            openPrefsMenu(player);
        }
    }

    // =========================================================================
    // MOVE VEHICLE TO GARAGE GUI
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
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.MOVE_TO_GARAGE, ov.getVehicleUuid(), ov.getGarageName(), null, 0, List.of(), garageNames
        );
        Inventory inv = Bukkit.createInventory(holder, 36, GuiManager.noItalic("<dark_gray>🏘 Move Vehicle to Garage"));
        int slot = 0;
        for (Garage g : targets) {
            if (slot >= 27) break;
            boolean current = g.getName().equalsIgnoreCase(ov.getGarageName());
            Material mat = current ? Material.LIME_CONCRETE : (g.isPersonal() ? Material.ENDER_CHEST : Material.CHEST);
            inv.setItem(slot++, GuiManager.makeButton(mat,
                    (current ? "<green>✔ " : "<aqua>🏘 ") + g.getDisplayName(),
                    List.of(
                            "<gray>ID: <white>" + g.getName() + " <dark_gray>(" + (g.isPersonal() ? "Personal" : "Shared/Corp") + ")",
                            "<gray>Vehicles: <white>" + g.getVehicleUuids().size(),
                            current ? "<green>Current garage" : "<yellow>Click <gray>to move vehicle here"
                    )));
        }
        GuiManager.fillRange(inv, 27, 35);
        inv.setItem(31, GuiManager.makeButton(Material.ARROW, "<yellow>⬅ Back", List.of("<gray>Return to Upgrades / Garage")));
        player.openInventory(inv);
    }

    void handleMoveToGarageClick(Player player, CityMenuHolder holder, int slot) {
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(holder.targetVehicleUuid()).orElse(null);
        if (ov == null) {
            player.closeInventory();
            return;
        }
        if (slot == 31) {
            gui.openUpgradeTuningMenu(player, ov);
            return;
        }
        if (slot < 0 || slot >= holder.slotTemplates().size()) return;
        if (CityPermissions.isTitleLocked(ov) && !CityPermissions.isAdmin(player)) {
            player.sendMessage(GuiManager.mm("<red>⚠ " + MessageService.escape(CityPermissions.describeTitleLock(ov))));
            return;
        }
        if (!player.getUniqueId().equals(ov.getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
            player.sendMessage(GuiManager.mm("<red>Only the vehicle owner can transfer it between garages."));
            return;
        }
        String destName = holder.slotTemplates().get(slot);
        Garage dest = vehicleManager.getGarage(destName).orElse(null);
        if (dest == null) return;
        if (dest.getName().equalsIgnoreCase(ov.getGarageName())) {
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 0.9f);
            return;
        }
        vehicleManager.getGarage(ov.getGarageName()).ifPresent(old -> {
            old.getVehicleUuids().remove(ov.getVehicleUuid());
            vehicleManager.saveGarage(old);
        });
        ov.setGarageName(dest.getName());
        dest.getVehicleUuids().add(ov.getVehicleUuid());
        vehicleManager.saveGarage(dest);
        vehicleManager.saveOwnedVehicle(ov);
        player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.3f);
        String vName = ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId();
        MessageService.sendOrFallback(gui.getMessageService(), player, "garage-moved",
                Map.of("name", vName, "garage", dest.getDisplayName()),
                "<green>✔ Moved <gold>%name%</gold> to garage <aqua>%garage%</aqua>.");
        openMoveToGarageMenu(player, ov);
    }
}
