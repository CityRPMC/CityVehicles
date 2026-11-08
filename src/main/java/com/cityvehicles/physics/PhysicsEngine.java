package com.cityvehicles.physics;

import com.cityvehicles.api.event.VehicleCollisionEvent;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.SurfaceType;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.render.VehicleRenderer;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Input;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.SmallFireball;
import org.bukkit.util.Vector;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * Unified 20Hz Physics Engine supporting all 10 vehicle categories, 5-speed + Reverse gearbox,
 * Spacebar handbrake drifting, surface friction, water stalling, tow hitch articulation,
 * and visual-by-default collision handling.
 */
public class PhysicsEngine {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final double KMH_TO_BLOCKS_PER_TICK = 1.0 / 72.0; // 1 block/sec = 3.6 km/h -> 20 ticks/sec = 72

    private final FileConfiguration config;
    private final VehicleRenderer renderer;

    public PhysicsEngine(FileConfiguration config, VehicleRenderer renderer) {
        this.config = config;
        this.renderer = renderer;
    }

    public void tickAll(Collection<ActiveVehicle> activeVehicles, Map<UUID, ActiveVehicle> byUuid) {
        for (ActiveVehicle vehicle : activeVehicles) {
            Location loc = vehicle.getLocation();
            World world = loc.getWorld();
            // Paper 26.3+ optimization: never tick or query blocks in unloaded chunks
            if (world == null || !world.isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4)) {
                continue;
            }
            if (vehicle.isShowroomDisplay()) {
                continue;
            }
            boolean isIdleParked = vehicle.getDriverUuid() == null
                    && Math.abs(vehicle.getCurrentSpeedKmh()) < 0.01
                    && vehicle.getActiveAnimations().isEmpty()
                    && !vehicle.getOwnedVehicle().isSirensEnabled()
                    && vehicle.getTowingVehicleUuid() == null;
            if (isIdleParked) {
                // Zero-tick sleep mode for parked vehicles: 0 MSPT and 0 network packets
                continue;
            }
            tickVehicle(vehicle, byUuid);
            renderer.updateTransforms(vehicle, 0.05);
        }
    }

    private void tickVehicle(ActiveVehicle vehicle, Map<UUID, ActiveVehicle> byUuid) {
        Location loc = vehicle.getLocation();
        World world = loc.getWorld();
        if (world == null) return;

        OwnedVehicle owned = vehicle.getOwnedVehicle();
        VehicleTemplate template = vehicle.getTemplate();
        VehicleStatSpec stats = template.stats();
        VehicleCategory category = template.category();

        Player driver = vehicle.getDriver();
        Input input = driver != null ? driver.getCurrentInput() : null;

        boolean forward = input != null && input.isForward();
        boolean backward = input != null && input.isBackward();
        boolean left = input != null && input.isLeft();
        boolean right = input != null && input.isRight();
        boolean jump = input != null && input.isJump();
        boolean sneak = input != null && input.isSneak();
        boolean sprint = input != null && input.isSprint();

        // Check surface underneath
        Block belowBlock = loc.clone().subtract(0, 0.25, 0).getBlock();
        Block currentBlock = loc.getBlock();
        SurfaceType surface = currentBlock.getType() == Material.WATER
                ? SurfaceType.WATER
                : SurfaceType.fromBlockMaterial(belowBlock.getType());

        // Water stalling check for non-amphibious land vehicles
        if (surface == SurfaceType.WATER && !category.isWaterCapable()
                && config.getBoolean("physics.water.stall-land-vehicles", true)) {
            if (!vehicle.isWaterStalled()) {
                vehicle.setWaterStalled(true);
                vehicle.setCurrentSpeedKmh(0);
                world.playSound(loc, Sound.BLOCK_FIRE_EXTINGUISH, 1.0f, 0.8f);
                if (driver != null) {
                    driver.sendMessage(MM.deserialize("<red>⚠ Your vehicle stalled in deep water! Use <yellow>/vehicle recover</yellow> or a Tow Truck."));
                }
            }
        } else if (surface != SurfaceType.WATER && vehicle.isWaterStalled()) {
            vehicle.setWaterStalled(false);
        }

        boolean immobilized = owned.isWheelClamped() || owned.isImpounded() || owned.isBroken()
                || vehicle.isWaterStalled() || owned.getCurrentFuel() <= 0.001;

        double maxSpeedKmh = owned.getEffectiveMaxSpeedKmh(template);
        double accelRate = owned.getEffectiveAcceleration(template) * 0.12;
        double brakeRate = stats.brakeForce() * 0.18;
        double surfaceMult = stats.surfaceMultipliers().getOrDefault(surface, surface.getDefaultSpeedMultiplier());
        maxSpeedKmh *= surfaceMult;

        double speed = vehicle.getCurrentSpeedKmh();

        // 1. Throttle, Braking & 5-Speed Gearbox
        if (!immobilized && driver != null) {
            if (forward) {
                if (speed < -1.0) {
                    speed = Math.min(0.0, speed + brakeRate * 1.5);
                } else {
                    if (vehicle.getCurrentGear() <= 0) vehicle.setCurrentGear(1);
                    speed = Math.min(maxSpeedKmh, speed + accelRate);
                }
            } else if (backward) {
                if (speed > 1.0) {
                    speed = Math.max(0.0, speed - brakeRate * 1.5);
                } else {
                    vehicle.setCurrentGear(-1);
                    double maxReverse = -Math.min(38.0, maxSpeedKmh * 0.35);
                    speed = Math.max(maxReverse, speed - accelRate * 0.85);
                }
            } else {
                // Natural rolling drag
                speed *= 0.94;
                if (Math.abs(speed) < 0.4) {
                    speed = 0.0;
                }
            }

            // Consume fuel proportionally to throttle & speed
            if (config.getBoolean("fuel.enabled", true) && Math.abs(speed) > 0.5) {
                double consumed = (stats.fuelConsumptionRate() * 0.0025) * (0.4 + Math.abs(speed) / Math.max(40.0, maxSpeedKmh));
                owned.setCurrentFuel(Math.max(0.0, owned.getCurrentFuel() - consumed));
            }
        } else {
            speed *= 0.88;
            if (Math.abs(speed) < 0.4) speed = 0.0;
        }

        // Auto-shift 5-speed gearbox based on speed ratio
        if (speed > 0.5) {
            double ratio = speed / Math.max(30.0, maxSpeedKmh);
            int targetGear = Math.max(1, Math.min(5, (int) Math.ceil(ratio * 5.0)));
            vehicle.setCurrentGear(targetGear);
        } else if (speed < -0.5) {
            vehicle.setCurrentGear(-1);
        } else if (!forward && !backward) {
            vehicle.setCurrentGear(0);
        }

        vehicle.setCurrentSpeedKmh(speed);

        // 2. Steering & Spacebar Handbrake Drift
        float steerInput = 0f;
        if (left) steerInput -= 1f;
        if (right) steerInput += 1f;

        float currentSteer = vehicle.getSteeringAngleDeg();
        if (steerInput != 0f) {
            currentSteer = Math.max(-35f, Math.min(35f, currentSteer + steerInput * 5.5f));
        } else {
            currentSteer *= 0.72f;
            if (Math.abs(currentSteer) < 0.5f) currentSteer = 0f;
        }
        vehicle.setSteeringAngleDeg(currentSteer);

        boolean canDrift = (category == VehicleCategory.CAR || category == VehicleCategory.BIKE || category == VehicleCategory.HOVERCRAFT)
                && stats.handbrakeDriftEnabled() && owned.isDrifted();
        boolean drifting = canDrift && jump && Math.abs(speed) > 22.0 && Math.abs(steerInput) > 0.1f;
        vehicle.setHandbrakeActive(drifting);

        if (drifting) {
            speed *= 0.975; // slight drift scrub
            vehicle.setCurrentSpeedKmh(speed);
            float targetSlip = -steerInput * 22.0f;
            vehicle.setSlipAngleDeg(vehicle.getSlipAngleDeg() + (targetSlip - vehicle.getSlipAngleDeg()) * 0.25f);
            if (config.getBoolean("rendering.enable-tire-smoke", true)) {
                Location smokeLoc = VehicleRenderer.computeWorldOffset(loc, 0, 0.15, -stats.hitboxLength() * 0.38);
                world.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, smokeLoc, 2, 0.25, 0.05, 0.25, 0.01);
            }
        } else {
            vehicle.setSlipAngleDeg(vehicle.getSlipAngleDeg() * 0.78f);
        }

        // Apply yaw rotation from steering
        if (Math.abs(speed) > 0.5 || category == VehicleCategory.HELICOPTER || category == VehicleCategory.TANK) {
            double turnFactor = owned.getEffectiveTurningRadius(template) * 0.35;
            if (drifting) {
                turnFactor *= config.getDouble("physics.handbrake.drift-yaw-boost", 1.65);
            }
            float directionSign = speed >= 0 ? 1.0f : -1.0f;
            float deltaYaw = (float) (steerInput * turnFactor * directionSign);
            loc.setYaw((loc.getYaw() + deltaYaw) % 360f);
        }

        // Bike banking roll into turns
        if (category == VehicleCategory.BIKE) {
            float targetRoll = -steerInput * (float) Math.min(24.0, Math.abs(speed) * 0.3);
            vehicle.setBodyRollDeg(vehicle.getBodyRollDeg() + (targetRoll - vehicle.getBodyRollDeg()) * 0.3f);
        } else {
            vehicle.setBodyRollDeg(vehicle.getBodyRollDeg() * 0.8f);
        }

        // 3. Category-Specific Vertical & Special Articulation
        double verticalDelta = 0.0;
        switch (category) {
            case HELICOPTER -> {
                if (!immobilized && driver != null) {
                    vehicle.setRotorSpinDeg(vehicle.getRotorSpinDeg() + 34f);
                    if (jump) verticalDelta = 0.28;
                    else if (sprint) verticalDelta = -0.24;
                    else verticalDelta = 0.0;
                    vehicle.setBodyPitchDeg(forward ? 10f : (backward ? -8f : 0f));
                } else {
                    verticalDelta = belowBlock.getType().isSolid() ? 0.0 : -0.18;
                }
            }
            case PLANE -> {
                if (!immobilized && driver != null) {
                    vehicle.setRotorSpinDeg(vehicle.getRotorSpinDeg() + (float) (15f + Math.abs(speed) * 0.6f));
                    if (speed > 45.0 && jump) {
                        verticalDelta = 0.32;
                        vehicle.setBodyPitchDeg(-14f);
                    } else if (!belowBlock.getType().isSolid()) {
                        double pitchLookup = driver.getLocation().getPitch();
                        verticalDelta = Math.max(-0.35, Math.min(0.35, -pitchLookup * 0.008));
                        vehicle.setBodyPitchDeg((float) pitchLookup * 0.5f);
                    } else {
                        vehicle.setBodyPitchDeg(0f);
                    }
                } else if (!belowBlock.getType().isSolid()) {
                    verticalDelta = -0.22;
                }
            }
            case SUBMARINE -> {
                if (surface == SurfaceType.WATER) {
                    if (jump) verticalDelta = 0.16;
                    else if (sprint) verticalDelta = -0.16;
                    world.spawnParticle(Particle.BUBBLE, loc.clone().add(0, 0.4, 0), 3, 0.2, 0.1, 0.2, 0.02);
                } else if (!belowBlock.getType().isSolid()) {
                    verticalDelta = -0.18;
                }
            }
            case BOAT, HOVERCRAFT -> {
                if (currentBlock.getType() == Material.WATER) {
                    // Float cleanly at water surface
                    verticalDelta = 0.04;
                } else if (!belowBlock.getType().isSolid()) {
                    verticalDelta = -0.20;
                }
            }
            case TANK -> {
                if (driver != null) {
                    float relYaw = driver.getLocation().getYaw() - loc.getYaw();
                    vehicle.setTurretYawDeg(relYaw);
                    vehicle.setTurretPitchDeg(driver.getLocation().getPitch());
                    if (jump && vehicle.incrementAndGetSirenTick() % 20 == 0) {
                        // Fire tank shell projectile
                        Location muzzle = VehicleRenderer.computeWorldOffset(loc, 0, 1.55, 2.8);
                        SmallFireball shell = world.spawn(muzzle, SmallFireball.class);
                        shell.setShooter(driver);
                        shell.setDirection(driver.getLocation().getDirection().multiply(1.8));
                        world.playSound(muzzle, Sound.ENTITY_GENERIC_EXPLODE, 1.2f, 1.1f);
                    }
                }
                verticalDelta = computeGroundGravity(loc, belowBlock);
            }
            case DRILL -> {
                if (!immobilized && Math.abs(speed) > 1.0) {
                    vehicle.setDrillSpinDeg(vehicle.getDrillSpinDeg() + 28f);
                    if (config.getBoolean("physics.collisions.block-break-for-drills", true)) {
                        Location drillTip = VehicleRenderer.computeWorldOffset(loc, 0, 0.6, stats.hitboxLength() * 0.55);
                        Block frontBlock = drillTip.getBlock();
                        if (!frontBlock.getType().isAir() && frontBlock.getType().getHardness() > 0 && frontBlock.getType().getHardness() < 50) {
                            frontBlock.breakNaturally();
                            world.playSound(drillTip, Sound.BLOCK_STONE_BREAK, 0.9f, 0.8f);
                        }
                    }
                }
                verticalDelta = computeGroundGravity(loc, belowBlock);
            }
            case FORKLIFT -> {
                if (jump) {
                    vehicle.setForkliftHeightOffset(vehicle.getForkliftHeightOffset() + 0.06f);
                } else if (sprint) {
                    vehicle.setForkliftHeightOffset(vehicle.getForkliftHeightOffset() - 0.06f);
                }
                verticalDelta = computeGroundGravity(loc, belowBlock);
            }
            default -> verticalDelta = computeGroundGravity(loc, belowBlock);
        }

        // 4. Advance Forward Vector & Exact Bounding-Box Ground Snapping / Step-Up / Collision Detection
        double blocksPerTick = speed * KMH_TO_BLOCKS_PER_TICK;
        vehicle.setWheelSpinAngleDeg(vehicle.getWheelSpinAngleDeg() + (float) (blocksPerTick * 48.0));

        double yawRad = Math.toRadians(-loc.getYaw());
        double dx = Math.sin(yawRad) * blocksPerTick;
        double dz = Math.cos(yawRad) * blocksPerTick;

        boolean free3dCategory = category == VehicleCategory.PLANE
                || category == VehicleCategory.HELICOPTER
                || category == VehicleCategory.SUBMARINE
                || ((category == VehicleCategory.BOAT || category == VehicleCategory.HOVERCRAFT) && currentBlock.getType() == Material.WATER);

        if (free3dCategory) {
            Location nextLoc = loc.clone().add(dx, verticalDelta, dz);
            Block targetBlock = nextLoc.getBlock();
            if (!targetBlock.isPassable() && targetBlock.getType().isSolid()
                    && category != VehicleCategory.PLANE && category != VehicleCategory.HELICOPTER) {
                handleCollision(vehicle, Math.abs(speed), nextLoc, null);
                vehicle.setLocation(loc);
            } else {
                vehicle.setLocation(nextLoc);
            }
        } else {
            double nextX = loc.getX() + dx;
            double nextZ = loc.getZ() + dz;
            double currentY = loc.getY();

            int bx = Location.locToBlock(nextX);
            int bz = Location.locToBlock(nextZ);

            // Check if a solid wall (> 1.05 blocks higher than current wheel base) blocks the path ahead
            Block upperWall = world.getBlockAt(bx, Location.locToBlock(currentY + 1.15), bz);
            if (!upperWall.isPassable() && upperWall.getType().isSolid() && getBlockTopY(upperWall) > currentY + 1.05) {
                Location impactLoc = new Location(world, nextX, currentY, nextZ, loc.getYaw(), loc.getPitch());
                handleCollision(vehicle, Math.abs(speed), impactLoc, null);
                vehicle.setLocation(loc);
            } else {
                // Find the highest supporting surface top (road, slab, stair, curb) at (nextX, nextZ) <= currentY + 1.05
                double supportTopY = Double.NaN;
                int startBy = Location.locToBlock(currentY + 1.0);
                int endBy = Location.locToBlock(currentY - 1.5);
                for (int by = startBy; by >= endBy; by--) {
                    Block candidate = world.getBlockAt(bx, by, bz);
                    if (!candidate.isPassable() && candidate.getType().isSolid()) {
                        double topY = getBlockTopY(candidate);
                        if (topY <= currentY + 1.05) {
                            supportTopY = topY;
                            break;
                        }
                    }
                }

                double nextY;
                if (!Double.isNaN(supportTopY)) {
                    if (supportTopY >= currentY - 0.55) {
                        // Smoothly snap to road, slab (+0.5), stair, or 1-block curb without pogo-sticking
                        nextY = supportTopY;
                    } else {
                        // Smoothly fall toward supporting surface below
                        nextY = Math.max(supportTopY, currentY - 0.24);
                    }
                } else {
                    nextY = currentY + verticalDelta;
                }

                Location nextLoc = new Location(world, nextX, nextY, nextZ, loc.getYaw(), loc.getPitch());
                vehicle.setLocation(nextLoc);
            }
        }

        // Check entity collisions if moving fast
        if (Math.abs(speed) > 18.0) {
            for (Entity nearby : world.getNearbyEntities(vehicle.getLocation(), stats.hitboxWidth() * 0.6, stats.hitboxHeight() * 0.6, stats.hitboxLength() * 0.6)) {
                if (nearby instanceof LivingEntity living
                        && !vehicle.getSeatedPlayers().containsValue(living.getUniqueId())
                        && !vehicle.getAllSpawnedEntityUuids().contains(living.getUniqueId())) {
                    handleCollision(vehicle, Math.abs(speed), living.getLocation(), living);
                    break;
                }
            }
        }

        // 5. Tow Hitch Articulation (smoothly pull any towed vehicle)
        if (vehicle.getTowedVehicleUuid() != null && byUuid != null) {
            ActiveVehicle towed = byUuid.get(vehicle.getTowedVehicleUuid());
            if (towed != null) {
                Location hitchLoc = VehicleRenderer.computeWorldOffset(vehicle.getLocation(), 0, 0, -stats.hitboxLength() * 0.95);
                hitchLoc.setYaw(vehicle.getLocation().getYaw());
                towed.setLocation(hitchLoc);
            }
        }

        // 6. Exhaust particles & Actionbar HUD
        if (config.getBoolean("rendering.enable-exhaust-particles", true) && driver != null && !immobilized) {
            Location exhaustLoc = VehicleRenderer.computeWorldOffset(vehicle.getLocation(), -0.45, 0.25, -stats.hitboxLength() * 0.48);
            world.spawnParticle(Particle.SMOKE, exhaustLoc, 1, 0.04, 0.04, 0.04, 0.01);
        }

        if (driver != null) {
            sendDriverHud(driver, vehicle);
        }
    }

    private double computeGroundGravity(Location loc, Block belowBlock) {
        if (loc.getBlock().getType() == Material.WATER) {
            return config.getDouble("physics.water.sink-gravity", -0.08);
        }
        if (!belowBlock.getType().isSolid()) {
            return -0.24;
        }
        return 0.0;
    }

    private static double getBlockTopY(Block block) {
        var box = block.getBoundingBox();
        if (box.getHeight() > 0.001) {
            return box.getMaxY();
        }
        return block.getY() + 1.0;
    }

    private void handleCollision(ActiveVehicle vehicle, double impactSpeedKmh, Location impactLoc, Entity hitEntity) {
        boolean damageVehicle = config.getBoolean("physics.collisions.damage-vehicle-health", false);
        boolean trampleEntity = config.getBoolean("physics.collisions.pedestrian-trample-damage", false);

        double calcVehicleDmg = damageVehicle ? Math.max(0.0, (impactSpeedKmh - 25.0) * 0.45) : 0.0;
        double calcEntityDmg = (trampleEntity && hitEntity != null) ? Math.max(0.0, impactSpeedKmh * 0.18) : 0.0;

        VehicleCollisionEvent event = new VehicleCollisionEvent(vehicle, impactSpeedKmh, impactLoc, hitEntity, calcVehicleDmg, calcEntityDmg);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) return;

        // Visual-only crash sparks, sound, deceleration, and optional rollover animation
        if (config.getBoolean("physics.collisions.knockback-deceleration", true)) {
            vehicle.setCurrentSpeedKmh(vehicle.getCurrentSpeedKmh() * -0.25);
        }

        World world = impactLoc.getWorld();
        if (world != null && config.getBoolean("physics.collisions.visual-sparks-and-sound", true) && impactSpeedKmh > 15.0) {
            world.spawnParticle(Particle.ELECTRIC_SPARK, impactLoc.clone().add(0, 0.6, 0), 18, 0.4, 0.3, 0.4, 0.15);
            world.spawnParticle(Particle.CRIT, impactLoc.clone().add(0, 0.6, 0), 12, 0.4, 0.3, 0.4, 0.1);
            world.playSound(impactLoc, Sound.BLOCK_ANVIL_LAND, 0.65f, 1.35f);
        }

        if (impactSpeedKmh > 65.0 && config.getBoolean("physics.collisions.rollover-animation-on-hard-impact", true)) {
            vehicle.playAnimation("rolling");
        }

        // Only apply vehicle HP damage if enabled in config or modified by an API listener
        if (event.getVehicleDamage() > 0.0) {
            OwnedVehicle owned = vehicle.getOwnedVehicle();
            double nextHp = Math.max(0.0, owned.getCurrentHealth() - event.getVehicleDamage());
            owned.setCurrentHealth(nextHp);
            if (nextHp <= 0.0) {
                owned.setBroken(true);
                vehicle.playAnimation("wreck");
                if (config.getBoolean("physics.collisions.engine-fire-when-critical", false)) {
                    vehicle.setEngineOnFire(true);
                }
            }
        }

        // Only apply entity trample damage/knockback if enabled in config
        if (hitEntity instanceof LivingEntity living) {
            if (event.getEntityDamage() > 0.0) {
                living.damage(event.getEntityDamage());
            }
            if (config.getBoolean("physics.collisions.pedestrian-knockback", false)) {
                Vector dir = living.getLocation().toVector().subtract(vehicle.getLocation().toVector()).normalize().multiply(0.6).setY(0.35);
                living.setVelocity(dir);
            }
        }
    }

    private void sendDriverHud(Player driver, ActiveVehicle vehicle) {
        OwnedVehicle owned = vehicle.getOwnedVehicle();
        VehicleTemplate template = vehicle.getTemplate();

        int speedInt = (int) Math.round(Math.abs(vehicle.getCurrentSpeedKmh()));
        String gear = vehicle.getGearDisplay();
        double maxFuel = Math.max(1.0, owned.getEffectiveFuelTankLiters(template));
        int fuelPct = (int) Math.round((owned.getCurrentFuel() / maxFuel) * 100.0);
        int hpInt = (int) Math.round(owned.getCurrentHealth());

        String fuelColor = fuelPct > 35 ? "<green>" : (fuelPct > 15 ? "<yellow>" : "<red>");
        String statusBadge = owned.isWheelClamped() ? " <red>[CLAMPED]"
                : (vehicle.isWaterStalled() ? " <red>[STALLED]"
                : (vehicle.isHandbrakeActive() ? " <gold>[DRIFT]"
                : (owned.isSirensEnabled() ? " <aqua>[SIREN]" : "")));

        String hud = String.format(
                "<aqua>⚡ %d km/h</aqua> <dark_gray>|</dark_gray> <gold>⚙ [%s]</gold> <dark_gray>|</dark_gray> %s⛽ %d%%</%s> <dark_gray>|</dark_gray> <red>❤ %d</red>%s",
                speedInt,
                gear,
                fuelColor,
                fuelPct,
                fuelColor.substring(1, fuelColor.length() - 1),
                hpInt,
                statusBadge
        );
        driver.sendActionBar(MM.deserialize(hud));
    }
}
