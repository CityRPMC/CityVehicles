package com.cityvehicles.model;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.util.Transformation;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Runtime state of a spawned vehicle in the world, including physics state, 5-speed gearbox,
 * audio loop timers, and transient Display/Interaction/ModelEngine bindings.
 */
public class ActiveVehicle {
    private final OwnedVehicle ownedVehicle;
    private VehicleTemplate template;
    private Location location;

    // Physics & Gearbox state
    private double currentSpeedKmh;
    private double prevSpeedKmh;
    private double verticalVelocity;
    private int currentGear = 1; // -1 = Reverse, 0 = Neutral, 1..5 = Forward gears
    private float steeringAngleDeg;
    private float wheelSpinAngleDeg;
    private float bodyRollDeg;
    private float bodyPitchDeg;
    private float slipAngleDeg;
    private double cruiseSpeedKmh;
    private boolean handbrakeActive;
    private boolean waterStalled;
    private boolean engineOnFire;

    // Articulation & Functional Bone state
    private boolean doorsOpen;
    private boolean hoodOpen;
    private boolean trunkOpen;
    private float turretYawDeg;
    private float turretPitchDeg;
    private float rotorSpinDeg;
    private float rotorRpm;
    private float doorOpenProgress;
    private boolean lastSirenFlashPhase;
    private boolean lastSirensLit;
    private boolean lastRoofSignLit;
    private boolean lastHeadlightsLit;
    private boolean lastBrakelightsLit;
    private Transformation lastBedrockFallbackTransform;
    private float drillSpinDeg;
    private float forkliftHeightOffset;
    private int sirenTickCounter;
    private SirenMode sirenMode = SirenMode.OFF;

    // Transit Route & Ambient Traffic state (Phases 4 & 5)
    private String activeRouteId;
    private int activeRouteSegment;
    private double routeSegmentT;
    private long stationDwellUntilTick;
    private boolean autonomousTransit;
    private boolean ambientTraffic;

    // Audio & Weapon cooldown state (in server ticks)
    private long tickCounter;
    private String activeSoundPhase;
    private long soundPhaseUntilTick;
    private long hornReadyTick;
    private long turretReadyTick;

    // Transient Bukkit Entity UUIDs (all spawned with setPersistent(false))
    private UUID rootInteractionUuid;
    private final List<UUID> bodyHitboxUuids = new CopyOnWriteArrayList<>();
    private UUID modelCarrierUuid;
    private UUID bedrockFallbackUuid;
    private UUID plateDisplayUuid;
    private UUID clampDisplayUuid;
    private Object externalModelHandle;
    private final Map<String, UUID> partDisplayUuids = new ConcurrentHashMap<>();
    private final Map<String, Transformation> lastPartTransformations = new ConcurrentHashMap<>();
    private final Map<Integer, UUID> seatMountUuids = new ConcurrentHashMap<>();
    private final Map<Integer, UUID> seatedPlayers = new ConcurrentHashMap<>();
    private final Map<String, UUID> zoneHitboxUuids = new ConcurrentHashMap<>();
    private final Set<Integer> lockedSeats = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Set<UUID>> escortedPrisoners = new ConcurrentHashMap<>();

    // Hot-path cached Entity references (eliminates per-tick Bukkit.getEntity(UUID) global lookups)
    private Entity cachedRootInteraction;
    private Entity cachedModelCarrier;
    private Entity cachedBedrockFallback;
    private Entity cachedPlateDisplay;
    private Entity cachedClampDisplay;
    private final Map<String, Entity> cachedPartDisplays = new ConcurrentHashMap<>();
    private final Map<Integer, Entity> cachedSeatMounts = new ConcurrentHashMap<>();
    private final Map<UUID, Entity> cachedBodyHitboxes = new ConcurrentHashMap<>();
    private final Map<String, Entity> cachedZoneHitboxes = new ConcurrentHashMap<>();

    // Stationary sleep-culling snapshot (skips all transforms/packets when parked & idle)
    private boolean renderDirty = true;
    private Location lastRenderedLocation;
    private float lastRenderedPitchDeg = Float.NaN;
    private float lastRenderedRollDeg = Float.NaN;
    private float lastRenderedSlipDeg = Float.NaN;
    private float lastRenderedSteerDeg = Float.NaN;
    private float lastRenderedWheelSpinDeg = Float.NaN;
    private float lastRenderedRotorSpinDeg = Float.NaN;
    private float lastRenderedTurretYawDeg = Float.NaN;

    // Towing, animations, signals, test drive & Showroom state
    private UUID towedVehicleUuid;
    private UUID towingVehicleUuid;
    private float towedYaw;
    private boolean hasTowedYaw;
    private float towLoadProgress;
    private boolean towUnloading;
    private boolean dumpBedRaised;
    private float dumpBedProgress;
    private boolean braking;
    private int turnSignal; // -1 left, 0 off, +1 right, 2 hazard
    private boolean signalTurnEngaged;
    private boolean testDrive;
    private UUID testDriveOwnerUuid;
    private long testDriveExpiresAtMs;
    private Location testDriveOrigin;
    private boolean engineOn = true;
    private long lastAlarmMs;
    private long lastVehicleCollisionMs;
    private long lastOccupiedAtMs = System.currentTimeMillis();
    private int lastLowFuelWarningTier;
    private boolean showroomDisplay;
    private double showroomPrice;
    private Inventory trunkInventory;

