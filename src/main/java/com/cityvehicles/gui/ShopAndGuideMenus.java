package com.cityvehicles.gui;

import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.economy.MechanicInvoiceManager;
import com.cityvehicles.gui.GuiManager.CityMenuHolder;
import com.cityvehicles.gui.GuiManager.MenuType;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.prefs.PlayerPrefsManager;
import com.cityvehicles.repair.RepairManager;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * Dealership Catalog, Admin Fuel & Utility Shop, Interactive Handbook, and Mechanic Workshop GUIs
 * extracted cleanly from {@link GuiManager} with strict slot → action tables.
 */
final class ShopAndGuideMenus {

    private static final int DEALERSHIP_PAGE_SIZE = 36;

    private final GuiManager gui;
    private final VehicleManager vehicleManager;
    private final VehicleItemManager itemManager;
    private final EconomyBridge economy;
    private final Supplier<FileConfiguration> configSupplier;

    ShopAndGuideMenus(
            GuiManager gui,
            VehicleManager vehicleManager,
            VehicleItemManager itemManager,
            EconomyBridge economy,
            Supplier<FileConfiguration> configSupplier
    ) {
        this.gui = gui;
        this.vehicleManager = vehicleManager;
        this.itemManager = itemManager;
        this.economy = economy;
        this.configSupplier = configSupplier;
    }

    // =========================================================================
    // 1. DEALERSHIP / VEHICLE CATALOG
    // =========================================================================

