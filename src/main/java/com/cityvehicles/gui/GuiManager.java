package com.cityvehicles.gui;

import com.cityvehicles.interaction.RadioManager;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Interactive Chest GUI system for Garages, Vehicle Dashboard, Seat Selection,
 * Upgrades & Tuning, Dealership Shop, and Fuel Shop.
 */
public class GuiManager implements Listener {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    public enum MenuType {
        GARAGE_LIST,
        VEHICLE_DASHBOARD,
        UPGRADE_TUNING,
        DEALERSHIP_SHOP,
        FUEL_SHOP,
        VEHICLE_GUIDE
    }

    public record CityMenuHolder(MenuType type, UUID targetVehicleUuid, String garageName, List<UUID> slotVehicles, List<String> slotTemplates) implements InventoryHolder {
        @Override
        public @NotNull Inventory getInventory() {
            return Bukkit.createInventory(this, 54);
        }
    }

    private final VehicleManager vehicleManager;
    private final VehicleItemManager itemManager;
    private final RadioManager radioManager;

    public GuiManager(VehicleManager vehicleManager, VehicleItemManager itemManager, RadioManager radioManager) {
        this.vehicleManager = vehicleManager;
        this.itemManager = itemManager;
        this.radioManager = radioManager;
    }

    public void openGarageMenu(Player player, Garage garage) {
        List<UUID> vehicleList = new ArrayList<>(garage.getVehicleUuids());
        CityMenuHolder holder = new CityMenuHolder(MenuType.GARAGE_LIST, null, garage.getName(), vehicleList, List.of());
        Inventory inv = Bukkit.createInventory(holder, 54,
                noItalic("<dark_gray>🚘 Garage: <aqua>" + garage.getDisplayName() + " <gray>(" + vehicleList.size() + ")"));

        int slot = 0;
        for (UUID vUuid : vehicleList) {
            if (slot >= 45) break;
            OwnedVehicle ov = vehicleManager.getOwnedVehicle(vUuid).orElse(null);
            if (ov == null) continue;
            VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);
            boolean isActive = vehicleManager.getActiveVehicle(vUuid).isPresent();

            Material iconMat = isActive ? Material.LIME_WOOL : (ov.isImpounded() ? Material.RED_WOOL : Material.MINECART);
            List<String> lore = new ArrayList<>();
            lore.add("<gray>Model: <white>" + ov.getTemplateId());
            lore.add("<gray>Plate: <yellow>" + ov.getLicensePlate());
            if (ov.getPaintRgb() >= 0) {
                String hex = String.format("#%06X", ov.getPaintRgb() & 0xFFFFFF);
                lore.add("<gray>Paint: <color:" + hex + ">███ " + hex);
            } else {
                lore.add("<gray>Paint: <white>Factory Original");
            }
            lore.add(String.format("<gray>Fuel: <gold>%.1fL <dark_gray>| <gray>HP: <red>%.0f", ov.getCurrentFuel(), ov.getCurrentHealth()));
            if (ov.isImpounded()) {
                lore.add("<red>⚠ IMPOUNDED: <white>" + ov.getImpoundReason());
            } else if (isActive) {
                lore.add("<green>● Currently Spawned in World");
                lore.add("<yellow>Left-Click <gray>to Despawn back to Garage");
            } else {
                lore.add("<yellow>Left-Click <gray>to Spawn at your location");
            }
            lore.add("<aqua>Right-Click <gray>for Upgrades, Tuning & Keyfob");

            inv.setItem(slot++, makeButton(iconMat, "<gold>" + ov.getCustomName(), lore));
        }