    // Cached WorldGuard speed-zone lookup (avoids duplicate region queries per tick)
    private String cachedZoneWorld;
    private int cachedZoneBlockX = Integer.MIN_VALUE;
    private int cachedZoneBlockZ = Integer.MIN_VALUE;
    private long cachedZoneTick = Long.MIN_VALUE;
    private Double cachedZoneLimitKmh;

    public ActiveVehicle(OwnedVehicle ownedVehicle, VehicleTemplate template, Location spawnLocation) {
        this.ownedVehicle = ownedVehicle;
        this.template = template;
        this.location = spawnLocation.clone();
        this.sirenMode = ownedVehicle.isSirensEnabled() && template.isEmergencyVehicle()
                ? SirenMode.LIGHTS
                : SirenMode.OFF;
        if ((template.hasTrunk() || hasNonEmptyItems(ownedVehicle.getTrunkContents())) && Bukkit.getServer() != null) {
            int size = computeEffectiveTrunkSize(template.trunkSlots(), ownedVehicle.getTrunkContents());
            if (size > 0) {
                TrunkInventoryHolder holder = new TrunkInventoryHolder(ownedVehicle.getVehicleUuid());
                this.trunkInventory = Bukkit.createInventory(holder, size,
                        Component.text("Trunk: " + (ownedVehicle.getCustomName() != null ? ownedVehicle.getCustomName() : template.displayName())));
                holder.setInventory(this.trunkInventory);
                if (ownedVehicle.getTrunkContents() != null) {
                    var contents = ownedVehicle.getTrunkContents();
                    for (int i = 0; i < Math.min(size, contents.length); i++) {
                        this.trunkInventory.setItem(i, contents[i] != null ? contents[i].clone() : null);
                    }
                }
            }
        }
    }

    private static boolean hasNonEmptyItems(org.bukkit.inventory.ItemStack[] items) {
        if (items == null) return false;
        for (org.bukkit.inventory.ItemStack it : items) {
            if (it != null && !it.getType().isAir()) return true;
        }
        return false;
    }

    /**
     * Computes a safe Minecraft chest inventory size (0 or multiple of 9 in 9..54) that honors the
     * class-scaled {@code templateTrunkSlots} while guaranteeing existing saved items are never truncated.
     */
    public static int computeEffectiveTrunkSize(int templateTrunkSlots, org.bukkit.inventory.ItemStack[] existingContents) {
        int highestOccupied = -1;
        if (existingContents != null) {
            for (int i = existingContents.length - 1; i >= 0; i--) {
                org.bukkit.inventory.ItemStack it = existingContents[i];
                if (it != null && !it.getType().isAir()) {
                    highestOccupied = i;
                    break;
                }
            }
        }
        if (templateTrunkSlots <= 0 && highestOccupied < 0) {
            return 0;
        }
        int baseRounded = templateTrunkSlots > 0 ? ((templateTrunkSlots + 8) / 9) * 9 : 9;
        int minForItems = highestOccupied >= 0 ? ((highestOccupied + 9) / 9) * 9 : 9;
        int size = Math.max(baseRounded, minForItems);
        return Math.max(9, Math.min(54, size));
    }

    public UUID getVehicleUuid() {
        return ownedVehicle.getVehicleUuid();
    }

    public OwnedVehicle getOwnedVehicle() {
        return ownedVehicle;
    }

    public VehicleTemplate getTemplate() {
        return template;
    }

    public void setTemplate(VehicleTemplate template) {
        this.template = template;
    }

    public Location getLocation() {
        return location.clone();
    }

    public void setLocation(Location location) {
        this.location = location.clone();
    }

    public double getCurrentSpeedKmh() {
        return currentSpeedKmh;
    }

    public void setCurrentSpeedKmh(double currentSpeedKmh) {
        this.currentSpeedKmh = currentSpeedKmh;
    }

    public double getPrevSpeedKmh() {
        return prevSpeedKmh;
    }

    public void setPrevSpeedKmh(double prevSpeedKmh) {
        this.prevSpeedKmh = prevSpeedKmh;
    }

    public double getVerticalVelocity() {
        return verticalVelocity;
    }

    public void setVerticalVelocity(double verticalVelocity) {
        this.verticalVelocity = verticalVelocity;
    }

    public int getCurrentGear() {
        return currentGear;
    }

    public void setCurrentGear(int currentGear) {
        this.currentGear = Math.max(-1, Math.min(5, currentGear));
    }

    public String getGearDisplay() {
        return switch (currentGear) {
            case -1 -> "R";
            case 0 -> "N";
            default -> String.valueOf(currentGear);
        };
    }

    public float getSteeringAngleDeg() {
        return steeringAngleDeg;
    }

