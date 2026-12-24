package com.cityvehicles.gui;

import com.cityvehicles.transfer.TransferManager;
import com.cityvehicles.showroom.ShowroomListingManager;
import com.cityvehicles.audit.AuditLog;
import com.cityvehicles.command.CityCommands;
import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.economy.MechanicInvoiceManager;
import com.cityvehicles.enforcement.EnforcementManager;
import com.cityvehicles.enforcement.TicketManager;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.interaction.RadioManager;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.BoneRole;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.HeadlightTint;
import com.cityvehicles.model.LicensePlateStyle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.RimDesign;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.UnderglowPreset;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VipFxWrap;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.render.BlockColorPalette;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Paginated 3D Chest GUI system for Garages, Dealership Showroom, Vehicle Dashboard,
 * Upgrades & Rims & Paint Tuning, Fuel & Utility Shop, VIP FX Wraps, and Player Handbook.
 */
public class GuiManager implements Listener {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final int GARAGE_PAGE_SIZE = 36;

    public enum MenuType {
        GARAGE_LIST,
        VEHICLE_DASHBOARD,
        UPGRADE_TUNING,
        DEALERSHIP_SHOP,
        FUEL_SHOP,
        VEHICLE_GUIDE,
        SHARED_DRIVERS,
        ADD_SHARED_DRIVER,
        MECHANIC_WORKSHOP,
        VIP_FX_PICKER,
        TICKETS,
        TRANSFERS,
        RADIO_PICKER,
        PREFS,
        MOVE_TO_GARAGE
    }

    public record CityMenuHolder(
            MenuType type,
            UUID targetVehicleUuid,
            String garageName,
            String filterKey,
            int page,
            List<UUID> slotVehicles,
            List<String> slotTemplates
    ) implements InventoryHolder {
        @Override
        public @NotNull Inventory getInventory() {
            return Bukkit.createInventory(this, 54);
        }
    }

    private final VehicleManager vehicleManager;
    private final VehicleItemManager itemManager;
    private final RadioManager radioManager;
    private final EconomyBridge economy;
    private final Supplier<FileConfiguration> configSupplier;
    private final EcosystemGuiMenus ecosystemMenus;
    private final ShopAndGuideMenus shopAndGuideMenus;
    private CityTaxesBridge taxesBridge;
    private TransferManager transferManager;
    private ShowroomListingManager showroomListingManager;
    private TicketManager ticketManager;
    private MechanicInvoiceManager mechanicInvoiceManager;
    private AuditLog auditLog;
    private EnforcementManager enforcementManager;
    private com.cityvehicles.integration.WorldGuardBridge worldGuardBridge;
    private com.cityvehicles.message.MessageService messageService;
    private com.cityvehicles.prefs.PlayerPrefsManager prefsManager;
    private com.cityvehicles.integration.CityMarriageBridge marriageBridge;
    private com.cityvehicles.showroom.GarageBayManager garageBayManager;
    private com.cityvehicles.repair.RepairManager repairManager;

    public void setGarageBayManager(com.cityvehicles.showroom.GarageBayManager garageBayManager) {
        this.garageBayManager = garageBayManager;
    }

    public void setRepairManager(com.cityvehicles.repair.RepairManager repairManager) {
        this.repairManager = repairManager;
    }

    com.cityvehicles.repair.RepairManager getRepairManager() { return repairManager; }

    public GuiManager(
            VehicleManager vehicleManager,
            VehicleItemManager itemManager,
            RadioManager radioManager,
            EconomyBridge economy,
            Supplier<FileConfiguration> configSupplier
    ) {
        this.vehicleManager = vehicleManager;
        this.itemManager = itemManager;
        this.radioManager = radioManager;
        this.economy = economy;
        this.configSupplier = configSupplier;
        this.ecosystemMenus = new EcosystemGuiMenus(this, vehicleManager, itemManager, radioManager, economy);
        this.shopAndGuideMenus = new ShopAndGuideMenus(this, vehicleManager, itemManager, economy, configSupplier);
    }

    public void setIntegrations(
            CityTaxesBridge taxesBridge,
            TransferManager transferManager,
            TicketManager ticketManager,
            MechanicInvoiceManager mechanicInvoiceManager,
            AuditLog auditLog,
            EnforcementManager enforcementManager
    ) {
        this.taxesBridge = taxesBridge;
        this.transferManager = transferManager;
        this.ticketManager = ticketManager;
        this.mechanicInvoiceManager = mechanicInvoiceManager;
        this.auditLog = auditLog;
        this.enforcementManager = enforcementManager;
    }

    public void setShowroomListingManager(ShowroomListingManager showroomListingManager) {
        this.showroomListingManager = showroomListingManager;
    }

    public void setWorldGuardBridge(com.cityvehicles.integration.WorldGuardBridge worldGuardBridge) {
        this.worldGuardBridge = worldGuardBridge;
    }

    public void setMessageService(com.cityvehicles.message.MessageService messageService) {
        this.messageService = messageService;
    }

    public void setPrefsManager(com.cityvehicles.prefs.PlayerPrefsManager prefsManager) {
        this.prefsManager = prefsManager;
    }

    public void setMarriageBridge(com.cityvehicles.integration.CityMarriageBridge marriageBridge) {
        this.marriageBridge = marriageBridge;
    }

    public void cleanupPlayer(UUID playerUuid) {
        if (mechanicInvoiceManager != null) {
            mechanicInvoiceManager.cleanupPlayer(playerUuid);
        }
    }

    CityTaxesBridge getTaxesBridge() { return taxesBridge; }
    TransferManager getTransferManager() { return transferManager; }
    TicketManager getTicketManager() { return ticketManager; }
    MechanicInvoiceManager getMechanicInvoiceManager() { return mechanicInvoiceManager; }
    AuditLog getAuditLog() { return auditLog; }
    com.cityvehicles.message.MessageService getMessageService() { return messageService; }
    com.cityvehicles.prefs.PlayerPrefsManager getPrefsManager() { return prefsManager; }
    com.cityvehicles.integration.CityMarriageBridge getMarriageBridge() { return marriageBridge; }

    public void openTicketsMenu(Player player) { ecosystemMenus.openTicketsMenu(player, 0); }
    public void openTicketsMenu(Player player, int page) { ecosystemMenus.openTicketsMenu(player, page); }
    public void openTransfersMenu(Player player) { ecosystemMenus.openTransfersMenu(player, 0); }
    public void openTransfersMenu(Player player, int page) { ecosystemMenus.openTransfersMenu(player, page); }
    public void openRadioPickerMenu(Player player, ActiveVehicle active) { ecosystemMenus.openRadioPickerMenu(player, active); }
    public void openPrefsMenu(Player player) { ecosystemMenus.openPrefsMenu(player); }
    public void openMoveToGarageMenu(Player player, OwnedVehicle ov) { ecosystemMenus.openMoveToGarageMenu(player, ov); }

    // =========================================================================
    // 1. PAGINATED 3D GARAGE MENU
    // =========================================================================

    public void openGarageMenu(Player player, Garage garage) {
        openGarageMenu(player, garage, 0, "ALL", "NAME");
    }

    public void openGarageMenu(Player player, Garage garage, int page) {
        openGarageMenu(player, garage, page, "ALL", "NAME");
    }

    public void openGarageMenu(Player player, Garage garage, int page, String filterMode, String sortMode) {
        String filter = normalizeGarageFilter(filterMode);
        String sort = normalizeGarageSort(sortMode);

        List<OwnedVehicle> garageOwned = new ArrayList<>();
        Set<UUID> activeUuids = new HashSet<>();
        int activeCountInGarage = 0;
        for (UUID vUuid : garage.getVehicleUuids()) {
            OwnedVehicle ov = vehicleManager.getOwnedVehicle(vUuid).orElse(null);
            if (ov == null) continue;
            garageOwned.add(ov);
            if (vehicleManager.getActiveVehicle(vUuid).isPresent()) {
                activeUuids.add(vUuid);
                activeCountInGarage++;
            }
        }
        List<OwnedVehicle> filtered = filterAndSortGarageVehicles(
                garageOwned, filter, sort, activeUuids, id -> vehicleManager.getTemplate(id).orElse(null));

        int totalPages = Math.max(1, (int) Math.ceil((double) filtered.size() / GARAGE_PAGE_SIZE));
        int safePage = Math.max(0, Math.min(page, totalPages - 1));
        int fromIdx = safePage * GARAGE_PAGE_SIZE;
        int toIdx = Math.min(filtered.size(), fromIdx + GARAGE_PAGE_SIZE);
        List<OwnedVehicle> pageVehicles = filtered.subList(fromIdx, toIdx);
        List<UUID> pageUuids = pageVehicles.stream().map(OwnedVehicle::getVehicleUuid).toList();

        CityMenuHolder holder = new CityMenuHolder(
                MenuType.GARAGE_LIST, null, garage.getName(), filter + ":" + sort, safePage, new ArrayList<>(pageUuids), List.of()
        );
        String cleanGarageName = VehicleTemplate.cleanDisplayName(garage.getDisplayName(), garage.getName());
        Inventory inv = Bukkit.createInventory(holder, 54, noItalic(
                "<dark_gray>🚘 <gname> <gray>(" + (safePage + 1) + "/" + totalPages + ")",
                Placeholder.unparsed("gname", cleanGarageName)
        ));

        long nowMs = System.currentTimeMillis();
        FileConfiguration cfg = configSupplier.get();
        int slot = 0;
        for (OwnedVehicle ov : pageVehicles) {
            UUID vUuid = ov.getVehicleUuid();
            VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);
            ActiveVehicle active = vehicleManager.getActiveVehicle(vUuid).orElse(null);
            boolean isActive = active != null;

            List<Component> lore = new ArrayList<>();
            lore.add(noItalic("<gray>Model: <white><model>", Placeholder.unparsed("model", tpl != null ? tpl.displayName() : ov.getTemplateId())));
            lore.add(noItalic("<gray>Plate: <yellow><plate>", Placeholder.unparsed("plate", ov.getLicensePlate() != null ? ov.getLicensePlate() : "N/A")));
            if (ov.getVipFxId() != null) {
                VipFxWrap fx = VipFxWrap.fromId(ov.getVipFxId()).orElse(null);
                if (fx != null) {
                    lore.add(noItalic("<light_purple>✨ FX Wrap: <color:" + fx.swatchHex() + ">" + fx.displayName() + "</color>"));
                }
            } else if (ov.getPaintRgb() >= 0) {
                String hex = String.format("#%06X", ov.getPaintRgb() & 0xFFFFFF);
                lore.add(noItalic("<gray>Paint: <color:" + hex + ">███ " + hex));
            } else {
                lore.add(noItalic("<gray>Paint: <white>Factory Original"));
            }
            var pPrefs = prefsManager != null
                    ? prefsManager.get(player.getUniqueId())
                    : com.cityvehicles.prefs.PlayerPrefsManager.PlayerPrefs.DEFAULT;
            lore.add(noItalic(String.format("<gray>Fuel: <gold>%.1fL <dark_gray>| <gray>HP: <red>%.0f <dark_gray>| <gray>Odo: <aqua>%s",
                    ov.getCurrentFuel(), ov.getCurrentHealth(),
                    com.cityvehicles.prefs.PlayerPrefsManager.formatDistance(ov.getOdometerKm(), pPrefs.speedUnit()))));
            lore.add(noItalic(String.format("<gray>Eng <white>%.0f%% <dark_gray>| <gray>Body <white>%.0f%% <dark_gray>| <gray>Tire <white>%.0f%% <dark_gray>| <gray>Bat <white>%.0f%%",
                    ov.getEngineHealth(), ov.getBodyHealth(), ov.getTireHealth(), ov.getBatteryHealth())));
            if (ov.getInsuredUntilMs() > 0L) {
                lore.add(noItalic(ov.isInsured(nowMs)
                        ? "<green>🛡 Insured (" + TransferManager.formatTimeRemaining(ov.getInsuredUntilMs(), nowMs) + ")"
                        : "<red>🛡 Insurance expired"));
            }
            if (ov.getRegistrationExpiresMs() > 0L) {
                lore.add(noItalic(ov.isRegistrationValid(nowMs)
                        ? "<aqua>📋 Reg valid (" + TransferManager.formatTimeRemaining(ov.getRegistrationExpiresMs(), nowMs) + ")"
                        : "<red>📋 Registration expired"));
            }
            if (ov.isImpounded()) {
                lore.add(noItalic("<red>⚠ IMPOUNDED: <white><reason>",
                        Placeholder.unparsed("reason", ov.getImpoundReason() != null ? ov.getImpoundReason() : "Police Impound")));
                double baseFee = cfg.getDouble("impound.release-fee", 500.0);
                double dailyFee = cfg.getDouble("impound.daily-storage-fee", 100.0);
                double fee = VehicleManager.computeImpoundReleaseFee(ov, baseFee, dailyFee, nowMs);
                if (nowMs < ov.getImpoundHoldUntilMs()) {
                    lore.add(noItalic("<gold>⏳ Hold until: <white>" + TransferManager.formatTimeRemaining(ov.getImpoundHoldUntilMs(), nowMs) + " left"));
                } else if (fee > 0.0 && (player.getUniqueId().equals(ov.getOwnerUuid()) || CityPermissions.isAdmin(player))) {
                    lore.add(noItalic("<yellow>Left-Click <gray>to pay <gold>" + economy.format(fee) + "</gold> release fee"));
                }
            } else if (isActive) {
                Location al = active.getLocation();
                String wName = al.getWorld() != null ? al.getWorld().getName() : "world";
                String badge = ov.isPersistentSpawn() ? "<aqua>🅿 Parked" : "<green>● Active";
                lore.add(noItalic(String.format("%s: <white>%s (%.0f, %.0f, %.0f)",
                        badge, wName, al.getX(), al.getY(), al.getZ())));
                lore.add(noItalic("<yellow>Left-Click <gray>Store <dark_gray>| <aqua>Shift+Left <gray>Locate <dark_gray>| <gold>Shift+Right <gray>★ Pin"));
            } else {
                lore.add(noItalic("<gray>🏠 Stored in Garage"));
                lore.add(noItalic("<yellow>Left-Click <gray>Spawn <dark_gray>| <gold>Shift+Right <gray>★ Pin"));
            }
            if (transferManager != null) {
                var trOpt = transferManager.getActiveForVehicle(ov.getVehicleUuid());
                if (trOpt.isPresent()) {
                    var tr = trOpt.get();
                    lore.add(noItalic("<aqua>🔑 Lended: <white>#" + tr.shortId()
                            + " (" + TransferManager.formatTimeRemaining(tr.endsAtMs, nowMs) + ")"));
                }
            }
            if (showroomListingManager != null && showroomListingManager.isListed(ov.getVehicleUuid())) {
                var listing = showroomListingManager.getListing(ov.getVehicleUuid()).orElse(null);
                if (listing != null) {
                    lore.add(noItalic("<gold>🏷 FOR SALE: <green>" + economy.format(listing.price())));
                }
            }
            if (!ov.getSharedDrivers().isEmpty()) {
                lore.add(noItalic("<light_purple>👥 Shared Drivers: <white>" + ov.getSharedDrivers().size()));
            }
            lore.add(noItalic("<aqua>Right-Click <gray>for Upgrades, Rims, Paint, FX & Sharing"));

            ItemStack icon = itemManager.createVehicleDisplayIcon(
                    tpl,
                    ov.getPaintRgb(),
                    (ov.isFavorite() ? "<gold>★ " : "<gold>") + "<vname>",
                    Placeholder.unparsed("vname", ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId()),
                    lore
            );
            inv.setItem(slot++, icon);
        }

