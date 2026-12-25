package com.cityvehicles.render;

import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.HeadlightTint;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.UnderglowPreset;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Projects dynamic client-side-only headlight beams ({@code Material.LIGHT}) ahead of driving vehicles at night
 * and lightweight RGB underglow particle strips beneath equipped vehicles.
 * <ul>
 *   <li>Never modifies real world blocks — uses {@code Player#sendBlockChange} only.</li>
 *   <li>Tracks exact viewer UUIDs per beam so players who leave the 64-block range never keep stuck phantom lights.</li>
 *   <li>Dirty-checked by integer block coordinates so cruising in the same cell sends <b>zero packets</b>.</li>
 * </ul>
 */
public class HeadlightManager {

    private static final double RANGE_SQ = 64.0 * 64.0;
    private static final double RESTORE_RANGE_SQ = 96.0 * 96.0;
    private static final double UNDERGLOW_RANGE_SQ = 48.0 * 48.0;
    private static final double MIN_MOVE_SQ = 4.0 * 4.0;
    private static final long MIN_INTERVAL_TICKS = 5L;

    private FileConfiguration config;
    private com.cityvehicles.ops.PerformanceMonitor performanceMonitor;
    private com.cityvehicles.prefs.PlayerPrefsManager prefsManager;
    private volatile boolean cfgDaytimeHeadlights;
    private volatile boolean cfgTintParticles = true;
    private volatile boolean cfgUnderglowEnabled = true;
    private final BlockData[] lightDataCache = new BlockData[16];
    private final Map<UUID, List<Location>> activeBeams = new ConcurrentHashMap<>();
    private final Map<UUID, Set<UUID>> beamViewers = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastUpdateTick = new ConcurrentHashMap<>();
    private final Map<UUID, Location> lastAnchor = new ConcurrentHashMap<>();

    public HeadlightManager(FileConfiguration config) {
        this.config = config;
        reloadConfig(config);
    }

    public void reloadConfig(FileConfiguration newConfig) {
        if (newConfig != null) {
            this.config = newConfig;
        }
        if (this.config != null) {
            this.cfgDaytimeHeadlights = this.config.getBoolean("rendering.headlights-daytime", false);
            this.cfgTintParticles = this.config.getBoolean("rendering.enable-headlight-tint-particles", true);
            this.cfgUnderglowEnabled = this.config.getBoolean("rendering.enable-underglow", true);
        }
    }

    public void setPerformanceMonitor(com.cityvehicles.ops.PerformanceMonitor performanceMonitor) {
        this.performanceMonitor = performanceMonitor;
    }

    public void setPrefsManager(com.cityvehicles.prefs.PlayerPrefsManager prefsManager) {
        this.prefsManager = prefsManager;
    }

    private BlockData getLightBlockData(int level) {
        int clamped = Math.max(0, Math.min(15, level));
        BlockData cached = lightDataCache[clamped];
        if (cached == null) {
            cached = Material.LIGHT.createBlockData();
            if (cached instanceof Levelled lvl) {
                lvl.setLevel(clamped);
            }
            lightDataCache[clamped] = cached;
        }
        return cached;
    }

    public void updateHeadlights(ActiveVehicle vehicle) {
        if (vehicle == null) return;
        if (performanceMonitor != null && performanceMonitor.shouldPauseHeadlightBeams()) {
            clearHeadlights(vehicle.getVehicleUuid());
            return;
        }
        Location loc = vehicle.getLocation();
        World world = loc.getWorld();
        if (world == null) return;

        boolean isNight = world.getTime() >= 12500L && world.getTime() <= 23500L;
        boolean hasPower = vehicle.getTemplate().isHumanPowered() || vehicle.getOwnedVehicle().getBatteryHealth() > 0.1;
        boolean shouldGlow = hasPower
                && vehicle.getOwnedVehicle().isLightsEnabled()
                && vehicle.getDriverUuid() != null
                && (isNight || cfgDaytimeHeadlights);

        if (!shouldGlow) {
            clearHeadlights(vehicle.getVehicleUuid());
            return;
        }

        HeadlightTint tint = HeadlightTint.fromId(vehicle.getOwnedVehicle().getHeadlightColor());
        long tick = vehicle.getTickCounter();

        // Subtle colored headlight glint particles for non-white xenon/amber/pink tints
        boolean pauseCosmetics = performanceMonitor != null && performanceMonitor.shouldPauseCosmeticParticles();
        if (!pauseCosmetics && tint != HeadlightTint.WHITE
                && cfgTintParticles
                && tick % 6L == 0L) {
            spawnHeadlightTintGlints(vehicle, world, loc, tint);
        }

        // Throttle fake light block updates while cruising fast so client chunk-light rebuilds never stutter FPS
        Long prevTick = lastUpdateTick.get(vehicle.getVehicleUuid());
        Location prevAnchor = lastAnchor.get(vehicle.getVehicleUuid());
        if (prevTick != null && prevAnchor != null && prevAnchor.getWorld() == world) {
            if ((tick - prevTick) < MIN_INTERVAL_TICKS || prevAnchor.distanceSquared(loc) < MIN_MOVE_SQ) {
                return;
            }
        }

        double halfLen = vehicle.getTemplate().stats().hitboxLength() * 0.5;
        Location near = VehicleRenderer.computeWorldOffset(loc, 0, 1.0, halfLen + 2.5);
        Location far = VehicleRenderer.computeWorldOffset(loc, 0, 1.0, halfLen + 7.5);
        List<Location> target = new ArrayList<>(2);
        if (near.getBlock().getType().isAir()) target.add(near.getBlock().getLocation());
        if (far.getBlock().getType().isAir()) target.add(far.getBlock().getLocation());

        List<Location> prev = activeBeams.get(vehicle.getVehicleUuid());
        lastUpdateTick.put(vehicle.getVehicleUuid(), tick);
        lastAnchor.put(vehicle.getVehicleUuid(), loc.clone());
        if (sameCells(prev, target)) {
            return; // Zero packets while still inside the same block cell
        }

        if (prev != null) {
            restoreBlocks(vehicle.getVehicleUuid(), prev);
        }
        if (target.isEmpty()) {
            activeBeams.remove(vehicle.getVehicleUuid());
            beamViewers.remove(vehicle.getVehicleUuid());
            return;
        }

        activeBeams.put(vehicle.getVehicleUuid(), target);
        Set<UUID> viewers = ConcurrentHashMap.newKeySet();
        int[] levels = {tint.nearLightLevel(), tint.farLightLevel()};
        UUID driverUuid = vehicle.getDriverUuid();
        for (int i = 0; i < target.size(); i++) {
            Location cell = target.get(i);
            BlockData data = getLightBlockData(levels[Math.min(i, levels.length - 1)]);
            for (Player p : world.getPlayers()) {
                if (p.getLocation().distanceSquared(cell) > RANGE_SQ) continue;
                // Skip chunk-light rebuilds for bystanders who enabled Low-FPS mode (driver always keeps headlights)
                if (prefsManager != null && !p.getUniqueId().equals(driverUuid)
                        && prefsManager.isLowFpsMode(p.getUniqueId())) {
                    continue;
                }
                p.sendBlockChange(cell, data);
                viewers.add(p.getUniqueId());
            }
        }
        beamViewers.put(vehicle.getVehicleUuid(), viewers);
    }

    /** Renders RGB / rainbow underglow particles beneath an active world vehicle. */
    public void renderUnderglow(ActiveVehicle vehicle) {
        if (vehicle == null || vehicle.isShowroomDisplay()) return;
        if (!cfgUnderglowEnabled) return;
        if (performanceMonitor != null && performanceMonitor.shouldPauseCosmeticParticles()) return;
        OwnedVehicle ov = vehicle.getOwnedVehicle();
        String spec = ov.getUnderglowColor();
        if (!ov.isUnderglowEnabled() || spec == null || spec.isBlank()) return;

        long tick = vehicle.getTickCounter();
        boolean moving = Math.abs(vehicle.getCurrentSpeedKmh()) > 0.5;
        long interval = moving ? 3L : 5L;
        if (tick % interval != 0L) return;

        Location loc = vehicle.getLocation();
        World world = loc.getWorld();
        if (world == null) return;

        // Collect nearby non-Low-FPS viewers in one pass
        List<Player> viewers = null;
        for (Player p : world.getPlayers()) {
            if (p.getLocation().distanceSquared(loc) > UNDERGLOW_RANGE_SQ) continue;
            if (prefsManager != null && prefsManager.isLowFpsMode(p.getUniqueId())) continue;
            if (viewers == null) viewers = new ArrayList<>(4);
            viewers.add(p);
        }
        if (viewers == null) return;

        Color color = UnderglowPreset.resolveBukkitColor(spec, tick);
        Particle.DustOptions dust = new Particle.DustOptions(color, 1.0f);
        List<Location> pts = computeUnderglowPoints(vehicle, loc);
        for (Player viewer : viewers) {
            for (Location pt : pts) {
                viewer.spawnParticle(Particle.DUST, pt, 1, 0.04, 0.01, 0.04, 0.0, dust);
            }
        }
    }

    /** Renders RGB / rainbow underglow particles exclusively for one player (used inside the Virtual 3D Garage Bay). */
    public void renderUnderglowForPlayer(ActiveVehicle vehicle, Player viewer, String spec, long tick) {
        if (vehicle == null || viewer == null || !viewer.isOnline() || spec == null || spec.isBlank()) return;
        if ("off".equalsIgnoreCase(spec)) return;
        Location loc = vehicle.getLocation();
        Color color = UnderglowPreset.resolveBukkitColor(spec, tick);
        Particle.DustOptions dust = new Particle.DustOptions(color, 1.05f);
        for (Location pt : computeUnderglowPoints(vehicle, loc)) {
            viewer.spawnParticle(Particle.DUST, pt, 1, 0.04, 0.01, 0.04, 0.0, dust);
        }
    }

    private static List<Location> computeUnderglowPoints(ActiveVehicle vehicle, Location loc) {
        double halfW = Math.max(0.6, vehicle.getTemplate().stats().hitboxWidth() * 0.5) * 0.72;
        double halfL = Math.max(0.9, vehicle.getTemplate().stats().hitboxLength() * 0.5) * 0.65;
        float pitch = vehicle.getBodyPitchDeg();
        float roll = vehicle.getBodyRollDeg();
        return List.of(
                VehicleRenderer.computeWorldOffset(loc, halfW, 0.12, halfL, pitch, roll),
                VehicleRenderer.computeWorldOffset(loc, -halfW, 0.12, halfL, pitch, roll),
                VehicleRenderer.computeWorldOffset(loc, halfW, 0.12, 0.0, pitch, roll),
                VehicleRenderer.computeWorldOffset(loc, -halfW, 0.12, 0.0, pitch, roll),
                VehicleRenderer.computeWorldOffset(loc, halfW, 0.12, -halfL, pitch, roll),
                VehicleRenderer.computeWorldOffset(loc, -halfW, 0.12, -halfL, pitch, roll)
        );
    }

    private static void spawnHeadlightTintGlints(ActiveVehicle vehicle, World world, Location loc, HeadlightTint tint) {
        double halfW = Math.max(0.55, vehicle.getTemplate().stats().hitboxWidth() * 0.34);
        double halfL = Math.max(0.8, vehicle.getTemplate().stats().hitboxLength() * 0.5) + 0.35;
        float pitch = vehicle.getBodyPitchDeg();
        float roll = vehicle.getBodyRollDeg();
        Particle.DustOptions dust = new Particle.DustOptions(tint.bukkitColor(), 0.75f);
        Location left = VehicleRenderer.computeWorldOffset(loc, halfW, 0.72, halfL, pitch, roll);
        Location right = VehicleRenderer.computeWorldOffset(loc, -halfW, 0.72, halfL, pitch, roll);
        world.spawnParticle(Particle.DUST, left, 1, 0.03, 0.03, 0.03, 0.0, dust);
        world.spawnParticle(Particle.DUST, right, 1, 0.03, 0.03, 0.03, 0.0, dust);
    }

    /** Clears a departing or world-changing player from all tracked beam viewer sets. */
    public void clearForPlayer(UUID playerUuid) {
        if (playerUuid == null) return;
        for (Set<UUID> viewers : beamViewers.values()) {
            viewers.remove(playerUuid);
        }
    }

    public void clearHeadlights(UUID vehicleUuid) {
        lastUpdateTick.remove(vehicleUuid);
        lastAnchor.remove(vehicleUuid);
        List<Location> prev = activeBeams.remove(vehicleUuid);
        if (prev != null) {
            restoreBlocks(vehicleUuid, prev);
        } else {
            beamViewers.remove(vehicleUuid);
        }
    }

    public void clearAll() {
        for (UUID id : new ArrayList<>(activeBeams.keySet())) {
            clearHeadlights(id);
        }
        beamViewers.clear();
    }

    private void restoreBlocks(UUID vehicleUuid, List<Location> locs) {
        Set<UUID> tracked = beamViewers.remove(vehicleUuid);
        Set<Player> recipients = new HashSet<>();
        if (tracked != null && Bukkit.getServer() != null) {
            for (UUID uid : tracked) {
                Player p = Bukkit.getPlayer(uid);
                if (p != null && p.isOnline()) {
                    recipients.add(p);
                }
            }
        }
        for (Location cell : locs) {
            World world = cell.getWorld();
            if (world == null || !world.isChunkLoaded(cell.getBlockX() >> 4, cell.getBlockZ() >> 4)) continue;
            BlockData real = cell.getBlock().getBlockData();
            for (Player p : world.getPlayers()) {
                if (p.getLocation().distanceSquared(cell) <= RESTORE_RANGE_SQ) {
                    recipients.add(p);
                }
            }
            for (Player p : recipients) {
                if (p.getWorld() == world) {
                    p.sendBlockChange(cell, real);
                }
            }
        }
    }

    private static boolean sameCells(List<Location> a, List<Location> b) {
        if (a == null || a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            Location la = a.get(i);
            Location lb = b.get(i);
            if (la.getWorld() != lb.getWorld()
                    || la.getBlockX() != lb.getBlockX()
                    || la.getBlockY() != lb.getBlockY()
                    || la.getBlockZ() != lb.getBlockZ()) {
                return false;
            }
        }
        return true;
    }
}
