package com.cityvehicles.fuel;

import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.economy.Payments;
import com.cityvehicles.integration.CityCorpBridge;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.integration.MinetorioBridge;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.permission.CityPermissions;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Proximity-based EV Charging Stations persisted in {@code chargers.yml}.
 * <p>Supports player-placed EV Charger heads (which must sit directly on top of a Minetorio Battery
 * and draw real power from the battery/PowerGrid), admin-registered chargers, and passive copper bulb
 * / lightning rod pads sitting on Minetorio Batteries. Includes configurable fee + free-for-network/friends.
 */
public class EvChargerManager {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    public record EvCharger(
            String worldName,
            int x,
            int y,
            int z,
            double radius,
            UUID ownerUuid,
            String corpName,
            double pricePerUnit,
            boolean freeForNetwork,
            Set<UUID> trustedPlayers,
            boolean requiresBatteryPower
    ) {
        public EvCharger(String worldName, int x, int y, int z, double radius) {
            this(worldName, x, y, z, radius, null, null, 0.0, true, Set.of(), false);
        }

        public EvCharger {
            radius = Math.max(1.5, radius);
            pricePerUnit = Math.max(0.0, pricePerUnit);
            trustedPlayers = trustedPlayers == null ? Set.of() : Collections.unmodifiableSet(new HashSet<>(trustedPlayers));
        }

        public String key() {
            return worldName + ":" + x + ":" + y + ":" + z;
        }
    }

    private static final long PASSIVE_SCAN_TTL_MS = 15_000L;

    private record CachedPassiveScan(String worldName, int bx, int by, int bz, Location foundLoc, long scannedAtMs) {}

    private final Path chargersFile;
    private final Logger logger;
    private final Map<String, EvCharger> chargers = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastNoPowerWarnMs = new ConcurrentHashMap<>();
    private final Map<UUID, CachedPassiveScan> passiveScanCache = new ConcurrentHashMap<>();
    private MessageService messageService;
    private MinetorioBridge minetorioBridge;
    private EconomyBridge economyBridge;
    private CityCorpBridge corpBridge;
    private CityTaxesBridge taxesBridge;
    private com.cityvehicles.ops.PerformanceMonitor performanceMonitor;

    public EvChargerManager(Path dataFolder, Logger logger) {
        this.chargersFile = dataFolder.resolve("chargers.yml");
        this.logger = logger;
    }

    public void setPerformanceMonitor(com.cityvehicles.ops.PerformanceMonitor performanceMonitor) {
        this.performanceMonitor = performanceMonitor;
    }

    public void clearCache(UUID vehicleUuid) {
        if (vehicleUuid != null) {
            passiveScanCache.remove(vehicleUuid);
        }
    }

    public void setMessageService(MessageService messageService) {
        this.messageService = messageService;
    }

    public void setMinetorioBridge(MinetorioBridge minetorioBridge) {
        this.minetorioBridge = minetorioBridge;
    }

    public void setEconomyBridges(EconomyBridge economyBridge, CityCorpBridge corpBridge, CityTaxesBridge taxesBridge) {
        this.economyBridge = economyBridge;
        this.corpBridge = corpBridge;
        this.taxesBridge = taxesBridge;
    }

    public static boolean canManageCharger(Player player, EvCharger charger) {
        if (player == null || charger == null) return false;
        if (CityPermissions.isAdmin(player)) return true;
        UUID uid = player.getUniqueId();
        return uid.equals(charger.ownerUuid()) || charger.trustedPlayers().contains(uid);
    }

    /** Pure testable free-charging rule for EV owners, trusted friends, and Minetorio network members. */
    public static boolean isFreeChargingFor(UUID playerUuid, EvCharger charger, boolean isMinetorioNetworkMember) {
        if (charger == null || charger.pricePerUnit() <= 0.0) return true;
        if (playerUuid == null) return false;
        if (playerUuid.equals(charger.ownerUuid())) return true;
        return charger.freeForNetwork() && (charger.trustedPlayers().contains(playerUuid) || isMinetorioNetworkMember);
    }