    public void setSteeringAngleDeg(float steeringAngleDeg) {
        this.steeringAngleDeg = Math.max(-38f, Math.min(38f, steeringAngleDeg));
    }

    public float getWheelSpinAngleDeg() {
        return wheelSpinAngleDeg;
    }

    public void setWheelSpinAngleDeg(float wheelSpinAngleDeg) {
        this.wheelSpinAngleDeg = wheelSpinAngleDeg % 360f;
    }

    public float getBodyRollDeg() {
        return bodyRollDeg;
    }

    public void setBodyRollDeg(float bodyRollDeg) {
        this.bodyRollDeg = bodyRollDeg;
    }

    public float getBodyPitchDeg() {
        return bodyPitchDeg;
    }

    public void setBodyPitchDeg(float bodyPitchDeg) {
        this.bodyPitchDeg = bodyPitchDeg;
    }

    public float getSlipAngleDeg() {
        return slipAngleDeg;
    }

    public void setSlipAngleDeg(float slipAngleDeg) {
        this.slipAngleDeg = slipAngleDeg;
    }

    public double getCruiseSpeedKmh() {
        return cruiseSpeedKmh;
    }

    public void setCruiseSpeedKmh(double cruiseSpeedKmh) {
        this.cruiseSpeedKmh = (Double.isFinite(cruiseSpeedKmh) && cruiseSpeedKmh > 0.0) ? cruiseSpeedKmh : 0.0;
    }

    public boolean isCruiseActive() {
        return cruiseSpeedKmh > 0.0;
    }

    public void clearCruiseControl() {
        this.cruiseSpeedKmh = 0.0;
    }

    public boolean isHandbrakeActive() {
        return handbrakeActive;
    }

    public void setHandbrakeActive(boolean handbrakeActive) {
        this.handbrakeActive = handbrakeActive;
    }

    public boolean isWaterStalled() {
        return waterStalled;
    }

    public void setWaterStalled(boolean waterStalled) {
        this.waterStalled = waterStalled;
    }

    public boolean isEngineOnFire() {
        return engineOnFire;
    }

    public void setEngineOnFire(boolean engineOnFire) {
        this.engineOnFire = engineOnFire;
    }

    public boolean isDoorsOpen() {
        return doorsOpen;
    }

    public void setDoorsOpen(boolean doorsOpen) {
        this.doorsOpen = doorsOpen;
        this.renderDirty = true;
    }

    public boolean isHoodOpen() {
        return hoodOpen;
    }

    public void setHoodOpen(boolean hoodOpen) {
        this.hoodOpen = hoodOpen;
    }

    public boolean isTrunkOpen() {
        return trunkOpen;
    }

    public void setTrunkOpen(boolean trunkOpen) {
        this.trunkOpen = trunkOpen;
    }

    public float getTurretYawDeg() {
        return turretYawDeg;
    }

    public void setTurretYawDeg(float turretYawDeg) {
        this.turretYawDeg = turretYawDeg % 360f;
    }

    public float getTurretPitchDeg() {
        return turretPitchDeg;
    }

    public void setTurretPitchDeg(float turretPitchDeg) {
        this.turretPitchDeg = Math.max(-25f, Math.min(45f, turretPitchDeg));
    }

    public float getRotorSpinDeg() {
        return rotorSpinDeg;
    }

    public void setRotorSpinDeg(float rotorSpinDeg) {
        this.rotorSpinDeg = rotorSpinDeg % 360f;
    }

    public float getRotorRpm() {
        return rotorRpm;
    }

    public void setRotorRpm(float rotorRpm) {
        this.rotorRpm = Math.max(0f, Math.min(1f, rotorRpm));
    }

    public float getDoorOpenProgress() {
        return doorOpenProgress;
    }

    public void setDoorOpenProgress(float doorOpenProgress) {
        this.doorOpenProgress = Math.max(0f, Math.min(1f, doorOpenProgress));
    }

    public boolean isLastSirenFlashPhase() {
        return lastSirenFlashPhase;
    }

    public void setLastSirenFlashPhase(boolean lastSirenFlashPhase) {
        this.lastSirenFlashPhase = lastSirenFlashPhase;
    }

    public boolean isLastSirensLit() {
        return lastSirensLit;
    }

    public void setLastSirensLit(boolean lastSirensLit) {
        this.lastSirensLit = lastSirensLit;
    }

    public boolean isLastRoofSignLit() {
        return lastRoofSignLit;
    }

    public void setLastRoofSignLit(boolean lastRoofSignLit) {
        this.lastRoofSignLit = lastRoofSignLit;
    }

    public String getActiveRouteId() {
        return activeRouteId;
    }

    public void setActiveRouteId(String activeRouteId) {
        this.activeRouteId = activeRouteId;
    }

    public int getActiveRouteSegment() {
        return activeRouteSegment;
    }

    public void setActiveRouteSegment(int activeRouteSegment) {
        this.activeRouteSegment = activeRouteSegment;
    }

    public double getRouteSegmentT() {
        return routeSegmentT;
    }

    public void setRouteSegmentT(double routeSegmentT) {
        this.routeSegmentT = routeSegmentT;
    }

