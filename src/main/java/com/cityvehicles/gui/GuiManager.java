package com.cityvehicles.gui;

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
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VipFxWrap;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.prefs.PlayerPrefsManager;
import com.cityvehicles.render.BlockColorPalette;
import com.cityvehicles.showroom.ShowroomListingManager;
import com.cityvehicles.transfer.TransferManager;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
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
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Paginated 3D Chest GUI system for Garages, Dealership Showroom, Vehicle Dashboard,
 * Upgrades & Rims & Paint Tuning, Fuel & Utility Shop, VIP FX Wraps, and Player Handbook.
 * Every menu binds clickable slots explicitly via {@link #bind} into {@link CityMenuHolder#slotActions()},
 * eliminating raw-slot switch drift and preventing filler panes from ever triggering actions.
 */
public class GuiManager implements Listener {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final int GARAGE_PAGE_SIZE = 36;
    private static final long SEARCH_TIMEOUT_MS = 20_000L;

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
        UPGRADE_CONFIRM,
        COSMETIC_PICKER,
        PAYMENT_CONFIRM,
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
            List<String> slotTemplates,
            Map<Integer, BiConsumer<Player, ClickType>> slotActions
    ) implements InventoryHolder {
        public CityMenuHolder(
                MenuType type,
                UUID targetVehicleUuid,
                String garageName,
                String filterKey,
                int page,
                List<UUID> slotVehicles,
                List<String> slotTemplates
        ) {
            this(type, targetVehicleUuid, garageName, filterKey, page, slotVehicles, slotTemplates, Map.of());
        }

        public CityMenuHolder {
            slotVehicles = slotVehicles != null ? slotVehicles : List.of();
            slotTemplates = slotTemplates != null ? slotTemplates : List.of();
            slotActions = slotActions != null ? Collections.unmodifiableMap(slotActions) : Map.of();
        }

        @Override
        public @NotNull Inventory getInventory() {
            return Bukkit.createInventory(this, 54);
        }
    }

    /** Result of parsing a player's chat input for Garage / Dealership interactive search. */
    public record SearchInputResult(boolean cancelled, String query) {}

    private enum SearchKind { GARAGE, DEALERSHIP }

    private record PendingSearch(
            SearchKind kind,
            String garageName,
            String filter,
            String sort,
            String previousQuery,
            long expiresAtMs
    ) {}

    private final VehicleManager vehicleManager;
    private final VehicleItemManager itemManager;
    private final RadioManager radioManager;
    private final EconomyBridge economy;
    private final Supplier<FileConfiguration> configSupplier;
    private final EcosystemGuiMenus ecosystemMenus;
    private final ShopAndGuideMenus shopAndGuideMenus;
    private final Map<UUID, PendingSearch> pendingSearches = new ConcurrentHashMap<>();

    private CityTaxesBridge taxesBridge;
    private TransferManager transferManager;
    private ShowroomListingManager showroomListingManager;
    private TicketManager ticketManager;
    private MechanicInvoiceManager mechanicInvoiceManager;
    private AuditLog auditLog;
    private EnforcementManager enforcementManager;
    private com.cityvehicles.integration.WorldGuardBridge worldGuardBridge;
    private MessageService messageService;
    private PlayerPrefsManager prefsManager;
    private com.cityvehicles.integration.CityMarriageBridge marriageBridge;
    private com.cityvehicles.render.VehicleVisibilityCuller visibilityCuller;
    private com.cityvehicles.showroom.GarageBayManager garageBayManager;
    private com.cityvehicles.repair.RepairManager repairManager;
    private com.cityvehicles.upgrade.UpgradeManager upgradeManager;

    public void setGarageBayManager(com.cityvehicles.showroom.GarageBayManager garageBayManager) {
        this.garageBayManager = garageBayManager;
    }

    public void setRepairManager(com.cityvehicles.repair.RepairManager repairManager) {
        this.repairManager = repairManager;
    }

    com.cityvehicles.repair.RepairManager getRepairManager() { return repairManager; }

    public void setUpgradeManager(com.cityvehicles.upgrade.UpgradeManager upgradeManager) {
        this.upgradeManager = upgradeManager;
    }

    com.cityvehicles.upgrade.UpgradeManager getUpgradeManager() { return upgradeManager; }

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

    public void setMessageService(MessageService messageService) {
        this.messageService = messageService;
    }

    public void setPrefsManager(PlayerPrefsManager prefsManager) {
        this.prefsManager = prefsManager;
    }

    public void setMarriageBridge(com.cityvehicles.integration.CityMarriageBridge marriageBridge) {
        this.marriageBridge = marriageBridge;
    }

    public void setVisibilityCuller(com.cityvehicles.render.VehicleVisibilityCuller visibilityCuller) {
        this.visibilityCuller = visibilityCuller;
    }

    void refreshVisibilityForPlayer(Player player) {
        if (visibilityCuller != null && player != null) {
            visibilityCuller.refreshPlayer(player, vehicleManager.getActiveVehicles(), showroomListingManager);
        }
    }

    public void cleanupPlayer(UUID playerUuid) {
        if (playerUuid != null) {
            pendingSearches.remove(playerUuid);
        }
        if (mechanicInvoiceManager != null) {
            mechanicInvoiceManager.cleanupPlayer(playerUuid);
        }
    }

    CityTaxesBridge getTaxesBridge() { return taxesBridge; }
    TransferManager getTransferManager() { return transferManager; }
    TicketManager getTicketManager() { return ticketManager; }
    MechanicInvoiceManager getMechanicInvoiceManager() { return mechanicInvoiceManager; }
    AuditLog getAuditLog() { return auditLog; }
    MessageService getMessageService() { return messageService; }
    PlayerPrefsManager getPrefsManager() { return prefsManager; }
    com.cityvehicles.integration.CityMarriageBridge getMarriageBridge() { return marriageBridge; }

    public void openTicketsMenu(Player player) { ecosystemMenus.openTicketsMenu(player, 0); }
    public void openTicketsMenu(Player player, int page) { ecosystemMenus.openTicketsMenu(player, page); }
    public void openTransfersMenu(Player player) { ecosystemMenus.openTransfersMenu(player, 0); }
    public void openTransfersMenu(Player player, int page) { ecosystemMenus.openTransfersMenu(player, page); }
    public void openRadioPickerMenu(Player player, ActiveVehicle active) { ecosystemMenus.openRadioPickerMenu(player, active); }
    public void openPrefsMenu(Player player) { ecosystemMenus.openPrefsMenu(player, null); }
    public void openPrefsMenu(Player player, UUID returnVehicleUuid) { ecosystemMenus.openPrefsMenu(player, returnVehicleUuid); }
    public void openMoveToGarageMenu(Player player, OwnedVehicle ov) { ecosystemMenus.openMoveToGarageMenu(player, ov); }

    // =========================================================================
    // INTERACTIVE CHAT SEARCH (GARAGE & DEALERSHIP)
    // =========================================================================

    /** Pure testable parser for chat-based GUI search prompts. */
    public static SearchInputResult applySearchInput(String rawInput, String previousQuery) {
        String safePrev = previousQuery != null ? previousQuery : "";
        if (rawInput == null) {
            return new SearchInputResult(true, safePrev);
        }
        String trimmed = rawInput.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.equals("cancel") || lower.equals("abort") || lower.equals("exit")) {
            return new SearchInputResult(true, safePrev);
        }
        if (trimmed.isEmpty() || lower.equals("clear") || lower.equals("reset") || lower.equals("none")) {
            return new SearchInputResult(false, "");
        }
        return new SearchInputResult(false, trimmed);
    }

    void promptGarageSearch(Player player, String garageName, String filter, String sort, String currentQuery) {
        pendingSearches.put(player.getUniqueId(), new PendingSearch(
                SearchKind.GARAGE, garageName, filter, sort, currentQuery,
                System.currentTimeMillis() + SEARCH_TIMEOUT_MS
        ));
        player.closeInventory();
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.25f);
        player.sendMessage(mm("<aqua>🔍 Type a vehicle name, plate, or model in chat to search your garage. <gray>(Type <yellow>clear</yellow> to reset or <yellow>cancel</yellow> to abort.)"));
    }

    void promptDealershipSearch(Player player, String filter, String sort, String currentQuery) {
        pendingSearches.put(player.getUniqueId(), new PendingSearch(
                SearchKind.DEALERSHIP, null, filter, sort, currentQuery,
                System.currentTimeMillis() + SEARCH_TIMEOUT_MS
        ));
        player.closeInventory();
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.25f);
        player.sendMessage(mm("<aqua>🔍 Type a vehicle name, ID, or category in chat to search the catalog. <gray>(Type <yellow>clear</yellow> to reset or <yellow>cancel</yellow> to abort.)"));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onAsyncChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        PendingSearch pending = pendingSearches.get(player.getUniqueId());
        if (pending == null) return;
        if (System.currentTimeMillis() > pending.expiresAtMs()) {
            pendingSearches.remove(player.getUniqueId(), pending);
            return;
        }
        pendingSearches.remove(player.getUniqueId(), pending);
        event.setCancelled(true);

        String raw = PlainTextComponentSerializer.plainText().serialize(event.message());
        SearchInputResult res = applySearchInput(raw, pending.previousQuery());
        var plugin = Bukkit.getPluginManager().getPlugin("CityVehicles");
        Runnable reopen = () -> {
            if (!player.isOnline()) return;
            if (res.cancelled()) {
                player.sendMessage(mm("<gray>Search cancelled."));
            }
            if (pending.kind() == SearchKind.GARAGE) {
                Garage g = vehicleManager.getGarage(pending.garageName())
                        .orElseGet(() -> vehicleManager.getOrCreatePersonalGarage(player.getUniqueId()));
                openGarageMenu(player, g, 0, pending.filter(), pending.sort(), res.query());
            } else {
                openDealershipShop(player, pending.filter(), pending.sort(), res.query(), 0);
            }
        };
        if (plugin != null && plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, reopen);
        } else {
            reopen.run();
        }
    }

    // =========================================================================
    // 1. PAGINATED 3D GARAGE MENU
    // =========================================================================

    public void openGarageMenu(Player player, Garage garage) {
        openGarageMenu(player, garage, 0, "ALL", "NAME", "");
    }

    public void openGarageMenu(Player player, Garage garage, int page) {
        openGarageMenu(player, garage, page, "ALL", "NAME", "");
    }

    public void openGarageMenu(Player player, Garage garage, int page, String filterMode, String sortMode) {
        openGarageMenu(player, garage, page, filterMode, sortMode, "");
    }

    public void openGarageMenu(Player player, Garage garage, int page, String filterMode, String sortMode, String searchQuery) {
        String filter = normalizeGarageFilter(filterMode);
        String sort = normalizeGarageSort(sortMode);
        String query = searchQuery != null ? searchQuery.trim() : "";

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
                garageOwned, filter, sort, activeUuids, id -> vehicleManager.getTemplate(id).orElse(null), query);

        int totalPages = Math.max(1, (int) Math.ceil((double) filtered.size() / GARAGE_PAGE_SIZE));
        int safePage = Math.max(0, Math.min(page, totalPages - 1));
        int fromIdx = safePage * GARAGE_PAGE_SIZE;
        int toIdx = Math.min(filtered.size(), fromIdx + GARAGE_PAGE_SIZE);
        List<OwnedVehicle> pageVehicles = filtered.subList(fromIdx, toIdx);
        List<UUID> pageUuids = pageVehicles.stream().map(OwnedVehicle::getVehicleUuid).toList();

        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.GARAGE_LIST, null, garage.getName(), filter + ":" + sort + ":" + query,
                safePage, new ArrayList<>(pageUuids), List.of(), actions
        );
        String cleanGarageName = VehicleTemplate.cleanDisplayName(garage.getDisplayName(), garage.getName());
        String searchBadge = query.isEmpty() ? "" : " <yellow>[" + query + "]";
        Inventory inv = Bukkit.createInventory(holder, 54, noItalic(
                "<dark_gray>🚘 <gname>" + searchBadge + " <gray>(" + (safePage + 1) + "/" + totalPages + ")",
                Placeholder.unparsed("gname", cleanGarageName)
        ));

        long nowMs = System.currentTimeMillis();
        FileConfiguration cfg = configSupplier.get();

        if (pageVehicles.isEmpty()) {
            boolean hasFilterOrSearch = !"ALL".equals(filter) || !query.isEmpty();
            if (hasFilterOrSearch) {
                bind(inv, actions, 13,
                        makeButton(Material.SPYGLASS, "<yellow>No Matching Vehicles", List.of(
                                query.isEmpty() ? "<gray>No vehicles match filter: <white>" + filter
                                        : "<gray>No matches for: <white>" + query,
                                "<aqua>Click <gray>to reset filter & search")),
                        () -> {
                            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.0f);
                            openGarageMenu(player, garage, 0, "ALL", sort, "");
                        });
            } else {
                inv.setItem(13, makeButton(Material.MINECART, "<gray>Garage is Empty", List.of(
                        "<gray>You don't have any vehicles stored here yet.",
                        "<gray>Craft one via <yellow>Minetorio</yellow>, buy from a",
                        "<gray>player showroom (<yellow>/v forsale</yellow>), or preview",
                        "<gray>models in <aqua>/v shop</aqua>!")));
            }
        } else {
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
                lore.add(noItalic(String.format("<gray>Fuel: <gold>%.1fL <dark_gray>| <gray>HP: <red>%.0f <dark_gray>| <gray>Odo: <aqua>%s",
                        ov.getCurrentFuel(), ov.getCurrentHealth(),
                        PlayerPrefsManager.formatDistance(ov.getOdometerKm(), PlayerPrefsManager.SpeedUnit.MPH))));
                lore.add(noItalic(String.format("<gray>Eng <white>%.0f%% <dark_gray>| <gray>Body <white>%.0f%% <dark_gray>| <gray>Tire <white>%.0f%% <dark_gray>| <gray>Bat <white>%.0f%%",
                        ov.getEngineHealth(), ov.getBodyHealth(), ov.getTireHealth(), ov.getBatteryHealth())));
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
                bind(inv, actions, slot++, icon,
                        (p, clickType) -> handleGarageVehicleClick(p, garage, vUuid, safePage, filter, sort, query, clickType));
            }
        }

        // Row 4 (36..44): Fixed quick-access menu bar
        fillRange(inv, 36, 53);
        int openTickets = ticketManager != null ? ticketManager.outstandingCount(player.getUniqueId()) : 0;
        bind(inv, actions, 38,
                makeButton(Material.PAPER,
                        openTickets > 0 ? "<red>💳 Tickets (" + openTickets + ")" : "<green>💳 Tickets & Fines",
                        List.of(openTickets > 0 ? "<gray>Unpaid tickets: <red>" + openTickets : "<gray>No unpaid tickets!", "<yellow>Click <gray>to open Tickets GUI")),
                () -> openTicketsMenu(player));
        int activeTransfers = transferManager != null ? transferManager.getActiveForPlayer(player.getUniqueId()).size() : 0;
        bind(inv, actions, 39,
                makeButton(Material.TRIPWIRE_HOOK, "<aqua>🔑 Transfers & Rentals (" + activeTransfers + ")",
                        List.of("<gray>Pending offers, lended & borrowed cars", "<yellow>Click <gray>to open Transfers GUI")),
                () -> openTransfersMenu(player));
        if (player.hasPermission(CityPermissions.DEALERSHIP)) {
            bind(inv, actions, 40,
                    makeButton(Material.EMERALD, "<green>🛒 Vehicle Dealership", List.of("<gray>Browse & test-drive 3D vehicles")),
                    () -> openDealershipShop(player));
        }
        if (CityPermissions.isAdmin(player)) {
            bind(inv, actions, 41,
                    makeButton(Material.BLAZE_POWDER, "<gold>⛽ Admin Fuel & Tool Shop", List.of("<gray>Admin-only Gasoline Jerrycans, Paints & Kits")),
                    () -> openFuelAndUtilityShop(player));
        }
        bind(inv, actions, 42,
                makeButton(Material.KNOWLEDGE_BOOK, "<aqua>📘 CityVehicles Handbook", List.of("<gray>Controls, repairs, wraps, transfers & garages")),
                () -> openGuideMenu(player));
        bind(inv, actions, 43,
                makeButton(Material.CLOCK, "<light_purple>⚙ Driver Preferences",
                        List.of("<gray>HUD mode, Hints, Fuel Alerts & Audio mutes", "<yellow>Click <gray>to customize")),
                () -> openPrefsMenu(player));

        // Row 5 (45..53): Pagination, Filter, Switch Garage, Search, Store All, 3D Studio, Sort, Close, Next
        if (safePage > 0) {
            bind(inv, actions, 45,
                    makeButton(Material.ARROW, "<yellow>⬅ Previous Page", List.of("<gray>Go to page " + safePage)),
                    () -> {
                        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.1f);
                        openGarageMenu(player, garage, safePage - 1, filter, sort, query);
                    });
        }
        bind(inv, actions, 46,
                makeButton(Material.HOPPER, "<aqua>🔍 Filter: <white>" + filter, List.of(
                        "<gray>Modes: ALL · ACTIVE · IMPOUNDED · SHARED",
                        "<yellow>Click <gray>to cycle filter")),
                () -> {
                    player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.2f);
                    openGarageMenu(player, garage, 0, nextGarageFilter(filter), sort, query);
                });
        List<Garage> accessible = vehicleManager.getAccessibleGarages(player.getUniqueId());
        if (accessible.size() > 1) {
            bind(inv, actions, 47,
                    makeButton(Material.ENDER_CHEST, "<aqua>🏘 Switch Garage (" + accessible.size() + ")",
                            List.of("<gray>Current: <white>" + cleanGarageName, "<yellow>Click <gray>to cycle accessible garages")),
                    () -> {
                        List<Garage> acc = vehicleManager.getAccessibleGarages(player.getUniqueId());
                        if (acc.size() > 1) {
                            int curIdx = 0;
                            for (int i = 0; i < acc.size(); i++) {
                                if (acc.get(i).getName().equalsIgnoreCase(garage.getName())) {
                                    curIdx = i;
                                    break;
                                }
                            }
                            Garage next = acc.get((curIdx + 1) % acc.size());
                            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.15f);
                            openGarageMenu(player, next, 0, "ALL", sort, "");
                        }
                    });
        }
        List<String> gSearchLore = query.isEmpty()
                ? List.of("<gray>Click to search by name, plate, or model")
                : List.of("<gray>Current: <white>" + query + " <dark_gray>(" + filtered.size() + " matches)",
                "<yellow>Left-Click <gray>for a new search",
                "<red>Right-Click <gray>to clear search");
        bind(inv, actions, 48,
                makeButton(Material.SPYGLASS, query.isEmpty() ? "<aqua>🔍 Search Garage" : "<yellow>🔍 Search: <white>" + query, gSearchLore),
                (p, clickType) -> {
                    if (clickType.isRightClick() && !query.isEmpty()) {
                        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 0.9f);
                        openGarageMenu(p, garage, 0, filter, sort, "");
                    } else {
                        promptGarageSearch(p, garage.getName(), filter, sort, query);
                    }
                });
        if (activeCountInGarage > 0) {
            bind(inv, actions, 49,
                    makeButton(Material.CHEST_MINECART, "<yellow>⬇ Store All Active (" + activeCountInGarage + ")",
                            List.of("<gray>Returns all accessible active vehicles", "<gray>in this garage back into storage.")),
                    () -> {
                        int stored = 0;
                        int clampedSkipped = 0;
                        for (UUID vUuid : new ArrayList<>(garage.getVehicleUuids())) {
                            OwnedVehicle ov = vehicleManager.getOwnedVehicle(vUuid).orElse(null);
                            if (ov == null || vehicleManager.getActiveVehicle(vUuid).isEmpty()) continue;
                            if (ov.isWheelClamped() && !CityPermissions.isAdmin(player)) {
                                clampedSkipped++;
                                continue;
                            }
                            if (CityPermissions.hasVehicleAccess(player, ov, garage, GaragePermission.REMOVE)
                                    || CityPermissions.hasVehicleAccess(player, ov, garage, GaragePermission.SPAWN)) {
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
                        openGarageMenu(player, garage, safePage, filter, sort, query);
                    });
        }
        if (garageBayManager != null && CityPermissions.canUseBay(player)) {
            bind(inv, actions, 50,
                    makeButton(Material.END_CRYSTAL, "<aqua>🎥 Virtual 3D Studio",
                            List.of("<gray>Preview paint, FX, rims, underglow & plates", "<yellow>Click <gray>to enter spinning 3D showroom!")),
                    () -> {
                        player.closeInventory();
                        garageBayManager.enterBay(player, null);
                    });
        }
        bind(inv, actions, 51,
                makeButton(Material.COMPARATOR, "<gold>⇅ Sort: <white>" + sort, List.of(
                        "<gray>Modes: NAME · SPEED · PLATE · HEALTH",
                        "<yellow>Click <gray>to cycle sort order")),
                () -> {
                    player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.2f);
                    openGarageMenu(player, garage, 0, filter, nextGarageSort(sort), query);
                });
        bind(inv, actions, 52,
                makeButton(Material.BARRIER, "<red>✖ Close", List.of("<gray>Close menu")),
                player::closeInventory);
        if (safePage + 1 < totalPages) {
            bind(inv, actions, 53,
                    makeButton(Material.ARROW, "<yellow>➡ Next Page", List.of("<gray>Go to page " + (safePage + 2))),
                    () -> {
                        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.1f);
                        openGarageMenu(player, garage, safePage + 1, filter, sort, query);
                    });
        }

        player.openInventory(inv);
    }

    private void handleGarageVehicleClick(
            Player player, Garage g, UUID vUuid, int page, String filter, String sort, String query, ClickType clickType
    ) {
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(vUuid).orElse(null);
        if (ov == null) return;
        VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);

        if (clickType == ClickType.SHIFT_RIGHT) {
            toggleFavoriteVehicle(player, ov);
            openGarageMenu(player, g, page, filter, sort, query);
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
                    String garageName = g.getName();
                    String plateLabel = ov.getLicensePlate() != null ? ov.getLicensePlate() : ov.getTemplateId();
                    String vehLabel = safeVehicleName(ov) + " (" + plateLabel + ")";
                    String balanceFmt = economy.isAvailable() ? economy.format(economy.getBalance(player)) : "";
                    boolean canAfford = !economy.isAvailable() || economy.getBalance(player) >= fee;
                    List<String> previewLore = buildPaymentConfirmPreviewLines(
                            vehLabel,
                            "Impound Release Fee",
                            "Impounded",
                            "Released to Garage",
                            economy.format(fee),
                            balanceFmt,
                            canAfford,
                            false,
                            null
                    );
                    openPaymentConfirmMenu(
                            player,
                            vUuid,
                            "Impound Release",
                            Material.IRON_BARS,
                            "<gold>Impound Release: <white>" + plateLabel,
                            previewLore,
                            fee,
                            false,
                            () -> {
                                OwnedVehicle curOv = vehicleManager.getOwnedVehicle(vUuid).orElse(null);
                                Garage curGarage = vehicleManager.getGarage(garageName).orElse(g);
                                if (curOv == null || !curOv.isImpounded()) {
                                    player.sendMessage(MM.deserialize("<yellow>This vehicle is no longer impounded."));
                                    openGarageMenu(player, curGarage, page, filter, sort, query);
                                    return;
                                }
                                long confirmNowMs = System.currentTimeMillis();
                                FileConfiguration c = configSupplier.get();
                                if (confirmNowMs < curOv.getImpoundHoldUntilMs() && !CityPermissions.isAdmin(player)) {
                                    player.sendMessage(MM.deserialize("<red>This vehicle is still on a police impound hold."));
                                    openGarageMenu(player, curGarage, page, filter, sort, query);
                                    return;
                                }
                                if (ticketManager != null && ticketManager.outstandingCount(curOv.getOwnerUuid()) > 0 && !CityPermissions.isAdmin(player)) {
                                    player.sendMessage(MM.deserialize("<red>Pay your unpaid ticket(s) with <white>/cv tickets</white> before releasing from impound."));
                                    openGarageMenu(player, curGarage, page, filter, sort, query);
                                    return;
                                }
                                boolean reqLot = c.getBoolean("impound.require-lot-pickup", true);
                                if (reqLot && enforcementManager != null
                                        && enforcementManager.hasAnyImpoundRegionConfigured(worldGuardBridge, c)
                                        && !enforcementManager.isInAnyImpoundRegion(player.getLocation(), worldGuardBridge, c)
                                        && !CityPermissions.isAdmin(player)) {
                                    player.sendMessage(MM.deserialize("<yellow>Visit an Impound Lot region to pick up and pay for this vehicle."));
                                    openGarageMenu(player, curGarage, page, filter, sort, query);
                                    return;
                                }
                                double curFee = VehicleManager.computeImpoundReleaseFee(
                                        curOv, c.getDouble("impound.release-fee", 500.0),
                                        c.getDouble("impound.daily-storage-fee", 100.0), confirmNowMs);
                                if (!player.getUniqueId().equals(curOv.getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
                                    player.sendMessage(MM.deserialize("<red>Only the owner or an admin can pay this impound release fee."));
                                    openGarageMenu(player, curGarage, page, filter, sort, query);
                                    return;
                                }
                                com.cityvehicles.economy.Payments.TransferResult res =
                                        com.cityvehicles.economy.Payments.transferToTreasury(
                                                economy, taxesBridge, player, curFee,
                                                "Impound release: " + curOv.getLicensePlate(),
                                                auditLog, "IMPOUND_BUYOUT", curOv,
                                                Bukkit.getLogger());
                                if (res.success()) {
                                    vehicleManager.releaseFromImpound(curOv);
                                    player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.9f, 1.25f);
                                    player.sendMessage(MM.deserialize("<green>Paid <gold>" + economy.format(curFee)
                                            + "</gold> impound release fee for <white>" + curOv.getLicensePlate() + "</white>!"));
                                } else if ("deposit_failed".equals(res.failureReason())) {
                                    player.sendMessage(MM.deserialize("<red>Impound buyout failed: treasury deposit rejected"
                                            + (res.refunded() ? " and your payment was refunded." : " - contact an admin.")));
                                } else {
                                    player.sendMessage(MM.deserialize("<red>Insufficient funds! Impound release costs <gold>" + economy.format(curFee) + "</gold>."));
                                }
                                openGarageMenu(player, curGarage, page, filter, sort, query);
                            },
                            () -> openGarageMenu(player, vehicleManager.getGarage(garageName).orElse(g), page, filter, sort, query)
                    );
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

    /** Pure testable filter & sort for Garage menu entries (no search query). */
    public static List<OwnedVehicle> filterAndSortGarageVehicles(
            List<OwnedVehicle> vehicles,
            String filterMode,
            String sortMode,
            Set<UUID> activeVehicleUuids,
            Function<String, VehicleTemplate> templateLookup
    ) {
        return filterAndSortGarageVehicles(vehicles, filterMode, sortMode, activeVehicleUuids, templateLookup, "");
    }

    /** Pure testable filter, search & sort for Garage menu entries. */
    public static List<OwnedVehicle> filterAndSortGarageVehicles(
            List<OwnedVehicle> vehicles,
            String filterMode,
            String sortMode,
            Set<UUID> activeVehicleUuids,
            Function<String, VehicleTemplate> templateLookup,
            String searchQuery
    ) {
        if (vehicles == null || vehicles.isEmpty()) return List.of();
        String filter = normalizeGarageFilter(filterMode);
        String sort = normalizeGarageSort(sortMode);
        String q = searchQuery != null ? searchQuery.trim().toLowerCase(Locale.ROOT) : "";
        Set<UUID> activeSet = activeVehicleUuids != null ? activeVehicleUuids : Set.of();

        Comparator<OwnedVehicle> comp = switch (sort) {
            case "SPEED" -> Comparator.<OwnedVehicle>comparingDouble(ov -> {
                VehicleTemplate tpl = templateLookup != null ? templateLookup.apply(ov.getTemplateId()) : null;
                return tpl != null ? ov.getEffectiveMaxSpeedKmh(tpl) : 0.0;
            }).reversed().thenComparing(GuiManager::safeVehicleName, String.CASE_INSENSITIVE_ORDER);
            case "PLATE" -> Comparator.comparing(
                    ov -> ov.getLicensePlate() != null ? ov.getLicensePlate() : "",
                    String.CASE_INSENSITIVE_ORDER);
            case "HEALTH" -> Comparator.comparingDouble(OwnedVehicle::getCurrentHealth).reversed()
                    .thenComparing(GuiManager::safeVehicleName, String.CASE_INSENSITIVE_ORDER);
            default -> Comparator.comparing(GuiManager::safeVehicleName, String.CASE_INSENSITIVE_ORDER);
        };

        Comparator<OwnedVehicle> favComp = Comparator.comparing(OwnedVehicle::isFavorite).reversed().thenComparing(comp);
        return vehicles.stream()
                .filter(ov -> switch (filter) {
                    case "ACTIVE" -> activeSet.contains(ov.getVehicleUuid());
                    case "IMPOUNDED" -> ov.isImpounded();
                    case "SHARED" -> !ov.getSharedDrivers().isEmpty();
                    default -> true;
                })
                .filter(ov -> {
                    if (q.isEmpty()) return true;
                    if (ov.getCustomName() != null && ov.getCustomName().toLowerCase(Locale.ROOT).contains(q)) return true;
                    if (ov.getLicensePlate() != null && ov.getLicensePlate().toLowerCase(Locale.ROOT).contains(q)) return true;
                    if (ov.getTemplateId() != null && ov.getTemplateId().toLowerCase(Locale.ROOT).contains(q)) return true;
                    VehicleTemplate tpl = templateLookup != null ? templateLookup.apply(ov.getTemplateId()) : null;
                    return tpl != null && tpl.displayName() != null && tpl.displayName().toLowerCase(Locale.ROOT).contains(q);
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
        UUID vehicleUuid = active.getVehicleUuid();
        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.VEHICLE_DASHBOARD, vehicleUuid, ov.getGarageName(), null, 0, List.of(), List.of(), actions
        );
        Inventory inv = Bukkit.createInventory(holder, 36, noItalic(
                "<dark_gray>⚙ Dashboard: <gold><vname>",
                Placeholder.unparsed("vname", ov.getCustomName() != null ? ov.getCustomName() : tpl.displayName())
        ));

        for (SeatSpec seat : tpl.seats()) {
            if (seat.index() >= 8) break;
            int seatIdx = seat.index();
            boolean occupied = active.getSeatedPlayers().containsKey(seatIdx);
            Material seatMat = occupied ? Material.RED_STAINED_GLASS_PANE : (seat.driver() ? Material.GOLD_BLOCK : Material.OAK_STAIRS);
            String label = seat.driver() ? "<gold>💺 Driver Seat"
                    : (seat.isTurretGunner() ? "<red>🎯 Turret Gunner Seat #" + seatIdx : "<yellow>💺 Passenger Seat #" + seatIdx);
            bind(inv, actions, seatIdx, makeButton(seatMat, label, List.of(
                    occupied ? "<red>Occupied" : "<green>Click to enter this seat")),
                    () -> {
                        ActiveVehicle cur = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                        if (cur == null) { player.closeInventory(); return; }
                        player.closeInventory();
                        if (!vehicleManager.seatPassenger(cur, player, seatIdx, false)) {
                            player.sendMessage(MM.deserialize("<red>Unable to enter that seat (occupied or missing ride permission)."));
                        }
                    });
        }

        // Slot 8: Diagnostics & status card (MPH / miles)
        var dPrefs = prefsManager != null ? prefsManager.get(player.getUniqueId()) : PlayerPrefsManager.PlayerPrefs.DEFAULT;
        List<String> diagLore = new ArrayList<>();
        diagLore.add("<gray>Plate: <yellow>" + (ov.getLicensePlate() != null ? ov.getLicensePlate() : "N/A"));
        diagLore.add("<gray>Odometer: <aqua>" + PlayerPrefsManager.formatDistance(ov.getOdometerKm(), PlayerPrefsManager.SpeedUnit.MPH));
        diagLore.add(com.cityvehicles.repair.RepairManager.formatDiagnostics(ov));
        diagLore.add(String.format("<gray>HP: <white>%.0f/%.0f <dark_gray>| <gray>Fuel: <gold>%.1f/%.1fL (%s)",
                ov.getCurrentHealth(), tpl.stats().maxHealth(),
                ov.getCurrentFuel(), ov.getEffectiveFuelTankLiters(tpl), tpl.stats().fuelTypeId()));
        diagLore.add(active.isCruiseActive()
                ? "<aqua>⏱ Cruise: <white>" + PlayerPrefsManager.formatSpeed(active.getCruiseSpeedKmh(), PlayerPrefsManager.SpeedUnit.MPH)
                : "<gray>⏱ Cruise: OFF");
        inv.setItem(8, makeButton(Material.SPYGLASS, "<aqua>📊 Vehicle Diagnostics", diagLore));

        fillRange(inv, 9, 17);
        bind(inv, actions, 9,
                makeButton(Material.ARROW, "<yellow>⬅ Back to Garage", List.of("<gray>Return to Garage")),
                () -> {
                    Garage g = vehicleManager.getGarage(ov.getGarageName())
                            .orElseGet(() -> vehicleManager.getOrCreatePersonalGarage(player.getUniqueId()));
                    openGarageMenu(player, g);
                });
        bind(inv, actions, 11,
                makeButton(ov.isFavorite() ? Material.GOLD_INGOT : Material.IRON_INGOT,
                        ov.isFavorite() ? "<gold>★ Favorite: PINNED" : "<gray>☆ Favorite: OFF",
                        List.of("<gray>Pinned cars stay at the top of your Garage", "<yellow>Click <gray>to toggle (max " + VehicleManager.MAX_FAVORITES_PER_OWNER + ")")),
                () -> {
                    ActiveVehicle cur = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                    if (cur == null) { player.closeInventory(); return; }
                    toggleFavoriteVehicle(player, cur.getOwnedVehicle());
                    openVehicleDashboard(player, cur);
                });
        bind(inv, actions, 13,
                makeButton(Material.COMPARATOR, "<light_purple>⚙ Driver Preferences",
                        List.of("<gray>HUD: <white>" + dPrefs.hudMode().name()
                                        + " <dark_gray>| <gray>Hints: <white>" + (dPrefs.showControlHints() ? "ON" : "OFF"),
                                "<yellow>Click <gray>to open Preferences GUI")),
                () -> openPrefsMenu(player, vehicleUuid));
        bind(inv, actions, 15,
                makeButton(Material.ENDER_CHEST, "<aqua>🏘 Move to Garage",
                        List.of("<gray>Current: <white>" + (ov.getGarageName() != null ? ov.getGarageName() : "personal"),
                                "<yellow>Click <gray>to move between Personal/Shared/Corp garages")),
                () -> {
                    ActiveVehicle cur = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                    if (cur != null) openMoveToGarageMenu(player, cur.getOwnedVehicle());
                    else player.closeInventory();
                });
        bind(inv, actions, 17,
                makeButton(Material.BARRIER, "<red>✖ Close", List.of("<gray>Close dashboard")),
                player::closeInventory);

        if (tpl.hasTrunk() && active.getTrunkInventory() != null) {
            int used = 0;
            int cap = active.getTrunkInventory().getSize();
            for (ItemStack it : active.getTrunkInventory().getContents()) {
                if (it != null && !it.getType().isAir()) used++;
            }
            bind(inv, actions, 18,
                    makeButton(Material.CHEST, "<gold>📦 Open Trunk Storage",
                            List.of("<gray>Cargo: <white>" + used + "/" + cap + " slots used", "<yellow>Click <gray>within 6 blocks to open")),
                    () -> {
                        ActiveVehicle cur = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                        if (cur == null || !cur.getTemplate().hasTrunk() || cur.getTrunkInventory() == null) return;
                        OwnedVehicle curOv = cur.getOwnedVehicle();
                        Garage g = vehicleManager.getGarage(curOv.getGarageName()).orElse(null);
                        if (cur.getLocation().getWorld() != player.getWorld()
                                || cur.getLocation().distanceSquared(player.getLocation()) > 6.5 * 6.5) {
                            player.sendMessage(MM.deserialize("<yellow>Move within 6 blocks of the vehicle to open its trunk."));
                            return;
                        }
                        if (!CityPermissions.hasVehicleAccess(player, curOv, g, GaragePermission.OPEN_TRUNK) && curOv.isLocked()) {
                            MessageService.sendOrFallback(messageService, player, "trunk-locked", Map.of(),
                                    "<red>🔒 Vehicle trunk is locked.");
                            return;
                        }
                        cur.setTrunkOpen(true);
                        player.openInventory(cur.getTrunkInventory());
                    });
        }
        bind(inv, actions, 19,
                makeButton(ov.isLocked() ? Material.IRON_DOOR : Material.OAK_DOOR,
                        ov.isLocked() ? "<red>🔒 Fully Locked (No Entry/Trunk)" : "<green>🔓 Unlocked (Passengers Allowed)",
                        List.of("<gray>Owner & shared drivers can always drive", "<yellow>Click <gray>to toggle door locks")),
                () -> {
                    ActiveVehicle cur = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                    if (cur == null) { player.closeInventory(); return; }
                    OwnedVehicle curOv = cur.getOwnedVehicle();
                    Garage g = vehicleManager.getGarage(curOv.getGarageName()).orElse(null);
                    if (!CityPermissions.hasVehicleAccess(player, curOv, g, GaragePermission.LOCK)) {
                        player.sendMessage(MM.deserialize("<red>You do not have permission to lock/unlock this vehicle."));
                        return;
                    }
                    curOv.setLocked(!curOv.isLocked());
                    vehicleManager.saveOwnedVehicle(curOv);
                    player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 1.0f, curOv.isLocked() ? 0.8f : 1.4f);
                    openVehicleDashboard(player, cur);
                });
        bind(inv, actions, 20,
                makeButton(ov.isLightsEnabled() ? Material.SEA_LANTERN : Material.GLASS,
                        ov.isLightsEnabled() ? "<aqua>💡 Headlights: ON" : "<gray>💡 Headlights: OFF",
                        List.of("<yellow>Click <gray>to toggle headlights")),
                () -> {
                    ActiveVehicle cur = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                    if (cur == null) { player.closeInventory(); return; }
                    cur.getOwnedVehicle().setLightsEnabled(!cur.getOwnedVehicle().isLightsEnabled());
                    vehicleManager.saveOwnedVehicle(cur.getOwnedVehicle());
                    vehicleManager.getRenderer().updateTransforms(cur, 0.05);
                    openVehicleDashboard(player, cur);
                });
        if (configSupplier.get().getBoolean("radio.enabled", true) && tpl.hasRadio()) {
            bind(inv, actions, 21,
                    makeButton(Material.JUKEBOX,
                            "<light_purple>Car Radio: <white>" + (radioManager != null
                                    ? radioManager.getStationDisplayName(ov.getActiveRadioStation())
                                    : (ov.getActiveRadioStation() != null ? ov.getActiveRadioStation() : "OFF")),
                            List.of("<yellow>Click <gray>to open Radio Station Picker")),
                    () -> {
                        ActiveVehicle cur = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                        if (cur != null) openRadioPickerMenu(player, cur);
                        else player.closeInventory();
                    });
        }
        bind(inv, actions, 22,
                makeButton(Material.ANVIL, "<green>🔧 Upgrades, Rims & Paint",
                        List.of("<gray>Upgrade engine, swap wheel rims & repaint")),
                () -> {
                    ActiveVehicle cur = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                    if (cur == null) { player.closeInventory(); return; }
                    Garage g = vehicleManager.getGarage(cur.getOwnedVehicle().getGarageName()).orElse(null);
                    if (!CityPermissions.hasVehicleAccess(player, cur.getOwnedVehicle(), g, GaragePermission.UPGRADE)) {
                        player.sendMessage(MM.deserialize("<red>You do not have permission to tune this vehicle."));
                        return;
                    }
                    openUpgradeTuningMenu(player, cur.getOwnedVehicle());
                });
        if (tpl.isEmergencyVehicle()) {
            com.cityvehicles.model.SirenMode mode = active.getSirenMode();
            bind(inv, actions, 23,
                    makeButton(Material.REDSTONE_TORCH,
                            mode == com.cityvehicles.model.SirenMode.OFF
                                    ? "<gray>🚨 Emergency Sirens: OFF"
                                    : "<red>🚨 Sirens: <gold>" + mode.displayName(),
                            List.of("<yellow>Click <gray>to cycle Off → Lights → Wail → Yelp → Hi-Lo")),
                    () -> {
                        ActiveVehicle cur = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                        if (cur == null || !cur.getTemplate().isEmergencyVehicle()) return;
                        cur.setSirenMode(cur.getSirenMode().next());
                        vehicleManager.saveOwnedVehicle(cur.getOwnedVehicle());
                        vehicleManager.getRenderer().updateTransforms(cur, 0.05);
                        openVehicleDashboard(player, cur);
                    });
        }
        double keyCost = configSupplier.get().getDouble("keys.replacement-cost", 150.0);
        bind(inv, actions, 24,
                makeButton(Material.TRIPWIRE_HOOK, "<aqua>🔑 Cut Smart Vehicle Key",
                        List.of("<gray>All-in-one: spawn, lock, share, recall & ping",
                                "<gray>Re-keys car & invalidates lost keys!",
                                "<gray>Cost: <gold>" + (CityPermissions.isAdmin(player) || keyCost <= 0 ? "Free" : economy.format(keyCost)))),
                () -> {
                    ActiveVehicle cur = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                    if (cur == null) { player.closeInventory(); return; }
                    OwnedVehicle curOv = cur.getOwnedVehicle();
                    if (!player.getUniqueId().equals(curOv.getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
                        player.sendMessage(MM.deserialize("<red>Only the vehicle owner can cut a replacement key."));
                        return;
                    }
                    if (CityPermissions.isTitleLocked(curOv) && !CityPermissions.isAdmin(player)) {
                        player.sendMessage(MM.deserialize("<red>" + MessageService.escape(CityPermissions.describeTitleLock(curOv))));
                        return;
                    }
                    double fee = configSupplier.get().getDouble("keys.replacement-cost", 150.0);
                    Runnable executeRekey = () -> {
                        ActiveVehicle latest = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                        if (latest == null) { player.closeInventory(); return; }
                        OwnedVehicle latestOv = latest.getOwnedVehicle();
                        if (!player.getUniqueId().equals(latestOv.getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
                            player.sendMessage(MM.deserialize("<red>Only the vehicle owner can cut a replacement key."));
                            return;
                        }
                        if (CityPermissions.isTitleLocked(latestOv) && !CityPermissions.isAdmin(player)) {
                            player.sendMessage(MM.deserialize("<red>" + MessageService.escape(CityPermissions.describeTitleLock(latestOv))));
                            return;
                        }
                        double latestFee = configSupplier.get().getDouble("keys.replacement-cost", 150.0);
                        if (!CityPermissions.isAdmin(player) && latestFee > 0.0 && !chargeOrWarn(player, latestFee)) {
                            return;
                        }
                        latestOv.rekey();
                        vehicleManager.saveOwnedVehicle(latestOv);
                        if (auditLog != null) {
                            auditLog.log(player, "KEY_REPLACED", latestOv, String.format("gen=%d fee=%.2f", latestOv.getKeyGeneration(), latestFee));
                        }
                        VehicleItemManager.giveItemOrDrop(player, itemManager.createUnifiedKey(latest.getTemplate(), latestOv));
                        player.playSound(player.getLocation(), Sound.BLOCK_ANVIL_USE, 0.7f, 1.4f);
                        MessageService.sendOrFallback(messageService, player, "key-replaced",
                                Map.of("plate", latestOv.getLicensePlate() != null ? latestOv.getLicensePlate() : latestOv.getTemplateId(),
                                        "cost", CityPermissions.isAdmin(player) || latestFee <= 0 ? "Free" : economy.format(latestFee)),
                                "<green>Replaced key for <white>%plate%</white> (%cost%)! Your lost key is now permanently invalidated.");
                        openVehicleDashboard(player, latest);
                    };
                    if (!CityPermissions.isAdmin(player) && fee > 0.0) {
                        String plate = curOv.getLicensePlate() != null ? curOv.getLicensePlate() : curOv.getTemplateId();
                        String balanceFmt = economy.isAvailable() ? economy.format(economy.getBalance(player)) : "";
                        boolean canAfford = !economy.isAvailable() || economy.getBalance(player) >= fee;
                        List<String> previewLore = buildPaymentConfirmPreviewLines(
                                safeVehicleName(curOv) + " (" + plate + ")",
                                "Cut Replacement Smart Key",
                                "Key Gen " + curOv.getKeyGeneration(),
                                "Key Gen " + (curOv.getKeyGeneration() + 1),
                                economy.format(fee),
                                balanceFmt,
                                canAfford,
                                false,
                                "Warning: Re-keying permanently invalidates all lost keys."
                        );
                        openPaymentConfirmMenu(
                                player,
                                vehicleUuid,
                                "Replacement Key",
                                Material.TRIPWIRE_HOOK,
                                "<aqua>Cut Replacement Smart Key",
                                previewLore,
                                fee,
                                true,
                                executeRekey,
                                () -> {
                                    ActiveVehicle back = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                                    if (back != null) openVehicleDashboard(player, back);
                                    else player.closeInventory();
                                }
                        );
                        return;
                    }
                    executeRekey.run();
                });
        bind(inv, actions, 25,
                makeButton(ov.isPersistentSpawn() ? Material.LODESTONE : Material.COMPASS,
                        ov.isPersistentSpawn() ? "<green>📍 Persistent Parking: ON" : "<gray>📍 Persistent Parking: OFF",
                        List.of("<gray>When ON, this car stays parked in the world across restarts")),
                () -> {
                    ActiveVehicle cur = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                    if (cur == null) { player.closeInventory(); return; }
                    OwnedVehicle curOv = cur.getOwnedVehicle();
                    Garage g = vehicleManager.getGarage(curOv.getGarageName()).orElse(null);
                    if (!CityPermissions.hasVehicleAccess(player, curOv, g, GaragePermission.SPAWN)) {
                        player.sendMessage(MM.deserialize("<red>Only the owner can toggle Persistent Parking."));
                        return;
                    }
                    curOv.setPersistentSpawn(!curOv.isPersistentSpawn());
                    if (curOv.isPersistentSpawn()) {
                        curOv.rememberParkedAt(cur.getLocation());
                    }
                    vehicleManager.saveOwnedVehicle(curOv);
                    openVehicleDashboard(player, cur);
                });
        bind(inv, actions, 26,
                makeButton(Material.BARRIER, "<red>⬇ Store Vehicle in Garage",
                        List.of("<gray>Despawn vehicle safely back into your garage")),
                () -> {
                    ActiveVehicle cur = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                    if (cur == null) { player.closeInventory(); return; }
                    OwnedVehicle curOv = cur.getOwnedVehicle();
                    Garage g = vehicleManager.getGarage(curOv.getGarageName()).orElse(null);
                    if (!CityPermissions.hasVehicleAccess(player, curOv, g, GaragePermission.REMOVE)
                            && !CityPermissions.hasVehicleAccess(player, curOv, g, GaragePermission.SPAWN)) {
                        player.sendMessage(MM.deserialize("<red>You do not have permission to store this vehicle."));
                        return;
                    }
                    if (curOv.isWheelClamped() && !CityPermissions.isAdmin(player)) {
                        player.sendMessage(MM.deserialize("<red>🔒 This vehicle is wheel-clamped and cannot be stored. Contact police or an authorized tow truck."));
                        return;
                    }
                    player.closeInventory();
                    vehicleManager.despawnVehicle(cur.getVehicleUuid());
                    player.sendMessage(MM.deserialize("<yellow>Stored vehicle in garage."));
                });
        if (tpl.hasEngine()) {
            bind(inv, actions, 27,
                    makeButton(Material.IRON_TRAPDOOR,
                            active.isHoodOpen() ? "<yellow>🔧 Engine Hood: OPEN" : "<gray>🔧 Engine Hood: CLOSED",
                            List.of("<gray>Required open to perform engine repairs", "<yellow>Click <gray>to toggle hood")),
                    () -> {
                        ActiveVehicle cur = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                        if (cur == null || !cur.getTemplate().hasEngine()) return;
                        OwnedVehicle curOv = cur.getOwnedVehicle();
                        Garage g = vehicleManager.getGarage(curOv.getGarageName()).orElse(null);
                        if (curOv.isLocked() && !CityPermissions.hasVehicleAccess(player, curOv, g, GaragePermission.REPAIR)) {
                            player.sendMessage(MM.deserialize("<red>🔒 Unlock the vehicle before opening the hood."));
                            return;
                        }
                        boolean nextHood = !cur.isHoodOpen();
                        cur.setHoodOpen(nextHood);
                        player.playSound(cur.getLocation(), Sound.BLOCK_IRON_TRAPDOOR_OPEN, 0.8f, nextHood ? 0.9f : 1.2f);
                        openVehicleDashboard(player, cur);
                    });
        }
        bind(inv, actions, 28,
                makeButton(Material.PLAYER_HEAD, "<light_purple>🔑 Access & Keys (<white>" + ov.getSharedDrivers().size() + "<light_purple>)",
                        List.of("<gray>Shared drivers, spouse access & re-key", "<yellow>Click <gray>to manage access")),
                () -> {
                    ActiveVehicle cur = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                    if (cur == null) { player.closeInventory(); return; }
                    if (!player.getUniqueId().equals(cur.getOwnedVehicle().getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
                        player.sendMessage(MM.deserialize("<red>Only the vehicle owner can manage shared drivers."));
                        return;
                    }
                    openSharedDriversMenu(player, cur.getOwnedVehicle());
                });
        if (CityPermissions.isTowAuthorized(player, CityPermissions.TOW_FLATBED) || player.hasPermission(CityPermissions.TOW)) {
            boolean isTowing = active.getTowedVehicleUuid() != null;
            boolean isFlatbed = tpl.isFlatbedCarrier();
            String label = isTowing
                    ? (isFlatbed ? "<yellow>🪝 Unload from Flatbed" : "<yellow>⛓ Unhitch Towed Vehicle")
                    : (isFlatbed ? "<green>🪝 Load Vehicle onto Flatbed" : "<green>🔗 Hitch Nearest Vehicle");
            bind(inv, actions, 29,
                    makeButton(Material.LEAD, label,
                            List.of("<gray>Range: " + (isFlatbed ? "12" : "8") + " blocks", "<yellow>Click <gray>to " + (isTowing ? "unload" : "load"))),
                    () -> {
                        ActiveVehicle cur = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                        if (cur == null) { player.closeInventory(); return; }
                        player.closeInventory();
                        player.performCommand(cur.getTowedVehicleUuid() != null ? "cv unload" : "cv load");
                    });
        }
        bind(inv, actions, 30,
                makeButton(Material.OAK_TRAPDOOR,
                        active.isDoorsOpen() ? "<green>🚪 Door Animation: OPEN" : "<gray>🚪 Door Animation: CLOSED",
                        List.of("<yellow>Click <gray>to open/close doors")),
                () -> {
                    ActiveVehicle cur = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                    if (cur == null) { player.closeInventory(); return; }
                    boolean nextOpen = !cur.isDoorsOpen();
                    cur.setDoorsOpen(nextOpen);
                    vehicleManager.getRenderer().playDoorAnimation(cur, nextOpen);
                    player.playSound(cur.getLocation(), Sound.BLOCK_IRON_DOOR_OPEN, 0.7f, nextOpen ? 1.15f : 0.85f);
                    openVehicleDashboard(player, cur);
                });
        String signalLabel = switch (active.getTurnSignal()) {
            case -1 -> "<yellow>◀ LEFT";
            case 1 -> "<yellow>▶ RIGHT";
            case 2 -> "<gold>⚠ HAZARDS";
            default -> "<gray>OFF";
        };
        bind(inv, actions, 31,
                makeButton(Material.TORCH, "<gold>🚦 Turn Signals: " + signalLabel,
                        List.of("<yellow>Click <gray>to cycle Off → Left → Right → Hazards")),
                () -> {
                    ActiveVehicle cur = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                    if (cur == null) { player.closeInventory(); return; }
                    int nextSig = switch (cur.getTurnSignal()) {
                        case 0 -> -1;
                        case -1 -> 1;
                        case 1 -> 2;
                        default -> 0;
                    };
                    cur.setTurnSignal(nextSig);
                    player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.3f);
                    openVehicleDashboard(player, cur);
                });
        if (tpl.hasEngine()) {
            bind(inv, actions, 32,
                    makeButton(active.isEngineOn() ? Material.FLINT_AND_STEEL : Material.COAL,
                            active.isEngineOn() ? "<green>🔑 Engine: ON" : "<red>🔑 Engine: OFF",
                            List.of("<yellow>Click <gray>to toggle ignition")),
                    () -> {
                        ActiveVehicle cur = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                        if (cur == null || !cur.getTemplate().hasEngine()) return;
                        OwnedVehicle curOv = cur.getOwnedVehicle();
                        Garage g = vehicleManager.getGarage(curOv.getGarageName()).orElse(null);
                        if (!CityPermissions.hasVehicleAccess(player, curOv, g, GaragePermission.RIDE)) {
                            player.sendMessage(MM.deserialize("<red>You do not have permission to toggle this engine."));
                            return;
                        }
                        boolean nextEngine = !cur.isEngineOn();
                        cur.setEngineOn(nextEngine);
                        player.playSound(cur.getLocation(), nextEngine ? Sound.BLOCK_IRON_TRAPDOOR_OPEN : Sound.BLOCK_IRON_TRAPDOOR_CLOSE, 0.8f, nextEngine ? 1.2f : 0.7f);
                        openVehicleDashboard(player, cur);
                    });
        }
        bind(inv, actions, 33,
                makeButton(Material.CLOCK,
                        active.isCruiseActive()
                                ? "<aqua>⏱ Cruise Control: <white>" + PlayerPrefsManager.formatSpeed(active.getCruiseSpeedKmh(), PlayerPrefsManager.SpeedUnit.MPH)
                                : "<gray>⏱ Cruise Control: OFF",
                        List.of(active.isCruiseActive()
                                        ? "<yellow>Click <gray>to turn cruise control off"
                                        : "<yellow>Click <gray>while driving to lock speed",
                                "<gray>Or run <white>/v cruise <mph|off>")),
                () -> {
                    ActiveVehicle cur = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                    if (cur == null) { player.closeInventory(); return; }
                    if (cur.isCruiseActive()) {
                        cur.clearCruiseControl();
                        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 0.9f);
                    } else if (Math.abs(cur.getCurrentSpeedKmh()) >= 10.0) {
                        cur.setCruiseSpeedKmh(Math.min(cur.getOwnedVehicle().getEffectiveMaxSpeedKmh(cur.getTemplate()), Math.abs(cur.getCurrentSpeedKmh())));
                        player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.8f, 1.4f);
                    } else {
                        player.sendMessage(MM.deserialize("<yellow>Drive at least 6 mph or run <white>/v cruise <mph></white>."));
                    }
                    openVehicleDashboard(player, cur);
                });
        if (hasDumpBedPart(tpl)) {
            bind(inv, actions, 34,
                    makeButton(Material.PISTON,
                            active.isDumpBedRaised() ? "<gold>▲ Dump Bed: RAISED" : "<gray>▼ Dump Bed: LOWERED",
                            List.of("<yellow>Click <gray>to raise/lower tilting dump bed")),
                    () -> {
                        ActiveVehicle cur = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                        if (cur == null || !hasDumpBedPart(cur.getTemplate())) return;
                        OwnedVehicle curOv = cur.getOwnedVehicle();
                        Garage g = vehicleManager.getGarage(curOv.getGarageName()).orElse(null);
                        if (!CityPermissions.hasVehicleAccess(player, curOv, g, GaragePermission.RIDE) && !CityPermissions.isAdmin(player)) {
                            player.sendMessage(MM.deserialize("<red>You do not have permission to operate this dump bed."));
                            return;
                        }
                        boolean nextRaised = !cur.isDumpBedRaised();
                        cur.setDumpBedRaised(nextRaised);
                        player.playSound(cur.getLocation(), nextRaised ? Sound.BLOCK_PISTON_EXTEND : Sound.BLOCK_PISTON_CONTRACT, 0.85f, 0.7f);
                        openVehicleDashboard(player, cur);
                    });
        }
        bind(inv, actions, 35,
                makeButton(Material.NETHER_STAR, "<light_purple>✨ Animated VIP FX Wraps",
                        List.of("<gray>Pick from 11 GPU-animated wraps (incl. Hello Kitty!)", "<yellow>Click <gray>to open Wrap Picker")),
                () -> {
                    ActiveVehicle cur = vehicleManager.getActiveVehicle(vehicleUuid).orElse(null);
                    if (cur == null) { player.closeInventory(); return; }
                    OwnedVehicle curOv = cur.getOwnedVehicle();
                    Garage g = vehicleManager.getGarage(curOv.getGarageName()).orElse(null);
                    if (!CityPermissions.hasVehicleAccess(player, curOv, g, GaragePermission.TUNE)
                            && !CityPermissions.hasVehicleAccess(player, curOv, g, GaragePermission.UPGRADE)) {
                        player.sendMessage(MM.deserialize("<red>You do not have permission to customize this vehicle."));
                        return;
                    }
                    openVipFxMenu(player, curOv);
                });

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
        UUID ovUuid = ov.getVehicleUuid();
        VehicleStatSpec s = tpl.stats();
        FileConfiguration cfg = configSupplier.get();
        double overhaulCost = cfg.getDouble("economy.overhaul-cost", 350.0);
        double paintCost = cfg.getDouble("economy.paint-cost", 250.0);
        double sellRefundRatio = Math.max(0.0, Math.min(1.0, cfg.getDouble("economy.sell-refund-ratio", 0.60)));
        double sellRefund = computeConditionSellRefund(tpl.buyPrice(), sellRefundRatio, ov.getCurrentHealth(), s.maxHealth(),
                (ov.getSpeedBonus() + ov.getAccelerationBonus() + ov.getFuelTankBonus() + ov.getTurningBonus()) * 15.0);

        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.UPGRADE_TUNING, ovUuid, ov.getGarageName(), null, 0, List.of(), List.of(), actions
        );
        Inventory inv = Bukkit.createInventory(holder, 36, noItalic(
                "<dark_gray>🔧 Tune: <gold><vname>",
                Placeholder.unparsed("vname", ov.getCustomName() != null ? ov.getCustomName() : tpl.displayName())
        ));

        fillRange(inv, 0, 9);
        inv.setItem(17, makeFiller());

        String curSpdMph = PlayerPrefsManager.formatSpeed(ov.getEffectiveMaxSpeedKmh(tpl), PlayerPrefsManager.SpeedUnit.MPH);
        long bonusMph = Math.round(PlayerPrefsManager.convertToDisplaySpeed(ov.getSpeedBonus(), PlayerPrefsManager.SpeedUnit.MPH));
        long maxBonusMph = Math.round(PlayerPrefsManager.convertToDisplaySpeed(s.maxSpeedUpgradeBonusKmh(), PlayerPrefsManager.SpeedUnit.MPH));
        long stepMph = Math.round(PlayerPrefsManager.convertToDisplaySpeed(s.maxSpeedUpgradeStepKmh(), PlayerPrefsManager.SpeedUnit.MPH));

        inv.setItem(10, makeButton(Material.PISTON, "<aqua>Max Speed", List.of(
                String.format("<gray>Current: <white>%s <gray>(+%d / %d mph)", curSpdMph, bonusMph, maxBonusMph),
                String.format("<gray>Per Tier: <green>+%d mph", stepMph),
                ov.getSpeedBonus() >= s.maxSpeedUpgradeBonusKmh()
                        ? "<green>MAXED"
                        : "<yellow>Visit a Mechanic (<white>/v mechanic</white>) to upgrade with resources")));
        inv.setItem(11, makeButton(Material.BLAST_FURNACE, "<gold>Acceleration", List.of(
                String.format("<gray>Current: <white>%.1f <gray>(+%.1f / %.1f)", ov.getEffectiveAcceleration(tpl), ov.getAccelerationBonus(), s.maxAccelerationBonus()),
                String.format("<gray>Per Tier: <green>+%.1f", s.accelerationUpgradeStep()),
                ov.getAccelerationBonus() >= s.maxAccelerationBonus()
                        ? "<green>MAXED"
                        : "<yellow>Visit a Mechanic (<white>/v mechanic</white>) to upgrade with resources")));
        if (tpl.isHumanPowered()) {
            inv.setItem(12, makeButton(Material.GRAY_DYE, "<dark_gray>Fuel Tank: <gray>N/A", List.of(
                    "<gray>Pedal-powered bicycle (uses zero fuel)")));
        } else {
            String tankTitle = tpl.isElectric() ? "<aqua>Battery Pack" : "<yellow>Fuel Tank";
            inv.setItem(12, makeButton(Material.HOPPER, tankTitle, List.of(
                    String.format("<gray>Current: <white>%.0fL <gray>(+%.0fL / %.0fL)", ov.getEffectiveFuelTankLiters(tpl), ov.getFuelTankBonus(), s.maxFuelTankBonusLiters()),
                    String.format("<gray>Per Tier: <green>+%.0fL", s.fuelTankUpgradeStepLiters()),
                    ov.getFuelTankBonus() >= s.maxFuelTankBonusLiters()
                            ? "<green>MAXED"
                            : "<yellow>Visit a Mechanic (<white>/v mechanic</white>) to upgrade with resources")));
        }
        inv.setItem(13, makeButton(Material.COMPASS, "<green>Steering / Handling", List.of(
                String.format("<gray>Current: <white>%.1f <gray>(+%.1f / %.1f)", ov.getEffectiveTurningRadius(tpl), ov.getTurningBonus(), s.maxTurningRadiusBonus()),
                String.format("<gray>Per Tier: <green>+%.1f", s.turningUpgradeStep()),
                ov.getTurningBonus() >= s.maxTurningRadiusBonus()
                        ? "<green>MAXED"
                        : "<yellow>Visit a Mechanic (<white>/v mechanic</white>) to upgrade with resources")));
        bind(inv, actions, 14,
                makeButton(Material.ICE, ov.isDrifted() ? "<aqua>💨 Handbrake Drift: ENABLED" : "<gray>💨 Handbrake Drift: DISABLED", List.of(
                        "<gray>Toggle Spacebar handbrake drifting physics")),
                () -> mutateUpgrade(player, ovUuid, GaragePermission.UPGRADE, (cur, t, g) -> {
                    cur.setDrifted(!cur.isDrifted());
                    return true;
                }));

        boolean hasWheels = tpl.visual() instanceof VisualSpec.ItemParts ip
                && ip.parts().stream().anyMatch(p -> p.role() == BoneRole.FRONT_WHEEL || p.role() == BoneRole.REAR_WHEEL);
        RimDesign currentRim = vehicleManager.getRimDesign(ov.getRimDesignId()).orElse(null);
        String rimLabel = currentRim != null ? currentRim.displayName() : ov.getRimDesignId();
        if (hasWheels) {
            bind(inv, actions, 15,
                    makeButton(Material.LODESTONE, "<aqua>Wheel Rims: <white>" + rimLabel, List.of(
                            "<gray>Available Rim Styles: <white>" + Math.max(1, vehicleManager.getAllRimDesigns().size()),
                            "<yellow>Click <gray>to choose 3D wheel rims (prices shown inside)")),
                    () -> {
                        OwnedVehicle cur = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                        if (cur != null) openRimPickerMenu(player, cur);
                    });
        } else {
            inv.setItem(15, makeButton(Material.GRAY_DYE, "<dark_gray>Wheel Rims: <gray>N/A", List.of(
                    "<gray>This vehicle does not have swappable wheels")));
        }

        int maxArmor = OwnedVehicle.getMaxArmorTier(tpl);
        int curArmor = ov.getArmorTier();
        List<String> armorLore = new ArrayList<>();
        armorLore.add(com.cityvehicles.repair.RepairManager.formatDiagnostics(ov));
        if (maxArmor <= 0) {
            armorLore.add("<gray>Armor: <dark_gray>Not supported on this vehicle");
        } else {
            armorLore.add("<gray>Armor: <aqua>" + OwnedVehicle.getArmorTierLabel(curArmor) + " <dark_gray>(Max Tier " + maxArmor + ")");
            if (curArmor > 0) {
                int spdPenalty = (int) Math.round((1.0 - OwnedVehicle.getArmorSpeedMultiplier(curArmor)) * 100.0);
                armorLore.add("<gray>Speed/Accel Penalty: <red>-" + spdPenalty + "%");
            }
            armorLore.add("<yellow>Visit a Mechanic (<white>/v mechanic</white>) to install or strip armor");
        }
        armorLore.add("<gray>Repairs: <white>/v repair</white> <gray>(non-mechanics cap at 50%)");
        inv.setItem(16, makeButton(Material.NETHERITE_CHESTPLATE, "<aqua>Armor & Diagnostics", armorLore));

        bind(inv, actions, 18,
                makeButton(Material.GLASS_BOTTLE, "<white>Factory Original Paint", List.of(
                        "<gray>Restores the vehicle's default unpainted finish",
                        "<yellow>Click <gray>to reset paint color (Free)")),
                () -> applyPaintFromGui(player, ovUuid, -1, 0.0));
        int[] swatches = buildSwatchesForTemplate(tpl);
        for (int i = 0; i < swatches.length; i++) {
            int colorRgb = swatches[i];
            String hex = String.format("#%06X", colorRgb & 0xFFFFFF);
            Material swatchMat = BlockColorPalette.matchPaintMaterial(colorRgb);
            bind(inv, actions, 19 + i,
                    makeButton(swatchMat, "<color:" + hex + ">Repaint " + hex, List.of(
                            "<gray>Paint Cost: <gold>" + economy.format(paintCost),
                            "<yellow>Click <gray>to review & confirm repaint")),
                    () -> {
                        double cost = configSupplier.get().getDouble("economy.paint-cost", 250.0);
                        OwnedVehicle cur = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                        if (cur == null) return;
                        Garage g = vehicleManager.getGarage(cur.getGarageName()).orElse(null);
                        if (!CityPermissions.canPaintVehicle(player)) {
                            MessageService.sendOrFallback(messageService, player, "artist-required",
                                    Map.of(), "<red>Only players with <gray>cityvehicles.artist</gray> can repaint vehicles.");
                            return;
                        }
                        if (cur.isLocked() && !CityPermissions.hasVehicleAccess(player, cur, g, GaragePermission.TUNE)
                                && !CityPermissions.hasVehicleAccess(player, cur, g, GaragePermission.UPGRADE)) {
                            player.sendMessage(MM.deserialize("<red>Unlock the vehicle before repainting it."));
                            return;
                        }
                        if (cost <= 0.0) {
                            applyPaintFromGui(player, ovUuid, colorRgb, 0.0);
                            return;
                        }
                        String curPaintLabel = cur.getPaintRgb() >= 0
                                ? String.format("#%06X", cur.getPaintRgb() & 0xFFFFFF) : "Factory Original";
                        String balanceFmt = economy.isAvailable() ? economy.format(economy.getBalance(player)) : "";
                        boolean canAfford = !economy.isAvailable() || economy.getBalance(player) >= cost;
                        List<String> previewLore = buildPaymentConfirmPreviewLines(
                                safeVehicleName(cur),
                                "Vehicle Repaint",
                                curPaintLabel,
                                hex,
                                economy.format(cost),
                                balanceFmt,
                                canAfford,
                                false,
                                null
                        );
                        openPaymentConfirmMenu(
                                player,
                                ovUuid,
                                "Repaint " + hex,
                                swatchMat,
                                "<color:" + hex + ">Repaint " + hex,
                                previewLore,
                                cost,
                                false,
                                () -> applyPaintFromGui(player, ovUuid, colorRgb, configSupplier.get().getDouble("economy.paint-cost", 250.0)),
                                () -> {
                                    OwnedVehicle back = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                                    if (back != null) openUpgradeTuningMenu(player, back);
                                    else player.closeInventory();
                                }
                        );
                    });
        }

        bind(inv, actions, 27,
                makeButton(Material.ARROW, "<yellow>Back to Garage", List.of("<gray>Return to Garage")),
                () -> {
                    OwnedVehicle cur = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                    Garage back = (cur != null ? vehicleManager.getGarage(cur.getGarageName()).orElse(null) : null);
                    openGarageMenu(player, back != null ? back : vehicleManager.getOrCreatePersonalGarage(player.getUniqueId()));
                });
        String glowLabel = ov.isUnderglowEnabled() && ov.getUnderglowColor() != null
                ? UnderglowPreset.displayNameFor(ov.getUnderglowColor()) : "Off";
        bind(inv, actions, 28,
                makeButton(Material.GLOWSTONE_DUST, "<light_purple>Underglow: <white>" + glowLabel, List.of(
                        "<yellow>Left-Click <gray>to open Underglow Picker (prices shown inside)",
                        "<gray>Right-Click <gray>to toggle ON/OFF (Free)")),
                (p, clickType) -> {
                    if (clickType == ClickType.RIGHT) {
                        mutateUpgrade(p, ovUuid, GaragePermission.TUNE, (cur, t, g) -> {
                            if (cur.getUnderglowColor() == null) return false;
                            cur.setUnderglowEnabled(!cur.isUnderglowEnabled());
                            p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.25f);
                            return true;
                        });
                        return;
                    }
                    OwnedVehicle cur = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                    if (cur != null) openUnderglowPickerMenu(p, cur);
                });
        HeadlightTint hlTint = HeadlightTint.fromId(ov.getHeadlightColor());
        bind(inv, actions, 29,
                makeButton(Material.LANTERN, "<color:" + hlTint.hex() + ">Headlights: <white>" + hlTint.displayName(), List.of(
                        "<gray>Changes beam brightness & xenon tint",
                        "<yellow>Click <gray>to open Headlight Tint Picker (prices shown inside)")),
                () -> {
                    OwnedVehicle cur = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                    if (cur != null) openHeadlightPickerMenu(player, cur);
                });
        bind(inv, actions, 30,
                makeButton(Material.PLAYER_HEAD, "<light_purple>Shared Drivers (<white>" + ov.getSharedDrivers().size() + "<light_purple>)",
                        List.of("<gray>Manage players allowed to drive this vehicle", "<yellow>Click <gray>to open Shared Drivers menu")),
                () -> {
                    OwnedVehicle cur = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                    if (cur == null) return;
                    if (!player.getUniqueId().equals(cur.getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
                        player.sendMessage(MM.deserialize("<red>Only the vehicle owner can manage shared drivers."));
                        return;
                    }
                    openSharedDriversMenu(player, cur);
                });
        String currentFx = ov.getVipFxId() != null ? ov.getVipFxId() : "None";
        bind(inv, actions, 31,
                makeButton(Material.NETHER_STAR, "<light_purple>Animated FX Wraps (<white>" + currentFx + "<light_purple>)",
                        List.of("<gray>Choose from 11 GPU-animated wraps", "<yellow>Click <gray>to open Wrap Picker")),
                () -> {
                    OwnedVehicle cur = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                    if (cur == null) return;
                    Garage g = vehicleManager.getGarage(cur.getGarageName()).orElse(null);
                    if (!CityPermissions.hasVehicleAccess(player, cur, g, GaragePermission.TUNE)
                            && !CityPermissions.hasVehicleAccess(player, cur, g, GaragePermission.UPGRADE)) {
                        player.sendMessage(MM.deserialize("<red>You do not have permission to customize this vehicle."));
                        return;
                    }
                    openVipFxMenu(player, cur);
                });
        LicensePlateStyle plateStyle = LicensePlateStyle.fromId(ov.getPlateStyle());
        bind(inv, actions, 32,
                makeButton(Material.NAME_TAG, "<yellow>Plate Style: <white>" + plateStyle.displayName(), List.of(
                        "<gray>Plate: <gold>" + (ov.getLicensePlate() != null ? ov.getLicensePlate() : "N/A"),
                        "<yellow>Click <gray>to open 3D Plate Style Picker (prices shown inside)")),
                () -> {
                    OwnedVehicle cur = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                    if (cur != null) openPlateStylePickerMenu(player, cur);
                });
        if (garageBayManager != null && CityPermissions.canUseBay(player)) {
            bind(inv, actions, 33,
                    makeButton(Material.SPYGLASS, "<aqua>🎥 Virtual 3D Bay", List.of(
                            "<gray>Spin & preview all upgrades live",
                            "<yellow>Click <gray>to launch 3D Studio")),
                    () -> {
                        player.closeInventory();
                        garageBayManager.enterBayForVehicle(player, ovUuid);
                    });
        } else {
            inv.setItem(33, makeFiller());
        }
        bind(inv, actions, 34,
                makeButton(Material.BARRIER, "<red>✖ Close", List.of("<gray>Close menu")),
                player::closeInventory);
        if (cfg.getBoolean("economy.gui-sell-enabled", false)
                && (player.getUniqueId().equals(ov.getOwnerUuid()) || CityPermissions.isAdmin(player))) {
            boolean titleLocked = CityPermissions.isTitleLocked(ov);
            bind(inv, actions, 35,
                    makeButton(Material.TNT, "<red>💸 Sell Vehicle", List.of(
                            "<gray>Condition-Adjusted Refund: <green>" + economy.format(sellRefund),
                            titleLocked ? "<red>" + CityPermissions.describeTitleLock(ov) : "<red>Shift + Right-Click <gray>to permanently sell this vehicle")),
                    (p, clickType) -> {
                        FileConfiguration c = configSupplier.get();
                        if (!c.getBoolean("economy.gui-sell-enabled", false)) return;
                        OwnedVehicle cur = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                        VehicleTemplate t = cur != null ? vehicleManager.getTemplate(cur.getTemplateId()).orElse(null) : null;
                        if (cur == null || t == null) return;
                        if (!p.getUniqueId().equals(cur.getOwnerUuid()) && !CityPermissions.isAdmin(p)) return;
                        if (CityPermissions.isTitleLocked(cur)) {
                            p.sendMessage(MM.deserialize("<red>" + CityPermissions.describeTitleLock(cur)));
                            return;
                        }
                        if (clickType != ClickType.SHIFT_RIGHT) {
                            p.sendMessage(MM.deserialize("<yellow>Shift + Right-Click the Sell button to confirm selling your vehicle."));
                            return;
                        }
                        double ratio = Math.max(0.0, Math.min(1.0, c.getDouble("economy.sell-refund-ratio", 0.60)));
                        double refund = computeConditionSellRefund(t.buyPrice(), ratio, cur.getCurrentHealth(), t.stats().maxHealth(),
                                (cur.getSpeedBonus() + cur.getAccelerationBonus() + cur.getFuelTankBonus() + cur.getTurningBonus()) * 15.0);
                        vehicleManager.deleteOwnedVehicle(cur.getVehicleUuid());
                        if (refund > 0.0) {
                            economy.deposit(p, refund);
                        }
                        if (auditLog != null) auditLog.log(p, "SELL_TO_DEALER", cur, String.format("refund=%.2f", refund));
                        p.closeInventory();
                        p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1.0f, 1.1f);
                        p.sendMessage(MM.deserialize("<green>✔ Sold <gold><name></gold> for <green>" + economy.format(refund) + "</green>!",
                                Placeholder.unparsed("name", cur.getCustomName() != null ? cur.getCustomName() : t.displayName())));
                    });
        } else {
            inv.setItem(35, makeFiller());
        }

        player.openInventory(inv);
    }

    @FunctionalInterface
    private interface UpgradeMutator {
        boolean apply(OwnedVehicle ov, VehicleTemplate tpl, Garage garage);
    }

    private void mutateUpgrade(Player player, UUID ovUuid, GaragePermission perm, UpgradeMutator mutator) {
        mutateUpgrade(player, ovUuid, perm, mutator, null);
    }

    private void mutateUpgrade(Player player, UUID ovUuid, GaragePermission perm, UpgradeMutator mutator, Runnable afterSave) {
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
        if (ov == null) return;
        VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);
        if (tpl == null) return;
        Garage g = vehicleManager.getGarage(ov.getGarageName()).orElse(null);
        if (!hasCustomizeAccess(player, ov, g, perm)) {
            player.sendMessage(MM.deserialize(CityPermissions.isTitleLocked(ov)
                    ? "<red>" + CityPermissions.describeTitleLock(ov)
                    : "<red>You do not have permission to customize this vehicle."));
            return;
        }
        if (mutator.apply(ov, tpl, g)) {
            vehicleManager.saveOwnedVehicle(ov);
            if (afterSave != null) {
                afterSave.run();
            } else {
                openUpgradeTuningMenu(player, ov);
            }
        }
    }

    private boolean hasCustomizeAccess(Player player, OwnedVehicle ov, Garage g, GaragePermission perm) {
        return perm == GaragePermission.TUNE
                ? (CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.TUNE)
                || CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.UPGRADE))
                : CityPermissions.hasVehicleAccess(player, ov, g, perm);
    }

    // =========================================================================
    // 4A. COSMETIC PICKERS (Rims, Underglow, Headlights, Plate Style)
    // =========================================================================

    private static final int[] PICKER_SLOTS = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25};

    void openRimPickerMenu(Player player, OwnedVehicle ov) {
        if (ov == null) return;
        UUID ovUuid = ov.getVehicleUuid();
        List<RimDesign> rims = vehicleManager.getAllRimDesigns().stream()
                .sorted(Comparator.comparing(RimDesign::id))
                .toList();
        boolean isAdmin = CityPermissions.isAdmin(player);
        RimDesign curRim = vehicleManager.getRimDesign(ov.getRimDesignId()).orElse(null);
        String curLabel = curRim != null ? curRim.displayName() : (ov.getRimDesignId() != null ? ov.getRimDesignId() : "Default");

        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.COSMETIC_PICKER, ovUuid, ov.getGarageName(), "rims", 0, List.of(), List.of(), actions
        );
        Inventory inv = Bukkit.createInventory(holder, 36, noItalic(
                "<dark_gray>Wheel Rims: <gold><vname>",
                Placeholder.unparsed("vname", safeVehicleName(ov))
        ));
        fillRange(inv, 0, 35);
        inv.setItem(4, makeButton(Material.LODESTONE, "<aqua>Wheel Rims", List.of(
                "<gray>Current: <white>" + curLabel,
                "<gray>Select a rim style to preview and confirm.")));

        for (int i = 0; i < rims.size() && i < PICKER_SLOTS.length; i++) {
            RimDesign rim = rims.get(i);
            boolean equipped = rim.id().equalsIgnoreCase(ov.getRimDesignId());
            double cost = rim.price();
            String priceText = cost <= 0.0 ? "<green>Free" : (isAdmin ? "<green>Free (Admin)" : "<gold>" + economy.format(cost));
            Material iconMat = equipped ? Material.LIME_CONCRETE : Material.IRON_INGOT;
            List<String> lore = new ArrayList<>();
            lore.add("<gray>Price: " + priceText);
            lore.add(equipped ? "<green>EQUIPPED" : (cost <= 0.0 || isAdmin
                    ? "<yellow>Click <gray>to equip"
                    : "<yellow>Click <gray>to review & confirm purchase"));
            bind(inv, actions, PICKER_SLOTS[i], makeButton(iconMat, "<aqua>" + rim.displayName(), lore), () -> {
                if (equipped) {
                    player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 0.9f);
                    return;
                }
                Runnable apply = () -> mutateUpgrade(player, ovUuid, GaragePermission.TUNE, (cur, t, g) -> {
                    if (!rim.id().equalsIgnoreCase(cur.getRimDesignId()) && rim.price() > 0.0
                            && !CityPermissions.isAdmin(player) && !chargeOrWarn(player, rim.price())) {
                        return false;
                    }
                    cur.setRimDesignId(rim.id());
                    vehicleManager.getActiveVehicle(cur.getVehicleUuid())
                            .ifPresent(av -> vehicleManager.getRenderer().applyRimDesign(av, rim.id()));
                    player.playSound(player.getLocation(), Sound.BLOCK_SMITHING_TABLE_USE, 0.9f, 1.3f);
                    return true;
                }, () -> {
                    OwnedVehicle latest = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                    if (latest != null) {
                        if (rim.price() <= 0.0 || CityPermissions.isAdmin(player)) openRimPickerMenu(player, latest);
                        else openUpgradeTuningMenu(player, latest);
                    }
                });
                if (rim.price() <= 0.0 || CityPermissions.isAdmin(player)) {
                    apply.run();
                    return;
                }
                OwnedVehicle cur = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                if (cur == null) return;
                Garage g = vehicleManager.getGarage(cur.getGarageName()).orElse(null);
                if (!hasCustomizeAccess(player, cur, g, GaragePermission.TUNE)) {
                    player.sendMessage(MM.deserialize(CityPermissions.isTitleLocked(cur)
                            ? "<red>" + CityPermissions.describeTitleLock(cur)
                            : "<red>You do not have permission to customize this vehicle."));
                    return;
                }
                String balanceFmt = economy.isAvailable() ? economy.format(economy.getBalance(player)) : "";
                boolean canAfford = !economy.isAvailable() || economy.getBalance(player) >= rim.price();
                List<String> previewLore = buildPaymentConfirmPreviewLines(
                        safeVehicleName(cur),
                        "Wheel Rims",
                        curLabel,
                        rim.displayName(),
                        economy.format(rim.price()),
                        balanceFmt,
                        canAfford,
                        false,
                        null
                );
                openPaymentConfirmMenu(player, ovUuid, rim.displayName() + " Rims",
                        Material.LODESTONE, "<aqua>" + rim.displayName(), previewLore,
                        rim.price(), true, apply, () -> {
                            OwnedVehicle back = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                            if (back != null) openRimPickerMenu(player, back);
                            else player.closeInventory();
                        });
            });
        }

        bind(inv, actions, 27, makeButton(Material.ARROW, "<yellow>Back to Tuning", List.of("<gray>Return to Tuning Menu")), () -> {
            OwnedVehicle cur = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
            if (cur != null) openUpgradeTuningMenu(player, cur);
            else player.closeInventory();
        });
        bind(inv, actions, 35, makeButton(Material.BARRIER, "<red>Close", List.of("<gray>Close menu")), player::closeInventory);
        player.openInventory(inv);
    }

    void openUnderglowPickerMenu(Player player, OwnedVehicle ov) {
        if (ov == null) return;
        UUID ovUuid = ov.getVehicleUuid();
        double baseCost = configSupplier.get().getDouble("economy.underglow-cost", 500.0);
        boolean isAdmin = CityPermissions.isAdmin(player);
        String curLabel = ov.getUnderglowColor() != null ? UnderglowPreset.displayNameFor(ov.getUnderglowColor()) : "Off";

        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.COSMETIC_PICKER, ovUuid, ov.getGarageName(), "underglow", 0, List.of(), List.of(), actions
        );
        Inventory inv = Bukkit.createInventory(holder, 36, noItalic(
                "<dark_gray>Underglow: <gold><vname>",
                Placeholder.unparsed("vname", safeVehicleName(ov))
        ));
        fillRange(inv, 0, 35);
        inv.setItem(4, makeButton(Material.GLOWSTONE_DUST, "<light_purple>Underglow Presets", List.of(
                "<gray>Current: <white>" + curLabel + (ov.isUnderglowEnabled() && ov.getUnderglowColor() != null ? " <green>(ON)" : " <dark_gray>(OFF)"),
                "<gray>Select a preset to preview and confirm.")));

        UnderglowPreset[] presets = UnderglowPreset.values();
        for (int i = 0; i < presets.length && i < PICKER_SLOTS.length; i++) {
            UnderglowPreset preset = presets[i];
            boolean equipped = (preset == UnderglowPreset.OFF && ov.getUnderglowColor() == null)
                    || (preset.spec() != null && preset.spec().equalsIgnoreCase(ov.getUnderglowColor()));
            double cost = preset == UnderglowPreset.OFF ? 0.0 : UnderglowPreset.priceFor(preset.spec(), baseCost);
            String priceText = cost <= 0.0 ? "<green>Free" : (isAdmin ? "<green>Free (Admin)" : "<gold>" + economy.format(cost));
            Material mat;
            if (preset == UnderglowPreset.OFF) {
                mat = Material.BARRIER;
            } else if (preset == UnderglowPreset.RAINBOW) {
                mat = Material.NETHER_STAR;
            } else {
                mat = BlockColorPalette.matchPaintMaterial(parseHexRgb(preset.spec()));
            }
            String nameTag = (preset.spec() != null && preset.spec().startsWith("#"))
                    ? "<color:" + preset.spec() + ">" + preset.displayName()
                    : "<light_purple>" + preset.displayName();
            List<String> lore = new ArrayList<>();
            lore.add("<gray>Price: " + priceText);
            lore.add(equipped ? "<green>EQUIPPED" : (cost <= 0.0 || isAdmin
                    ? "<yellow>Click <gray>to apply"
                    : "<yellow>Click <gray>to review & confirm purchase"));
            bind(inv, actions, PICKER_SLOTS[i], makeButton(mat, nameTag, lore), () -> {
                if (equipped) {
                    player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 0.9f);
                    return;
                }
                Runnable apply = () -> mutateUpgrade(player, ovUuid, GaragePermission.TUNE, (cur, t, g) -> {
                    double curBase = configSupplier.get().getDouble("economy.underglow-cost", 500.0);
                    double curCost = preset == UnderglowPreset.OFF ? 0.0 : UnderglowPreset.priceFor(preset.spec(), curBase);
                    if (curCost > 0.0 && !CityPermissions.isAdmin(player) && !chargeOrWarn(player, curCost)) {
                        return false;
                    }
                    cur.setUnderglowColor(preset.spec());
                    cur.setUnderglowEnabled(preset.spec() != null);
                    player.playSound(player.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.9f, 1.3f);
                    return true;
                }, () -> {
                    OwnedVehicle latest = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                    if (latest != null) {
                        if (cost <= 0.0 || CityPermissions.isAdmin(player)) openUnderglowPickerMenu(player, latest);
                        else openUpgradeTuningMenu(player, latest);
                    }
                });
                if (cost <= 0.0 || CityPermissions.isAdmin(player)) {
                    apply.run();
                    return;
                }
                OwnedVehicle cur = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                if (cur == null) return;
                Garage g = vehicleManager.getGarage(cur.getGarageName()).orElse(null);
                if (!hasCustomizeAccess(player, cur, g, GaragePermission.TUNE)) {
                    player.sendMessage(MM.deserialize(CityPermissions.isTitleLocked(cur)
                            ? "<red>" + CityPermissions.describeTitleLock(cur)
                            : "<red>You do not have permission to customize this vehicle."));
                    return;
                }
                String balanceFmt = economy.isAvailable() ? economy.format(economy.getBalance(player)) : "";
                boolean canAfford = !economy.isAvailable() || economy.getBalance(player) >= cost;
                List<String> previewLore = buildPaymentConfirmPreviewLines(
                        safeVehicleName(cur),
                        "Underglow",
                        curLabel,
                        preset.displayName(),
                        economy.format(cost),
                        balanceFmt,
                        canAfford,
                        false,
                        null
                );
                openPaymentConfirmMenu(player, ovUuid, preset.displayName() + " Underglow",
                        mat, nameTag, previewLore, cost, true, apply, () -> {
                            OwnedVehicle back = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                            if (back != null) openUnderglowPickerMenu(player, back);
                            else player.closeInventory();
                        });
            });
        }

        bind(inv, actions, 27, makeButton(Material.ARROW, "<yellow>Back to Tuning", List.of("<gray>Return to Tuning Menu")), () -> {
            OwnedVehicle cur = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
            if (cur != null) openUpgradeTuningMenu(player, cur);
            else player.closeInventory();
        });
        bind(inv, actions, 35, makeButton(Material.BARRIER, "<red>Close", List.of("<gray>Close menu")), player::closeInventory);
        player.openInventory(inv);
    }

    void openHeadlightPickerMenu(Player player, OwnedVehicle ov) {
        if (ov == null) return;
        UUID ovUuid = ov.getVehicleUuid();
        boolean isAdmin = CityPermissions.isAdmin(player);
        HeadlightTint curTint = HeadlightTint.fromId(ov.getHeadlightColor());

        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.COSMETIC_PICKER, ovUuid, ov.getGarageName(), "headlights", 0, List.of(), List.of(), actions
        );
        Inventory inv = Bukkit.createInventory(holder, 27, noItalic(
                "<dark_gray>Headlights: <gold><vname>",
                Placeholder.unparsed("vname", safeVehicleName(ov))
        ));
        fillRange(inv, 0, 26);
        inv.setItem(4, makeButton(Material.LANTERN, "<color:" + curTint.hex() + ">Headlight Tints", List.of(
                "<gray>Current: <white>" + curTint.displayName(),
                "<gray>Select a tint to preview and confirm.")));

        HeadlightTint[] tints = HeadlightTint.values();
        for (int i = 0; i < tints.length && i < 6; i++) {
            HeadlightTint tint = tints[i];
            boolean equipped = tint == curTint;
            double cost = tint.defaultPrice();
            String priceText = cost <= 0.0 ? "<green>Free" : (isAdmin ? "<green>Free (Admin)" : "<gold>" + economy.format(cost));
            Material mat = BlockColorPalette.matchPaintMaterial(parseHexRgb(tint.hex()));
            String title = "<color:" + tint.hex() + ">" + tint.displayName();
            List<String> lore = new ArrayList<>();
            lore.add("<gray>Beam Level: <white>" + tint.nearLightLevel() + " near / " + tint.farLightLevel() + " far");
            lore.add("<gray>Price: " + priceText);
            lore.add(equipped ? "<green>EQUIPPED" : (cost <= 0.0 || isAdmin
                    ? "<yellow>Click <gray>to apply"
                    : "<yellow>Click <gray>to review & confirm purchase"));
            bind(inv, actions, 10 + i, makeButton(mat, title, lore), () -> {
                if (equipped) {
                    player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 0.9f);
                    return;
                }
                Runnable apply = () -> mutateUpgrade(player, ovUuid, GaragePermission.TUNE, (cur, t, g) -> {
                    if (tint.defaultPrice() > 0.0 && !CityPermissions.isAdmin(player) && !chargeOrWarn(player, tint.defaultPrice())) {
                        return false;
                    }
                    cur.setHeadlightColor(tint.id());
                    cur.setLightsEnabled(true);
                    vehicleManager.getActiveVehicle(cur.getVehicleUuid()).ifPresent(ActiveVehicle::markRenderDirty);
                    player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.9f, 1.4f);
                    return true;
                }, () -> {
                    OwnedVehicle latest = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                    if (latest != null) {
                        if (tint.defaultPrice() <= 0.0 || CityPermissions.isAdmin(player)) openHeadlightPickerMenu(player, latest);
                        else openUpgradeTuningMenu(player, latest);
                    }
                });
                if (tint.defaultPrice() <= 0.0 || CityPermissions.isAdmin(player)) {
                    apply.run();
                    return;
                }
                OwnedVehicle cur = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                if (cur == null) return;
                Garage g = vehicleManager.getGarage(cur.getGarageName()).orElse(null);
                if (!hasCustomizeAccess(player, cur, g, GaragePermission.TUNE)) {
                    player.sendMessage(MM.deserialize(CityPermissions.isTitleLocked(cur)
                            ? "<red>" + CityPermissions.describeTitleLock(cur)
                            : "<red>You do not have permission to customize this vehicle."));
                    return;
                }
                String balanceFmt = economy.isAvailable() ? economy.format(economy.getBalance(player)) : "";
                boolean canAfford = !economy.isAvailable() || economy.getBalance(player) >= tint.defaultPrice();
                List<String> previewLore = buildPaymentConfirmPreviewLines(
                        safeVehicleName(cur),
                        "Headlight Tint",
                        curTint.displayName(),
                        tint.displayName(),
                        economy.format(tint.defaultPrice()),
                        balanceFmt,
                        canAfford,
                        false,
                        null
                );
                openPaymentConfirmMenu(player, ovUuid, tint.displayName() + " Headlights",
                        mat, title, previewLore, tint.defaultPrice(), true, apply, () -> {
                            OwnedVehicle back = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                            if (back != null) openHeadlightPickerMenu(player, back);
                            else player.closeInventory();
                        });
            });
        }

        bind(inv, actions, 18, makeButton(Material.ARROW, "<yellow>Back to Tuning", List.of("<gray>Return to Tuning Menu")), () -> {
            OwnedVehicle cur = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
            if (cur != null) openUpgradeTuningMenu(player, cur);
            else player.closeInventory();
        });
        bind(inv, actions, 26, makeButton(Material.BARRIER, "<red>Close", List.of("<gray>Close menu")), player::closeInventory);
        player.openInventory(inv);
    }

    void openPlateStylePickerMenu(Player player, OwnedVehicle ov) {
        if (ov == null) return;
        UUID ovUuid = ov.getVehicleUuid();
        boolean isAdmin = CityPermissions.isAdmin(player);
        LicensePlateStyle curStyle = LicensePlateStyle.fromId(ov.getPlateStyle());
        String plateText = ov.getLicensePlate() != null ? ov.getLicensePlate() : "N/A";

        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.COSMETIC_PICKER, ovUuid, ov.getGarageName(), "plates", 0, List.of(), List.of(), actions
        );
        Inventory inv = Bukkit.createInventory(holder, 36, noItalic(
                "<dark_gray>Plate Styles: <gold><vname>",
                Placeholder.unparsed("vname", safeVehicleName(ov))
        ));
        fillRange(inv, 0, 35);
        inv.setItem(4, makeButton(Material.NAME_TAG, "<yellow>3D License Plate Styles", List.of(
                "<gray>Plate: <gold>" + plateText,
                "<gray>Current: <white>" + curStyle.displayName(),
                "<gray>Select a style to preview and confirm.")));

        LicensePlateStyle[] styles = LicensePlateStyle.values();
        for (int i = 0; i < styles.length && i < PICKER_SLOTS.length; i++) {
            LicensePlateStyle style = styles[i];
            boolean equipped = style == curStyle;
            double cost = style.defaultPrice();
            String priceText = cost <= 0.0 ? "<green>Free" : (isAdmin ? "<green>Free (Admin)" : "<gold>" + economy.format(cost));
            Material mat = BlockColorPalette.matchPaintMaterial(style.argb() & 0xFFFFFF);
            String title = style.textTag() + style.displayName();
            List<String> lore = new ArrayList<>();
            lore.add("<gray>Plate Preview: " + style.textTag() + plateText);
            lore.add("<gray>Price: " + priceText);
            lore.add(equipped ? "<green>EQUIPPED" : (cost <= 0.0 || isAdmin
                    ? "<yellow>Click <gray>to apply"
                    : "<yellow>Click <gray>to review & confirm purchase"));
            bind(inv, actions, PICKER_SLOTS[i], makeButton(mat, title, lore), () -> {
                if (equipped) {
                    player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 0.9f);
                    return;
                }
                Runnable apply = () -> mutateUpgrade(player, ovUuid, GaragePermission.TUNE, (cur, t, g) -> {
                    if (style.defaultPrice() > 0.0 && !CityPermissions.isAdmin(player) && !chargeOrWarn(player, style.defaultPrice())) {
                        return false;
                    }
                    cur.setPlateStyle(style.id());
                    vehicleManager.getActiveVehicle(cur.getVehicleUuid()).ifPresent(av -> vehicleManager.getRenderer().applyPlateStyle(av));
                    player.playSound(player.getLocation(), Sound.ITEM_BOOK_PAGE_TURN, 0.9f, 1.25f);
                    return true;
                }, () -> {
                    OwnedVehicle latest = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                    if (latest != null) {
                        if (style.defaultPrice() <= 0.0 || CityPermissions.isAdmin(player)) openPlateStylePickerMenu(player, latest);
                        else openUpgradeTuningMenu(player, latest);
                    }
                });
                if (style.defaultPrice() <= 0.0 || CityPermissions.isAdmin(player)) {
                    apply.run();
                    return;
                }
                OwnedVehicle cur = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                if (cur == null) return;
                Garage g = vehicleManager.getGarage(cur.getGarageName()).orElse(null);
                if (!hasCustomizeAccess(player, cur, g, GaragePermission.TUNE)) {
                    player.sendMessage(MM.deserialize(CityPermissions.isTitleLocked(cur)
                            ? "<red>" + CityPermissions.describeTitleLock(cur)
                            : "<red>You do not have permission to customize this vehicle."));
                    return;
                }
                String balanceFmt = economy.isAvailable() ? economy.format(economy.getBalance(player)) : "";
                boolean canAfford = !economy.isAvailable() || economy.getBalance(player) >= style.defaultPrice();
                List<String> previewLore = buildPaymentConfirmPreviewLines(
                        safeVehicleName(cur),
                        "License Plate Style",
                        curStyle.displayName(),
                        style.displayName(),
                        economy.format(style.defaultPrice()),
                        balanceFmt,
                        canAfford,
                        false,
                        null
                );
                openPaymentConfirmMenu(player, ovUuid, style.displayName() + " Plate",
                        mat, title, previewLore, style.defaultPrice(), true, apply, () -> {
                            OwnedVehicle back = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                            if (back != null) openPlateStylePickerMenu(player, back);
                            else player.closeInventory();
                        });
            });
        }

        bind(inv, actions, 27, makeButton(Material.ARROW, "<yellow>Back to Tuning", List.of("<gray>Return to Tuning Menu")), () -> {
            OwnedVehicle cur = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
            if (cur != null) openUpgradeTuningMenu(player, cur);
            else player.closeInventory();
        });
        bind(inv, actions, 35, makeButton(Material.BARRIER, "<red>Close", List.of("<gray>Close menu")), player::closeInventory);
        player.openInventory(inv);
    }

    private void applyPaintFromGui(Player player, UUID ovUuid, int colorRgb, double cost) {
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
        if (ov == null) return;
        Garage g = vehicleManager.getGarage(ov.getGarageName()).orElse(null);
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
        if (cost > 0.0 && !chargeOrWarn(player, cost)) return;
        ov.setPaintRgb(colorRgb);
        ov.setVipFxId(null);
        vehicleManager.getActiveVehicle(ov.getVehicleUuid())
                .ifPresent(av -> vehicleManager.getRenderer().applyPaintColor(av, colorRgb));
        vehicleManager.saveOwnedVehicle(ov);
        player.playSound(player.getLocation(),
                colorRgb < 0 ? Sound.ITEM_BUCKET_EMPTY : Sound.ITEM_BRUSH_BRUSHING_GENERIC, 1.0f, 1.2f);
        openUpgradeTuningMenu(player, ov);
    }

    // =========================================================================
    // 4B. VIP FX WRAP PICKER (11 GPU-animated wraps)
    // =========================================================================

    public void openVipFxMenu(Player player, OwnedVehicle ov) {
        if (ov == null) return;
        UUID ovUuid = ov.getVehicleUuid();
        VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);
        boolean supportsWraps = tpl != null && tpl.visual() instanceof VisualSpec.ItemParts ip
                && ip.parts().stream().anyMatch(p -> p.paintable() && p.tintableItemModel() != null);

        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.VIP_FX_PICKER, ovUuid, ov.getGarageName(), null, 0, List.of(), List.of(), actions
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
                supportsWraps ? "<green>✔ Supports animated wraps" : "<red>✗ Fixed livery (no animated wraps)")));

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
            bind(inv, actions, slots[i],
                    makeButton(mat, "<color:" + fx.swatchHex() + ">✦ " + fx.displayName() + (equipped ? " <green>✔" : ""), lore),
                    () -> applyVipFxFromGui(player, ovUuid, fx));
        }

        bind(inv, actions, 27,
                makeButton(Material.ARROW, "<yellow>⬅ Back to Tuning", List.of("<gray>Return to Upgrades & Paint")),
                () -> {
                    OwnedVehicle cur = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
                    if (cur != null) openUpgradeTuningMenu(player, cur);
                    else player.closeInventory();
                });
        bind(inv, actions, 31,
                makeButton(Material.BARRIER, "<red>✖ Clear Active Wrap", List.of("<gray>Restore paint finish (Free)")),
                () -> applyVipFxFromGui(player, ovUuid, null));
        bind(inv, actions, 35,
                makeButton(Material.BARRIER, "<red>✖ Close", List.of("<gray>Close menu")),
                player::closeInventory);

        player.openInventory(inv);
    }

    private void applyVipFxFromGui(Player player, UUID ovUuid, VipFxWrap fx) {
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(ovUuid).orElse(null);
        if (ov == null) {
            player.closeInventory();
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
        if (fx == null) {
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
    // 5. DELEGATED MENU ENTRYPOINTS
    // =========================================================================

    public void openFuelAndUtilityShop(Player player) { shopAndGuideMenus.openFuelAndUtilityShop(player); }
    public void openGuideMenu(Player player) { shopAndGuideMenus.openGuideMenu(player); }
    public void openSharedDriversMenu(Player player, OwnedVehicle ov) { ecosystemMenus.openSharedDriversMenu(player, ov); }
    public void openAddSharedDriverMenu(Player player, OwnedVehicle ov) { ecosystemMenus.openAddSharedDriverMenu(player, ov); }
    public void openMechanicWorkshop(Player player, ActiveVehicle nearby) { shopAndGuideMenus.openMechanicWorkshop(player, nearby); }
    public void openUpgradeConfirmMenu(Player player, ActiveVehicle nearby, com.cityvehicles.upgrade.UpgradeManager.UpgradeType type) { shopAndGuideMenus.openUpgradeConfirmMenu(player, nearby, type); }
    public void openStripArmorConfirmMenu(Player player, ActiveVehicle nearby) { shopAndGuideMenus.openStripArmorConfirmMenu(player, nearby); }
    public static List<String> buildUpgradeConfirmPreviewLines(OwnedVehicle ov, VehicleTemplate tpl, com.cityvehicles.upgrade.UpgradeManager.UpgradeType type, List<String> recipeLoreLines) {
        return ShopAndGuideMenus.buildUpgradeConfirmPreviewLines(ov, tpl, type, recipeLoreLines);
    }
    public static List<String> buildStripArmorConfirmPreviewLines(OwnedVehicle ov, VehicleTemplate tpl) {
        return ShopAndGuideMenus.buildStripArmorConfirmPreviewLines(ov, tpl);
    }

    // =========================================================================
    // UNIFIED SLOT → ACTION DISPATCH & TRUNK SYNC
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
        BiConsumer<Player, ClickType> action = holder.slotActions().get(slot);
        if (action != null) {
            action.accept(player, event.getClick());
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

    public static List<String> buildPaymentConfirmPreviewLines(
            String vehicleLabel,
            String actionSummary,
            String currentValue,
            String newValue,
            String costFormatted,
            String balanceFormatted,
            boolean canAfford,
            boolean adminFree,
            String extraWarning
    ) {
        List<String> lines = new ArrayList<>();
        if (vehicleLabel != null && !vehicleLabel.isBlank()) {
            lines.add("<gray>Vehicle: <white>" + vehicleLabel);
        }
        if (actionSummary != null && !actionSummary.isBlank()) {
            lines.add("<gray>Action: <aqua>" + actionSummary);
        }
        if (currentValue != null && !currentValue.isBlank() && newValue != null && !newValue.isBlank()) {
            lines.add("<gray>Change: <white>" + currentValue + " <yellow>-> <green>" + newValue);
        } else if (newValue != null && !newValue.isBlank()) {
            lines.add("<gray>Selection: <green>" + newValue);
        }
        if (adminFree) {
            lines.add("<gray>Cost: <green>Free (Admin)");
        } else {
            lines.add("<gray>Cost: <gold>" + (costFormatted != null ? costFormatted : "0"));
            if (balanceFormatted != null && !balanceFormatted.isBlank()) {
                lines.add("<gray>Your Balance: <white>" + balanceFormatted);
            }
        }
        if (extraWarning != null && !extraWarning.isBlank()) {
            lines.add("<red>" + extraWarning);
        }
        lines.add(canAfford || adminFree ? "<green>Ready to confirm" : "<red>Insufficient funds");
        return lines;
    }

    void openPaymentConfirmMenu(
            Player player,
            UUID targetVehicleUuid,
            String titleSuffix,
            Material iconMat,
            String iconTitle,
            List<String> previewLore,
            double cost,
            boolean adminWaivesCost,
            Runnable onConfirm,
            Runnable onCancel
    ) {
        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.PAYMENT_CONFIRM, targetVehicleUuid, null, titleSuffix, 0, List.of(), List.of(), actions
        );
        Inventory inv = Bukkit.createInventory(holder, 27, noItalic(
                "<dark_gray>Confirm Purchase: <gold><title>",
                Placeholder.unparsed("title", titleSuffix != null ? titleSuffix : "Payment")
        ));
        fillRange(inv, 0, 26);

        inv.setItem(13, makeButton(iconMat, iconTitle, previewLore != null ? previewLore : List.of()));

        boolean free = cost <= 0.0 || (adminWaivesCost && CityPermissions.isAdmin(player));
        boolean canAfford = free || !economy.isAvailable() || economy.getBalance(player) >= cost;
        String costText = economy.format(Math.max(0.0, cost));
        String balanceText = economy.isAvailable() ? economy.format(economy.getBalance(player)) : "N/A";

        if (canAfford) {
            String btnLabel = free ? "<green>Confirm" : "<green>Confirm & Pay <gold>" + costText;
            List<String> btnLore = free
                    ? List.of("<gray>No money will be charged.", "<yellow>Click to confirm")
                    : List.of("<gray>Charges <gold>" + costText + "</gold> from your balance.", "<yellow>Click to confirm");
            bind(inv, actions, 11, makeButton(Material.LIME_CONCRETE, btnLabel, btnLore), () -> {
                if (onConfirm != null) onConfirm.run();
            });
        } else {
            bind(inv, actions, 11,
                    makeButton(Material.RED_STAINED_GLASS_PANE, "<red>Insufficient Funds",
                            List.of("<gray>Required: <gold>" + costText, "<gray>Your Balance: <white>" + balanceText)),
                    () -> {
                        player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1.0f, 1.0f);
                        MessageService.sendOrFallback(messageService, player, "insufficient-funds",
                                Map.of("amount", costText, "balance", balanceText),
                                "<#ffcccc>Insufficient funds. Required: <#ccccff>%amount%</#ccccff> <gray>(Balance: %balance%)</gray>");
                    });
        }

        bind(inv, actions, 15,
                makeButton(Material.RED_CONCRETE, "<red>Cancel & Go Back",
                        List.of("<gray>No money will be charged.", "<yellow>Click to go back")),
                () -> {
                    player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.0f);
                    if (onCancel != null) onCancel.run();
                });

        player.openInventory(inv);
    }

    boolean chargeOrWarn(Player player, double amount) {
        if (amount <= 0.0) return true;
        if (!economy.isAvailable()) {
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1.0f, 1.0f);
            MessageService.sendOrFallback(messageService, player, "vault-unavailable", Map.of(),
                    "<#ffcccc>Economy service (Vault) is currently unavailable.");
            return false;
        }
        if (!economy.withdraw(player, amount)) {
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1.0f, 1.0f);
            MessageService.sendOrFallback(messageService, player, "insufficient-funds",
                    Map.of("amount", economy.format(amount), "balance", economy.format(economy.getBalance(player))),
                    "<#ffcccc>Insufficient funds. Required: <#ccccff>%amount%</#ccccff> <gray>(Balance: %balance%)</gray>");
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

    /** Places an item into {@code slot} and binds its click handler in the menu's action table. */
    static void bind(
            Inventory inv,
            Map<Integer, BiConsumer<Player, ClickType>> actions,
            int slot,
            ItemStack item,
            BiConsumer<Player, ClickType> handler
    ) {
        inv.setItem(slot, item);
        actions.put(slot, handler);
    }

    /** Places an item into {@code slot} and binds a click-type-agnostic handler in the menu's action table. */
    static void bind(
            Inventory inv,
            Map<Integer, BiConsumer<Player, ClickType>> actions,
            int slot,
            ItemStack item,
            Runnable handler
    ) {
        inv.setItem(slot, item);
        actions.put(slot, (p, click) -> handler.run());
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