    void openDealershipShop(Player player, String categoryFilter, String sortMode, String searchQuery, int page) {
        if (!player.hasPermission(CityPermissions.DEALERSHIP) && !CityPermissions.isAdmin(player)) {
            player.sendMessage(GuiManager.mm("<red>You do not have permission to open the Dealership."));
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

        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.DEALERSHIP_SHOP, null, null, filter + "|" + sort + "|" + query, safePage, List.of(), slotTemplates, actions
        );
        boolean guiBuyEnabled = configSupplier.get().getBoolean("dealership.gui-buying-enabled", false);
        String searchBadge = query.isEmpty() ? "" : " <yellow>[" + query + "]";
        Inventory inv = Bukkit.createInventory(holder, 54, GuiManager.noItalic(
                (guiBuyEnabled ? "<dark_gray>🛒 Dealership: <aqua>" : "<dark_gray>📘 Vehicle Catalog: <aqua>")
                        + filter + searchBadge + " <gray>(" + (safePage + 1) + "/" + totalPages + ")"
        ));

        bindTab(inv, actions, 0, Material.NETHER_STAR, "ALL", "All Vehicles", filter, player, sort, query);
        bindTab(inv, actions, 1, Material.MINECART, "CAR", "Cars & Trucks", filter, player, sort, query);
        bindTab(inv, actions, 2, Material.SADDLE, "BIKE", "Motorcycles & Bikes", filter, player, sort, query);
        bindTab(inv, actions, 3, Material.FEATHER, "PLANE", "Airplanes", filter, player, sort, query);
        bindTab(inv, actions, 4, Material.PHANTOM_MEMBRANE, "HELICOPTER", "Helicopters", filter, player, sort, query);
        bindTab(inv, actions, 5, Material.OAK_BOAT, "WATER", "Boats & Submarines", filter, player, sort, query);
        bindTab(inv, actions, 6, Material.IRON_BLOCK, "HEAVY", "Tanks & Heavy Equipment", filter, player, sort, query);
        inv.setItem(7, GuiManager.makeFiller());
        inv.setItem(8, GuiManager.makeButton(guiBuyEnabled ? Material.GOLD_INGOT : Material.CRAFTING_TABLE,
                guiBuyEnabled ? "<gold>💰 Your Balance: <green>" + economy.format(economy.getBalance(player))
                        : "<gold>⚙ Crafted via Minetorio",
                List.of(guiBuyEnabled ? "<gray>Click any unlocked vehicle below to purchase"
                        : "<gray>Right-Click any model for a free 60s Test Drive!")));

        if (pageItems.isEmpty()) {
            GuiManager.bind(inv, actions, 22,
                    GuiManager.makeButton(Material.SPYGLASS, "<yellow>No Vehicles Found", List.of(
                            query.isEmpty() ? "<gray>No models match the selected category." : "<gray>No matches for: <white>" + query,
                            "<aqua>Click <gray>to reset category & search")),
                    () -> {
                        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.0f);
                        openDealershipShop(player, "ALL", sort, "", 0);
                    });
        } else {
            int slot = 9;
            for (VehicleTemplate tpl : pageItems) {
                boolean canBuyPerm = CityPermissions.canBuyVehicle(player, tpl);
                String topSpeedMph = PlayerPrefsManager.formatSpeed(tpl.stats().baseMaxSpeedKmh(), PlayerPrefsManager.SpeedUnit.MPH);

                List<Component> lore = new ArrayList<>();
                lore.add(GuiManager.noItalic("<gray>Category: <aqua>" + tpl.category().name()));
                lore.add(GuiManager.noItalic(String.format("<gray>Top Speed: <white>%s <dark_gray>| <gray>Seats: <white>%d",
                        topSpeedMph, tpl.seats().size())));
                lore.add(GuiManager.noItalic(String.format("<gray>Fuel Tank: <white>%.0fL (%s) <dark_gray>| <gray>Trunk: <white>%d slots",
                        tpl.stats().baseFuelTankLiters(), tpl.stats().fuelTypeId(), tpl.trunkSlots())));
                if (guiBuyEnabled) {
                    lore.add(GuiManager.noItalic("<gray>Price: <green>" + economy.format(tpl.buyPrice())));
                    if (!canBuyPerm) {
                        String needed = tpl.requiredRoleGroup() != null
                                ? CityPermissions.roleNodeFor("buy", tpl.requiredRoleGroup())
                                : CityPermissions.nodeFor("buy", tpl.id());
                        lore.add(GuiManager.noItalic("<red>🔒 Requires permission: <gray>" + needed));
                    } else {
                        lore.add(GuiManager.noItalic("<yellow>Left-Click <gray>to buy into your Personal Garage!"));
                        lore.add(GuiManager.noItalic("<light_purple>Right-Click <gray>for a free 60s Test Drive!"));
                    }
                } else {
                    lore.add(GuiManager.noItalic("<aqua>⚙ Obtained by crafting via <yellow>Minetorio"));
                    lore.add(GuiManager.noItalic("<gray>Or buy from player showrooms (<white>/v forsale</white>)"));
                    lore.add(GuiManager.noItalic("<light_purple>Right-Click <gray>for a free 60s Test Drive!"));
                }

                ItemStack icon = itemManager.createVehicleDisplayIcon(
                        tpl, -1, "<gold><name>", Placeholder.unparsed("name", tpl.displayName()), lore
                );
                GuiManager.bind(inv, actions, slot++, icon,
                        (p, clickType) -> handleTemplateClick(p, tpl, clickType.isRightClick()));
            }
        }

