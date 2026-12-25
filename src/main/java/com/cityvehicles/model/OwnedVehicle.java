package com.cityvehicles.model;

import org.bukkit.inventory.ItemStack;

import java.util.Collections;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Represents a player-owned or server-spawned vehicle instance persisted in the normalized database.
 */
public class OwnedVehicle {
    private final UUID vehicleUuid;
    private String templateId;
    private UUID ownerUuid;
    private String garageName;
    private String customName;
    private int paintRgb;
    private String vipFxId;
    private String rimDesignId;
    private String licensePlate;
    private String underglowColor;
    private boolean underglowEnabled;
    private String plateStyle = "classic";
    private String headlightColor = "white";

    private double currentFuel;
    private double currentHealth;
    private double engineHealth = 100.0;
    private double bodyHealth = 100.0;
    private double tireHealth = 100.0;
    private double batteryHealth = 100.0;
    private double lastMaxHealth = 0.0;
    private double speedBonus;
    private double fuelTankBonus;
    private double accelerationBonus;
    private double turningBonus;
    private int armorTier = 0;
    private double odometerKm = 0.0;

    private boolean locked;
    private boolean wheelClamped;
    private boolean impounded;
    private String impoundReason;
    private boolean broken;
    private boolean drifted;
    private boolean sirensEnabled;
    private boolean lightsEnabled;
    private String activeRadioStation;

    private ItemStack[] trunkContents;
    private boolean persistentSpawn;
    private boolean favorite;
    private String persistentWorld;
    private double persistentX;
    private double persistentY;
    private double persistentZ;
    private float persistentYaw;

    // Per-vehicle shared drivers (strict ownership model: only owner, sharedDrivers, or garage/corp members can drive)
    private final Set<UUID> sharedDrivers = ConcurrentHashMap.newKeySet();

    // Key generation: bumped on title transfer / agreement start+end / rekey so old key items stop working
    private int keyGeneration;

    // Impound timing (hold timers, per-day fees, and lot pickup)
    private long impoundedAtMs;
    private long impoundHoldUntilMs;
    private String impoundZoneId;

    // Registration & insurance (0 = never)
    private long registrationExpiresMs;
    private long insuredUntilMs;
    private boolean insuranceClaimUsed;

    public OwnedVehicle(UUID vehicleUuid, String templateId, UUID ownerUuid) {
        this.vehicleUuid = vehicleUuid;
        this.templateId = templateId;
        this.ownerUuid = ownerUuid;
        this.garageName = ownerUuid != null ? ownerUuid.toString() : "server";
        this.customName = templateId;
        this.paintRgb = -1;
        this.rimDesignId = "default";
        this.licensePlate = generateRealisticPlate(vehicleUuid, templateId);
        this.currentFuel = 65.0;
        this.currentHealth = 200.0;
        this.locked = true;
        this.drifted = true;
        this.lightsEnabled = true;
        this.persistentSpawn = true;
        this.trunkContents = new ItemStack[27];
    }

    private static final char[] PLATE_LETTERS = "ABCDEFGHJKLMNPRSTUVWXYZ".toCharArray();

    private static String generatePlate(UUID uuid) {
        return generateRealisticPlate(uuid, null);
    }

    /**
     * Generates a deterministic, realistic license plate:
     * <ul>
     *   <li>Police fleet ({@code cv_patrol}, {@code cv_interceptor}, {@code cv_police_*}, {@code cv_swat_truck}) → {@code PD-####}</li>
     *   <li>EMS ({@code cv_ambulance}) → {@code EMS-###}</li>
     *   <li>Fire ({@code cv_fire_truck}) → {@code FD-###}</li>
     *   <li>Civilian vehicles → {@code LLL-####} (omitting ambiguous {@code I}, {@code O}, {@code Q})</li>
     * </ul>
     */
    public static String generateRealisticPlate(UUID uuid, String templateId) {
        long msb = uuid != null ? uuid.getMostSignificantBits() : 0L;
        long lsb = uuid != null ? uuid.getLeastSignificantBits() : 0L;
        long hash = Math.abs(msb ^ Long.rotateLeft(lsb, 17));
        String id = templateId != null ? templateId.trim().toLowerCase(java.util.Locale.ROOT) : "";
        if (id.equals("cv_patrol") || id.equals("cv_interceptor") || id.startsWith("cv_police_") || id.equals("cv_swat_truck")) {
            int num = (int) (hash % 10000L);
            return String.format("PD-%04d", num);
        }
        if (id.equals("cv_ambulance")) {
            int num = (int) (hash % 1000L);
            return String.format("EMS-%03d", num);
        }
        if (id.equals("cv_fire_truck")) {
            int num = (int) (hash % 1000L);
            return String.format("FD-%03d", num);
        }
        char l1 = PLATE_LETTERS[(int) (hash % PLATE_LETTERS.length)];
        hash /= PLATE_LETTERS.length;
        char l2 = PLATE_LETTERS[(int) (hash % PLATE_LETTERS.length)];
        hash /= PLATE_LETTERS.length;
        char l3 = PLATE_LETTERS[(int) (hash % PLATE_LETTERS.length)];
        long digits = Math.abs(Long.rotateLeft(msb, 13) ^ lsb) % 10000L;
        return String.format("%c%c%c-%04d", l1, l2, l3, digits);
    }