    public long getStationDwellUntilTick() {
        return stationDwellUntilTick;
    }

    public void setStationDwellUntilTick(long stationDwellUntilTick) {
        this.stationDwellUntilTick = stationDwellUntilTick;
    }

    public boolean isAutonomousTransit() {
        return autonomousTransit;
    }

    public void setAutonomousTransit(boolean autonomousTransit) {
        this.autonomousTransit = autonomousTransit;
        this.renderDirty = true;
    }

    public boolean isAmbientTraffic() {
        return ambientTraffic;
    }

    public void setAmbientTraffic(boolean ambientTraffic) {
        this.ambientTraffic = ambientTraffic;
        this.renderDirty = true;
    }

    /** Advances rotor RPM smoothly toward running or stopped; returns true while still spinning. */
    public boolean stepRotorRpm(boolean engineRunning) {
        float target = engineRunning ? 1f : 0f;
        float rate = engineRunning ? 0.04f : 0.025f;
        if (rotorRpm < target) {
            rotorRpm = Math.min(target, rotorRpm + rate);
        } else if (rotorRpm > target) {
            rotorRpm = Math.max(target, rotorRpm - rate);
        }
        if (rotorRpm > 0.005f) {
            rotorSpinDeg = (rotorSpinDeg + rotorRpm * 28f) % 360f;
            return true;
        }
        rotorRpm = 0f;
        return false;
    }

    /** Slides doors smoothly toward open/closed target; returns true while animating. */
    public boolean stepDoorSlide() {
        float target = doorsOpen ? 1f : 0f;
        float diff = target - doorOpenProgress;
        if (Math.abs(diff) <= 0.01f) {
            doorOpenProgress = target;
            return false;
        }
        doorOpenProgress = Math.max(0f, Math.min(1f, doorOpenProgress + Math.signum(diff) * 0.12f));
        return true;
    }

    /** Advances flatbed winch animation (1.5s = 30 ticks). Returns true while moving. */
    public boolean stepTowLoad() {
        float target = towUnloading ? 0f : 1f;
        float diff = target - towLoadProgress;
        if (Math.abs(diff) <= 0.01f) {
            towLoadProgress = target;
            return false;
        }
        towLoadProgress = Math.max(0f, Math.min(1f, towLoadProgress + Math.signum(diff) * (1f / 30f)));
        renderDirty = true;
        return true;
    }

    /** Smoothly raises/lowers articulated dump bed (0 = flat, 1 = 38 deg raised). Returns true while animating. */
    public boolean stepDumpBed() {
        float target = dumpBedRaised ? 1f : 0f;
        float diff = target - dumpBedProgress;
        if (Math.abs(diff) <= 0.01f) {
            dumpBedProgress = target;
            return false;
        }
        dumpBedProgress = Math.max(0f, Math.min(1f, dumpBedProgress + Math.signum(diff) * 0.05f));
        renderDirty = true;
        return true;
    }

    public boolean needsAnimationTick() {
        float doorTarget = doorsOpen ? 1f : 0f;
        float dumpTarget = dumpBedRaised ? 1f : 0f;
        float towTarget = towUnloading ? 0f : 1f;
        return rotorRpm > 0.005f
                || Math.abs(doorOpenProgress - doorTarget) > 0.005f
                || Math.abs(dumpBedProgress - dumpTarget) > 0.005f
                || (towedVehicleUuid != null && Math.abs(towLoadProgress - towTarget) > 0.005f)
                || ownedVehicle.isSirensEnabled()
                || turnSignal != 0
                || testDrive
                || autonomousTransit
                || ambientTraffic;
    }

    /**
     * Returns true when only cosmetic light/blinker states (sirens or turn signals) are keeping
     * {@link #needsAnimationTick()} active — allowing empty parked vehicles to sleep when no player is nearby.
     */
    public boolean hasCosmeticOnlyAnimation() {
        float doorTarget = doorsOpen ? 1f : 0f;
        float dumpTarget = dumpBedRaised ? 1f : 0f;
        float towTarget = towUnloading ? 0f : 1f;
        boolean coreAnim = rotorRpm > 0.005f
                || Math.abs(doorOpenProgress - doorTarget) > 0.005f
                || Math.abs(dumpBedProgress - dumpTarget) > 0.005f
                || (towedVehicleUuid != null && Math.abs(towLoadProgress - towTarget) > 0.005f)
                || testDrive
                || autonomousTransit
                || ambientTraffic;
        return !coreAnim && (ownedVehicle.isSirensEnabled() || turnSignal != 0);
    }