        // Row 4 (36..44): Fixed quick-access menu bar
        fillRange(inv, 36, 53);
        int openTickets = ticketManager != null ? ticketManager.outstandingCount(player.getUniqueId()) : 0;
        inv.setItem(38, makeButton(Material.PAPER,
                openTickets > 0 ? "<red>💳 Tickets (" + openTickets + ")" : "<green>💳 Tickets & Fines",
                List.of(openTickets > 0 ? "<gray>Unpaid tickets: <red>" + openTickets : "<gray>No unpaid tickets!", "<yellow>Click <gray>to open Tickets GUI")));
        int activeTransfers = transferManager != null ? transferManager.getActiveForPlayer(player.getUniqueId()).size() : 0;
        inv.setItem(39, makeButton(Material.TRIPWIRE_HOOK, "<aqua>🔑 Transfers & Rentals (" + activeTransfers + ")",
                List.of("<gray>Pending offers, lended & borrowed cars", "<yellow>Click <gray>to open Transfers GUI")));
        if (player.hasPermission(CityPermissions.DEALERSHIP)) {
            inv.setItem(40, makeButton(Material.EMERALD, "<green>🛒 Vehicle Dealership", List.of("<gray>Browse & test-drive 3D vehicles")));
        }
        if (CityPermissions.isAdmin(player)) {
            inv.setItem(41, makeButton(Material.BLAZE_POWDER, "<gold>⛽ Admin Fuel & Tool Shop", List.of("<gray>Admin-only Jerrycans, Pumps, Chargers & Kits")));
        }
        inv.setItem(42, makeButton(Material.KNOWLEDGE_BOOK, "<aqua>📘 CityVehicles Handbook", List.of("<gray>Controls, repairs, wraps, contracts & garages")));
        inv.setItem(43, makeButton(Material.CLOCK, "<light_purple>⚙ Driver Preferences",
                List.of("<gray>Units (km/h ↔ mph), HUD mode & radio mute", "<yellow>Click <gray>to customize")));

        // Row 5 (45..53): Pagination, Filter, Sort, Switch Garage, Store All
        if (safePage > 0) {
            inv.setItem(45, makeButton(Material.ARROW, "<yellow>⬅ Previous Page", List.of("<gray>Go to page " + safePage)));
        }
        inv.setItem(46, makeButton(Material.HOPPER, "<aqua>🔍 Filter: <white>" + filter, List.of(
                "<gray>Modes: ALL · ACTIVE · IMPOUNDED · SHARED",
                "<yellow>Click <gray>to cycle filter")));
        List<Garage> accessible = vehicleManager.getAccessibleGarages(player.getUniqueId());
        if (accessible.size() > 1) {
            inv.setItem(47, makeButton(Material.ENDER_CHEST, "<aqua>🏘 Switch Garage (" + accessible.size() + ")",
                    List.of("<gray>Current: <white>" + cleanGarageName, "<yellow>Click <gray>to cycle accessible garages")));
        }
        if (activeCountInGarage > 0) {
            inv.setItem(49, makeButton(Material.CHEST_MINECART, "<yellow>⬇ Store All Active (" + activeCountInGarage + ")",
                    List.of("<gray>Returns all accessible active vehicles", "<gray>in this garage back into storage.")));
        }
        if (garageBayManager != null) {
            inv.setItem(50, makeButton(Material.SPYGLASS, "<aqua>🎥 Virtual 3D Studio",
                    List.of("<gray>Preview paint, FX, rims, underglow & plates", "<yellow>Click <gray>to enter spinning 3D showroom!")));
        }
        inv.setItem(51, makeButton(Material.COMPARATOR, "<gold>⇅ Sort: <white>" + sort, List.of(
                "<gray>Modes: NAME · SPEED · PLATE · HEALTH",
                "<yellow>Click <gray>to cycle sort order")));
        if (safePage + 1 < totalPages) {
            inv.setItem(53, makeButton(Material.ARROW, "<yellow>➡ Next Page", List.of("<gray>Go to page " + (safePage + 2))));
        }