    public UUID getVehicleUuid() {
        return vehicleUuid;
    }

    public String getTemplateId() {
        return templateId;
    }

    public void setTemplateId(String templateId) {
        this.templateId = templateId;
    }

    public UUID getOwnerUuid() {
        return ownerUuid;
    }

    public void setOwnerUuid(UUID ownerUuid) {
        this.ownerUuid = ownerUuid;
    }

    public String getGarageName() {
        return garageName;
    }

    public void setGarageName(String garageName) {
        this.garageName = garageName;
    }

    public String getCustomName() {
        return customName;
    }

    public void setCustomName(String customName) {
        this.customName = customName;
    }

    public int getPaintRgb() {
        return paintRgb;
    }

    public void setPaintRgb(int paintRgb) {
        this.paintRgb = paintRgb < 0 ? -1 : (paintRgb & 0xFFFFFF);
    }

    public String getVipFxId() {
        return vipFxId;
    }

    public void setVipFxId(String vipFxId) {
        this.vipFxId = (vipFxId == null || vipFxId.isBlank() || "none".equalsIgnoreCase(vipFxId)) ? null : vipFxId.trim().toLowerCase();
    }

    public String getRimDesignId() {
        return rimDesignId;
    }

    public void setRimDesignId(String rimDesignId) {
        this.rimDesignId = rimDesignId;
    }

    public String getLicensePlate() {
        return licensePlate;
    }

    public void setLicensePlate(String licensePlate) {
        this.licensePlate = licensePlate;
    }

    public double getCurrentFuel() {
        return currentFuel;
    }

    public void setCurrentFuel(double currentFuel) {
        this.currentFuel = Math.max(0.0, currentFuel);
    }

    public double getCurrentHealth() {
        return currentHealth;
    }

    public void setCurrentHealth(double currentHealth) {
        this.currentHealth = Math.max(0.0, currentHealth);
    }

    public double getEngineHealth() {
        return engineHealth;
    }

    public void setEngineHealth(double engineHealth) {
        this.engineHealth = clampPct(engineHealth);
        if (lastMaxHealth > 0.0) syncOverallHealth(lastMaxHealth);
    }

    public double getBodyHealth() {
        return bodyHealth;
    }

    public void setBodyHealth(double bodyHealth) {
        this.bodyHealth = clampPct(bodyHealth);
        if (lastMaxHealth > 0.0) syncOverallHealth(lastMaxHealth);
    }

    public double getTireHealth() {
        return tireHealth;
    }

    public void setTireHealth(double tireHealth) {
        this.tireHealth = clampPct(tireHealth);
        if (lastMaxHealth > 0.0) syncOverallHealth(lastMaxHealth);
    }

    public double getBatteryHealth() {
        return batteryHealth;
    }

    public void setBatteryHealth(double batteryHealth) {
        this.batteryHealth = clampPct(batteryHealth);
        if (lastMaxHealth > 0.0) syncOverallHealth(lastMaxHealth);
    }

    private static double clampPct(double v) {
        if (Double.isNaN(v)) return 100.0;
        return Math.max(0.0, Math.min(100.0, v));
    }

    /** Sets raw subsystem percentages without recomputing overall HP (used when hydrating from SQLite). */
    public void setComponentHealthRaw(double engine, double body, double tire, double battery) {
        this.engineHealth = clampPct(engine);
        this.bodyHealth = clampPct(body);
        this.tireHealth = clampPct(tire);
        this.batteryHealth = clampPct(battery);
    }

    /** Recomputes overall HP and broken flag from the 4 subsystem percentages using default weights. */
    public void syncOverallHealth(double maxHealth) {
        syncOverallHealth(maxHealth, 0.40, 0.30, 0.20, 0.10);
    }

