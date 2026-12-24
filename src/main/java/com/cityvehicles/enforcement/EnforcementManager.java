package com.cityvehicles.enforcement;

import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.integration.CityPoliceBridge;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Manages persisted Impound Dropoff Zones ({@code impound_zones.yml}) and Speed Cameras
 * ({@code speed_cameras.yml}) with siren exemption, cooldowns, CityTaxes treasury routing,
 * and CityPolice masked-identity awareness.
 */
public class EnforcementManager {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    public static final long CAMERA_COOLDOWN_MS = 30_000L;

    public record ImpoundZone(String id, String world, double x, double y, double z, double radius) {
        public boolean contains(Location loc) {
            if (loc == null || loc.getWorld() == null) return false;
            if (!loc.getWorld().getName().equalsIgnoreCase(world)) return false;
            double dx = loc.getX() - x;
            double dy = loc.getY() - y;
            double dz = loc.getZ() - z;
            return (dx * dx + dy * dy + dz * dz) <= (radius * radius);
        }
    }

    public record SpeedCamera(String id, String world, double x, double y, double z, double radius, double limitKmh, double fineAmount) {
        public boolean matchesTrigger(String locWorld, double lx, double ly, double lz, double absSpeedKmh) {
            if (locWorld == null || !locWorld.equalsIgnoreCase(world)) return false;
            if (absSpeedKmh <= limitKmh) return false;
            double dx = lx - x;
            double dy = ly - y;
            double dz = lz - z;
            return (dx * dx + dy * dy + dz * dz) <= (radius * radius);
        }
    }

    private final Path impoundFile;
    private final Path cameraFile;
    private final Logger logger;

    private final Map<String, ImpoundZone> impoundZones = new ConcurrentHashMap<>();
    private final Map<String, SpeedCamera> speedCameras = new ConcurrentHashMap<>();
    private final Map<String, Long> cameraCooldowns = new ConcurrentHashMap<>();
    private TicketManager ticketManager;

    public void setTicketManager(TicketManager ticketManager) {
        this.ticketManager = ticketManager;
    }

    public EnforcementManager(Path dataFolder, Logger logger) {
        this.impoundFile = dataFolder.resolve("impound_zones.yml");
        this.cameraFile = dataFolder.resolve("speed_cameras.yml");
        this.logger = logger;
    }

    public void load() {
        impoundZones.clear();
        speedCameras.clear();
        try {
            if (Files.exists(impoundFile)) {
                YamlConfiguration yml = YamlConfiguration.loadConfiguration(impoundFile.toFile());
                ConfigurationSection sec = yml.getConfigurationSection("zones");
                if (sec != null) {
                    for (String id : sec.getKeys(false)) {
                        ConfigurationSection z = sec.getConfigurationSection(id);
                        if (z == null) continue;
                        impoundZones.put(id.toLowerCase(Locale.ROOT), new ImpoundZone(
                                id,
                                z.getString("world", "world"),
                                z.getDouble("x"),
                                z.getDouble("y"),
                                z.getDouble("z"),
                                Math.max(2.0, z.getDouble("radius", 12.0))
                        ));
                    }
                }
            }
            if (Files.exists(cameraFile)) {
                YamlConfiguration yml = YamlConfiguration.loadConfiguration(cameraFile.toFile());
                ConfigurationSection sec = yml.getConfigurationSection("cameras");
                if (sec != null) {
                    for (String id : sec.getKeys(false)) {
                        ConfigurationSection c = sec.getConfigurationSection(id);
                        if (c == null) continue;
                        speedCameras.put(id.toLowerCase(Locale.ROOT), new SpeedCamera(
                                id,
                                c.getString("world", "world"),
                                c.getDouble("x"),
                                c.getDouble("y"),
                                c.getDouble("z"),
                                Math.max(2.0, c.getDouble("radius", 12.0)),
                                Math.max(5.0, c.getDouble("limit-kmh", 80.0)),
                                Math.max(0.0, c.getDouble("fine", 250.0))
                        ));
                    }
                }
            }
        } catch (Exception e) {
            if (logger != null) logger.warning("Failed to load enforcement zones: " + e.getMessage());
        }
    }

    public void save() {
        try {
            YamlConfiguration imp = new YamlConfiguration();
            for (ImpoundZone z : impoundZones.values()) {
                String p = "zones." + z.id();
                imp.set(p + ".world", z.world());
                imp.set(p + ".x", z.x());
                imp.set(p + ".y", z.y());
                imp.set(p + ".z", z.z());
                imp.set(p + ".radius", z.radius());
            }
            imp.save(impoundFile.toFile());

            YamlConfiguration cam = new YamlConfiguration();
            for (SpeedCamera c : speedCameras.values()) {
                String p = "cameras." + c.id();
                cam.set(p + ".world", c.world());
                cam.set(p + ".x", c.x());
                cam.set(p + ".y", c.y());
                cam.set(p + ".z", c.z());
                cam.set(p + ".radius", c.radius());
                cam.set(p + ".limit-kmh", c.limitKmh());
                cam.set(p + ".fine", c.fineAmount());
            }
            cam.save(cameraFile.toFile());
        } catch (Exception e) {
            if (logger != null) logger.warning("Failed to save enforcement zones: " + e.getMessage());
        }
    }

    public void addImpoundZone(ImpoundZone zone) {
        impoundZones.put(zone.id().toLowerCase(Locale.ROOT), zone);
        save();
    }

