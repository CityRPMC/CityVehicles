package com.cityvehicles.gui;

import com.cityvehicles.agreement.AgreementManager;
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
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.BoneRole;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.RimDesign;
import com.cityvehicles.model.SeatSpec;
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
    private static final int GARAGE_PAGE_SIZE = 45;
    private static final int DEALERSHIP_PAGE_SIZE = 36;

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
        VIP_FX_PICKER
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
    private CityTaxesBridge taxesBridge;
    private AgreementManager agreementManager;
    private TicketManager ticketManager;
    private MechanicInvoiceManager mechanicInvoiceManager;
    private AuditLog auditLog;
    private EnforcementManager enforcementManager;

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
    }

    public void setIntegrations(
            CityTaxesBridge taxesBridge,
            AgreementManager agreementManager,
            TicketManager ticketManager,
            MechanicInvoiceManager mechanicInvoiceManager,
            AuditLog auditLog,
            EnforcementManager enforcementManager
    ) {
        this.taxesBridge = taxesBridge;
        this.agreementManager = agreementManager;
        this.ticketManager = ticketManager;
        this.mechanicInvoiceManager = mechanicInvoiceManager;
        this.auditLog = auditLog;
        this.enforcementManager = enforcementManager;
    }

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
            lore.add(noItalic(String.format("<gray>Fuel: <gold>%.1fL <dark_gray>| <gray>HP: <red>%.0f", ov.getCurrentFuel(), ov.getCurrentHealth())));
            lore.add(noItalic(String.format("<gray>Eng <white>%.0f%% <dark_gray>| <gray>Body <white>%.0f%% <dark_gray>| <gray>Tire <white>%.0f%% <dark_gray>| <gray>Bat <white>%.0f%%",
                    ov.getEngineHealth(), ov.getBodyHealth(), ov.getTireHealth(), ov.getBatteryHealth())));
            if (ov.getInsuredUntilMs() > 0L) {
                lore.add(noItalic(ov.isInsured(nowMs)
                        ? "<green>🛡 Insured (" + AgreementManager.formatTimeRemaining(ov.getInsuredUntilMs(), nowMs) + ")"
                        : "<red>🛡 Insurance expired"));
            }
            if (ov.getRegistrationExpiresMs() > 0L) {
                lore.add(noItalic(ov.isRegistrationValid(nowMs)
                        ? "<aqua>📋 Reg valid (" + AgreementManager.formatTimeRemaining(ov.getRegistrationExpiresMs(), nowMs) + ")"
                        : "<red>📋 Registration expired"));
            }
            if (ov.isImpounded()) {
                lore.add(noItalic("<red>⚠ IMPOUNDED: <white><reason>",
                        Placeholder.unparsed("reason", ov.getImpoundReason() != null ? ov.getImpoundReason() : "Police Impound")));
                double baseFee = cfg.getDouble("impound.release-fee", 500.0);
                double dailyFee = cfg.getDouble("impound.daily-storage-fee", 100.0);
                double fee = VehicleManager.computeImpoundReleaseFee(ov, baseFee, dailyFee, nowMs);
                if (nowMs < ov.getImpoundHoldUntilMs()) {
                    lore.add(noItalic("<gold>⏳ Hold until: <white>" + AgreementManager.formatTimeRemaining(ov.getImpoundHoldUntilMs(), nowMs) + " left"));
                } else if (fee > 0.0 && (player.getUniqueId().equals(ov.getOwnerUuid()) || CityPermissions.isAdmin(player))) {
                    lore.add(noItalic("<yellow>Left-Click <gray>to pay <gold>" + economy.format(fee) + "</gold> release fee"));
                }
            } else if (isActive) {
                Location al = active.getLocation();
                String wName = al.getWorld() != null ? al.getWorld().getName() : "world";
                lore.add(noItalic(String.format("<green>● Active: <white>%s (%.0f, %.0f, %.0f)%s",
                        wName, al.getX(), al.getY(), al.getZ(), ov.isPersistentSpawn() ? " [Parked]" : "")));
                lore.add(noItalic("<yellow>Left-Click <gray>to Store <dark_gray>| <aqua>Shift+Left <gray>to Locate"));
            } else {
                lore.add(noItalic("<yellow>Left-Click <gray>to Spawn at your location"));
            }
            if (agreementManager != null) {
                var agOpt = agreementManager.getActiveForVehicle(ov.getVehicleUuid());
                if (agOpt.isPresent()) {
                    var ag = agOpt.get();
                    lore.add(noItalic("<aqua>📄 Contract: <white>" + ag.type.name() + " #" + ag.shortId()
                            + (ag.endsAt > 0L ? " (" + AgreementManager.formatTimeRemaining(ag.endsAt, nowMs) + ")" : "")));
                }
            }
            if (!ov.getSharedDrivers().isEmpty()) {
                lore.add(noItalic("<light_purple>👥 Shared Drivers: <white>" + ov.getSharedDrivers().size()));
            }
            lore.add(noItalic("<aqua>Right-Click <gray>for Upgrades, Rims, Paint, FX & Sharing"));

            ItemStack icon = itemManager.createVehicleDisplayIcon(
                    tpl,
                    ov.getPaintRgb(),
                    "<gold><vname>",
                    Placeholder.unparsed("vname", ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId()),
                    lore
            );
            inv.setItem(slot++, icon);
        }

        fillRange(inv, 45, 53);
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
        if (player.hasPermission(CityPermissions.DEALERSHIP)) {
            inv.setItem(48, makeButton(Material.EMERALD, "<green>🛒 Vehicle Dealership", List.of("<gray>Browse & test-drive 3D vehicles")));
        }
        inv.setItem(49, makeButton(Material.KNOWLEDGE_BOOK, "<aqua>📘 CityVehicles Handbook", List.of("<gray>Controls, repairs, wraps, contracts & garages")));
        if (player.hasPermission(CityPermissions.FUEL)) {
            inv.setItem(50, makeButton(Material.BLAZE_POWDER, "<gold>⛽ Fuel & Utility Shop", List.of("<gray>Buy Jerrycans, Spray Guns & Repair Kits")));
        }
        inv.setItem(51, makeButton(Material.COMPARATOR, "<gold>⇅ Sort: <white>" + sort, List.of(
                "<gray>Modes: NAME · SPEED · PLATE · HEALTH",
                "<yellow>Click <gray>to cycle sort order")));
        if (activeCountInGarage > 0) {
            inv.setItem(52, makeButton(Material.CHEST_MINECART, "<yellow>⬇ Store All Active (" + activeCountInGarage + ")",
                    List.of("<gray>Returns all accessible active vehicles", "<gray>in this garage back into storage.")));
        }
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

        return vehicles.stream()
                .filter(ov -> switch (filter) {
                    case "ACTIVE" -> activeSet.contains(ov.getVehicleUuid());
                    case "IMPOUNDED" -> ov.isImpounded();
                    case "SHARED" -> !ov.getSharedDrivers().isEmpty();
                    default -> true;
                })
                .sorted(comp)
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
        openDealershipShop(player, "ALL", "NAME", "", 0);
    }

    public void openDealershipShop(Player player, String categoryFilter, int page) {
        openDealershipShop(player, categoryFilter, "NAME", "", page);
    }

    public void openDealershipShop(Player player, String categoryFilter, String sortMode, String searchQuery, int page) {
        if (!player.hasPermission(CityPermissions.DEALERSHIP) && !CityPermissions.isAdmin(player)) {
            player.sendMessage(MM.deserialize("<red>You do not have permission to open the Dealership."));
            return;
        }
        String filter = (categoryFilter == null || categoryFilter.isBlank()) ? "ALL" : categoryFilter.toUpperCase(Locale.ROOT);
        String sort = normalizeDealershipSort(sortMode);
        String query = searchQuery != null ? searchQuery.trim() : "";

        List<VehicleTemplate> filtered = filterAndSortTemplates(
                vehicleManager.getAllTemplates(), filter, sort, query, CityPermissions.isAdmin(player));

        int totalPages = Math.max(1, (int) Math.ceil((double) filtered.size() / DEALERSHIP_PAGE_SIZE));
        int safePage = Math.max(0, Math.min(page, totalPages - 1));
        int fromIdx = safePage * DEALERSHIP_PAGE_SIZE;
        int toIdx = Math.min(filtered.size(), fromIdx + DEALERSHIP_PAGE_SIZE);
        List<VehicleTemplate> pageItems = filtered.subList(fromIdx, toIdx);
        List<String> slotTemplates = pageItems.stream().map(VehicleTemplate::id).toList();

        CityMenuHolder holder = new CityMenuHolder(
                MenuType.DEALERSHIP_SHOP, null, null, filter + "|" + sort + "|" + query, safePage, List.of(), slotTemplates
        );
        boolean guiBuyEnabled = configSupplier.get().getBoolean("dealership.gui-buying-enabled", false);
        String searchBadge = query.isEmpty() ? "" : " <yellow>[" + query + "]";
        Inventory inv = Bukkit.createInventory(holder, 54, noItalic(
                (guiBuyEnabled ? "<dark_gray>🛒 Dealership: <aqua>" : "<dark_gray>📘 Vehicle Catalog: <aqua>")
                        + filter + searchBadge + " <gray>(" + (safePage + 1) + "/" + totalPages + ")"
        ));

        // Top row: Category filter tabs (0..6) + filler (7) + Player Balance / Minetorio (8)
        inv.setItem(0, makeTabButton(Material.NETHER_STAR, "ALL", "All Vehicles", filter));
        inv.setItem(1, makeTabButton(Material.MINECART, "CAR", "Cars & Trucks", filter));
        inv.setItem(2, makeTabButton(Material.SADDLE, "BIKE", "Motorcycles & Bikes", filter));
        inv.setItem(3, makeTabButton(Material.FEATHER, "PLANE", "Airplanes", filter));
        inv.setItem(4, makeTabButton(Material.PHANTOM_MEMBRANE, "HELICOPTER", "Helicopters", filter));
        inv.setItem(5, makeTabButton(Material.OAK_BOAT, "WATER", "Boats & Submarines", filter));
        inv.setItem(6, makeTabButton(Material.IRON_BLOCK, "HEAVY", "Tanks & Heavy Equipment", filter));
        inv.setItem(7, makeFiller());
        inv.setItem(8, makeButton(guiBuyEnabled ? Material.GOLD_INGOT : Material.CRAFTING_TABLE,
                guiBuyEnabled ? "<gold>💰 Your Balance: <green>" + economy.format(economy.getBalance(player))
                        : "<gold>⚙ Crafted via Minetorio",
                List.of(guiBuyEnabled ? "<gray>Click any unlocked vehicle below to purchase"
                        : "<gray>Right-Click any model for a free 60s Test Drive!")));

        // Slots 9..44: 36 3D vehicle models per page
        int slot = 9;
        for (VehicleTemplate tpl : pageItems) {
            boolean canBuyPerm = CityPermissions.canBuyVehicle(player, tpl);

            List<Component> lore = new ArrayList<>();
            lore.add(noItalic("<gray>Category: <aqua>" + tpl.category().name()));
            lore.add(noItalic(String.format("<gray>Top Speed: <white>%.0f km/h <dark_gray>| <gray>Seats: <white>%d",
                    tpl.stats().baseMaxSpeedKmh(), tpl.seats().size())));
            lore.add(noItalic(String.format("<gray>Fuel Tank: <white>%.0fL (%s) <dark_gray>| <gray>Trunk: <white>%d slots",
                    tpl.stats().baseFuelTankLiters(), tpl.stats().fuelTypeId(), tpl.trunkSlots())));
            if (guiBuyEnabled) {
                lore.add(noItalic("<gray>Price: <green>" + economy.format(tpl.buyPrice())));
                if (!canBuyPerm) {
                    String needed = tpl.requiredRoleGroup() != null
                            ? CityPermissions.roleNodeFor("buy", tpl.requiredRoleGroup())
                            : CityPermissions.nodeFor("buy", tpl.id());
                    lore.add(noItalic("<red>🔒 Requires permission: <gray>" + needed));
                } else {
                    lore.add(noItalic("<yellow>Left-Click <gray>to buy into your Personal Garage!"));
                    lore.add(noItalic("<light_purple>Right-Click <gray>for a free 60s Test Drive!"));
                }
            } else {
                lore.add(noItalic("<aqua>⚙ Obtained by crafting via <yellow>Minetorio"));
                lore.add(noItalic("<light_purple>Right-Click <gray>for a free 60s Test Drive!"));
            }

            inv.setItem(slot++, itemManager.createVehicleDisplayIcon(
                    tpl,
                    -1,
                    "<gold><name>",
                    Placeholder.unparsed("name", tpl.displayName()),
                    lore
            ));
        }

        fillRange(inv, 45, 53);
        if (safePage > 0) {
            inv.setItem(45, makeButton(Material.ARROW, "<yellow>⬅ Previous Page", List.of("<gray>Page " + safePage)));
        }
        inv.setItem(47, makeButton(Material.COMPARATOR, "<gold>⇅ Sort: <white>" + sort, List.of(
                "<gray>Modes: NAME · SPEED · PRICE · SEATS",
                "<yellow>Click <gray>to cycle sort order")));
        inv.setItem(49, makeButton(Material.ENDER_CHEST, "<aqua>🚘 Back to My Garage", List.of("<gray>Return to your Personal Garage")));
        if (!query.isEmpty()) {
            inv.setItem(51, makeButton(Material.SPYGLASS, "<yellow>🔍 Search: <white>" + query, List.of(
                    "<gray>Matches: <white>" + filtered.size(),
                    "<red>Click <gray>to clear search")));
        } else {
            inv.setItem(51, makeButton(Material.SPYGLASS, "<aqua>🔍 Search Vehicles", List.of(
                    "<gray>Use <yellow>/v shop <name></yellow> to search",
                    "<gray>by name, id, or category!")));
        }
        if (safePage + 1 < totalPages) {
            inv.setItem(53, makeButton(Material.ARROW, "<yellow>➡ Next Page", List.of("<gray>Page " + (safePage + 2))));
        }

        player.openInventory(inv);
    }

    /** Pure testable filter, search & sort helper for Dealership / Catalog templates. */
    public static List<VehicleTemplate> filterAndSortTemplates(
            Collection<VehicleTemplate> templates,
            String tab,
            String sortMode,
            String searchQuery,
            boolean isAdmin
    ) {
        if (templates == null || templates.isEmpty()) return List.of();
        String safeTab = (tab == null || tab.isBlank()) ? "ALL" : tab.trim().toUpperCase(Locale.ROOT);
        String sort = normalizeDealershipSort(sortMode);
        String q = searchQuery != null ? searchQuery.trim().toLowerCase(Locale.ROOT) : "";

        Comparator<VehicleTemplate> comp = switch (sort) {
            case "SPEED" -> Comparator.<VehicleTemplate>comparingDouble(t -> t.stats().baseMaxSpeedKmh()).reversed()
                    .thenComparing(VehicleTemplate::displayName, String.CASE_INSENSITIVE_ORDER);
            case "PRICE" -> Comparator.comparingDouble(VehicleTemplate::buyPrice)
                    .thenComparing(VehicleTemplate::displayName, String.CASE_INSENSITIVE_ORDER);
            case "SEATS" -> Comparator.<VehicleTemplate>comparingInt(t -> t.seats().size()).reversed()
                    .thenComparing(VehicleTemplate::displayName, String.CASE_INSENSITIVE_ORDER);
            default -> Comparator.comparing(VehicleTemplate::displayName, String.CASE_INSENSITIVE_ORDER);
        };

        return templates.stream()
                .filter(tpl -> tpl.buyPrice() > 0.0 || isAdmin)
                .filter(tpl -> matchesDealershipTab(tpl.category(), safeTab))
                .filter(tpl -> q.isEmpty()
                        || (tpl.displayName() != null && tpl.displayName().toLowerCase(Locale.ROOT).contains(q))
                        || (tpl.id() != null && tpl.id().toLowerCase(Locale.ROOT).contains(q))
                        || (tpl.category() != null && tpl.category().name().toLowerCase(Locale.ROOT).contains(q)))
                .sorted(comp)
                .toList();
    }

    private static String normalizeDealershipSort(String raw) {
        if (raw == null) return "NAME";
        String up = raw.trim().toUpperCase(Locale.ROOT);
        return switch (up) {
            case "SPEED", "PRICE", "SEATS" -> up;
            default -> "NAME";
        };
    }

    private static String nextDealershipSort(String current) {
        return switch (normalizeDealershipSort(current)) {
            case "NAME" -> "SPEED";
            case "SPEED" -> "PRICE";
            case "PRICE" -> "SEATS";
            default -> "NAME";
        };
    }

    private static boolean matchesDealershipTab(VehicleCategory cat, String tab) {
        return switch (tab) {
            case "CAR" -> cat == VehicleCategory.CAR;
            case "BIKE" -> cat == VehicleCategory.BIKE;
            case "PLANE" -> cat == VehicleCategory.PLANE;
            case "HELICOPTER" -> cat == VehicleCategory.HELICOPTER;
            case "WATER" -> cat == VehicleCategory.BOAT || cat == VehicleCategory.SUBMARINE || cat == VehicleCategory.HOVERCRAFT;
            case "HEAVY" -> cat == VehicleCategory.TANK || cat == VehicleCategory.DRILL || cat == VehicleCategory.FORKLIFT;
            default -> true;
        };
    }

    private static ItemStack makeTabButton(Material mat, String key, String label, String activeTab) {
        boolean selected = key.equalsIgnoreCase(activeTab);
        String prefix = selected ? "<green>✔ " : "<gray>";
        return makeButton(mat, prefix + label, List.of(selected ? "<green>Currently viewing" : "<yellow>Click to filter"));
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
        List<String> diagLore = new ArrayList<>();
        diagLore.add("<gray>Plate: <yellow>" + (ov.getLicensePlate() != null ? ov.getLicensePlate() : "N/A"));
        diagLore.add(com.cityvehicles.repair.RepairManager.formatDiagnostics(ov));
        diagLore.add(String.format("<gray>HP: <white>%.0f/%.0f <dark_gray>| <gray>Fuel: <gold>%.1f/%.1fL (%s)",
                ov.getCurrentHealth(), tpl.stats().maxHealth(),
                ov.getCurrentFuel(), ov.getEffectiveFuelTankLiters(tpl), tpl.stats().fuelTypeId()));
        diagLore.add(active.isCruiseActive()
                ? String.format("<aqua>⏱ Cruise: <white>%.0f km/h", active.getCruiseSpeedKmh())
                : "<gray>⏱ Cruise: OFF");
        if (ov.getInsuredUntilMs() > 0L) {
            diagLore.add(ov.isInsured(nowMs)
                    ? "<green>🛡 Insured (" + AgreementManager.formatTimeRemaining(ov.getInsuredUntilMs(), nowMs) + ")"
                    : "<red>🛡 Insurance expired");
        }
        if (ov.getRegistrationExpiresMs() > 0L) {
            diagLore.add(ov.isRegistrationValid(nowMs)
                    ? "<aqua>📋 Reg valid (" + AgreementManager.formatTimeRemaining(ov.getRegistrationExpiresMs(), nowMs) + ")"
                    : "<red>📋 Registration expired");
        }
        inv.setItem(8, makeButton(Material.SPYGLASS, "<aqua>📊 Vehicle Diagnostics", diagLore));

        fillRange(inv, 9, 17);

        if (tpl.hasTrunk()) {
            inv.setItem(18, makeButton(Material.CHEST, "<gold>📦 Open Trunk Storage", List.of("<gray>Access the vehicle's rear cargo bay")));
        }
        inv.setItem(19, makeButton(ov.isLocked() ? Material.IRON_DOOR : Material.OAK_DOOR,
                ov.isLocked() ? "<red>🔒 Doors: LOCKED" : "<green>🔓 Doors: UNLOCKED",
                List.of("<yellow>Click <gray>to toggle door locks")));
        inv.setItem(20, makeButton(ov.isLightsEnabled() ? Material.SEA_LANTERN : Material.GLASS,
                ov.isLightsEnabled() ? "<aqua>💡 Headlights: ON" : "<gray>💡 Headlights: OFF",
                List.of("<yellow>Click <gray>to toggle headlights")));
        inv.setItem(21, makeButton(Material.JUKEBOX,
                "<light_purple>📻 Car Radio: <white>" + (ov.getActiveRadioStation() != null ? ov.getActiveRadioStation() : "OFF"),
                List.of("<yellow>Click <gray>to cycle FM stations")));
        inv.setItem(22, makeButton(Material.ANVIL, "<green>🔧 Upgrades, Rims & Paint",
                List.of("<gray>Upgrade engine, swap wheel rims & repaint")));
        String role = tpl.requiredRoleGroup();
        boolean isEmergency = "police".equals(role) || "fire".equals(role) || "hospital".equals(role);
        if (isEmergency || CityPermissions.isPolice(player)) {
            inv.setItem(23, makeButton(Material.REDSTONE_TORCH,
                    ov.isSirensEnabled() ? "<red>🚨 Emergency Sirens: ON" : "<gray>🚨 Emergency Sirens: OFF",
                    List.of("<yellow>Click <gray>to toggle emergency sirens")));
        }
        inv.setItem(24, makeButton(Material.TRIPWIRE_HOOK, "<aqua>🔑 Claim Remote Keyfob",
                List.of("<gray>Get a physical remote lock/unlock keyfob")));
        inv.setItem(25, makeButton(ov.isPersistentSpawn() ? Material.LODESTONE : Material.COMPASS,
                ov.isPersistentSpawn() ? "<green>📍 Persistent Parking: ON" : "<gray>📍 Persistent Parking: OFF",
                List.of("<gray>When ON, this car stays parked in the world across restarts")));
        inv.setItem(26, makeButton(Material.BARRIER, "<red>⬇ Store Vehicle in Garage",
                List.of("<gray>Despawn vehicle safely back into your garage")));
        inv.setItem(27, makeButton(Material.IRON_TRAPDOOR,
                active.isHoodOpen() ? "<yellow>🔧 Engine Hood: OPEN" : "<gray>🔧 Engine Hood: CLOSED",
                List.of("<gray>Required open to perform engine repairs", "<yellow>Click <gray>to toggle hood")));
        inv.setItem(28, makeButton(Material.PLAYER_HEAD, "<light_purple>👥 Shared Drivers (<white>" + ov.getSharedDrivers().size() + "<light_purple>)",
                List.of("<gray>Only the owner & shared drivers can drive", "<yellow>Click <gray>to add/remove allowed drivers")));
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
        inv.setItem(32, makeButton(active.isEngineOn() ? Material.FLINT_AND_STEEL : Material.COAL,
                active.isEngineOn() ? "<green>🔑 Engine: ON" : "<red>🔑 Engine: OFF",
                List.of("<yellow>Click <gray>to toggle ignition")));
        inv.setItem(33, makeButton(Material.CLOCK,
                active.isCruiseActive()
                        ? String.format("<aqua>⏱ Cruise Control: <white>%.0f km/h", active.getCruiseSpeedKmh())
                        : "<gray>⏱ Cruise Control: OFF",
                List.of(active.isCruiseActive()
                        ? "<yellow>Click <gray>to turn cruise control off"
                        : "<yellow>Click <gray>while driving >=10 km/h to lock speed",
                        "<gray>Or run <white>/v cruise <kmh|off>")));
        if (hasDumpBedPart(tpl)) {
            inv.setItem(34, makeButton(Material.PISTON,
                    active.isDumpBedRaised() ? "<gold>▲ Dump Bed: RAISED" : "<gray>▼ Dump Bed: LOWERED",
                    List.of("<yellow>Click <gray>to raise/lower tilting dump bed")));
        }
        inv.setItem(35, makeButton(Material.NETHER_STAR, "<light_purple>✨ Animated VIP FX Wraps",
                List.of("<gray>Pick from 11 GPU-animated wraps (incl. Hello Kitty!)", "<yellow>Click <gray>to open Wrap Picker")));

        player.openInventory(inv);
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
        fillRange(inv, 28, 29);
        fillRange(inv, 32, 34);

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
        inv.setItem(12, makeButton(Material.HOPPER, "<yellow>⛽ Upgrade Fuel Tank", List.of(
                String.format("<gray>Current: <white>%.0fL <gray>(+%.0fL / %.0fL)", ov.getEffectiveFuelTankLiters(tpl), ov.getFuelTankBonus(), s.maxFuelTankBonusLiters()),
                String.format("<gray>Step: <green>+%.0fL <dark_gray>| <gray>Cost: <gold>%s", s.fuelTankUpgradeStepLiters(), economy.format(s.fuelTankUpgradeCost())),
                ov.getFuelTankBonus() >= s.maxFuelTankBonusLiters() ? "<green>✔ MAXED" : "<yellow>Click to purchase upgrade!"
        )));
        inv.setItem(13, makeButton(Material.COMPASS, "<green>🛞 Upgrade Steering / Handling", List.of(
                String.format("<gray>Current: <white>%.1f <gray>(+%.1f / %.1f)", ov.getEffectiveTurningRadius(tpl), ov.getTurningBonus(), s.maxTurningRadiusBonus()),
                String.format("<gray>Step: <green>+%.1f <dark_gray>| <gray>Cost: <gold>%s", s.turningUpgradeStep(), economy.format(s.turningUpgradeCost())),
                ov.getTurningBonus() >= s.maxTurningRadiusBonus() ? "<green>✔ MAXED" : "<yellow>Click to purchase upgrade!"
        )));
        inv.setItem(14, makeButton(Material.ICE, ov.isDrifted() ? "<aqua>💨 Handbrake Drift: ENABLED" : "<gray>💨 Handbrake Drift: DISABLED", List.of(
                "<gray>Toggle Spacebar handbrake drifting physics"
        )));

        RimDesign currentRim = vehicleManager.getRimDesign(ov.getRimDesignId()).orElse(null);
        String rimLabel = currentRim != null ? currentRim.displayName() : ov.getRimDesignId();
        inv.setItem(15, makeButton(Material.LODESTONE, "<aqua>⚙ Wheel Rims: <white>" + rimLabel, List.of(
                "<gray>Available Rim Styles: <white>" + Math.max(1, vehicleManager.getAllRimDesigns().size()),
                "<yellow>Click <gray>to cycle 3D wheel rim designs"
        )));

        inv.setItem(16, makeButton(Material.ANVIL, "<green>🛠 Full Service & Refuel", List.of(
                "<gray>Restores Engine, Body, Tires, Battery & Fuel to 100%",
                com.cityvehicles.repair.RepairManager.formatDiagnostics(ov),
                "<gray>Service Cost: <gold>" + economy.format(overhaulCost),
                "<yellow>Click to service!"
        )));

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
        inv.setItem(30, makeButton(Material.PLAYER_HEAD, "<light_purple>👥 Shared Drivers (<white>" + ov.getSharedDrivers().size() + "<light_purple>)",
                List.of("<gray>Manage players allowed to drive this vehicle", "<yellow>Click <gray>to open Shared Drivers menu")));
        String currentFx = ov.getVipFxId() != null ? ov.getVipFxId() : "None";
        inv.setItem(31, makeButton(Material.NETHER_STAR, "<light_purple>✨ Animated FX Wraps (<white>" + currentFx + "<light_purple>)",
                List.of("<gray>Choose from 11 GPU-animated wraps", "<yellow>Click <gray>to open Wrap Picker")));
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
            } else {
                lore.add("<red>🔒 Requires <gray>cityvehicles.vipfx." + fx.id());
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
        if (!player.hasPermission(CityPermissions.FUEL) && !CityPermissions.isAdmin(player)) {
            player.sendMessage(MM.deserialize("<red>You do not have permission to open the Fuel Shop."));
            return;
        }
        FileConfiguration cfg = configSupplier.get();
        CityMenuHolder holder = new CityMenuHolder(MenuType.FUEL_SHOP, null, null, null, 0, List.of(), List.of());
        Inventory inv = Bukkit.createInventory(holder, 27, noItalic("<dark_gray>⛽ Fuel & Automotive Utility Shop"));

        double gasPrice = cfg.getDouble("economy.jerrycan-gasoline-price", 90.0);
        double dieselPrice = cfg.getDouble("economy.jerrycan-diesel-price", 85.0);
        double jetPrice = cfg.getDouble("economy.jerrycan-jet-price", 150.0);
        double sprayPrice = cfg.getDouble("economy.spray-gun-price", 350.0);
        double bucketPrice = cfg.getDouble("economy.paint-bucket-price", 200.0);
        double repairPrice = cfg.getDouble("economy.repair-kit-price", 250.0);
        double extPrice = cfg.getDouble("economy.extinguisher-price", 120.0);

        inv.setItem(10, makeButton(Material.BLAZE_POWDER, "<gold>⛽ 25L Unleaded Gasoline Jerrycan",
                List.of("<gray>Full 25.0L portable gasoline can", "<gray>Price: <green>" + economy.format(gasPrice), "<yellow>Click to buy")));
        inv.setItem(11, makeButton(Material.BLAZE_POWDER, "<yellow>⛽ 25L Heavy-Duty Diesel Jerrycan",
                List.of("<gray>Full 25.0L diesel can for trucks & tanks", "<gray>Price: <green>" + economy.format(dieselPrice), "<yellow>Click to buy")));
        inv.setItem(12, makeButton(Material.BLAZE_POWDER, "<aqua>⛽ 25L Aviation Jet-A1 Jerrycan",
                List.of("<gray>Full 25.0L aviation fuel for planes & helis", "<gray>Price: <green>" + economy.format(jetPrice), "<yellow>Click to buy")));
        inv.setItem(13, makeButton(Material.LEATHER_HORSE_ARMOR, "<aqua>🎨 Automotive Paint Spray Gun",
                List.of("<gray>Spray-paint owned vehicles in real time", "<gray>Price: <green>" + economy.format(sprayPrice), "<yellow>Click to buy")));
        inv.setItem(14, makeButton(Material.LEATHER_CHESTPLATE, "<gold>🪣 Automotive Paint Bucket",
                List.of("<gray>Instant full-body color coat", "<gray>Price: <green>" + economy.format(bucketPrice), "<yellow>Click to buy")));
        inv.setItem(15, makeButton(Material.IRON_INGOT, "<green>🔧 Mechanic's Engine Repair Kit",
                List.of("<gray>Repairs engine HP & water stalls", "<gray>Price: <green>" + economy.format(repairPrice), "<yellow>Click to buy")));
        inv.setItem(16, makeButton(Material.RED_CANDLE, "<red>🧯 CO2 Fire Extinguisher",
                List.of("<gray>Extinguishes critical engine fires", "<gray>Price: <green>" + economy.format(extPrice), "<yellow>Click to buy")));

        if (CityPermissions.isPolice(player)) {
            inv.setItem(17, makeButton(Material.HEAVY_WEIGHTED_PRESSURE_PLATE, "<gold>🚓 Police Wheel Clamp",
                    List.of("<gray>Immobilizes illegally parked vehicles", "<yellow>Click to claim (Police Only)")));
        }

        player.openInventory(inv);
    }

    // =========================================================================
    // 6. INTERACTIVE HANDBOOK
    // =========================================================================

    public void openGuideMenu(Player player) {
        CityMenuHolder holder = new CityMenuHolder(MenuType.VEHICLE_GUIDE, null, null, null, 0, List.of(), List.of());
        Inventory inv = Bukkit.createInventory(holder, 36, noItalic("<dark_gray>📘 CityVehicles — Handbook"));

        inv.setItem(10, makeButton(Material.MINECART, "<aqua>1. Driving, Cruise Control & Drift", List.of(
                "<gray>• <yellow>W / S</yellow>: Accelerate & Brake / Reverse",
                "<gray>• <yellow>A / D</yellow>: Steer (Bikes, boats & planes bank!)",
                "<gray>• <yellow>/v cruise [kmh|off]</yellow>: Cruise / speed limiter",
                "<gray>• <yellow>Sprint (Ctrl)</yellow> or <yellow>/v horn</yellow>: Horn",
                "<gray>• <yellow>Spacebar</yellow>: Handbrake Drift / Heli & Plane Climb",
                "<gray>• <yellow>/v signal <left|right|hazard|off></yellow>"
        )));

        inv.setItem(12, makeButton(Material.IRON_DOOR, "<gold>2. Hood, Repairs, Trunk & Dashboard", List.of(
                "<gray>• <yellow>Right-Click Hood</yellow> / <yellow>/v hood</yellow>: Open engine bay",
                "<gray>• <yellow>/v diagnose</yellow>: 4-part health (Engine/Body/Tires/Battery)",
                "<gray>• <yellow>Right-Click Rear Trunk</yellow>: Cargo storage",
                "<gray>• <yellow>Shift + Right-Click</yellow>: Vehicle Dashboard",
                "<gray>• <yellow>Shift + Right-Click Jerrycan</yellow>: Fill tank completely"
        )));

        inv.setItem(14, makeButton(Material.CHEST, "<green>3. Garages, Sharing & P2P Contracts", List.of(
                "<gray>• <yellow>/garage</yellow>: Filter, sort, locate & store all cars",
                "<gray>• <yellow>/v share <player></yellow> / <yellow>/v unshare <player></yellow>",
                "<gray>• <yellow>/v contract <rent|lease|finance|list></yellow>",
                "<gray>• <yellow>/v sell <player> <price></yellow> | <yellow>/v accept</yellow> | <yellow>/v decline</yellow>",
                "<gray>• <yellow>/v tickets</yellow> | <yellow>/v insurance</yellow> | <yellow>/v find</yellow>"
        )));

        inv.setItem(16, makeButton(Material.NETHER_STAR, "<light_purple>4. Paint, 11 VIP FX Wraps & Towing", List.of(
                "<gray>• <yellow>/v paint <#RRGGBB|reset></yellow>: Custom RGB paintjob",
                "<gray>• <yellow>/v fx [wrap|none]</yellow>: Open Wrap Picker (11 animated FX)",
                "<gray>• <yellow>/v shop [search]</yellow>: Catalog & 60s test drives",
                "<gray>• <yellow>/v recover</yellow>: Roadside tow recovery",
                "<gray>• <yellow>/v load</yellow> / <yellow>/v unload</yellow> (<yellow>hitch</yellow>/<yellow>unhitch</yellow>)"
        )));

        inv.setItem(29, makeButton(Material.ENDER_CHEST, "<green>🚘 Open My Garage (/garage)", List.of("<yellow>Click to open your Personal Garage")));
        inv.setItem(31, makeButton(Material.EMERALD, "<gold>🛒 Open Dealership (/v shop)", List.of("<yellow>Click to browse 3D vehicles")));
        inv.setItem(33, makeButton(Material.BLAZE_POWDER, "<aqua>⛽ Open Fuel & Tool Shop (/fuel)", List.of("<yellow>Click to buy Jerrycans, Spray Guns & Kits")));

        player.openInventory(inv);
    }

    // =========================================================================
    // CLICK & CLOSE HANDLERS
    // =========================================================================

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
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
            case DEALERSHIP_SHOP -> handleDealershipClick(player, holder, slot, event.isRightClick());
            case FUEL_SHOP -> handleFuelShopClick(player, slot);
            case VEHICLE_GUIDE -> handleGuideClick(player, slot);
            case SHARED_DRIVERS -> handleSharedDriversClick(player, holder, slot);
            case ADD_SHARED_DRIVER -> handleAddSharedDriverClick(player, holder, slot);
            case MECHANIC_WORKSHOP -> handleMechanicClick(player, holder, slot);
            case VIP_FX_PICKER -> handleVipFxClick(player, holder, slot);
        }
    }

    @EventHandler
    public void onInventoryClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player)) return;
        Inventory closed = event.getInventory();
        for (ActiveVehicle active : vehicleManager.getActiveVehicles()) {
            if (active.getTrunkInventory() != null && active.getTrunkInventory().equals(closed)) {
                active.setTrunkOpen(false);
                active.syncTrunkToOwnedVehicle();
                vehicleManager.saveOwnedVehicle(active.getOwnedVehicle());
                break;
            }
        }
    }

    private void handleGuideClick(Player player, int slot) {
        if (slot == 29) {
            Garage g = vehicleManager.getOrCreatePersonalGarage(player.getUniqueId(), player.getUniqueId().toString());
            openGarageMenu(player, g);
        } else if (slot == 31) {
            openDealershipShop(player);
        } else if (slot == 33) {
            openFuelAndUtilityShop(player);
        }
    }

    private void handleGarageClick(Player player, CityMenuHolder holder, int slot, ClickType clickType) {
        Garage g = vehicleManager.getGarage(holder.garageName())
                .orElseGet(() -> vehicleManager.getOrCreatePersonalGarage(player.getUniqueId(), player.getUniqueId().toString()));
        String[] state = (holder.filterKey() != null ? holder.filterKey() : "ALL:NAME").split(":", 2);
        String filter = state.length > 0 ? normalizeGarageFilter(state[0]) : "ALL";
        String sort = state.length > 1 ? normalizeGarageSort(state[1]) : "NAME";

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
        if (slot == 51) {
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.2f);
            openGarageMenu(player, g, 0, filter, nextGarageSort(sort));
            return;
        }
        if (slot == 52) {
            int stored = 0;
            for (UUID vUuid : new ArrayList<>(g.getVehicleUuids())) {
                OwnedVehicle ov = vehicleManager.getOwnedVehicle(vUuid).orElse(null);
                if (ov == null || vehicleManager.getActiveVehicle(vUuid).isEmpty()) continue;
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
            openGarageMenu(player, g, holder.page(), filter, sort);
            return;
        }
        if (slot == 53) {
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.1f);
            openGarageMenu(player, g, holder.page() + 1, filter, sort);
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
        if (slot == 48) {
            openDealershipShop(player);
            return;
        }
        if (slot == 49) {
            openGuideMenu(player);
            return;
        }
        if (slot == 50) {
            openFuelAndUtilityShop(player);
            return;
        }

        if (slot >= holder.slotVehicles().size()) return;
        UUID vUuid = holder.slotVehicles().get(slot);
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(vUuid).orElse(null);
        if (ov == null) return;
        VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);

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
                            + AgreementManager.formatTimeRemaining(ov.getImpoundHoldUntilMs(), nowMs) + "</white> more."));
                    return;
                }
                if (ticketManager != null && ticketManager.outstandingCount(ov.getOwnerUuid()) > 0 && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>⚠ Pay your <yellow>" + ticketManager.outstandingCount(ov.getOwnerUuid())
                            + "</yellow> unpaid ticket(s) (<gold>" + economy.format(ticketManager.outstandingTotal(ov.getOwnerUuid()))
                            + "</gold>) with <white>/cv tickets</white> before releasing from impound."));
                    return;
                }
                boolean requireLot = cfg.getBoolean("impound.require-lot-pickup", true);
                if (requireLot && enforcementManager != null && !enforcementManager.getImpoundZones().isEmpty()
                        && enforcementManager.findImpoundZone(player.getLocation()).isEmpty()
                        && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<yellow>Visit an Impound Lot zone to pick up and pay for this vehicle."));
                    return;
                }
                double fee = VehicleManager.computeImpoundReleaseFee(
                        ov, cfg.getDouble("impound.release-fee", 500.0),
                        cfg.getDouble("impound.daily-storage-fee", 100.0), nowMs);
                if (fee > 0.0 && (player.getUniqueId().equals(ov.getOwnerUuid()) || CityPermissions.isAdmin(player))) {
                    if (chargeOrWarn(player, fee)) {
                        if (taxesBridge != null) {
                            taxesBridge.depositToTreasury(player, fee, "Impound release: " + ov.getLicensePlate());
                        }
                        vehicleManager.releaseFromImpound(ov);
                        if (auditLog != null) auditLog.log(player, "IMPOUND_BUYOUT", ov, String.format("fee=%.2f", fee));
                        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.9f, 1.25f);
                        player.sendMessage(MM.deserialize("<green>✔ Paid <gold>" + economy.format(fee)
                                + "</gold> impound release fee for <white>" + ov.getLicensePlate() + "</white>!"));
                        openGarageMenu(player, g, holder.page(), filter, sort);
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
            case 18 -> {
                if (!active.getTemplate().hasTrunk() || active.getTrunkInventory() == null) return;
                if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.OPEN_TRUNK) && ov.isLocked()) {
                    player.sendMessage(MM.deserialize("<red>You do not have permission to open this locked trunk."));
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
                String nextStation = radioManager.cycleNextStation(active);
                vehicleManager.saveOwnedVehicle(ov);
                player.sendMessage(MM.deserialize("<light_purple>📻 Radio tuned to: <white><st>", Placeholder.unparsed("st", nextStation)));
                openVehicleDashboard(player, active);
            }
            case 22 -> {
                if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.UPGRADE)) {
                    player.sendMessage(MM.deserialize("<red>You do not have permission to tune this vehicle."));
                    return;
                }
                openUpgradeTuningMenu(player, ov);
            }
            case 23 -> {
                String role = active.getTemplate().requiredRoleGroup();
                boolean isEmergency = "police".equals(role) || "fire".equals(role) || "hospital".equals(role);
                if (!isEmergency && !CityPermissions.isPolice(player)) return;
                ov.setSirensEnabled(!ov.isSirensEnabled());
                active.markRenderDirty();
                vehicleManager.saveOwnedVehicle(ov);
                vehicleManager.getRenderer().updateTransforms(active, 0.05);
                openVehicleDashboard(player, active);
            }
            case 24 -> {
                if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.LOCK)) {
                    player.sendMessage(MM.deserialize("<red>Only the vehicle owner or authorized members can claim a Keyfob."));
                    return;
                }
                VehicleItemManager.giveItemOrDrop(player, itemManager.createKeyfob(ov.getVehicleUuid(), ov.getCustomName(), ov.getKeyGeneration()));
                player.sendMessage(MM.deserialize("<aqua>🔑 Added Remote Keyfob to your inventory."));
            }
            case 25 -> {
                if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.SPAWN)) {
                    player.sendMessage(MM.deserialize("<red>Only the owner can toggle Persistent Parking."));
                    return;
                }
                ov.setPersistentSpawn(!ov.isPersistentSpawn());
                if (ov.isPersistentSpawn() && active.getLocation().getWorld() != null) {
                    var loc = active.getLocation();
                    ov.setPersistentWorld(loc.getWorld().getName());
                    ov.setPersistentX(loc.getX());
                    ov.setPersistentY(loc.getY());
                    ov.setPersistentZ(loc.getZ());
                    ov.setPersistentYaw(loc.getYaw());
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
                player.closeInventory();
                vehicleManager.despawnVehicle(active.getVehicleUuid());
                player.sendMessage(MM.deserialize("<yellow>Stored vehicle in garage."));
            }
            case 27 -> {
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
        if (slot == 10 || slot == 11 || slot == 12 || slot == 13 || slot == 14) {
            if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.UPGRADE)) {
                player.sendMessage(MM.deserialize(CityPermissions.isTitleLocked(ov)
                        ? "<red>" + CityPermissions.describeTitleLock(ov)
                        : "<red>You do not have permission to upgrade this vehicle."));
                return;
            }
        } else if (slot == 15 || slot == 18 || (slot >= 19 && slot < 27)) {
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
                    if (!nextRim.id().equalsIgnoreCase(ov.getRimDesignId()) && !chargeOrWarn(player, nextRim.price())) {
                        return;
                    }
                    ov.setRimDesignId(nextRim.id());
                    vehicleManager.getActiveVehicle(ov.getVehicleUuid())
                            .ifPresent(av -> vehicleManager.getRenderer().applyRimDesign(av, nextRim.id()));
                    player.playSound(player.getLocation(), Sound.BLOCK_SMITHING_TABLE_USE, 0.9f, 1.3f);
                }
            }
            case 16 -> {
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
                Garage back = g != null ? g : vehicleManager.getOrCreatePersonalGarage(player.getUniqueId(), player.getUniqueId().toString());
                openGarageMenu(player, back);
                return;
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
                    if (!player.hasPermission(CityPermissions.PAINT) && !CityPermissions.isAdmin(player)) {
                        player.sendMessage(MM.deserialize("<red>You do not have permission to paint vehicles."));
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
            player.sendMessage(MM.deserialize("<red>🔒 Requires permission <gray>cityvehicles.vipfx." + fx.id() + "</gray>."));
            return;
        }
        VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);
        if (tpl == null || !(tpl.visual() instanceof VisualSpec.ItemParts ip)
                || ip.parts().stream().noneMatch(p -> p.paintable() && p.tintableItemModel() != null)) {
            player.sendMessage(MM.deserialize("<yellow>This vehicle has a fixed livery and does not support animated FX wraps."));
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

    private void handleDealershipClick(Player player, CityMenuHolder holder, int slot, boolean isRightClick) {
        String[] parts = (holder.filterKey() != null ? holder.filterKey() : "ALL|NAME|").split("\\|", 3);
        String tab = parts.length > 0 && !parts[0].isEmpty() ? parts[0] : "ALL";
        String sort = parts.length > 1 ? normalizeDealershipSort(parts[1]) : "NAME";
        String query = parts.length > 2 ? parts[2] : "";

        // Filter tabs (0..6)
        String nextFilter = switch (slot) {
            case 0 -> "ALL";
            case 1 -> "CAR";
            case 2 -> "BIKE";
            case 3 -> "PLANE";
            case 4 -> "HELICOPTER";
            case 5 -> "WATER";
            case 6 -> "HEAVY";
            default -> null;
        };
        if (nextFilter != null) {
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.15f);
            openDealershipShop(player, nextFilter, sort, query, 0);
            return;
        }
        if (slot == 45 && holder.page() > 0) {
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.1f);
            openDealershipShop(player, tab, sort, query, holder.page() - 1);
            return;
        }
        if (slot == 47) {
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.2f);
            openDealershipShop(player, tab, nextDealershipSort(sort), query, 0);
            return;
        }
        if (slot == 51) {
            if (!query.isEmpty()) {
                player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 0.9f);
                openDealershipShop(player, tab, sort, "", 0);
            } else {
                player.sendMessage(MM.deserialize("<aqua>🔍 Search vehicles anytime with <yellow>/v shop <name></yellow>."));
            }
            return;
        }
        if (slot == 53) {
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.1f);
            openDealershipShop(player, tab, sort, query, holder.page() + 1);
            return;
        }
        if (slot == 49) {
            Garage g = vehicleManager.getOrCreatePersonalGarage(player.getUniqueId(), player.getUniqueId().toString());
            openGarageMenu(player, g);
            return;
        }

        int listIdx = slot - 9;
        if (listIdx < 0 || listIdx >= holder.slotTemplates().size()) return;
        String tplId = holder.slotTemplates().get(listIdx);
        VehicleTemplate tpl = vehicleManager.getTemplate(tplId).orElse(null);
        if (tpl == null) return;

        if (!CityPermissions.canBuyVehicle(player, tpl)) {
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1.0f, 1.0f);
            player.sendMessage(MM.deserialize("<red>🔒 You do not have permission (<gray>"
                    + CityPermissions.nodeFor("buy", tpl.id()) + "<red>) to buy this vehicle."));
            return;
        }

        if (isRightClick) {
            // Free 60-second transient Test Drive (never persisted to DB)
            for (ActiveVehicle existing : vehicleManager.getActiveVehicles()) {
                if (existing.isTestDrive() && player.getUniqueId().equals(existing.getTestDriveOwnerUuid())) {
                    vehicleManager.despawnVehicle(existing.getVehicleUuid());
                }
            }
            OwnedVehicle demo = new OwnedVehicle(UUID.randomUUID(), tpl.id(), player.getUniqueId());
            demo.setCustomName("Test Drive " + tpl.displayName());
            demo.setCurrentFuel(tpl.stats().baseFuelTankLiters());
            demo.setCurrentHealth(tpl.stats().maxHealth());
            ActiveVehicle spawned = vehicleManager.spawnTransientVehicle(demo, tpl, player.getLocation());
            spawned.configureTestDrive(player.getUniqueId(), 60_000L);
            spawned.setTestDriveOrigin(player.getLocation());
            vehicleManager.seatPassenger(spawned, player, 0, false);
            player.closeInventory();
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.9f, 1.25f);
            player.sendMessage(MM.deserialize("<light_purple>🏁 Started a <white>60s test drive</white> of <gold><name></gold>! Exit or wait to return.",
                    Placeholder.unparsed("name", tpl.displayName())));
            return;
        }

        if (!configSupplier.get().getBoolean("dealership.gui-buying-enabled", false)) {
            player.sendMessage(MM.deserialize("<aqua>⚙ Vehicles are crafted via <yellow>Minetorio</yellow>! Right-Click for a free 60s test drive, or buy from another player with <yellow>/v sell</yellow> / <yellow>/v contract</yellow>."));
            return;
        }
        int garageLimit = CityPermissions.resolveGarageVehicleLimit(player, configSupplier.get().getInt("limits.default-garage-vehicles", 10));
        long ownedCount = vehicleManager.countOwnedVehicles(player.getUniqueId());
        if (ownedCount >= garageLimit) {
            player.sendMessage(MM.deserialize("<red>Garage full (<yellow>" + ownedCount + "/" + garageLimit + "</yellow>). Sell a vehicle or expand your garage limit."));
            return;
        }

        double taxRate = configSupplier.get().getDouble("integrations.citytaxes.sales-tax-percent", 0.0);
        double tax = CityTaxesBridge.calculateSalesTax(tpl.buyPrice(), taxRate);
        double totalPrice = tpl.buyPrice() + tax;
        if (!chargeOrWarn(player, totalPrice)) {
            return;
        }
        if (tax > 0.0 && taxesBridge != null) {
            taxesBridge.depositToTreasury(player, tax, "Sales tax: " + tpl.id());
        }

        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), tpl.id(), player.getUniqueId());
        ov.setCustomName(tpl.displayName());
        ov.setCurrentFuel(tpl.stats().baseFuelTankLiters());
        ov.setCurrentHealth(tpl.stats().maxHealth());
        vehicleManager.registerOwnedVehicle(ov);

        player.closeInventory();
        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.2f);
        String taxNote = tax > 0.0 ? " (incl. " + economy.format(tax) + " sales tax)" : "";
        player.sendMessage(MM.deserialize("<green>✔ Purchased <gold><name></gold> for <green>"
                        + economy.format(totalPrice) + "</green>" + taxNote + "! Open <yellow>/garage</yellow> to spawn it.",
                Placeholder.unparsed("name", tpl.displayName())));
    }

    private void handleFuelShopClick(Player player, int slot) {
        FileConfiguration cfg = configSupplier.get();
        double price = switch (slot) {
            case 10 -> cfg.getDouble("economy.jerrycan-gasoline-price", 90.0);
            case 11 -> cfg.getDouble("economy.jerrycan-diesel-price", 85.0);
            case 12 -> cfg.getDouble("economy.jerrycan-jet-price", 150.0);
            case 13 -> cfg.getDouble("economy.spray-gun-price", 350.0);
            case 14 -> cfg.getDouble("economy.paint-bucket-price", 200.0);
            case 15 -> cfg.getDouble("economy.repair-kit-price", 250.0);
            case 16 -> cfg.getDouble("economy.extinguisher-price", 120.0);
            case 17 -> 0.0;
            default -> -1.0;
        };
        if (price < 0.0) return;

        if ((slot == 13 || slot == 14) && !player.hasPermission(CityPermissions.PAINT) && !CityPermissions.isAdmin(player)) {
            player.sendMessage(MM.deserialize("<red>You lack permission (<gray>" + CityPermissions.PAINT + "<red>) to purchase paint tools."));
            return;
        }
        if (slot == 17 && !CityPermissions.isPolice(player)) {
            return;
        }
        if (!chargeOrWarn(player, price)) {
            return;
        }

        ItemStack reward = switch (slot) {
            case 10 -> itemManager.createJerrycan("GASOLINE", 25.0, 25.0);
            case 11 -> itemManager.createJerrycan("DIESEL", 25.0, 25.0);
            case 12 -> itemManager.createJerrycan("AVIATION_JET", 25.0, 25.0);
            case 13 -> itemManager.createPaintSprayGun(0xD32F2F);
            case 14 -> itemManager.createPaintBucket(0x1976D2);
            case 15 -> itemManager.createRepairKit();
            case 16 -> itemManager.createFireExtinguisher();
            case 17 -> itemManager.createWheelClamp();
            default -> null;
        };
        if (reward != null) {
            VehicleItemManager.giveItemOrDrop(player, reward);
            player.playSound(player.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.9f, 1.2f);
            if (price > 0.0) {
                player.sendMessage(MM.deserialize("<green>✔ Purchased item for <gold>" + economy.format(price) + "</gold>."));
            }
        }
    }

    private boolean chargeOrWarn(Player player, double amount) {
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

    // =========================================================================
    // 7. SHARED DRIVERS, MECHANIC WORKSHOP & RENTAL SHOP GUIs
    // =========================================================================

    public void openSharedDriversMenu(Player player, OwnedVehicle ov) {
        List<UUID> drivers = new ArrayList<>(ov.getSharedDrivers());
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.SHARED_DRIVERS, ov.getVehicleUuid(), ov.getGarageName(), null, 0, drivers, List.of()
        );
        Inventory inv = Bukkit.createInventory(holder, 54, noItalic(
                "<dark_gray>👥 Shared Drivers: <gold><vname>",
                Placeholder.unparsed("vname", ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId())
        ));
        int slot = 0;
        for (UUID uid : drivers) {
            if (slot >= 45) break;
            var off = Bukkit.getOfflinePlayer(uid);
            String name = off.getName() != null ? off.getName() : uid.toString().substring(0, 8);
            inv.setItem(slot++, makePlayerHead(uid, "<green>" + name, List.of(
                    "<gray>Allowed to drive & lock this vehicle",
                    "<red>Click <gray>to remove driver access"
            )));
        }
        inv.setItem(45, makeButton(Material.ARROW, "<yellow>⬅ Back", List.of("<gray>Return to Tuning Menu")));
        inv.setItem(49, makeButton(Material.EMERALD, "<green>➕ Add Online Player", List.of("<gray>Pick an online player to share this vehicle with")));
        player.openInventory(inv);
    }

    public void openAddSharedDriverMenu(Player player, OwnedVehicle ov) {
        List<UUID> candidates = new ArrayList<>();
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (online.getUniqueId().equals(ov.getOwnerUuid())) continue;
            if (ov.isSharedDriver(online.getUniqueId())) continue;
            candidates.add(online.getUniqueId());
        }
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.ADD_SHARED_DRIVER, ov.getVehicleUuid(), ov.getGarageName(), null, 0, candidates, List.of()
        );
        Inventory inv = Bukkit.createInventory(holder, 54, noItalic("<dark_gray>➕ Add Shared Driver"));
        int slot = 0;
        for (UUID uid : candidates) {
            if (slot >= 45) break;
            Player online = Bukkit.getPlayer(uid);
            String name = online != null ? online.getName() : uid.toString().substring(0, 8);
            inv.setItem(slot++, makePlayerHead(uid, "<aqua>" + name, List.of("<yellow>Click <gray>to allow driving this vehicle")));
        }
        inv.setItem(45, makeButton(Material.ARROW, "<yellow>⬅ Back to Shared Drivers", List.of("<gray>Return")));
        player.openInventory(inv);
    }

    private void handleSharedDriversClick(Player player, CityMenuHolder holder, int slot) {
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(holder.targetVehicleUuid()).orElse(null);
        if (ov == null) {
            player.closeInventory();
            return;
        }
        if (slot == 45) {
            openUpgradeTuningMenu(player, ov);
            return;
        }
        if (slot == 49) {
            openAddSharedDriverMenu(player, ov);
            return;
        }
        if (slot < holder.slotVehicles().size()) {
            UUID targetUid = holder.slotVehicles().get(slot);
            if (ov.removeSharedDriver(targetUid)) {
                vehicleManager.saveOwnedVehicle(ov);
                player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 0.8f);
                var off = Bukkit.getOfflinePlayer(targetUid);
                player.sendMessage(MM.deserialize("<yellow>Removed <white>" + (off.getName() != null ? off.getName() : targetUid) + "</white> from shared drivers."));
            }
            openSharedDriversMenu(player, ov);
        }
    }

    private void handleAddSharedDriverClick(Player player, CityMenuHolder holder, int slot) {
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
                player.sendMessage(MM.deserialize("<green>✔ Added <gold>" + name + "</gold> as a shared driver on <white>" + ov.getLicensePlate() + "</white>!"));
                if (target != null) {
                    target.sendMessage(MM.deserialize("<green>🔑 <gold>" + player.getName() + "</gold> shared their vehicle (<white>" + ov.getLicensePlate() + "</white>) with you!"));
                }
            }
            openSharedDriversMenu(player, ov);
        }
    }

    public void openMechanicWorkshop(Player player, ActiveVehicle nearby) {
        FileConfiguration cfg = configSupplier.get();
        UUID targetUuid = nearby != null ? nearby.getVehicleUuid() : null;
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.MECHANIC_WORKSHOP, targetUuid, null, null, 0, List.of(), List.of()
        );
        Inventory inv = Bukkit.createInventory(holder, 36, noItalic("<dark_gray>🔧 Mechanic Workshop"));

        boolean guiCraft = cfg.getBoolean("mechanic.allow-gui-crafting", false);
        double craftRepairCost = cfg.getDouble("mechanic.craft-repair-kit-cost", 120.0);
        double craftSprayCost = cfg.getDouble("mechanic.craft-spray-gun-cost", 180.0);
        double serviceCost = cfg.getDouble("mechanic.service-cost", 150.0);
        double upgradeDiscount = cfg.getDouble("mechanic.upgrade-cost-multiplier", 0.85);

        if (guiCraft) {
            inv.setItem(0, makeButton(Material.ANVIL,
                    "<green>🛠 Craft Repair Kit", List.of("<gray>Cost: <gold>" + economy.format(craftRepairCost), "<yellow>Click to craft")));
            inv.setItem(1, makeButton(Material.BRUSH,
                    "<aqua>🎨 Craft Paint Spray Gun", List.of("<gray>Cost: <gold>" + economy.format(craftSprayCost), "<yellow>Click to craft")));
        } else {
            inv.setItem(0, makeButton(Material.CRAFTING_TABLE,
                    "<gold>⚙ Minetorio Crafting",
                    List.of("<gray>Repair Kits, Tire Kits, Jump-Starters,", "<gray>Body Panels & Engine Parts are crafted", "<gray>in <yellow>Minetorio</yellow> assemblers!")));
        }

        if (nearby != null) {
            OwnedVehicle ov = nearby.getOwnedVehicle();
            VehicleTemplate tpl = nearby.getTemplate();
            VehicleStatSpec s = tpl.stats();
            inv.setItem(4, makeButton(Material.SPYGLASS,
                    "<aqua>Diagnostics: <white>" + ov.getLicensePlate(),
                    List.of(com.cityvehicles.repair.RepairManager.formatDiagnostics(ov),
                            "<gray>Overall HP: <white>" + Math.round(ov.getCurrentHealth()) + "/" + Math.round(s.maxHealth()))));
            inv.setItem(10, makeButton(Material.PISTON,
                    String.format("<gold>⚙ Repair Engine (%.0f%%)", ov.getEngineHealth()),
                    List.of("<gray>Quote: <gold>" + economy.format(serviceCost * 0.40), "<yellow>Click to send invoice")));
            inv.setItem(11, makeButton(Material.IRON_INGOT,
                    String.format("<aqua>🔩 Repair Body (%.0f%%)", ov.getBodyHealth()),
                    List.of("<gray>Quote: <gold>" + economy.format(serviceCost * 0.35), "<yellow>Click to send invoice")));
            inv.setItem(12, makeButton(Material.BLACK_CONCRETE,
                    String.format("<white>🛞 Replace Tires (%.0f%%)", ov.getTireHealth()),
                    List.of("<gray>Quote: <gold>" + economy.format(serviceCost * 0.25), "<yellow>Click to send invoice")));
            inv.setItem(13, makeButton(Material.COPPER_INGOT,
                    String.format("<yellow>⚡ Charge Battery (%.0f%%)", ov.getBatteryHealth()),
                    List.of("<gray>Quote: <gold>" + economy.format(serviceCost * 0.20), "<yellow>Click to send invoice")));
            inv.setItem(14, makeButton(Material.GOLDEN_APPLE,
                    "<green>❤ Full Overhaul (<white>" + ov.getLicensePlate() + "<green>)",
                    List.of("<gray>Restores all 4 subsystems to 100%", "<gray>Quote: <gold>" + economy.format(serviceCost))));
            inv.setItem(20, makeButton(Material.PISTON,
                    "<aqua>⚡ Install Engine Upgrade",
                    List.of("<gray>Quote: <gold>" + economy.format(s.maxSpeedUpgradeCost() * upgradeDiscount))));
            inv.setItem(21, makeButton(Material.BLAST_FURNACE,
                    "<gold>🔥 Install Turbo / Accel",
                    List.of("<gray>Quote: <gold>" + economy.format(s.accelerationUpgradeCost() * upgradeDiscount))));
            inv.setItem(22, makeButton(Material.COMPASS,
                    "<green>🛞 Install Brakes / Steering",
                    List.of("<gray>Quote: <gold>" + economy.format(s.turningUpgradeCost() * upgradeDiscount))));
        } else {
            inv.setItem(13, makeButton(Material.BARRIER, "<red>No Nearby Vehicle",
                    List.of("<gray>Stand within 6 blocks of a customer vehicle to diagnose/service it.")));
        }
        player.openInventory(inv);
    }

    private void handleMechanicClick(Player player, CityMenuHolder holder, int slot) {
        if (!CityPermissions.isMechanic(player)) return;
        FileConfiguration cfg = configSupplier.get();
        boolean guiCraft = cfg.getBoolean("mechanic.allow-gui-crafting", false);
        double discount = cfg.getDouble("mechanic.upgrade-cost-multiplier", 0.85);
        double serviceCost = cfg.getDouble("mechanic.service-cost", 150.0);
        if (guiCraft && slot == 0) {
            if (!chargeOrWarn(player, cfg.getDouble("mechanic.craft-repair-kit-cost", 120.0))) return;
            VehicleItemManager.giveItemOrDrop(player, itemManager.createRepairKit());
            player.playSound(player.getLocation(), Sound.BLOCK_ANVIL_USE, 0.8f, 1.3f);
            player.sendMessage(MM.deserialize("<green>✔ Crafted a Repair Kit!"));
            return;
        }
        if (guiCraft && slot == 1) {
            if (!chargeOrWarn(player, cfg.getDouble("mechanic.craft-spray-gun-cost", 180.0))) return;
            VehicleItemManager.giveItemOrDrop(player, itemManager.createPaintSprayGun(0xD32F2F));
            player.playSound(player.getLocation(), Sound.BLOCK_SMITHING_TABLE_USE, 0.8f, 1.3f);
            player.sendMessage(MM.deserialize("<green>✔ Crafted a Paint Spray Gun!"));
            return;
        }
        if (holder.targetVehicleUuid() == null || mechanicInvoiceManager == null) return;
        ActiveVehicle target = vehicleManager.getActiveVehicle(holder.targetVehicleUuid()).orElse(null);
        if (target == null) return;
        VehicleStatSpec s = target.getTemplate().stats();
        MechanicInvoiceManager.ServiceType svc = switch (slot) {
            case 10 -> MechanicInvoiceManager.ServiceType.REPAIR_ENGINE;
            case 11 -> MechanicInvoiceManager.ServiceType.REPAIR_BODY;
            case 12 -> MechanicInvoiceManager.ServiceType.REPAIR_TIRES;
            case 13 -> MechanicInvoiceManager.ServiceType.REPAIR_BATTERY;
            case 14 -> MechanicInvoiceManager.ServiceType.REPAIR;
            case 20 -> MechanicInvoiceManager.ServiceType.SPEED;
            case 21 -> MechanicInvoiceManager.ServiceType.ACCELERATION;
            case 22 -> MechanicInvoiceManager.ServiceType.HANDLING;
            default -> null;
        };
        if (svc == null) return;
        double price = switch (svc) {
            case REPAIR_ENGINE -> serviceCost * 0.40;
            case REPAIR_BODY -> serviceCost * 0.35;
            case REPAIR_TIRES -> serviceCost * 0.25;
            case REPAIR_BATTERY -> serviceCost * 0.20;
            case REPAIR -> serviceCost;
            case SPEED -> s.maxSpeedUpgradeCost() * discount;
            case ACCELERATION -> s.accelerationUpgradeCost() * discount;
            case HANDLING -> s.turningUpgradeCost() * discount;
        };
        mechanicInvoiceManager.sendQuote(player, target, svc, Math.round(price * 100.0) / 100.0);
    }

    /** Pure testable condition-based sell-back refund: base*ratio*(0.4 + 0.6*hpRatio) + upgradeValue*0.4. */
    public static double computeConditionSellRefund(double basePrice, double refundRatio, double currentHp, double maxHp, double upgradeBonusValue) {
        double hpRatio = maxHp > 0.0 ? Math.max(0.0, Math.min(1.0, currentHp / maxHp)) : 1.0;
        double conditionFactor = 0.4 + 0.6 * hpRatio;
        double raw = Math.max(0.0, basePrice) * Math.max(0.0, Math.min(1.0, refundRatio)) * conditionFactor
                + Math.max(0.0, upgradeBonusValue) * 0.4;
        return Math.round(raw * 100.0) / 100.0;
    }

    private static ItemStack makeFiller() {
        return makeButton(Material.GRAY_STAINED_GLASS_PANE, " ", List.of());
    }

    private static void fillRange(Inventory inv, int fromInclusive, int toInclusive) {
        ItemStack pane = makeFiller();
        for (int i = fromInclusive; i <= toInclusive; i++) {
            inv.setItem(i, pane);
        }
    }

    private static ItemStack makePlayerHead(UUID ownerUuid, String nameMini, List<String> loreMini) {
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

    private static ItemStack makeButton(Material material, String nameMini, List<String> loreMini) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(noItalic(nameMini));
            meta.lore(loreMini.stream().map(GuiManager::noItalic).toList());
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static Component noItalic(String mini) {
        return MM.deserialize(mini).decoration(TextDecoration.ITALIC, false);
    }

    private static Component noItalic(String mini, TagResolver resolver) {
        return MM.deserialize(mini, resolver).decoration(TextDecoration.ITALIC, false);
    }
}
