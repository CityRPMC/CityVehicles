package com.cityvehicles.gui;

import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.economy.MechanicInvoiceManager;
import com.cityvehicles.gui.GuiManager.CityMenuHolder;
import com.cityvehicles.gui.GuiManager.MenuType;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.permission.CityPermissions;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Dealership Catalog, Fuel & Utility Shop, Interactive Handbook, and Mechanic Workshop GUIs
 * extracted cleanly from {@link GuiManager}.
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

        CityMenuHolder holder = new CityMenuHolder(
                MenuType.DEALERSHIP_SHOP, null, null, filter + "|" + sort + "|" + query, safePage, List.of(), slotTemplates
        );
        boolean guiBuyEnabled = configSupplier.get().getBoolean("dealership.gui-buying-enabled", false);
        String searchBadge = query.isEmpty() ? "" : " <yellow>[" + query + "]";
        Inventory inv = Bukkit.createInventory(holder, 54, GuiManager.noItalic(
                (guiBuyEnabled ? "<dark_gray>🛒 Dealership: <aqua>" : "<dark_gray>📘 Vehicle Catalog: <aqua>")
                        + filter + searchBadge + " <gray>(" + (safePage + 1) + "/" + totalPages + ")"
        ));

        inv.setItem(0, makeTabButton(Material.NETHER_STAR, "ALL", "All Vehicles", filter));
        inv.setItem(1, makeTabButton(Material.MINECART, "CAR", "Cars & Trucks", filter));
        inv.setItem(2, makeTabButton(Material.SADDLE, "BIKE", "Motorcycles & Bikes", filter));
        inv.setItem(3, makeTabButton(Material.FEATHER, "PLANE", "Airplanes", filter));
        inv.setItem(4, makeTabButton(Material.PHANTOM_MEMBRANE, "HELICOPTER", "Helicopters", filter));
        inv.setItem(5, makeTabButton(Material.OAK_BOAT, "WATER", "Boats & Submarines", filter));
        inv.setItem(6, makeTabButton(Material.IRON_BLOCK, "HEAVY", "Tanks & Heavy Equipment", filter));
        inv.setItem(7, GuiManager.makeFiller());
        inv.setItem(8, GuiManager.makeButton(guiBuyEnabled ? Material.GOLD_INGOT : Material.CRAFTING_TABLE,
                guiBuyEnabled ? "<gold>💰 Your Balance: <green>" + economy.format(economy.getBalance(player))
                        : "<gold>⚙ Crafted via Minetorio",
                List.of(guiBuyEnabled ? "<gray>Click any unlocked vehicle below to purchase"
                        : "<gray>Right-Click any model for a free 60s Test Drive!")));

        int slot = 9;
        for (VehicleTemplate tpl : pageItems) {
            boolean canBuyPerm = CityPermissions.canBuyVehicle(player, tpl);

            List<Component> lore = new ArrayList<>();
            lore.add(GuiManager.noItalic("<gray>Category: <aqua>" + tpl.category().name()));
            lore.add(GuiManager.noItalic(String.format("<gray>Top Speed: <white>%.0f km/h <dark_gray>| <gray>Seats: <white>%d",
                    tpl.stats().baseMaxSpeedKmh(), tpl.seats().size())));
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
                lore.add(GuiManager.noItalic("<light_purple>Right-Click <gray>for a free 60s Test Drive!"));
            }

            inv.setItem(slot++, itemManager.createVehicleDisplayIcon(
                    tpl, -1, "<gold><name>", Placeholder.unparsed("name", tpl.displayName()), lore
            ));
        }

        GuiManager.fillRange(inv, 45, 53);
        if (safePage > 0) {
            inv.setItem(45, GuiManager.makeButton(Material.ARROW, "<yellow>⬅ Previous Page", List.of("<gray>Page " + safePage)));
        }
        inv.setItem(47, GuiManager.makeButton(Material.COMPARATOR, "<gold>⇅ Sort: <white>" + sort, List.of(
                "<gray>Modes: NAME · SPEED · PRICE · SEATS",
                "<yellow>Click <gray>to cycle sort order")));
        inv.setItem(49, GuiManager.makeButton(Material.ENDER_CHEST, "<aqua>🚘 Back to My Garage", List.of("<gray>Return to your Personal Garage")));
        if (!query.isEmpty()) {
            inv.setItem(51, GuiManager.makeButton(Material.SPYGLASS, "<yellow>🔍 Search: <white>" + query, List.of(
                    "<gray>Matches: <white>" + filtered.size(),
                    "<red>Click <gray>to clear search")));
        } else {
            inv.setItem(51, GuiManager.makeButton(Material.SPYGLASS, "<aqua>🔍 Search Vehicles", List.of(
                    "<gray>Use <yellow>/v shop <name></yellow> to search",
                    "<gray>by name, id, or category!")));
        }
        if (safePage + 1 < totalPages) {
            inv.setItem(53, GuiManager.makeButton(Material.ARROW, "<yellow>➡ Next Page", List.of("<gray>Page " + (safePage + 2))));
        }

        player.openInventory(inv);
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

    void handleDealershipClick(Player player, CityMenuHolder holder, int slot, boolean isRightClick) {
        String[] parts = (holder.filterKey() != null ? holder.filterKey() : "ALL|NAME|").split("\\|", 3);
        String tab = parts.length > 0 && !parts[0].isEmpty() ? parts[0] : "ALL";
        String sort = parts.length > 1 ? normalizeDealershipSort(parts[1]) : "NAME";
        String query = parts.length > 2 ? parts[2] : "";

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
                player.sendMessage(GuiManager.mm("<aqua>🔍 Search vehicles anytime with <yellow>/v shop <name></yellow>."));
            }
            return;
        }
        if (slot == 53) {
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.1f);
            openDealershipShop(player, tab, sort, query, holder.page() + 1);
            return;
        }
        if (slot == 49) {
            Garage g = vehicleManager.getOrCreatePersonalGarage(player.getUniqueId());
            gui.openGarageMenu(player, g);
            return;
        }

        int listIdx = slot - 9;
        if (listIdx < 0 || listIdx >= holder.slotTemplates().size()) return;
        String tplId = holder.slotTemplates().get(listIdx);
        VehicleTemplate tpl = vehicleManager.getTemplate(tplId).orElse(null);
        if (tpl == null) return;

        if (!CityPermissions.canBuyVehicle(player, tpl)) {
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1.0f, 1.0f);
            player.sendMessage(GuiManager.mm("<red>🔒 You do not have permission (<gray>"
                    + CityPermissions.nodeFor("buy", tpl.id()) + "<red>) to buy this vehicle."));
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
            player.sendMessage(GuiManager.mm("<aqua>⚙ Vehicles are crafted via <yellow>Minetorio</yellow>! Right-Click for a free 60s test drive, or buy from another player with <yellow>/v sell</yellow> / <yellow>/v contract</yellow>."));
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

    void openFuelAndUtilityShop(Player player) {
        if (!CityPermissions.isAdmin(player)) {
            player.sendMessage(GuiManager.mm("<red>The Fuel & Utility Shop is admin-only. Buy fuel from <yellow>Gas Pumps</yellow> or craft <yellow>Minetorio Gasoline</yellow>!"));
            return;
        }
        FileConfiguration cfg = configSupplier.get();
        CityMenuHolder holder = new CityMenuHolder(MenuType.FUEL_SHOP, null, null, null, 0, List.of(), List.of());
        Inventory inv = Bukkit.createInventory(holder, 27, GuiManager.noItalic("<dark_gray>⛽ Fuel & Automotive Utility Shop"));
        GuiManager.fillRange(inv, 0, 26);

        double gasPrice = cfg.getDouble("economy.jerrycan-gasoline-price", 90.0);
        double dieselPrice = cfg.getDouble("economy.jerrycan-diesel-price", 85.0);
        double jetPrice = cfg.getDouble("economy.jerrycan-jet-price", 150.0);
        double sprayPrice = cfg.getDouble("economy.spray-gun-price", 350.0);
        double bucketPrice = cfg.getDouble("economy.paint-bucket-price", 200.0);
        double repairPrice = cfg.getDouble("economy.repair-kit-price", 250.0);
        double extPrice = cfg.getDouble("economy.extinguisher-price", 120.0);

        inv.setItem(10, GuiManager.makeButton(Material.BLAZE_POWDER, "<gold>⛽ 25L Unleaded Gasoline Jerrycan",
                List.of("<gray>Full 25.0L portable gasoline can", "<gray>Price: <green>" + economy.format(gasPrice), "<yellow>Click to buy")));
        inv.setItem(11, GuiManager.makeButton(Material.BLAZE_POWDER, "<yellow>⛽ 25L Heavy-Duty Diesel Jerrycan",
                List.of("<gray>Full 25.0L diesel can for trucks & tanks", "<gray>Price: <green>" + economy.format(dieselPrice), "<yellow>Click to buy")));
        inv.setItem(12, GuiManager.makeButton(Material.BLAZE_POWDER, "<aqua>⛽ 25L Aviation Jet-A1 Jerrycan",
                List.of("<gray>Full 25.0L aviation fuel for planes & helis", "<gray>Price: <green>" + economy.format(jetPrice), "<yellow>Click to buy")));
        inv.setItem(13, GuiManager.makeButton(Material.LEATHER_HORSE_ARMOR, "<aqua>🎨 Automotive Paint Spray Gun",
                List.of("<gray>Spray-paint owned vehicles in real time", "<gray>Price: <green>" + economy.format(sprayPrice), "<yellow>Click to buy")));
        inv.setItem(14, GuiManager.makeButton(Material.LEATHER_CHESTPLATE, "<gold>🪣 Automotive Paint Bucket",
                List.of("<gray>Instant full-body color coat", "<gray>Price: <green>" + economy.format(bucketPrice), "<yellow>Click to buy")));
        inv.setItem(15, GuiManager.makeButton(Material.IRON_INGOT, "<green>🔧 Mechanic's Engine Repair Kit",
                List.of("<gray>Repairs engine HP & water stalls", "<gray>Price: <green>" + economy.format(repairPrice), "<yellow>Click to buy")));
        inv.setItem(16, GuiManager.makeButton(Material.RED_CANDLE, "<red>🧯 CO2 Fire Extinguisher",
                List.of("<gray>Extinguishes critical engine fires", "<gray>Price: <green>" + economy.format(extPrice), "<yellow>Click to buy")));

        if (CityPermissions.isPolice(player)) {
            inv.setItem(17, GuiManager.makeButton(Material.HEAVY_WEIGHTED_PRESSURE_PLATE, "<gold>🚓 Police Wheel Clamp",
                    List.of("<gray>Immobilizes illegally parked vehicles", "<yellow>Click to claim (Police Only)")));
        }

        player.openInventory(inv);
    }

    void handleFuelShopClick(Player player, int slot) {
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

        if ((slot == 13 || slot == 14) && !CityPermissions.canPaintVehicle(player)) {
            com.cityvehicles.message.MessageService.sendOrFallback(gui.getMessageService(), player, "artist-required",
                    java.util.Map.of(), "<red>🎨 Only players with <gray>cityvehicles.artist</gray> can repaint vehicles.");
            return;
        }
        if (slot == 17 && !CityPermissions.isPolice(player)) return;
        if (!gui.chargeOrWarn(player, price)) return;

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
                player.sendMessage(GuiManager.mm("<green>✔ Purchased item for <gold>" + economy.format(price) + "</gold>."));
            }
        }
    }

    void openGuideMenu(Player player) {
        CityMenuHolder holder = new CityMenuHolder(MenuType.VEHICLE_GUIDE, null, null, null, 0, List.of(), List.of());
        Inventory inv = Bukkit.createInventory(holder, 36, GuiManager.noItalic("<dark_gray>📘 CityVehicles — Handbook"));
        GuiManager.fillRange(inv, 0, 35);

        inv.setItem(10, GuiManager.makeButton(Material.MINECART, "<aqua>1. Driving, Cruise Control & Prefs", List.of(
                "<gray>• <yellow>W / S</yellow>: Accelerate & Brake / Reverse",
                "<gray>• <yellow>A / D</yellow>: Steer (Bikes, boats & planes bank!)",
                "<gray>• <yellow>/v cruise [speed|off]</yellow>: Cruise / limiter",
                "<gray>• <yellow>/v prefs</yellow>: km/h ↔ mph, HUD mode, Radio mute",
                "<gray>• <yellow>Spacebar</yellow>: Drift / Heli & Plane Climb",
                "<gray>• <yellow>/v radio</yellow> | <yellow>/v signal <left|right|hazard|off></yellow>"
        )));

        inv.setItem(12, GuiManager.makeButton(Material.IRON_DOOR, "<gold>2. Hood, Repairs, Trunk & Dashboard", List.of(
                "<gray>• <yellow>Right-Click Hood</yellow> / <yellow>/v hood</yellow>: Open engine bay",
                "<gray>• <yellow>/v diagnose</yellow>: 4-part health & odometer",
                "<gray>• <yellow>Right-Click Rear Trunk</yellow>: Cargo storage",
                "<gray>• <yellow>Shift + Right-Click</yellow>: Vehicle Dashboard",
                "<gray>• <yellow>Shift + Right-Click Jerrycan</yellow>: Fill tank completely"
        )));

        inv.setItem(14, GuiManager.makeButton(Material.CHEST, "<green>3. Garages, Tickets, Contracts & Keys", List.of(
                "<gray>• <yellow>/garage</yellow>: Filter, sort, locate & store all cars",
                "<gray>• <yellow>/v tickets</yellow>: Tickets & Fines GUI (pay / waive)",
                "<gray>• <yellow>/v contract</yellow>: Rent, Lease & Finance GUI",
                "<gray>• <yellow>/v shared gui</yellow>: Access, Spouse & Re-Key GUI",
                "<gray>• <yellow>/v sell <player> <price></yellow> | <yellow>/v accept</yellow> | <yellow>/v decline</yellow>"
        )));

        inv.setItem(16, GuiManager.makeButton(Material.NETHER_STAR, "<light_purple>4. Paint, 11 VIP FX Wraps & Towing", List.of(
                "<gray>• <yellow>/v paint <#RRGGBB|reset></yellow>: Custom RGB paintjob",
                "<gray>• <yellow>/v fx [wrap|none]</yellow>: Open Wrap Picker (11 animated FX)",
                "<gray>• <yellow>/v shop [search]</yellow>: Catalog & 60s test drives",
                "<gray>• <yellow>/v recover</yellow>: Roadside tow recovery",
                "<gray>• <yellow>/v load</yellow> / <yellow>/v unload</yellow> (<yellow>hitch</yellow>/<yellow>unhitch</yellow>)"
        )));

        inv.setItem(29, GuiManager.makeButton(Material.ENDER_CHEST, "<green>🚘 Open My Garage (/garage)", List.of("<yellow>Click to open your Personal Garage")));
        inv.setItem(31, GuiManager.makeButton(Material.EMERALD, "<gold>🛒 Open Dealership (/v shop)", List.of("<yellow>Click to browse 3D vehicles")));
        if (CityPermissions.isAdmin(player)) {
            inv.setItem(33, GuiManager.makeButton(Material.BLAZE_POWDER, "<aqua>⛽ Admin Fuel & Tool Shop (/fuel)", List.of("<yellow>Admin-only utility shop")));
        }

        player.openInventory(inv);
    }

    void handleGuideClick(Player player, int slot) {
        if (slot == 29) {
            Garage g = vehicleManager.getOrCreatePersonalGarage(player.getUniqueId());
            gui.openGarageMenu(player, g);
        } else if (slot == 31) {
            gui.openDealershipShop(player);
        } else if (slot == 33 && CityPermissions.isAdmin(player)) {
            openFuelAndUtilityShop(player);
        }
    }

    void openMechanicWorkshop(Player player, ActiveVehicle nearby) {
        FileConfiguration cfg = configSupplier.get();
        UUID targetUuid = nearby != null ? nearby.getVehicleUuid() : null;
        CityMenuHolder holder = new CityMenuHolder(
                MenuType.MECHANIC_WORKSHOP, targetUuid, null, null, 0, List.of(), List.of()
        );
        Inventory inv = Bukkit.createInventory(holder, 36, GuiManager.noItalic("<dark_gray>🔧 Mechanic Workshop"));
        GuiManager.fillRange(inv, 0, 35);

        boolean guiCraft = cfg.getBoolean("mechanic.allow-gui-crafting", false);
        double craftRepairCost = cfg.getDouble("mechanic.craft-repair-kit-cost", 120.0);
        double craftSprayCost = cfg.getDouble("mechanic.craft-spray-gun-cost", 180.0);
        double upgradeDiscount = cfg.getDouble("mechanic.upgrade-cost-multiplier", 0.85);

        if (guiCraft) {
            inv.setItem(0, GuiManager.makeButton(Material.ANVIL,
                    "<green>🛠 Craft Repair Kit", List.of("<gray>Cost: <gold>" + economy.format(craftRepairCost), "<yellow>Click to craft")));
            inv.setItem(1, GuiManager.makeButton(Material.BRUSH,
                    "<aqua>🎨 Craft Paint Spray Gun", List.of("<gray>Cost: <gold>" + economy.format(craftSprayCost), "<yellow>Click to craft")));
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
            var engCost = com.cityvehicles.repair.RepairManager.computeRepairCost(ov, tpl, com.cityvehicles.repair.RepairManager.RepairTarget.ENGINE, isMech);
            var bodyCost = com.cityvehicles.repair.RepairManager.computeRepairCost(ov, tpl, com.cityvehicles.repair.RepairManager.RepairTarget.BODY, isMech);
            var tireCost = com.cityvehicles.repair.RepairManager.computeRepairCost(ov, tpl, com.cityvehicles.repair.RepairManager.RepairTarget.TIRES, isMech);
            var batCost = com.cityvehicles.repair.RepairManager.computeRepairCost(ov, tpl, com.cityvehicles.repair.RepairManager.RepairTarget.BATTERY, isMech);
            var fullCost = com.cityvehicles.repair.RepairManager.computeRepairCost(ov, tpl, com.cityvehicles.repair.RepairManager.RepairTarget.DYNAMIC_FULL, isMech);
            inv.setItem(4, GuiManager.makeButton(Material.SPYGLASS,
                    "<aqua>Diagnostics: <white>" + ov.getLicensePlate(),
                    List.of(com.cityvehicles.repair.RepairManager.formatDiagnostics(ov),
                            "<gray>Overall HP: <white>" + Math.round(ov.getCurrentHealth()) + "/" + Math.round(s.maxHealth()),
                            isMech ? "<aqua>Mechanic Bonus: 2× speed · -25% parts" : "<gray>Use Minetorio Spare Parts to repair")));
            inv.setItem(10, GuiManager.makeButton(Material.PISTON,
                    String.format("<gold>⚙ Repair Engine (%.0f%%)", ov.getEngineHealth()),
                    List.of("<gray>Requires: <gold>" + engCost.format(), "<yellow>Click to start timed repair")));
            inv.setItem(11, GuiManager.makeButton(Material.IRON_INGOT,
                    String.format("<aqua>🔩 Repair Body (%.0f%%)", ov.getBodyHealth()),
                    List.of("<gray>Requires: <gold>" + bodyCost.format(), "<yellow>Click to start timed repair")));
            inv.setItem(12, GuiManager.makeButton(Material.BLACK_CONCRETE,
                    String.format("<white>🛞 Replace Tires (%.0f%%)", ov.getTireHealth()),
                    List.of("<gray>Requires: <gold>" + tireCost.format(), "<yellow>Click to start timed repair")));
            inv.setItem(13, GuiManager.makeButton(Material.COPPER_INGOT,
                    String.format("<yellow>⚡ Charge Battery (%.0f%%)", ov.getBatteryHealth()),
                    List.of("<gray>Requires: <gold>" + batCost.format(), "<yellow>Click to start timed repair")));
            inv.setItem(14, GuiManager.makeButton(Material.GOLDEN_APPLE,
                    "<green>❤ Full Overhaul (<white>" + ov.getLicensePlate() + "<green>)",
                    List.of("<gray>Restores all 4 subsystems to 100%", "<gray>Requires: <gold>" + fullCost.format(), "<yellow>Click to start timed repair")));
            inv.setItem(20, GuiManager.makeButton(Material.PISTON,
                    "<aqua>⚡ Install Engine Upgrade",
                    List.of("<gray>Quote: <gold>" + economy.format(s.maxSpeedUpgradeCost() * upgradeDiscount))));
            inv.setItem(21, GuiManager.makeButton(Material.BLAST_FURNACE,
                    "<gold>🔥 Install Turbo / Accel",
                    List.of("<gray>Quote: <gold>" + economy.format(s.accelerationUpgradeCost() * upgradeDiscount))));
            inv.setItem(22, GuiManager.makeButton(Material.COMPASS,
                    "<green>🛞 Install Brakes / Steering",
                    List.of("<gray>Quote: <gold>" + economy.format(s.turningUpgradeCost() * upgradeDiscount))));
        } else {
            inv.setItem(13, GuiManager.makeButton(Material.BARRIER, "<red>No Nearby Vehicle",
                    List.of("<gray>Stand within 6 blocks of a customer vehicle to diagnose/service it.")));
        }
        player.openInventory(inv);
    }

    void handleMechanicClick(Player player, CityMenuHolder holder, int slot) {
        if (!CityPermissions.isMechanic(player)) return;
        FileConfiguration cfg = configSupplier.get();
        boolean guiCraft = cfg.getBoolean("mechanic.allow-gui-crafting", false);
        double discount = cfg.getDouble("mechanic.upgrade-cost-multiplier", 0.85);
        double serviceCost = cfg.getDouble("mechanic.service-cost", 150.0);
        if (guiCraft && slot == 0) {
            if (!gui.chargeOrWarn(player, cfg.getDouble("mechanic.craft-repair-kit-cost", 120.0))) return;
            VehicleItemManager.giveItemOrDrop(player, itemManager.createRepairKit());
            player.playSound(player.getLocation(), Sound.BLOCK_ANVIL_USE, 0.8f, 1.3f);
            player.sendMessage(GuiManager.mm("<green>✔ Crafted a Repair Kit!"));
            return;
        }
        if (guiCraft && slot == 1) {
            if (!gui.chargeOrWarn(player, cfg.getDouble("mechanic.craft-spray-gun-cost", 180.0))) return;
            VehicleItemManager.giveItemOrDrop(player, itemManager.createPaintSprayGun(0xD32F2F));
            player.playSound(player.getLocation(), Sound.BLOCK_SMITHING_TABLE_USE, 0.8f, 1.3f);
            player.sendMessage(GuiManager.mm("<green>✔ Crafted a Paint Spray Gun!"));
            return;
        }
        if (holder.targetVehicleUuid() == null) return;
        ActiveVehicle target = vehicleManager.getActiveVehicle(holder.targetVehicleUuid()).orElse(null);
        if (target == null) return;

        // Repair slots use dynamic Minetorio Spare Parts channeling (no custom quotes!)
        com.cityvehicles.repair.RepairManager.RepairTarget repairTarget = switch (slot) {
            case 10 -> com.cityvehicles.repair.RepairManager.RepairTarget.ENGINE;
            case 11 -> com.cityvehicles.repair.RepairManager.RepairTarget.BODY;
            case 12 -> com.cityvehicles.repair.RepairManager.RepairTarget.TIRES;
            case 13 -> com.cityvehicles.repair.RepairManager.RepairTarget.BATTERY;
            case 14 -> com.cityvehicles.repair.RepairManager.RepairTarget.DYNAMIC_FULL;
            default -> null;
        };
        if (repairTarget != null) {
            var rm = gui.getRepairManager();
            if (rm != null) {
                var garage = vehicleManager.getGarage(target.getOwnedVehicle().getGarageName()).orElse(null);
                player.closeInventory();
                rm.startDynamicRepair(player, target, garage, repairTarget);
            }
            return;
        }

        MechanicInvoiceManager mechanicInvoiceManager = gui.getMechanicInvoiceManager();
        if (mechanicInvoiceManager == null) return;
        VehicleStatSpec s = target.getTemplate().stats();
        MechanicInvoiceManager.ServiceType svc = switch (slot) {
            case 20 -> MechanicInvoiceManager.ServiceType.SPEED;
            case 21 -> MechanicInvoiceManager.ServiceType.ACCELERATION;
            case 22 -> MechanicInvoiceManager.ServiceType.HANDLING;
            default -> null;
        };
        if (svc == null) return;
        double price = switch (svc) {
            case SPEED -> s.maxSpeedUpgradeCost() * discount;
            case ACCELERATION -> s.accelerationUpgradeCost() * discount;
            case HANDLING -> s.turningUpgradeCost() * discount;
            default -> 0.0;
        };
        mechanicInvoiceManager.sendQuote(player, target, svc, Math.round(price * 100.0) / 100.0);
    }
}