    public boolean removeImpoundZone(String id) {
        boolean removed = impoundZones.remove(id.toLowerCase(Locale.ROOT)) != null;
        if (removed) save();
        return removed;
    }

    public Optional<ImpoundZone> findImpoundZone(Location loc) {
        for (ImpoundZone z : impoundZones.values()) {
            if (z.contains(loc)) return Optional.of(z);
        }
        return Optional.empty();
    }

    public Collection<ImpoundZone> getImpoundZones() {
        return Collections.unmodifiableCollection(impoundZones.values());
    }

    public void addSpeedCamera(SpeedCamera camera) {
        speedCameras.put(camera.id().toLowerCase(Locale.ROOT), camera);
        save();
    }

    public boolean removeSpeedCamera(String id) {
        boolean removed = speedCameras.remove(id.toLowerCase(Locale.ROOT)) != null;
        if (removed) save();
        return removed;
    }

    public Collection<SpeedCamera> getSpeedCameras() {
        return Collections.unmodifiableCollection(speedCameras.values());
    }

    /**
     * Pure testable check deciding whether a speed camera triggers for the given state.
     */
    public boolean canTriggerCamera(SpeedCamera cam, UUID vehicleUuid, String world, double x, double y, double z,
                                    double absSpeedKmh, boolean sirensEnabled, long nowMs) {
        if (cam == null || vehicleUuid == null || sirensEnabled) return false;
        if (!cam.matchesTrigger(world, x, y, z, absSpeedKmh)) return false;
        String key = cam.id().toLowerCase(Locale.ROOT) + ":" + vehicleUuid;
        long last = cameraCooldowns.getOrDefault(key, 0L);
        if (nowMs - last < CAMERA_COOLDOWN_MS) return false;
        // Opportunistically prune expired cooldowns so the map stays bounded
        if (cameraCooldowns.size() > 64) {
            cameraCooldowns.entrySet().removeIf(e -> nowMs - e.getValue() >= CAMERA_COOLDOWN_MS);
        }
        cameraCooldowns.put(key, nowMs);
        return true;
    }

    public void checkSpeedCameras(ActiveVehicle vehicle, EconomyBridge economy,
                                  CityTaxesBridge taxesBridge, CityPoliceBridge policeBridge) {
        if (speedCameras.isEmpty() || vehicle == null || vehicle.isAmbientTraffic() || vehicle.isAutonomousTransit()) return;
        OwnedVehicle owned = vehicle.getOwnedVehicle();
        if (owned.isSirensEnabled()) return;
        Location loc = vehicle.getLocation();
        if (loc.getWorld() == null) return;
        double absSpeed = Math.abs(vehicle.getCurrentSpeedKmh());
        long now = System.currentTimeMillis();

        for (SpeedCamera cam : speedCameras.values()) {
            if (!canTriggerCamera(cam, vehicle.getVehicleUuid(), loc.getWorld().getName(),
                    loc.getX(), loc.getY(), loc.getZ(), absSpeed, owned.isSirensEnabled(), now)) {
                continue;
            }
            loc.getWorld().spawnParticle(Particle.FLASH, loc.clone().add(0, 2.2, 0), 1);
            UUID driverUuid = vehicle.getDriverUuid();
            Player driver = driverUuid != null ? Bukkit.getPlayer(driverUuid) : null;
            boolean obscured = policeBridge != null && driverUuid != null && policeBridge.isIdentityObscured(driverUuid);

            double fine = cam.fineAmount();
            boolean paid = false;
            // Obscured drivers are never billed directly — issue an unpaid ticket to the registered owner/plate.
            if (!obscured && driver != null && fine > 0.0 && economy != null) {
                com.cityvehicles.economy.Payments.TransferResult res = com.cityvehicles.economy.Payments.transferToTreasury(
                        economy, taxesBridge, driver, fine, "Speed camera " + cam.id(), null, null, owned, logger);
                paid = res.success();
            }
            if (ticketManager != null && fine > 0.0) {
                ticketManager.issue(owned, "SpeedCam:" + cam.id(), fine,
                        String.format("Speeding %.0f/%.0f km/h%s", absSpeed, cam.limitKmh(), obscured ? " (obscured)" : ""), paid);
            }
            if (driver != null) {
                driver.playSound(driver.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.9f, 0.55f);
                String plate = com.cityvehicles.message.MessageService.escape(
                        owned.getLicensePlate() != null ? owned.getLicensePlate() : "UNKNOWN");
                String camId = com.cityvehicles.message.MessageService.escape(cam.id());
                if (obscured) {
                    driver.sendMessage(MM.deserialize(String.format(
                            "<gold>📸 Speed Camera [%s]: <yellow>Plate <white>%s</white> clocked at <red>%.0f km/h</red> (limit %.0f). <gray>(Driver identity obscured — unpaid ticket mailed to owner)",
                            camId, plate, absSpeed, cam.limitKmh())));
                } else {
                    String feeText = fine > 0.0 && economy != null
                            ? (paid ? " Fine paid: <gold>" + economy.format(fine) + "</gold>." : " Ticket issued (unpaid): <red>" + economy.format(fine) + "</red> — pay via <yellow>/cv tickets</yellow>.")
                            : "";
                    driver.sendMessage(MM.deserialize(String.format(
                            "<red>📸 Speed Camera [%s]: <yellow>Clocked at <red>%.0f km/h</red> in a <white>%.0f km/h</white> zone!%s",
                            camId, absSpeed, cam.limitKmh(), feeText)));
                }
            }
            break;
        }
    }
}