        player.openInventory(inv);
    }

    /** Pure testable filter & sort for Garage menu entries. */
    public static List<OwnedVehicle> filterAndSortGarageVehicles(
            List<OwnedVehicle> vehicles,
            String filterMode,
            String sortMode,
            Set<UUID> activeVehicleUuids,
            Function<String, VehicleTemplate> templateLookup
    ) {
        if (vehicles == null || vehicles.isEmpty()) return List.of();
        String filter = normalizeGarageFilter(filterMode);
        String sort = normalizeGarageSort(sortMode);
        Set<UUID> activeSet = activeVehicleUuids != null ? activeVehicleUuids : Set.of();

        Comparator<OwnedVehicle> comp = switch (sort) {
            case "SPEED" -> Comparator.<OwnedVehicle>comparingDouble(ov -> {
                VehicleTemplate tpl = templateLookup != null ? templateLookup.apply(ov.getTemplateId()) : null;
                return tpl != null ? ov.getEffectiveMaxSpeedKmh(tpl) : 0.0;
            }).reversed().thenComparing(ov -> safeVehicleName(ov), String.CASE_INSENSITIVE_ORDER);
            case "PLATE" -> Comparator.comparing(
                    ov -> ov.getLicensePlate() != null ? ov.getLicensePlate() : "",
                    String.CASE_INSENSITIVE_ORDER);
            case "HEALTH" -> Comparator.comparingDouble(OwnedVehicle::getCurrentHealth).reversed()
                    .thenComparing(ov -> safeVehicleName(ov), String.CASE_INSENSITIVE_ORDER);
            default -> Comparator.comparing(GuiManager::safeVehicleName, String.CASE_INSENSITIVE_ORDER);
        };

        // Favorites always sort to the top, then secondary sort mode
        Comparator<OwnedVehicle> favComp = Comparator.comparing(OwnedVehicle::isFavorite).reversed().thenComparing(comp);
        return vehicles.stream()
                .filter(ov -> switch (filter) {
                    case "ACTIVE" -> activeSet.contains(ov.getVehicleUuid());
                    case "IMPOUNDED" -> ov.isImpounded();
                    case "SHARED" -> !ov.getSharedDrivers().isEmpty();
                    default -> true;
                })
                .sorted(favComp)
                .toList();
    }

    private static String safeVehicleName(OwnedVehicle ov) {
        return ov.getCustomName() != null ? ov.getCustomName() : (ov.getTemplateId() != null ? ov.getTemplateId() : "");
    }

    private static String normalizeGarageFilter(String raw) {
        if (raw == null) return "ALL";
        String up = raw.trim().toUpperCase(Locale.ROOT);
        return switch (up) {
            case "ACTIVE", "IMPOUNDED", "SHARED" -> up;
            default -> "ALL";
        };
    }

    private static String normalizeGarageSort(String raw) {
        if (raw == null) return "NAME";
        String up = raw.trim().toUpperCase(Locale.ROOT);
        return switch (up) {
            case "SPEED", "PLATE", "HEALTH" -> up;
            default -> "NAME";
        };
    }

    private static String nextGarageFilter(String current) {
        return switch (normalizeGarageFilter(current)) {
            case "ALL" -> "ACTIVE";
            case "ACTIVE" -> "IMPOUNDED";
            case "IMPOUNDED" -> "SHARED";
            default -> "ALL";
        };
    }

    private static String nextGarageSort(String current) {
        return switch (normalizeGarageSort(current)) {
            case "NAME" -> "SPEED";
            case "SPEED" -> "PLATE";
            case "PLATE" -> "HEALTH";
            default -> "NAME";
        };
    }

    // =========================================================================
    // 2. PAGINATED 3D DEALERSHIP SHOP WITH CATEGORY FILTERS, SORT & SEARCH
    // =========================================================================

    public void openDealershipShop(Player player) {
        shopAndGuideMenus.openDealershipShop(player, "ALL", "NAME", "", 0);
    }

    public void openDealershipShop(Player player, String categoryFilter, int page) {
        shopAndGuideMenus.openDealershipShop(player, categoryFilter, "NAME", "", page);
    }

    public void openDealershipShop(Player player, String categoryFilter, String sortMode, String searchQuery, int page) {
        shopAndGuideMenus.openDealershipShop(player, categoryFilter, sortMode, searchQuery, page);
    }

    /** Pure testable filter, search & sort helper for Dealership / Catalog templates. */
    public static List<VehicleTemplate> filterAndSortTemplates(
            Collection<VehicleTemplate> templates,
            String tab,
            String sortMode,
            String searchQuery,
            boolean isAdmin
    ) {
        return ShopAndGuideMenus.filterAndSortTemplates(templates, tab, sortMode, searchQuery, isAdmin);
    }

    // =========================================================================
    // 3. VEHICLE DASHBOARD
    // =========================================================================

    public void openVehicleDashboard(Player player, ActiveVehicle active) {
        OwnedVehicle ov = active.getOwnedVehicle();
        VehicleTemplate tpl = active.getTemplate();
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.VEHICLE_DASHBOARD, active.getVehicleUuid(), ov.getGarageName(), null, 0, List.of(), List.of()
        );
        Inventory inv = Bukkit.createInventory(holder, 36, noItalic(
                "<dark_gray>⚙ Dashboard: <gold><vname>",
                Placeholder.unparsed("vname", ov.getCustomName() != null ? ov.getCustomName() : tpl.displayName())
        ));

        for (SeatSpec seat : tpl.seats()) {
            if (seat.index() >= 8) break;
            boolean occupied = active.getSeatedPlayers().containsKey(seat.index());
            Material seatMat = occupied ? Material.RED_STAINED_GLASS_PANE : (seat.driver() ? Material.GOLD_BLOCK : Material.OAK_STAIRS);
            String label = seat.driver() ? "<gold>💺 Driver Seat"
                    : (seat.isTurretGunner() ? "<red>🎯 Turret Gunner Seat #" + seat.index() : "<yellow>💺 Passenger Seat #" + seat.index());
            inv.setItem(seat.index(), makeButton(seatMat, label, List.of(
                    occupied ? "<red>Occupied" : "<green>Click to enter this seat"
            )));
        }

        // Slot 8: Diagnostics & status card
        long nowMs = System.currentTimeMillis();
        var dPrefs = prefsManager != null
                ? prefsManager.get(player.getUniqueId())
                : com.cityvehicles.prefs.PlayerPrefsManager.PlayerPrefs.DEFAULT;
        List<String> diagLore = new ArrayList<>();
        diagLore.add("<gray>Plate: <yellow>" + (ov.getLicensePlate() != null ? ov.getLicensePlate() : "N/A"));
        diagLore.add("<gray>Odometer: <aqua>" + com.cityvehicles.prefs.PlayerPrefsManager.formatDistance(ov.getOdometerKm(), dPrefs.speedUnit()));
        diagLore.add(com.cityvehicles.repair.RepairManager.formatDiagnostics(ov));
        diagLore.add(String.format("<gray>HP: <white>%.0f/%.0f <dark_gray>| <gray>Fuel: <gold>%.1f/%.1fL (%s)",
                ov.getCurrentHealth(), tpl.stats().maxHealth(),
                ov.getCurrentFuel(), ov.getEffectiveFuelTankLiters(tpl), tpl.stats().fuelTypeId()));
        diagLore.add(active.isCruiseActive()
                ? "<aqua>⏱ Cruise: <white>" + com.cityvehicles.prefs.PlayerPrefsManager.formatSpeed(active.getCruiseSpeedKmh(), dPrefs.speedUnit())
                : "<gray>⏱ Cruise: OFF");
        if (ov.getInsuredUntilMs() > 0L) {
            diagLore.add(ov.isInsured(nowMs)
                    ? "<green>🛡 Insured (" + TransferManager.formatTimeRemaining(ov.getInsuredUntilMs(), nowMs) + ")"
                    : "<red>🛡 Insurance expired");
        }
        if (ov.getRegistrationExpiresMs() > 0L) {
            diagLore.add(ov.isRegistrationValid(nowMs)
                    ? "<aqua>📋 Reg valid (" + TransferManager.formatTimeRemaining(ov.getRegistrationExpiresMs(), nowMs) + ")"
                    : "<red>📋 Registration expired");
        }
        inv.setItem(8, makeButton(Material.SPYGLASS, "<aqua>📊 Vehicle Diagnostics", diagLore));

        fillRange(inv, 9, 17);
        inv.setItem(11, makeButton(ov.isFavorite() ? Material.GOLD_INGOT : Material.IRON_INGOT,
                ov.isFavorite() ? "<gold>★ Favorite: PINNED" : "<gray>☆ Favorite: OFF",
                List.of("<gray>Pinned cars stay at the top of your Garage", "<yellow>Click <gray>to toggle (max " + VehicleManager.MAX_FAVORITES_PER_OWNER + ")")));
        inv.setItem(13, makeButton(Material.COMPARATOR, "<light_purple>⚙ Driver Preferences",
                List.of("<gray>Units: <white>" + com.cityvehicles.prefs.PlayerPrefsManager.unitLabel(dPrefs.speedUnit())
                        + " <dark_gray>| <gray>HUD: <white>" + dPrefs.hudMode().name(),
                        "<yellow>Click <gray>to open Preferences GUI")));
        inv.setItem(15, makeButton(Material.ENDER_CHEST, "<aqua>🏘 Move to Garage",
                List.of("<gray>Current: <white>" + (ov.getGarageName() != null ? ov.getGarageName() : "personal"),
                        "<yellow>Click <gray>to move between Personal/Shared/Corp garages")));

        if (tpl.hasTrunk() && active.getTrunkInventory() != null) {
            int used = 0;
            int cap = active.getTrunkInventory().getSize();
            for (ItemStack it : active.getTrunkInventory().getContents()) {
                if (it != null && !it.getType().isAir()) used++;
            }
            inv.setItem(18, makeButton(Material.CHEST, "<gold>📦 Open Trunk Storage",
                    List.of("<gray>Cargo: <white>" + used + "/" + cap + " slots used", "<yellow>Click <gray>within 6 blocks to open")));
        }
        inv.setItem(19, makeButton(ov.isLocked() ? Material.IRON_DOOR : Material.OAK_DOOR,
                ov.isLocked() ? "<red>🔒 Fully Locked (No Entry/Trunk)" : "<green>🔓 Unlocked (Passengers Allowed)",
                List.of("<gray>Owner & shared drivers can always drive", "<yellow>Click <gray>to toggle door locks")));
        inv.setItem(20, makeButton(ov.isLightsEnabled() ? Material.SEA_LANTERN : Material.GLASS,
                ov.isLightsEnabled() ? "<aqua>💡 Headlights: ON" : "<gray>💡 Headlights: OFF",
                List.of("<yellow>Click <gray>to toggle headlights")));
        if (configSupplier.get().getBoolean("radio.enabled", true) && tpl.hasRadio()) {
            inv.setItem(21, makeButton(Material.JUKEBOX,
                    "<light_purple>📻 Car Radio: <white>" + (ov.getActiveRadioStation() != null ? ov.getActiveRadioStation() : "OFF"),
                    List.of("<yellow>Click <gray>to open Radio Station Picker")));
        }
        inv.setItem(22, makeButton(Material.ANVIL, "<green>🔧 Upgrades, Rims & Paint",
                List.of("<gray>Upgrade engine, swap wheel rims & repaint")));
        if (tpl.isEmergencyVehicle()) {
            com.cityvehicles.model.SirenMode mode = active.getSirenMode();
            inv.setItem(23, makeButton(Material.REDSTONE_TORCH,
                    mode == com.cityvehicles.model.SirenMode.OFF
                            ? "<gray>🚨 Emergency Sirens: OFF"
                            : "<red>🚨 Sirens: <gold>" + mode.displayName(),
                    List.of("<yellow>Click <gray>to cycle Off → Lights → Wail → Yelp → Hi-Lo")));
        }
        double keyCost = configSupplier.get().getDouble("keys.replacement-cost", 150.0);
        inv.setItem(24, makeButton(Material.TRIPWIRE_HOOK, "<aqua>🔑 Cut Smart Vehicle Key",
                List.of("<gray>All-in-one: spawn, lock, share, recall & ping",
                        "<gray>Re-keys car & invalidates lost keys!",
                        "<gray>Cost: <gold>" + (CityPermissions.isAdmin(player) || keyCost <= 0 ? "Free" : economy.format(keyCost)))));
        inv.setItem(25, makeButton(ov.isPersistentSpawn() ? Material.LODESTONE : Material.COMPASS,
                ov.isPersistentSpawn() ? "<green>📍 Persistent Parking: ON" : "<gray>📍 Persistent Parking: OFF",
                List.of("<gray>When ON, this car stays parked in the world across restarts")));
        inv.setItem(26, makeButton(Material.BARRIER, "<red>⬇ Store Vehicle in Garage",
                List.of("<gray>Despawn vehicle safely back into your garage")));
        if (tpl.hasEngine()) {
            inv.setItem(27, makeButton(Material.IRON_TRAPDOOR,
                    active.isHoodOpen() ? "<yellow>🔧 Engine Hood: OPEN" : "<gray>🔧 Engine Hood: CLOSED",
                    List.of("<gray>Required open to perform engine repairs", "<yellow>Click <gray>to toggle hood")));
        }
        inv.setItem(28, makeButton(Material.PLAYER_HEAD, "<light_purple>🔑 Access & Keys (<white>" + ov.getSharedDrivers().size() + "<light_purple>)",
                List.of("<gray>Shared drivers, spouse access & re-key", "<yellow>Click <gray>to manage access")));
        if (CityPermissions.isTowAuthorized(player, CityPermissions.TOW_FLATBED) || player.hasPermission(CityPermissions.TOW)) {
            boolean isTowing = active.getTowedVehicleUuid() != null;
            boolean isFlatbed = tpl.isFlatbedCarrier();
            String label = isTowing
                    ? (isFlatbed ? "<yellow>🪝 Unload from Flatbed" : "<yellow>⛓ Unhitch Towed Vehicle")
                    : (isFlatbed ? "<green>🪝 Load Vehicle onto Flatbed" : "<green>🔗 Hitch Nearest Vehicle");
            inv.setItem(29, makeButton(Material.LEAD, label,
                    List.of("<gray>Range: " + (isFlatbed ? "12" : "8") + " blocks", "<yellow>Click <gray>to " + (isTowing ? "unload" : "load"))));
        }
        inv.setItem(30, makeButton(Material.OAK_TRAPDOOR,
                active.isDoorsOpen() ? "<green>🚪 Door Animation: OPEN" : "<gray>🚪 Door Animation: CLOSED",
                List.of("<yellow>Click <gray>to open/close doors")));
        String signalLabel = switch (active.getTurnSignal()) {
            case -1 -> "<yellow>◀ LEFT";
            case 1 -> "<yellow>▶ RIGHT";
            case 2 -> "<gold>⚠ HAZARDS";
            default -> "<gray>OFF";
        };
        inv.setItem(31, makeButton(Material.TORCH, "<gold>🚦 Turn Signals: " + signalLabel,
                List.of("<yellow>Click <gray>to cycle Off → Left → Right → Hazards")));
        if (tpl.hasEngine()) {
            inv.setItem(32, makeButton(active.isEngineOn() ? Material.FLINT_AND_STEEL : Material.COAL,
                    active.isEngineOn() ? "<green>🔑 Engine: ON" : "<red>🔑 Engine: OFF",
                    List.of("<yellow>Click <gray>to toggle ignition")));
        }
        inv.setItem(33, makeButton(Material.CLOCK,
                active.isCruiseActive()
                        ? "<aqua>⏱ Cruise Control: <white>" + com.cityvehicles.prefs.PlayerPrefsManager.formatSpeed(active.getCruiseSpeedKmh(), dPrefs.speedUnit())
                        : "<gray>⏱ Cruise Control: OFF",
                List.of(active.isCruiseActive()
                        ? "<yellow>Click <gray>to turn cruise control off"
                        : "<yellow>Click <gray>while driving to lock speed",
                        "<gray>Or run <white>/v cruise <speed|off>")));
        if (hasDumpBedPart(tpl)) {
            inv.setItem(34, makeButton(Material.PISTON,
                    active.isDumpBedRaised() ? "<gold>▲ Dump Bed: RAISED" : "<gray>▼ Dump Bed: LOWERED",
                    List.of("<yellow>Click <gray>to raise/lower tilting dump bed")));
        }
        inv.setItem(35, makeButton(Material.NETHER_STAR, "<light_purple>✨ Animated VIP FX Wraps",
                List.of("<gray>Pick from 11 GPU-animated wraps (incl. Hello Kitty!)", "<yellow>Click <gray>to open Wrap Picker")));

        player.openInventory(inv);
    }

    private void toggleFavoriteVehicle(Player player, OwnedVehicle ov) {
        if (!player.getUniqueId().equals(ov.getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
            player.sendMessage(MM.deserialize("<red>Only the vehicle owner can pin favorite vehicles."));
            return;
        }
        if (!ov.isFavorite() && vehicleManager.countFavoriteVehicles(ov.getOwnerUuid()) >= VehicleManager.MAX_FAVORITES_PER_OWNER) {
            MessageService.sendOrFallback(messageService, player, "favorite-limit",
                    Map.of("limit", VehicleManager.MAX_FAVORITES_PER_OWNER),
                    "<yellow>You can pin up to <gold>%limit%</gold> favorite vehicles. Unpin one first!");
            return;
        }
        ov.setFavorite(!ov.isFavorite());
        vehicleManager.saveOwnedVehicle(ov);
        player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, ov.isFavorite() ? 1.5f : 0.8f);
        MessageService.sendOrFallback(messageService, player, "favorite-toggled",
                Map.of("name", safeVehicleName(ov)),
                "<gold>★ Updated favorite status for <white>%name%</white>.");
    }

    private static boolean hasDumpBedPart(VehicleTemplate tpl) {
        return tpl != null && tpl.visual() instanceof VisualSpec.ItemParts ip
                && ip.parts().stream().anyMatch(p -> p.role() == BoneRole.DUMP_BED);
    }

    // =========================================================================
    // 4. UPGRADES, RIMS, PAINT, VIP FX & SELL MENU
    // =========================================================================

    public void openUpgradeTuningMenu(Player player, OwnedVehicle ov) {
        VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);
        if (tpl == null) return;
        VehicleStatSpec s = tpl.stats();
        FileConfiguration cfg = configSupplier.get();
        double overhaulCost = cfg.getDouble("economy.overhaul-cost", 350.0);
        double paintCost = cfg.getDouble("economy.paint-cost", 250.0);
        double sellRefundRatio = Math.max(0.0, Math.min(1.0, cfg.getDouble("economy.sell-refund-ratio", 0.60)));
        double sellRefund = computeConditionSellRefund(tpl.buyPrice(), sellRefundRatio, ov.getCurrentHealth(), s.maxHealth(),
                (ov.getSpeedBonus() + ov.getAccelerationBonus() + ov.getFuelTankBonus() + ov.getTurningBonus()) * 15.0);

        CityMenuHolder holder = new CityMenuHolder(
                MenuType.UPGRADE_TUNING, ov.getVehicleUuid(), ov.getGarageName(), null, 0, List.of(), List.of()
        );
        Inventory inv = Bukkit.createInventory(holder, 36, noItalic(
                "<dark_gray>🔧 Tune: <gold><vname>",
                Placeholder.unparsed("vname", ov.getCustomName() != null ? ov.getCustomName() : tpl.displayName())
        ));

        fillRange(inv, 0, 9);
        inv.setItem(17, makeFiller());

        inv.setItem(10, makeButton(Material.PISTON, "<aqua>⚡ Upgrade Max Speed", List.of(
                String.format("<gray>Current: <white>%.0f km/h <gray>(+%.0f / %.0f)", ov.getEffectiveMaxSpeedKmh(tpl), ov.getSpeedBonus(), s.maxSpeedUpgradeBonusKmh()),
                String.format("<gray>Step: <green>+%.0f km/h <dark_gray>| <gray>Cost: <gold>%s", s.maxSpeedUpgradeStepKmh(), economy.format(s.maxSpeedUpgradeCost())),
                ov.getSpeedBonus() >= s.maxSpeedUpgradeBonusKmh() ? "<green>✔ MAXED" : "<yellow>Click to purchase upgrade!"
        )));
        inv.setItem(11, makeButton(Material.BLAST_FURNACE, "<gold>🔥 Upgrade Acceleration", List.of(
                String.format("<gray>Current: <white>%.1f <gray>(+%.1f / %.1f)", ov.getEffectiveAcceleration(tpl), ov.getAccelerationBonus(), s.maxAccelerationBonus()),
                String.format("<gray>Step: <green>+%.1f <dark_gray>| <gray>Cost: <gold>%s", s.accelerationUpgradeStep(), economy.format(s.accelerationUpgradeCost())),
                ov.getAccelerationBonus() >= s.maxAccelerationBonus() ? "<green>✔ MAXED" : "<yellow>Click to purchase upgrade!"
        )));
        if (tpl.isHumanPowered()) {
            inv.setItem(12, makeButton(Material.GRAY_DYE, "<dark_gray>⛽ Fuel Tank: <gray>N/A", List.of(
                    "<gray>Pedal-powered bicycle (uses zero fuel)"
            )));
        } else {
            String tankTitle = tpl.isElectric() ? "<aqua>🔋 Upgrade Battery Pack" : "<yellow>⛽ Upgrade Fuel Tank";
            inv.setItem(12, makeButton(Material.HOPPER, tankTitle, List.of(
                    String.format("<gray>Current: <white>%.0fL <gray>(+%.0fL / %.0fL)", ov.getEffectiveFuelTankLiters(tpl), ov.getFuelTankBonus(), s.maxFuelTankBonusLiters()),
                    String.format("<gray>Step: <green>+%.0fL <dark_gray>| <gray>Cost: <gold>%s", s.fuelTankUpgradeStepLiters(), economy.format(s.fuelTankUpgradeCost())),
                    ov.getFuelTankBonus() >= s.maxFuelTankBonusLiters() ? "<green>✔ MAXED" : "<yellow>Click to purchase upgrade!"
            )));
        }
        inv.setItem(13, makeButton(Material.COMPASS, "<green>🛞 Upgrade Steering / Handling", List.of(
                String.format("<gray>Current: <white>%.1f <gray>(+%.1f / %.1f)", ov.getEffectiveTurningRadius(tpl), ov.getTurningBonus(), s.maxTurningRadiusBonus()),
                String.format("<gray>Step: <green>+%.1f <dark_gray>| <gray>Cost: <gold>%s", s.turningUpgradeStep(), economy.format(s.turningUpgradeCost())),
                ov.getTurningBonus() >= s.maxTurningRadiusBonus() ? "<green>✔ MAXED" : "<yellow>Click to purchase upgrade!"
        )));
        inv.setItem(14, makeButton(Material.ICE, ov.isDrifted() ? "<aqua>💨 Handbrake Drift: ENABLED" : "<gray>💨 Handbrake Drift: DISABLED", List.of(
                "<gray>Toggle Spacebar handbrake drifting physics"
        )));

        boolean hasWheels = tpl.visual() instanceof VisualSpec.ItemParts ip
                && ip.parts().stream().anyMatch(p -> p.role() == BoneRole.FRONT_WHEEL
                || p.role() == BoneRole.REAR_WHEEL);
        RimDesign currentRim = vehicleManager.getRimDesign(ov.getRimDesignId()).orElse(null);
        String rimLabel = currentRim != null ? currentRim.displayName() : ov.getRimDesignId();
        if (hasWheels) {
            inv.setItem(15, makeButton(Material.LODESTONE, "<aqua>⚙ Wheel Rims: <white>" + rimLabel, List.of(
                    "<gray>Available Rim Styles: <white>" + Math.max(1, vehicleManager.getAllRimDesigns().size()),
                    "<yellow>Click <gray>to cycle 3D wheel rim finishes"
            )));
        } else {
            inv.setItem(15, makeButton(Material.GRAY_DYE, "<dark_gray>⚙ Wheel Rims: <gray>N/A", List.of(
                    "<gray>This vehicle does not have swappable wheels"
            )));
        }

        boolean allowAutoRepair = cfg.getBoolean("repair.allow-gui-instant-service", false);
        if (allowAutoRepair) {
            inv.setItem(16, makeButton(Material.ANVIL, "<green>🛠 Full Service & Refuel", List.of(
                    "<gray>Restores Engine, Body, Tires, Battery & Fuel to 100%",
                    com.cityvehicles.repair.RepairManager.formatDiagnostics(ov),
                    "<gray>Service Cost: <gold>" + economy.format(overhaulCost),
                    "<yellow>Click to service!"
            )));
        } else {
            var partsCost = com.cityvehicles.repair.RepairManager.computeRepairCost(
                    ov, tpl, com.cityvehicles.repair.RepairManager.RepairTarget.DYNAMIC_FULL, CityPermissions.isMechanic(player));
            inv.setItem(16, makeButton(Material.SPYGLASS, "<aqua>🛠 Diagnostics & Parts", List.of(
                    com.cityvehicles.repair.RepairManager.formatDiagnostics(ov),
                    partsCost.isEmpty()
                            ? "<green>✔ Vehicle is in 100% condition!"
                            : "<gray>Required: <gold>" + partsCost.format(),
                    "<yellow>Use <white>/v repair</white> with Minetorio Spare Parts"
            )));
        }

        inv.setItem(18, makeButton(Material.GLASS_BOTTLE, "<white>🔄 Factory Original Paint", List.of(
                "<gray>Restores the vehicle's default unpainted finish",
                "<yellow>Click <gray>to reset paint color (Free)"
        )));
        int[] swatches = buildSwatchesForTemplate(tpl);
        for (int i = 0; i < swatches.length; i++) {
            String hex = String.format("#%06X", swatches[i] & 0xFFFFFF);
            Material swatchMat = BlockColorPalette.matchPaintMaterial(swatches[i]);
            inv.setItem(19 + i, makeButton(swatchMat, "<color:" + hex + ">🎨 Repaint " + hex, List.of(
                    "<gray>Paint Cost: <gold>" + economy.format(paintCost),
                    "<yellow>Click <gray>to apply this paint finish"
            )));
        }

        inv.setItem(27, makeButton(Material.ARROW, "<yellow>⬅ Back to Garage", List.of("<gray>Return to Garage")));
        String glowLabel = ov.isUnderglowEnabled() && ov.getUnderglowColor() != null
                ? UnderglowPreset.displayNameFor(ov.getUnderglowColor()) : "Off";
        inv.setItem(28, makeButton(Material.GLOWSTONE_DUST, "<light_purple>🌈 Underglow: <white>" + glowLabel, List.of(
                "<gray>Left-Click <gray>to cycle RGB / Rainbow presets",
                "<gray>Right-Click <gray>to toggle ON/OFF (Free)"
        )));
        HeadlightTint hlTint = HeadlightTint.fromId(ov.getHeadlightColor());
        inv.setItem(29, makeButton(Material.LANTERN, "<color:" + hlTint.hex() + ">💡 Headlights: <white>" + hlTint.displayName(), List.of(
                "<gray>Changes beam brightness & xenon tint",
                "<yellow>Click <gray>to cycle headlight tint"
        )));
        inv.setItem(30, makeButton(Material.PLAYER_HEAD, "<light_purple>👥 Shared Drivers (<white>" + ov.getSharedDrivers().size() + "<light_purple>)",
                List.of("<gray>Manage players allowed to drive this vehicle", "<yellow>Click <gray>to open Shared Drivers menu")));
        String currentFx = ov.getVipFxId() != null ? ov.getVipFxId() : "None";
        inv.setItem(31, makeButton(Material.NETHER_STAR, "<light_purple>✨ Animated FX Wraps (<white>" + currentFx + "<light_purple>)",
                List.of("<gray>Choose from 11 GPU-animated wraps", "<yellow>Click <gray>to open Wrap Picker")));
        LicensePlateStyle plateStyle = LicensePlateStyle.fromId(ov.getPlateStyle());
        inv.setItem(32, makeButton(Material.NAME_TAG, "<yellow>🪪 Plate Style: <white>" + plateStyle.displayName(), List.of(
                "<gray>Plate: <gold>" + (ov.getLicensePlate() != null ? ov.getLicensePlate() : "N/A"),
                "<yellow>Click <gray>to cycle 3D plate theme"
        )));
        if (garageBayManager != null) {
            inv.setItem(33, makeButton(Material.SPYGLASS, "<aqua>🎥 Virtual 3D Bay", List.of(
                    "<gray>Spin & preview all upgrades live",
                    "<yellow>Click <gray>to launch 3D Studio"
            )));
        } else {
            inv.setItem(33, makeFiller());
        }
        inv.setItem(34, makeFiller());
        if (cfg.getBoolean("economy.gui-sell-enabled", false)
                && (player.getUniqueId().equals(ov.getOwnerUuid()) || CityPermissions.isAdmin(player))) {
            boolean titleLocked = CityPermissions.isTitleLocked(ov);
            inv.setItem(35, makeButton(Material.TNT, "<red>💸 Sell Vehicle", List.of(
                    "<gray>Condition-Adjusted Refund: <green>" + economy.format(sellRefund),
                    titleLocked ? "<red>" + CityPermissions.describeTitleLock(ov) : "<red>Shift + Right-Click <gray>to permanently sell this vehicle"
            )));
        }

        player.openInventory(inv);
    }

    // =========================================================================
    // 4B. VIP FX WRAP PICKER (11 GPU-animated wraps)
    // =========================================================================

    public void openVipFxMenu(Player player, OwnedVehicle ov) {
        if (ov == null) return;
        VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);
        boolean supportsWraps = tpl != null && tpl.visual() instanceof VisualSpec.ItemParts ip
                && ip.parts().stream().anyMatch(p -> p.paintable() && p.tintableItemModel() != null);

        CityMenuHolder holder = new CityMenuHolder(
                MenuType.VIP_FX_PICKER, ov.getVehicleUuid(), ov.getGarageName(), null, 0, List.of(), List.of()
        );
        Inventory inv = Bukkit.createInventory(holder, 36, noItalic(
                "<dark_gray>✨ FX Wraps: <gold><vname>",
                Placeholder.unparsed("vname", ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId())
        ));

        fillRange(inv, 0, 8);
        fillRange(inv, 27, 35);
        inv.setItem(9, makeFiller());
        inv.setItem(17, makeFiller());
        inv.setItem(18, makeFiller());
        fillRange(inv, 23, 26);

        inv.setItem(4, makeButton(Material.PAINTING, "<gold>" + (tpl != null ? tpl.displayName() : ov.getTemplateId()), List.of(
                "<gray>Plate: <yellow>" + (ov.getLicensePlate() != null ? ov.getLicensePlate() : "N/A"),
                "<gray>Equipped Wrap: <white>" + (ov.getVipFxId() != null ? ov.getVipFxId() : "None"),
                supportsWraps ? "<green>✔ Supports animated wraps" : "<red>✗ Fixed livery (no animated wraps)"
        )));

        int[] slots = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22};
        VipFxWrap[] wraps = VipFxWrap.values();
        for (int i = 0; i < wraps.length && i < slots.length; i++) {
            VipFxWrap fx = wraps[i];
            boolean equipped = fx.id().equalsIgnoreCase(ov.getVipFxId());
            boolean unlocked = CityPermissions.canUseVipFx(player, fx.id());
            int rgb = parseHexRgb(fx.swatchHex());
            Material mat = BlockColorPalette.matchPaintMaterial(rgb);
            List<String> lore = new ArrayList<>();
            lore.add("<gray>Wrap ID: <white>" + fx.id());
            if (fx.emissive()) {
                lore.add("<gold>✦ Emissive Glow");
            }
            if (equipped) {
                lore.add("<green>✔ EQUIPPED");
            } else if (!supportsWraps) {
                lore.add("<red>This vehicle has a fixed livery");
            } else if (unlocked) {
                lore.add("<yellow>Click <gray>to equip wrap!");
                if (configSupplier.get().getBoolean("wraps.require-consumable-item", true) && !CityPermissions.isAdmin(player)) {
                    lore.add("<gray>Requires & consumes 1x Wrap Token (Minetorio)");
                }
            } else {
                lore.add("<red>🔒 Requires research: <gray>" + CityPermissions.wrapResearchNode(fx.id()));
            }
            inv.setItem(slots[i], makeButton(mat, "<color:" + fx.swatchHex() + ">✦ " + fx.displayName() + (equipped ? " <green>✔" : ""), lore));
        }

        inv.setItem(27, makeButton(Material.ARROW, "<yellow>⬅ Back to Tuning", List.of("<gray>Return to Upgrades & Paint")));
        inv.setItem(31, makeButton(Material.BARRIER, "<red>✖ Clear Active Wrap", List.of("<gray>Restore paint finish (Free)")));

        player.openInventory(inv);
    }

    private static int parseHexRgb(String hex) {
        if (hex == null) return 0xFFFFFF;
        try {
            String clean = hex.startsWith("#") ? hex.substring(1) : hex;
            return Integer.parseInt(clean, 16) & 0xFFFFFF;
        } catch (NumberFormatException e) {
            return 0xFFFFFF;
        }
    }

    private static int[] buildSwatchesForTemplate(VehicleTemplate tpl) {
        int[] defaults = {0xD32F2F, 0x1976D2, 0x388E3C, 0xFBC02D, 0xF57C00, 0x8E24AA, 0xECEFF1, 0x212121};
        List<Integer> combined = new ArrayList<>();
        if (tpl != null && tpl.showroomColors() != null) {
            for (int c : tpl.showroomColors()) {
                int clean = c & 0xFFFFFF;
                if (clean != 0 && !combined.contains(clean) && combined.size() < 8) {
                    combined.add(clean);
                }
            }
        }
        for (int d : defaults) {
            if (!combined.contains(d) && combined.size() < 8) {
                combined.add(d);
            }
        }
        return combined.stream().mapToInt(Integer::intValue).toArray();
    }

    // =========================================================================
    // 5. PAID FUEL & AUTOMOTIVE UTILITY SHOP
    // =========================================================================

    public void openFuelAndUtilityShop(Player player) {
        shopAndGuideMenus.openFuelAndUtilityShop(player);
    }

    public void openGuideMenu(Player player) {
        shopAndGuideMenus.openGuideMenu(player);
    }

    // =========================================================================
    // CLICK & CLOSE HANDLERS
    // =========================================================================

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof CityMenuHolder) {
            event.setCancelled(true);
            return;
        }
        if (event.getView().getTopInventory().getHolder() instanceof com.cityvehicles.model.TrunkInventoryHolder th) {
            queueTrunkSyncNextTick(th.vehicleUuid());
        }
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof com.cityvehicles.model.TrunkInventoryHolder th) {
            queueTrunkSyncNextTick(th.vehicleUuid());
            return;
        }
        if (!(event.getInventory().getHolder() instanceof CityMenuHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) return;
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= event.getInventory().getSize()) return;

        switch (holder.type()) {
            case GARAGE_LIST -> handleGarageClick(player, holder, slot, event.getClick());
            case VEHICLE_DASHBOARD -> handleDashboardClick(player, holder, slot);
            case UPGRADE_TUNING -> handleUpgradeClick(player, holder, slot, event.getClick());
            case DEALERSHIP_SHOP -> shopAndGuideMenus.handleDealershipClick(player, holder, slot, event.isRightClick());
            case FUEL_SHOP -> shopAndGuideMenus.handleFuelShopClick(player, slot);
            case VEHICLE_GUIDE -> shopAndGuideMenus.handleGuideClick(player, slot);
            case SHARED_DRIVERS -> ecosystemMenus.handleSharedDriversClick(player, holder, slot);
            case ADD_SHARED_DRIVER -> ecosystemMenus.handleAddSharedDriverClick(player, holder, slot);
            case MECHANIC_WORKSHOP -> shopAndGuideMenus.handleMechanicClick(player, holder, slot);
            case VIP_FX_PICKER -> handleVipFxClick(player, holder, slot);
            case TICKETS -> ecosystemMenus.handleTicketsClick(player, holder, slot, event.getClick());
            case TRANSFERS -> ecosystemMenus.handleTransfersClick(player, holder, slot, event.getClick());
            case RADIO_PICKER -> ecosystemMenus.handleRadioPickerClick(player, holder, slot);
            case PREFS -> ecosystemMenus.handlePrefsClick(player, slot);
            case MOVE_TO_GARAGE -> ecosystemMenus.handleMoveToGarageClick(player, holder, slot);
        }
    }

    private void queueTrunkSyncNextTick(UUID vehicleUuid) {
        if (vehicleUuid == null || Bukkit.getServer() == null) return;
        var plugin = Bukkit.getPluginManager().getPlugin("CityVehicles");
        Runnable sync = () -> vehicleManager.getActiveVehicle(vehicleUuid).ifPresent(av -> {
            av.syncTrunkToOwnedVehicle();
            vehicleManager.saveOwnedVehicle(av.getOwnedVehicle());
        });
        if (plugin != null && plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, sync);
        } else {
            sync.run();
        }
    }

    @EventHandler
    public void onInventoryClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player)) return;
        Inventory closed = event.getInventory();
        if (closed.getHolder() instanceof com.cityvehicles.model.TrunkInventoryHolder th) {
            vehicleManager.getActiveVehicle(th.vehicleUuid()).ifPresent(active -> {
                if (closed.getViewers().size() <= 1) {
                    active.setTrunkOpen(false);
                }
                active.syncTrunkToOwnedVehicle();
                vehicleManager.saveOwnedVehicle(active.getOwnedVehicle());
            });
        }
    }

    private void handleGarageClick(Player player, CityMenuHolder holder, int slot, ClickType clickType) {
        Garage g = vehicleManager.getGarage(holder.garageName())
                .orElseGet(() -> vehicleManager.getOrCreatePersonalGarage(player.getUniqueId()));
        String[] state = (holder.filterKey() != null ? holder.filterKey() : "ALL:NAME").split(":", 2);
        String filter = state.length > 0 ? normalizeGarageFilter(state[0]) : "ALL";
        String sort = state.length > 1 ? normalizeGarageSort(state[1]) : "NAME";

        if (slot == 38) { openTicketsMenu(player); return; }
        if (slot == 39) { openTransfersMenu(player); return; }
        if (slot == 40) { openDealershipShop(player); return; }
        if (slot == 41) { openFuelAndUtilityShop(player); return; }
        if (slot == 42) { openGuideMenu(player); return; }
        if (slot == 43) { openPrefsMenu(player); return; }

        if (slot == 45 && holder.page() > 0) {
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.1f);
            openGarageMenu(player, g, holder.page() - 1, filter, sort);
            return;
        }
        if (slot == 46) {
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.2f);
            openGarageMenu(player, g, 0, nextGarageFilter(filter), sort);
            return;
        }
        if (slot == 47) {
            List<Garage> accessible = vehicleManager.getAccessibleGarages(player.getUniqueId());
            if (accessible.size() > 1) {
                int curIdx = 0;
                for (int i = 0; i < accessible.size(); i++) {
                    if (accessible.get(i).getName().equalsIgnoreCase(g.getName())) {
                        curIdx = i;
                        break;
                    }
                }
                Garage next = accessible.get((curIdx + 1) % accessible.size());
                player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.15f);
                openGarageMenu(player, next, 0, "ALL", sort);
            }
            return;
        }
        if (slot == 49) {
            int stored = 0;
            int clampedSkipped = 0;
            for (UUID vUuid : new ArrayList<>(g.getVehicleUuids())) {
                OwnedVehicle ov = vehicleManager.getOwnedVehicle(vUuid).orElse(null);
                if (ov == null || vehicleManager.getActiveVehicle(vUuid).isEmpty()) continue;
                if (ov.isWheelClamped() && !CityPermissions.isAdmin(player)) {
                    clampedSkipped++;
                    continue;
                }
                if (CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.REMOVE)
                        || CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.SPAWN)) {
                    if (vehicleManager.despawnVehicle(vUuid)) {
                        stored++;
                    }
                }
            }
            if (stored > 0) {
                player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.1f);
                player.sendMessage(MM.deserialize("<green>✔ Stored <gold>" + stored + "</gold> active vehicle(s) back into your garage."));
            }
            if (clampedSkipped > 0) {
                player.sendMessage(MM.deserialize("<red>🔒 Skipped <gold>" + clampedSkipped + "</gold> wheel-clamped vehicle(s) — contact police or an authorized tow truck."));
            }
            openGarageMenu(player, g, holder.page(), filter, sort);
            return;
        }
        if (slot == 50 && garageBayManager != null) {
            player.closeInventory();
            garageBayManager.enterBay(player, null);
            return;
        }
        if (slot == 51) {
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.2f);
            openGarageMenu(player, g, 0, filter, nextGarageSort(sort));
            return;
        }
        if (slot == 53) {
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.1f);
            openGarageMenu(player, g, holder.page() + 1, filter, sort);
            return;
        }

        if (slot >= GARAGE_PAGE_SIZE || slot >= holder.slotVehicles().size()) return;
        UUID vUuid = holder.slotVehicles().get(slot);
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(vUuid).orElse(null);
        if (ov == null) return;
        VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);

        if (clickType == ClickType.SHIFT_RIGHT) {
            toggleFavoriteVehicle(player, ov);
            openGarageMenu(player, g, holder.page(), filter, sort);
            return;
        }
        if (slot == 50 && garageBayManager != null) {
            player.closeInventory();
            garageBayManager.enterBay(player, null);
            return;
        }
        if (clickType.isRightClick()) {
            if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.UPGRADE)) {
                player.sendMessage(MM.deserialize("<red>You do not have permission to tune vehicles in this garage."));
                return;
            }
            if (tpl != null && !CityPermissions.canTuneModel(player, tpl)) {
                player.sendMessage(MM.deserialize("<red>You lack tuning permission for this model."));
                return;
            }
            openUpgradeTuningMenu(player, ov);
            return;
        }

        ActiveVehicle active = vehicleManager.getActiveVehicle(vUuid).orElse(null);
        if (active != null) {
            if (clickType == ClickType.SHIFT_LEFT) {
                Location vl = active.getLocation();
                String wName = vl.getWorld() != null ? vl.getWorld().getName() : "world";
                String extra = "";
                if (vl.getWorld() == player.getWorld()) {
                    extra = " <gray>(" + CityCommands.formatDirectionAndDistance(
                            player.getLocation().getX(), player.getLocation().getZ(), vl.getX(), vl.getZ()) + ")";
                }
                player.sendMessage(MM.deserialize(String.format(
                        "<aqua>📍 <gold>%s</gold> (<white>%s</white>) is at <white>%s %.0f, %.0f, %.0f</white>%s",
                        ov.getLicensePlate(), safeVehicleName(ov), wName, vl.getX(), vl.getY(), vl.getZ(), extra)));
                player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.8f, 1.4f);
                return;
            }
            if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.REMOVE)
                    && !CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.SPAWN)) {
                player.sendMessage(MM.deserialize("<red>You do not have permission to store vehicles in this garage."));
                return;
            }
            if (ov.isWheelClamped() && !CityPermissions.isAdmin(player)) {
                player.sendMessage(MM.deserialize("<red>🔒 This vehicle is wheel-clamped and cannot be stored. Contact police or an authorized tow truck."));
                return;
            }
            vehicleManager.despawnVehicle(vUuid);
            player.sendMessage(MM.deserialize("<yellow>Stored <gold><name></gold> back in garage.",
                    Placeholder.unparsed("name", ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId())));
            player.closeInventory();
        } else {
            if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.SPAWN)) {
                player.sendMessage(MM.deserialize("<red>You do not have permission to spawn vehicles from this garage."));
                return;
            }
            if (tpl != null && !CityPermissions.canSpawnVehicle(player, tpl)) {
                player.sendMessage(MM.deserialize("<red>You lack permission (<gray>" + CityPermissions.nodeFor("spawn", tpl.id()) + "<red>) to spawn this vehicle."));
                return;
            }
            if (ov.isImpounded()) {
                long nowMs = System.currentTimeMillis();
                FileConfiguration cfg = configSupplier.get();
                if (nowMs < ov.getImpoundHoldUntilMs() && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>⏳ This vehicle is on a police impound hold for <white>"
                            + TransferManager.formatTimeRemaining(ov.getImpoundHoldUntilMs(), nowMs) + "</white> more."));
                    return;
                }
                if (ticketManager != null && ticketManager.outstandingCount(ov.getOwnerUuid()) > 0 && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>⚠ Pay your <yellow>" + ticketManager.outstandingCount(ov.getOwnerUuid())
                            + "</yellow> unpaid ticket(s) (<gold>" + economy.format(ticketManager.outstandingTotal(ov.getOwnerUuid()))
                            + "</gold>) with <white>/cv tickets</white> before releasing from impound."));
                    return;
                }
                boolean requireLot = cfg.getBoolean("impound.require-lot-pickup", true);
                if (requireLot && enforcementManager != null
                        && enforcementManager.hasAnyImpoundRegionConfigured(worldGuardBridge, cfg)
                        && !enforcementManager.isInAnyImpoundRegion(player.getLocation(), worldGuardBridge, cfg)
                        && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<yellow>Visit an Impound Lot region to pick up and pay for this vehicle."));
                    return;
                }
                double fee = VehicleManager.computeImpoundReleaseFee(
                        ov, cfg.getDouble("impound.release-fee", 500.0),
                        cfg.getDouble("impound.daily-storage-fee", 100.0), nowMs);
                if (fee > 0.0 && (player.getUniqueId().equals(ov.getOwnerUuid()) || CityPermissions.isAdmin(player))) {
                    com.cityvehicles.economy.Payments.TransferResult res =
                            com.cityvehicles.economy.Payments.transferToTreasury(
                                    economy, taxesBridge, player, fee,
                                    "Impound release: " + ov.getLicensePlate(),
                                    auditLog, "IMPOUND_BUYOUT", ov,
                                    org.bukkit.Bukkit.getLogger());
                    if (res.success()) {
                        vehicleManager.releaseFromImpound(ov);
                        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.9f, 1.25f);
                        player.sendMessage(MM.deserialize("<green>✔ Paid <gold>" + economy.format(fee)
                                + "</gold> impound release fee for <white>" + ov.getLicensePlate() + "</white>!"));
                        openGarageMenu(player, g, holder.page(), filter, sort);
                    } else if ("deposit_failed".equals(res.failureReason())) {
                        player.sendMessage(MM.deserialize("<red>Impound buyout failed: treasury deposit rejected"
                                + (res.refunded() ? " and your payment was refunded." : " — contact an admin.")));
                    } else {
                        player.sendMessage(MM.deserialize("<red>Insufficient funds! Impound release costs <gold>" + economy.format(fee) + "</gold>."));
                    }
                    return;
                }
                player.sendMessage(MM.deserialize("<red>This vehicle is impounded: <white><reason>",
                        Placeholder.unparsed("reason", ov.getImpoundReason() != null ? ov.getImpoundReason() : "Police Impound")));
                return;
            }
            player.closeInventory();
            var spawned = vehicleManager.spawnVehicle(ov, player.getLocation(), player);
            if (spawned.isPresent()) {
                player.sendMessage(MM.deserialize("<green>✔ Spawned <gold><name></gold>!",
                        Placeholder.unparsed("name", ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId())));
                player.playSound(player.getLocation(), Sound.ENTITY_ARMOR_STAND_PLACE, 1.0f, 1.1f);
            }
        }
    }

    private void handleDashboardClick(Player player, CityMenuHolder holder, int slot) {
        ActiveVehicle active = vehicleManager.getActiveVehicle(holder.targetVehicleUuid()).orElse(null);
        if (active == null) {
            player.closeInventory();
            return;
        }
        OwnedVehicle ov = active.getOwnedVehicle();
        Garage g = vehicleManager.getGarage(ov.getGarageName()).orElse(null);

        if (slot < 8 && slot < active.getTemplate().seats().size()) {
            player.closeInventory();
            if (!vehicleManager.seatPassenger(active, player, slot, false)) {
                player.sendMessage(MM.deserialize("<red>Unable to enter that seat (occupied or missing ride permission)."));
            }
            return;
        }
        switch (slot) {
            case 11 -> {
                toggleFavoriteVehicle(player, ov);
                openVehicleDashboard(player, active);
            }
            case 13 -> openPrefsMenu(player);
            case 15 -> openMoveToGarageMenu(player, ov);
            case 18 -> {
                if (!active.getTemplate().hasTrunk() || active.getTrunkInventory() == null) return;
                if (active.getLocation().getWorld() != player.getWorld()
                        || active.getLocation().distanceSquared(player.getLocation()) > 6.5 * 6.5) {
                    player.sendMessage(MM.deserialize("<yellow>Move within 6 blocks of the vehicle to open its trunk."));
                    return;
                }
                if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.OPEN_TRUNK) && ov.isLocked()) {
                    MessageService.sendOrFallback(messageService, player, "trunk-locked", Map.of(),
                            "<red>🔒 Vehicle trunk is locked.");
                    return;
                }
                active.setTrunkOpen(true);
                player.openInventory(active.getTrunkInventory());
            }
            case 19 -> {
                if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.LOCK)) {
                    player.sendMessage(MM.deserialize("<red>You do not have permission to lock/unlock this vehicle."));
                    return;
                }
                ov.setLocked(!ov.isLocked());
                vehicleManager.saveOwnedVehicle(ov);
                player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 1.0f, ov.isLocked() ? 0.8f : 1.4f);
                openVehicleDashboard(player, active);
            }
            case 20 -> {
                ov.setLightsEnabled(!ov.isLightsEnabled());
                vehicleManager.saveOwnedVehicle(ov);
                vehicleManager.getRenderer().updateTransforms(active, 0.05);
                openVehicleDashboard(player, active);
            }
            case 21 -> {
                if (configSupplier.get().getBoolean("radio.enabled", true) && active.getTemplate().hasRadio()) {
                    openRadioPickerMenu(player, active);
                }
            }
            case 22 -> {
                if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.UPGRADE)) {
                    player.sendMessage(MM.deserialize("<red>You do not have permission to tune this vehicle."));
                    return;
                }
                openUpgradeTuningMenu(player, ov);
            }
            case 23 -> {
                if (!active.getTemplate().isEmergencyVehicle()) return;
                com.cityvehicles.model.SirenMode nextMode = active.getSirenMode().next();
                active.setSirenMode(nextMode);
                vehicleManager.saveOwnedVehicle(ov);
                vehicleManager.getRenderer().updateTransforms(active, 0.05);
                openVehicleDashboard(player, active);
            }
            case 24 -> {
                if (!player.getUniqueId().equals(ov.getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>Only the vehicle owner can cut a replacement key."));
                    return;
                }
                if (CityPermissions.isTitleLocked(ov) && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>" + MessageService.escape(CityPermissions.describeTitleLock(ov))));
                    return;
                }
                double fee = configSupplier.get().getDouble("keys.replacement-cost", 150.0);
                if (!CityPermissions.isAdmin(player) && fee > 0.0 && !chargeOrWarn(player, fee)) {
                    return;
                }
                ov.rekey();
                vehicleManager.saveOwnedVehicle(ov);
                if (auditLog != null) {
                    auditLog.log(player, "KEY_REPLACED", ov, String.format("gen=%d fee=%.2f", ov.getKeyGeneration(), fee));
                }
                VehicleItemManager.giveItemOrDrop(player, itemManager.createUnifiedKey(active.getTemplate(), ov));
                player.playSound(player.getLocation(), Sound.BLOCK_ANVIL_USE, 0.7f, 1.4f);
                MessageService.sendOrFallback(messageService, player, "key-replaced",
                        Map.of("plate", ov.getLicensePlate() != null ? ov.getLicensePlate() : ov.getTemplateId(),
                                "cost", CityPermissions.isAdmin(player) || fee <= 0 ? "Free" : economy.format(fee)),
                        "<green>🔑 Replaced key for <white>%plate%</white> (%cost%)! Your lost key is now permanently invalidated.");
            }
            case 25 -> {
                if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.SPAWN)) {
                    player.sendMessage(MM.deserialize("<red>Only the owner can toggle Persistent Parking."));
                    return;
                }
                ov.setPersistentSpawn(!ov.isPersistentSpawn());
                if (ov.isPersistentSpawn()) {
                    ov.rememberParkedAt(active.getLocation());
                }
                vehicleManager.saveOwnedVehicle(ov);
                openVehicleDashboard(player, active);
            }
            case 26 -> {
                if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.REMOVE)
                        && !CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.SPAWN)) {
                    player.sendMessage(MM.deserialize("<red>You do not have permission to store this vehicle."));
                    return;
                }
                if (ov.isWheelClamped() && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>🔒 This vehicle is wheel-clamped and cannot be stored. Contact police or an authorized tow truck."));
                    return;
                }
                player.closeInventory();
                vehicleManager.despawnVehicle(active.getVehicleUuid());
                player.sendMessage(MM.deserialize("<yellow>Stored vehicle in garage."));
            }
            case 27 -> {
                if (!active.getTemplate().hasEngine()) return;
                if (ov.isLocked() && !CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.REPAIR)) {
                    player.sendMessage(MM.deserialize("<red>🔒 Unlock the vehicle before opening the hood."));
                    return;
                }
                boolean nextHood = !active.isHoodOpen();
                active.setHoodOpen(nextHood);
                player.playSound(active.getLocation(), Sound.BLOCK_IRON_TRAPDOOR_OPEN, 0.8f, nextHood ? 0.9f : 1.2f);
                openVehicleDashboard(player, active);
            }
            case 28 -> {
                if (!player.getUniqueId().equals(ov.getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>Only the vehicle owner can manage shared drivers."));
                    return;
                }
                openSharedDriversMenu(player, ov);
            }
            case 29 -> {
                player.closeInventory();
                String cmd = active.getTowedVehicleUuid() != null ? "cv unload" : "cv load";
                player.performCommand(cmd);
            }
            case 30 -> {
                boolean nextOpen = !active.isDoorsOpen();
                active.setDoorsOpen(nextOpen);
                vehicleManager.getRenderer().playDoorAnimation(active, nextOpen);
                player.playSound(active.getLocation(), Sound.BLOCK_IRON_DOOR_OPEN, 0.7f, nextOpen ? 1.15f : 0.85f);
                openVehicleDashboard(player, active);
            }
            case 31 -> {
                int nextSig = switch (active.getTurnSignal()) {
                    case 0 -> -1;
                    case -1 -> 1;
                    case 1 -> 2;
                    default -> 0;
                };
                active.setTurnSignal(nextSig);
                player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.3f);
                openVehicleDashboard(player, active);
            }
            case 32 -> {
                if (!active.getTemplate().hasEngine()) return;
                if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.RIDE)) {
                    player.sendMessage(MM.deserialize("<red>You do not have permission to toggle this engine."));
                    return;
                }
                boolean nextEngine = !active.isEngineOn();
                active.setEngineOn(nextEngine);
                player.playSound(active.getLocation(), nextEngine ? Sound.BLOCK_IRON_TRAPDOOR_OPEN : Sound.BLOCK_IRON_TRAPDOOR_CLOSE, 0.8f, nextEngine ? 1.2f : 0.7f);
                openVehicleDashboard(player, active);
            }
            case 33 -> {
                if (active.isCruiseActive()) {
                    active.clearCruiseControl();
                    player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 0.9f);
                } else if (Math.abs(active.getCurrentSpeedKmh()) >= 10.0) {
                    active.setCruiseSpeedKmh(Math.min(ov.getEffectiveMaxSpeedKmh(active.getTemplate()), Math.abs(active.getCurrentSpeedKmh())));
                    player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.8f, 1.4f);
                } else {
                    player.sendMessage(MM.deserialize("<yellow>Drive at least 10 km/h or run <white>/v cruise <kmh></white>."));
                }
                openVehicleDashboard(player, active);
            }
            case 34 -> {
                if (!hasDumpBedPart(active.getTemplate())) return;
                if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.RIDE) && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>You do not have permission to operate this dump bed."));
                    return;
                }
                boolean nextRaised = !active.isDumpBedRaised();
                active.setDumpBedRaised(nextRaised);
                player.playSound(active.getLocation(), nextRaised ? Sound.BLOCK_PISTON_EXTEND : Sound.BLOCK_PISTON_CONTRACT, 0.85f, 0.7f);
                openVehicleDashboard(player, active);
            }
            case 35 -> {
                if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.TUNE)
                        && !CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.UPGRADE)) {
                    player.sendMessage(MM.deserialize("<red>You do not have permission to customize this vehicle."));
                    return;
                }
                openVipFxMenu(player, ov);
            }
            default -> {
            }
        }
    }

    private void handleUpgradeClick(Player player, CityMenuHolder holder, int slot, ClickType clickType) {
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(holder.targetVehicleUuid()).orElse(null);
        if (ov == null) return;
        VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);
        if (tpl == null) return;
        VehicleStatSpec s = tpl.stats();
        FileConfiguration cfg = configSupplier.get();
        Garage g = vehicleManager.getGarage(ov.getGarageName()).orElse(null);

        // Enforce title-lock & access guards before mutating any upgrade/drift/rim/paint
        boolean isPaintSlot = slot == 18 || (slot >= 19 && slot < 27);
        if (slot == 10 || slot == 11 || slot == 12 || slot == 13 || slot == 14) {
            if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.UPGRADE)) {
                player.sendMessage(MM.deserialize(CityPermissions.isTitleLocked(ov)
                        ? "<red>" + CityPermissions.describeTitleLock(ov)
                        : "<red>You do not have permission to upgrade this vehicle."));
                return;
            }
        } else if (isPaintSlot) {
            // Artists can repaint any unlocked vehicle; others need artist permission
            if (!CityPermissions.canPaintVehicle(player)) {
                MessageService.sendOrFallback(messageService, player, "artist-required",
                        Map.of(), "<red>🎨 Only players with <gray>cityvehicles.artist</gray> can repaint vehicles.");
                return;
            }
            if (ov.isLocked() && !CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.TUNE)
                    && !CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.UPGRADE)) {
                player.sendMessage(MM.deserialize("<red>🔒 Unlock the vehicle before repainting it."));
                return;
            }
        } else if (slot == 15 || slot == 28 || slot == 29 || slot == 32) {
            if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.TUNE)
                    && !CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.UPGRADE)) {
                player.sendMessage(MM.deserialize(CityPermissions.isTitleLocked(ov)
                        ? "<red>" + CityPermissions.describeTitleLock(ov)
                        : "<red>You do not have permission to customize this vehicle."));
                return;
            }
        }

        switch (slot) {
            case 10 -> {
                if (ov.getSpeedBonus() >= s.maxSpeedUpgradeBonusKmh()) return;
                if (!chargeOrWarn(player, s.maxSpeedUpgradeCost())) return;
                ov.setSpeedBonus(Math.min(s.maxSpeedUpgradeBonusKmh(), ov.getSpeedBonus() + s.maxSpeedUpgradeStepKmh()));
                player.playSound(player.getLocation(), Sound.BLOCK_ANVIL_USE, 0.8f, 1.3f);
            }
            case 11 -> {
                if (ov.getAccelerationBonus() >= s.maxAccelerationBonus()) return;
                if (!chargeOrWarn(player, s.accelerationUpgradeCost())) return;
                ov.setAccelerationBonus(Math.min(s.maxAccelerationBonus(), ov.getAccelerationBonus() + s.accelerationUpgradeStep()));
                player.playSound(player.getLocation(), Sound.BLOCK_ANVIL_USE, 0.8f, 1.3f);
            }
            case 12 -> {
                if (tpl.isHumanPowered()) return;
                if (ov.getFuelTankBonus() >= s.maxFuelTankBonusLiters()) return;
                if (!chargeOrWarn(player, s.fuelTankUpgradeCost())) return;
                ov.setFuelTankBonus(Math.min(s.maxFuelTankBonusLiters(), ov.getFuelTankBonus() + s.fuelTankUpgradeStepLiters()));
                player.playSound(player.getLocation(), Sound.BLOCK_ANVIL_USE, 0.8f, 1.3f);
            }
            case 13 -> {
                if (ov.getTurningBonus() >= s.maxTurningRadiusBonus()) return;
                if (!chargeOrWarn(player, s.turningUpgradeCost())) return;
                ov.setTurningBonus(Math.min(s.maxTurningRadiusBonus(), ov.getTurningBonus() + s.turningUpgradeStep()));
                player.playSound(player.getLocation(), Sound.BLOCK_ANVIL_USE, 0.8f, 1.3f);
            }
            case 14 -> ov.setDrifted(!ov.isDrifted());
            case 15 -> {
                boolean hasWheels = tpl.visual() instanceof VisualSpec.ItemParts ip
                        && ip.parts().stream().anyMatch(p -> p.role() == BoneRole.FRONT_WHEEL
                        || p.role() == BoneRole.REAR_WHEEL);
                if (!hasWheels) {
                    player.sendMessage(MM.deserialize("<gray>This vehicle does not have swappable wheels."));
                    return;
                }
                List<RimDesign> rims = vehicleManager.getAllRimDesigns().stream()
                        .sorted(Comparator.comparing(RimDesign::id))
                        .toList();
                if (!rims.isEmpty()) {
                    int idx = 0;
                    for (int i = 0; i < rims.size(); i++) {
                        if (rims.get(i).id().equalsIgnoreCase(ov.getRimDesignId())) {
                            idx = (i + 1) % rims.size();
                            break;
                        }
                    }
                    RimDesign nextRim = rims.get(idx);
                    if (!nextRim.id().equalsIgnoreCase(ov.getRimDesignId()) && !CityPermissions.isAdmin(player) && !chargeOrWarn(player, nextRim.price())) {
                        return;
                    }
                    ov.setRimDesignId(nextRim.id());
                    vehicleManager.getActiveVehicle(ov.getVehicleUuid())
                            .ifPresent(av -> vehicleManager.getRenderer().applyRimDesign(av, nextRim.id()));
                    player.playSound(player.getLocation(), Sound.BLOCK_SMITHING_TABLE_USE, 0.9f, 1.3f);
                }
            }
            case 16 -> {
                if (!cfg.getBoolean("repair.allow-gui-instant-service", false)) {
                    MessageService.sendOrFallback(messageService, player, "repair-auto-disabled",
                            Map.of(), "<yellow>🔧 Auto-repair is disabled. Use <white>/v repair</white> with Minetorio Spare Parts!");
                    return;
                }
                double overhaulCost = cfg.getDouble("economy.overhaul-cost", 350.0);
                if (!chargeOrWarn(player, overhaulCost)) return;
                ov.restoreAllComponents(s.maxHealth());
                ov.setCurrentFuel(ov.getEffectiveFuelTankLiters(tpl));
                vehicleManager.getActiveVehicle(ov.getVehicleUuid()).ifPresent(av -> {
                    av.setWaterStalled(false);
                    av.setEngineOnFire(false);
                });
                player.playSound(player.getLocation(), Sound.BLOCK_SMITHING_TABLE_USE, 1.0f, 1.1f);
            }
            case 18 -> {
                ov.setPaintRgb(-1);
                ov.setVipFxId(null);
                vehicleManager.getActiveVehicle(ov.getVehicleUuid())
                        .ifPresent(av -> vehicleManager.getRenderer().applyPaintColor(av, -1));
                player.playSound(player.getLocation(), Sound.ITEM_BUCKET_EMPTY, 1.0f, 1.2f);
            }
            case 27 -> {
                Garage back = g != null ? g : vehicleManager.getOrCreatePersonalGarage(player.getUniqueId());
                openGarageMenu(player, back);
                return;
            }
            case 28 -> {
                if (clickType == ClickType.RIGHT) {
                    if (ov.getUnderglowColor() != null) {
                        ov.setUnderglowEnabled(!ov.isUnderglowEnabled());
                        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.25f);
                    }
                } else {
                    UnderglowPreset[] presets = UnderglowPreset.values();
                    int idx = 0;
                    if (ov.getUnderglowColor() != null) {
                        for (int i = 0; i < presets.length; i++) {
                            if (presets[i].spec() != null && presets[i].spec().equalsIgnoreCase(ov.getUnderglowColor())) {
                                idx = i;
                                break;
                            }
                        }
                    }
                    UnderglowPreset next = presets[(idx + 1) % presets.length];
                    double baseCost = cfg.getDouble("economy.underglow-cost", 500.0);
                    double cost = next == UnderglowPreset.OFF ? 0.0 : UnderglowPreset.priceFor(next.spec(), baseCost);
                    if (cost > 0.0 && !CityPermissions.isAdmin(player) && !chargeOrWarn(player, cost)) return;
                    ov.setUnderglowColor(next.spec());
                    ov.setUnderglowEnabled(next.spec() != null);
                    player.playSound(player.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.9f, 1.3f);
                }
            }
            case 29 -> {
                HeadlightTint[] tints = HeadlightTint.values();
                HeadlightTint current = HeadlightTint.fromId(ov.getHeadlightColor());
                HeadlightTint next = tints[(current.ordinal() + 1) % tints.length];
                if (next.defaultPrice() > 0.0 && !CityPermissions.isAdmin(player) && !chargeOrWarn(player, next.defaultPrice())) return;
                ov.setHeadlightColor(next.id());
                ov.setLightsEnabled(true);
                vehicleManager.getActiveVehicle(ov.getVehicleUuid()).ifPresent(ActiveVehicle::markRenderDirty);
                player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.9f, 1.4f);
            }
            case 32 -> {
                LicensePlateStyle[] styles = LicensePlateStyle.values();
                LicensePlateStyle current = LicensePlateStyle.fromId(ov.getPlateStyle());
                LicensePlateStyle next = styles[(current.ordinal() + 1) % styles.length];
                if (next.defaultPrice() > 0.0 && !CityPermissions.isAdmin(player) && !chargeOrWarn(player, next.defaultPrice())) return;
                ov.setPlateStyle(next.id());
                vehicleManager.getActiveVehicle(ov.getVehicleUuid()).ifPresent(av -> vehicleManager.getRenderer().applyPlateStyle(av));
                player.playSound(player.getLocation(), Sound.ITEM_BOOK_PAGE_TURN, 0.9f, 1.25f);
            }
            case 33 -> {
                if (garageBayManager != null) {
                    player.closeInventory();
                    garageBayManager.enterBayForVehicle(player, ov.getVehicleUuid());
                    return;
                }
            }
            case 30 -> {
                if (!player.getUniqueId().equals(ov.getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>Only the vehicle owner can manage shared drivers."));
                    return;
                }
                openSharedDriversMenu(player, ov);
                return;
            }
            case 31 -> {
                if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.TUNE)
                        && !CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.UPGRADE)) {
                    player.sendMessage(MM.deserialize("<red>You do not have permission to customize this vehicle."));
                    return;
                }
                openVipFxMenu(player, ov);
                return;
            }
            case 35 -> {
                if (!cfg.getBoolean("economy.gui-sell-enabled", false)) return;
                if (!player.getUniqueId().equals(ov.getOwnerUuid()) && !CityPermissions.isAdmin(player)) return;
                if (CityPermissions.isTitleLocked(ov)) {
                    player.sendMessage(MM.deserialize("<red>" + CityPermissions.describeTitleLock(ov)));
                    return;
                }
                if (clickType != ClickType.SHIFT_RIGHT) {
                    player.sendMessage(MM.deserialize("<yellow>Shift + Right-Click the Sell button to confirm selling your vehicle."));
                    return;
                }
                double ratio = Math.max(0.0, Math.min(1.0, cfg.getDouble("economy.sell-refund-ratio", 0.60)));
                double refund = computeConditionSellRefund(tpl.buyPrice(), ratio, ov.getCurrentHealth(), s.maxHealth(),
                        (ov.getSpeedBonus() + ov.getAccelerationBonus() + ov.getFuelTankBonus() + ov.getTurningBonus()) * 15.0);
                vehicleManager.deleteOwnedVehicle(ov.getVehicleUuid());
                if (refund > 0.0) {
                    economy.deposit(player, refund);
                }
                if (auditLog != null) auditLog.log(player, "SELL_TO_DEALER", ov, String.format("refund=%.2f", refund));
                player.closeInventory();
                player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1.0f, 1.1f);
                player.sendMessage(MM.deserialize("<green>✔ Sold <gold><name></gold> for <green>" + economy.format(refund) + "</green>!",
                        Placeholder.unparsed("name", ov.getCustomName() != null ? ov.getCustomName() : tpl.displayName())));
                return;
            }
            default -> {
                int[] swatches = buildSwatchesForTemplate(tpl);
                if (slot >= 19 && slot < 19 + swatches.length) {
                    if (!CityPermissions.canPaintVehicle(player)) {
                        MessageService.sendOrFallback(messageService, player, "artist-required",
                                Map.of(), "<red>🎨 Only players with <gray>cityvehicles.artist</gray> can repaint vehicles.");
                        return;
                    }
                    double paintCost = cfg.getDouble("economy.paint-cost", 250.0);
                    if (!chargeOrWarn(player, paintCost)) return;
                    int newColor = swatches[slot - 19];
                    ov.setPaintRgb(newColor);
                    ov.setVipFxId(null);
                    vehicleManager.getActiveVehicle(ov.getVehicleUuid())
                            .ifPresent(av -> vehicleManager.getRenderer().applyPaintColor(av, newColor));
                    player.playSound(player.getLocation(), Sound.ITEM_BRUSH_BRUSHING_GENERIC, 1.0f, 1.2f);
                } else {
                    return;
                }
            }
        }
        vehicleManager.saveOwnedVehicle(ov);
        openUpgradeTuningMenu(player, ov);
    }

    private void handleVipFxClick(Player player, CityMenuHolder holder, int slot) {
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(holder.targetVehicleUuid()).orElse(null);
        if (ov == null) {
            player.closeInventory();
            return;
        }
        if (slot == 27) {
            openUpgradeTuningMenu(player, ov);
            return;
        }
        Garage g = vehicleManager.getGarage(ov.getGarageName()).orElse(null);
        if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.TUNE)
                && !CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.UPGRADE)) {
            player.sendMessage(MM.deserialize(CityPermissions.isTitleLocked(ov)
                    ? "<red>" + CityPermissions.describeTitleLock(ov)
                    : "<red>You do not have permission to customize this vehicle."));
            return;
        }
        if (slot == 31) {
            ActiveVehicle active = vehicleManager.getActiveVehicle(ov.getVehicleUuid()).orElse(null);
            if (active != null) {
                vehicleManager.getRenderer().applyVipFx(active, null);
            } else {
                ov.setVipFxId(null);
            }
            vehicleManager.saveOwnedVehicle(ov);
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 0.9f);
            player.sendMessage(MM.deserialize("<gray>Cleared animated FX wrap."));
            openVipFxMenu(player, ov);
            return;
        }
        int[] slots = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22};
        int wrapIdx = -1;
        for (int i = 0; i < slots.length; i++) {
            if (slots[i] == slot) {
                wrapIdx = i;
                break;
            }
        }
        VipFxWrap[] wraps = VipFxWrap.values();
        if (wrapIdx < 0 || wrapIdx >= wraps.length) return;
        VipFxWrap fx = wraps[wrapIdx];
        if (!CityPermissions.canUseVipFx(player, fx.id())) {
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.8f, 1.0f);
            MessageService.sendOrFallback(messageService, player, "wrap-research-required",
                    Map.of("wrap", fx.displayName(), "node", CityPermissions.wrapResearchNode(fx.id())),
                    "<red>🔒 You haven't researched <gold>%wrap%</gold> yet! <gray>(Requires <white>%node%</white>)");
            return;
        }
        VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);
        if (tpl == null || !(tpl.visual() instanceof VisualSpec.ItemParts ip)
                || ip.parts().stream().noneMatch(p -> p.paintable() && p.tintableItemModel() != null)) {
            player.sendMessage(MM.deserialize("<yellow>This vehicle has a fixed livery and does not support animated FX wraps."));
            return;
        }
        boolean requireToken = configSupplier.get().getBoolean("wraps.require-consumable-item", true);
        if (requireToken && !CityPermissions.isAdmin(player) && !itemManager.consumeWrapToken(player, fx.id())) {
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.8f, 1.0f);
            MessageService.sendOrFallback(messageService, player, "wrap-token-required",
                    Map.of("wrap", fx.displayName()),
                    "<red>✨ Wraps are one-time use! Hold a crafted <gold>%wrap%</gold> Wrap Token <gray>(Minetorio)</gray>.");
            return;
        }
        ActiveVehicle active = vehicleManager.getActiveVehicle(ov.getVehicleUuid()).orElse(null);
        if (active != null) {
            vehicleManager.getRenderer().applyVipFx(active, fx.id());
        } else {
            ov.setVipFxId(fx.id());
        }
        vehicleManager.saveOwnedVehicle(ov);
        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.85f, 1.35f);
        player.sendMessage(MM.deserialize("<green>✨ Equipped <color:" + fx.swatchHex() + ">" + fx.displayName() + "</color> animated wrap!"));
        openVipFxMenu(player, ov);
    }

    public void openSharedDriversMenu(Player player, OwnedVehicle ov) {
        ecosystemMenus.openSharedDriversMenu(player, ov);
    }

    public void openAddSharedDriverMenu(Player player, OwnedVehicle ov) {
        ecosystemMenus.openAddSharedDriverMenu(player, ov);
    }

    public void openMechanicWorkshop(Player player, ActiveVehicle nearby) {
        shopAndGuideMenus.openMechanicWorkshop(player, nearby);
    }

    boolean chargeOrWarn(Player player, double amount) {
        if (amount <= 0.0) return true;
        if (!economy.isAvailable()) {
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1.0f, 1.0f);
            player.sendMessage(MM.deserialize("<red>Economy service (Vault) is currently unavailable."));
            return false;
        }
        if (!economy.withdraw(player, amount)) {
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1.0f, 1.0f);
            player.sendMessage(MM.deserialize("<red>Insufficient funds! Required: <gold>" + economy.format(amount)
                    + "</gold> <gray>(Balance: " + economy.format(economy.getBalance(player)) + ")"));
            return false;
        }
        return true;
    }

    /** Pure testable condition-based sell-back refund: base*ratio*(0.4 + 0.6*hpRatio) + upgradeValue*0.4. */
    public static double computeConditionSellRefund(double basePrice, double refundRatio, double currentHp, double maxHp, double upgradeBonusValue) {
        double hpRatio = maxHp > 0.0 ? Math.max(0.0, Math.min(1.0, currentHp / maxHp)) : 1.0;
        double conditionFactor = 0.4 + 0.6 * hpRatio;
        double raw = Math.max(0.0, basePrice) * Math.max(0.0, Math.min(1.0, refundRatio)) * conditionFactor
                + Math.max(0.0, upgradeBonusValue) * 0.4;
        return Math.round(raw * 100.0) / 100.0;
    }

    static ItemStack makeFiller() {
        return makeButton(Material.GRAY_STAINED_GLASS_PANE, " ", List.of());
    }

    static void fillRange(Inventory inv, int fromInclusive, int toInclusive) {
        ItemStack pane = makeFiller();
        for (int i = fromInclusive; i <= toInclusive; i++) {
            inv.setItem(i, pane);
        }
    }

    static ItemStack makePlayerHead(UUID ownerUuid, String nameMini, List<String> loreMini) {
        ItemStack skull = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta meta = (SkullMeta) skull.getItemMeta();
        if (meta != null) {
            meta.setOwningPlayer(Bukkit.getOfflinePlayer(ownerUuid));
            meta.displayName(noItalic(nameMini));
            meta.lore(loreMini.stream().map(GuiManager::noItalic).toList());
            skull.setItemMeta(meta);
        }
        return skull;
    }

    static ItemStack makeButton(Material material, String nameMini, List<String> loreMini) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(noItalic(nameMini));
            meta.lore(loreMini.stream().map(GuiManager::noItalic).toList());
            stack.setItemMeta(meta);
        }
        return stack;
    }

    static Component mm(String mini) {
        return MM.deserialize(mini);
    }

    static Component mm(String mini, TagResolver resolver) {
        return MM.deserialize(mini, resolver);
    }

    static Component noItalic(String mini) {
        return MM.deserialize(mini).decoration(TextDecoration.ITALIC, false);
    }

    static Component noItalic(String mini, TagResolver resolver) {
        return MM.deserialize(mini, resolver).decoration(TextDecoration.ITALIC, false);
    }
}
