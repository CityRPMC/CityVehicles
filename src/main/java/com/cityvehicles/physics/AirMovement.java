package com.cityvehicles.physics;

import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.render.VehicleRenderer;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * Flight physics & collision helper for planes and helicopters.
 * Enforces no reverse thrust, descent via {@code S} (or {@code Ctrl}), sky ceiling limit,
 * multi-point wingtip/bow wall probes, and overhead roof probes.
 */
public final class AirMovement {

    public record CeilingResult(double nextY, boolean hitCeiling) {}

    private AirMovement() {}

    /**
     * Aircraft speed step: planes and helicopters CANNOT reverse ({@code speed >= 0.0} always).
     * {@code W} applies smooth forward thrust; {@code S} brakes airspeed/groundspeed smoothly down to 0.
     */
    public static double stepAircraftSpeed(
            VehicleCategory category,
            double speed,
            double maxSpeedKmh,
            double accelRate,
            double brakeRate,
            boolean forward,
            boolean backward
    ) {
        double cur = Math.max(0.0, speed);
        if (forward) {
            return PhysicsEngine.stepForwardSpeed(cur, maxSpeedKmh, accelRate, brakeRate);
        }
        if (backward) {
            double brake = category == VehicleCategory.HELICOPTER ? brakeRate * 1.15 : brakeRate * 1.35;
            return Math.max(0.0, cur - brake);
        }
        // Planes glide with low drag; helicopters decelerate smoothly back toward a stable hover
        double drag = category == VehicleCategory.HELICOPTER
                ? 0.55 + cur * 0.025
                : 0.22 + cur * 0.008;
        return cur <= drag ? 0.0 : cur - drag;
    }

    /** Helicopter vertical velocity: {@code Space} climbs, {@code S}/{@code Ctrl} descends, neutral holds hover. */
    public static double computeHelicopterVerticalDelta(
            boolean driverActive,
            boolean climb,
            boolean descend,
            boolean onSolidGround,
            double climbRate,
            double descendRate
    ) {
        if (!driverActive) {
            return onSolidGround ? 0.0 : -0.18;
        }
        if (climb) {
            return Math.abs(climbRate);
        }
        if (descend) {
            return -Math.abs(descendRate);
        }
        return 0.0;
    }

    /**
     * Plane vertical velocity:
     * {@code Space} climbs once above liftoff speed, {@code S}/{@code Ctrl} descends,
     * neutral holds auto-level cruise (or gentle glide descent below stall speed).
     */
    public static double computePlaneVerticalDelta(
            boolean driverActive,
            boolean jump,
            boolean descend,
            boolean onGround,
            double speedKmh,
            double liftoffSpeedKmh
    ) {
        if (onGround) {
            return (driverActive && jump && Math.abs(speedKmh) >= liftoffSpeedKmh) ? 0.32 : 0.0;
        }
        if (!driverActive) {
            return -0.22;
        }
        if (jump) {
            return 0.30;
        }
        if (descend) {
            return -0.28;
        }
        return Math.abs(speedKmh) >= liftoffSpeedKmh * 0.55 ? 0.0 : -0.14;
    }

    /** Clamps aircraft Y altitude to {@code maxAltitudeY} (sky ceiling, default 300.0). */
    public static CeilingResult clampToCeiling(double nextY, double currentY, double maxAltitudeY) {
        if (maxAltitudeY <= 0.0 || nextY <= maxAltitudeY) {
            return new CeilingResult(nextY, false);
        }
        return new CeilingResult(Math.min(Math.max(currentY, maxAltitudeY), maxAltitudeY), true);
    }

    /**
     * Generates local collision probe offsets {@code [sideX, y, forwardZ, isRoof]} for aircraft wall and ceiling checks.
     * Ensures wingtips/tails cannot clip walls and climbing cannot clip through roofs.
     */
    public static List<double[]> computeAircraftProbeOffsets(
            double halfWidth,
            double halfLength,
            double bodyHeight,
            boolean movingForward,
            boolean climbing
    ) {
        List<double[]> probes = new ArrayList<>();
        double bumperZ = movingForward ? halfLength : -halfLength;
        double lowY = 0.6;
        double midY = Math.max(1.2, bodyHeight * 0.65);
        for (double side : new double[]{-halfWidth, 0.0, halfWidth}) {
            probes.add(new double[]{side, lowY, bumperZ, 0.0});
            probes.add(new double[]{side, midY, bumperZ, 0.0});
        }
        probes.add(new double[]{-halfWidth, midY, 0.0, 0.0});
        probes.add(new double[]{halfWidth, midY, 0.0, 0.0});
        if (climbing) {
            double roofY = Math.max(1.8, bodyHeight);
            for (double side : new double[]{-halfWidth, 0.0, halfWidth}) {
                probes.add(new double[]{side, roofY, halfLength * 0.7, 1.0});
                probes.add(new double[]{side, roofY, -halfLength * 0.7, 1.0});
            }
        }
        return probes;
    }

    /** Executes 3D aircraft movement with wall, wingtip, roof, ceiling, and ground-touchdown checks. */
    public static boolean moveAircraft(
            ActiveVehicle vehicle,
            Location loc,
            Location nextLoc,
            World world,
            double speed,
            double verticalDelta,
            double maxAltitudeY,
            VehicleStatSpec stats,
            BiConsumer<Double, Location> onCollision
    ) {
        double halfW = Math.max(0.4, stats.hitboxWidth() * 0.45);
        double halfL = Math.max(0.6, stats.hitboxLength() * 0.45);
        double bodyH = Math.max(1.4, stats.hitboxHeight());
        boolean movingFwd = speed >= 0.0;
        boolean climbing = verticalDelta > 0.0;

        boolean hitWall = false;
        boolean hitRoof = false;
        for (double[] off : computeAircraftProbeOffsets(halfW, halfL, bodyH, movingFwd, climbing)) {
            Location probe = VehicleRenderer.computeWorldOffset(nextLoc, off[0], off[1], off[2]);
            Block b = probe.getBlock();
            if (!b.isPassable() && b.getType().isSolid()) {
                if (off[3] > 0.5) {
                    hitRoof = true;
                } else {
                    hitWall = true;
                    if (onCollision != null) onCollision.accept(Math.abs(speed), probe);
                    break;
                }
            }
        }
        if (hitWall) {
            nextLoc.setX(loc.getX());
            nextLoc.setZ(loc.getZ());
        }
        if (hitRoof) {
            nextLoc.setY(loc.getY());
            vehicle.setVerticalVelocity(0.0);
        }

        // Sky ceiling enforcement
        CeilingResult ceil = clampToCeiling(nextLoc.getY(), loc.getY(), maxAltitudeY);
        nextLoc.setY(ceil.nextY());
        if (ceil.hitCeiling()) {
            vehicle.setVerticalVelocity(0.0);
        }

        // Ground / roof / helipad touchdown clamping
        Block groundUnder = nextLoc.clone().subtract(0, 0.05, 0).getBlock();
        if (groundUnder.getType().isSolid() && verticalDelta <= 0.0) {
            double groundTopY = groundUnder.getY() + 1.0;
            if (nextLoc.getY() < groundTopY) {
                nextLoc.setY(groundTopY);
            }
            vehicle.setBodyPitchDeg(0f);
            vehicle.setBodyRollDeg(0f);
        }
        if (nextLoc.getY() < world.getMinHeight() + 1.0) {
            nextLoc.setY(world.getMinHeight() + 1.0);
        }
        vehicle.setLocation(nextLoc);
        return ceil.hitCeiling();
    }
}