    /**
     * Returns the cached WorldGuard speed-zone limit (in km/h) for the vehicle's current block column,
     * refreshing only when the vehicle crosses into a new block cell or 20 ticks have elapsed.
     */
    public Double getOrComputeSpeedZoneLimit(
            com.cityvehicles.integration.WorldGuardBridge wg,
            org.bukkit.World world,
            int blockX,
            int blockZ,
            long tick
    ) {
        if (wg == null || world == null) {
            return null;
        }
        String worldName = world.getName();
        if (worldName.equals(cachedZoneWorld)
                && blockX == cachedZoneBlockX
                && blockZ == cachedZoneBlockZ
                && cachedZoneTick != Long.MIN_VALUE
                && (tick - cachedZoneTick) < 20L) {
            return cachedZoneLimitKmh;
        }
        var zoneOpt = wg.findSpeedZone(worldName, blockX, blockZ);
        cachedZoneWorld = worldName;
        cachedZoneBlockX = blockX;
        cachedZoneBlockZ = blockZ;
        cachedZoneTick = tick;
        cachedZoneLimitKmh = zoneOpt.map(com.cityvehicles.integration.WorldGuardBridge.SpeedZone::limitKmh).orElse(null);
        return cachedZoneLimitKmh;
    }

    public float getDrillSpinDeg() {
        return drillSpinDeg;
    }

    public void setDrillSpinDeg(float drillSpinDeg) {
        this.drillSpinDeg = drillSpinDeg % 360f;
    }

    public float getForkliftHeightOffset() {
        return forkliftHeightOffset;
    }

    public void setForkliftHeightOffset(float forkliftHeightOffset) {
        this.forkliftHeightOffset = Math.max(0f, Math.min(2.5f, forkliftHeightOffset));
    }

    public int incrementAndGetSirenTick() {
        return ++sirenTickCounter;
    }

    public long incrementAndGetTick() {
        return ++tickCounter;
    }

    public long getTickCounter() {
        return tickCounter;
    }

    public String getActiveSoundPhase() {
        return activeSoundPhase;
    }

    public void setActiveSoundPhase(String activeSoundPhase, long untilTick) {
        this.activeSoundPhase = activeSoundPhase;
        this.soundPhaseUntilTick = untilTick;
    }

    public long getSoundPhaseUntilTick() {
        return soundPhaseUntilTick;
    }

    public long getHornReadyTick() {
        return hornReadyTick;
    }

    public void setHornReadyTick(long hornReadyTick) {
        this.hornReadyTick = hornReadyTick;
    }

    public long getTurretReadyTick() {
        return turretReadyTick;
    }

    public void setTurretReadyTick(long turretReadyTick) {
        this.turretReadyTick = turretReadyTick;
    }

    public UUID getRootInteractionUuid() {
        return rootInteractionUuid;
    }

    public void setRootInteractionUuid(UUID rootInteractionUuid) {
        this.rootInteractionUuid = rootInteractionUuid;
        this.cachedRootInteraction = null;
        this.renderDirty = true;
    }

    public Entity getCachedRootInteraction() {
        return cachedRootInteraction;
    }

    public void setCachedRootInteraction(Entity cachedRootInteraction) {
        this.cachedRootInteraction = cachedRootInteraction;
    }

    public List<UUID> getBodyHitboxUuids() {
        return bodyHitboxUuids;
    }

    public Map<UUID, Entity> getCachedBodyHitboxes() {
        return cachedBodyHitboxes;
    }

    public UUID getModelCarrierUuid() {
        return modelCarrierUuid;
    }

    public void setModelCarrierUuid(UUID modelCarrierUuid) {
        this.modelCarrierUuid = modelCarrierUuid;
        this.cachedModelCarrier = null;
        this.renderDirty = true;
    }

    public Entity getCachedModelCarrier() {
        return cachedModelCarrier;
    }

    public void setCachedModelCarrier(Entity cachedModelCarrier) {
        this.cachedModelCarrier = cachedModelCarrier;
    }

    public Object getExternalModelHandle() {
        return externalModelHandle;
    }

    public void setExternalModelHandle(Object externalModelHandle) {
        this.externalModelHandle = externalModelHandle;
        this.renderDirty = true;
    }

    public Map<String, UUID> getPartDisplayUuids() {
        return partDisplayUuids;
    }

    public Map<String, Entity> getCachedPartDisplays() {
        return cachedPartDisplays;
    }

    public Map<String, Transformation> getLastPartTransformations() {
        return lastPartTransformations;
    }

    public Map<Integer, UUID> getSeatMountUuids() {
        return seatMountUuids;
    }

    public Map<Integer, Entity> getCachedSeatMounts() {
        return cachedSeatMounts;
    }

    public Map<Integer, UUID> getSeatedPlayers() {
        return seatedPlayers;
    }

    public Map<String, UUID> getZoneHitboxUuids() {
        return zoneHitboxUuids;
    }

    public Map<String, Entity> getCachedZoneHitboxes() {
        return cachedZoneHitboxes;
    }

    public boolean isRenderDirty() {
        return renderDirty;
    }

    public void markRenderDirty() {
        this.renderDirty = true;
    }

