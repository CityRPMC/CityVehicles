package com.cityvehicles.fuel;

import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.integration.CityCorpBridge;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.permission.CityPermissions;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Physical Gas Station Fuel Pumps — 100% event-driven ({@code O(1)} block-key lookup, <b>zero</b> tick cost).
 */
public class FuelPumpManager {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    public record FuelPump(String worldName, int x, int y, int z, String fuelType, String corpName) {
        public FuelPump(String worldName, int x, int y, int z, String fuelType) {
            this(worldName, x, y, z, fuelType, null);
        }

        public String key() {
            return worldName + ":" + x + ":" + y + ":" + z;
        }
    }

    private final Path pumpsFile;
    private final Logger logger;
    private final Map<String, FuelPump> pumps = new ConcurrentHashMap<>();
    private CityTaxesBridge taxesBridge;
    private CityCorpBridge corpBridge;
    private com.cityvehicles.message.MessageService messageService;

    public FuelPumpManager(Path dataFolder, Logger logger) {
        this.pumpsFile = dataFolder.resolve("pumps.yml");
        this.logger = logger;
    }

    public void setEconomyBridges(CityTaxesBridge taxesBridge, CityCorpBridge corpBridge) {
        this.taxesBridge = taxesBridge;
        this.corpBridge = corpBridge;
    }

    public void setMessageService(com.cityvehicles.message.MessageService messageService) {
        this.messageService = messageService;
    }

    public static boolean isFuelGradeCompatible(String requiredGrade, String suppliedGrade) {
        if (requiredGrade == null || requiredGrade.isBlank() || suppliedGrade == null || suppliedGrade.isBlank()) {
            return true;
        }
        return requiredGrade.trim().equalsIgnoreCase(suppliedGrade.trim());
    }

