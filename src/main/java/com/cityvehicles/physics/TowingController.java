package com.cityvehicles.physics;

import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.render.VehicleRenderer;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;

/**
 * Articulated flatbed winch loading/unloading and trailer-follow hitch controller.
 */
public final class TowingController {

    private TowingController() {}

    /**
     * Computes articulated trailer-follow yaw (Minecraft degrees: 0 = +Z, 90 = -X)
     * pointing from the towed vehicle toward the tow hitch anchor.
     */
    public static float computeTrailerFollowYaw(double hitchX, double hitchZ, double towedX, double towedZ, float fallbackYaw) {
        double dx = hitchX - towedX;
        double dz = hitchZ - towedZ;
        if ((dx * dx + dz * dz) < 0.0004) {
            return normalizeYaw(fallbackYaw);
        }
        return normalizeYaw((float) Math.toDegrees(Math.atan2(-dx, dz)));
    }

    public static void tickTowLink(
            ActiveVehicle vehicle,
            VehicleTemplate template,
            VehicleStatSpec stats,
            World world,
            Location loc,
            Player driver,
            double blocksPerTick,
            long tick,
            Map<UUID, ActiveVehicle> byUuid,
            VehicleRenderer renderer,
            MessageService messageService,
            BiFunction<Double, Double, Double> supportTopYLookup
    ) {
        if (vehicle.getTowedVehicleUuid() == null || byUuid == null) return;
        ActiveVehicle towed = byUuid.get(vehicle.getTowedVehicleUuid());
        if (towed == null || towed.getLocation().getWorld() != world) return;

        if (template.isFlatbedCarrier()) {
            boolean winching = vehicle.stepTowLoad();
            if (winching && tick % 6 == 0) {
                world.playSound(loc, vehicle.isTowUnloading() ? Sound.BLOCK_PISTON_CONTRACT : Sound.BLOCK_CHAIN_PLACE,
                        SoundCategory.MASTER, 0.55f, vehicle.isTowUnloading() ? 0.75f : 1.1f);
            }
            double[] pose = template.flatbed().interpolateWinch(vehicle.getTowLoadProgress());
            Location deckLoc = VehicleRenderer.computeWorldOffset(
                    vehicle.getLocation(), 0, pose[0], pose[1],
                    vehicle.getBodyPitchDeg(), vehicle.getBodyRollDeg());
            deckLoc.setYaw(vehicle.getLocation().getYaw());
            towed.setBodyPitchDeg((float) (vehicle.getBodyPitchDeg() + pose[2]));
            towed.setBodyRollDeg(vehicle.getBodyRollDeg());
            towed.setLocation(deckLoc);
            towed.setCurrentSpeedKmh(0.0);
            towed.markRenderDirty();
            renderer.updateTransforms(towed, 0.05);

            if (vehicle.isTowUnloading() && vehicle.getTowLoadProgress() <= 0.01f) {
                towed.setTowingVehicleUuid(null);
                towed.setBodyPitchDeg(0f);
                towed.setBodyRollDeg(0f);
                towed.markRenderDirty();
                vehicle.setTowedVehicleUuid(null);
                vehicle.setTowUnloading(false);
                vehicle.setTowLoadProgress(0f);
                world.playSound(loc, Sound.BLOCK_IRON_TRAPDOOR_OPEN, SoundCategory.MASTER, 0.7f, 0.9f);
                if (driver != null) {
                    MessageService.sendOrFallback(messageService, driver, "flatbed-unloaded", Map.of(),
                            "<green>✔ Vehicle unloaded off the flatbed ramp.");
                }
            }
        } else {
            Location hitchAnchor = VehicleRenderer.computeWorldOffset(vehicle.getLocation(), 0, 0, -stats.hitboxLength() * 0.52);
            double followDist = Math.max(2.2, (stats.hitboxLength() + towed.getTemplate().stats().hitboxLength()) * 0.52);
            Location prevTowed = towed.getLocation();
            float trailYaw = computeTrailerFollowYaw(
                    hitchAnchor.getX(), hitchAnchor.getZ(),
                    prevTowed.getX(), prevTowed.getZ(),
                    towed.getTowedYaw()
            );
            double rad = Math.toRadians(trailYaw);
            double nextX = hitchAnchor.getX() + Math.sin(rad) * followDist;
            double nextZ = hitchAnchor.getZ() - Math.cos(rad) * followDist;
            double towedY = supportTopYLookup.apply(nextX, nextZ);
            if (Double.isNaN(towedY)) towedY = vehicle.getLocation().getY();
            Location hitchLoc = new Location(world, nextX, towedY, nextZ, trailYaw, 0f);
            towed.setTowedYaw(trailYaw);
            towed.setWheelSpinAngleDeg(towed.getWheelSpinAngleDeg() + (float) (blocksPerTick * 48.0));
            towed.setLocation(hitchLoc);
            towed.markRenderDirty();
            renderer.updateTransforms(towed, 0.05);
        }
    }

    private static float normalizeYaw(float yaw) {
        yaw %= 360f;
        if (yaw >= 180f) yaw -= 360f;
        if (yaw < -180f) yaw += 360f;
        return yaw;
    }
}
