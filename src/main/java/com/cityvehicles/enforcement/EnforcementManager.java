package com.cityvehicles.enforcement;

import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.integration.CityPoliceBridge;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.integration.WorldGuardBridge;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Manages persisted Impound Dropoff Zones ({@code impound_zones.yml}), configurable tow-dropoff
 * reward, WorldGuard impound region checks, Speed Cameras ({@code speed_cameras.yml}, disabled
 * by default), Police Speed Radar toggles/scanning, and unclamped Tow Consent requests.
 */
public class EnforcementManager {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    public static final long CAMERA_COOLDOWN_MS = 30_000L;
    public static final long TOW_CONSENT_TTL_MS = 45_000L;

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

    public record RadarReading(String plate, double speedKmh, double distanceBlocks) {}

    public record PendingTowRequest(
            UUID towDriverUuid,
            UUID ownerUuid,
            UUID vehicleUuid,
            UUID towVehicleUuid,
            String plate,
            long expiresAtMs
    ) {}

    private final Path impoundFile;
    private final Path cameraFile;
    private final Logger logger;

    private final Map<String, ImpoundZone> impoundZones = new ConcurrentHashMap<>();
    private final Map<String, SpeedCamera> speedCameras = new ConcurrentHashMap<>();
    private final Map<String, Long> cameraCooldowns = new ConcurrentHashMap<>();
    private final Set<UUID> radarEnabledOfficers = ConcurrentHashMap.newKeySet();
    private final Map<UUID, PendingTowRequest> pendingTowByOwner = new ConcurrentHashMap<>();
    private volatile Double towDropoffRewardOverride;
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
        towDropoffRewardOverride = null;
        try {
            if (Files.exists(impoundFile)) {
                YamlConfiguration yml = YamlConfiguration.loadConfiguration(impoundFile.toFile());
                if (yml.contains("settings.tow-dropoff-payout")) {
                    towDropoffRewardOverride = Math.max(0.0, yml.getDouble("settings.tow-dropoff-payout"));
                }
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
            if (towDropoffRewardOverride != null) {
                imp.set("settings.tow-dropoff-payout", towDropoffRewardOverride);
            }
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

    public double getTowDropoffReward(FileConfiguration cfg) {
        if (towDropoffRewardOverride != null) {
            return Math.max(0.0, towDropoffRewardOverride);
        }
        return cfg != null ? Math.max(0.0, cfg.getDouble("impound.tow-dropoff-payout", 250.0)) : 250.0;
    }

    public void setTowDropoffReward(double reward) {
        this.towDropoffRewardOverride = Math.max(0.0, Math.round(reward * 100.0) / 100.0);
        save();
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

    public boolean hasAnyImpoundRegionConfigured(WorldGuardBridge wgBridge, FileConfiguration cfg) {
        if (!impoundZones.isEmpty()) return true;
        if (wgBridge != null && wgBridge.isWorldGuardHooked() && cfg != null) {
            List<String> regions = cfg.getStringList("impound.worldguard-regions");
            return regions != null && !regions.isEmpty();
        }
        return false;
    }

    public boolean isInAnyImpoundRegion(Location loc, WorldGuardBridge wgBridge, FileConfiguration cfg) {
        if (findImpoundZone(loc).isPresent()) return true;
        if (wgBridge != null && cfg != null) {
            List<String> regions = cfg.getStringList("impound.worldguard-regions");
            return wgBridge.isInAnyRegion(loc, regions);
        }
        return false;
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

    // -------------------------------------------------------------------------
    // Police Speed Radar
    // -------------------------------------------------------------------------

    public boolean toggleRadar(UUID officerUuid) {
        if (officerUuid == null) return false;
        if (radarEnabledOfficers.remove(officerUuid)) {
            return false;
        }
        radarEnabledOfficers.add(officerUuid);
        return true;
    }

    public boolean isRadarEnabled(UUID officerUuid) {
        return officerUuid != null && radarEnabledOfficers.contains(officerUuid);
    }

    public void clearRadar(UUID officerUuid) {
        if (officerUuid != null) radarEnabledOfficers.remove(officerUuid);
    }

    /**
     * Pure testable forward-cone patrol radar scanner returning the closest moving vehicle ahead of {@code cruiser}.
     */
    public static Optional<RadarReading> scanAheadForRadar(
            ActiveVehicle cruiser,
            Collection<ActiveVehicle> activeVehicles,
            double maxRangeBlocks,
            double halfAngleDeg
    ) {
        if (cruiser == null || activeVehicles == null || activeVehicles.isEmpty() || maxRangeBlocks <= 0.0) {
            return Optional.empty();
        }
        Location cLoc = cruiser.getLocation();
        if (cLoc == null) return Optional.empty();
        double yawRad = Math.toRadians(cLoc.getYaw());
        double fwdX = -Math.sin(yawRad);
        double fwdZ = Math.cos(yawRad);
        double minCos = Math.cos(Math.toRadians(Math.max(1.0, Math.min(89.0, halfAngleDeg))));
        double maxDistSq = maxRangeBlocks * maxRangeBlocks;

        RadarReading best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (ActiveVehicle other : activeVehicles) {
            if (other == null || other.getVehicleUuid().equals(cruiser.getVehicleUuid())) continue;
            if (other.isShowroomDisplay() || other.isTestDrive()) continue;
            double speed = Math.abs(other.getCurrentSpeedKmh());
            if (speed < 5.0) continue;
            Location oLoc = other.getLocation();
            if (oLoc == null || oLoc.getWorld() != cLoc.getWorld()) continue;
            double dx = oLoc.getX() - cLoc.getX();
            double dz = oLoc.getZ() - cLoc.getZ();
            double distSq = dx * dx + dz * dz;
            if (distSq < 1.0 || distSq > maxDistSq || distSq >= bestDistSq) continue;
            double dist = Math.sqrt(distSq);
            double dot = (dx * fwdX + dz * fwdZ) / dist;
            if (dot < minCos) continue;
            bestDistSq = distSq;
            String plate = other.getOwnedVehicle() != null && other.getOwnedVehicle().getLicensePlate() != null
                    ? other.getOwnedVehicle().getLicensePlate()
                    : "UNKNOWN";
            best = new RadarReading(plate, speed, dist);
        }
        return Optional.ofNullable(best);
    }

    // -------------------------------------------------------------------------
    // Tow Consent Requests (unclamped vehicles)
    // -------------------------------------------------------------------------

    public void createTowRequest(Player towDriver, Player owner, ActiveVehicle target, ActiveVehicle towTruck) {
        if (towDriver == null || owner == null || target == null || towTruck == null) return;
        String plate = target.getOwnedVehicle().getLicensePlate() != null
                ? target.getOwnedVehicle().getLicensePlate()
                : target.getTemplate().displayName();
        pendingTowByOwner.put(owner.getUniqueId(), new PendingTowRequest(
                towDriver.getUniqueId(), owner.getUniqueId(),
                target.getVehicleUuid(), towTruck.getVehicleUuid(),
                plate, System.currentTimeMillis() + TOW_CONSENT_TTL_MS
        ));
        owner.sendMessage(MM.deserialize("<aqua>🪝 <white>" + MessageService.escape(towDriver.getName())
                + "</white> asked permission to tow your unclamped vehicle <gold>" + MessageService.escape(plate) + "</gold>! "
                + MessageService.acceptDeclineButtons("/cv accept", "/cv decline",
                "<green>Allow towing " + plate, "<red>Decline tow request")
                + " <gray>(45s)"));
        towDriver.sendMessage(MM.deserialize("<yellow>📨 Sent tow consent request to <white>" + MessageService.escape(owner.getName())
                + "</white> for <gold>" + MessageService.escape(plate) + "</gold> (45s)."));
    }

    public boolean hasPendingTowRequest(UUID ownerUuid) {
        if (ownerUuid == null) return false;
        PendingTowRequest req = pendingTowByOwner.get(ownerUuid);
        if (req == null) return false;
        if (System.currentTimeMillis() > req.expiresAtMs()) {
            pendingTowByOwner.remove(ownerUuid);
            return false;
        }
        return true;
    }

    public Optional<PendingTowRequest> consumePendingTowRequest(UUID ownerUuid) {
        if (ownerUuid == null) return Optional.empty();
        PendingTowRequest req = pendingTowByOwner.remove(ownerUuid);
        if (req == null || System.currentTimeMillis() > req.expiresAtMs()) {
            return Optional.empty();
        }
        return Optional.of(req);
    }

    public boolean declinePendingTowRequest(Player owner) {
        if (owner == null) return false;
        PendingTowRequest req = consumePendingTowRequest(owner.getUniqueId()).orElse(null);
        if (req == null) return false;
        owner.sendMessage(MM.deserialize("<yellow>✖ Declined tow request for <gold>" + MessageService.escape(req.plate()) + "</gold>."));
        Player driver = Bukkit.getPlayer(req.towDriverUuid());
        if (driver != null && driver.isOnline()) {
            driver.sendMessage(MM.deserialize("<yellow>" + MessageService.escape(owner.getName())
                    + " declined your tow request for <gold>" + MessageService.escape(req.plate()) + "</gold>."));
        }
        return true;
    }

    public void cleanupPlayer(UUID playerUuid) {
        if (playerUuid == null) return;
        radarEnabledOfficers.remove(playerUuid);
        pendingTowByOwner.remove(playerUuid);
        pendingTowByOwner.entrySet().removeIf(e -> playerUuid.equals(e.getValue().towDriverUuid()));
    }

    // -------------------------------------------------------------------------
    // Speed Cameras (disabled by default via enforcement.speed-cameras.enabled)
    // -------------------------------------------------------------------------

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
        if (cameraCooldowns.size() > 64) {
            cameraCooldowns.entrySet().removeIf(e -> nowMs - e.getValue() >= CAMERA_COOLDOWN_MS);
        }
        cameraCooldowns.put(key, nowMs);
        return true;
    }

    public void checkSpeedCameras(ActiveVehicle vehicle, EconomyBridge economy,
                                  CityTaxesBridge taxesBridge, CityPoliceBridge policeBridge) {
        checkSpeedCameras(vehicle, economy, taxesBridge, policeBridge, true);
    }

    public void checkSpeedCameras(ActiveVehicle vehicle, EconomyBridge economy,
                                  CityTaxesBridge taxesBridge, CityPoliceBridge policeBridge,
                                  boolean camerasEnabled) {
        if (!camerasEnabled || speedCameras.isEmpty() || vehicle == null || vehicle.isAmbientTraffic() || vehicle.isAutonomousTransit()) return;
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
                String plate = MessageService.escape(owned.getLicensePlate() != null ? owned.getLicensePlate() : "UNKNOWN");
                String camId = MessageService.escape(cam.id());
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
