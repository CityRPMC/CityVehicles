package com.cityvehicles.physics;

import com.cityvehicles.agreement.AgreementManager;
import com.cityvehicles.api.event.VehicleCollisionEvent;
import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.enforcement.EnforcementManager;
import com.cityvehicles.integration.CityHealthBridge;
import com.cityvehicles.integration.CityPoliceBridge;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.integration.WorldGuardBridge;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.BoneRole;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.SurfaceType;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleSoundSpec;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.render.HeadlightManager;
import com.cityvehicles.render.VehicleRenderer;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Input;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.SmallFireball;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 20Hz VehiclesPlus-parity Physics Engine supporting all 10 vehicle categories, 5-speed + Reverse gearbox,
 * engine audio state machine, horn, custom exhaust offsets, slope pitching, {@code 0.6} slab/stair step-height,
 * Spacebar handbrake drifting, surface friction, water stalling, turret gunners, and tow hitches.
 */
public class PhysicsEngine {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final double KMH_TO_BLOCKS_PER_TICK = 1.0 / 72.0; // 1 block/sec = 3.6 km/h -> 20 ticks/sec = 72

    private FileConfiguration config;
    private final VehicleRenderer renderer;
    private final Set<UUID> turnAssistPlayers = new HashSet<>();
    private final Map<UUID, Float> lastDriverLookYaw = new HashMap<>();
    private volatile double avgTickMicros;
    private volatile int lastTickedVehicles;
    private volatile int lastSleepingVehicles;
    private HeadlightManager headlightManager;
    private WorldGuardBridge worldGuardBridge;
    private EnforcementManager enforcementManager;
    private AgreementManager agreementManager;
    private EconomyBridge economyBridge;
    private CityTaxesBridge taxesBridge;
    private CityPoliceBridge policeBridge;
    private CityHealthBridge healthBridge;
    private com.cityvehicles.prefs.PlayerPrefsManager prefsManager;
    private java.util.function.Consumer<ActiveVehicle> testDriveExpireHandler;

    public void setPrefsManager(com.cityvehicles.prefs.PlayerPrefsManager prefsManager) {
        this.prefsManager = prefsManager;
    }

    // Cached config values (fixes B3 reload bug & eliminates repeated YAML lookups in 20Hz loop)
    private boolean cfgStallInWater;
    private double cfgAccelMult;
    private double cfgBrakeMult;
    private boolean cfgFuelEnabled;
    private double cfgFuelMult;
    private boolean cfgTireSmoke;
    private double cfgSteerMult;
    private double cfgDriftYawBoost;
    private double cfgStepHeight;
    private double cfgGravity;
    private boolean cfgBlockBreakDrills;
    private boolean cfgDamageVehicleHealth;
    private double cfgDamageMinSpeed;
    private boolean cfgOccupantDamage;
    private double cfgOccupantDamageMinSpeed;
    private boolean cfgTrampleDamage;
    private boolean cfgPedestrianKnockback;
    private boolean cfgCarVsCarEnabled;
    private boolean cfgWeatherGripEnabled;
    private boolean cfgIgnitionEnabled;
    private double cfgIdleFuelRate;
    private boolean cfgTraumaEnabled;
    private double cfgTraumaThreshold;
    private double cfgTraumaChance;
    private boolean cfgAmbStabilize;
    private boolean cfgExhaustParticles;
    private boolean cfgKnockbackDecel;
    private boolean cfgVisualSparks;
    private boolean cfgEngineFireOnCritical;
    private boolean cfgTireWearEnabled;
    private boolean cfgBatteryDrainEnabled;

    public PhysicsEngine(FileConfiguration config, VehicleRenderer renderer) {
        this.config = config;
        this.renderer = renderer;
        reloadConfig(config);
    }

    public void reloadConfig(FileConfiguration newConfig) {
        if (newConfig != null) this.config = newConfig;
        this.cfgStallInWater = config.getBoolean("physics.water.stall-land-vehicles", true);
        this.cfgAccelMult = config.getDouble("physics.acceleration-multiplier", 1.0);
        this.cfgBrakeMult = config.getDouble("physics.brake-multiplier", 1.0);
        this.cfgFuelEnabled = config.getBoolean("fuel.enabled", true);
        this.cfgFuelMult = config.getDouble("fuel.consumption-multiplier", 1.0);
        this.cfgTireSmoke = config.getBoolean("rendering.enable-tire-smoke", true);
        this.cfgSteerMult = config.getDouble("physics.steering-multiplier", 1.0);
        this.cfgDriftYawBoost = config.getDouble("physics.handbrake.drift-yaw-boost", 1.65);
        this.cfgStepHeight = config.getDouble("physics.step-height", 0.6);
        this.cfgGravity = config.getDouble("physics.gravity", 0.08);
        this.cfgBlockBreakDrills = config.getBoolean("physics.collisions.block-break-for-drills", true);
        this.cfgDamageVehicleHealth = config.getBoolean("physics.collisions.damage-vehicle-health", true);
        this.cfgDamageMinSpeed = config.getDouble("physics.collisions.damage-min-speed-kmh", 45.0);
        this.cfgOccupantDamage = config.getBoolean("physics.collisions.occupant-damage-enabled", true);
        this.cfgOccupantDamageMinSpeed = config.getDouble("physics.collisions.occupant-damage-min-speed-kmh", 55.0);
        this.cfgTrampleDamage = config.getBoolean("physics.collisions.pedestrian-trample-damage", false);
        this.cfgPedestrianKnockback = config.getBoolean("physics.collisions.pedestrian-knockback", false);
        this.cfgCarVsCarEnabled = config.getBoolean("physics.collisions.car-vs-car-enabled", true);
        this.cfgWeatherGripEnabled = config.getBoolean("physics.weather-grip-enabled", true);
        this.cfgIgnitionEnabled = config.getBoolean("physics.ignition.enabled", false);
        this.cfgIdleFuelRate = config.getDouble("physics.ignition.idle-fuel-per-tick", 0.00012);
        this.cfgTraumaEnabled = config.getBoolean("integrations.cityhealth.crash-injuries-enabled", false);
        this.cfgTraumaThreshold = config.getDouble("integrations.cityhealth.crash-speed-threshold-kmh", 75.0);
        this.cfgTraumaChance = config.getDouble("integrations.cityhealth.crash-injury-chance", 0.45);
        this.cfgAmbStabilize = config.getBoolean("integrations.cityhealth.ambulance-stabilization-enabled", true);
        this.cfgExhaustParticles = config.getBoolean("rendering.enable-exhaust-particles", true);
        this.cfgKnockbackDecel = config.getBoolean("physics.collisions.knockback-deceleration", true);
        this.cfgVisualSparks = config.getBoolean("physics.collisions.visual-sparks-and-sound", true);
        this.cfgEngineFireOnCritical = config.getBoolean("physics.collisions.engine-fire-when-critical", false);
        this.cfgTireWearEnabled = config.getBoolean("repair.tire-wear-enabled", true);
        this.cfgBatteryDrainEnabled = config.getBoolean("repair.battery-drain-enabled", true);
    }

    public void setAgreementManager(AgreementManager agreementManager) {
        this.agreementManager = agreementManager;
    }

    public void setHeadlightAndWorldGuard(HeadlightManager headlightManager, WorldGuardBridge worldGuardBridge) {
        this.headlightManager = headlightManager;
        this.worldGuardBridge = worldGuardBridge;
    }

    public void setEcosystemBridges(
            EnforcementManager enforcementManager,
            EconomyBridge economyBridge,
            CityTaxesBridge taxesBridge,
            CityPoliceBridge policeBridge,
            CityHealthBridge healthBridge
    ) {
        this.enforcementManager = enforcementManager;
        this.economyBridge = economyBridge;
        this.taxesBridge = taxesBridge;
        this.policeBridge = policeBridge;
        this.healthBridge = healthBridge;
    }

    public void setTestDriveExpireHandler(java.util.function.Consumer<ActiveVehicle> handler) {
        this.testDriveExpireHandler = handler;
    }

    public double getAvgTickMicros() {
        return avgTickMicros;
    }

    public int getLastTickedVehicles() {
        return lastTickedVehicles;
    }

    public int getLastSleepingVehicles() {
        return lastSleepingVehicles;
    }

    /** Toggles opt-in Turn-Assist Driver Camera (OFF by default). */
    public boolean toggleTurnAssist(UUID playerUuid) {
        if (playerUuid == null) return false;
        if (turnAssistPlayers.remove(playerUuid)) {
            lastDriverLookYaw.remove(playerUuid);
            return false;
        }
        turnAssistPlayers.add(playerUuid);
        return true;
    }

    public boolean isTurnAssistEnabled(UUID playerUuid) {
        return playerUuid != null && turnAssistPlayers.contains(playerUuid);
    }

