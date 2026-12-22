package com.cityvehicles.render;

import com.cityvehicles.model.ActiveVehicle;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Projects dynamic client-side-only headlight beams ({@code Material.LIGHT}) ahead of driving vehicles at night.
 * <ul>
 *   <li>Never modifies real world blocks — uses {@code Player#sendBlockChange} only.</li>
 *   <li>Dirty-checked by integer block coordinates so cruising in the same cell sends <b>zero packets</b>.</li>
 * </ul>
 */
public class HeadlightManager {

    private static final double RANGE_SQ = 64.0 * 64.0;
    private static final double MIN_MOVE_SQ = 4.0 * 4.0;
    private static final long MIN_INTERVAL_TICKS = 5L;
    private final FileConfiguration config;
    private final Map<UUID, List<Location>> activeBeams = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastUpdateTick = new ConcurrentHashMap<>();
    private final Map<UUID, Location> lastAnchor = new ConcurrentHashMap<>();

    public HeadlightManager(FileConfiguration config) {
        this.config = config;
    }

    public void updateHeadlights(ActiveVehicle vehicle) {
        if (vehicle == null) return;
        Location loc = vehicle.getLocation();
        World world = loc.getWorld();
        if (world == null) return;

        boolean isNight = world.getTime() >= 12500L && world.getTime() <= 23500L;
        boolean shouldGlow = vehicle.getOwnedVehicle().isLightsEnabled()
                && vehicle.getDriverUuid() != null
                && (isNight || config.getBoolean("rendering.headlights-daytime", false));

        if (!shouldGlow) {
            clearHeadlights(vehicle.getVehicleUuid());
            return;
        }

        // Throttle fake light block updates while cruising fast so client chunk-light rebuilds never stutter FPS
        long tick = vehicle.getTickCounter();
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
            restoreBlocks(prev);
        }
        if (target.isEmpty()) {
            activeBeams.remove(vehicle.getVehicleUuid());
            return;
        }

        activeBeams.put(vehicle.getVehicleUuid(), target);
        int[] levels = {13, 9};
        for (int i = 0; i < target.size(); i++) {
            Location cell = target.get(i);
            BlockData data = Material.LIGHT.createBlockData();
            if (data instanceof Levelled lvl) {
                lvl.setLevel(levels[Math.min(i, levels.length - 1)]);
            }
            for (Player p : world.getPlayers()) {
                if (p.getLocation().distanceSquared(cell) <= RANGE_SQ) {
                    p.sendBlockChange(cell, data);
                }
            }
        }
    }

    public void clearHeadlights(UUID vehicleUuid) {
        lastUpdateTick.remove(vehicleUuid);
        lastAnchor.remove(vehicleUuid);
        List<Location> prev = activeBeams.remove(vehicleUuid);
        if (prev != null) {
            restoreBlocks(prev);
        }
    }

    public void clearAll() {
        for (UUID id : new ArrayList<>(activeBeams.keySet())) {
            clearHeadlights(id);
        }
    }

    private static void restoreBlocks(List<Location> locs) {
        for (Location cell : locs) {
            World world = cell.getWorld();
            if (world == null || !world.isChunkLoaded(cell.getBlockX() >> 4, cell.getBlockZ() >> 4)) continue;
            BlockData real = cell.getBlock().getBlockData();
            for (Player p : world.getPlayers()) {
                if (p.getLocation().distanceSquared(cell) <= RANGE_SQ) {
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
