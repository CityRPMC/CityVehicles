package com.cityvehicles.fuel;

import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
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
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Proximity-based EV Charging Stations persisted in {@code chargers.yml}.
 * <p>Electric vehicles parked within a registered station's radius (or optionally adjacent to a
 * Minetorio Battery / copper-pillar charger block) recharge automatically at 1 Hz with cyan sparks,
 * gentle beacon hum, and ActionBar percentage feedback.
 */
public class EvChargerManager {

    public record EvCharger(String worldName, int x, int y, int z, double radius) {
        public String key() {
            return worldName + ":" + x + ":" + y + ":" + z;
        }
    }

    private final Path chargersFile;
    private final Logger logger;
    private final Map<String, EvCharger> chargers = new ConcurrentHashMap<>();
    private MessageService messageService;

    public EvChargerManager(Path dataFolder, Logger logger) {
        this.chargersFile = dataFolder.resolve("chargers.yml");
        this.logger = logger;
    }

    public void setMessageService(MessageService messageService) {
        this.messageService = messageService;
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
                EvCharger c = new EvCharger(
                        s.getString("world", "world"),
                        s.getInt("x"), s.getInt("y"), s.getInt("z"),
                        Math.max(1.5, s.getDouble("radius", 5.0))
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
            }
            yaml.save(chargersFile.toFile());
        } catch (Exception e) {
            if (logger != null) logger.warning("Failed to save chargers.yml: " + e.getMessage());
        }
    }

    public EvCharger addCharger(String worldName, int x, int y, int z, double radius) {
        double safeRadius = Math.max(1.5, radius);
        EvCharger c = new EvCharger(worldName, x, y, z, safeRadius);
        chargers.put(c.key(), c);
        save();
        return c;
    }

    public boolean removeCharger(String worldName, int x, int y, int z) {
        boolean removed = chargers.remove(worldName + ":" + x + ":" + y + ":" + z) != null;
        if (removed) save();
        return removed;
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

    /** Optional lightweight proximity check for a Minetorio Battery / copper charger block. */
    private static boolean hasNearbyBatteryBlock(World world, Location loc) {
        int bx = loc.getBlockX();
        int by = loc.getBlockY();
        int bz = loc.getBlockZ();
        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = -1; dy <= 2; dy++) {
                for (int dz = -3; dz <= 3; dz++) {
                    Block b = world.getBlockAt(bx + dx, by + dy, bz + dz);
                    Material m = b.getType();
                    if (m == Material.COPPER_BULB || m == Material.WAXED_COPPER_BULB || m == Material.LIGHTNING_ROD) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** 1 Hz EV proximity charging loop. */
    public void tickChargers(VehicleManager vehicleManager, FileConfiguration config) {
        if (vehicleManager == null || config == null) return;
        double rate = Math.max(0.5, config.getDouble("ev-charger.charge-liters-per-second", 4.0));
        boolean detectBatteries = config.getBoolean("ev-charger.detect-minetorio-batteries", true);
        if (chargers.isEmpty() && !detectBatteries) return;

        for (ActiveVehicle av : vehicleManager.getActiveVehicles()) {
            if (av.isShowroomDisplay() || av.isAmbientTraffic() || av.isAutonomousTransit()) continue;
            VehicleTemplate tpl = av.getTemplate();
            if (tpl == null || !tpl.isElectric()) continue;
            if (Math.abs(av.getCurrentSpeedKmh()) > 2.0) continue;

            OwnedVehicle ov = av.getOwnedVehicle();
            double maxTank = ov.getEffectiveFuelTankLiters(tpl);
            if (ov.getCurrentFuel() >= maxTank - 0.05) continue;

            Location loc = av.getLocation();
            World world = loc.getWorld();
            if (world == null) continue;

            boolean inRange = findChargerInRange(world.getName(), loc.getX(), loc.getY(), loc.getZ()).isPresent();
            if (!inRange && detectBatteries) {
                inRange = hasNearbyBatteryBlock(world, loc);
            }
            if (!inRange) continue;

            double next = Math.min(maxTank, ov.getCurrentFuel() + rate);
            ov.setCurrentFuel(next);
            vehicleManager.saveOwnedVehicle(ov);

            int pct = (int) Math.round((next / Math.max(1.0, maxTank)) * 100.0);
            world.spawnParticle(Particle.ELECTRIC_SPARK, loc.clone().add(0, 0.9, 0), 8, 0.5, 0.25, 0.5, 0.03);
            world.playSound(loc, Sound.BLOCK_BEACON_AMBIENT, 0.35f, 1.8f);

            Player notify = av.getDriver();
            if (notify == null && ov.getOwnerUuid() != null && Bukkit.getServer() != null) {
                Player owner = Bukkit.getPlayer(ov.getOwnerUuid());
                if (owner != null && owner.getWorld() == world && owner.getLocation().distanceSquared(loc) <= 64.0) {
                    notify = owner;
                }
            }
            if (notify != null) {
                MessageService.sendOrFallback(messageService, notify, "ev-charging",
                        Map.of("pct", pct, "rate", String.format("%.1f", rate)),
                        "<aqua>⚡ Charging EV: <gold>%pct%%</gold> <gray>(+%rate%L/s)");
            }
        }
    }
}