    public void tickAll(Collection<ActiveVehicle> activeVehicles, Map<UUID, ActiveVehicle> byUuid) {
        long startNs = System.nanoTime();
        int ticked = 0;
        int sleeping = 0;
        long nowMs = System.currentTimeMillis();
        List<ActiveVehicle> expiredTestDrives = null;
        for (ActiveVehicle vehicle : activeVehicles) {
            if (vehicle.isShowroomDisplay() || vehicle.isAmbientTraffic() || vehicle.isAutonomousTransit()) {
                continue;
            }
            if (vehicle.isTestDriveExpired(nowMs)) {
                if (expiredTestDrives == null) expiredTestDrives = new ArrayList<>();
                expiredTestDrives.add(vehicle);
                continue;
            }
            if (vehicle.getTowingVehicleUuid() != null) {
                // Carried vehicle's transform is owned by its towing carrier / flatbed truck
                continue;
            }
            Location loc = vehicle.getLocation();
            World world = loc.getWorld();
            if (world == null || !world.isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4)) {
                sleeping++;
                continue;
            }
            boolean isIdleParked = vehicle.getDriverUuid() == null
                    && vehicle.getTurretGunner() == null
                    && Math.abs(vehicle.getCurrentSpeedKmh()) < 0.01
                    && Math.abs(vehicle.getVerticalVelocity()) < 0.005
                    && !vehicle.needsAnimationTick()
                    && !vehicle.isRenderDirty()
                    && vehicle.getTowingVehicleUuid() == null;
            if (isIdleParked) {
                if (vehicle.getActiveSoundPhase() != null) {
                    vehicle.setActiveSoundPhase(null, 0L);
                }
                sleeping++;
                continue;
            }
            tickVehicle(vehicle, byUuid);
            renderer.updateTransforms(vehicle, 0.05);
            if (headlightManager != null) {
                headlightManager.updateHeadlights(vehicle);
            }
            ticked++;
        }
        double elapsedUs = (System.nanoTime() - startNs) / 1000.0;
        this.avgTickMicros = this.avgTickMicros == 0.0 ? elapsedUs : (this.avgTickMicros * 0.90 + elapsedUs * 0.10);
        this.lastTickedVehicles = ticked;
        this.lastSleepingVehicles = sleeping;
        if (expiredTestDrives != null && testDriveExpireHandler != null) {
            for (ActiveVehicle expired : expiredTestDrives) {
                testDriveExpireHandler.accept(expired);
            }
        }
    }

    private void tickVehicle(ActiveVehicle vehicle, Map<UUID, ActiveVehicle> byUuid) {
        long tick = vehicle.incrementAndGetTick();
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
        boolean sprint = input != null && input.isSprint();

        // Check surface underneath (probe deeper through thin snow layers, carpets, slabs, or air gaps)
        Block belowBlock = loc.clone().subtract(0, 0.25, 0).getBlock();
        if (!belowBlock.getType().isSolid()
                || belowBlock.getType() == Material.SNOW
                || belowBlock.getType().name().endsWith("_CARPET")) {
            Block deeper = loc.clone().subtract(0, 0.65, 0).getBlock();
            if (deeper.getType().isSolid()) {
                belowBlock = deeper;
            }
        }
        Block currentBlock = loc.getBlock();
        SurfaceType surface = currentBlock.getType() == Material.WATER
                ? SurfaceType.WATER
                : SurfaceType.fromBlockMaterial(belowBlock.getType());

        // Water stalling check for non-amphibious land vehicles
        if (surface == SurfaceType.WATER && !category.isWaterCapable() && cfgStallInWater) {
            if (!vehicle.isWaterStalled()) {
                vehicle.setWaterStalled(true);
                vehicle.setCurrentSpeedKmh(0);
                world.playSound(loc, Sound.BLOCK_FIRE_EXTINGUISH, 1.0f, 0.8f);
                if (driver != null) {
                    driver.sendMessage(MM.deserialize("<red>⚠ Your vehicle stalled in deep water! Use <yellow>/vehicles recover</yellow> or a Tow Truck."));
                }
            }
        } else if (surface != SurfaceType.WATER && vehicle.isWaterStalled()) {
            vehicle.setWaterStalled(false);
        }

        boolean engineOff = cfgIgnitionEnabled && (!vehicle.isEngineOn() || owned.getBatteryHealth() <= 0.1);
        boolean immobilized = owned.isWheelClamped() || owned.isImpounded() || owned.isBroken()
                || vehicle.isWaterStalled() || owned.getCurrentFuel() <= 0.001 || engineOff;

        boolean wetRoad = cfgWeatherGripEnabled && world.hasStorm()
                && !category.isWaterCapable() && category != VehicleCategory.PLANE && category != VehicleCategory.HELICOPTER;
        double tirePenalty = owned.getTireHealth() <= 0.1 ? 0.45 : (owned.getTireHealth() < 30.0 ? 0.80 : 1.0);
        double enginePenalty = (owned.getEngineHealth() < 35.0 && (tick % 30L) < 10L) ? 0.85 : 1.0;
        double maxSpeedKmh = owned.getEffectiveMaxSpeedKmh(template);
        double accelRate = owned.getEffectiveAcceleration(template) * 0.014 * cfgAccelMult;
        double brakeRate = Math.max(1.0, stats.brakeForce() * 0.25) * cfgBrakeMult * (wetRoad ? 0.85 : 1.0);
        double surfaceMult = computeEffectiveSurfaceMultiplier(category, surface) * (wetRoad ? 0.90 : 1.0) * tirePenalty * enginePenalty;
        maxSpeedKmh *= surfaceMult;

        // Realistic misfire smoke & flat tire sound cues
        if (owned.getEngineHealth() < 35.0 && !immobilized && tick % 12L == 0L) {
            Location hood = VehicleRenderer.computeWorldOffset(loc, 0, 0.9, stats.hitboxLength() * 0.32);
            world.spawnParticle(Particle.LARGE_SMOKE, hood, 2, 0.18, 0.1, 0.18, 0.02);
        }
        if (owned.getTireHealth() <= 0.1 && Math.abs(vehicle.getCurrentSpeedKmh()) > 8.0 && tick % 15L == 0L) {
            world.playSound(loc, Sound.BLOCK_GRINDSTONE_USE, SoundCategory.MASTER, 0.35f, 0.7f);
        }
        // Gentle battery drain when parked with lights/sirens on; alternator recharge while driving
        if (cfgBatteryDrainEnabled) {
            if (Math.abs(vehicle.getCurrentSpeedKmh()) > 5.0 && driver != null && !immobilized) {
                owned.setBatteryHealth(owned.getBatteryHealth() + 0.008);
                owned.syncOverallHealth(stats.maxHealth());
            } else if ((engineOff || driver == null) && (owned.isLightsEnabled() || owned.isSirensEnabled())) {
                owned.setBatteryHealth(owned.getBatteryHealth() - 0.003);
                owned.syncOverallHealth(stats.maxHealth());
            }
        }

        double prevSpeed = vehicle.getCurrentSpeedKmh();
        double speed = prevSpeed;
        vehicle.setPrevSpeedKmh(prevSpeed);

        boolean canDrift = (category == VehicleCategory.CAR || category == VehicleCategory.BIKE || category == VehicleCategory.HOVERCRAFT)
                && stats.handbrakeDriftEnabled() && owned.isDrifted();
        boolean brakingNow = !immobilized && driver != null && (
                (forward && prevSpeed < -1.0)
                        || (backward && prevSpeed > 1.0)
        );
        // 1. Throttle, Braking, Cruise Control / Speed Limiter & 5-Speed Gearbox
        if (!immobilized && driver != null) {
            if (vehicle.isCruiseActive()) {
                boolean handbrakePressed = jump && canDrift;
                double zoneLimit = 0.0;
                if (worldGuardBridge != null && loc.getWorld() != null) {
                    var zoneOpt = worldGuardBridge.findSpeedZone(loc.getWorld().getName(), loc.getX(), loc.getZ());
                    if (zoneOpt.isPresent()) {
                        zoneLimit = zoneOpt.get().limitKmh();
                    }
                }
                double effectiveCruiseTarget = resolveEffectiveCruiseTarget(vehicle.getCruiseSpeedKmh(), zoneLimit);
                CruiseStepResult cruiseStep = stepSpeedWithCruise(
                        speed, effectiveCruiseTarget, maxSpeedKmh, accelRate, brakeRate,
                        forward, backward, handbrakePressed
                );
                speed = cruiseStep.nextSpeedKmh();
                if (!cruiseStep.keepCruiseActive()) {
                    vehicle.clearCruiseControl();
                } else if (speed > 0.5 && vehicle.getCurrentGear() <= 0) {
                    vehicle.setCurrentGear(1);
                }
            } else if (forward) {
                if (speed < -1.0) {
                    speed = Math.min(0.0, speed + brakeRate * 1.5);
                } else {
                    if (vehicle.getCurrentGear() <= 0) vehicle.setCurrentGear(1);
                    speed = stepForwardSpeed(speed, maxSpeedKmh, accelRate, brakeRate);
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
                speed = applyRollingResistance(speed);
            }

            // Calibrated fuel consumption (incl. tiny idle burn when ignition is enabled)
            if (cfgFuelEnabled) {
                if (Math.abs(speed) > 0.5) {
                    double consumed = (stats.fuelConsumptionRate() * 0.00035 * cfgFuelMult)
                            * (0.35 + Math.abs(speed) / Math.max(40.0, maxSpeedKmh));
                    owned.setCurrentFuel(Math.max(0.0, owned.getCurrentFuel() - consumed));
                } else if (cfgIgnitionEnabled && vehicle.isEngineOn()) {
                    owned.setCurrentFuel(Math.max(0.0, owned.getCurrentFuel() - cfgIdleFuelRate * cfgFuelMult));
                }
            }
        } else {
            vehicle.clearCruiseControl();
            speed = applyRollingResistance(applyRollingResistance(speed));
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

        // 2. Engine Audio State Machine & Horn
        tickEngineAudio(vehicle, world, loc, template.sounds(), driver != null && !immobilized, forward || backward, speed, prevSpeed, maxSpeedKmh, tick);
        if (driver != null && sprint && usesSprintForHorn(category)) {
            triggerHorn(vehicle);
        }

        // 3. Steering & Spacebar Handbrake Drift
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

        boolean drifting = canDrift && jump && Math.abs(speed) > 22.0 && Math.abs(steerInput) > 0.1f;
        vehicle.setHandbrakeActive(drifting);
        vehicle.setBraking(brakingNow || drifting || (jump && canDrift && Math.abs(prevSpeed) > 1.0));

        if (drifting) {
            speed *= 0.975;
            vehicle.setCurrentSpeedKmh(speed);
            if (cfgTireWearEnabled) {
                owned.setTireHealth(owned.getTireHealth() - 0.004);
            }
            float targetSlip = -steerInput * 22.0f;
            vehicle.setSlipAngleDeg(vehicle.getSlipAngleDeg() + (targetSlip - vehicle.getSlipAngleDeg()) * 0.25f);
            if (cfgTireSmoke) {
                Location smokeLoc = VehicleRenderer.computeWorldOffset(loc, 0, 0.15, -stats.hitboxLength() * 0.38);
                world.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, smokeLoc, 2, 0.25, 0.05, 0.25, 0.01);
            }
            if (tick % 8 == 0) {
                world.playSound(loc, Sound.BLOCK_GRINDSTONE_USE, SoundCategory.MASTER, 0.32f, 1.55f);
            }
        } else {
            vehicle.setSlipAngleDeg(vehicle.getSlipAngleDeg() * 0.78f);
            if (jump && canDrift) {
                double hb = brakeRate * 1.4;
                speed = Math.abs(speed) <= hb ? 0.0 : speed - Math.signum(speed) * hb;
                vehicle.setCurrentSpeedKmh(speed);
            }
        }

        boolean turnsInPlace = !stats.realisticSteering()
                || category == VehicleCategory.HELICOPTER
                || category == VehicleCategory.TANK;
        if (steerInput != 0f && (Math.abs(speed) > 0.5 || (turnsInPlace && driver != null && !immobilized))) {
            double turnRate = owned.getEffectiveTurningRadius(template) * 0.5 * cfgSteerMult;
            if (!turnsInPlace) {
                double lowSpeedRamp = Math.min(1.0, Math.abs(speed) / 12.0);
                double highSpeedDamping = 1.0 - 0.35 * Math.min(1.0, Math.abs(speed) / Math.max(1.0, maxSpeedKmh));
                turnRate *= lowSpeedRamp * highSpeedDamping;
            }
            if (drifting) {
                turnRate *= cfgDriftYawBoost;
            }
            if (owned.getTireHealth() <= 0.1) {
                turnRate *= 0.65;
            }
            float directionSign = speed >= 0 || turnsInPlace ? 1.0f : -1.0f;
            float deltaYaw = (float) (steerInput * turnRate * directionSign);
            loc.setYaw(normalizeYaw(loc.getYaw() + deltaYaw));
            vehicle.setLocation(loc);

            // Subtle cornering scrub so turning never adds speed
            if (!drifting && Math.abs(speed) > 15.0) {
                speed = applyCorneringDrag(speed, steerInput);
                vehicle.setCurrentSpeedKmh(speed);
            }

            // Opt-in Turn-Assist Driver Camera (OFF by default, auto-yields when player moves mouse)
            if (driver != null && isTurnAssistEnabled(driver.getUniqueId()) && Math.abs(speed) > 2.0) {
                float curLookYaw = driver.getLocation().getYaw();
                Float prevLook = lastDriverLookYaw.get(driver.getUniqueId());
                if (prevLook == null || Math.abs(normalizeYaw(curLookYaw - prevLook)) < 1.5f) {
                    float nextLook = normalizeYaw(curLookYaw + deltaYaw);
                    driver.setRotation(nextLook, driver.getLocation().getPitch());
                    lastDriverLookYaw.put(driver.getUniqueId(), nextLook);
                } else {
                    lastDriverLookYaw.put(driver.getUniqueId(), curLookYaw);
                }
            }
        } else if (driver != null && isTurnAssistEnabled(driver.getUniqueId())) {
            lastDriverLookYaw.put(driver.getUniqueId(), driver.getLocation().getYaw());
        }

        // Smooth sliding door progress & rotor/propeller RPM ramp
        vehicle.stepDoorSlide();
        boolean engineActive = !immobilized && driver != null;
        if (category == VehicleCategory.HELICOPTER || category == VehicleCategory.PLANE || category == VehicleCategory.BOAT) {
            vehicle.stepRotorRpm(engineActive);
        }

        // Bike / airborne plane / boat banking roll into turns
        if (category == VehicleCategory.BIKE) {
            float targetRoll = -steerInput * (float) Math.min(24.0, Math.abs(speed) * 0.3);
            vehicle.setBodyRollDeg(vehicle.getBodyRollDeg() + (targetRoll - vehicle.getBodyRollDeg()) * 0.3f);
        } else if (category == VehicleCategory.PLANE && !belowBlock.getType().isSolid()) {
            float targetRoll = -steerInput * (float) Math.min(22.0, Math.abs(speed) * 0.18);
            vehicle.setBodyRollDeg(vehicle.getBodyRollDeg() + (targetRoll - vehicle.getBodyRollDeg()) * 0.22f);
        } else if ((category == VehicleCategory.BOAT || category == VehicleCategory.HOVERCRAFT) && surface == SurfaceType.WATER) {
            float targetRoll = -steerInput * (float) Math.min(12.0, Math.abs(speed) * 0.16);
            vehicle.setBodyRollDeg(vehicle.getBodyRollDeg() + (targetRoll - vehicle.getBodyRollDeg()) * 0.25f);
        } else {
            vehicle.setBodyRollDeg(vehicle.getBodyRollDeg() * 0.8f);
        }

        // 4. Category-Specific Vertical & Turret Articulation
        double verticalDelta = 0.0;
        boolean onSolidGround = belowBlock.getType().isSolid();
        Double boatWaterSurfaceY = null;
        switch (category) {
            case HELICOPTER -> {
                if (!immobilized && driver != null) {
                    if (jump) verticalDelta = 0.28;
                    else if (sprint) verticalDelta = -0.24;
                    else verticalDelta = 0.0; // stable zero-drift hover
                    float targetPitch = forward ? 8f : (backward ? -6f : 0f);
                    vehicle.setBodyPitchDeg(vehicle.getBodyPitchDeg() + (targetPitch - vehicle.getBodyPitchDeg()) * 0.25f);
                } else {
                    verticalDelta = onSolidGround ? 0.0 : -0.18;
                    vehicle.setBodyPitchDeg(vehicle.getBodyPitchDeg() * 0.8f);
                }
            }
            case PLANE -> {
                boolean driverActive = !immobilized && driver != null;
                verticalDelta = computePlaneVerticalDelta(driverActive, jump, sprint, onSolidGround, speed, stats.liftoffSpeedKmh());
                float targetPitch;
                if (onSolidGround && verticalDelta <= 0.0) {
                    targetPitch = 0f;
                    vehicle.setBodyRollDeg(0f);
                } else if (verticalDelta > 0.05) {
                    targetPitch = -14f;
                } else if (verticalDelta < -0.05) {
                    targetPitch = 12f;
                } else {
                    targetPitch = 0f;
                }
                vehicle.setBodyPitchDeg(vehicle.getBodyPitchDeg() + (targetPitch - vehicle.getBodyPitchDeg()) * 0.2f);
                // Wingtip contrails on executive jets at high airborne cruise speed
                if (!onSolidGround && "cv_private_jet".equalsIgnoreCase(template.id()) && Math.abs(speed) > 100.0 && tick % 2 == 0) {
                    double wingX = stats.hitboxWidth() * 0.95;
                    world.spawnParticle(Particle.CLOUD, VehicleRenderer.computeWorldOffset(loc, wingX, 0.9, -0.8, vehicle.getBodyPitchDeg(), vehicle.getBodyRollDeg()), 1, 0.04, 0.04, 0.04, 0.0);
                    world.spawnParticle(Particle.CLOUD, VehicleRenderer.computeWorldOffset(loc, -wingX, 0.9, -0.8, vehicle.getBodyPitchDeg(), vehicle.getBodyRollDeg()), 1, 0.04, 0.04, 0.04, 0.0);
                }
            }
            case SUBMARINE -> {
                if (surface == SurfaceType.WATER) {
                    if (jump) verticalDelta = 0.16;
                    else if (sprint) verticalDelta = -0.16;
                    world.spawnParticle(Particle.BUBBLE, loc.clone().add(0, 0.4, 0), 3, 0.2, 0.1, 0.2, 0.02);
                } else if (!onSolidGround) {
                    verticalDelta = -0.18;
                }
            }
            case BOAT, HOVERCRAFT -> {
                boatWaterSurfaceY = findWaterSurfaceY(loc);
                if (boatWaterSurfaceY != null) {
                    double targetY = computeBoatTargetY(loc.getY(), boatWaterSurfaceY, tick);
                    verticalDelta = targetY - loc.getY();
                    float targetPlanePitch = -(float) Math.min(5.0, Math.max(0.0, speed) * 0.06);
                    vehicle.setBodyPitchDeg(vehicle.getBodyPitchDeg() + (targetPlanePitch - vehicle.getBodyPitchDeg()) * 0.2f);
                    if (Math.abs(speed) > 10.0 && tick % 2 == 0) {
                        Location wake = VehicleRenderer.computeWorldOffset(loc, 0, 0.1, -stats.hitboxLength() * 0.48);
                        world.spawnParticle(Particle.SPLASH, wake, 3, 0.35, 0.05, 0.2, 0.02);
                    }
                } else if (!onSolidGround) {
                    verticalDelta = -0.20;
                    vehicle.setBodyPitchDeg(vehicle.getBodyPitchDeg() * 0.85f);
                } else {
                    vehicle.setBodyPitchDeg(vehicle.getBodyPitchDeg() * 0.8f);
                }
            }
            case TANK -> {
                tickTurretGunner(vehicle, world, loc, tick);
                verticalDelta = computeGroundGravity(loc, belowBlock);
            }
            case DRILL -> {
                if (!immobilized && Math.abs(speed) > 1.0) {
                    vehicle.setDrillSpinDeg(vehicle.getDrillSpinDeg() + 28f);
                    if (cfgBlockBreakDrills) {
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
            default -> {
                // Also support turret parts on non-TANK vehicles (e.g. armored cars)
                if (hasTurretPart(template)) {
                    tickTurretGunner(vehicle, world, loc, tick);
                }
                verticalDelta = computeGroundGravity(loc, belowBlock);
            }
        }

        // 5. Advance Forward Vector & Bounding-Box Ground Snapping / Step-Up / Slope Pitching
        double beforeX = loc.getX();
        double beforeZ = loc.getZ();
        double blocksPerTick = speed * KMH_TO_BLOCKS_PER_TICK;
        vehicle.setWheelSpinAngleDeg(vehicle.getWheelSpinAngleDeg() + (float) (blocksPerTick * 48.0));

        double yawRad = Math.toRadians(-loc.getYaw());
        double dx = Math.sin(yawRad) * blocksPerTick;
        double dz = Math.cos(yawRad) * blocksPerTick;

        boolean free3dCategory = category == VehicleCategory.PLANE
                || category == VehicleCategory.HELICOPTER
                || category == VehicleCategory.SUBMARINE
                || ((category == VehicleCategory.BOAT || category == VehicleCategory.HOVERCRAFT) && boatWaterSurfaceY != null);

        if (free3dCategory) {
            Location nextLoc = loc.clone().add(dx, verticalDelta, dz);
            // Prevent flying/sailing into unloaded chunks where tickAll would freeze the vehicle mid-air
            if (!world.isChunkLoaded(Location.locToBlock(nextLoc.getX()) >> 4, Location.locToBlock(nextLoc.getZ()) >> 4)) {
                vehicle.setCurrentSpeedKmh(0.0);
                vehicle.setVerticalVelocity(0.0);
                if (driver != null && tick % 40L == 0L) {
                    driver.sendActionBar(MM.deserialize("<yellow>⚠ Waiting for chunk to load..."));
                }
                return;
            }
            if (category == VehicleCategory.PLANE || category == VehicleCategory.HELICOPTER) {
                double halfW = Math.max(0.4, stats.hitboxWidth() * 0.45);
                double halfL = Math.max(0.6, stats.hitboxLength() * 0.45);
                double bodyH = Math.max(1.4, stats.hitboxHeight());
                boolean movingFwd = speed >= 0.0;
                boolean climbing = verticalDelta > 0.0;

                // Multi-point wall & roof probe matching hitbox width/length/height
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
                            handleCollision(vehicle, Math.abs(speed), probe, null);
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
                // True ground / roof / helipad touchdown clamping (fixes endless descent clipping!)
                Block groundUnder = nextLoc.clone().subtract(0, 0.05, 0).getBlock();
                if (groundUnder.getType().isSolid() && verticalDelta <= 0.0) {
                    double groundTopY = groundUnder.getY() + 1.0;
                    if (nextLoc.getY() < groundTopY) {
                        nextLoc.setY(groundTopY);
                    }
                    vehicle.setBodyPitchDeg(0f);
                    vehicle.setBodyRollDeg(0f);
                }
                // Prevent flying below world minHeight
                if (nextLoc.getY() < world.getMinHeight() + 1.0) {
                    nextLoc.setY(world.getMinHeight() + 1.0);
                }
                vehicle.setLocation(nextLoc);
            } else if (category == VehicleCategory.BOAT || category == VehicleCategory.HOVERCRAFT) {
                // Shore/dock solid-block collision stops boats cleanly without launching onto land
                Location bowProbe = VehicleRenderer.computeWorldOffset(nextLoc, 0, 0.35, stats.hitboxLength() * 0.42);
                Block shoreBlock = bowProbe.getBlock();
                if (!shoreBlock.isPassable() && shoreBlock.getType().isSolid()) {
                    handleCollision(vehicle, Math.abs(speed), bowProbe, null);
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
                    handleCollision(vehicle, Math.abs(speed), nextLoc, null);
                    vehicle.setLocation(loc);
                } else {
                    vehicle.setLocation(nextLoc);
                }
            }
        } else {
            moveLandVehicle(vehicle, loc, world, dx, dz, speed, stats);
        }

        // Accumulate odometer mileage for real player-owned vehicles
        if (!vehicle.isShowroomDisplay() && !vehicle.isAutonomousTransit()
                && !vehicle.isAmbientTraffic() && !vehicle.isTestDrive()) {
            Location afterMove = vehicle.getLocation();
            double movedBlocks = Math.hypot(afterMove.getX() - beforeX, afterMove.getZ() - beforeZ);
            if (movedBlocks > 0.0001) {
                owned.addOdometerKm(computeOdometerDeltaKm(movedBlocks));
            }
        }

        // Keep persistent parking coordinates synced
        if (owned.isPersistentSpawn()) {
            Location cur = vehicle.getLocation();
            if (cur.getWorld() != null) {
                owned.setPersistentWorld(cur.getWorld().getName());
                owned.setPersistentX(cur.getX());
                owned.setPersistentY(cur.getY());
                owned.setPersistentZ(cur.getZ());
                owned.setPersistentYaw(cur.getYaw());
            }
        }

        // 6. Entity collisions (zero entity-tree scans when trample/knockback are disabled; staggered every 4 ticks when enabled)
        boolean checkEntities = cfgTrampleDamage || cfgPedestrianKnockback;
        if (checkEntities && Math.abs(speed) > 18.0 && tick % 4 == 0) {
            for (Entity nearby : world.getNearbyEntities(vehicle.getLocation(), stats.hitboxWidth() * 0.6, stats.hitboxHeight() * 0.6, stats.hitboxLength() * 0.6)) {
                if (nearby instanceof LivingEntity living
                        && !vehicle.getSeatedPlayers().containsValue(living.getUniqueId())
                        && !vehicle.getAllSpawnedEntityUuids().contains(living.getUniqueId())) {
                    handleCollision(vehicle, Math.abs(speed), living.getLocation(), living);
                    break;
                }
            }
        }

        // 6b. Car-vs-Car bounding-circle collisions (every 2 ticks when moving > 12 km/h)
        if (cfgCarVsCarEnabled && byUuid != null && Math.abs(speed) > 12.0 && tick % 2L == 0L) {
            long nowMs = System.currentTimeMillis();
            if (nowMs - vehicle.getLastVehicleCollisionMs() >= 1000L) {
                Location myLoc = vehicle.getLocation();
                double myRadius = Math.max(0.9, (stats.hitboxWidth() + stats.hitboxLength()) * 0.25);
                for (ActiveVehicle other : byUuid.values()) {
                    if (other.getVehicleUuid().equals(vehicle.getVehicleUuid()) || other.isShowroomDisplay()) continue;
                    if (other.getVehicleUuid().equals(vehicle.getTowedVehicleUuid()) || other.getVehicleUuid().equals(vehicle.getTowingVehicleUuid())) continue;
                    Location oLoc = other.getLocation();
                    if (oLoc.getWorld() != world) continue;
                    if (Math.abs(oLoc.getY() - myLoc.getY()) > Math.max(stats.hitboxHeight(), other.getTemplate().stats().hitboxHeight())) continue;
                    double oRadius = Math.max(0.9, (other.getTemplate().stats().hitboxWidth() + other.getTemplate().stats().hitboxLength()) * 0.25);
                    if (checkBoundingCircleCollision(myLoc.getX(), myLoc.getZ(), myRadius, oLoc.getX(), oLoc.getZ(), oRadius)) {
                        double relSpeed = Math.abs(speed - other.getCurrentSpeedKmh());
                        double impact = Math.max(Math.abs(speed) * 0.65, relSpeed);
                        vehicle.setLastVehicleCollisionMs(nowMs);
                        other.setLastVehicleCollisionMs(nowMs);
                        handleCollision(vehicle, impact, myLoc, null);
                        handleCollision(other, impact * 0.75, oLoc, null);
                        break;
                    }
                }
            }
        }

        // 7. Police Sirens audio & flash cadence (6-tick alternating lightbar phase)
        if (owned.isSirensEnabled()) {
            int st = vehicle.incrementAndGetSirenTick();
            if (tick % 10 == 0) {
                float sirenPitch = ((st / 10) % 2 == 0) ? 1.55f : 1.15f;
                world.playSound(vehicle.getLocation(), Sound.BLOCK_NOTE_BLOCK_FLUTE, SoundCategory.MASTER, 0.9f, sirenPitch);
            }
        }

        // 7b. Articulated dump truck bed hydraulic tilt
        vehicle.stepDumpBed();

        // 7c. Brake lights & turn signals (zero extra entities — subtle dust pixels at rear corners)
        if (vehicle.isBraking() && tick % 2 == 0) {
            Particle.DustOptions red = new Particle.DustOptions(org.bukkit.Color.fromRGB(255, 32, 32), 0.7f);
            double bw = stats.hitboxWidth() * 0.36;
            double bz = -stats.hitboxLength() * 0.48;
            world.spawnParticle(Particle.DUST, VehicleRenderer.computeWorldOffset(loc, bw, 0.58, bz, vehicle.getBodyPitchDeg(), vehicle.getBodyRollDeg()), 1, 0, 0, 0, 0, red);
            world.spawnParticle(Particle.DUST, VehicleRenderer.computeWorldOffset(loc, -bw, 0.58, bz, vehicle.getBodyPitchDeg(), vehicle.getBodyRollDeg()), 1, 0, 0, 0, 0, red);
        }
        int sig = vehicle.getTurnSignal();
        if (sig != 0) {
            boolean blinkOn = ((tick / 10L) % 2L) == 0L;
            if (blinkOn && tick % 2 == 0) {
                Particle.DustOptions amber = new Particle.DustOptions(org.bukkit.Color.fromRGB(255, 180, 20), 0.75f);
                double sw = stats.hitboxWidth() * 0.42;
                double sz = -stats.hitboxLength() * 0.48;
                if (sig == -1 || sig == 2) {
                    world.spawnParticle(Particle.DUST, VehicleRenderer.computeWorldOffset(loc, sw, 0.62, sz, vehicle.getBodyPitchDeg(), vehicle.getBodyRollDeg()), 1, 0, 0, 0, 0, amber);
                }
                if (sig == 1 || sig == 2) {
                    world.spawnParticle(Particle.DUST, VehicleRenderer.computeWorldOffset(loc, -sw, 0.62, sz, vehicle.getBodyPitchDeg(), vehicle.getBodyRollDeg()), 1, 0, 0, 0, 0, amber);
                }
            }
            if (driver != null && (tick % 10L) == 0L) {
                driver.playSound(driver.getLocation(), Sound.BLOCK_LEVER_CLICK, SoundCategory.MASTER, 0.25f, blinkOn ? 1.5f : 1.15f);
            }
        }

        // 8. Tow Hitch & On-Deck Flatbed Winch Articulation
        if (vehicle.getTowedVehicleUuid() != null && byUuid != null) {
            ActiveVehicle towed = byUuid.get(vehicle.getTowedVehicleUuid());
            if (towed != null && towed.getLocation().getWorld() == world) {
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
                            driver.sendMessage(MM.deserialize("<green>✔ Vehicle unloaded off the flatbed ramp."));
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
                    double towedY = findSupportTopY(world, nextX, nextZ, vehicle.getLocation().getY(), cfgStepHeight);
                    if (Double.isNaN(towedY)) towedY = vehicle.getLocation().getY();
                    Location hitchLoc = new Location(world, nextX, towedY, nextZ, trailYaw, 0f);
                    towed.setTowedYaw(trailYaw);
                    towed.setWheelSpinAngleDeg(towed.getWheelSpinAngleDeg() + (float) (blocksPerTick * 48.0));
                    towed.setLocation(hitchLoc);
                    towed.markRenderDirty();
                    renderer.updateTransforms(towed, 0.05);
                }
            }
        }

        // 8b. Speed cameras (every 2 ticks so fast cars at 200+ km/h cannot skip camera zones — fixes B9)
        if (enforcementManager != null && tick % 2L == 0L && Math.abs(speed) > 25.0) {
            enforcementManager.checkSpeedCameras(vehicle, economyBridge, taxesBridge, policeBridge);
        }

        // 8c. CityHealth EMS Ambulance passenger stabilization
        if (healthBridge != null && tick % 40L == 0L && !vehicle.getSeatedPlayers().isEmpty()) {
            for (var entry : vehicle.getSeatedPlayers().entrySet()) {
                Player p = Bukkit.getPlayer(entry.getValue());
                if (p != null) {
                    healthBridge.tickAmbulanceStabilization(vehicle, p, cfgAmbStabilize);
                }
            }
        }

        // 9. Exhaust particles & Actionbar HUD
        VehicleSoundSpec soundSpec = template.sounds();
        if (cfgExhaustParticles
                && soundSpec.exhaustEnabled()
                && driver != null
                && !immobilized) {
            Location exhaustLoc = VehicleRenderer.computeWorldOffset(
                    vehicle.getLocation(),
                    soundSpec.exhaustLocalX(),
                    soundSpec.exhaustLocalY(),
                    soundSpec.exhaustLocalZ(),
                    vehicle.getBodyPitchDeg(),
                    vehicle.getBodyRollDeg()
            );
            Particle p = resolveParticle(soundSpec.exhaustParticle());
            world.spawnParticle(p, exhaustLoc, 1, 0.04, 0.04, 0.04, 0.01);
        }

        if (driver != null) {
            sendDriverHud(driver, vehicle);
        }
    }

    /**
     * Triggers the vehicle's horn sound if enabled and off cooldown.
     */
    public boolean triggerHorn(ActiveVehicle vehicle) {
        VehicleSoundSpec sounds = vehicle.getTemplate().sounds();
        if (!sounds.hornEnabled() || sounds.horn() == null) {
            return false;
        }
        long now = vehicle.getTickCounter();
        if (now < vehicle.getHornReadyTick()) {
            return false;
        }
        Location loc = vehicle.getLocation();
        World world = loc.getWorld();
        if (world == null) return false;

        VehicleSoundSpec.SoundClip horn = sounds.horn();
        int cooldownTicks = Math.max(12, (int) Math.round(horn.durationSeconds() * 20.0));
        vehicle.setHornReadyTick(now + cooldownTicks);
        world.playSound(loc, horn.soundKey(), SoundCategory.MASTER, horn.volume(), horn.pitch());
        return true;
    }

    private static boolean usesSprintForHorn(VehicleCategory category) {
        return category == VehicleCategory.CAR
                || category == VehicleCategory.BIKE
                || category == VehicleCategory.TANK
                || category == VehicleCategory.DRILL
                || category == VehicleCategory.HOVERCRAFT;
    }

    private static void tickEngineAudio(
            ActiveVehicle vehicle,
            World world,
            Location loc,
            VehicleSoundSpec sounds,
            boolean engineRunning,
            boolean throttleHeld,
            double speed,
            double prevSpeed,
            double maxSpeed,
            long tick
    ) {
        if (!engineRunning) {
            vehicle.setActiveSoundPhase(null, 0L);
            return;
        }
        if (vehicle.getActiveSoundPhase() == null) {
            if (sounds.start() != null) {
                playClip(world, loc, sounds.start(), 1.0f);
                vehicle.setActiveSoundPhase("start", tick + toTicks(sounds.start().durationSeconds()));
                return;
            }
            vehicle.setActiveSoundPhase("idle", 0L);
        }

        String desiredPhase;
        VehicleSoundSpec.SoundClip clip;
        if (Math.abs(speed) < 1.0 && !throttleHeld) {
            desiredPhase = "idle";
            clip = sounds.idle();
        } else if (throttleHeld && Math.abs(speed) > Math.abs(prevSpeed) + 0.15) {
            desiredPhase = "accelerate";
            clip = sounds.accelerate() != null ? sounds.accelerate() : sounds.driving();
        } else if (!throttleHeld && Math.abs(speed) < Math.abs(prevSpeed) - 0.20) {
            desiredPhase = "slowingDown";
            clip = sounds.slowingDown() != null ? sounds.slowingDown() : sounds.driving();
        } else {
            desiredPhase = "driving";
            clip = sounds.driving() != null ? sounds.driving() : sounds.idle();
        }

        if (clip == null) return;

        boolean phaseUrgentChange = "idle".equals(vehicle.getActiveSoundPhase()) && "accelerate".equals(desiredPhase);
        if (tick >= vehicle.getSoundPhaseUntilTick() || phaseUrgentChange) {
            float speedRatio = (float) Math.min(1.25, Math.abs(speed) / Math.max(30.0, maxSpeed));
            float pitchMod = "driving".equals(desiredPhase) ? (0.85f + 0.35f * speedRatio) : 1.0f;
            playClip(world, loc, clip, pitchMod);
            vehicle.setActiveSoundPhase(desiredPhase, tick + toTicks(clip.durationSeconds()));
        }
    }

    private static void playClip(World world, Location loc, VehicleSoundSpec.SoundClip clip, float pitchMultiplier) {
        float finalPitch = Math.max(0.5f, Math.min(2.0f, clip.pitch() * pitchMultiplier));
        world.playSound(loc, clip.soundKey(), SoundCategory.MASTER, clip.volume(), finalPitch);
    }

    private static long toTicks(double seconds) {
        return Math.max(6L, Math.round(seconds * 20.0));
    }

    private static boolean hasTurretPart(VehicleTemplate template) {
        if (template.visual() instanceof VisualSpec.ItemParts parts) {
            for (VisualSpec.ItemPart p : parts.parts()) {
                if (p.role() == BoneRole.TURRET_YAW) return true;
            }
        }
        return false;
    }

    private void tickTurretGunner(ActiveVehicle vehicle, World world, Location loc, long tick) {
        Player gunner = vehicle.getTurretGunner();
        if (gunner == null) return;

        float relYaw = gunner.getLocation().getYaw() - loc.getYaw();
        vehicle.setTurretYawDeg(relYaw);
        vehicle.setTurretPitchDeg(gunner.getLocation().getPitch());

        Input gInput = gunner.getCurrentInput();
        if (gInput != null && gInput.isJump() && tick >= vehicle.getTurretReadyTick()) {
            Material requiredAmmo = null;
            if (vehicle.getTemplate().visual() instanceof VisualSpec.ItemParts parts) {
                for (VisualSpec.ItemPart p : parts.parts()) {
                    if (p.role() == BoneRole.TURRET_YAW && p.ammoMaterial() != null) {
                        requiredAmmo = p.ammoMaterial();
                        break;
                    }
                }
            }
            if (requiredAmmo != null && gunner.getGameMode() != GameMode.CREATIVE) {
                if (!gunner.getInventory().contains(requiredAmmo, 1)) {
                    vehicle.setTurretReadyTick(tick + 20L);
                    gunner.sendActionBar(MM.deserialize("<red>⚠ Out of turret ammo (<yellow>" + requiredAmmo.name() + "</yellow>)!"));
                    return;
                }
                gunner.getInventory().removeItem(new ItemStack(requiredAmmo, 1));
            }
            vehicle.setTurretReadyTick(tick + 25L);
            Location muzzle = VehicleRenderer.computeWorldOffset(loc, 0, 1.55, vehicle.getTemplate().stats().hitboxLength() * 0.55);
            SmallFireball shell = world.spawn(muzzle, SmallFireball.class);
            shell.setShooter(gunner);
            shell.setDirection(gunner.getLocation().getDirection().multiply(1.8));
            world.playSound(muzzle, Sound.ENTITY_GENERIC_EXPLODE, SoundCategory.MASTER, 1.2f, 1.1f);
        }
    }

    /**
     * VehiclesPlus-style land movement with multi-axle ground sampling, natural slope pitching,
     * and {@code 0.6} default step-height (climbs slabs and stairs smoothly, stops at full walls).
     */
    private void moveLandVehicle(ActiveVehicle vehicle, Location loc, World world, double dx, double dz,
                                 double speed, VehicleStatSpec stats) {
        double stepHeight = cfgStepHeight;
        double currentY = loc.getY();
        double halfLength = Math.max(0.5, stats.hitboxLength() * 0.5);
        double halfWidth = Math.max(0.3, stats.hitboxWidth() * 0.5 * 0.8);
        double bodyHeight = Math.max(1.0, stats.hitboxHeight());

        double nextX = loc.getX() + dx;
        double nextZ = loc.getZ() + dz;
        if (!world.isChunkLoaded(Location.locToBlock(nextX) >> 4, Location.locToBlock(nextZ) >> 4)) {
            vehicle.setCurrentSpeedKmh(0.0);
            vehicle.setVerticalVelocity(0.0);
            return;
        }

        // Hybrid vanilla rail / guideway snapping for trams, metros, streetcars, and monorails
        if (isRailOrTransitVehicle(vehicle.getTemplate())) {
            Block railBlock = findGuideRail(world, loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
            if (railBlock != null) {
                float snappedYaw = snapYawToRail(railBlock, loc.getYaw());
                double railYawRad = Math.toRadians(-snappedYaw);
                double railSpeed = speed * KMH_TO_BLOCKS_PER_TICK;
                nextX = loc.getX() + Math.sin(railYawRad) * railSpeed;
                nextZ = loc.getZ() + Math.cos(railYawRad) * railSpeed;
                // Center gently onto rail centerline
                if (Math.abs(Math.sin(railYawRad)) < 0.5) {
                    nextX += (railBlock.getX() + 0.5 - nextX) * 0.25;
                } else {
                    nextZ += (railBlock.getZ() + 0.5 - nextZ) * 0.25;
                }
                loc.setYaw(snappedYaw);
            }
        }

        if (Math.abs(speed) > 0.01) {
            double bumper = speed >= 0 ? halfLength : -halfLength;
            Location probeCenter = new Location(world, nextX, currentY, nextZ, loc.getYaw(), 0f);
            for (double side : new double[]{-halfWidth, 0.0, halfWidth}) {
                Location probe = VehicleRenderer.computeWorldOffset(probeCenter, side, 0, bumper);
                if (isWallAt(world, probe.getX(), probe.getZ(), currentY, stepHeight, bodyHeight)) {
                    vehicle.setCurrentSpeedKmh(0.0);
                    vehicle.setVerticalVelocity(0.0);
                    handleCollision(vehicle, Math.abs(speed), probe, null);
                    vehicle.setCurrentSpeedKmh(0.0);
                    nextX = loc.getX();
                    nextZ = loc.getZ();
                    break;
                }
            }
        }

        Location nextCenter = new Location(world, nextX, currentY, nextZ, loc.getYaw(), 0f);
        double axleOffset = halfLength * 0.68;
        Location frontAxle = VehicleRenderer.computeWorldOffset(nextCenter, 0, 0, axleOffset);
        Location rearAxle = VehicleRenderer.computeWorldOffset(nextCenter, 0, 0, -axleOffset);

        double centerSupport = findSupportTopY(world, nextX, nextZ, currentY, stepHeight);
        double frontSupport = findSupportTopY(world, frontAxle.getX(), frontAxle.getZ(), currentY, stepHeight);
        double rearSupport = findSupportTopY(world, rearAxle.getX(), rearAxle.getZ(), currentY, stepHeight);

        double supportTopY = maxValid(centerSupport, maxValid(frontSupport, rearSupport));

        double gravity = cfgGravity;
        double vy = vehicle.getVerticalVelocity();
        double prevVy = vy;
        double nextY;
        if (!Double.isNaN(supportTopY) && supportTopY >= currentY - 0.06) {
            nextY = supportTopY;
            vy = 0.0;
        } else {
            vy = Math.max(-2.0, (vy - gravity) * 0.98);
            nextY = currentY + vy;
            if (!Double.isNaN(supportTopY) && nextY <= supportTopY) {
                nextY = supportTopY;
                vy = 0.0;
                if (prevVy <= -0.65) {
                    handleCollision(vehicle, Math.abs(prevVy) * 72.0, nextCenter, null);
                }
            }
        }
        vehicle.setVerticalVelocity(vy);

        // Compute natural hill/stair pitch from front & rear axle heights
        float targetPitch = 0f;
        if (!Double.isNaN(frontSupport) && !Double.isNaN(rearSupport) && Math.abs(frontSupport - rearSupport) <= 1.6) {
            double axleSpan = Math.max(1.0, axleOffset * 2.0);
            targetPitch = (float) -Math.toDegrees(Math.atan2(frontSupport - rearSupport, axleSpan));
            targetPitch = Math.max(-26f, Math.min(26f, targetPitch));
        }
        vehicle.setBodyPitchDeg(vehicle.getBodyPitchDeg() + (targetPitch - vehicle.getBodyPitchDeg()) * 0.35f);

        vehicle.setLocation(new Location(world, nextX, nextY, nextZ, loc.getYaw(), loc.getPitch()));
    }

    /** Caps cruise-control target speed at the active WorldGuard speed-zone limit when present. */
    public static double resolveEffectiveCruiseTarget(double requestedCruiseKmh, double speedZoneLimitKmh) {
        if (speedZoneLimitKmh > 0.0) {
            return Math.min(requestedCruiseKmh, speedZoneLimitKmh);
        }
        return requestedCruiseKmh;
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
        // Check wingtips along mid-fuselage for lateral wall clipping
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

    /** Effective surface speed multiplier (boats run at full speed on water and crawl on dry land). */
    public static double computeEffectiveSurfaceMultiplier(VehicleCategory category, SurfaceType surface) {
        if (category == VehicleCategory.BOAT || category == VehicleCategory.SUBMARINE) {
            return surface == SurfaceType.WATER ? 1.0 : 0.28;
        }
        if (category == VehicleCategory.HOVERCRAFT && surface == SurfaceType.WATER) {
            return 1.0;
        }
        return surface.getDefaultSpeedMultiplier();
    }

    /** Smoothly accelerates toward maxSpeedKmh, or gently bleeds down when transitioning onto a slower surface. */
    public static double stepForwardSpeed(double prevSpeed, double maxSpeedKmh, double accelRate, double brakeRate) {
        if (prevSpeed > maxSpeedKmh) {
            return Math.max(maxSpeedKmh, prevSpeed - Math.max(0.8, brakeRate * 0.45));
        }
        return Math.min(maxSpeedKmh, prevSpeed + accelRate);
    }

    /** Applies light cornering drag so steering never adds speed. */
    public static double applyCorneringDrag(double speed, float steerInput) {
        if (Math.abs(speed) <= 15.0 || steerInput == 0f) {
            return speed;
        }
        return speed * (1.0 - 0.004 * Math.min(1.0, Math.abs(steerInput)));
    }

    public static boolean isRailOrTransitVehicle(VehicleTemplate template) {
        if (template == null) return false;
        String id = template.id().toLowerCase(Locale.ROOT);
        return id.equals("cv_tram") || id.equals("cv_metro") || id.equals("cv_express")
                || id.equals("cv_streetcar") || id.equals("cv_monorail") || id.equals("cv_gondola")
                || id.equals("ar_city_express") || id.equals("ar_harbor_tram") || id.equals("ar_passenger_coach");
    }

    private Block findGuideRail(World world, int bx, int by, int bz) {
        for (int dy = 0; dy >= -1; dy--) {
            Block b = world.getBlockAt(bx, by + dy, bz);
            if (isRailMaterial(b.getType())) {
                return b;
            }
        }
        return null;
    }

    private boolean isRailMaterial(Material mat) {
        if (mat == Material.RAIL || mat == Material.POWERED_RAIL
                || mat == Material.DETECTOR_RAIL || mat == Material.ACTIVATOR_RAIL) {
            return true;
        }
        String extra = config.getString("transit.monorail-guideway-block", "IRON_BLOCK");
        return extra != null && !extra.isBlank() && mat.name().equalsIgnoreCase(extra.trim());
    }

    private static float snapYawToRail(Block railBlock, float currentYaw) {
        if (railBlock.getBlockData() instanceof org.bukkit.block.data.Rail rail) {
            return switch (rail.getShape()) {
                case EAST_WEST, ASCENDING_EAST, ASCENDING_WEST -> normalizeYaw(Math.abs(normalizeYaw(currentYaw - 90f)) <= 90f ? 90f : -90f);
                case NORTH_SOUTH, ASCENDING_NORTH, ASCENDING_SOUTH -> normalizeYaw(Math.abs(normalizeYaw(currentYaw)) <= 90f ? 0f : 180f);
                default -> currentYaw;
            };
        }
        return currentYaw;
    }

    private static double findSupportTopY(World world, double x, double z, double currentY, double stepHeight) {
        int bx = Location.locToBlock(x);
        int bz = Location.locToBlock(z);
        for (int by = Location.locToBlock(currentY + stepHeight); by >= Location.locToBlock(currentY - 3.0); by--) {
            Block candidate = world.getBlockAt(bx, by, bz);
            if (candidate.isPassable() || !candidate.getType().isSolid()) continue;
            double topY = getBlockTopY(candidate);
            if (topY <= currentY + stepHeight + 0.02) {
                return topY;
            }
        }
        return Double.NaN;
    }

    private static double maxValid(double a, double b) {
        if (Double.isNaN(a)) return b;
        if (Double.isNaN(b)) return a;
        return Math.max(a, b);
    }

    private static boolean isWallAt(World world, double x, double z, double baseY, double stepHeight, double bodyHeight) {
        int bx = Location.locToBlock(x);
        int bz = Location.locToBlock(z);
        int fromBy = Location.locToBlock(baseY + 0.05);
        int toBy = Location.locToBlock(baseY + bodyHeight);
        for (int by = fromBy; by <= toBy; by++) {
            Block block = world.getBlockAt(bx, by, bz);
            if (block.isPassable() || !block.getType().isSolid()) continue;
            if (getBlockTopY(block) > baseY + stepHeight + 0.02) {
                return true;
            }
        }
        return false;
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

    private static double applyRollingResistance(double speed) {
        double drag = 0.35 + Math.abs(speed) * 0.012;
        if (Math.abs(speed) <= drag) return 0.0;
        return speed - Math.signum(speed) * drag;
    }

    private static float normalizeYaw(float yaw) {
        yaw %= 360f;
        if (yaw >= 180f) yaw -= 360f;
        if (yaw < -180f) yaw += 360f;
        return yaw;
    }

    private static double getBlockTopY(Block block) {
        var box = block.getBoundingBox();
        if (box.getHeight() > 0.001) {
            return box.getMaxY();
        }
        return block.getY() + 1.0;
    }

    private static Particle resolveParticle(String name) {
        if (name == null || name.isBlank()) return Particle.SMOKE;
        try {
            return Particle.valueOf(name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            if ("SMOKE_NORMAL".equalsIgnoreCase(name)) return Particle.SMOKE;
            if ("SMOKE_LARGE".equalsIgnoreCase(name)) return Particle.LARGE_SMOKE;
            return Particle.SMOKE;
        }
    }

    public static double computeCrashDamage(double impactSpeedKmh, boolean damageEnabled, double minSpeedKmh) {
        if (!damageEnabled || impactSpeedKmh < minSpeedKmh) {
            return 0.0;
        }
        return Math.max(0.0, (impactSpeedKmh - minSpeedKmh) * 0.55);
    }

    private void handleCollision(ActiveVehicle vehicle, double impactSpeedKmh, Location impactLoc, Entity hitEntity) {
        double calcVehicleDmg = computeCrashDamage(impactSpeedKmh, cfgDamageVehicleHealth, cfgDamageMinSpeed);
        double calcEntityDmg = (cfgTrampleDamage && hitEntity != null) ? Math.max(0.0, impactSpeedKmh * 0.18) : 0.0;

        VehicleCollisionEvent event = new VehicleCollisionEvent(vehicle, impactSpeedKmh, impactLoc, hitEntity, calcVehicleDmg, calcEntityDmg);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) return;

        if (cfgKnockbackDecel) {
            vehicle.setCurrentSpeedKmh(vehicle.getCurrentSpeedKmh() * -0.25);
        }

        World world = impactLoc.getWorld();
        if (world != null && cfgVisualSparks && impactSpeedKmh >= 18.0) {
            world.spawnParticle(Particle.ELECTRIC_SPARK, impactLoc.clone().add(0, 0.6, 0), 18, 0.4, 0.3, 0.4, 0.15);
            world.spawnParticle(Particle.CRIT, impactLoc.clone().add(0, 0.6, 0), 12, 0.4, 0.3, 0.4, 0.1);
            world.playSound(impactLoc, Sound.BLOCK_ANVIL_LAND, 0.65f, 1.35f);
        }

        if (event.getVehicleDamage() > 0.0) {
            OwnedVehicle owned = vehicle.getOwnedVehicle();
            owned.applyComponentCrashDamage(event.getVehicleDamage(), vehicle.getTemplate().stats().maxHealth());
            if (owned.isBroken() && cfgEngineFireOnCritical) {
                vehicle.setEngineOnFire(true);
            }
        }

        // Occupant crash damage + CityHealth registered injury trauma
        if (impactSpeedKmh >= cfgOccupantDamageMinSpeed || (cfgTraumaEnabled && impactSpeedKmh >= cfgTraumaThreshold)) {
            double occDmg = cfgOccupantDamage && impactSpeedKmh >= cfgOccupantDamageMinSpeed
                    ? Math.min(8.0, (impactSpeedKmh - cfgOccupantDamageMinSpeed) * 0.08)
                    : 0.0;
            for (UUID occupantId : vehicle.getSeatedPlayers().values()) {
                Player occupant = Bukkit.getPlayer(occupantId);
                if (occupant == null) continue;
                if (occDmg > 0.0 && occupant.getGameMode() != GameMode.CREATIVE) {
                    occupant.damage(occDmg);
                }
                if (healthBridge != null && cfgTraumaEnabled && impactSpeedKmh >= cfgTraumaThreshold) {
                    healthBridge.triggerCrashTrauma(occupant, impactSpeedKmh, true, cfgTraumaThreshold, cfgTraumaChance);
                }
            }
        }

        if (hitEntity instanceof LivingEntity living) {
            if (event.getEntityDamage() > 0.0) {
                living.damage(event.getEntityDamage());
            }
            if (cfgPedestrianKnockback) {
                Vector dir = living.getLocation().toVector().subtract(vehicle.getLocation().toVector()).normalize().multiply(0.6).setY(0.35);
                living.setVelocity(dir);
            }
        }
    }

    /** Converts horizontal distance in blocks (1 block = 1 m) to kilometers for vehicle odometer tracking. */
    public static double computeOdometerDeltaKm(double horizontalBlocksMoved) {
        if (Double.isNaN(horizontalBlocksMoved) || Double.isInfinite(horizontalBlocksMoved) || horizontalBlocksMoved <= 0.0) {
            return 0.0;
        }
        return horizontalBlocksMoved / 1000.0;
    }

    /**
     * Pure testable ActionBar HUD formatter respecting per-player speed units ({@code km/h} / {@code mph})
     * and verbosity ({@code FULL} / {@code COMPACT} / {@code MINIMAL}).
     */
    public static String formatDriverHud(
            double speedKmh,
            String gear,
            int fuelPct,
            int hpInt,
            String statusBadge,
            boolean cruiseActive,
            double cruiseSpeedKmh,
            Double speedZoneLimitKmh,
            com.cityvehicles.prefs.PlayerPrefsManager.PlayerPrefs prefs
    ) {
        var safePrefs = prefs != null ? prefs : com.cityvehicles.prefs.PlayerPrefsManager.PlayerPrefs.DEFAULT;
        var unit = safePrefs.speedUnit();
        var mode = safePrefs.hudMode();
        double absSpeedKmh = Math.abs(speedKmh);
        int displaySpeed = (int) Math.round(com.cityvehicles.prefs.PlayerPrefsManager.convertToDisplaySpeed(absSpeedKmh, unit));
        String unitLbl = com.cityvehicles.prefs.PlayerPrefsManager.unitLabel(unit);
        String fuelColor = fuelPct > 35 ? "<green>" : (fuelPct > 15 ? "<yellow>" : "<red>");
        String fuelClose = "</" + fuelColor.substring(1);

        String extra = statusBadge != null ? statusBadge : "";
        if (cruiseActive) {
            long displayCruise = Math.round(com.cityvehicles.prefs.PlayerPrefsManager.convertToDisplaySpeed(cruiseSpeedKmh, unit));
            extra += " <aqua>[CRUISE " + displayCruise + "]</aqua>";
        }
        if (speedZoneLimitKmh != null && absSpeedKmh > speedZoneLimitKmh) {
            long displayLimit = Math.round(com.cityvehicles.prefs.PlayerPrefsManager.convertToDisplaySpeed(speedZoneLimitKmh, unit));
            extra += " <red>[CAMERA " + displayLimit + "]</red>";
        }

        return switch (mode) {
            case MINIMAL -> String.format(
                    "<aqua>⚡ %d %s</aqua> <dark_gray>|</dark_gray> %s⛽ %d%%%s%s",
                    displaySpeed, unitLbl, fuelColor, fuelPct, fuelClose, extra
            );
            case COMPACT -> String.format(
                    "<aqua>⚡ %d %s</aqua> <dark_gray>|</dark_gray> <gold>[%s]</gold> <dark_gray>|</dark_gray> %s⛽ %d%%%s%s",
                    displaySpeed, unitLbl, gear, fuelColor, fuelPct, fuelClose, extra
            );
            case FULL -> String.format(
                    "<aqua>⚡ %d %s</aqua> <dark_gray>|</dark_gray> <gold>⚙ [%s]</gold> <dark_gray>|</dark_gray> %s⛽ %d%%%s <dark_gray>|</dark_gray> <red>❤ %d</red>%s",
                    displaySpeed, unitLbl, gear, fuelColor, fuelPct, fuelClose, hpInt, extra
            );
        };
    }

    private void sendDriverHud(Player driver, ActiveVehicle vehicle) {
        OwnedVehicle owned = vehicle.getOwnedVehicle();
        VehicleTemplate template = vehicle.getTemplate();

        String gear = vehicle.getGearDisplay();
        double maxFuel = Math.max(1.0, owned.getEffectiveFuelTankLiters(template));
        int fuelPct = (int) Math.round((owned.getCurrentFuel() / maxFuel) * 100.0);
        int hpInt = (int) Math.round(owned.getCurrentHealth());

        String statusBadge = owned.isWheelClamped() ? " <red>[CLAMPED]"
                : (vehicle.isWaterStalled() ? " <red>[STALLED]"
                : (vehicle.isHandbrakeActive() ? " <gold>[DRIFT]"
                : (vehicle.isBraking() ? " <red>[BRAKE]"
                : (owned.isSirensEnabled() ? " <aqua>[SIREN]" : ""))));
        int sig = vehicle.getTurnSignal();
        if (sig == -1) statusBadge = " <yellow>◀</yellow>" + statusBadge;
        else if (sig == 1) statusBadge = statusBadge + " <yellow>▶</yellow>";
        else if (sig == 2) statusBadge = " <gold>⚠</gold>" + statusBadge;
        if (vehicle.getTowedVehicleUuid() != null) {
            statusBadge += template.isFlatbedCarrier()
                    ? (vehicle.getTowLoadProgress() < 0.99f ? " <gold>[WINCH]" : " <green>[LOADED]")
                    : " <green>[TOWING]";
        }
        if (vehicle.isTestDrive()) {
            long remSec = Math.max(0L, (vehicle.getTestDriveExpiresAtMs() - System.currentTimeMillis() + 999L) / 1000L);
            statusBadge += " <light_purple>[TEST " + remSec + "s]</light_purple>";
        }
        if (cfgIgnitionEnabled && !vehicle.isEngineOn()) {
            statusBadge += " <red>[ENGINE OFF]</red>";
        }
        if (agreementManager != null && agreementManager.getActiveForVehicle(vehicle.getVehicleUuid()).isPresent()) {
            statusBadge += " <aqua>[CONTRACT]</aqua>";
        }
        if (owned.getTireHealth() <= 0.1) {
            statusBadge += " <red>[FLAT TIRE]</red>";
        }
        if (owned.getEngineHealth() < 35.0) {
            statusBadge += " <gold>[CHECK ENGINE]</gold>";
        }
        if (owned.getBatteryHealth() < 20.0) {
            statusBadge += " <yellow>[LOW BATTERY]</yellow>";
        }

        Double speedLimit = null;
        if (worldGuardBridge != null && vehicle.getLocation().getWorld() != null) {
            var zoneOpt = worldGuardBridge.findSpeedZone(
                    vehicle.getLocation().getWorld().getName(),
                    vehicle.getLocation().getX(),
                    vehicle.getLocation().getZ()
            );
            if (zoneOpt.isPresent()) {
                speedLimit = zoneOpt.get().limitKmh();
            }
        }

        var prefs = prefsManager != null
                ? prefsManager.get(driver.getUniqueId())
                : com.cityvehicles.prefs.PlayerPrefsManager.PlayerPrefs.DEFAULT;
        String hud = formatDriverHud(
                vehicle.getCurrentSpeedKmh(), gear, fuelPct, hpInt, statusBadge,
                vehicle.isCruiseActive(), vehicle.getCruiseSpeedKmh(), speedLimit, prefs
        );
        driver.sendActionBar(MM.deserialize(hud));
    }

    /** Result of a single cruise-control / speed-limiter tick step. */
    public record CruiseStepResult(double nextSpeedKmh, boolean keepCruiseActive) {}

    /**
     * Pure testable cruise-control / speed-limiter step:
     * <ul>
     *   <li>Backward or handbrake input cancels cruise immediately.</li>
     *   <li>Forward input acts as a speed limiter capped at {@code min(maxSpeedKmh, cruiseTargetKmh)}.</li>
     *   <li>Coasting smoothly holds {@code min(maxSpeedKmh, cruiseTargetKmh)}.</li>
     * </ul>
     */
    public static CruiseStepResult stepSpeedWithCruise(
            double currentSpeed,
            double cruiseTargetKmh,
            double maxSpeedKmh,
            double accelRate,
            double brakeRate,
            boolean forward,
            boolean backward,
            boolean handbrake
    ) {
        if (cruiseTargetKmh <= 0.0 || !Double.isFinite(cruiseTargetKmh)) {
            return new CruiseStepResult(currentSpeed, false);
        }
        if (backward || handbrake) {
            double next = currentSpeed;
            if (backward) {
                if (currentSpeed > 1.0) {
                    next = Math.max(0.0, currentSpeed - brakeRate * 1.5);
                } else {
                    double maxReverse = -Math.min(38.0, maxSpeedKmh * 0.35);
                    next = Math.max(maxReverse, currentSpeed - accelRate * 0.85);
                }
            } else {
                double hb = brakeRate * 1.4;
                next = Math.abs(currentSpeed) <= hb ? 0.0 : currentSpeed - Math.signum(currentSpeed) * hb;
            }
            return new CruiseStepResult(next, false);
        }
        double effectiveTarget = Math.min(maxSpeedKmh, cruiseTargetKmh);
        if (forward) {
            if (currentSpeed < -1.0) {
                return new CruiseStepResult(Math.min(0.0, currentSpeed + brakeRate * 1.5), true);
            }
            if (currentSpeed > effectiveTarget) {
                return new CruiseStepResult(Math.max(effectiveTarget, currentSpeed - brakeRate * 0.5), true);
            }
            return new CruiseStepResult(stepForwardSpeed(currentSpeed, effectiveTarget, accelRate, brakeRate), true);
        }
        if (currentSpeed < effectiveTarget - 0.25) {
            return new CruiseStepResult(Math.min(effectiveTarget, currentSpeed + accelRate * 0.75), true);
        }
        if (currentSpeed > effectiveTarget + 0.25) {
            return new CruiseStepResult(Math.max(effectiveTarget, applyRollingResistance(currentSpeed)), true);
        }
        return new CruiseStepResult(effectiveTarget, true);
    }

    /** Pure testable bounding-circle check for car-vs-car collisions. */
    public static boolean checkBoundingCircleCollision(double ax, double az, double ar, double bx, double bz, double br) {
        double dx = ax - bx;
        double dz = az - bz;
        double sum = ar + br;
        return (dx * dx + dz * dz) <= (sum * sum);
    }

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

    /**
     * Arcade Option A plane vertical velocity:
     * Space (jump) climbs, Ctrl (sprint) descends, release both for auto-level cruise
     * (or gentle glide descent below stall speed). Mouse is free to look around!
     */
    public static double computePlaneVerticalDelta(
            boolean driverActive,
            boolean jump,
            boolean sprint,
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
        if (sprint) {
            return -0.28;
        }
        return Math.abs(speedKmh) >= liftoffSpeedKmh * 0.55 ? 0.0 : -0.14;
    }

    /** Smoothly locks a boat's Y onto the water surface with a gentle wave bob. */
    public static double computeBoatTargetY(double currentY, double waterSurfaceY, long tick) {
        double bob = Math.sin(tick * 0.14) * 0.035;
        double desiredY = waterSurfaceY + bob;
        return currentY + (desiredY - currentY) * 0.35;
    }

    /** Scans the water column around {@code loc} to locate the top water surface Y, or {@code null} if dry. */
    private static Double findWaterSurfaceY(Location loc) {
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
}
