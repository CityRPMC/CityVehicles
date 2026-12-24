package com.cityvehicles.physics;

import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.render.VehicleRenderer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;

import java.util.function.BiConsumer;

/**
 * Marine movement, buoyancy, and water-column sampling for boats, hovercraft, and submarines.
 */
public final class MarineMovement {

    private MarineMovement() {}

    /** Smoothly locks a boat's Y onto the water surface with a gentle wave bob. */
    public static double computeBoatTargetY(double currentY, double waterSurfaceY, long tick) {
        double bob = Math.sin(tick * 0.14) * 0.035;
        double desiredY = waterSurfaceY + bob;
        return currentY + (desiredY - currentY) * 0.35;
    }

    /** Scans the water column around {@code loc} to locate the top water surface Y, or {@code null} if dry. */
    public static Double findWaterSurfaceY(Location loc) {
        World world = loc.getWorld();
        if (world == null) return null;
        int bx = loc.getBlockX();
        int by = loc.getBlockY();
        int bz = loc.getBlockZ();
        for (int dy = 1; dy >= -1; dy--) {
            Block b = world.getBlockAt(bx, by + dy, bz);
            if (b.getType() == Material.WATER) {
                Block above = world.getBlockAt(bx, by + dy + 1, bz);
                if (above.getType() == Material.WATER) {
                    return (double) (above.getY()) + 0.85;
                }
                return (double) b.getY() + 0.85;
            }
        }
        return null;
    }

    /** Moves a boat, hovercraft, or submarine cleanly with dock/shore collision checks. */
    public static void moveMarine(
            ActiveVehicle vehicle,
            VehicleCategory category,
            Location loc,
            Location nextLoc,
            double speed,
            long tick,
            VehicleStatSpec stats,
            BiConsumer<Double, Location> onCollision
    ) {
        if (category == VehicleCategory.BOAT || category == VehicleCategory.HOVERCRAFT) {
            Location bowProbe = VehicleRenderer.computeWorldOffset(nextLoc, 0, 0.35, stats.hitboxLength() * 0.42);
            Block shoreBlock = bowProbe.getBlock();
            if (!shoreBlock.isPassable() && shoreBlock.getType().isSolid()) {
                if (onCollision != null) onCollision.accept(Math.abs(speed), bowProbe);
                vehicle.setLocation(loc);
            } else {
                Double nextWaterY = findWaterSurfaceY(nextLoc);
                if (nextWaterY != null) {
                    nextLoc.setY(computeBoatTargetY(loc.getY(), nextWaterY, tick));
                }
                vehicle.setLocation(nextLoc);
            }
        } else {
            Block targetBlock = nextLoc.getBlock();
            if (!targetBlock.isPassable() && targetBlock.getType().isSolid()) {
                if (onCollision != null) onCollision.accept(Math.abs(speed), nextLoc);
                vehicle.setLocation(loc);
            } else {
                vehicle.setLocation(nextLoc);
            }
        }
    }
}