        inv.setItem(48, makeButton(Material.EMERALD, "<green>🛒 Vehicle Dealership Shop", List.of("<gray>Browse and purchase new 3D vehicles")));
        inv.setItem(49, makeButton(Material.KNOWLEDGE_BOOK, "<aqua>📘 CityVehicles Interactive Guide", List.of("<gray>Learn controls, drifting, painting, workshop & commands")));
        inv.setItem(50, makeButton(Material.BLAZE_POWDER, "<gold>⛽ Fuel & Utility Shop", List.of("<gray>Buy Jerrycans, Spray Guns & Repair Kits")));
        player.openInventory(inv);
    }

    public void openGuideMenu(Player player) {
        CityMenuHolder holder = new CityMenuHolder(MenuType.VEHICLE_GUIDE, null, null, List.of(), List.of());
        Inventory inv = Bukkit.createInventory(holder, 36, noItalic("<dark_gray>📘 CityVehicles — Complete Handbook"));

        inv.setItem(10, makeButton(Material.MINECART, "<aqua>1. Driving, 5-Speed Gearbox & Drifting", List.of(
                "<gray>• <yellow>W / S</yellow>: Accelerate & Brake / Reverse",
                "<gray>• <yellow>A / D</yellow>: Steer Front Wheels (Bikes lean into turns!)",
                "<gray>• <yellow>Gearbox</yellow>: Auto-shifts <gold>[R / N / 1-5]</gold> on HUD",
                "<gray>• <yellow>Spacebar (Hold)</yellow>: Handbrake Drift with tire smoke!",
                "<gray>• <yellow>Heli / Plane / Sub</yellow>: Space = Ascend, Sprint = Descend",
                "<gray>• <yellow>Tank / Drill</yellow>: Space = Fire Cannon, Drill mines blocks"
        )));

        inv.setItem(11, makeButton(Material.IRON_DOOR, "<gold>2. Physical Doors, Hood, Trunk & Dashboard", List.of(
                "<gray>• <yellow>Right-Click Door / Body</yellow>: Opens door & mounts seat",
                "<gray>• <yellow>Right-Click Front Hood</yellow>: Opens/closes engine bay",
                "<gray>• <yellow>Right-Click Rear Trunk</yellow>: Opens boot lid & cargo chest",
                "<gray>• <yellow>Shift + Right-Click</yellow>: Opens Vehicle Dashboard GUI",
                "<gray>  (Toggle locks, headlights, radio stations, sirens & upgrades)"
        )));

        inv.setItem(12, makeButton(Material.CHEST, "<green>3. Garages & 16 Role Permissions", List.of(
                "<gray>• <yellow>/v</yellow> or <yellow>/garage</yellow>: Open your Personal Garage",
                "<gray>• <yellow>Left-Click</yellow> in garage to Spawn / Despawn",
                "<gray>• <yellow>Right-Click</yellow> in garage to Upgrade & Repaint",
                "<gray>• <yellow>/garage share <player> <member|manager></yellow>:",
                "<gray>  Share access with 16 granular role permissions!"
        )));

        inv.setItem(13, makeButton(Material.LEATHER_HORSE_ARMOR, "<light_purple>4. Paint Spray Gun, Fuel & Roadside Tow", List.of(
                "<gray>• <yellow>/fuel</yellow>: Open Fuel & Automotive Utility Shop",
                "<gray>• <yellow>Paint Spray Gun / Bucket</yellow>: Left-Click air to cycle",
                "<gray>  colors, Right-Click vehicle to repaint 3D bodywork live!",
                "<gray>• <yellow>Jerrycan</yellow>: Right-Click vehicle to refuel, <yellow>/fuel fill</yellow>",
                "<gray>• <yellow>Repair Kit / Extinguisher</yellow>: Click hood to fix engine",
                "<gray>• <yellow>/v recover</yellow>: Roadside tow recovery if water-stalled",
                "<gray>• <yellow>/v hitch</yellow> & <yellow>/v unhitch</yellow>: Tow nearby vehicles"
        )));

        inv.setItem(14, makeButton(Material.BREEZE_ROD, "<aqua>5. 3D Voxel Workshop & Web Studio", List.of(
                "<gray>• <yellow>/vworkshop</yellow>: Get the 3D Workshop Wrench",
                "<gray>• <yellow>Left/Right Click</yellow>: Set Pos1 & Pos2 around blocks",
                "<gray>• <yellow>Shift + Right-Click Air</yellow>: Cycle Bone Tag Mode",
                "<gray>  (Tag wheels, doors, hood, trunk, driver/passenger seats)",
                "<gray>• <yellow>/vworkshop scan</yellow> & <yellow>/vworkshop compile <id></yellow>",
                "<gray>• <yellow>/vstudio [id]</yellow>: Open Three.js 3D Web Editor in browser!"
        )));

        inv.setItem(15, makeButton(Material.HEAVY_WEIGHTED_PRESSURE_PLATE, "<red>6. Police, Crime & Dealership Features", List.of(
                "<gray>• <yellow>Police Wheel Clamp</yellow>: Immobilizes illegally parked cars",
                "<gray>• <yellow>Emergency Sirens</yellow>: Toggle flashing red/blue lightbars",
                "<gray>• <yellow>Prisoner Seat Lock</yellow>: Prevents suspects from dismounting",
                "<gray>• <yellow>/vworkshop showroom <id> <price></yellow>: Spawn dealership cars"
        )));

        inv.setItem(29, makeButton(Material.ENDER_CHEST, "<green>🚘 Open My Garage (/garage)", List.of("<yellow>Click to open your Personal Garage")));
        inv.setItem(31, makeButton(Material.EMERALD, "<gold>🛒 Open Dealership Shop (/v shop)", List.of("<yellow>Click to browse all 100+ 3D vehicles")));
        inv.setItem(33, makeButton(Material.BLAZE_POWDER, "<aqua>⛽ Open Fuel & Tool Shop (/fuel)", List.of("<yellow>Click to get Jerrycans, Spray Guns & Wrenches")));

        player.openInventory(inv);
    }

    public void openVehicleDashboard(Player player, ActiveVehicle active) {
        OwnedVehicle ov = active.getOwnedVehicle();
        VehicleTemplate tpl = active.getTemplate();
        CityMenuHolder holder = new CityMenuHolder(MenuType.VEHICLE_DASHBOARD, active.getVehicleUuid(), ov.getGarageName(), List.of(), List.of());
        Inventory inv = Bukkit.createInventory(holder, 36, noItalic("<dark_gray>⚙ Vehicle Dashboard: <gold>" + ov.getCustomName()));

        // Seat buttons (slots 0..7)
        for (SeatSpec seat : tpl.seats()) {
            if (seat.index() >= 8) break;
            boolean occupied = active.getSeatedPlayers().containsKey(seat.index());
            Material seatMat = occupied ? Material.RED_STAINED_GLASS_PANE : (seat.driver() ? Material.GOLD_BLOCK : Material.OAK_STAIRS);
            String label = seat.driver() ? "<gold>💺 Driver Seat" : "<yellow>💺 Passenger Seat #" + seat.index();
            inv.setItem(seat.index(), makeButton(seatMat, label, List.of(
                    occupied ? "<red>Occupied" : "<green>Click to enter this seat"
            )));
        }

        inv.setItem(18, makeButton(Material.CHEST, "<gold>📦 Open Trunk Storage", List.of("<gray>Access the vehicle's rear cargo bay")));
        inv.setItem(19, makeButton(ov.isLocked() ? Material.IRON_DOOR : Material.OAK_DOOR,
                ov.isLocked() ? "<red>🔒 Doors: LOCKED" : "<green>🔓 Doors: UNLOCKED",
                List.of("<yellow>Click <gray>to toggle door locks")));
        inv.setItem(20, makeButton(ov.isLightsEnabled() ? Material.SEA_LANTERN : Material.GLASS,
                ov.isLightsEnabled() ? "<aqua>💡 Headlights: ON" : "<gray>💡 Headlights: OFF",
                List.of("<yellow>Click <gray>to toggle headlights & taillights")));
        inv.setItem(21, makeButton(Material.JUKEBOX,
                "<light_purple>📻 Car Radio: <white>" + (ov.getActiveRadioStation() != null ? ov.getActiveRadioStation() : "OFF"),
                List.of("<yellow>Click <gray>to cycle FM synth stations")));
        inv.setItem(22, makeButton(Material.ANVIL, "<green>🔧 Upgrades & Paint Tuning",
                List.of("<gray>Upgrade engine, fuel tank, drift & paintjob")));
        inv.setItem(23, makeButton(Material.REDSTONE_TORCH,
                ov.isSirensEnabled() ? "<red>🚨 Emergency Sirens: ON" : "<gray>🚨 Emergency Sirens: OFF",
                List.of("<yellow>Click <gray>to toggle red/blue lightbar")));
        inv.setItem(24, makeButton(Material.TRIPWIRE_HOOK, "<aqua>🔑 Claim Remote Keyfob",
                List.of("<gray>Get a physical remote keyfob item")));
        inv.setItem(26, makeButton(Material.BARRIER, "<red>⬇ Store Vehicle in Garage",
                List.of("<gray>Despawn vehicle safely back into your garage")));

        player.openInventory(inv);
    }

    public void openUpgradeTuningMenu(Player player, OwnedVehicle ov) {
        VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);
        if (tpl == null) return;
        VehicleStatSpec s = tpl.stats();

        CityMenuHolder holder = new CityMenuHolder(MenuType.UPGRADE_TUNING, ov.getVehicleUuid(), ov.getGarageName(), List.of(), List.of());
        Inventory inv = Bukkit.createInventory(holder, 36, noItalic("<dark_gray>🔧 Tune & Upgrade: <gold>" + ov.getCustomName()));

        inv.setItem(10, makeButton(Material.PISTON, "<aqua>⚡ Upgrade Max Speed", List.of(
                String.format("<gray>Current: <white>%.0f km/h <gray>(+%.0f / %.0f)", ov.getEffectiveMaxSpeedKmh(tpl), ov.getSpeedBonus(), s.maxSpeedUpgradeBonusKmh()),
                String.format("<gray>Step: <green>+%.0f km/h <dark_gray>| <gray>Cost: <gold>$%.0f", s.maxSpeedUpgradeStepKmh(), s.maxSpeedUpgradeCost()),
                "<yellow>Click to upgrade!"
        )));
        inv.setItem(11, makeButton(Material.BLAST_FURNACE, "<gold>🔥 Upgrade Acceleration", List.of(
                String.format("<gray>Current: <white>%.1f <gray>(+%.1f / %.1f)", ov.getEffectiveAcceleration(tpl), ov.getAccelerationBonus(), s.maxAccelerationBonus()),
                String.format("<gray>Step: <green>+%.1f <dark_gray>| <gray>Cost: <gold>$%.0f", s.accelerationUpgradeStep(), s.accelerationUpgradeCost()),
                "<yellow>Click to upgrade!"
        )));
        inv.setItem(12, makeButton(Material.HOPPER, "<yellow>⛽ Upgrade Fuel Tank", List.of(
                String.format("<gray>Current: <white>%.0fL <gray>(+%.0fL / %.0fL)", ov.getEffectiveFuelTankLiters(tpl), ov.getFuelTankBonus(), s.maxFuelTankBonusLiters()),
                String.format("<gray>Step: <green>+%.0fL <dark_gray>| <gray>Cost: <gold>$%.0f", s.fuelTankUpgradeStepLiters(), s.fuelTankUpgradeCost()),
                "<yellow>Click to upgrade!"
        )));
        inv.setItem(13, makeButton(Material.COMPASS, "<green>🛞 Upgrade Steering / Handling", List.of(
                String.format("<gray>Current: <white>%.1f <gray>(+%.1f / %.1f)", ov.getEffectiveTurningRadius(tpl), ov.getTurningBonus(), s.maxTurningRadiusBonus()),
                String.format("<gray>Step: <green>+%.1f <dark_gray>| <gray>Cost: <gold>$%.0f", s.turningUpgradeStep(), s.turningUpgradeCost()),
                "<yellow>Click to upgrade!"
        )));
        inv.setItem(14, makeButton(Material.ICE, ov.isDrifted() ? "<aqua>💨 Handbrake Drift: ENABLED" : "<gray>💨 Handbrake Drift: DISABLED", List.of(
                "<gray>Toggle Spacebar handbrake drifting physics"
        )));
        inv.setItem(15, makeButton(Material.TRIPWIRE_HOOK, "<aqua>🔑 Get Remote Keyfob", List.of(
                "<gray>Receive a remote lock/unlock keyfob for this vehicle"
        )));
        inv.setItem(16, makeButton(Material.ANVIL, "<green>🛠 Full Overhaul & Refuel", List.of(
                "<gray>Restores 100% HP, clears water stall, and tops up fuel"
        )));

        // Slot 18: Factory Original Reset, Slots 19..26: Showroom + Classic Paint Swatches
        inv.setItem(18, makeButton(Material.GLASS_BOTTLE, "<white>🔄 Factory Original Paint", List.of(
                "<gray>Restores the vehicle's default unpainted finish",
                "<yellow>Click <gray>to reset paint color"
        )));
        int[] swatches = buildSwatchesForTemplate(tpl);
        for (int i = 0; i < swatches.length; i++) {
            String hex = String.format("#%06X", swatches[i] & 0xFFFFFF);
            Material swatchMat = com.cityvehicles.render.BlockColorPalette.matchPaintMaterial(swatches[i]);
            inv.setItem(19 + i, makeButton(swatchMat, "<color:" + hex + ">🎨 Repaint " + hex, List.of(
                    "<yellow>Click <gray>to apply this paint finish immediately"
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

    public void openDealershipShop(Player player) {
        List<String> tplIds = vehicleManager.getAllTemplates().stream().map(VehicleTemplate::id).sorted().toList();
        CityMenuHolder holder = new CityMenuHolder(MenuType.DEALERSHIP_SHOP, null, null, List.of(), tplIds);
        Inventory inv = Bukkit.createInventory(holder, 54, noItalic("<dark_gray>🛒 Dealership Showroom (<aqua>" + tplIds.size() + " Models<dark_gray>)"));

        int slot = 0;
        for (String id : tplIds) {
            if (slot >= 54) break;
            VehicleTemplate tpl = vehicleManager.getTemplate(id).orElse(null);
            if (tpl == null) continue;
            inv.setItem(slot++, makeButton(Material.MINECART, "<gold>" + tpl.displayName(), List.of(
                    "<gray>Category: <aqua>" + tpl.category().name(),
                    "<gray>3D Display Cubes: <white>" + tpl.cubes().size() + " (Zero-Pack)",
                    String.format("<gray>Top Speed: <white>%.0f km/h <dark_gray>| <gray>Seats: <white>%d", tpl.stats().baseMaxSpeedKmh(), tpl.seats().size()),
                    String.format("<gray>Price: <green>$%.0f", tpl.buyPrice()),
                    "<yellow>Click <gray>to purchase into your Personal Garage!"
            )));
        }
        player.openInventory(inv);
    }

    public void openFuelAndUtilityShop(Player player) {
        CityMenuHolder holder = new CityMenuHolder(MenuType.FUEL_SHOP, null, null, List.of(), List.of());
        Inventory inv = Bukkit.createInventory(holder, 27, noItalic("<dark_gray>⛽ Fuel & Automotive Utility Shop"));

        inv.setItem(10, makeButton(Material.BLAZE_POWDER, "<gold>⛽ 25L Unleaded Gasoline Jerrycan", List.of("<gray>Full 25.0L portable fuel can", "<yellow>Click to claim")));
        inv.setItem(11, makeButton(Material.BLAZE_POWDER, "<yellow>⛽ 25L Heavy-Duty Diesel Jerrycan", List.of("<gray>Full 25.0L diesel can for tanks/trucks", "<yellow>Click to claim")));
        inv.setItem(12, makeButton(Material.LEATHER_HORSE_ARMOR, "<aqua>🎨 MWOF Automotive Paint Spray Gun", List.of("<gray>Spray-paint any vehicle in real time", "<yellow>Click to claim")));
        inv.setItem(13, makeButton(Material.LEATHER_CHESTPLATE, "<gold>🪣 Automotive Paint Bucket", List.of("<gray>Instant full-body color coat", "<yellow>Click to claim")));
        inv.setItem(14, makeButton(Material.IRON_INGOT, "<green>🔧 Mechanic's Engine Repair Kit", List.of("<gray>Repairs engine HP & water stalls", "<yellow>Click to claim")));
        inv.setItem(15, makeButton(Material.RED_CANDLE, "<red>🧯 CO2 Fire Extinguisher", List.of("<gray>Extinguishes critical engine fires", "<yellow>Click to claim")));
        inv.setItem(16, makeButton(Material.BREEZE_ROD, "<aqua>🛠 3D Vehicle Workshop Wrench", List.of("<gray>Scan & build custom 3D voxel vehicles", "<yellow>Click to claim")));

        player.openInventory(inv);
    }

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
            case UPGRADE_TUNING -> handleUpgradeClick(player, holder, slot);
            case DEALERSHIP_SHOP -> handleDealershipClick(player, holder, slot);
            case FUEL_SHOP -> handleFuelShopClick(player, slot);
            case VEHICLE_GUIDE -> handleGuideClick(player, slot);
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

        Garage g = vehicleManager.getGarage(holder.garageName()).orElse(null);
        if (rightClick) {
            if (g != null && !g.hasPermission(player.getUniqueId(), GaragePermission.UPGRADE) && !player.hasPermission("cityvehicles.admin")) {
                player.sendMessage(MM.deserialize("<red>You do not have permission to tune vehicles in this garage."));
                return;
            }
            openUpgradeTuningMenu(player, ov);
            return;
        }

        if (vehicleManager.getActiveVehicle(vUuid).isPresent()) {
            vehicleManager.despawnVehicle(vUuid);
            player.sendMessage(MM.deserialize("<yellow>Stored <gold>" + ov.getCustomName() + "</gold> back in garage."));
            player.closeInventory();
        } else {
            if (ov.isImpounded()) {
                player.sendMessage(MM.deserialize("<red>This vehicle is impounded: <white>" + ov.getImpoundReason()));
                return;
            }
            player.closeInventory();
            var spawned = vehicleManager.spawnVehicle(ov, player.getLocation(), player);
            if (spawned.isPresent()) {
                player.sendMessage(MM.deserialize("<green>✔ Spawned <gold>" + ov.getCustomName() + "</gold> (3D Zero-Pack Rig)!"));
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

        if (slot < 8 && slot < active.getTemplate().seats().size()) {
            player.closeInventory();
            vehicleManager.seatPassenger(active, player, slot, false);
            return;
        }
        switch (slot) {
            case 18 -> {
                active.setTrunkOpen(true);
                active.playAnimation("openingboot");
                player.openInventory(active.getTrunkInventory());
            }
            case 19 -> {
                ov.setLocked(!ov.isLocked());
                player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 1.0f, ov.isLocked() ? 0.8f : 1.4f);
                openVehicleDashboard(player, active);
            }
            case 20 -> {
                ov.setLightsEnabled(!ov.isLightsEnabled());
                vehicleManager.getRenderer().updateTransforms(active, 0.05);
                openVehicleDashboard(player, active);
            }
            case 21 -> {
                String nextStation = radioManager.cycleNextStation(active);
                player.sendMessage(MM.deserialize("<light_purple>📻 Radio tuned to: <white>" + nextStation));
                openVehicleDashboard(player, active);
            }
            case 22 -> openUpgradeTuningMenu(player, ov);
            case 23 -> {
                ov.setSirensEnabled(!ov.isSirensEnabled());
                vehicleManager.getRenderer().updateTransforms(active, 0.05);
                openVehicleDashboard(player, active);
            }
            case 24 -> {
                player.getInventory().addItem(itemManager.createKeyfob(ov.getVehicleUuid(), ov.getCustomName()));
                player.sendMessage(MM.deserialize("<aqua>🔑 Added Remote Keyfob to your inventory."));
            }
            case 26 -> {
                player.closeInventory();
                vehicleManager.despawnVehicle(active.getVehicleUuid());
                player.sendMessage(MM.deserialize("<yellow>Stored vehicle in garage."));
            }
            default -> {
            }
        }
    }

    private void handleUpgradeClick(Player player, CityMenuHolder holder, int slot) {
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(holder.targetVehicleUuid()).orElse(null);
        if (ov == null) return;
        VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);
        if (tpl == null) return;
        VehicleStatSpec s = tpl.stats();

        switch (slot) {
            case 10 -> {
                if (ov.getSpeedBonus() < s.maxSpeedUpgradeBonusKmh()) {
                    ov.setSpeedBonus(Math.min(s.maxSpeedUpgradeBonusKmh(), ov.getSpeedBonus() + s.maxSpeedUpgradeStepKmh()));
                    player.playSound(player.getLocation(), Sound.BLOCK_ANVIL_USE, 0.8f, 1.3f);
                }
            }
            case 11 -> {
                if (ov.getAccelerationBonus() < s.maxAccelerationBonus()) {
                    ov.setAccelerationBonus(Math.min(s.maxAccelerationBonus(), ov.getAccelerationBonus() + s.accelerationUpgradeStep()));
                    player.playSound(player.getLocation(), Sound.BLOCK_ANVIL_USE, 0.8f, 1.3f);
                }
            }
            case 12 -> {
                if (ov.getFuelTankBonus() < s.maxFuelTankBonusLiters()) {
                    ov.setFuelTankBonus(Math.min(s.maxFuelTankBonusLiters(), ov.getFuelTankBonus() + s.fuelTankUpgradeStepLiters()));
                    player.playSound(player.getLocation(), Sound.BLOCK_ANVIL_USE, 0.8f, 1.3f);
                }
            }
            case 13 -> {
                if (ov.getTurningBonus() < s.maxTurningRadiusBonus()) {
                    ov.setTurningBonus(Math.min(s.maxTurningRadiusBonus(), ov.getTurningBonus() + s.turningUpgradeStep()));
                    player.playSound(player.getLocation(), Sound.BLOCK_ANVIL_USE, 0.8f, 1.3f);
                }
            }
            case 14 -> ov.setDrifted(!ov.isDrifted());
            case 15 -> {
                player.getInventory().addItem(itemManager.createKeyfob(ov.getVehicleUuid(), ov.getCustomName()));
                player.sendMessage(MM.deserialize("<aqua>🔑 Received Remote Keyfob!"));
            }
            case 16 -> {
                ov.setCurrentHealth(s.maxHealth());
                ov.setCurrentFuel(ov.getEffectiveFuelTankLiters(tpl));
                ov.setBroken(false);
                vehicleManager.getActiveVehicle(ov.getVehicleUuid()).ifPresent(av -> av.setWaterStalled(false));
                player.playSound(player.getLocation(), Sound.BLOCK_SMITHING_TABLE_USE, 1.0f, 1.1f);
            }
            case 18 -> {
                ov.setPaintRgb(-1);
                vehicleManager.getActiveVehicle(ov.getVehicleUuid())
                        .ifPresent(av -> vehicleManager.getRenderer().applyPaintColor(av, -1));
                player.playSound(player.getLocation(), Sound.ITEM_BUCKET_EMPTY, 1.0f, 1.2f);
            }
            default -> {
                int[] swatches = buildSwatchesForTemplate(tpl);
                if (slot >= 19 && slot < 19 + swatches.length) {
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

    private void handleDealershipClick(Player player, CityMenuHolder holder, int slot) {
        if (slot >= holder.slotTemplates().size()) return;
        String tplId = holder.slotTemplates().get(slot);
        VehicleTemplate tpl = vehicleManager.getTemplate(tplId).orElse(null);
        if (tpl == null) return;

        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), tpl.id(), player.getUniqueId());
        ov.setCustomName(tpl.displayName());
        ov.setCurrentFuel(tpl.stats().baseFuelTankLiters());
        ov.setCurrentHealth(tpl.stats().maxHealth());
        vehicleManager.registerOwnedVehicle(ov);

        player.closeInventory();
        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.2f);
        player.sendMessage(MM.deserialize("<green>✔ Purchased <gold>" + tpl.displayName() + "</gold>! Open <yellow>/garage</yellow> to spawn it."));
    }

    private void handleFuelShopClick(Player player, int slot) {
        ItemStack reward = switch (slot) {
            case 10 -> itemManager.createJerrycan("GASOLINE", 25.0, 25.0);
            case 11 -> itemManager.createJerrycan("DIESEL", 25.0, 25.0);
            case 12 -> itemManager.createPaintSprayGun(0xD32F2F);
            case 13 -> itemManager.createPaintBucket(0x1976D2);
            case 14 -> itemManager.createRepairKit();
            case 15 -> itemManager.createFireExtinguisher();
            case 16 -> itemManager.createWorkshopWrench("SCAN_BOUNDS");
            default -> null;
        };
        if (reward != null) {
            player.getInventory().addItem(reward);
            player.playSound(player.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.9f, 1.2f);
        }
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
}
