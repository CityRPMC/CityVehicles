package com.cityvehicles.gui;

import com.cityvehicles.agreement.AgreementManager;
import com.cityvehicles.audit.AuditLog;
import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.economy.MechanicInvoiceManager;
import com.cityvehicles.enforcement.EnforcementManager;
import com.cityvehicles.enforcement.TicketManager;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.interaction.RadioManager;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.RimDesign;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.render.BlockColorPalette;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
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
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Paginated 3D Chest GUI system for Garages, Dealership Showroom, Vehicle Dashboard,
 * Upgrades & Rims & Paint Tuning, Fuel & Utility Shop, and Player Handbook.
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
        MECHANIC_WORKSHOP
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
        openGarageMenu(player, garage, 0);
    }

    public void openGarageMenu(Player player, Garage garage, int page) {
        List<UUID> allVehicles = new ArrayList<>(garage.getVehicleUuids());
        int totalPages = Math.max(1, (int) Math.ceil((double) allVehicles.size() / GARAGE_PAGE_SIZE));
        int safePage = Math.max(0, Math.min(page, totalPages - 1));
        int fromIdx = safePage * GARAGE_PAGE_SIZE;
        int toIdx = Math.min(allVehicles.size(), fromIdx + GARAGE_PAGE_SIZE);
        List<UUID> pageVehicles = allVehicles.subList(fromIdx, toIdx);

        CityMenuHolder holder = new CityMenuHolder(
                MenuType.GARAGE_LIST, null, garage.getName(), null, safePage, new ArrayList<>(pageVehicles), List.of()
        );
        String cleanGarageName = VehicleTemplate.cleanDisplayName(garage.getDisplayName(), garage.getName());
        Inventory inv = Bukkit.createInventory(holder, 54, noItalic(
                "<dark_gray>🚘 <gname> <gray>(Page " + (safePage + 1) + "/" + totalPages + ")",
                Placeholder.unparsed("gname", cleanGarageName)
        ));

        int slot = 0;
        for (UUID vUuid : pageVehicles) {
            OwnedVehicle ov = vehicleManager.getOwnedVehicle(vUuid).orElse(null);
            if (ov == null) continue;
            VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);
            boolean isActive = vehicleManager.getActiveVehicle(vUuid).isPresent();

            List<Component> lore = new ArrayList<>();
            lore.add(noItalic("<gray>Model: <white><model>", Placeholder.unparsed("model", tpl != null ? tpl.displayName() : ov.getTemplateId())));
            lore.add(noItalic("<gray>Plate: <yellow><plate>", Placeholder.unparsed("plate", ov.getLicensePlate() != null ? ov.getLicensePlate() : "N/A")));
            if (ov.getPaintRgb() >= 0) {
                String hex = String.format("#%06X", ov.getPaintRgb() & 0xFFFFFF);
                lore.add(noItalic("<gray>Paint: <color:" + hex + ">███ " + hex));
            } else {
                lore.add(noItalic("<gray>Paint: <white>Factory Original"));
            }
            lore.add(noItalic(String.format("<gray>Fuel: <gold>%.1fL <dark_gray>| <gray>HP: <red>%.0f", ov.getCurrentFuel(), ov.getCurrentHealth())));
            if (ov.isImpounded()) {
                lore.add(noItalic("<red>⚠ IMPOUNDED: <white><reason>",
                        Placeholder.unparsed("reason", ov.getImpoundReason() != null ? ov.getImpoundReason() : "Police Impound")));
                long nowMs = System.currentTimeMillis();
                FileConfiguration cfg = configSupplier.get();
                double baseFee = cfg.getDouble("impound.release-fee", 500.0);
                double dailyFee = cfg.getDouble("impound.daily-storage-fee", 100.0);
                double fee = VehicleManager.computeImpoundReleaseFee(ov, baseFee, dailyFee, nowMs);
                if (nowMs < ov.getImpoundHoldUntilMs()) {
                    lore.add(noItalic("<gold>⏳ Hold until: <white>" + AgreementManager.formatTimeRemaining(ov.getImpoundHoldUntilMs(), nowMs) + " left"));
                } else if (fee > 0.0 && (player.getUniqueId().equals(ov.getOwnerUuid()) || CityPermissions.isAdmin(player))) {
                    lore.add(noItalic("<yellow>Left-Click <gray>to pay <gold>" + economy.format(fee) + "</gold> release fee"));
                }
            } else if (isActive) {
                lore.add(noItalic("<green>● Active in World" + (ov.isPersistentSpawn() ? " (Parked)" : "")));
                lore.add(noItalic("<yellow>Left-Click <gray>to Store in Garage"));
            } else {
                lore.add(noItalic("<yellow>Left-Click <gray>to Spawn at your location"));
            }
            if (agreementManager != null) {
                var agOpt = agreementManager.getActiveForVehicle(ov.getVehicleUuid());
                if (agOpt.isPresent()) {
                    var ag = agOpt.get();
                    lore.add(noItalic("<aqua>📄 Contract: <white>" + ag.type.name() + " #" + ag.shortId()
                            + (ag.endsAt > 0L ? " (" + AgreementManager.formatTimeRemaining(ag.endsAt, System.currentTimeMillis()) + ")" : "")));
                }
            }
            if (!ov.getSharedDrivers().isEmpty()) {
                lore.add(noItalic("<light_purple>👥 Shared Drivers: <white>" + ov.getSharedDrivers().size()));
            }
            lore.add(noItalic("<aqua>Right-Click <gray>for Upgrades, Rims, Paint & Sharing"));

            ItemStack icon = itemManager.createVehicleDisplayIcon(
                    tpl,
                    ov.getPaintRgb(),
                    "<gold><vname>",
                    Placeholder.unparsed("vname", ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId()),
                    lore
            );
            inv.setItem(slot++, icon);
        }

        if (safePage > 0) {
            inv.setItem(45, makeButton(Material.ARROW, "<yellow>⬅ Previous Page", List.of("<gray>Go to page " + safePage)));
        }
        List<Garage> accessible = vehicleManager.getAccessibleGarages(player.getUniqueId());
        if (accessible.size() > 1) {
            inv.setItem(47, makeButton(Material.ENDER_CHEST, "<aqua>🏘 Switch Garage (" + accessible.size() + ")",
                    List.of("<gray>Current: <white>" + cleanGarageName, "<yellow>Click <gray>to cycle accessible garages")));
        }
        if (player.hasPermission(CityPermissions.DEALERSHIP)) {
            inv.setItem(48, makeButton(Material.EMERALD, "<green>🛒 Vehicle Dealership", List.of("<gray>Browse & purchase 3D vehicles")));
        }
        inv.setItem(49, makeButton(Material.KNOWLEDGE_BOOK, "<aqua>📘 CityVehicles Handbook", List.of("<gray>Controls, drifting, rims, painting & garages")));
        if (player.hasPermission(CityPermissions.FUEL)) {
            inv.setItem(50, makeButton(Material.BLAZE_POWDER, "<gold>⛽ Fuel & Utility Shop", List.of("<gray>Buy Jerrycans, Spray Guns & Repair Kits")));
        }
        if (safePage + 1 < totalPages) {
            inv.setItem(53, makeButton(Material.ARROW, "<yellow>➡ Next Page", List.of("<gray>Go to page " + (safePage + 2))));
        }

        player.openInventory(inv);
    }

    // =========================================================================
    // 2. PAGINATED 3D DEALERSHIP SHOP WITH CATEGORY FILTERS
    // =========================================================================

    public void openDealershipShop(Player player) {
        openDealershipShop(player, "ALL", 0);
    }

    public void openDealershipShop(Player player, String categoryFilter, int page) {
        if (!player.hasPermission(CityPermissions.DEALERSHIP) && !CityPermissions.isAdmin(player)) {
            player.sendMessage(MM.deserialize("<red>You do not have permission to open the Dealership."));
            return;
        }
        String filter = (categoryFilter == null || categoryFilter.isBlank()) ? "ALL" : categoryFilter.toUpperCase();

        List<VehicleTemplate> filtered = vehicleManager.getAllTemplates().stream()
                .filter(tpl -> tpl.buyPrice() > 0.0 || CityPermissions.isAdmin(player))
                .filter(tpl -> matchesDealershipTab(tpl.category(), filter))
                .sorted(Comparator.comparing(VehicleTemplate::displayName, String.CASE_INSENSITIVE_ORDER))
                .toList();

        int totalPages = Math.max(1, (int) Math.ceil((double) filtered.size() / DEALERSHIP_PAGE_SIZE));
        int safePage = Math.max(0, Math.min(page, totalPages - 1));
        int fromIdx = safePage * DEALERSHIP_PAGE_SIZE;
        int toIdx = Math.min(filtered.size(), fromIdx + DEALERSHIP_PAGE_SIZE);
        List<VehicleTemplate> pageItems = filtered.subList(fromIdx, toIdx);
        List<String> slotTemplates = pageItems.stream().map(VehicleTemplate::id).toList();

        CityMenuHolder holder = new CityMenuHolder(
                MenuType.DEALERSHIP_SHOP, null, null, filter, safePage, List.of(), slotTemplates
        );
        boolean guiBuyEnabled = configSupplier.get().getBoolean("dealership.gui-buying-enabled", false);
        Inventory inv = Bukkit.createInventory(holder, 54, noItalic(
                (guiBuyEnabled ? "<dark_gray>🛒 Dealership: <aqua>" : "<dark_gray>📘 Vehicle Catalog: <aqua>")
                        + filter + " <gray>(" + (safePage + 1) + "/" + totalPages + ")"
        ));

        // Top row: Category filter tabs (0..6) + Player Balance (8)
        inv.setItem(0, makeTabButton(Material.NETHER_STAR, "ALL", "All Vehicles", filter));
        inv.setItem(1, makeTabButton(Material.MINECART, "CAR", "Cars & Trucks", filter));
        inv.setItem(2, makeTabButton(Material.SADDLE, "BIKE", "Motorcycles & Bikes", filter));
        inv.setItem(3, makeTabButton(Material.FEATHER, "PLANE", "Airplanes", filter));
        inv.setItem(4, makeTabButton(Material.PHANTOM_MEMBRANE, "HELICOPTER", "Helicopters", filter));
        inv.setItem(5, makeTabButton(Material.OAK_BOAT, "WATER", "Boats & Submarines", filter));
        inv.setItem(6, makeTabButton(Material.IRON_BLOCK, "HEAVY", "Tanks & Heavy Equipment", filter));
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
                    -1, // Display factory texture in showroom by default (or previewRgb if untextured)
                    "<gold><name>",
                    Placeholder.unparsed("name", tpl.displayName()),
                    lore
            ));
        }

        if (safePage > 0) {
            inv.setItem(45, makeButton(Material.ARROW, "<yellow>⬅ Previous Page", List.of("<gray>Page " + safePage)));
        }
        inv.setItem(49, makeButton(Material.ENDER_CHEST, "<aqua>🚘 Back to My Garage", List.of("<gray>Return to your Personal Garage")));
        if (safePage + 1 < totalPages) {
            inv.setItem(53, makeButton(Material.ARROW, "<yellow>➡ Next Page", List.of("<gray>Page " + (safePage + 2))));
        }

        player.openInventory(inv);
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
        if (CityPermissions.isPolice(player)) {
            inv.setItem(23, makeButton(Material.REDSTONE_TORCH,
                    ov.isSirensEnabled() ? "<red>🚨 Emergency Sirens: ON" : "<gray>🚨 Emergency Sirens: OFF",
                    List.of("<yellow>Click <gray>to toggle police sirens")));
        }
        inv.setItem(24, makeButton(Material.TRIPWIRE_HOOK, "<aqua>🔑 Claim Remote Keyfob",
                List.of("<gray>Get a physical remote lock/unlock keyfob")));
        inv.setItem(25, makeButton(ov.isPersistentSpawn() ? Material.LODESTONE : Material.COMPASS,
                ov.isPersistentSpawn() ? "<green>📍 Persistent Parking: ON" : "<gray>📍 Persistent Parking: OFF",
                List.of("<gray>When ON, this car stays parked in the world across restarts")));
        inv.setItem(26, makeButton(Material.BARRIER, "<red>⬇ Store Vehicle in Garage",
                List.of("<gray>Despawn vehicle safely back into your garage")));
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

        player.openInventory(inv);
    }

    // =========================================================================
    // 4. UPGRADES, RIMS, PAINT & SELL MENU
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
                "<gray>Restores 100% HP, clears water stall & fills fuel tank",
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

        inv.setItem(10, makeButton(Material.MINECART, "<aqua>1. Driving, Gearbox, Horn & Drifting", List.of(
                "<gray>• <yellow>W / S</yellow>: Accelerate & Brake / Reverse",
                "<gray>• <yellow>A / D</yellow>: Steer (Bikes lean into turns!)",
                "<gray>• <yellow>Sprint (Ctrl)</yellow> or <yellow>/cv horn</yellow>: Honk Horn",
                "<gray>• <yellow>Spacebar (Hold)</yellow>: Handbrake Drift with tire smoke",
                "<gray>• <yellow>Heli / Plane / Sub</yellow>: Space = Ascend, Sprint = Descend",
                "<gray>• <yellow>Tank Gunner</yellow>: Space = Fire Turret Cannon"
        )));

        inv.setItem(12, makeButton(Material.IRON_DOOR, "<gold>2. Doors, Hood, Trunk & Dashboard", List.of(
                "<gray>• <yellow>Right-Click Vehicle</yellow>: Enter available seat",
                "<gray>• <yellow>Right-Click Front Hood</yellow>: Inspect / service engine",
                "<gray>• <yellow>Right-Click Rear Trunk</yellow>: Open cargo storage",
                "<gray>• <yellow>Shift + Right-Click</yellow>: Open Vehicle Dashboard",
                "<gray>  (Locks, headlights, radio, persistent parking & tuning)"
        )));

        inv.setItem(14, makeButton(Material.CHEST, "<green>3. Personal & Shared Garages", List.of(
                "<gray>• <yellow>/vehicles</yellow> or <yellow>/garage</yellow>: Open Garage",
                "<gray>• <yellow>/garage create <name></yellow>: Create shared garage",
                "<gray>• <yellow>/garage share <player> [member|manager]</yellow>",
                "<gray>• <yellow>/garage unshare <player></yellow> & <yellow>/garage members</yellow>"
        )));

        inv.setItem(16, makeButton(Material.LEATHER_HORSE_ARMOR, "<light_purple>4. Custom RGB Paint, Rims & Recovery", List.of(
                "<gray>• <yellow>/cv paint <#RRGGBB|reset></yellow>: Custom RGB paintjob",
                "<gray>• <yellow>Spray Gun / Bucket</yellow>: Left-click air to cycle swatches",
                "<gray>• <yellow>Garage Tuning</yellow>: Upgrade engine & swap 3D Wheel Rims",
                "<gray>• <yellow>/cv recover</yellow>: Roadside tow recovery",
                "<gray>• <yellow>/cv hitch</yellow> & <yellow>/cv unhitch</yellow>: Tow vehicles"
        )));

        inv.setItem(29, makeButton(Material.ENDER_CHEST, "<green>🚘 Open My Garage (/garage)", List.of("<yellow>Click to open your Personal Garage")));
        inv.setItem(31, makeButton(Material.EMERALD, "<gold>🛒 Open Dealership (/cv shop)", List.of("<yellow>Click to browse 3D vehicles")));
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
            case GARAGE_LIST -> handleGarageClick(player, holder, slot, event.isRightClick());
            case VEHICLE_DASHBOARD -> handleDashboardClick(player, holder, slot);
            case UPGRADE_TUNING -> handleUpgradeClick(player, holder, slot, event.getClick());
            case DEALERSHIP_SHOP -> handleDealershipClick(player, holder, slot, event.isRightClick());
            case FUEL_SHOP -> handleFuelShopClick(player, slot);
            case VEHICLE_GUIDE -> handleGuideClick(player, slot);
            case SHARED_DRIVERS -> handleSharedDriversClick(player, holder, slot);
            case ADD_SHARED_DRIVER -> handleAddSharedDriverClick(player, holder, slot);
            case MECHANIC_WORKSHOP -> handleMechanicClick(player, holder, slot);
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

    private void handleGarageClick(Player player, CityMenuHolder holder, int slot, boolean rightClick) {
        Garage g = vehicleManager.getGarage(holder.garageName())
                .orElseGet(() -> vehicleManager.getOrCreatePersonalGarage(player.getUniqueId(), player.getUniqueId().toString()));

        if (slot == 45 && holder.page() > 0) {
            openGarageMenu(player, g, holder.page() - 1);
            return;
        }
        if (slot == 53) {
            openGarageMenu(player, g, holder.page() + 1);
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
                openGarageMenu(player, next, 0);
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

        if (rightClick) {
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

        if (vehicleManager.getActiveVehicle(vUuid).isPresent()) {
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
                        openGarageMenu(player, g, holder.page());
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
                if (!CityPermissions.isPolice(player)) return;
                ov.setSirensEnabled(!ov.isSirensEnabled());
                vehicleManager.saveOwnedVehicle(ov);
                openVehicleDashboard(player, active);
            }
            case 24 -> {
                if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.LOCK)) {
                    player.sendMessage(MM.deserialize("<red>Only the vehicle owner or authorized members can claim a Keyfob."));
                    return;
                }
                player.getInventory().addItem(itemManager.createKeyfob(ov.getVehicleUuid(), ov.getCustomName(), ov.getKeyGeneration()));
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

        switch (slot) {
            case 10 -> {
                if (CityPermissions.isTitleLocked(ov) && !CityPermissions.hasVehicleAccess(player, ov, vehicleManager.getGarage(ov.getGarageName()).orElse(null), GaragePermission.UPGRADE)) {
                    player.sendMessage(MM.deserialize("<red>" + CityPermissions.describeTitleLock(ov)));
                    return;
                }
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
                ov.setCurrentHealth(s.maxHealth());
                ov.setCurrentFuel(ov.getEffectiveFuelTankLiters(tpl));
                ov.setBroken(false);
                vehicleManager.getActiveVehicle(ov.getVehicleUuid()).ifPresent(av -> {
                    av.setWaterStalled(false);
                    av.setEngineOnFire(false);
                });
                player.playSound(player.getLocation(), Sound.BLOCK_SMITHING_TABLE_USE, 1.0f, 1.1f);
            }
            case 18 -> {
                ov.setPaintRgb(-1);
                vehicleManager.getActiveVehicle(ov.getVehicleUuid())
                        .ifPresent(av -> vehicleManager.getRenderer().applyPaintColor(av, -1));
                player.playSound(player.getLocation(), Sound.ITEM_BUCKET_EMPTY, 1.0f, 1.2f);
            }
            case 27 -> {
                Garage g = vehicleManager.getGarage(ov.getGarageName())
                        .orElseGet(() -> vehicleManager.getOrCreatePersonalGarage(player.getUniqueId(), player.getUniqueId().toString()));
                openGarageMenu(player, g);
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
                    vehicleManager.getActiveVehicle(ov.getVehicleUuid())
                            .ifPresent(av -> vehicleManager.getRenderer().applyPaintColor(av, newColor));
                    player.playSound(player.getLocation(), Sound.ITEM_BRUSH_BRUSHING_GENERIC, 1.0f, 1.2f);
                }
            }
        }
        vehicleManager.saveOwnedVehicle(ov);
        openUpgradeTuningMenu(player, ov);
    }

    private void handleDealershipClick(Player player, CityMenuHolder holder, int slot, boolean isRightClick) {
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
            openDealershipShop(player, nextFilter, 0);
            return;
        }
        if (slot == 45 && holder.page() > 0) {
            openDealershipShop(player, holder.filterKey(), holder.page() - 1);
            return;
        }
        if (slot == 53) {
            openDealershipShop(player, holder.filterKey(), holder.page() + 1);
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
            player.getInventory().addItem(reward);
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
            player.getInventory().addItem(itemManager.createRepairKit());
            player.playSound(player.getLocation(), Sound.BLOCK_ANVIL_USE, 0.8f, 1.3f);
            player.sendMessage(MM.deserialize("<green>✔ Crafted a Repair Kit!"));
            return;
        }
        if (guiCraft && slot == 1) {
            if (!chargeOrWarn(player, cfg.getDouble("mechanic.craft-spray-gun-cost", 180.0))) return;
            player.getInventory().addItem(itemManager.createPaintSprayGun(0xD32F2F));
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