    /** Recomputes overall HP and broken flag from the 4 subsystem percentages using configurable weights. */
    public void syncOverallHealth(double maxHealth, double wEngine, double wBody, double wTires, double wBattery) {
        if (maxHealth > 0.0) {
            this.lastMaxHealth = maxHealth;
        }
        double effMax = this.lastMaxHealth > 0.0 ? this.lastMaxHealth : maxHealth;
        double sum = wEngine + wBody + wTires + wBattery;
        double norm = sum > 0.0 ? sum : 1.0;
        double weightedPct = (wEngine * engineHealth + wBody * bodyHealth + wTires * tireHealth + wBattery * batteryHealth) / (norm * 100.0);
        this.currentHealth = Math.max(0.0, Math.round(effMax * weightedPct * 100.0) / 100.0);
        this.broken = (engineHealth <= 0.1 || bodyHealth <= 0.1);
    }

    /** Restores all 4 subsystems and overall HP to 100%. */
    public void restoreAllComponents(double maxHealth) {
        if (maxHealth > 0.0) this.lastMaxHealth = maxHealth;
        this.engineHealth = 100.0;
        this.bodyHealth = 100.0;
        this.tireHealth = 100.0;
        this.batteryHealth = 100.0;
        this.currentHealth = Math.max(0.0, maxHealth);
        this.broken = false;
    }

    /** Splits collision damage realistically across body, engine, tires, and battery using default weights. */
    public void applyComponentCrashDamage(double vehicleDamage, double maxHealth) {
        applyComponentCrashDamage(vehicleDamage, maxHealth, 0.60, 0.45, 0.25, 0.10);
    }

    /** Splits collision damage realistically across body, engine, tires, and battery using configurable weights. */
    public void applyComponentCrashDamage(double vehicleDamage, double maxHealth,
                                          double wBody, double wEngine, double wTires, double wBattery) {
        if (vehicleDamage <= 0.0 || maxHealth <= 0.0) return;
        double pctLoss = (vehicleDamage / maxHealth) * 100.0;
        this.bodyHealth = clampPct(this.bodyHealth - pctLoss * wBody);
        this.engineHealth = clampPct(this.engineHealth - pctLoss * wEngine);
        this.tireHealth = clampPct(this.tireHealth - pctLoss * wTires);
        this.batteryHealth = clampPct(this.batteryHealth - pctLoss * wBattery);
        syncOverallHealth(maxHealth);
    }

    public double getSpeedBonus() {
        return speedBonus;
    }

    public void setSpeedBonus(double speedBonus) {
        this.speedBonus = Math.max(0.0, speedBonus);
    }

    public double getFuelTankBonus() {
        return fuelTankBonus;
    }

    public void setFuelTankBonus(double fuelTankBonus) {
        this.fuelTankBonus = Math.max(0.0, fuelTankBonus);
    }

    public double getAccelerationBonus() {
        return accelerationBonus;
    }

    public void setAccelerationBonus(double accelerationBonus) {
        this.accelerationBonus = Math.max(0.0, accelerationBonus);
    }

    public double getTurningBonus() {
        return turningBonus;
    }

    public void setTurningBonus(double turningBonus) {
        this.turningBonus = Math.max(0.0, turningBonus);
    }

    public double getOdometerKm() {
        return odometerKm;
    }

    public void setOdometerKm(double odometerKm) {
        if (Double.isNaN(odometerKm) || Double.isInfinite(odometerKm)) {
            this.odometerKm = 0.0;
            return;
        }
        this.odometerKm = Math.max(0.0, odometerKm);
    }

    public void addOdometerKm(double deltaKm) {
        if (Double.isNaN(deltaKm) || Double.isInfinite(deltaKm) || deltaKm <= 0.0) {
            return;
        }
        this.odometerKm += deltaKm;
    }

    public boolean isLocked() {
        return locked;
    }

    public void setLocked(boolean locked) {
        this.locked = locked;
    }

    public boolean isWheelClamped() {
        return wheelClamped;
    }

    public void setWheelClamped(boolean wheelClamped) {
        this.wheelClamped = wheelClamped;
    }

    public boolean isImpounded() {
        return impounded;
    }

    public void setImpounded(boolean impounded) {
        this.impounded = impounded;
    }

    public String getImpoundReason() {
        return impoundReason;
    }

    public void setImpoundReason(String impoundReason) {
        this.impoundReason = impoundReason;
    }

    public boolean isBroken() {
        return broken;
    }

    public void setBroken(boolean broken) {
        this.broken = broken;
    }