        GuiManager.fillRange(inv, 45, 53);
        if (safePage > 0) {
            GuiManager.bind(inv, actions, 45,
                    GuiManager.makeButton(Material.ARROW, "<yellow>⬅ Previous Page", List.of("<gray>Page " + safePage)),
                    () -> {
                        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.1f);
                        openDealershipShop(player, filter, sort, query, safePage - 1);
                    });
        }
        GuiManager.bind(inv, actions, 47,
                GuiManager.makeButton(Material.COMPARATOR, "<gold>⇅ Sort: <white>" + sort, List.of(
                        "<gray>Modes: NAME · SPEED · PRICE · SEATS",
                        "<yellow>Click <gray>to cycle sort order")),
                () -> {
                    player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.2f);
                    openDealershipShop(player, filter, nextDealershipSort(sort), query, 0);
                });
        GuiManager.bind(inv, actions, 49,
                GuiManager.makeButton(Material.ENDER_CHEST, "<aqua>🚘 Back to My Garage", List.of("<gray>Return to your Personal Garage")),
                () -> gui.openGarageMenu(player, vehicleManager.getOrCreatePersonalGarage(player.getUniqueId())));
        List<String> searchLore = query.isEmpty()
                ? List.of("<gray>Left-Click <gray>to type a search in chat", "<gray>Or run <yellow>/v shop <name></yellow>")
                : List.of("<gray>Current: <white>" + query + " <dark_gray>(" + filtered.size() + " matches)",
                "<yellow>Left-Click <gray>for a new search",
                "<red>Right-Click <gray>to clear search");
        GuiManager.bind(inv, actions, 51,
                GuiManager.makeButton(Material.SPYGLASS,
                        query.isEmpty() ? "<aqua>🔍 Search Vehicles" : "<yellow>🔍 Search: <white>" + query,
                        searchLore),
                (p, clickType) -> {
                    if (clickType.isRightClick() && !query.isEmpty()) {
                        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 0.9f);
                        openDealershipShop(p, filter, sort, "", 0);
                    } else {
                        gui.promptDealershipSearch(p, filter, sort, query);
                    }
                });
        GuiManager.bind(inv, actions, 52,
                GuiManager.makeButton(Material.BARRIER, "<red>✖ Close", List.of("<gray>Close menu")),
                player::closeInventory);
        if (safePage + 1 < totalPages) {
            GuiManager.bind(inv, actions, 53,
                    GuiManager.makeButton(Material.ARROW, "<yellow>➡ Next Page", List.of("<gray>Page " + (safePage + 2))),
                    () -> {
                        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.1f);
                        openDealershipShop(player, filter, sort, query, safePage + 1);
                    });
        }

        player.openInventory(inv);
    }

    private void bindTab(
            Inventory inv,
            Map<Integer, BiConsumer<Player, ClickType>> actions,
            int slot,
            Material mat,
            String key,
            String label,
            String activeTab,
            Player player,
            String sort,
            String query
    ) {
        GuiManager.bind(inv, actions, slot, makeTabButton(mat, key, label, activeTab), () -> {
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.15f);
            openDealershipShop(player, key, sort, query, 0);
        });
    }

    private void handleTemplateClick(Player player, VehicleTemplate tpl, boolean isRightClick) {
        if (!CityPermissions.canBuyVehicle(player, tpl)) {
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1.0f, 1.0f);
            player.sendMessage(GuiManager.mm("<red>🔒 You do not have permission (<gray>"
                    + CityPermissions.nodeFor("buy", tpl.id()) + "<red>) to access this vehicle."));
            return;
        }

        if (isRightClick) {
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
            player.sendMessage(GuiManager.mm("<light_purple>🏁 Started a <white>60s test drive</white> of <gold><name></gold>! Exit or wait to return.",
                    Placeholder.unparsed("name", tpl.displayName())));
            return;
        }

        if (!configSupplier.get().getBoolean("dealership.gui-buying-enabled", false)) {
            player.sendMessage(GuiManager.mm(
                    "<aqua>⚙ Vehicles are crafted via <yellow>Minetorio</yellow>! Right-Click for a free 60s test drive, or buy from player showrooms (<yellow>/v forsale</yellow>) and CityCorp ChestShops."));
            return;
        }
        int garageLimit = CityPermissions.resolveGarageVehicleLimit(player, configSupplier.get().getInt("limits.default-garage-vehicles", 10));
        long ownedCount = vehicleManager.countOwnedVehicles(player.getUniqueId());
        if (ownedCount >= garageLimit) {
            player.sendMessage(GuiManager.mm("<red>Garage full (<yellow>" + ownedCount + "/" + garageLimit + "</yellow>). Sell a vehicle or expand your garage limit."));
            return;
        }

        double taxRate = configSupplier.get().getDouble("integrations.citytaxes.sales-tax-percent", 0.0);
        double tax = CityTaxesBridge.calculateSalesTax(tpl.buyPrice(), taxRate);
        double totalPrice = tpl.buyPrice() + tax;
        if (!gui.chargeOrWarn(player, totalPrice)) return;
        CityTaxesBridge taxesBridge = gui.getTaxesBridge();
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
        player.sendMessage(GuiManager.mm("<green>✔ Purchased <gold><name></gold> for <green>"
                        + economy.format(totalPrice) + "</green>" + taxNote + "! Open <yellow>/garage</yellow> to spawn it.",
                Placeholder.unparsed("name", tpl.displayName())));
    }

    static List<VehicleTemplate> filterAndSortTemplates(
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
        return GuiManager.makeButton(mat, prefix + label, List.of(selected ? "<green>Currently viewing" : "<yellow>Click to filter"));
    }

    // =========================================================================
    // 2. ADMIN FUEL & AUTOMOTIVE UTILITY SHOP (unified Gasoline fleet)
    // =========================================================================

    void openFuelAndUtilityShop(Player player) {
        if (!CityPermissions.isAdmin(player)) {
            player.sendMessage(GuiManager.mm("<red>The Fuel & Utility Shop is admin-only. Buy fuel from <yellow>Gas Pumps</yellow> or craft <yellow>Minetorio Gasoline</yellow>!"));
            return;
        }
        FileConfiguration cfg = configSupplier.get();
        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        CityMenuHolder holder = new CityMenuHolder(MenuType.FUEL_SHOP, null, null, null, 0, List.of(), List.of(), actions);
        Inventory inv = Bukkit.createInventory(holder, 27, GuiManager.noItalic("<dark_gray>⛽ Admin Fuel & Utility Shop"));
        GuiManager.fillRange(inv, 0, 26);

        double gasPrice = cfg.getDouble("economy.jerrycan-gasoline-price", 90.0);
        double sprayPrice = cfg.getDouble("economy.spray-gun-price", 350.0);
        double bucketPrice = cfg.getDouble("economy.paint-bucket-price", 200.0);
        double repairPrice = cfg.getDouble("economy.repair-kit-price", 250.0);
        double extPrice = cfg.getDouble("economy.extinguisher-price", 120.0);

        bindShopItem(inv, actions, 11, player, Material.BLAZE_POWDER,
                "<gold>⛽ 25L Gasoline Jerrycan",
                List.of("<gray>Full 25.0L portable fuel can (unified fleet fuel)", "<gray>Price: <green>" + economy.format(gasPrice), "<yellow>Click to claim"),
                gasPrice, false, () -> itemManager.createJerrycan("GASOLINE", 25.0, 25.0));
        bindShopItem(inv, actions, 12, player, Material.LEATHER_HORSE_ARMOR,
                "<aqua>🎨 Automotive Paint Spray Gun",
                List.of("<gray>Spray-paint unlocked vehicles in real time", "<gray>Price: <green>" + economy.format(sprayPrice), "<yellow>Click to claim"),
                sprayPrice, true, () -> itemManager.createPaintSprayGun(0xD32F2F));
        bindShopItem(inv, actions, 13, player, Material.LEATHER_CHESTPLATE,
                "<gold>🪣 Automotive Paint Bucket",
                List.of("<gray>Instant full-body color coat", "<gray>Price: <green>" + economy.format(bucketPrice), "<yellow>Click to claim"),
                bucketPrice, true, () -> itemManager.createPaintBucket(0x1976D2));
        bindShopItem(inv, actions, 14, player, Material.IRON_INGOT,
                "<green>🔧 Mechanic's Engine Repair Kit",
                List.of("<gray>Repairs engine HP & water stalls", "<gray>Price: <green>" + economy.format(repairPrice), "<yellow>Click to claim"),
                repairPrice, false, itemManager::createRepairKit);
        bindShopItem(inv, actions, 15, player, Material.RED_CANDLE,
                "<red>🧯 CO2 Fire Extinguisher",
                List.of("<gray>Extinguishes critical engine fires", "<gray>Price: <green>" + economy.format(extPrice), "<yellow>Click to claim"),
                extPrice, false, itemManager::createFireExtinguisher);

        GuiManager.bind(inv, actions, 18,
                GuiManager.makeButton(Material.ARROW, "<yellow>⬅ Back to Garage", List.of("<gray>Return to your Personal Garage")),
                () -> gui.openGarageMenu(player, vehicleManager.getOrCreatePersonalGarage(player.getUniqueId())));
        GuiManager.bind(inv, actions, 26,
                GuiManager.makeButton(Material.BARRIER, "<red>✖ Close", List.of("<gray>Close menu")),
                player::closeInventory);
        player.openInventory(inv);
    }

    private void bindShopItem(
            Inventory inv,
            Map<Integer, BiConsumer<Player, ClickType>> actions,
            int slot,
            Player player,
            Material mat,
            String name,
            List<String> lore,
            double price,
            boolean requireArtist,
            Supplier<ItemStack> itemFactory
    ) {
        GuiManager.bind(inv, actions, slot, GuiManager.makeButton(mat, name, lore), () -> {
            if (requireArtist && !CityPermissions.canPaintVehicle(player)) {
                MessageService.sendOrFallback(gui.getMessageService(), player, "artist-required",
                        Map.of(), "<red>🎨 Only players with <gray>cityvehicles.artist</gray> can repaint vehicles.");
                return;
            }
            if (!gui.chargeOrWarn(player, price)) return;
            ItemStack reward = itemFactory.get();
            if (reward != null) {
                VehicleItemManager.giveItemOrDrop(player, reward);
                player.playSound(player.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.9f, 1.2f);
                if (price > 0.0) {
                    player.sendMessage(GuiManager.mm("<green>✔ Purchased item for <gold>" + economy.format(price) + "</gold>."));
                }
            }
        });
    }

    // =========================================================================
    // 3. INTERACTIVE HANDBOOK (/v guide)
    // =========================================================================

    void openGuideMenu(Player player) {
        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        CityMenuHolder holder = new CityMenuHolder(MenuType.VEHICLE_GUIDE, null, null, null, 0, List.of(), List.of(), actions);
        Inventory inv = Bukkit.createInventory(holder, 36, GuiManager.noItalic("<dark_gray>📘 CityVehicles — Handbook"));
        GuiManager.fillRange(inv, 0, 35);

        inv.setItem(10, GuiManager.makeButton(Material.MINECART, "<aqua>1. Driving, Cruise Control & Prefs", List.of(
                "<gray>• <yellow>W / S</yellow>: Accelerate & Brake / Reverse (Descend in Air)",
                "<gray>• <yellow>A / D</yellow>: Steer (Bikes, boats & planes bank!)",
                "<gray>• <yellow>/v cruise [mph|off]</yellow>: Cruise / speed limiter",
                "<gray>• <yellow>/v prefs</yellow>: HUD (Full/Compact/Min/Off), Hints, Fuel, Audio",
                "<gray>• <yellow>Spacebar</yellow>: Drift / Heli & Plane Climb",
                "<gray>• <yellow>/v radio</yellow> | <yellow>/v signal <left|right|hazard|off></yellow>"
        )));

        inv.setItem(12, GuiManager.makeButton(Material.IRON_DOOR, "<gold>2. Hood, Repairs, Trunk & Dashboard", List.of(
                "<gray>• <yellow>Right-Click Hood</yellow> / <yellow>/v hood</yellow>: Open engine bay",
                "<gray>• <yellow>/v diagnose</yellow>: 4-part health & odometer (mi)",
                "<gray>• <yellow>Right-Click Rear Trunk</yellow>: Persistent cargo storage",
                "<gray>• <yellow>Shift + Right-Click</yellow>: Vehicle Dashboard",
                "<gray>• <yellow>Gas Pumps / EV Chargers</yellow>: Refuel within 5 blocks"
        )));

        inv.setItem(14, GuiManager.makeButton(Material.CHEST, "<green>3. Garages, Tickets, Transfers & Plates", List.of(
                "<gray>• <yellow>/garage</yellow>: Search, filter, sort, locate & store cars",
                "<gray>• <yellow>/v tickets</yellow>: Tickets & Fines GUI (pay / waive)",
                "<gray>• <yellow>/v transfers</yellow>: Active rentals & pending offers",
                "<gray>• <yellow>/v transfer</yellow> | <yellow>/v temptransfer <player> <time></yellow>",
                "<gray>• <yellow>/v forsale <price></yellow>: Park-to-sell showroom sign",
                "<gray>• <yellow>/v plates [player]</yellow>: Hoverable plate directory"
        )));

        inv.setItem(16, GuiManager.makeButton(Material.NETHER_STAR, "<light_purple>4. Paint, 11 VIP FX Wraps & Towing", List.of(
                "<gray>• <yellow>/v paint <#RRGGBB|reset></yellow>: Artist RGB paintjob",
                "<gray>• <yellow>/v fx [wrap|none]</yellow>: Open Wrap Picker (11 animated FX)",
                "<gray>• <yellow>/v shop [search]</yellow>: Catalog & 60s test drives",
                "<gray>• <yellow>/v recover</yellow>: Roadside tow recovery",
                "<gray>• <yellow>/v load</yellow> / <yellow>/v unload</yellow> (<yellow>hitch</yellow>/<yellow>unhitch</yellow>)"
        )));

        GuiManager.bind(inv, actions, 27,
                GuiManager.makeButton(Material.CLOCK, "<light_purple>⚙ Driver Preferences", List.of("<yellow>Click to customize HUD, Hints & Audio")),
                () -> gui.openPrefsMenu(player));
        GuiManager.bind(inv, actions, 29,
                GuiManager.makeButton(Material.ENDER_CHEST, "<green>🚘 Open My Garage (/garage)", List.of("<yellow>Click to open your Personal Garage")),
                () -> gui.openGarageMenu(player, vehicleManager.getOrCreatePersonalGarage(player.getUniqueId())));
        GuiManager.bind(inv, actions, 31,
                GuiManager.makeButton(Material.EMERALD, "<gold>🛒 Open Dealership (/v shop)", List.of("<yellow>Click to browse 3D vehicles")),
                () -> gui.openDealershipShop(player));
        if (CityPermissions.isAdmin(player)) {
            GuiManager.bind(inv, actions, 33,
                    GuiManager.makeButton(Material.BLAZE_POWDER, "<aqua>⛽ Admin Fuel & Tool Shop (/fuel)", List.of("<yellow>Admin-only utility shop")),
                    () -> openFuelAndUtilityShop(player));
        }
        GuiManager.bind(inv, actions, 35,
                GuiManager.makeButton(Material.BARRIER, "<red>✖ Close", List.of("<gray>Close menu")),
                player::closeInventory);

        player.openInventory(inv);
    }

    // =========================================================================
    // 4. MECHANIC WORKSHOP (/v mechanic)
    // =========================================================================

    void openMechanicWorkshop(Player player, ActiveVehicle nearby) {
        FileConfiguration cfg = configSupplier.get();
        UUID targetUuid = nearby != null ? nearby.getVehicleUuid() : null;
        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.MECHANIC_WORKSHOP, targetUuid, null, null, 0, List.of(), List.of(), actions
        );
        Inventory inv = Bukkit.createInventory(holder, 36, GuiManager.noItalic("<dark_gray>🔧 Mechanic Workshop"));
        GuiManager.fillRange(inv, 0, 35);

        boolean guiCraft = cfg.getBoolean("mechanic.allow-gui-crafting", false);
        double craftRepairCost = cfg.getDouble("mechanic.craft-repair-kit-cost", 120.0);
        double craftSprayCost = cfg.getDouble("mechanic.craft-spray-gun-cost", 180.0);
        double upgradeDiscount = cfg.getDouble("mechanic.upgrade-cost-multiplier", 0.85);

        if (guiCraft) {
            GuiManager.bind(inv, actions, 0,
                    GuiManager.makeButton(Material.ANVIL, "<green>🛠 Craft Repair Kit",
                            List.of("<gray>Cost: <gold>" + economy.format(craftRepairCost), "<yellow>Click to craft")),
                    () -> {
                        if (!CityPermissions.isMechanic(player)) return;
                        if (!gui.chargeOrWarn(player, cfg.getDouble("mechanic.craft-repair-kit-cost", 120.0))) return;
                        VehicleItemManager.giveItemOrDrop(player, itemManager.createRepairKit());
                        player.playSound(player.getLocation(), Sound.BLOCK_ANVIL_USE, 0.8f, 1.3f);
                        player.sendMessage(GuiManager.mm("<green>✔ Crafted a Repair Kit!"));
                    });
            GuiManager.bind(inv, actions, 1,
                    GuiManager.makeButton(Material.BRUSH, "<aqua>🎨 Craft Paint Spray Gun",
                            List.of("<gray>Cost: <gold>" + economy.format(craftSprayCost), "<yellow>Click to craft")),
                    () -> {
                        if (!CityPermissions.isMechanic(player)) return;
                        if (!gui.chargeOrWarn(player, cfg.getDouble("mechanic.craft-spray-gun-cost", 180.0))) return;
                        VehicleItemManager.giveItemOrDrop(player, itemManager.createPaintSprayGun(0xD32F2F));
                        player.playSound(player.getLocation(), Sound.BLOCK_SMITHING_TABLE_USE, 0.8f, 1.3f);
                        player.sendMessage(GuiManager.mm("<green>✔ Crafted a Paint Spray Gun!"));
                    });
        } else {
            inv.setItem(0, GuiManager.makeButton(Material.CRAFTING_TABLE,
                    "<gold>⚙ Minetorio Crafting",
                    List.of("<gray>Spare Parts & Advanced Spare Parts", "<gray>are crafted in <yellow>Minetorio</yellow> assemblers!")));
        }

        if (nearby != null) {
            OwnedVehicle ov = nearby.getOwnedVehicle();
            VehicleTemplate tpl = nearby.getTemplate();
            VehicleStatSpec s = tpl.stats();
            boolean isMech = CityPermissions.isMechanic(player);
            var engCost = RepairManager.computeRepairCost(ov, tpl, RepairManager.RepairTarget.ENGINE, isMech);
            var bodyCost = RepairManager.computeRepairCost(ov, tpl, RepairManager.RepairTarget.BODY, isMech);
            var tireCost = RepairManager.computeRepairCost(ov, tpl, RepairManager.RepairTarget.TIRES, isMech);
            var batCost = RepairManager.computeRepairCost(ov, tpl, RepairManager.RepairTarget.BATTERY, isMech);
            var fullCost = RepairManager.computeRepairCost(ov, tpl, RepairManager.RepairTarget.DYNAMIC_FULL, isMech);
            inv.setItem(4, GuiManager.makeButton(Material.SPYGLASS,
                    "<aqua>Diagnostics: <white>" + ov.getLicensePlate(),
                    List.of(RepairManager.formatDiagnostics(ov),
                            "<gray>Overall HP: <white>" + Math.round(ov.getCurrentHealth()) + "/" + Math.round(s.maxHealth()),
                            isMech ? "<aqua>Mechanic Bonus: 2× speed · -25% parts" : "<gray>Use Minetorio Spare Parts to repair")));

            bindRepairSlot(inv, actions, 10, player, targetUuid, Material.PISTON,
                    String.format("<gold>⚙ Repair Engine (%.0f%%)", ov.getEngineHealth()),
                    List.of("<gray>Requires: <gold>" + engCost.format(), "<yellow>Click to start timed repair"),
                    RepairManager.RepairTarget.ENGINE);
            bindRepairSlot(inv, actions, 11, player, targetUuid, Material.IRON_INGOT,
                    String.format("<aqua>🔩 Repair Body (%.0f%%)", ov.getBodyHealth()),
                    List.of("<gray>Requires: <gold>" + bodyCost.format(), "<yellow>Click to start timed repair"),
                    RepairManager.RepairTarget.BODY);
            bindRepairSlot(inv, actions, 12, player, targetUuid, Material.BLACK_CONCRETE,
                    String.format("<white>🛞 Replace Tires (%.0f%%)", ov.getTireHealth()),
                    List.of("<gray>Requires: <gold>" + tireCost.format(), "<yellow>Click to start timed repair"),
                    RepairManager.RepairTarget.TIRES);
            bindRepairSlot(inv, actions, 13, player, targetUuid, Material.COPPER_INGOT,
                    String.format("<yellow>⚡ Charge Battery (%.0f%%)", ov.getBatteryHealth()),
                    List.of("<gray>Requires: <gold>" + batCost.format(), "<yellow>Click to start timed repair"),
                    RepairManager.RepairTarget.BATTERY);
            bindRepairSlot(inv, actions, 14, player, targetUuid, Material.GOLDEN_APPLE,
                    "<green>❤ Full Overhaul (<white>" + ov.getLicensePlate() + "<green>)",
                    List.of("<gray>Restores all 4 subsystems to 100%", "<gray>Requires: <gold>" + fullCost.format(), "<yellow>Click to start timed repair"),
                    RepairManager.RepairTarget.DYNAMIC_FULL);

            bindUpgradeQuoteSlot(inv, actions, 20, player, targetUuid, Material.PISTON,
                    "<aqua>⚡ Install Engine Upgrade",
                    List.of("<gray>Quote: <gold>" + economy.format(s.maxSpeedUpgradeCost() * upgradeDiscount)),
                    MechanicInvoiceManager.ServiceType.SPEED, s.maxSpeedUpgradeCost() * upgradeDiscount);
            bindUpgradeQuoteSlot(inv, actions, 21, player, targetUuid, Material.BLAST_FURNACE,
                    "<gold>🔥 Install Turbo / Accel",
                    List.of("<gray>Quote: <gold>" + economy.format(s.accelerationUpgradeCost() * upgradeDiscount)),
                    MechanicInvoiceManager.ServiceType.ACCELERATION, s.accelerationUpgradeCost() * upgradeDiscount);
            bindUpgradeQuoteSlot(inv, actions, 22, player, targetUuid, Material.COMPASS,
                    "<green>🛞 Install Brakes / Steering",
                    List.of("<gray>Quote: <gold>" + economy.format(s.turningUpgradeCost() * upgradeDiscount)),
                    MechanicInvoiceManager.ServiceType.HANDLING, s.turningUpgradeCost() * upgradeDiscount);
        } else {
            inv.setItem(13, GuiManager.makeButton(Material.BARRIER, "<red>No Nearby Vehicle",
                    List.of("<gray>Stand within 6 blocks of a customer vehicle to diagnose/service it.")));
        }

        GuiManager.bind(inv, actions, 27,
                GuiManager.makeButton(Material.ARROW, "<yellow>⬅ Back to Garage", List.of("<gray>Return to your Personal Garage")),
                () -> gui.openGarageMenu(player, vehicleManager.getOrCreatePersonalGarage(player.getUniqueId())));
        GuiManager.bind(inv, actions, 35,
                GuiManager.makeButton(Material.BARRIER, "<red>✖ Close", List.of("<gray>Close menu")),
                player::closeInventory);
        player.openInventory(inv);
    }

    private void bindRepairSlot(
            Inventory inv,
            Map<Integer, BiConsumer<Player, ClickType>> actions,
            int slot,
            Player player,
            UUID targetUuid,
            Material mat,
            String name,
            List<String> lore,
            RepairManager.RepairTarget repairTarget
    ) {
        GuiManager.bind(inv, actions, slot, GuiManager.makeButton(mat, name, lore), () -> {
            if (!CityPermissions.isMechanic(player)) return;
            ActiveVehicle target = vehicleManager.getActiveVehicle(targetUuid).orElse(null);
            if (target == null) return;
            var rm = gui.getRepairManager();
            if (rm != null) {
                var garage = vehicleManager.getGarage(target.getOwnedVehicle().getGarageName()).orElse(null);
                player.closeInventory();
                rm.startDynamicRepair(player, target, garage, repairTarget);
            }
        });
    }

    private void bindUpgradeQuoteSlot(
            Inventory inv,
            Map<Integer, BiConsumer<Player, ClickType>> actions,
            int slot,
            Player player,
            UUID targetUuid,
            Material mat,
            String name,
            List<String> lore,
            MechanicInvoiceManager.ServiceType svc,
            double price
    ) {
        GuiManager.bind(inv, actions, slot, GuiManager.makeButton(mat, name, lore), () -> {
            if (!CityPermissions.isMechanic(player)) return;
            ActiveVehicle target = vehicleManager.getActiveVehicle(targetUuid).orElse(null);
            MechanicInvoiceManager mechanicInvoiceManager = gui.getMechanicInvoiceManager();
            if (target == null || mechanicInvoiceManager == null) return;
            mechanicInvoiceManager.sendQuote(player, target, svc, Math.round(price * 100.0) / 100.0);
        });
    }
}
