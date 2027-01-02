package com.cityvehicles.physics;

import com.cityvehicles.transfer.TransferManager;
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
    private static final Particle.DustOptions BRAKE_DUST = new Particle.DustOptions(org.bukkit.Color.fromRGB(255, 32, 32), 0.7f);
    private static final Particle.DustOptions TURN_SIGNAL_DUST = new Particle.DustOptions(org.bukkit.Color.fromRGB(255, 180, 20), 0.75f);

    private FileConfiguration config;
    private final VehicleRenderer renderer;
    private com.cityvehicles.ops.PerformanceMonitor performanceMonitor;
    private volatile double avgTickMicros;
    private volatile int lastTickedVehicles;
    private volatile int lastSleepingVehicles;
    private HeadlightManager headlightManager;
    private WorldGuardBridge worldGuardBridge;
    private EnforcementManager enforcementManager;
    private TransferManager transferManager;
    private EconomyBridge economyBridge;
    private CityTaxesBridge taxesBridge;
    private CityPoliceBridge policeBridge;
    private CityHealthBridge healthBridge;
    private com.cityvehicles.prefs.PlayerPrefsManager prefsManager;
    private com.cityvehicles.message.MessageService messageService;
    private java.util.function.Consumer<ActiveVehicle> testDriveExpireHandler;

    public void setPrefsManager(com.cityvehicles.prefs.PlayerPrefsManager prefsManager) {
        this.prefsManager = prefsManager;
    }

    public void setMessageService(com.cityvehicles.message.MessageService messageService) {
        this.messageService = messageService;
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
    private double cfgWorldSpeedScale = 0.58;
    private double cfgFullBlockClimbSpeedRetain = 0.85;
    private double cfgGravity;
    private double cfgReverseMaxKmh;
    private double cfgReverseRatio;
    private double cfgDriftScrub;
    private double cfgDriftMinKmh;
    private double cfgHighSpeedSteerDamping;
    private double cfgMaxAltitudeY;
    private double cfgClimbRate;
    private double cfgDescendRate;
    private boolean cfgBlockBreakDrills;
    private boolean cfgDamageVehicleHealth;
    private double cfgDamageMinSpeed;
    private boolean cfgOccupantDamage;
    private double cfgOccupantDamageMinSpeed;
    private boolean cfgTrampleDamage;
    private boolean cfgPedestrianKnockback;
    private boolean cfgPedestrianPlayersOnly;
    private boolean cfgCarVsCarEnabled;
    private double cfgCarVsCarMinSpeed;
    private double cfgHpWeightEngine = 0.40;
    private double cfgHpWeightBody = 0.30;
    private double cfgHpWeightTires = 0.20;
    private double cfgHpWeightBattery = 0.10;
    private double cfgCrashWeightBody = 0.60;
    private double cfgCrashWeightEngine = 0.45;
    private double cfgCrashWeightTires = 0.25;
    private double cfgCrashWeightBattery = 0.10;
    private boolean cfgWeatherGripEnabled;
    private boolean cfgIgnitionEnabled;
    private double cfgIdleFuelRate;
    private boolean cfgTraumaEnabled;
    private double cfgTraumaThreshold;
    private double cfgPedestrianTraumaThreshold;
    private double cfgTraumaChance;
    private long cfgTraumaCooldownSeconds = 180L;
    private boolean cfgAmbStabilize;
    private boolean cfgSpeedCamerasEnabled = false;
    private double cfgRadarRange = 45.0;
    private double cfgRadarHalfAngle = 28.0;
    private boolean cfgExhaustParticles;
    private boolean cfgKnockbackDecel;
    private boolean cfgVisualSparks;
    private boolean cfgEngineFireOnCritical;
    private boolean cfgTireWearEnabled;
    private boolean cfgBatteryDrainEnabled;
    private SoundCategory cfgAudioCategory = SoundCategory.AMBIENT;
    private float cfgEngineVolScale = 0.70f;
    private float cfgSirenVolScale = 0.85f;
    private float cfgHornVolScale = 0.90f;
    private double cfgWaterSinkGravity = -0.08;
    private String cfgMonorailGuidewayBlock = "IRON_BLOCK";
    private int cfgHudUpdateIntervalTicks = 4;
    private int cfgViewDistanceBlocks = 96;

    public PhysicsEngine(FileConfiguration config, VehicleRenderer renderer) {
        this.config = config;
        this.renderer = renderer;
        reloadConfig(config);
    }

    public void setPerformanceMonitor(com.cityvehicles.ops.PerformanceMonitor performanceMonitor) {
        this.performanceMonitor = performanceMonitor;
    }

    public void reloadConfig(FileConfiguration newConfig) {
        if (newConfig != null) this.config = newConfig;
        this.cfgStallInWater = config.getBoolean("physics.water.stall-land-vehicles", true);
        this.cfgAccelMult = config.getDouble("physics.acceleration-multiplier", 1.0);
        this.cfgBrakeMult = config.getDouble("physics.brake-multiplier", 1.0);
        this.cfgFuelEnabled = config.getBoolean("fuel.enabled", true);
        this.cfgFuelMult = config.getDouble("fuel.consumption-multiplier", 3.2);
        this.cfgTireSmoke = config.getBoolean("rendering.enable-tire-smoke", true);
        this.cfgSteerMult = config.getDouble("physics.steering-multiplier", 1.0);
        this.cfgDriftYawBoost = config.getDouble("physics.handbrake.drift-yaw-boost", 1.65);
        this.cfgStepHeight = config.getDouble("physics.step-height", 1.05);
        this.cfgWorldSpeedScale = Math.max(0.15, Math.min(2.0, config.getDouble("physics.world-speed-scale", 0.58)));
        this.cfgFullBlockClimbSpeedRetain = Math.max(0.25, Math.min(1.0, config.getDouble("physics.full-block-climb-speed-retain", 0.85)));
        this.cfgGravity = config.getDouble("physics.gravity", 0.08);
        this.cfgReverseMaxKmh = config.getDouble("physics.handling.reverse-max-speed-kmh", 38.0);
        this.cfgReverseRatio = config.getDouble("physics.handling.reverse-speed-ratio", 0.35);
        this.cfgDriftScrub = config.getDouble("physics.handling.drift-speed-scrub", 0.975);
        this.cfgDriftMinKmh = config.getDouble("physics.handling.drift-min-speed-kmh", 22.0);
        this.cfgHighSpeedSteerDamping = config.getDouble("physics.handling.high-speed-steer-damping", 0.38);
        this.cfgMaxAltitudeY = config.getDouble("physics.flight.max-altitude-y", 300.0);
        this.cfgClimbRate = config.getDouble("physics.flight.climb-rate", 0.28);
        this.cfgDescendRate = config.getDouble("physics.flight.descend-rate", 0.24);
        this.cfgBlockBreakDrills = config.getBoolean("physics.collisions.block-break-for-drills", false);
        this.cfgDamageVehicleHealth = config.getBoolean("physics.collisions.damage-vehicle-health", true);
        this.cfgDamageMinSpeed = config.getDouble("physics.collisions.damage-min-speed-kmh", 45.0);
        this.cfgOccupantDamage = config.getBoolean("physics.collisions.occupant-damage-enabled", true);
        this.cfgOccupantDamageMinSpeed = config.getDouble("physics.collisions.occupant-damage-min-speed-kmh", 55.0);
        this.cfgTrampleDamage = config.getBoolean("physics.collisions.pedestrian-trample-damage", true);
        this.cfgPedestrianKnockback = config.getBoolean("physics.collisions.pedestrian-knockback", true);
        this.cfgPedestrianPlayersOnly = config.getBoolean("physics.collisions.pedestrian-players-only", true);
        this.cfgCarVsCarEnabled = config.getBoolean("physics.collisions.car-vs-car-enabled", true);
        this.cfgCarVsCarMinSpeed = config.getDouble("physics.collisions.car-vs-car-min-speed-kmh", 22.0);
        this.cfgHpWeightEngine = config.getDouble("repair.hp-weights.engine", 0.40);
        this.cfgHpWeightBody = config.getDouble("repair.hp-weights.body", 0.30);
        this.cfgHpWeightTires = config.getDouble("repair.hp-weights.tires", 0.20);
        this.cfgHpWeightBattery = config.getDouble("repair.hp-weights.battery", 0.10);
        this.cfgCrashWeightBody = config.getDouble("repair.crash-weights.body", 0.60);
        this.cfgCrashWeightEngine = config.getDouble("repair.crash-weights.engine", 0.45);
        this.cfgCrashWeightTires = config.getDouble("repair.crash-weights.tires", 0.25);
        this.cfgCrashWeightBattery = config.getDouble("repair.crash-weights.battery", 0.10);
        this.cfgWeatherGripEnabled = config.getBoolean("physics.weather-grip-enabled", true);
        this.cfgIgnitionEnabled = config.getBoolean("physics.ignition.enabled", false);
        this.cfgIdleFuelRate = config.getDouble("physics.ignition.idle-fuel-per-tick", 0.00012);
        this.cfgTraumaEnabled = config.getBoolean("integrations.cityhealth.crash-injuries-enabled", true);
        if (config.contains("integrations.cityhealth.crash-speed-threshold-mph")) {
            this.cfgTraumaThreshold = com.cityvehicles.prefs.PlayerPrefsManager.convertUserSpeedToKmh(
                    config.getDouble("integrations.cityhealth.crash-speed-threshold-mph", 65.0),
                    com.cityvehicles.prefs.PlayerPrefsManager.SpeedUnit.MPH);
        } else {
            this.cfgTraumaThreshold = config.getDouble("integrations.cityhealth.crash-speed-threshold-kmh", 104.6);
        }
        this.cfgPedestrianTraumaThreshold = com.cityvehicles.prefs.PlayerPrefsManager.convertUserSpeedToKmh(
                config.getDouble("integrations.cityhealth.pedestrian-speed-threshold-mph", 35.0),
                com.cityvehicles.prefs.PlayerPrefsManager.SpeedUnit.MPH);
        this.cfgTraumaChance = config.getDouble("integrations.cityhealth.crash-injury-chance", 0.08);
        this.cfgTraumaCooldownSeconds = Math.max(0L, config.getLong("integrations.cityhealth.crash-injury-cooldown-seconds", 180L));
        this.cfgAmbStabilize = config.getBoolean("integrations.cityhealth.ambulance-stabilization-enabled", true);
        this.cfgSpeedCamerasEnabled = config.getBoolean("enforcement.speed-cameras.enabled", false);
        this.cfgRadarRange = Math.max(5.0, config.getDouble("enforcement.radar.range-blocks", 45.0));
        this.cfgRadarHalfAngle = Math.max(5.0, Math.min(80.0, config.getDouble("enforcement.radar.half-angle-degrees", 28.0)));
        this.cfgExhaustParticles = config.getBoolean("rendering.enable-exhaust-particles", true);
        this.cfgKnockbackDecel = config.getBoolean("physics.collisions.knockback-deceleration", true);
        this.cfgVisualSparks = config.getBoolean("physics.collisions.visual-sparks-and-sound", true);
        this.cfgEngineFireOnCritical = config.getBoolean("physics.collisions.engine-fire-when-critical", false);
        this.cfgTireWearEnabled = config.getBoolean("repair.tire-wear-enabled", true);
        this.cfgBatteryDrainEnabled = config.getBoolean("repair.battery-drain-enabled", true);
        String rawCat = config.getString("audio.category", "AMBIENT");
        try {
            this.cfgAudioCategory = SoundCategory.valueOf(rawCat.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (Exception e) {
            this.cfgAudioCategory = SoundCategory.AMBIENT;
        }
        this.cfgEngineVolScale = (float) Math.max(0.0, Math.min(2.0, config.getDouble("audio.engine-volume-scale", 0.70)));
        this.cfgSirenVolScale = (float) Math.max(0.0, Math.min(2.0, config.getDouble("audio.siren-volume-scale", 0.85)));
        this.cfgHornVolScale = (float) Math.max(0.0, Math.min(2.0, config.getDouble("audio.horn-volume-scale", 0.90)));
        this.cfgWaterSinkGravity = config.getDouble("physics.water.sink-gravity", -0.08);
        this.cfgMonorailGuidewayBlock = config.getString("transit.monorail-guideway-block", "IRON_BLOCK");
        this.cfgHudUpdateIntervalTicks = Math.max(1, config.getInt("performance.hud-update-interval-ticks", 4));
        this.cfgViewDistanceBlocks = Math.max(24, config.getInt("rendering.view-distance-blocks", 96));
    }

    public void setTransferManager(TransferManager transferManager) {
        this.transferManager = transferManager;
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

    /** Turn-assist camera is disabled per Feature 2 UX decision (free-look steering only). */
    public boolean toggleTurnAssist(UUID playerUuid) {
        return false;
    }

    public boolean isTurnAssistEnabled(UUID playerUuid) {
        return false;
    }

    public void tickAll(Collection<ActiveVehicle> activeVehicles, Map<UUID, ActiveVehicle> byUuid) {
        long physicsTotalNs = 0L;
        long renderTotalNs = 0L;
        long lightsTotalNs = 0L;
        long startNs = System.nanoTime();
        int ticked = 0;
        int sleeping = 0;
        long nowMs = System.currentTimeMillis();
        double viewDistSq = (double) cfgViewDistanceBlocks * cfgViewDistanceBlocks;
        List<ActiveVehicle> expiredTestDrives = null;

        // Build packed-long spatial chunk index once per tick instead of once per moving vehicle
        Map<World, Map<Long, List<ActiveVehicle>>> fastSpatialIndex =
                (cfgCarVsCarEnabled && activeVehicles.size() >= 2) ? buildFastSpatialIndex(activeVehicles) : null;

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
            boolean isStationaryEmpty = vehicle.getDriverUuid() == null
                    && vehicle.getTurretGunner() == null
                    && Math.abs(vehicle.getCurrentSpeedKmh()) < 0.01
                    && Math.abs(vehicle.getVerticalVelocity()) < 0.005
                    && !vehicle.isRenderDirty()
                    && vehicle.getTowingVehicleUuid() == null;
            if (isStationaryEmpty) {
                boolean needsTick = vehicle.needsAnimationTick();
                if (!needsTick) {
                    if (vehicle.getActiveSoundPhase() != null) {
                        vehicle.setActiveSoundPhase(null, 0L);
                    }
                    sleeping++;
                    continue;
                }
                if (vehicle.hasCosmeticOnlyAnimation() && !hasAnyPlayerWithin(world, loc, viewDistSq)) {
                    if (vehicle.getActiveSoundPhase() != null) {
                        vehicle.setActiveSoundPhase(null, 0L);
                    }
                    sleeping++;
                    continue;
                }
            }
            long p0 = System.nanoTime();
            tickVehicle(vehicle, byUuid, fastSpatialIndex);
            long p1 = System.nanoTime();
            physicsTotalNs += (p1 - p0);

            renderer.updateTransforms(vehicle, 0.05);
            long r1 = System.nanoTime();
            renderTotalNs += (r1 - p1);

            if (headlightManager != null) {
                headlightManager.updateHeadlights(vehicle);
                headlightManager.renderUnderglow(vehicle);
                lightsTotalNs += (System.nanoTime() - r1);
            }
            ticked++;
        }
        double elapsedUs = (System.nanoTime() - startNs) / 1000.0;
        this.avgTickMicros = this.avgTickMicros == 0.0 ? elapsedUs : (this.avgTickMicros * 0.90 + elapsedUs * 0.10);
        this.lastTickedVehicles = ticked;
        this.lastSleepingVehicles = sleeping;
        if (performanceMonitor != null) {
            performanceMonitor.recordNanos(com.cityvehicles.ops.PerformanceMonitor.Subsystem.PHYSICS, physicsTotalNs);
            performanceMonitor.recordNanos(com.cityvehicles.ops.PerformanceMonitor.Subsystem.RENDER, renderTotalNs);
            performanceMonitor.recordNanos(com.cityvehicles.ops.PerformanceMonitor.Subsystem.HEADLIGHTS, lightsTotalNs);
        }
        if (expiredTestDrives != null && testDriveExpireHandler != null) {
            for (ActiveVehicle expired : expiredTestDrives) {
                testDriveExpireHandler.accept(expired);
            }
        }
    }

    private static boolean hasAnyPlayerWithin(World world, Location loc, double maxDistSq) {
        if (world == null || loc == null) return false;
        for (Player p : world.getPlayers()) {
            if (p.getLocation().distanceSquared(loc) <= maxDistSq) {
                return true;
            }
        }
        return false;
    }

    private void tickVehicle(ActiveVehicle vehicle, Map<UUID, ActiveVehicle> byUuid,
                             Map<World, Map<Long, List<ActiveVehicle>>> fastSpatialIndex) {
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

        boolean pauseCosmetics = performanceMonitor != null && performanceMonitor.shouldPauseCosmeticParticles();

        // Check surface underneath using zero-allocation block coordinates (probes deeper through thin snow/carpets)
        int bx = loc.getBlockX();
        int bz = loc.getBlockZ();
        double locY = loc.getY();
        Block belowBlock = world.getBlockAt(bx, Location.locToBlock(locY - 0.25), bz);
        if (!belowBlock.getType().isSolid()
                || belowBlock.getType() == Material.SNOW
                || belowBlock.getType().name().endsWith("_CARPET")) {
            Block deeper = world.getBlockAt(bx, Location.locToBlock(locY - 0.65), bz);
            if (deeper.getType().isSolid()) {
                belowBlock = deeper;
            }
        }
        Block currentBlock = world.getBlockAt(bx, Location.locToBlock(locY), bz);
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
                    com.cityvehicles.message.MessageService.sendOrFallback(messageService, driver, "water-stalled", Map.of(),
                            "<red>⚠ Your vehicle stalled in deep water! Use <yellow>/v recover</yellow> or a Tow Truck.");
                }
            }
        } else if (surface != SurfaceType.WATER && vehicle.isWaterStalled()) {
            vehicle.setWaterStalled(false);
        }

        boolean humanPowered = template.isHumanPowered();
        boolean engineDead = !humanPowered && owned.getEngineHealth() <= 0.1;
        boolean batteryDead = !humanPowered && owned.getBatteryHealth() <= 0.1;
        boolean bodyTotaled = owned.getBodyHealth() <= 0.1;
        boolean engineOff = !humanPowered && cfgIgnitionEnabled && !vehicle.isEngineOn();
        boolean outOfFuel = !humanPowered && owned.getCurrentFuel() <= 0.001;
        boolean immobilized = owned.isWheelClamped() || owned.isImpounded() || owned.isBroken()
                || engineDead || batteryDead || bodyTotaled
                || vehicle.isWaterStalled() || outOfFuel || engineOff;

        boolean wetRoad = cfgWeatherGripEnabled && world.hasStorm()
                && !category.isWaterCapable() && category != VehicleCategory.PLANE && category != VehicleCategory.HELICOPTER;
        double tirePenalty = owned.getTireHealth() <= 0.1 ? 0.45 : (owned.getTireHealth() < 30.0 ? 0.80 : 1.0);
        double enginePenalty = (owned.getEngineHealth() < 35.0 && (tick % 30L) < 10L) ? 0.85 : 1.0;
        double maxSpeedKmh = owned.getEffectiveMaxSpeedKmh(template);
        double accelRate = owned.getEffectiveAcceleration(template) * 0.014 * cfgAccelMult;
        double brakeRate = Math.max(1.0, stats.brakeForce() * 0.25) * cfgBrakeMult * (wetRoad ? 0.85 : 1.0);
        double surfaceMult = computeEffectiveSurfaceMultiplier(category, surface) * (wetRoad ? 0.90 : 1.0) * tirePenalty * enginePenalty;
        maxSpeedKmh *= surfaceMult;

        // Realistic misfire smoke, body damage sparks & flat tire sound cues
        if (!pauseCosmetics && owned.getEngineHealth() < 35.0 && !immobilized && tick % 12L == 0L) {
            Location hood = VehicleRenderer.computeWorldOffset(loc, 0, 0.9, stats.hitboxLength() * 0.32);
            world.spawnParticle(Particle.LARGE_SMOKE, hood, 2, 0.18, 0.1, 0.18, 0.02);
        }
        if (!pauseCosmetics && owned.getBodyHealth() < 30.0 && tick % 16L == 0L) {
            Location bodyCenter = VehicleRenderer.computeWorldOffset(loc, 0, 0.85, 0);
            world.spawnParticle(Particle.SMOKE, bodyCenter, 2, 0.35, 0.2, 0.35, 0.01);
            if (owned.getBodyHealth() <= 0.1 || tick % 32L == 0L) {
                world.spawnParticle(Particle.ELECTRIC_SPARK, bodyCenter, 3, 0.4, 0.25, 0.4, 0.04);
            }
        }
        if (owned.getTireHealth() <= 0.1 && Math.abs(vehicle.getCurrentSpeedKmh()) > 8.0 && tick % 15L == 0L) {
            world.playSound(loc, Sound.BLOCK_GRINDSTONE_USE, SoundCategory.MASTER, 0.35f, 0.7f);
        }
        // Gentle battery drain when parked with lights/sirens on; alternator recharge while driving
        if (cfgBatteryDrainEnabled && !humanPowered) {
            if (Math.abs(vehicle.getCurrentSpeedKmh()) > 5.0 && driver != null && !immobilized) {
                owned.setBatteryHealth(owned.getBatteryHealth() + 0.008);
                owned.syncOverallHealth(stats.maxHealth(), cfgHpWeightEngine, cfgHpWeightBody, cfgHpWeightTires, cfgHpWeightBattery);
            } else if ((engineOff || driver == null) && (owned.isLightsEnabled() || owned.isSirensEnabled())) {
                owned.setBatteryHealth(owned.getBatteryHealth() - 0.003);
                owned.syncOverallHealth(stats.maxHealth(), cfgHpWeightEngine, cfgHpWeightBody, cfgHpWeightTires, cfgHpWeightBattery);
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
        boolean isAircraft = category == VehicleCategory.PLANE || category == VehicleCategory.HELICOPTER;
        boolean isMarine = category == VehicleCategory.BOAT || category == VehicleCategory.HOVERCRAFT || category == VehicleCategory.SUBMARINE;
        // 1. Throttle, Braking, Cruise Control / Speed Limiter & 5-Speed Gearbox
        if (!immobilized && driver != null) {
            if (isAircraft) {
                // Planes and helicopters CANNOT reverse; S brakes airspeed and descends
                speed = AirMovement.stepAircraftSpeed(category, speed, maxSpeedKmh, accelRate, brakeRate, forward, backward);
                if (speed > 0.5) vehicle.setCurrentGear(1);
                else vehicle.setCurrentGear(0);
            } else if (vehicle.isCruiseActive()) {
                boolean handbrakePressed = jump && canDrift;
                Double cachedZoneLimit = vehicle.getOrComputeSpeedZoneLimit(worldGuardBridge, world, bx, bz, tick);
                double zoneLimit = cachedZoneLimit != null ? cachedZoneLimit : 0.0;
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
                    double revMax = isMarine ? Math.min(18.0, maxSpeedKmh * 0.22) : cfgReverseMaxKmh;
                    double revRatio = isMarine ? 0.22 : cfgReverseRatio;
                    double maxReverse = -Math.min(revMax, maxSpeedKmh * revRatio);
                    speed = Math.max(maxReverse, speed - accelRate * 0.85);
                }
            } else {
                speed = applyRollingResistance(speed);
            }

            // Calibrated fuel consumption (skipped on pedal-powered bicycles!)
            if (cfgFuelEnabled && !humanPowered) {
                double armorFuelMult = OwnedVehicle.getArmorFuelBurnMultiplier(owned.getArmorTier());
                if (Math.abs(speed) > 0.5) {
                    double consumed = computeFuelBurnPerTick(stats.fuelConsumptionRate(), speed, maxSpeedKmh, cfgFuelMult * armorFuelMult);
                    owned.setCurrentFuel(Math.max(0.0, owned.getCurrentFuel() - consumed));
                } else if (cfgIgnitionEnabled && vehicle.isEngineOn()) {
                    owned.setCurrentFuel(Math.max(0.0, owned.getCurrentFuel() - cfgIdleFuelRate * cfgFuelMult * armorFuelMult));
                }
                int fuelPctNow = (int) Math.round((owned.getCurrentFuel() / Math.max(1.0, owned.getEffectiveFuelTankLiters(template))) * 100.0);
                int nextTier = evaluateLowFuelWarningTier(fuelPctNow, vehicle.getLastLowFuelWarningTier());
                if (nextTier == 0) {
                    vehicle.setLastLowFuelWarningTier(0);
                } else if (nextTier == 20 || nextTier == 10) {
                    vehicle.setLastLowFuelWarningTier(nextTier);
                    if (prefsManager == null || prefsManager.isLowFuelWarnings(driver.getUniqueId())) {
                        boolean ev = template.isElectric();
                        String key = nextTier == 10
                                ? (ev ? "battery-critical-warning" : "fuel-critical-warning")
                                : (ev ? "battery-low-warning" : "fuel-low-warning");
                        String fallback = nextTier == 10
                                ? (ev ? "<red>🔋 CRITICAL battery: <gold>%pct%%</gold> remaining! Find an EV charger!"
                                      : "<red>⛽ CRITICAL fuel: <gold>%pct%%</gold> remaining! Refuel now!")
                                : (ev ? "<yellow>🔋 Low battery: <gold>%pct%%</gold> remaining!"
                                      : "<yellow>⛽ Low fuel: <gold>%pct%%</gold> remaining!");
                        driver.playSound(driver.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, SoundCategory.MASTER, 0.8f, nextTier == 10 ? 0.65f : 1.0f);
                        com.cityvehicles.message.MessageService.sendOrFallback(messageService, driver, key, Map.of("pct", fuelPctNow), fallback);
                    }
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

        boolean drifting = canDrift && jump && Math.abs(speed) > cfgDriftMinKmh && Math.abs(steerInput) > 0.1f;
        vehicle.setHandbrakeActive(drifting);
        vehicle.setBraking(brakingNow || drifting || (jump && canDrift && Math.abs(prevSpeed) > 1.0));

        if (drifting) {
            speed *= cfgDriftScrub;
            vehicle.setCurrentSpeedKmh(speed);
            if (cfgTireWearEnabled) {
                owned.setTireHealth(owned.getTireHealth() - 0.004);
            }
            float targetSlip = -steerInput * 22.0f;
            vehicle.setSlipAngleDeg(vehicle.getSlipAngleDeg() + (targetSlip - vehicle.getSlipAngleDeg()) * 0.25f);
            if (!pauseCosmetics && cfgTireSmoke) {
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
                double highSpeedDamping = 1.0 - cfgHighSpeedSteerDamping * Math.min(1.0, Math.abs(speed) / Math.max(1.0, maxSpeedKmh));
                turnRate *= lowSpeedRamp * highSpeedDamping;
            }
            if (drifting) {
                turnRate *= cfgDriftYawBoost;
            }
            if (owned.getTireHealth() <= 0.1) {
                turnRate *= 0.60;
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
        }

        // Auto-cancel Left/Right turn signal after completing a turn (Hazards stay on)
        int curSig = vehicle.getTurnSignal();
        if (curSig == -1 && currentSteer <= -16f) {
            vehicle.setSignalTurnEngaged(true);
        } else if (curSig == 1 && currentSteer >= 16f) {
            vehicle.setSignalTurnEngaged(true);
        } else if (shouldAutoCancelTurnSignal(curSig, currentSteer, vehicle.isSignalTurnEngaged())) {
            vehicle.setTurnSignal(0);
        }

        // Heavy commercial truck reverse warning chirp
        if (speed < -1.0 && tick % 14L == 0L && isHeavyReverseBeepVehicle(template.id())) {
            world.playSound(loc, Sound.BLOCK_NOTE_BLOCK_BIT, cfgAudioCategory, 0.45f * cfgHornVolScale, 1.85f);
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
                boolean driverActive = !immobilized && driver != null;
                verticalDelta = AirMovement.computeHelicopterVerticalDelta(
                        driverActive, jump, backward || sprint, onSolidGround, cfgClimbRate, cfgDescendRate);
                if (driverActive) {
                    float targetPitch = forward ? 8f : (backward ? -4f : 0f);
                    vehicle.setBodyPitchDeg(vehicle.getBodyPitchDeg() + (targetPitch - vehicle.getBodyPitchDeg()) * 0.25f);
                } else {
                    vehicle.setBodyPitchDeg(vehicle.getBodyPitchDeg() * 0.8f);
                }
            }
            case PLANE -> {
                boolean driverActive = !immobilized && driver != null;
                verticalDelta = AirMovement.computePlaneVerticalDelta(
                        driverActive, jump, backward || sprint, onSolidGround, speed, stats.liftoffSpeedKmh());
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
                if (!pauseCosmetics && !onSolidGround && "cv_private_jet".equalsIgnoreCase(template.id()) && Math.abs(speed) > 100.0 && tick % 2 == 0) {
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
                    if (!pauseCosmetics && Math.abs(speed) > 10.0 && tick % 2 == 0) {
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
        double blocksPerTick = computeWorldBlocksPerTick(speed, cfgWorldSpeedScale);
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
                boolean hitCeiling = AirMovement.moveAircraft(
                        vehicle, loc, nextLoc, world, speed, verticalDelta, cfgMaxAltitudeY, stats,
                        (impact, probe) -> handleCollision(vehicle, impact, probe, null));
                if (hitCeiling && driver != null && tick % 40L == 0L) {
                    com.cityvehicles.message.MessageService.sendOrFallback(messageService, driver, "flight-max-altitude",
                            Map.of("alt", (int) Math.round(cfgMaxAltitudeY)),
                            "<yellow>✈ Reached maximum airspace ceiling (<white>%alt%m</white>).");
                }
            } else {
                MarineMovement.moveMarine(
                        vehicle, category, loc, nextLoc, speed, tick, stats,
                        (impact, probe) -> handleCollision(vehicle, impact, probe, null));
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
            owned.rememberParkedAt(vehicle.getLocation());
        }

        // 6. Pedestrian collisions (players only when pedestrian-players-only is true; skips seated/creative/spectator & all mobs)
        boolean checkEntities = cfgTrampleDamage || cfgPedestrianKnockback;
        if (checkEntities && Math.abs(speed) > 18.0 && tick % 4 == 0) {
            for (Entity nearby : world.getNearbyEntities(vehicle.getLocation(), stats.hitboxWidth() * 0.6, stats.hitboxHeight() * 0.6, stats.hitboxLength() * 0.6)) {
                if (cfgPedestrianPlayersOnly) {
                    if (!(nearby instanceof Player hitPlayer)) continue;
                    if (hitPlayer.getGameMode() == GameMode.CREATIVE || hitPlayer.getGameMode() == GameMode.SPECTATOR) continue;
                    if (vehicle.getSeatedPlayers().containsValue(hitPlayer.getUniqueId())) continue;
                    handleCollision(vehicle, Math.abs(speed), hitPlayer.getLocation(), hitPlayer);
                    break;
                } else if (nearby instanceof LivingEntity living
                        && !vehicle.getSeatedPlayers().containsValue(living.getUniqueId())
                        && !vehicle.getAllSpawnedEntityUuids().contains(living.getUniqueId())) {
                    if (living instanceof Player p && (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR)) continue;
                    handleCollision(vehicle, Math.abs(speed), living.getLocation(), living);
                    break;
                }
            }
        }

        // 6b. Car-vs-Car collisions using pre-built packed-long spatial 3x3 chunk index
        if (cfgCarVsCarEnabled && fastSpatialIndex != null && Math.abs(speed) > 12.0 && tick % 2L == 0L) {
            long nowMs = System.currentTimeMillis();
            if (nowMs - vehicle.getLastVehicleCollisionMs() >= 1500L) {
                Location myLoc = vehicle.getLocation();
                int cx = Location.locToBlock(myLoc.getX()) >> 4;
                int cz = Location.locToBlock(myLoc.getZ()) >> 4;
                double myRadius = Math.max(0.9, (stats.hitboxWidth() + stats.hitboxLength()) * 0.25);
                Map<Long, List<ActiveVehicle>> worldBuckets = fastSpatialIndex.get(world);
                if (worldBuckets != null) {
                    boolean collided = false;
                    for (int ox = -1; ox <= 1 && !collided; ox++) {
                        for (int oz = -1; oz <= 1 && !collided; oz++) {
                            List<ActiveVehicle> bucket = worldBuckets.get(packChunkKey(cx + ox, cz + oz));
                            if (bucket == null) continue;
                            for (ActiveVehicle other : bucket) {
                                if (other.getVehicleUuid().equals(vehicle.getVehicleUuid()) || other.isShowroomDisplay()) continue;
                                if (other.getVehicleUuid().equals(vehicle.getTowedVehicleUuid()) || other.getVehicleUuid().equals(vehicle.getTowingVehicleUuid())) continue;
                                Location oLoc = other.getLocation();
                                if (oLoc.getWorld() != world) continue;
                                if (Math.abs(oLoc.getY() - myLoc.getY()) > Math.max(stats.hitboxHeight(), other.getTemplate().stats().hitboxHeight())) continue;
                                double oRadius = Math.max(0.9, (other.getTemplate().stats().hitboxWidth() + other.getTemplate().stats().hitboxLength()) * 0.25);
                                if (checkBoundingCircleCollision(myLoc.getX(), myLoc.getZ(), myRadius, oLoc.getX(), oLoc.getZ(), oRadius)) {
                                    double relSpeed = Math.abs(speed - other.getCurrentSpeedKmh());
                                    double impact = Math.max(Math.abs(speed) * 0.65, relSpeed);
                                    if (impact < cfgCarVsCarMinSpeed) continue;
                                    vehicle.setLastVehicleCollisionMs(nowMs);
                                    other.setLastVehicleCollisionMs(nowMs);
                                    handleCollision(vehicle, impact, myLoc, null);
                                    handleCollision(other, impact * 0.75, oLoc, null);
                                    collided = true;
                                    break;
                                }
                            }
                        }
                    }
                }
            }
        }

        // 7. Emergency Sirens audio & flash cadence (auto-silences to LIGHTS-only when parked & empty!)
        if (template.isEmergencyVehicle() && owned.isSirensEnabled()) {
            int st = vehicle.incrementAndGetSirenTick();
            com.cityvehicles.model.SirenMode mode = vehicle.getSirenMode();
            if (mode.hasAudio() && !vehicle.getSeatedPlayers().isEmpty()) {
                String role = template.requiredRoleGroup();
                int cadence = mode == com.cityvehicles.model.SirenMode.YELP ? 5
                        : (mode == com.cityvehicles.model.SirenMode.HILO ? 12 : 10);
                if (tick % cadence == 0) {
                    boolean high = ((st / cadence) % 2 == 0);
                    float sirenPitch = switch (role != null ? role : "police") {
                        case "fire" -> high ? 0.92f : 0.68f;
                        case "hospital" -> high ? 1.38f : 1.04f;
                        default -> mode == com.cityvehicles.model.SirenMode.YELP
                                ? (high ? 1.72f : 1.25f)
                                : (high ? 1.55f : 1.15f);
                    };
                    Sound tone = "fire".equals(role) ? Sound.BLOCK_NOTE_BLOCK_DIDGERIDOO : Sound.BLOCK_NOTE_BLOCK_FLUTE;
                    world.playSound(vehicle.getLocation(), tone, cfgAudioCategory, 0.9f * cfgSirenVolScale, sirenPitch);
                }
            }
        }

        // 7b. Articulated dump truck bed hydraulic tilt
        vehicle.stepDumpBed();

        // 7c. Brake lights & turn signals (zero extra entities — subtle dust pixels at rear corners)
        if (!pauseCosmetics && vehicle.isBraking() && tick % 2 == 0) {
            double bw = stats.hitboxWidth() * 0.36;
            double brakeZ = -stats.hitboxLength() * 0.48;
            world.spawnParticle(Particle.DUST, VehicleRenderer.computeWorldOffset(loc, bw, 0.58, brakeZ, vehicle.getBodyPitchDeg(), vehicle.getBodyRollDeg()), 1, 0, 0, 0, 0, BRAKE_DUST);
            world.spawnParticle(Particle.DUST, VehicleRenderer.computeWorldOffset(loc, -bw, 0.58, brakeZ, vehicle.getBodyPitchDeg(), vehicle.getBodyRollDeg()), 1, 0, 0, 0, 0, BRAKE_DUST);
        }
        int sig = vehicle.getTurnSignal();
        if (sig != 0) {
            boolean blinkOn = ((tick / 10L) % 2L) == 0L;
            if (!pauseCosmetics && blinkOn && tick % 2 == 0) {
                double sw = stats.hitboxWidth() * 0.42;
                double sz = -stats.hitboxLength() * 0.48;
                if (sig == -1 || sig == 2) {
                    world.spawnParticle(Particle.DUST, VehicleRenderer.computeWorldOffset(loc, sw, 0.62, sz, vehicle.getBodyPitchDeg(), vehicle.getBodyRollDeg()), 1, 0, 0, 0, 0, TURN_SIGNAL_DUST);
                }
                if (sig == 1 || sig == 2) {
                    world.spawnParticle(Particle.DUST, VehicleRenderer.computeWorldOffset(loc, -sw, 0.62, sz, vehicle.getBodyPitchDeg(), vehicle.getBodyRollDeg()), 1, 0, 0, 0, 0, TURN_SIGNAL_DUST);
                }
            }
            if (driver != null && (tick % 10L) == 0L) {
                driver.playSound(driver.getLocation(), Sound.BLOCK_LEVER_CLICK, cfgAudioCategory, 0.25f * cfgEngineVolScale, blinkOn ? 1.5f : 1.15f);
            }
        }

        // 8. Tow Hitch & On-Deck Flatbed Winch Articulation
        TowingController.tickTowLink(
                vehicle, template, stats, world, loc, driver, blocksPerTick, tick,
                byUuid, renderer, messageService,
                (x, z) -> findSupportTopY(world, x, z, vehicle.getLocation().getY(), cfgStepHeight));

        // 8b. Speed cameras (disabled by default via enforcement.speed-cameras.enabled)
        if (enforcementManager != null && cfgSpeedCamerasEnabled && tick % 2L == 0L && Math.abs(speed) > 25.0) {
            enforcementManager.checkSpeedCameras(vehicle, economyBridge, taxesBridge, policeBridge, true);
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

        // 9. Exhaust particles & Throttled Actionbar HUD (default 5Hz = every 4 ticks)
        VehicleSoundSpec soundSpec = template.sounds();
        if (!pauseCosmetics
                && cfgExhaustParticles
                && soundSpec.exhaustEnabled()
                && !template.isHumanPowered()
                && !template.isElectric()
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
            boolean hudThrottled = performanceMonitor != null && performanceMonitor.shouldThrottleHitboxesAndHud();
            int hudInterval = cfgHudUpdateIntervalTicks * (hudThrottled ? 2 : 1);
            if (tick % hudInterval == 0L || tick == 1L) {
                Location vLoc = vehicle.getLocation();
                World vWorld = vLoc.getWorld();
                Double cachedLimit = vehicle.getOrComputeSpeedZoneLimit(
                        worldGuardBridge, vWorld, vLoc.getBlockX(), vLoc.getBlockZ(), tick);
                sendDriverHud(driver, vehicle, byUuid != null ? byUuid.values() : java.util.List.of(), cachedLimit, onSolidGround);
            }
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
        world.playSound(loc, horn.soundKey(), cfgAudioCategory, horn.volume() * cfgHornVolScale, horn.pitch());
        return true;
    }

    private static boolean usesSprintForHorn(VehicleCategory category) {
        return category == VehicleCategory.CAR
                || category == VehicleCategory.BIKE
                || category == VehicleCategory.TANK
                || category == VehicleCategory.DRILL
                || category == VehicleCategory.HOVERCRAFT;
    }

    private void tickEngineAudio(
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
            if (vehicle.getTemplate().isHumanPowered()) {
                return;
            }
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

    private void playClip(World world, Location loc, VehicleSoundSpec.SoundClip clip, float pitchMultiplier) {
        float finalPitch = Math.max(0.5f, Math.min(2.0f, clip.pitch() * pitchMultiplier));
        float finalVol = Math.max(0.05f, clip.volume() * cfgEngineVolScale);
        double maxDistSq = 32.0 * 32.0;
        for (Player p : world.getPlayers()) {
            if (p.getLocation().distanceSquared(loc) > maxDistSq) continue;
            if (prefsManager != null && prefsManager.isEngineMuted(p.getUniqueId())) continue;
            p.playSound(loc, clip.soundKey(), cfgAudioCategory, finalVol, finalPitch);
        }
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
                double railSpeed = computeWorldBlocksPerTick(speed, cfgWorldSpeedScale);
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
            double climbDelta = supportTopY - currentY;
            if (climbDelta > 0.6) {
                vehicle.setCurrentSpeedKmh(applyFullBlockClimbScrub(
                        vehicle.getCurrentSpeedKmh(), climbDelta, cfgFullBlockClimbSpeedRetain));
            }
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

    /** Auto-cancels left/right turn signals once steering returns near center after a turn; never cancels hazards. */
    public static boolean shouldAutoCancelTurnSignal(int turnSignal, float steeringAngleDeg, boolean wasTurnEngaged) {
        return (turnSignal == -1 || turnSignal == 1) && wasTurnEngaged && Math.abs(steeringAngleDeg) < 3.0f;
    }

    /** Heavy commercial/utility vehicles emit an audible reverse warning chirp while backing up. */
    public static boolean isHeavyReverseBeepVehicle(String templateId) {
        if (templateId == null) return false;
        return switch (templateId.trim().toLowerCase(Locale.ROOT)) {
            case "cv_box_truck", "cv_dump_truck", "cv_garbage_truck",
                 "cv_city_bus", "cv_tow_truck", "cv_forklift" -> true;
            default -> false;
        };
    }

    /** Packs signed chunk coordinates {@code (cx, cz)} into one primitive {@code long} map key. */
    public static long packChunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    /** Builds a zero-String-allocation per-world spatial chunk index once per physics tick. */
    public static Map<World, Map<Long, List<ActiveVehicle>>> buildFastSpatialIndex(Collection<ActiveVehicle> vehicles) {
        Map<World, Map<Long, List<ActiveVehicle>>> index = new HashMap<>();
        if (vehicles == null) return index;
        for (ActiveVehicle av : vehicles) {
            if (av == null || av.isShowroomDisplay() || av.getLocation() == null) continue;
            World w = av.getLocation().getWorld();
            if (w == null) continue;
            int cx = Location.locToBlock(av.getLocation().getX()) >> 4;
            int cz = Location.locToBlock(av.getLocation().getZ()) >> 4;
            long key = packChunkKey(cx, cz);
            index.computeIfAbsent(w, k -> new HashMap<>())
                    .computeIfAbsent(key, k -> new ArrayList<>(4))
                    .add(av);
        }
        return index;
    }

    /** Builds a lightweight per-chunk spatial index for O(1)-neighbor car-vs-car collision checks. */
    public static Map<String, List<ActiveVehicle>> buildSpatialChunkIndex(Collection<ActiveVehicle> vehicles) {
        Map<String, List<ActiveVehicle>> index = new HashMap<>();
        if (vehicles == null) return index;
        for (ActiveVehicle av : vehicles) {
            if (av == null || av.isShowroomDisplay() || av.getLocation() == null || av.getLocation().getWorld() == null) continue;
            int cx = Location.locToBlock(av.getLocation().getX()) >> 4;
            int cz = Location.locToBlock(av.getLocation().getZ()) >> 4;
            String key = av.getLocation().getWorld().getName() + ":" + cx + ":" + cz;
            index.computeIfAbsent(key, k -> new ArrayList<>()).add(av);
        }
        return index;
    }

    /** Returns all indexed vehicles inside the 3x3 chunk neighborhood around {@code (cx, cz)}. */
    public static List<ActiveVehicle> queryNearbyChunkVehicles(
            Map<String, List<ActiveVehicle>> index,
            String worldName,
            int cx,
            int cz
    ) {
        if (index == null || index.isEmpty() || worldName == null) return List.of();
        List<ActiveVehicle> out = new ArrayList<>();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                List<ActiveVehicle> bucket = index.get(worldName + ":" + (cx + dx) + ":" + (cz + dz));
                if (bucket != null) out.addAll(bucket);
            }
        }
        return out;
    }

    /**
     * Generates local collision probe offsets {@code [sideX, y, forwardZ, isRoof]} for aircraft wall and ceiling checks.
     */
    public static List<double[]> computeAircraftProbeOffsets(
            double halfWidth,
            double halfLength,
            double bodyHeight,
            boolean movingForward,
            boolean climbing
    ) {
        return AirMovement.computeAircraftProbeOffsets(halfWidth, halfLength, bodyHeight, movingForward, climbing);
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
        return cfgMonorailGuidewayBlock != null && !cfgMonorailGuidewayBlock.isBlank()
                && mat.name().equalsIgnoreCase(cfgMonorailGuidewayBlock.trim());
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
            return cfgWaterSinkGravity;
        }
        if (!belowBlock.getType().isSolid()) {
            return -0.24;
        }
        return 0.0;
    }

    private static double applyRollingResistance(double speed) {
        double abs = Math.abs(speed);
        // Realistic rolling + aerodynamic quadratic drag so highway cars coast smoothly
        double drag = 0.32 + abs * 0.010 + (abs * abs) * 0.00004;
        if (abs <= drag) return 0.0;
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

    public static double computeWorldBlocksPerTick(double speedKmh, double worldSpeedScale) {
        return speedKmh * KMH_TO_BLOCKS_PER_TICK * worldSpeedScale;
    }

    public static double computeFuelBurnPerTick(double fuelUsageRate, double speedKmh, double maxSpeedKmh, double fuelMult) {
        return (fuelUsageRate * 0.00035 * fuelMult) * (0.35 + Math.abs(speedKmh) / Math.max(40.0, maxSpeedKmh));
    }

    public static double applyFullBlockClimbScrub(double speedKmh, double climbDeltaY, double retainFactor) {
        return climbDeltaY > 0.6 ? speedKmh * retainFactor : speedKmh;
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
            owned.applyComponentCrashDamage(
                    event.getVehicleDamage(), vehicle.getTemplate().stats().maxHealth(),
                    cfgCrashWeightBody, cfgCrashWeightEngine, cfgCrashWeightTires, cfgCrashWeightBattery);
            owned.syncOverallHealth(
                    vehicle.getTemplate().stats().maxHealth(),
                    cfgHpWeightEngine, cfgHpWeightBody, cfgHpWeightTires, cfgHpWeightBattery);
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
                    healthBridge.triggerCrashTrauma(occupant, impactSpeedKmh, true, cfgTraumaThreshold, cfgTraumaChance, false, cfgTraumaCooldownSeconds);
                }
            }
        }

        if (hitEntity instanceof LivingEntity living && (!cfgPedestrianPlayersOnly || hitEntity instanceof Player)) {
            if (living instanceof Player p && (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR)) {
                return;
            }
            if (event.getEntityDamage() > 0.0) {
                living.damage(event.getEntityDamage());
            }
            if (living instanceof Player hitPlayer && healthBridge != null
                    && cfgTraumaEnabled && impactSpeedKmh >= cfgPedestrianTraumaThreshold) {
                healthBridge.triggerCrashTrauma(hitPlayer, impactSpeedKmh, true,
                        cfgPedestrianTraumaThreshold, cfgTraumaChance, true, cfgTraumaCooldownSeconds);
            }
            if (cfgPedestrianKnockback) {
                Vector delta = living.getLocation().toVector().subtract(vehicle.getLocation().toVector());
                delta.setY(0.0);
                if (delta.lengthSquared() < 1e-4) {
                    double yawRad = Math.toRadians(-vehicle.getLocation().getYaw());
                    delta = new Vector(Math.sin(yawRad), 0.0, Math.cos(yawRad));
                }
                Vector dir = delta.normalize().multiply(Math.min(1.1, 0.45 + impactSpeedKmh / 90.0)).setY(0.35);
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
        return DriverHudFormatter.formatDriverHud(
                speedKmh, gear, fuelPct, hpInt, statusBadge,
                cruiseActive, cruiseSpeedKmh, speedZoneLimitKmh, prefs);
    }

    private void sendDriverHud(
            Player driver,
            ActiveVehicle vehicle,
            java.util.Collection<ActiveVehicle> activeVehicles,
            Double speedLimit,
            boolean onSolidGround
    ) {
        var prefs = prefsManager != null
                ? prefsManager.get(driver.getUniqueId())
                : com.cityvehicles.prefs.PlayerPrefsManager.PlayerPrefs.DEFAULT;
        if (prefs.hudMode() == com.cityvehicles.prefs.PlayerPrefsManager.HudMode.OFF) {
            return;
        }

        OwnedVehicle owned = vehicle.getOwnedVehicle();
        VehicleTemplate template = vehicle.getTemplate();

        String gear = vehicle.getGearDisplay();
        double maxFuel = Math.max(1.0, owned.getEffectiveFuelTankLiters(template));
        int fuelPct = (int) Math.round((owned.getCurrentFuel() / maxFuel) * 100.0);
        int hpInt = (int) Math.round(owned.getCurrentHealth());

        // Collect status badges in strict priority order (capped to 2 by DriverHudFormatter)
        List<String> badges = new ArrayList<>();
        if (owned.isWheelClamped()) {
            badges.add("<red>[CLAMPED]</red>");
        }
        if (!template.isHumanPowered() && owned.getEngineHealth() <= 0.1) {
            badges.add("<dark_red>[ENGINE DEAD]</dark_red>");
        }
        if (!template.isHumanPowered() && owned.getBatteryHealth() <= 0.1) {
            badges.add("<dark_red>[DEAD BATTERY]</dark_red>");
        }
        if (owned.getBodyHealth() <= 0.1) {
            badges.add("<dark_red>[TOTALED]</dark_red>");
        }
        if (owned.getTireHealth() <= 0.1) {
            badges.add("<red>[FLAT TIRE]</red>");
        }
        if (vehicle.isWaterStalled()) {
            badges.add("<red>[STALLED]</red>");
        }
        if (cfgIgnitionEnabled && !vehicle.isEngineOn()) {
            badges.add("<red>[ENGINE OFF]</red>");
        }
        if (!template.isHumanPowered() && owned.getEngineHealth() > 0.1 && owned.getEngineHealth() < 35.0) {
            badges.add("<gold>[CHECK ENGINE]</gold>");
        }
        if (owned.getBodyHealth() > 0.1 && owned.getBodyHealth() < 30.0) {
            badges.add("<gold>[BODY DAMAGED]</gold>");
        }
        if (!template.isHumanPowered() && owned.getBatteryHealth() > 0.1 && owned.getBatteryHealth() < 20.0) {
            badges.add("<yellow>[LOW BATTERY]</yellow>");
        }
        if (vehicle.getTowedVehicleUuid() != null) {
            badges.add(template.isFlatbedCarrier()
                    ? (vehicle.getTowLoadProgress() < 0.99f ? "<gold>[WINCH]</gold>" : "<green>[LOADED]</green>")
                    : "<green>[TOWING]</green>");
        }
        if (owned.isSirensEnabled()) {
            badges.add("<aqua>[SIREN]</aqua>");
        }
        if (vehicle.isTestDrive()) {
            long remSec = Math.max(0L, (vehicle.getTestDriveExpiresAtMs() - System.currentTimeMillis() + 999L) / 1000L);
            badges.add("<light_purple>[TEST " + remSec + "s]</light_purple>");
        }
        if (vehicle.isHandbrakeActive()) {
            badges.add("<gold>[DRIFT]</gold>");
        }
        if (vehicle.isBraking()) {
            badges.add("<red>[BRAKE]</red>");
        }
        if (transferManager != null && transferManager.getActiveForVehicle(vehicle.getVehicleUuid()).isPresent()) {
            badges.add("<aqua>[RENTAL]</aqua>");
        }

        String cappedBadges = DriverHudFormatter.capStatusBadges(badges, DriverHudFormatter.MAX_STATUS_BADGES);
        String statusBadge = cappedBadges.isEmpty() ? "" : " " + cappedBadges;

        String hud = DriverHudFormatter.formatDriverHud(
                vehicle.getCurrentSpeedKmh(), gear, fuelPct, hpInt, statusBadge,
                vehicle.isCruiseActive(), vehicle.getCruiseSpeedKmh(), speedLimit, prefs,
                template.category(), vehicle.getLocation().getY(), cfgMaxAltitudeY,
                template.stats().liftoffSpeedKmh(), onSolidGround,
                template.isHumanPowered(), template.isElectric()
        );
        if (hud.isEmpty()) {
            return;
        }
        int sig = vehicle.getTurnSignal();
        if (sig == -1) hud = "<yellow>◀</yellow> " + hud;
        else if (sig == 1) hud = hud + " <yellow>▶</yellow>";
        else if (sig == 2) hud = "<gold>⚠</gold> " + hud;
        if (enforcementManager != null && enforcementManager.isRadarEnabled(driver.getUniqueId())
                && "police".equalsIgnoreCase(template.requiredRoleGroup())) {
            var radarOpt = EnforcementManager.scanAheadForRadar(
                    vehicle, activeVehicles, cfgRadarRange, cfgRadarHalfAngle);
            if (radarOpt.isPresent()) {
                var r = radarOpt.get();
                String rSpd = com.cityvehicles.prefs.PlayerPrefsManager.formatSpeed(r.speedKmh(), prefs.speedUnit());
                String color = (speedLimit != null && r.speedKmh() > speedLimit) ? "<red>" : "<green>";
                hud += " <dark_gray>|</dark_gray> <aqua>📡 <white>" + com.cityvehicles.message.MessageService.escape(r.plate())
                        + "</white> " + color + rSpd + (color.equals("<red>") ? "</red>" : "</green>") + "</aqua>";
            } else {
                hud += " <dark_gray>|</dark_gray> <gray>📡 CLEAR</gray>";
            }
        }
        driver.sendActionBar(MM.deserialize(hud));
    }

    /**
     * Pure testable one-shot low-fuel/low-battery warning tier state machine.
     * Returns {@code 0} to reset above 22%, {@code 20} for low warning, {@code 10} for critical warning,
     * or {@code -1} when no state transition should fire.
     */
    public static int evaluateLowFuelWarningTier(int fuelPct, int previousTier) {
        if (fuelPct > 22) {
            return previousTier != 0 ? 0 : -1;
        }
        if (fuelPct <= 10 && previousTier != 10) {
            return 10;
        }
        if (fuelPct <= 20 && previousTier == 0) {
            return 20;
        }
        return -1;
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
        return TowingController.computeTrailerFollowYaw(hitchX, hitchZ, towedX, towedZ, fallbackYaw);
    }

    public static double computePlaneVerticalDelta(
            boolean driverActive,
            boolean jump,
            boolean descend,
            boolean onGround,
            double speedKmh,
            double liftoffSpeedKmh
    ) {
        return AirMovement.computePlaneVerticalDelta(driverActive, jump, descend, onGround, speedKmh, liftoffSpeedKmh);
    }

    public static double computeBoatTargetY(double currentY, double waterSurfaceY, long tick) {
        return MarineMovement.computeBoatTargetY(currentY, waterSurfaceY, tick);
    }

    private static Double findWaterSurfaceY(Location loc) {
        return MarineMovement.findWaterSurfaceY(loc);
    }
}