    /** Returns true if position/orientation/articulation changed since last rendered frame. */
    public boolean canSleepRender(Location currentLoc) {
        if (renderDirty || lastRenderedLocation == null) return false;
        if (getDriverUuid() != null || Math.abs(currentSpeedKmh) > 0.001) return false;
        if (needsAnimationTick()) return false;
        if (lastRenderedLocation.getWorld() != currentLoc.getWorld()) return false;
        double dx = lastRenderedLocation.getX() - currentLoc.getX();
        double dy = lastRenderedLocation.getY() - currentLoc.getY();
        double dz = lastRenderedLocation.getZ() - currentLoc.getZ();
        if (dx * dx + dy * dy + dz * dz > 1e-6) return false;
        if (Math.abs(lastRenderedLocation.getYaw() - currentLoc.getYaw()) > 0.05f) return false;
        return Float.compare(lastRenderedPitchDeg, bodyPitchDeg) == 0
                && Float.compare(lastRenderedRollDeg, bodyRollDeg) == 0
                && Float.compare(lastRenderedSlipDeg, slipAngleDeg) == 0
                && Float.compare(lastRenderedSteerDeg, steeringAngleDeg) == 0
                && Float.compare(lastRenderedWheelSpinDeg, wheelSpinAngleDeg) == 0
                && Float.compare(lastRenderedRotorSpinDeg, rotorSpinDeg) == 0
                && Float.compare(lastRenderedTurretYawDeg, turretYawDeg) == 0;
    }

    public void snapshotRenderedState(Location loc) {
        if (lastRenderedLocation == null) {
            lastRenderedLocation = loc.clone();
        } else {
            lastRenderedLocation.setWorld(loc.getWorld());
            lastRenderedLocation.setX(loc.getX());
            lastRenderedLocation.setY(loc.getY());
            lastRenderedLocation.setZ(loc.getZ());
            lastRenderedLocation.setYaw(loc.getYaw());
            lastRenderedLocation.setPitch(loc.getPitch());
        }
        lastRenderedPitchDeg = bodyPitchDeg;
        lastRenderedRollDeg = bodyRollDeg;
        lastRenderedSlipDeg = slipAngleDeg;
        lastRenderedSteerDeg = steeringAngleDeg;
        lastRenderedWheelSpinDeg = wheelSpinAngleDeg;
        lastRenderedRotorSpinDeg = rotorSpinDeg;
        lastRenderedTurretYawDeg = turretYawDeg;
        renderDirty = false;
    }

    public Set<Integer> getLockedSeats() {
        return lockedSeats;
    }

    public boolean isSeatLocked(int seatIndex) {
        return lockedSeats.contains(seatIndex);
    }

    public void setSeatLocked(int seatIndex, boolean locked) {
        if (locked) {
            lockedSeats.add(seatIndex);
        } else {
            lockedSeats.remove(seatIndex);
        }
    }

    /**
     * Finds the active driver UUID by checking {@link SeatSpec#driver()} across all seats in order.
     */
    public UUID getDriverUuid() {
        for (SeatSpec seat : template.seats()) {
            if (seat.driver()) {
                UUID occupant = seatedPlayers.get(seat.index());
                if (occupant != null) {
                    return occupant;
                }
            }
        }
        return null;
    }

    public Player getDriver() {
        UUID driverUuid = getDriverUuid();
        return driverUuid != null ? Bukkit.getPlayer(driverUuid) : null;
    }

    /**
     * Finds the player operating a turret seat (or falls back to the driver if the tank has no separate gunner seat).
     */
    public Player getTurretGunner() {
        for (SeatSpec seat : template.seats()) {
            if (seat.isTurretGunner()) {
                UUID occ = seatedPlayers.get(seat.index());
                if (occ != null) {
                    Player p = Bukkit.getPlayer(occ);
                    if (p != null) return p;
                }
            }
        }
        return getDriver();
    }

    public UUID getTowedVehicleUuid() {
        return towedVehicleUuid;
    }

    public void setTowedVehicleUuid(UUID towedVehicleUuid) {
        this.towedVehicleUuid = towedVehicleUuid;
    }

    public UUID getTowingVehicleUuid() {
        return towingVehicleUuid;
    }

    public void setTowingVehicleUuid(UUID towingVehicleUuid) {
        this.towingVehicleUuid = towingVehicleUuid;
    }

    public float getTowLoadProgress() {
        return towLoadProgress;
    }

    public void setTowLoadProgress(float towLoadProgress) {
        this.towLoadProgress = Math.max(0f, Math.min(1f, towLoadProgress));
        this.renderDirty = true;
    }

    public boolean isTowUnloading() {
        return towUnloading;
    }

    public void setTowUnloading(boolean towUnloading) {
        this.towUnloading = towUnloading;
        this.renderDirty = true;
    }

    public boolean isDumpBedRaised() {
        return dumpBedRaised;
    }

    public void setDumpBedRaised(boolean dumpBedRaised) {
        this.dumpBedRaised = dumpBedRaised;
        this.renderDirty = true;
    }

    public float getDumpBedProgress() {
        return dumpBedProgress;
    }

    public void setDumpBedProgress(float dumpBedProgress) {
        this.dumpBedProgress = Math.max(0f, Math.min(1f, dumpBedProgress));
        this.renderDirty = true;
    }

    public boolean isBraking() {
        return braking;
    }

    public void setBraking(boolean braking) {
        this.braking = braking;
    }