    public boolean isDrifted() {
        return drifted;
    }

    public void setDrifted(boolean drifted) {
        this.drifted = drifted;
    }

    public boolean isSirensEnabled() {
        return sirensEnabled;
    }

    public void setSirensEnabled(boolean sirensEnabled) {
        this.sirensEnabled = sirensEnabled;
    }

    public boolean isLightsEnabled() {
        return lightsEnabled;
    }

    public void setLightsEnabled(boolean lightsEnabled) {
        this.lightsEnabled = lightsEnabled;
    }

    public String getActiveRadioStation() {
        return activeRadioStation;
    }

    public void setActiveRadioStation(String activeRadioStation) {
        this.activeRadioStation = activeRadioStation;
    }

    public ItemStack[] getTrunkContents() {
        return trunkContents;
    }

    public void setTrunkContents(ItemStack[] trunkContents) {
        this.trunkContents = trunkContents;
    }

    public boolean isPersistentSpawn() {
        return persistentSpawn;
    }

    public void setPersistentSpawn(boolean persistentSpawn) {
        this.persistentSpawn = persistentSpawn;
    }

    public boolean isFavorite() {
        return favorite;
    }

    public void setFavorite(boolean favorite) {
        this.favorite = favorite;
    }

    /** Records the vehicle's current world/coordinates/yaw as its persistent parked position. */
    public void rememberParkedAt(org.bukkit.Location loc) {
        if (loc == null || loc.getWorld() == null) return;
        this.persistentWorld = loc.getWorld().getName();
        this.persistentX = loc.getX();
        this.persistentY = loc.getY();
        this.persistentZ = loc.getZ();
        this.persistentYaw = loc.getYaw();
    }

    public String getPersistentWorld() {
        return persistentWorld;
    }

    public void setPersistentWorld(String persistentWorld) {
        this.persistentWorld = persistentWorld;
    }

    public double getPersistentX() {
        return persistentX;
    }

    public void setPersistentX(double persistentX) {
        this.persistentX = persistentX;
    }

    public double getPersistentY() {
        return persistentY;
    }

    public void setPersistentY(double persistentY) {
        this.persistentY = persistentY;
    }

    public double getPersistentZ() {
        return persistentZ;
    }

    public void setPersistentZ(double persistentZ) {
        this.persistentZ = persistentZ;
    }

    public float getPersistentYaw() {
        return persistentYaw;
    }

    public void setPersistentYaw(float persistentYaw) {
        this.persistentYaw = persistentYaw;
    }

    public Set<UUID> getSharedDrivers() {
        return Collections.unmodifiableSet(sharedDrivers);
    }

    public boolean addSharedDriver(UUID uuid) {
        if (uuid == null || uuid.equals(ownerUuid)) return false;
        return sharedDrivers.add(uuid);
    }

    public boolean removeSharedDriver(UUID uuid) {
        if (uuid == null) return false;
        return sharedDrivers.remove(uuid);
    }

    public boolean isSharedDriver(UUID uuid) {
        return uuid != null && sharedDrivers.contains(uuid);
    }

    public void setSharedDrivers(Set<UUID> drivers) {
        sharedDrivers.clear();
        if (drivers != null) {
            for (UUID u : drivers) {
                if (u != null && !u.equals(ownerUuid)) {
                    sharedDrivers.add(u);
                }
            }
        }
    }

    public int getKeyGeneration() {
        return keyGeneration;
    }

    public void setKeyGeneration(int keyGeneration) {
        this.keyGeneration = Math.max(0, keyGeneration);
    }

    /** Invalidates every previously issued key/keyfob for this vehicle. */
    public int rekey() {
        return ++keyGeneration;
    }

    public long getImpoundedAtMs() {
        return impoundedAtMs;
    }

    public void setImpoundedAtMs(long impoundedAtMs) {
        this.impoundedAtMs = Math.max(0L, impoundedAtMs);
    }

    public long getImpoundHoldUntilMs() {
        return impoundHoldUntilMs;
    }

    public void setImpoundHoldUntilMs(long impoundHoldUntilMs) {
        this.impoundHoldUntilMs = Math.max(0L, impoundHoldUntilMs);
    }

    public String getImpoundZoneId() {
        return impoundZoneId;
    }

    public void setImpoundZoneId(String impoundZoneId) {
        this.impoundZoneId = (impoundZoneId == null || impoundZoneId.isBlank()) ? null : impoundZoneId;
    }

    public long getRegistrationExpiresMs() {
        return registrationExpiresMs;
    }