    public void load() {
        chargers.clear();
        if (!Files.isRegularFile(chargersFile)) return;
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(chargersFile.toFile());
            ConfigurationSection root = yaml.getConfigurationSection("chargers");
            if (root == null) return;
            for (String k : root.getKeys(false)) {
                ConfigurationSection s = root.getConfigurationSection(k);
                if (s == null) continue;
                UUID owner = null;
                String ownerStr = s.getString("owner", null);
                if (ownerStr != null && !ownerStr.isBlank()) {
                    try { owner = UUID.fromString(ownerStr.trim()); } catch (IllegalArgumentException ignored) {}
                }
                String corp = s.getString("corp", null);
                if (corp != null && corp.isBlank()) corp = null;
                Set<UUID> trusted = new HashSet<>();
                for (String raw : s.getStringList("trusted")) {
                    try { trusted.add(UUID.fromString(raw.trim())); } catch (IllegalArgumentException ignored) {}
                }
                EvCharger c = new EvCharger(
                        s.getString("world", "world"),
                        s.getInt("x"), s.getInt("y"), s.getInt("z"),
                        Math.max(1.5, s.getDouble("radius", 5.0)),
                        owner, corp,
                        Math.max(0.0, s.getDouble("price-per-unit", 0.0)),
                        s.getBoolean("free-for-network", true),
                        trusted,
                        s.getBoolean("requires-battery-power", false)
                );
                chargers.put(c.key(), c);
            }
            if (logger != null && !chargers.isEmpty()) {
                logger.info("Loaded " + chargers.size() + " EV charging stations from chargers.yml.");
            }
        } catch (Exception e) {
            if (logger != null) logger.warning("Failed to load chargers.yml: " + e.getMessage());
        }
    }

    public void save() {
        try {
            Files.createDirectories(chargersFile.getParent());
            YamlConfiguration yaml = new YamlConfiguration();
            int i = 0;
            for (EvCharger c : chargers.values()) {
                String base = "chargers.c" + (++i);
                yaml.set(base + ".world", c.worldName());
                yaml.set(base + ".x", c.x());
                yaml.set(base + ".y", c.y());
                yaml.set(base + ".z", c.z());
                yaml.set(base + ".radius", c.radius());
                if (c.ownerUuid() != null) yaml.set(base + ".owner", c.ownerUuid().toString());
                if (c.corpName() != null && !c.corpName().isBlank()) yaml.set(base + ".corp", c.corpName());
                if (c.pricePerUnit() > 0.0) yaml.set(base + ".price-per-unit", c.pricePerUnit());
                yaml.set(base + ".free-for-network", c.freeForNetwork());
                if (!c.trustedPlayers().isEmpty()) {
                    yaml.set(base + ".trusted", c.trustedPlayers().stream().map(UUID::toString).sorted().toList());
                }
                if (c.requiresBatteryPower()) yaml.set(base + ".requires-battery-power", true);
            }
            yaml.save(chargersFile.toFile());
        } catch (Exception e) {
            if (logger != null) logger.warning("Failed to save chargers.yml: " + e.getMessage());
        }
    }

    public EvCharger addCharger(String worldName, int x, int y, int z, double radius) {
        EvCharger c = new EvCharger(worldName, x, y, z, radius);
        chargers.put(c.key(), c);
        save();
        return c;
    }

    public EvCharger addPlayerCharger(String worldName, int x, int y, int z, double radius, UUID ownerUuid, double defaultPrice, boolean requiresBattery) {
        EvCharger c = new EvCharger(worldName, x, y, z, radius, ownerUuid, null, defaultPrice, true, Set.of(), requiresBattery);
        chargers.put(c.key(), c);
        save();
        return c;
    }

    public EvCharger updateChargerConfig(EvCharger c, Double newPrice, String newCorp, Boolean freeForNetwork, UUID addTrust, UUID removeTrust) {
        if (c == null) return null;
        Set<UUID> trusted = new HashSet<>(c.trustedPlayers());
        if (addTrust != null) trusted.add(addTrust);
        if (removeTrust != null) trusted.remove(removeTrust);
        String corp = newCorp == null ? c.corpName() : (newCorp.isBlank() || "none".equalsIgnoreCase(newCorp) ? null : newCorp.trim());
        EvCharger updated = new EvCharger(
                c.worldName(), c.x(), c.y(), c.z(), c.radius(),
                c.ownerUuid(), corp,
                newPrice != null ? Math.max(0.0, newPrice) : c.pricePerUnit(),
                freeForNetwork != null ? freeForNetwork : c.freeForNetwork(),
                trusted,
                c.requiresBatteryPower()
        );
        chargers.put(updated.key(), updated);
        save();
        return updated;
    }

    public boolean removeCharger(String worldName, int x, int y, int z) {
        boolean removed = chargers.remove(worldName + ":" + x + ":" + y + ":" + z) != null;
        if (removed) save();
        return removed;
    }

    public Optional<EvCharger> getCharger(Block block) {
        if (block == null) return Optional.empty();
        return getCharger(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
    }

    public Optional<EvCharger> getCharger(String worldName, int x, int y, int z) {
        return Optional.ofNullable(chargers.get(worldName + ":" + x + ":" + y + ":" + z));
    }

    public Collection<EvCharger> getAllChargers() {
        return Collections.unmodifiableCollection(chargers.values());
    }

    /** Pure testable proximity lookup for registered EV charging stations. */
    public Optional<EvCharger> findChargerInRange(String worldName, double x, double y, double z) {
        if (worldName == null || chargers.isEmpty()) return Optional.empty();
        for (EvCharger c : chargers.values()) {
            if (!c.worldName().equals(worldName)) continue;
            double dx = (c.x() + 0.5) - x;
            double dy = (c.y() + 0.5) - y;
            double dz = (c.z() + 0.5) - z;
            if ((dx * dx + dy * dy + dz * dz) <= (c.radius() * c.radius())) {
                return Optional.of(c);
            }
        }
        return Optional.empty();
    }

    public Optional<EvCharger> findNearestCharger(String worldName, double x, double y, double z, double maxRadius) {
        EvCharger best = null;
        double bestSq = maxRadius * maxRadius;
        for (EvCharger c : chargers.values()) {
            if (!c.worldName().equals(worldName)) continue;
            double dx = (c.x() + 0.5) - x;
            double dy = (c.y() + 0.5) - y;
            double dz = (c.z() + 0.5) - z;
            double dSq = dx * dx + dy * dy + dz * dz;
            if (dSq <= bestSq) {
                bestSq = dSq;
                best = c;
            }
        }
        return Optional.ofNullable(best);
    }

    /** Shows battery power, pricing, and network/friend settings when right-clicking a registered EV charger. */
    public boolean handleChargerInteract(Player player, Block block, FileConfiguration config) {
        EvCharger c = getCharger(block).orElse(null);
        if (c == null) return false;
        sendChargerInfo(player, c);
        return true;
    }

    public void sendChargerInfo(Player player, EvCharger c) {
        String powerStatus = "<gray>Standalone / Admin</gray>";
        World w = Bukkit.getWorld(c.worldName());
        if (w != null && minetorioBridge != null && minetorioBridge.isAvailable()) {
            Location below = new Location(w, c.x(), c.y() - 1, c.z());
            if (minetorioBridge.isBatteryBlock(below)) {
                int stored = minetorioBridge.getBatteryStoredPower(below);
                int cap = minetorioBridge.getBatteryCapacity(below);
                powerStatus = (stored > 0 ? "<green>" : "<red>") + stored + " / " + cap + " ⚡";
            } else if (c.requiresBatteryPower()) {
                powerStatus = "<red>No Minetorio Battery below!</red>";
            }
        }
        String priceStr = c.pricePerUnit() <= 0.0 ? "<green>Free</green>"
                : (economyBridge != null ? "<gold>" + economyBridge.format(c.pricePerUnit()) + "/unit</gold>" : String.format("$%.2f/unit", c.pricePerUnit()));
        player.sendMessage(MM.deserialize(
                "<aqua>⚡ EV Charging Station</aqua> <dark_gray>(" + c.x() + ", " + c.y() + ", " + c.z() + ")</dark_gray>\n"
                        + " <gray>• Power: " + powerStatus + " <dark_gray>| <gray>Radius: <white>" + String.format("%.1fm", c.radius()) + "</white>\n"
                        + " <gray>• Fee: " + priceStr + " <dark_gray>| <gray>Free for Network/Friends: "
                        + (c.freeForNetwork() ? "<green>ON</green>" : "<red>OFF</red>") + " <gray>(Trusted: <white>" + c.trustedPlayers().size() + "</white>)\n"
                        + " <gray>• Config: <yellow>/v charger <info|price|free|trust|corp></yellow>"
        ));
    }

    /** Finds a passive copper bulb / lightning rod block nearby (cached per vehicle cell for 15s). */
    private Location findNearbyPassiveChargerCached(UUID vehicleUuid, World world, Location loc, boolean requireBattery, long nowMs) {
        String worldName = world.getName();
        int bx = loc.getBlockX();
        int by = loc.getBlockY();
        int bz = loc.getBlockZ();
        CachedPassiveScan cached = passiveScanCache.get(vehicleUuid);
        if (cached != null
                && worldName.equals(cached.worldName())
                && bx == cached.bx() && by == cached.by() && bz == cached.bz()
                && (nowMs - cached.scannedAtMs()) < PASSIVE_SCAN_TTL_MS) {
            return cached.foundLoc();
        }
        Location found = findNearbyPassiveCharger(world, loc, requireBattery);
        passiveScanCache.put(vehicleUuid, new CachedPassiveScan(worldName, bx, by, bz, found, nowMs));
        return found;
    }

    /** Finds a passive copper bulb / lightning rod block nearby (preferring one placed on top of a Minetorio Battery). */
    private Location findNearbyPassiveCharger(World world, Location loc, boolean requireBattery) {
        int bx = loc.getBlockX();
        int by = loc.getBlockY();
        int bz = loc.getBlockZ();
        boolean mtOnline = minetorioBridge != null && minetorioBridge.isAvailable();
        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = -1; dy <= 2; dy++) {
                for (int dz = -3; dz <= 3; dz++) {
                    Block b = world.getBlockAt(bx + dx, by + dy, bz + dz);
                    Material m = b.getType();
                    if (m != Material.COPPER_BULB && m != Material.WAXED_COPPER_BULB && m != Material.LIGHTNING_ROD) continue;
                    if (mtOnline && requireBattery) {
                        Location below = b.getLocation().subtract(0, 1, 0);
                        if (!minetorioBridge.isBatteryBlock(below)) continue;
                    }
                    return b.getLocation();
                }
            }
        }
        return null;
    }

    /** 1 Hz EV proximity charging loop drawing real Minetorio battery power when present. */
    public void tickChargers(VehicleManager vehicleManager, FileConfiguration config) {
        if (vehicleManager == null || config == null) return;
        long startNs = System.nanoTime();
        double rate = Math.max(0.5, config.getDouble("ev-charger.charge-liters-per-second", 4.0));
        int powerPerSecond = Math.max(0, config.getInt("ev-charger.power-per-second", 50));
        boolean detectPassive = config.getBoolean("ev-charger.detect-minetorio-batteries", true);
        boolean requireBatteryBelow = config.getBoolean("ev-charger.require-minetorio-battery-below", true);
        if (chargers.isEmpty() && !detectPassive) return;

        boolean mtOnline = minetorioBridge != null && minetorioBridge.isAvailable();
        long nowMs = System.currentTimeMillis();
        Set<UUID> seenEvs = new HashSet<>();

        for (ActiveVehicle av : vehicleManager.getActiveVehicles()) {
            if (av.isShowroomDisplay() || av.isAmbientTraffic() || av.isAutonomousTransit()) continue;
            VehicleTemplate tpl = av.getTemplate();
            if (tpl == null || !tpl.isElectric()) continue;
            seenEvs.add(av.getVehicleUuid());
            if (Math.abs(av.getCurrentSpeedKmh()) > 2.0) continue;

            OwnedVehicle ov = av.getOwnedVehicle();
            double maxTank = ov.getEffectiveFuelTankLiters(tpl);
            if (ov.getCurrentFuel() >= maxTank - 0.05) continue;

            Location loc = av.getLocation();
            World world = loc.getWorld();
            if (world == null) continue;

            EvCharger registered = findChargerInRange(world.getName(), loc.getX(), loc.getY(), loc.getZ()).orElse(null);
            Location sourceBlockLoc = null;
            if (registered != null) {
                sourceBlockLoc = new Location(world, registered.x(), registered.y(), registered.z());
            } else if (detectPassive) {
                sourceBlockLoc = findNearbyPassiveChargerCached(av.getVehicleUuid(), world, loc, requireBatteryBelow, nowMs);
            }
            if (sourceBlockLoc == null) continue;

            Player notify = av.getDriver();
            if (notify == null && ov.getOwnerUuid() != null && Bukkit.getServer() != null) {
                Player owner = Bukkit.getPlayer(ov.getOwnerUuid());
                if (owner != null && owner.getWorld() == world && owner.getLocation().distanceSquared(loc) <= 64.0) {
                    notify = owner;
                }
            }
            Player payer = av.getDriver() != null ? av.getDriver() : notify;

            // Check & drain real Minetorio Battery power directly underneath the charger
            Location belowBattery = sourceBlockLoc.clone().subtract(0, 1, 0);
            boolean mustDrain = mtOnline && powerPerSecond > 0
                    && ((registered != null && registered.requiresBatteryPower())
                        || (registered == null && requireBatteryBelow)
                        || minetorioBridge.isBatteryBlock(belowBattery));
            boolean isMtNetworkMember = false;
            if (mtOnline && minetorioBridge.isBatteryBlock(belowBattery) && payer != null) {
                isMtNetworkMember = minetorioBridge.isNetworkMember(belowBattery, payer.getUniqueId());
            }

            if (mustDrain) {
                if (!minetorioBridge.isBatteryBlock(belowBattery) || !minetorioBridge.drainBatteryPower(belowBattery, powerPerSecond)) {
                    world.spawnParticle(Particle.SMOKE, sourceBlockLoc.clone().add(0.5, 1.0, 0.5), 3, 0.15, 0.15, 0.15, 0.01);
                    if (notify != null && nowMs - lastNoPowerWarnMs.getOrDefault(notify.getUniqueId(), 0L) >= 5000L) {
                        lastNoPowerWarnMs.put(notify.getUniqueId(), nowMs);
                        MessageService.sendOrFallback(messageService, notify, "ev-charger-no-power",
                                Map.of(), "<red>⚡ EV Charger has no power! Place it on top of a charged <yellow>Minetorio Battery</yellow>.");
                    }
                    continue;
                }
            }

            double actualDelta = Math.min(rate, maxTank - ov.getCurrentFuel());
            // Charge fee if configured and payer isn't owner/friend/Minetorio-network-member
            if (registered != null && registered.pricePerUnit() > 0.0 && payer != null
                    && !isFreeChargingFor(payer.getUniqueId(), registered, isMtNetworkMember)) {
                double cost = Math.round(actualDelta * registered.pricePerUnit() * 100.0) / 100.0;
                if (cost > 0.0 && !chargeEvFee(payer, registered, ov, cost)) {
                    if (nowMs - lastNoPowerWarnMs.getOrDefault(payer.getUniqueId(), 0L) >= 5000L) {
                        lastNoPowerWarnMs.put(payer.getUniqueId(), nowMs);
                        MessageService.sendOrFallback(messageService, payer, "ev-charger-no-funds",
                                Map.of("cost", economyBridge != null ? economyBridge.format(cost) : String.format("$%.2f", cost)),
                                "<red>⚡ Insufficient funds to keep charging (<gold>%cost%</gold>).");
                    }
                    continue;
                }
            }

            double next = Math.min(maxTank, ov.getCurrentFuel() + actualDelta);
            ov.setCurrentFuel(next);
            vehicleManager.saveOwnedVehicle(ov);

            int pct = (int) Math.round((next / Math.max(1.0, maxTank)) * 100.0);
            world.spawnParticle(Particle.ELECTRIC_SPARK, loc.clone().add(0, 0.9, 0), 8, 0.5, 0.25, 0.5, 0.03);
            world.playSound(loc, Sound.BLOCK_BEACON_AMBIENT, 0.35f, 1.8f);

            if (notify != null) {
                MessageService.sendOrFallback(messageService, notify, "ev-charging",
                        Map.of("pct", pct, "rate", String.format("%.1f", actualDelta)),
                        "<aqua>⚡ Charging EV: <gold>%pct%%</gold> <gray>(+%rate%L/s)");
            }
        }
        passiveScanCache.keySet().retainAll(seenEvs);
        if (performanceMonitor != null) {
            performanceMonitor.recordNanos(com.cityvehicles.ops.PerformanceMonitor.Subsystem.EV_CHARGERS, System.nanoTime() - startNs);
        }
    }

    private boolean chargeEvFee(Player payer, EvCharger charger, OwnedVehicle ov, double cost) {
        if (economyBridge == null || !economyBridge.isAvailable()) return false;
        String reason = "EV charger @" + charger.key();
        if (charger.corpName() != null && corpBridge != null) {
            if (!economyBridge.withdraw(payer, cost)) return false;
            if (corpBridge.depositToCorporation(charger.corpName(), payer, cost, reason)) return true;
            economyBridge.deposit(payer, cost);
            return false;
        }
        if (charger.ownerUuid() != null && !charger.ownerUuid().equals(payer.getUniqueId())) {
            return Payments.transferPlayerToPlayer(
                    economyBridge, payer, Bukkit.getOfflinePlayer(charger.ownerUuid()),
                    cost, null, "EV_CHARGE", ov, charger.key(), logger).success();
        }
        return Payments.transferToTreasury(
                economyBridge, taxesBridge, payer, cost, reason, null, "EV_CHARGE", ov, logger).success();
    }
}