    public int getTurnSignal() {
        return turnSignal;
    }

    public void setTurnSignal(int turnSignal) {
        this.turnSignal = turnSignal;
        this.signalTurnEngaged = false;
    }

    public boolean isSignalTurnEngaged() {
        return signalTurnEngaged;
    }

    public void setSignalTurnEngaged(boolean signalTurnEngaged) {
        this.signalTurnEngaged = signalTurnEngaged;
    }

    public boolean isTestDrive() {
        return testDrive;
    }

    public void configureTestDrive(UUID ownerUuid, long durationMs) {
        this.testDrive = true;
        this.testDriveOwnerUuid = ownerUuid;
        this.testDriveExpiresAtMs = System.currentTimeMillis() + Math.max(1000L, durationMs);
    }

    public UUID getTestDriveOwnerUuid() {
        return testDriveOwnerUuid;
    }

    public long getTestDriveExpiresAtMs() {
        return testDriveExpiresAtMs;
    }

    public boolean isTestDriveExpired(long nowMs) {
        return testDrive && nowMs >= testDriveExpiresAtMs;
    }

    public Location getTestDriveOrigin() {
        return testDriveOrigin != null ? testDriveOrigin.clone() : null;
    }

    public void setTestDriveOrigin(Location testDriveOrigin) {
        this.testDriveOrigin = testDriveOrigin != null ? testDriveOrigin.clone() : null;
    }

    public boolean isEngineOn() {
        return engineOn;
    }

    public void setEngineOn(boolean engineOn) {
        this.engineOn = engineOn;
    }

    public long getLastAlarmMs() {
        return lastAlarmMs;
    }

    public void setLastAlarmMs(long lastAlarmMs) {
        this.lastAlarmMs = lastAlarmMs;
    }

    public int getLastLowFuelWarningTier() {
        return lastLowFuelWarningTier;
    }

    public void setLastLowFuelWarningTier(int lastLowFuelWarningTier) {
        this.lastLowFuelWarningTier = lastLowFuelWarningTier;
    }

    public long getLastVehicleCollisionMs() {
        return lastVehicleCollisionMs;
    }

    public void setLastVehicleCollisionMs(long lastVehicleCollisionMs) {
        this.lastVehicleCollisionMs = lastVehicleCollisionMs;
    }

    public void touchOccupied() {
        this.lastOccupiedAtMs = System.currentTimeMillis();
    }

    public long getLastOccupiedAtMs() {
        return lastOccupiedAtMs;
    }

    public UUID getBedrockFallbackUuid() {
        return bedrockFallbackUuid;
    }

    public void setBedrockFallbackUuid(UUID bedrockFallbackUuid) {
        this.bedrockFallbackUuid = bedrockFallbackUuid;
    }

    public Entity getCachedBedrockFallback() {
        return cachedBedrockFallback;
    }

    public void setCachedBedrockFallback(Entity cachedBedrockFallback) {
        this.cachedBedrockFallback = cachedBedrockFallback;
    }

    public UUID getPlateDisplayUuid() {
        return plateDisplayUuid;
    }

    public void setPlateDisplayUuid(UUID plateDisplayUuid) {
        this.plateDisplayUuid = plateDisplayUuid;
    }

    public Entity getCachedPlateDisplay() {
        return cachedPlateDisplay;
    }

    public void setCachedPlateDisplay(Entity cachedPlateDisplay) {
        this.cachedPlateDisplay = cachedPlateDisplay;
    }

    public UUID getClampDisplayUuid() {
        return clampDisplayUuid;
    }

    public void setClampDisplayUuid(UUID clampDisplayUuid) {
        this.clampDisplayUuid = clampDisplayUuid;
    }

    public Entity getCachedClampDisplay() {
        return cachedClampDisplay;
    }

    public void setCachedClampDisplay(Entity cachedClampDisplay) {
        this.cachedClampDisplay = cachedClampDisplay;
    }

    public void trackEscortedPrisoner(UUID officerUuid, UUID prisonerUuid) {
        if (officerUuid == null || prisonerUuid == null) return;
        escortedPrisoners.computeIfAbsent(officerUuid, k -> ConcurrentHashMap.newKeySet()).add(prisonerUuid);
    }

    public Set<UUID> popEscortedPrisoners(UUID officerUuid) {
        if (officerUuid == null) return Set.of();
        Set<UUID> removed = escortedPrisoners.remove(officerUuid);
        return removed != null ? removed : Set.of();
    }

    public Map<UUID, Set<UUID>> popAllEscortedPrisoners() {
        Map<UUID, Set<UUID>> copy = new java.util.HashMap<>(escortedPrisoners);
        escortedPrisoners.clear();
        return copy;
    }

    public void removeEscortedPrisoner(UUID prisonerUuid) {
        if (prisonerUuid == null) return;
        escortedPrisoners.values().removeIf(set -> {
            set.remove(prisonerUuid);
            return set.isEmpty();
        });
    }

    public float getTowedYaw() {
        return hasTowedYaw ? towedYaw : (location != null ? location.getYaw() : 0f);
    }