    public void load() {
        pumps.clear();
        if (!Files.isRegularFile(pumpsFile)) return;
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(pumpsFile.toFile());
            ConfigurationSection root = yaml.getConfigurationSection("pumps");
            if (root == null) return;
            for (String k : root.getKeys(false)) {
                ConfigurationSection s = root.getConfigurationSection(k);
                if (s == null) continue;
                String corp = s.getString("corp", null);
                if (corp != null && corp.isBlank()) corp = null;
                FuelPump pump = new FuelPump(
                        s.getString("world", "world"),
                        s.getInt("x"), s.getInt("y"), s.getInt("z"),
                        s.getString("fuel-type", "GASOLINE").toUpperCase(Locale.ROOT),
                        corp
                );
                pumps.put(pump.key(), pump);
            }
            if (logger != null && !pumps.isEmpty()) {
                logger.info("Loaded " + pumps.size() + " physical fuel pumps from pumps.yml.");
            }
        } catch (Exception e) {
            if (logger != null) logger.warning("Failed to load pumps.yml: " + e.getMessage());
        }
    }

    public void save() {
        try {
            Files.createDirectories(pumpsFile.getParent());
            YamlConfiguration yaml = new YamlConfiguration();
            int i = 0;
            for (FuelPump p : pumps.values()) {
                String base = "pumps.p" + (++i);
                yaml.set(base + ".world", p.worldName());
                yaml.set(base + ".x", p.x());
                yaml.set(base + ".y", p.y());
                yaml.set(base + ".z", p.z());
                yaml.set(base + ".fuel-type", p.fuelType());
                if (p.corpName() != null && !p.corpName().isBlank()) {
                    yaml.set(base + ".corp", p.corpName());
                }
            }
            yaml.save(pumpsFile.toFile());
        } catch (Exception e) {
            if (logger != null) logger.warning("Failed to save pumps.yml: " + e.getMessage());
        }
    }

    public FuelPump addPump(String worldName, int x, int y, int z, String fuelType) {
        return addPump(worldName, x, y, z, fuelType, null);
    }

    public FuelPump addPump(String worldName, int x, int y, int z, String fuelType, String corpName) {
        String grade = (fuelType == null || fuelType.isBlank()) ? "GASOLINE" : fuelType.trim().toUpperCase(Locale.ROOT);
        String cleanCorp = (corpName == null || corpName.isBlank()) ? null : corpName.trim();
        FuelPump pump = new FuelPump(worldName, x, y, z, grade, cleanCorp);
        pumps.put(pump.key(), pump);
        save();
        return pump;
    }

    public boolean removePump(String worldName, int x, int y, int z) {
        boolean removed = pumps.remove(worldName + ":" + x + ":" + y + ":" + z) != null;
        if (removed) save();
        return removed;
    }

    public Optional<FuelPump> getPump(Block block) {
        if (block == null) return Optional.empty();
        return getPump(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
    }

    public Optional<FuelPump> getPump(String worldName, int x, int y, int z) {
        return Optional.ofNullable(pumps.get(worldName + ":" + x + ":" + y + ":" + z));
    }

    public Collection<FuelPump> getAllPumps() {
        return Collections.unmodifiableCollection(pumps.values());
    }

    private void routeRevenue(Player player, FuelPump pump, double cost, FileConfiguration config) {
        if (cost <= 0.0) return;
        String reason = "Fuel pump (" + pump.fuelType() + ") @" + pump.key();
        if (pump.corpName() != null && !pump.corpName().isBlank() && corpBridge != null) {
            boolean ok = corpBridge.depositToCorporation(pump.corpName(), player, cost, reason);
            if (ok) return;
            if (logger != null) {
                logger.warning("Fuel pump corp deposit failed (corp=" + pump.corpName() + ", pump=" + pump.key()
                        + ", player=" + player.getName() + ", amount=" + cost + "); attempting treasury fallback.");
            }
        }
        if (taxesBridge != null && taxesBridge.isAvailable()
                && config.getBoolean("integrations.citytaxes.route-fuel-to-treasury", false)) {
            boolean ok = taxesBridge.depositToTreasury(player, cost, reason);
            if (!ok && logger != null) {
                logger.warning("Fuel pump treasury deposit failed (pump=" + pump.key()
                        + ", player=" + player.getName() + ", amount=" + cost + ").");
            }
        }
    }

    public boolean handlePumpInteract(
            Player player, Block block, VehicleManager vehicleManager,
            VehicleItemManager itemManager, EconomyBridge economy, FileConfiguration config
    ) {
        FuelPump pump = getPump(block).orElse(null);
        if (pump == null) return false;

        double pricePerLiter = config.getDouble("fuel.types." + pump.fuelType() + ".price-per-liter",
                config.getDouble("fuel.price-per-liter", 3.50));

        // 1. Refill held Jerrycan
        ItemStack held = player.getInventory().getItemInMainHand();
        if (itemManager.getItemKind(held) == VehicleItemManager.ItemKind.JERRYCAN) {
            double cur = itemManager.getJerrycanLiters(held);
            double max = itemManager.getJerrycanMaxLiters(held);
            String canGrade = itemManager.getJerrycanFuelType(held);
            if (cur > 0.05 && !isFuelGradeCompatible(canGrade, pump.fuelType()) && !CityPermissions.isAdmin(player)) {
                com.cityvehicles.message.MessageService.sendOrFallback(messageService, player, "jerrycan-wrong-grade",
                        Map.of("supplied", pump.fuelType(), "current", canGrade != null ? canGrade : "UNKNOWN"),
                        "<red>⛽ Cannot mix <gold>%supplied%</gold> into a <yellow>%current%</yellow> Jerrycan — empty it first!");
                return true;
            }
            double missing = Math.max(0.0, max - cur);
            if (missing < 0.1) {
                player.sendMessage(MM.deserialize("<green>⛽ Your Jerrycan is already full!"));
                return true;
            }
            double cost = missing * pricePerLiter;
            if (cost > 0 && !economy.withdraw(player, cost)) {
                player.sendMessage(MM.deserialize("<red>Insufficient funds! Need <gold>" + economy.format(cost) + "</gold>."));
                return true;
            }
            routeRevenue(player, pump, cost, config);
            itemManager.updateJerrycanMeta(held, pump.fuelType(), max, max);
            player.getWorld().playSound(block.getLocation(), Sound.ITEM_BUCKET_FILL, 1.0f, 1.0f);
            player.sendMessage(MM.deserialize("<green>⛽ Filled Jerrycan (<gold>" + pump.fuelType() + "</gold>) for <green>" + economy.format(cost) + "</green>!"));
            return true;
        }

        // 2. Refuel nearest accessible vehicle within 7 blocks
        ActiveVehicle target = null;
        double bestSq = 7.0 * 7.0;
        for (ActiveVehicle av : vehicleManager.getActiveVehicles()) {
            if (av.isShowroomDisplay() || av.isAmbientTraffic() || av.isAutonomousTransit()) continue;
            if (av.getLocation().getWorld() != player.getWorld()) continue;
            double dSq = av.getLocation().distanceSquared(block.getLocation());
            if (dSq >= bestSq) continue;
            OwnedVehicle ov = av.getOwnedVehicle();
            Garage g = vehicleManager.getGarage(ov.getGarageName()).orElse(null);
            if (CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.RIDE)) {
                bestSq = dSq;
                target = av;
            }
        }
        if (target == null) {
            player.sendMessage(MM.deserialize("<yellow>⛽ Park your vehicle within 7 blocks of this <gold>" + pump.fuelType() + "</gold> pump (or hold a Jerrycan)."));
            return true;
        }

        OwnedVehicle ov = target.getOwnedVehicle();
        VehicleTemplate tpl = target.getTemplate();
        if (tpl.isHumanPowered()) {
            com.cityvehicles.message.MessageService.sendOrFallback(messageService, player, "bicycle-no-fuel",
                    Map.of(), "<green>🚲 This bicycle is pedal-powered and does not take fuel!");
            return true;
        }
        if (tpl.isElectric()) {
            com.cityvehicles.message.MessageService.sendOrFallback(messageService, player, "ev-charger-use",
                    Map.of(), "<aqua>⚡ This is an Electric Vehicle — park near an <gold>EV Charging Station</gold> to recharge!");
            return true;
        }
        String reqGrade = tpl.stats().fuelTypeId();
        if (!isFuelGradeCompatible(reqGrade, pump.fuelType()) && !CityPermissions.isAdmin(player)) {
            com.cityvehicles.message.MessageService.sendOrFallback(messageService, player, "fuel-wrong-grade",
                    Map.of("required", reqGrade, "supplied", pump.fuelType()),
                    "<red>⛽ Wrong fuel grade! Vehicle requires <yellow>%required%</yellow>, this pump dispenses <gold>%supplied%</gold>.");
            return true;
        }
        double maxTank = ov.getEffectiveFuelTankLiters(tpl);
        double needed = Math.max(0.0, maxTank - ov.getCurrentFuel());
        if (needed < 0.1) {
            player.sendMessage(MM.deserialize("<green>⛽ Tank is already 100% full!"));
            return true;
        }
        // When require-minetorio-gasoline is enabled, GASOLINE pumps consume a Minetorio Gasoline canister directly
        if (config.getBoolean("fuel.require-minetorio-gasoline", true)
                && "GASOLINE".equalsIgnoreCase(pump.fuelType())) {
            if (itemManager.isMinetorioGasoline(held)) {
                double liters = Math.min(needed, itemManager.parseMinetorioGasolineLiters(held));
                held.setAmount(held.getAmount() - 1);
                ov.setCurrentFuel(Math.min(maxTank, ov.getCurrentFuel() + liters));
                vehicleManager.saveOwnedVehicle(ov);
                int pct = (int) Math.round((ov.getCurrentFuel() / Math.max(1.0, maxTank)) * 100.0);
                player.getWorld().spawnParticle(Particle.DRIPPING_HONEY, target.getLocation().add(0, 1.0, 0), 10, 0.3, 0.2, 0.3);
                player.getWorld().playSound(block.getLocation(), Sound.ITEM_BUCKET_EMPTY, 0.9f, 1.15f);
                player.sendActionBar(MM.deserialize(String.format(
                        "<green>⛽ +%.1fL (Minetorio Gasoline) <dark_gray>| <gold>%d%%", liters, pct)));
                return true;
            }
            com.cityvehicles.message.MessageService.sendOrFallback(messageService, player, "fuel-gasoline-required",
                    Map.of(), "<red>⛽ Gas pumps require <gold>Minetorio Gasoline</gold> canisters! Hold one or use a Jerrycan.");
            return true;
        }
        double liters = player.isSneaking() ? needed : Math.min(needed, 15.0);
        double cost = liters * pricePerLiter;
        if (cost > 0 && !economy.withdraw(player, cost)) {
            player.sendMessage(MM.deserialize("<red>Insufficient funds! Need <gold>" + economy.format(cost) + "</gold>."));
            return true;
        }
        routeRevenue(player, pump, cost, config);
        ov.setCurrentFuel(ov.getCurrentFuel() + liters);
        vehicleManager.saveOwnedVehicle(ov);
        int pct = (int) Math.round((ov.getCurrentFuel() / Math.max(1.0, maxTank)) * 100.0);
        player.getWorld().spawnParticle(Particle.DRIPPING_HONEY, target.getLocation().add(0, 1.0, 0), 10, 0.3, 0.2, 0.3);
        player.getWorld().playSound(block.getLocation(), Sound.ITEM_BUCKET_EMPTY, 0.9f, 1.15f);
        player.sendActionBar(MM.deserialize(String.format(
                "<green>⛽ +%.1fL (%s) <dark_gray>| <gold>%d%% <dark_gray>| <green>%s",
                liters, pump.fuelType(), pct, economy.format(cost)
        )));
        return true;
    }
}