    public void setRegistrationExpiresMs(long registrationExpiresMs) {
        this.registrationExpiresMs = Math.max(0L, registrationExpiresMs);
    }

    public boolean isRegistrationValid(long nowMs) {
        return registrationExpiresMs > nowMs;
    }

    public long getInsuredUntilMs() {
        return insuredUntilMs;
    }

    public void setInsuredUntilMs(long insuredUntilMs) {
        this.insuredUntilMs = Math.max(0L, insuredUntilMs);
    }

    public boolean isInsured(long nowMs) {
        return insuredUntilMs > nowMs;
    }

    public boolean isInsuranceClaimUsed() {
        return insuranceClaimUsed;
    }

    public void setInsuranceClaimUsed(boolean insuranceClaimUsed) {
        this.insuranceClaimUsed = insuranceClaimUsed;
    }

    public String getUnderglowColor() {
        return underglowColor;
    }

    public void setUnderglowColor(String underglowColor) {
        this.underglowColor = (underglowColor == null || underglowColor.isBlank() || "off".equalsIgnoreCase(underglowColor) || "none".equalsIgnoreCase(underglowColor))
                ? null
                : underglowColor.trim();
    }

    public boolean isUnderglowEnabled() {
        return underglowEnabled;
    }

    public void setUnderglowEnabled(boolean underglowEnabled) {
        this.underglowEnabled = underglowEnabled;
    }

    public String getPlateStyle() {
        return plateStyle != null && !plateStyle.isBlank() ? plateStyle : "classic";
    }

    public void setPlateStyle(String plateStyle) {
        this.plateStyle = LicensePlateStyle.fromId(plateStyle).id();
    }

    public String getHeadlightColor() {
        return headlightColor != null && !headlightColor.isBlank() ? headlightColor : "white";
    }

    public void setHeadlightColor(String headlightColor) {
        this.headlightColor = HeadlightTint.fromId(headlightColor).id();
    }

    /** Clears per-owner state on a title transfer (shared drivers + all old keys). */
    public void resetForNewOwner(UUID newOwner) {
        this.ownerUuid = newOwner;
        this.sharedDrivers.clear();
        rekey();
    }

    public double getEffectiveMaxSpeedKmh(VehicleTemplate template) {
        return (template.stats().baseMaxSpeedKmh() + speedBonus) * getArmorSpeedMultiplier(armorTier);
    }

    public double getEffectiveFuelTankLiters(VehicleTemplate template) {
        return template.stats().baseFuelTankLiters() + fuelTankBonus;
    }

    public double getEffectiveAcceleration(VehicleTemplate template) {
        return (template.stats().baseAcceleration() + accelerationBonus) * getArmorSpeedMultiplier(armorTier);
    }

    public double getEffectiveTurningRadius(VehicleTemplate template) {
        return template.stats().baseTurningRadius() + turningBonus;
    }

    public int getArmorTier() {
        return armorTier;
    }

    public void setArmorTier(int armorTier) {
        this.armorTier = Math.max(0, Math.min(3, armorTier));
    }

    /**
     * Maximum bulletproof armor tier allowed for {@code template}:
     * 0 = blocked (bikes, boats, submarines, hovercraft, pedal bicycles),
     * 1 = Light Armor only (planes, helicopters),
     * 3 = Full 3-tier Bulletproof Armor (cars, trucks, SUVs, vans, commercial, emergency).
     */
    public static int getMaxArmorTier(VehicleTemplate template) {
        if (template == null || template.isHumanPowered()) {
            return 0;
        }
        VehicleCategory cat = template.category();
        if (cat == null) {
            return 3;
        }
        return switch (cat) {
            case BIKE, BOAT, SUBMARINE, HOVERCRAFT -> 0;
            case PLANE, HELICOPTER -> 1;
            default -> 3;
        };
    }

    public static double getArmorSpeedMultiplier(int tier) {
        return switch (Math.max(0, Math.min(3, tier))) {
            case 1 -> 0.95;
            case 2 -> 0.88;
            case 3 -> 0.80;
            default -> 1.0;
        };
    }

    public static double getArmorFuelBurnMultiplier(int tier) {
        return Math.max(0, Math.min(3, tier)) >= 3 ? 1.15 : 1.0;
    }

    public static String getArmorTierLabel(int tier) {
        return switch (Math.max(0, Math.min(3, tier))) {
            case 1 -> "Tier 1 (Light)";
            case 2 -> "Tier 2 (Medium + Run-Flat)";
            case 3 -> "Tier 3 (Heavy Bulletproof)";
            default -> "None";
        };
    }
}