    public void setTowedYaw(float towedYaw) {
        this.towedYaw = towedYaw;
        this.hasTowedYaw = true;
    }

    public boolean isLastHeadlightsLit() {
        return lastHeadlightsLit;
    }

    public void setLastHeadlightsLit(boolean lastHeadlightsLit) {
        this.lastHeadlightsLit = lastHeadlightsLit;
    }

    public boolean isLastBrakelightsLit() {
        return lastBrakelightsLit;
    }

    public SirenMode getSirenMode() {
        if (sirenMode == null) return SirenMode.OFF;
        if (!ownedVehicle.isSirensEnabled() && sirenMode != SirenMode.OFF) {
            return SirenMode.OFF;
        }
        return sirenMode;
    }

    public void setSirenMode(SirenMode mode) {
        SirenMode safe = mode != null ? mode : SirenMode.OFF;
        this.sirenMode = safe;
        this.ownedVehicle.setSirensEnabled(safe.hasLightbar());
        markRenderDirty();
    }

    public void setLastBrakelightsLit(boolean lastBrakelightsLit) {
        this.lastBrakelightsLit = lastBrakelightsLit;
    }

    public Transformation getLastBedrockFallbackTransform() {
        return lastBedrockFallbackTransform;
    }

    public void setLastBedrockFallbackTransform(Transformation lastBedrockFallbackTransform) {
        this.lastBedrockFallbackTransform = lastBedrockFallbackTransform;
    }

    public void clearTowedYaw() {
        this.hasTowedYaw = false;
    }

    public boolean hasTowedYaw() {
        return hasTowedYaw;
    }

    public boolean isShowroomDisplay() {
        return showroomDisplay;
    }

    public void setShowroomDisplay(boolean showroomDisplay) {
        this.showroomDisplay = showroomDisplay;
    }

    public double getShowroomPrice() {
        return showroomPrice;
    }

    public void setShowroomPrice(double showroomPrice) {
        this.showroomPrice = showroomPrice;
    }

    public Inventory getTrunkInventory() {
        return trunkInventory;
    }

    public void syncTrunkToOwnedVehicle() {
        if (trunkInventory == null) return;
        org.bukkit.inventory.ItemStack[] raw = trunkInventory.getContents();
        org.bukkit.inventory.ItemStack[] copy = new org.bukkit.inventory.ItemStack[raw.length];
        for (int i = 0; i < raw.length; i++) {
            copy[i] = (raw[i] != null && !raw[i].getType().isAir()) ? raw[i].clone() : null;
        }
        ownedVehicle.setTrunkContents(copy);
    }

    /**
     * Closes all open trunk viewers, snapshots cloned contents into {@link OwnedVehicle}, and clears
     * the live inventory so stale viewers can never duplicate items across despawn/transfer/shutdown.
     */
    public void closeAndSyncTrunk() {
        if (trunkInventory == null) return;
        syncTrunkToOwnedVehicle();
        for (org.bukkit.entity.HumanEntity viewer : new java.util.ArrayList<>(trunkInventory.getViewers())) {
            viewer.closeInventory();
        }
        trunkInventory.clear();
        trunkOpen = false;
    }

    public Collection<UUID> getAllSpawnedEntityUuids() {
        Set<UUID> all = ConcurrentHashMap.newKeySet();
        if (rootInteractionUuid != null) all.add(rootInteractionUuid);
        all.addAll(bodyHitboxUuids);
        if (modelCarrierUuid != null) all.add(modelCarrierUuid);
        if (bedrockFallbackUuid != null) all.add(bedrockFallbackUuid);
        if (plateDisplayUuid != null) all.add(plateDisplayUuid);
        if (clampDisplayUuid != null) all.add(clampDisplayUuid);
        all.addAll(partDisplayUuids.values());
        all.addAll(seatMountUuids.values());
        all.addAll(zoneHitboxUuids.values());
        return Collections.unmodifiableCollection(all);
    }

    public void removeAllEntities() {
        for (UUID uuid : getAllSpawnedEntityUuids()) {
            Entity entity = Bukkit.getEntity(uuid);
            if (entity != null) {
                entity.remove();
            }
        }
        bodyHitboxUuids.clear();
        cachedBodyHitboxes.clear();
        partDisplayUuids.clear();
        cachedPartDisplays.clear();
        lastPartTransformations.clear();
        modelCarrierUuid = null;
        cachedModelCarrier = null;
        bedrockFallbackUuid = null;
        cachedBedrockFallback = null;
        lastBedrockFallbackTransform = null;
        plateDisplayUuid = null;
        cachedPlateDisplay = null;
        clampDisplayUuid = null;
        cachedClampDisplay = null;
        escortedPrisoners.clear();
        rootInteractionUuid = null;
        cachedRootInteraction = null;
        externalModelHandle = null;
        seatMountUuids.clear();
        cachedSeatMounts.clear();
        zoneHitboxUuids.clear();
        cachedZoneHitboxes.clear();
        seatedPlayers.clear();
        lastRenderedLocation = null;
        renderDirty = true;
    }
}
