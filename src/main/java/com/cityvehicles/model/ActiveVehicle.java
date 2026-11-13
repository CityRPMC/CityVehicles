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
    private float drillSpinDeg;
    private float forkliftHeightOffset;
    private int sirenTickCounter;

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
    private Object externalModelHandle;
    private final Map<String, UUID> partDisplayUuids = new ConcurrentHashMap<>();
    private final Map<String, Transformation> lastPartTransformations = new ConcurrentHashMap<>();
    private final Map<Integer, UUID> seatMountUuids = new ConcurrentHashMap<>();
    private final Map<Integer, UUID> seatedPlayers = new ConcurrentHashMap<>();
    private final Map<String, UUID> zoneHitboxUuids = new ConcurrentHashMap<>();
    private final Set<Integer> lockedSeats = ConcurrentHashMap.newKeySet();

    // Towing & Showroom state
    private UUID towedVehicleUuid;
    private UUID towingVehicleUuid;
    private boolean showroomDisplay;
    private double showroomPrice;
    private Inventory trunkInventory;

    public ActiveVehicle(OwnedVehicle ownedVehicle, VehicleTemplate template, Location spawnLocation) {
        this.ownedVehicle = ownedVehicle;
        this.template = template;
        this.location = spawnLocation.clone();
        if (template.hasTrunk()) {
            int size = Math.max(9, Math.min(54, template.trunkSlots()));
            this.trunkInventory = Bukkit.createInventory(null, size,
                    Component.text("Trunk: " + (ownedVehicle.getCustomName() != null ? ownedVehicle.getCustomName() : template.displayName())));
            if (ownedVehicle.getTrunkContents() != null) {
                var contents = ownedVehicle.getTrunkContents();
                for (int i = 0; i < Math.min(size, contents.length); i++) {
                    this.trunkInventory.setItem(i, contents[i]);
                }
            }
        }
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
    }

    public List<UUID> getBodyHitboxUuids() {
        return bodyHitboxUuids;
    }

    public UUID getModelCarrierUuid() {
        return modelCarrierUuid;
    }

    public void setModelCarrierUuid(UUID modelCarrierUuid) {
        this.modelCarrierUuid = modelCarrierUuid;
    }

    public Object getExternalModelHandle() {
        return externalModelHandle;
    }

    public void setExternalModelHandle(Object externalModelHandle) {
        this.externalModelHandle = externalModelHandle;
    }

    public Map<String, UUID> getPartDisplayUuids() {
        return partDisplayUuids;
    }

    public Map<String, Transformation> getLastPartTransformations() {
        return lastPartTransformations;
    }

    public Map<Integer, UUID> getSeatMountUuids() {
        return seatMountUuids;
    }

    public Map<Integer, UUID> getSeatedPlayers() {
        return seatedPlayers;
    }

    public Map<String, UUID> getZoneHitboxUuids() {
        return zoneHitboxUuids;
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
        if (trunkInventory != null) {
            ownedVehicle.setTrunkContents(trunkInventory.getContents());
        }
    }

    public Collection<UUID> getAllSpawnedEntityUuids() {
        Set<UUID> all = ConcurrentHashMap.newKeySet();
        if (rootInteractionUuid != null) all.add(rootInteractionUuid);
        all.addAll(bodyHitboxUuids);
        if (modelCarrierUuid != null) all.add(modelCarrierUuid);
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
        partDisplayUuids.clear();
        lastPartTransformations.clear();
        modelCarrierUuid = null;
        externalModelHandle = null;
        seatMountUuids.clear();
        zoneHitboxUuids.clear();
        seatedPlayers.clear();
    }
}
