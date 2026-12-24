package com.cityvehicles.fuel;

import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.economy.Payments;
import com.cityvehicles.integration.CityCorpBridge;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.permission.CityPermissions;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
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
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Physical Gas Station Fuel Pumps — 100% event-driven ({@code O(1)} block-key lookup, <b>zero</b> tick cost).
 * <p>Supports both unlimited admin pumps ({@code stockLiters = -1}) and player/corporation-owned
 * Minetorio-stocked pumps ({@code stockLiters >= 0}) with configurable price per liter, 5-block vehicle
 * radius, trusted friends, optional free-for-trusted mode, and atomic Vault payouts.
 */
public class FuelPumpManager {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    public static final double DEFAULT_VEHICLE_RADIUS = 5.0;
    public static final double DEFAULT_MAX_STOCK = 2000.0;

    public record FuelPump(
            String worldName,
            int x,
            int y,
            int z,
            String fuelType,
            String corpName,
            UUID ownerUuid,
            double pricePerLiter,
            double stockLiters,
            double maxStockLiters,
            Set<UUID> trustedPlayers,
            boolean freeForTrusted
    ) {
        public FuelPump(String worldName, int x, int y, int z, String fuelType) {
            this(worldName, x, y, z, fuelType, null, null, -1.0, -1.0, DEFAULT_MAX_STOCK, Set.of(), false);
        }

        public FuelPump(String worldName, int x, int y, int z, String fuelType, String corpName) {
            this(worldName, x, y, z, fuelType, corpName, null, -1.0, -1.0, DEFAULT_MAX_STOCK, Set.of(), false);
        }

        public FuelPump {
            trustedPlayers = trustedPlayers == null ? Set.of() : Collections.unmodifiableSet(new HashSet<>(trustedPlayers));
            maxStockLiters = maxStockLiters > 0.0 ? maxStockLiters : DEFAULT_MAX_STOCK;
        }

        public boolean isUnlimited() {
            return stockLiters < 0.0;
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
    private MessageService messageService;

    public FuelPumpManager(Path dataFolder, Logger logger) {
        this.pumpsFile = dataFolder.resolve("pumps.yml");
        this.logger = logger;
    }

    public void setEconomyBridges(CityTaxesBridge taxesBridge, CityCorpBridge corpBridge) {
        this.taxesBridge = taxesBridge;
        this.corpBridge = corpBridge;
    }

    public void setMessageService(MessageService messageService) {
        this.messageService = messageService;
    }

    public static boolean isFuelGradeCompatible(String requiredGrade, String suppliedGrade) {
        if (requiredGrade == null || requiredGrade.isBlank() || suppliedGrade == null || suppliedGrade.isBlank()) {
            return true;
        }
        return requiredGrade.trim().equalsIgnoreCase(suppliedGrade.trim());
    }

    public static boolean canManagePump(Player player, FuelPump pump) {
        if (player == null || pump == null) return false;
        if (CityPermissions.isAdmin(player)) return true;
        UUID uid = player.getUniqueId();
        return uid.equals(pump.ownerUuid()) || pump.trustedPlayers().contains(uid);
    }

    public static boolean isFreeFuelFor(UUID playerUuid, FuelPump pump) {
        if (playerUuid == null || pump == null || pump.ownerUuid() == null) return false;
        if (playerUuid.equals(pump.ownerUuid())) return true;
        return pump.freeForTrusted() && pump.trustedPlayers().contains(playerUuid);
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
                UUID owner = null;
                String ownerStr = s.getString("owner", null);
                if (ownerStr != null && !ownerStr.isBlank()) {
                    try { owner = UUID.fromString(ownerStr.trim()); } catch (IllegalArgumentException ignored) {}
                }
                double price = s.contains("price-per-liter") ? s.getDouble("price-per-liter", -1.0) : -1.0;
                double stock = s.contains("stock-liters") ? s.getDouble("stock-liters", -1.0) : -1.0;
                double maxStock = s.getDouble("max-stock-liters", DEFAULT_MAX_STOCK);
                Set<UUID> trusted = new HashSet<>();
                for (String raw : s.getStringList("trusted")) {
                    try { trusted.add(UUID.fromString(raw.trim())); } catch (IllegalArgumentException ignored) {}
                }
                boolean freeTrusted = s.getBoolean("free-for-trusted", false);
                FuelPump pump = new FuelPump(
                        s.getString("world", "world"),
                        s.getInt("x"), s.getInt("y"), s.getInt("z"),
                        s.getString("fuel-type", "GASOLINE").toUpperCase(Locale.ROOT),
                        corp, owner, price, stock, maxStock, trusted, freeTrusted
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
                if (p.ownerUuid() != null) {
                    yaml.set(base + ".owner", p.ownerUuid().toString());
                }
                if (p.pricePerLiter() >= 0.0) {
                    yaml.set(base + ".price-per-liter", p.pricePerLiter());
                }
                if (!p.isUnlimited()) {
                    yaml.set(base + ".stock-liters", Math.round(p.stockLiters() * 100.0) / 100.0);
                    yaml.set(base + ".max-stock-liters", p.maxStockLiters());
                }
                if (!p.trustedPlayers().isEmpty()) {
                    yaml.set(base + ".trusted", p.trustedPlayers().stream().map(UUID::toString).sorted().toList());
                }
                if (p.freeForTrusted()) {
                    yaml.set(base + ".free-for-trusted", true);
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

    /** Creates a player-owned Minetorio-stocked gas pump starting at {@code 0.0L} stock. */
    public FuelPump addPlayerPump(String worldName, int x, int y, int z, UUID ownerUuid, double initialPrice, double maxStock) {
        FuelPump pump = new FuelPump(
                worldName, x, y, z, "GASOLINE", null, ownerUuid,
                initialPrice, 0.0, maxStock > 0.0 ? maxStock : DEFAULT_MAX_STOCK,
                Set.of(), false
        );
        pumps.put(pump.key(), pump);
        save();
        return pump;
    }

    public boolean removePump(String worldName, int x, int y, int z) {
        boolean removed = pumps.remove(worldName + ":" + x + ":" + y + ":" + z) != null;
        if (removed) save();
        return removed;
    }

    /** Deposits up to {@code liters} into a stocked pump and returns the actual amount stored. */
    public double depositStock(FuelPump pump, double liters) {
        if (pump == null || pump.isUnlimited() || liters <= 0.0) return 0.0;
        double space = Math.max(0.0, pump.maxStockLiters() - pump.stockLiters());
        double added = Math.min(space, liters);
        if (added <= 0.001) return 0.0;
        FuelPump updated = new FuelPump(
                pump.worldName(), pump.x(), pump.y(), pump.z(), pump.fuelType(),
                pump.corpName(), pump.ownerUuid(), pump.pricePerLiter(),
                pump.stockLiters() + added, pump.maxStockLiters(),
                pump.trustedPlayers(), pump.freeForTrusted()
        );
        pumps.put(updated.key(), updated);
        save();
        return added;
    }

    /** Deducts {@code liters} from a stocked pump (no-op for unlimited admin pumps). */
    public void consumeStock(FuelPump pump, double liters) {
        if (pump == null || pump.isUnlimited() || liters <= 0.0) return;
        double next = Math.max(0.0, pump.stockLiters() - liters);
        FuelPump updated = new FuelPump(
                pump.worldName(), pump.x(), pump.y(), pump.z(), pump.fuelType(),
                pump.corpName(), pump.ownerUuid(), pump.pricePerLiter(),
                next, pump.maxStockLiters(),
                pump.trustedPlayers(), pump.freeForTrusted()
        );
        pumps.put(updated.key(), updated);
        save();
    }

    public FuelPump updatePumpConfig(FuelPump pump, Double newPrice, String newCorp, Boolean freeForTrusted, UUID addTrust, UUID removeTrust) {
        if (pump == null) return null;
        Set<UUID> trusted = new HashSet<>(pump.trustedPlayers());
        if (addTrust != null) trusted.add(addTrust);
        if (removeTrust != null) trusted.remove(removeTrust);
        String corp = newCorp == null ? pump.corpName() : (newCorp.isBlank() || "none".equalsIgnoreCase(newCorp) ? null : newCorp.trim());
        FuelPump updated = new FuelPump(
                pump.worldName(), pump.x(), pump.y(), pump.z(), pump.fuelType(),
                corp, pump.ownerUuid(),
                newPrice != null ? Math.max(0.0, newPrice) : pump.pricePerLiter(),
                pump.stockLiters(), pump.maxStockLiters(),
                trusted,
                freeForTrusted != null ? freeForTrusted : pump.freeForTrusted()
        );
        pumps.put(updated.key(), updated);
        save();
        return updated;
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

    /** Finds the nearest fuel pump within {@code maxRadius} blocks of the player (for {@code /v pump}). */
    public Optional<FuelPump> findNearestPump(String worldName, double x, double y, double z, double maxRadius) {
        FuelPump best = null;
        double bestSq = maxRadius * maxRadius;
        for (FuelPump p : pumps.values()) {
            if (!p.worldName().equals(worldName)) continue;
            double dx = (p.x() + 0.5) - x;
            double dy = (p.y() + 0.5) - y;
            double dz = (p.z() + 0.5) - z;
            double dSq = dx * dx + dy * dy + dz * dz;
            if (dSq <= bestSq) {
                bestSq = dSq;
                best = p;
            }
        }
        return Optional.ofNullable(best);
    }

    /** Atomically charges the payer and routes revenue to Corp, Pump Owner, or Treasury (refunding on failure). */
    private boolean chargeAndRouteRevenue(Player player, FuelPump pump, OwnedVehicle ov, double cost, EconomyBridge economy, FileConfiguration config) {
        if (cost <= 0.0) return true;
        if (economy == null || !economy.isAvailable()) {
            player.sendMessage(MM.deserialize("<red>Economy service is unavailable right now."));
            return false;
        }
        String reason = "Fuel pump (" + pump.fuelType() + ") @" + pump.key();
        if (pump.corpName() != null && !pump.corpName().isBlank() && corpBridge != null) {
            if (!economy.withdraw(player, cost)) {
                player.sendMessage(MM.deserialize("<red>Insufficient funds! Need <gold>" + economy.format(cost) + "</gold>."));
                return false;
            }
            if (corpBridge.depositToCorporation(pump.corpName(), player, cost, reason)) {
                return true;
            }
            boolean refunded = economy.deposit(player, cost);
            if (logger != null) {
                logger.warning("Fuel pump corp deposit failed (corp=" + pump.corpName() + ", pump=" + pump.key()
                        + ", amount=" + cost + "); refund " + (refunded ? "SUCCEEDED" : "FAILED"));
            }
            player.sendMessage(MM.deserialize("<red>Payment failed — refunded <gold>" + economy.format(cost) + "</gold>."));
            return false;
        }
        if (pump.ownerUuid() != null && !pump.ownerUuid().equals(player.getUniqueId())) {
            var res = Payments.transferPlayerToPlayer(
                    economy, player, Bukkit.getOfflinePlayer(pump.ownerUuid()),
                    cost, null, "FUEL_PUMP", ov, pump.key(), logger);
            if (!res.success()) {
                player.sendMessage(MM.deserialize("withdraw_failed".equals(res.failureReason())
                        ? "<red>Insufficient funds! Need <gold>" + economy.format(cost) + "</gold>."
                        : "<red>Payment failed — your balance was refunded."));
                return false;
            }
            return true;
        }
        boolean routeTreasury = config.getBoolean("integrations.citytaxes.route-fuel-to-treasury", false);
        var res = Payments.transferToTreasury(
                economy, routeTreasury ? taxesBridge : null, player, cost, reason, null, "FUEL_PUMP", ov, logger);
        if (!res.success()) {
            player.sendMessage(MM.deserialize("withdraw_failed".equals(res.failureReason())
                    ? "<red>Insufficient funds! Need <gold>" + economy.format(cost) + "</gold>."
                    : "<red>Payment failed — your balance was refunded."));
            return false;
        }
        return true;
    }

    public void sendPumpInfo(Player player, FuelPump pump, EconomyBridge economy, FileConfiguration config) {
        double defaultPrice = config.getDouble("fuel.types." + pump.fuelType() + ".price-per-liter",
                config.getDouble("fuel.price-per-liter", 3.50));
        double price = pump.pricePerLiter() >= 0.0 ? pump.pricePerLiter() : defaultPrice;
        String stockStr = pump.isUnlimited()
                ? "<aqua>Unlimited (Admin)</aqua>"
                : String.format("<gold>%.1fL / %.0fL</gold>", pump.stockLiters(), pump.maxStockLiters());
        String payout = pump.corpName() != null ? "<light_purple>corp:" + pump.corpName() + "</light_purple>"
                : (pump.ownerUuid() != null ? "<white>" + String.valueOf(Bukkit.getOfflinePlayer(pump.ownerUuid()).getName()) + "</white>" : "<gray>Server / Treasury</gray>");
        player.sendMessage(MM.deserialize(
                "<gold>⛽ Gas Pump Info</gold> <dark_gray>(" + pump.x() + ", " + pump.y() + ", " + pump.z() + ")</dark_gray>\n"
                        + " <gray>• Stock: " + stockStr + " <dark_gray>| <gray>Price: <green>" + economy.format(price) + "/L</green>\n"
                        + " <gray>• Payout: " + payout + " <dark_gray>| <gray>Trusted: <white>" + pump.trustedPlayers().size()
                        + "</white> <gray>(Free: " + (pump.freeForTrusted() ? "<green>ON</green>" : "<red>OFF</red>") + ")\n"
                        + " <gray>• Config: <yellow>/v pump <info|price|corp|trust|free></yellow>"
        ));
    }

    public boolean handlePumpInteract(
            Player player, Block block, VehicleManager vehicleManager,
            VehicleItemManager itemManager, EconomyBridge economy, FileConfiguration config
    ) {
        FuelPump pump = getPump(block).orElse(null);
        if (pump == null) return false;

        double defaultPrice = config.getDouble("fuel.types." + pump.fuelType() + ".price-per-liter",
                config.getDouble("fuel.price-per-liter", 3.50));
        double unitPrice = pump.pricePerLiter() >= 0.0 ? pump.pricePerLiter() : defaultPrice;
        double radius = Math.max(1.5, config.getDouble("fuel.pump.vehicle-radius", DEFAULT_VEHICLE_RADIUS));

        ItemStack held = player.getInventory().getItemInMainHand();

        // 0. Owner / Trusted restocking stocked pump with Minetorio Gasoline
        if (!pump.isUnlimited() && itemManager.isMinetorioGasoline(held) && canManagePump(player, pump)) {
            double avail = itemManager.parseMinetorioGasolineLiters(held);
            double added = depositStock(pump, avail);
            if (added <= 0.001) {
                player.sendMessage(MM.deserialize("<yellow>⛽ This pump's tank is already full!"));
                return true;
            }
            itemManager.consumePartialMinetorioGasoline(player, held, added);
            FuelPump refreshed = getPump(block).orElse(pump);
            player.getWorld().playSound(block.getLocation(), Sound.ITEM_BUCKET_FILL, 1.0f, 1.0f);
            MessageService.sendOrFallback(messageService, player, "pump-stocked",
                    Map.of("added", String.format("%.1f", added),
                            "stock", String.format("%.1f", refreshed.stockLiters()),
                            "max", String.format("%.0f", refreshed.maxStockLiters())),
                    "<green>⛽ Added <gold>%added%L</gold> to pump! Stock: <yellow>%stock%/%max%L</yellow>");
            return true;
        }

        // 0b. Owner Shift+Right-Click without gasoline shows pump info
        if (player.isSneaking() && canManagePump(player, pump)
                && itemManager.getItemKind(held) != VehicleItemManager.ItemKind.JERRYCAN
                && !itemManager.isMinetorioGasoline(held)) {
            sendPumpInfo(player, pump, economy, config);
            return true;
        }

        // 1. Refill held Jerrycan from pump
        if (itemManager.getItemKind(held) == VehicleItemManager.ItemKind.JERRYCAN) {
            if (!pump.isUnlimited() && pump.stockLiters() < 0.1) {
                MessageService.sendOrFallback(messageService, player, "pump-out-of-stock",
                        Map.of(), "<red>⛽ This gas pump is out of fuel stock! Restock it with <yellow>Minetorio Gasoline</yellow>.");
                return true;
            }
            double cur = itemManager.getJerrycanLiters(held);
            double max = itemManager.getJerrycanMaxLiters(held);
            String canGrade = itemManager.getJerrycanFuelType(held);
            if (cur > 0.05 && !isFuelGradeCompatible(canGrade, pump.fuelType()) && !CityPermissions.isAdmin(player)) {
                MessageService.sendOrFallback(messageService, player, "jerrycan-wrong-grade",
                        Map.of("supplied", pump.fuelType(), "current", canGrade != null ? canGrade : "UNKNOWN"),
                        "<red>⛽ Cannot mix <gold>%supplied%</gold> into a <yellow>%current%</yellow> Jerrycan — empty it first!");
                return true;
            }
            double missing = Math.max(0.0, max - cur);
            if (missing < 0.1) {
                player.sendMessage(MM.deserialize("<green>⛽ Your Jerrycan is already full!"));
                return true;
            }
            double fillAmount = pump.isUnlimited() ? missing : Math.min(missing, pump.stockLiters());
            double cost = isFreeFuelFor(player.getUniqueId(), pump) ? 0.0 : Math.round(fillAmount * unitPrice * 100.0) / 100.0;
            if (!chargeAndRouteRevenue(player, pump, null, cost, economy, config)) return true;
            consumeStock(pump, fillAmount);
            itemManager.updateJerrycanMeta(held, pump.fuelType(), cur + fillAmount, max);
            player.getWorld().playSound(block.getLocation(), Sound.ITEM_BUCKET_FILL, 1.0f, 1.0f);
            player.sendMessage(MM.deserialize(String.format(
                    "<green>⛽ Filled <gold>%.1fL</gold> into Jerrycan for <green>%s</green>!",
                    fillAmount, cost <= 0.0 ? "Free" : economy.format(cost))));
            return true;
        }

        // 2. Refuel nearest accessible vehicle within configurable radius (default 5 blocks)
        ActiveVehicle target = null;
        double bestSq = radius * radius;
        for (ActiveVehicle av : vehicleManager.getActiveVehicles()) {
            if (av.isShowroomDisplay() || av.isAmbientTraffic() || av.isAutonomousTransit()) continue;
            if (av.getLocation().getWorld() != player.getWorld()) continue;
            double dSq = av.getLocation().distanceSquared(block.getLocation().add(0.5, 0.5, 0.5));
            if (dSq > bestSq) continue;
            OwnedVehicle ov = av.getOwnedVehicle();
            Garage g = vehicleManager.getGarage(ov.getGarageName()).orElse(null);
            if (CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.RIDE)) {
                bestSq = dSq;
                target = av;
            }
        }
        if (target == null) {
            player.sendMessage(MM.deserialize(String.format(
                    "<yellow>⛽ Park your vehicle within <gold>%.0f</gold> blocks of this <gold>%s</gold> pump.",
                    radius, pump.fuelType())));
            return true;
        }

        OwnedVehicle ov = target.getOwnedVehicle();
        VehicleTemplate tpl = target.getTemplate();
        if (tpl.isHumanPowered()) {
            MessageService.sendOrFallback(messageService, player, "bicycle-no-fuel",
                    Map.of(), "<green>🚲 This bicycle is pedal-powered and does not take fuel!");
            return true;
        }
        if (tpl.isElectric()) {
            MessageService.sendOrFallback(messageService, player, "ev-charger-use",
                    Map.of(), "<aqua>⚡ This is an Electric Vehicle — park near an <gold>EV Charging Station</gold> to recharge!");
            return true;
        }
        String reqGrade = tpl.stats().fuelTypeId();
        if (!isFuelGradeCompatible(reqGrade, pump.fuelType()) && !CityPermissions.isAdmin(player)) {
            MessageService.sendOrFallback(messageService, player, "fuel-wrong-grade",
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

        // If player is explicitly holding a Minetorio Gasoline canister at an unlimited pump, allow partial pour directly
        if (pump.isUnlimited() && itemManager.isMinetorioGasoline(held)) {
            double avail = itemManager.parseMinetorioGasolineLiters(held);
            double liters = Math.min(needed, avail);
            itemManager.consumePartialMinetorioGasoline(player, held, liters);
            ov.setCurrentFuel(Math.min(maxTank, ov.getCurrentFuel() + liters));
            vehicleManager.saveOwnedVehicle(ov);
            int pct = (int) Math.round((ov.getCurrentFuel() / Math.max(1.0, maxTank)) * 100.0);
            player.getWorld().spawnParticle(Particle.DRIPPING_HONEY, target.getLocation().add(0, 1.0, 0), 10, 0.3, 0.2, 0.3);
            player.getWorld().playSound(block.getLocation(), Sound.ITEM_BUCKET_EMPTY, 0.9f, 1.15f);
            player.sendActionBar(MM.deserialize(String.format("<green>⛽ +%.1fL (Minetorio Gasoline) <dark_gray>| <gold>%d%%", liters, pct)));
            return true;
        }

        if (!pump.isUnlimited() && pump.stockLiters() < 0.1) {
            MessageService.sendOrFallback(messageService, player, "pump-out-of-stock",
                    Map.of(), "<red>⛽ This gas pump is out of fuel stock! Restock it with <yellow>Minetorio Gasoline</yellow>.");
            return true;
        }

        double maxPour = player.isSneaking() ? needed : Math.min(needed, 15.0);
        double liters = pump.isUnlimited() ? maxPour : Math.min(maxPour, pump.stockLiters());
        double cost = isFreeFuelFor(player.getUniqueId(), pump) ? 0.0 : Math.round(liters * unitPrice * 100.0) / 100.0;
        if (!chargeAndRouteRevenue(player, pump, ov, cost, economy, config)) return true;

        consumeStock(pump, liters);
        ov.setCurrentFuel(Math.min(maxTank, ov.getCurrentFuel() + liters));
        vehicleManager.saveOwnedVehicle(ov);
        int pct = (int) Math.round((ov.getCurrentFuel() / Math.max(1.0, maxTank)) * 100.0);
        FuelPump refreshed = getPump(block).orElse(pump);
        String stockNote = refreshed.isUnlimited() ? "" : String.format(" <dark_gray>| <gray>Stock: %.0fL", refreshed.stockLiters());
        player.getWorld().spawnParticle(Particle.DRIPPING_HONEY, target.getLocation().add(0, 1.0, 0), 10, 0.3, 0.2, 0.3);
        player.getWorld().playSound(block.getLocation(), Sound.ITEM_BUCKET_EMPTY, 0.9f, 1.15f);
        player.sendActionBar(MM.deserialize(String.format(
                "<green>⛽ +%.1fL (%s) <dark_gray>| <gold>%d%% <dark_gray>| <green>%s%s",
                liters, pump.fuelType(), pct, cost <= 0.0 ? "Free" : economy.format(cost), stockNote
        )));
        return true;
    }
}
