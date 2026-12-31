package com.cityvehicles.integration;

import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.showroom.ShowroomListingManager;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Vector;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Zero-dependency reflection bridge for WeaponMechanics 4.x.
 * <p>Features:
 * <ul>
 *   <li>Self-hit cancellation so both drivers and passengers can shoot out of vehicles safely</li>
 *   <li>Ballistic &amp; explosive vehicle damage (direct seat hits, occupant hits, hull raycast, AoE explosions)</li>
 *   <li>Tire shot targeting + Tier 2/3 run-flat tire protection</li>
 *   <li>3-tier Bulletproof Armor hull resistance + Tier 3 bulletproof glass occupant protection</li>
 *   <li>Protection for unoccupied (optional), showroom, impounded, and non-PvP WorldGuard vehicles</li>
 *   <li>GTA-style visual-only explosion when a totaled vehicle keeps getting shot (remains repairable)</li>
 * </ul>
 */
public class WeaponMechanicsBridge implements Listener {

    private static final String EVT_PROJECTILE_HIT_ENTITY = "me.deecaad.weaponmechanics.weapon.weaponevents.ProjectileHitEntityEvent";
    private static final String EVT_WEAPON_DAMAGE_ENTITY = "me.deecaad.weaponmechanics.weapon.weaponevents.WeaponDamageEntityEvent";
    private static final String EVT_PROJECTILE_EXPLODE = "me.deecaad.weaponmechanics.weapon.weaponevents.ProjectileExplodeEvent";
    private static final String EVT_PROJECTILE_END = "me.deecaad.weaponmechanics.weapon.weaponevents.ProjectileEndEvent";

    private final VehicleManager vehicleManager;
    private final WorldGuardBridge worldGuardBridge;
    private final ShowroomListingManager showroomListingManager;
    private final Supplier<FileConfiguration> configSupplier;

    private final Map<UUID, Integer> shotsAtZero = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastExplosionMs = new ConcurrentHashMap<>();
    private boolean registered;

    public WeaponMechanicsBridge(
            VehicleManager vehicleManager,
            WorldGuardBridge worldGuardBridge,
            ShowroomListingManager showroomListingManager,
            Supplier<FileConfiguration> configSupplier
    ) {
        this.vehicleManager = vehicleManager;
        this.worldGuardBridge = worldGuardBridge;
        this.showroomListingManager = showroomListingManager;
        this.configSupplier = configSupplier;
    }

    public boolean isRegistered() {
        return registered;
    }

    public void registerIfPresent(Plugin plugin) {
        if (registered || Bukkit.getServer() == null || !Bukkit.getPluginManager().isPluginEnabled("WeaponMechanics")) {
            return;
        }
        try {
            registerEvent(plugin, EVT_PROJECTILE_HIT_ENTITY, this::onProjectileHitEntity);
            registerEvent(plugin, EVT_WEAPON_DAMAGE_ENTITY, this::onWeaponDamageEntity);
            registerEvent(plugin, EVT_PROJECTILE_EXPLODE, this::onProjectileExplode);
            registerEvent(plugin, EVT_PROJECTILE_END, this::onProjectileEnd);
            registered = true;
            plugin.getLogger().info("Hooked WeaponMechanics (ballistics, explosives, drive-by filter, armor & visual explosions)");
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("WeaponMechanics", "registerIfPresent", t);
            registered = false;
        }
    }

    @SuppressWarnings("unchecked")
    private void registerEvent(Plugin plugin, String className, java.util.function.Consumer<Event> handler) throws ClassNotFoundException {
        Class<? extends Event> eventClass = (Class<? extends Event>) Class.forName(className);
        EventExecutor executor = (listener, event) -> {
            if (!eventClass.isInstance(event)) return;
            try {
                handler.accept(event);
            } catch (Throwable t) {
                BridgeLogger.logFailureOnce("WeaponMechanics", className, t);
            }
        };
        Bukkit.getPluginManager().registerEvent(eventClass, this, EventPriority.NORMAL, executor, plugin, false);
    }

    private boolean isEnabled() {
        FileConfiguration cfg = configSupplier.get();
        return cfg == null || cfg.getBoolean("integrations.weaponmechanics.enabled", true);
    }

    // =========================================================================
    // Event Handlers (reflection-safe)
    // =========================================================================

    private void onProjectileHitEntity(Event event) {
        if (!isEnabled()) return;
        Object projectile = invokeNoArg(event, "getProjectile");
        Object shooterObj = projectile != null ? invokeNoArg(projectile, "getShooter") : invokeNoArg(event, "getShooter");
        Object hitEntityObj = invokeNoArg(event, "getEntity");
        if (!(hitEntityObj instanceof Entity hitEntity)) return;

        LivingEntity shooter = shooterObj instanceof LivingEntity le ? le : null;
        ActiveVehicle hitVehicle = resolveVehicle(hitEntity);
        if (hitVehicle == null) return;

        // Prevent shooting your own vehicle from inside (drivers & passengers can both fire out)
        if (shooter != null && isShooterInside(shooter, hitVehicle)) {
            if (event instanceof Cancellable c) c.setCancelled(true);
            return;
        }

        // Direct hit on the vehicle's seat/interaction entity cancels raw entity damage & routes to hull/tires
        if (vehicleManager.getVehicleByEntity(hitEntity).isPresent()) {
            if (event instanceof Cancellable c) c.setCancelled(true);
            Location hitLoc = invokeNoArg(event, "getHitLocation") instanceof Location l ? l : hitEntity.getLocation();
            applyBallisticHit(hitVehicle, hitLoc, 4.0, false);
        }
    }

    private void onWeaponDamageEntity(Event event) {
        if (!isEnabled()) return;
        Object victimObj = invokeNoArg(event, "getVictim");
        if (!(victimObj instanceof Entity victim)) return;
        Object source = invokeNoArg(event, "getSource");
        Object shooterObj = source != null ? invokeNoArg(source, "getShooter") : invokeNoArg(event, "getShooter");
        LivingEntity shooter = shooterObj instanceof LivingEntity le ? le : null;

        ActiveVehicle vehicle = resolveVehicle(victim);
        if (vehicle == null) return;

        // Prevent self-hit on own vehicle/seat
        if (shooter != null && isShooterInside(shooter, vehicle)) {
            if (event instanceof Cancellable c) c.setCancelled(true);
            return;
        }

        double baseDmg = toDouble(invokeNoArg(event, "getFinalDamage"), 0.0);
        if (baseDmg <= 0.0) {
            baseDmg = toDouble(invokeNoArg(event, "getBaseDamage"), 4.0);
        }

        // If hitting an occupant inside a vehicle: apply Tier 3 bulletproof glass protection on enclosed vehicles
        if (victim instanceof Player && vehicleManager.getVehicleByEntity(victim).isEmpty()) {
            double occMult = computeOccupantDamageMultiplier(
                    vehicle.getOwnedVehicle().getArmorTier(),
                    isEnclosedVehicle(vehicle.getTemplate()),
                    getConfigDouble("integrations.weaponmechanics.tier-3-occupant-damage-reduction", 0.80)
            );
            if (occMult < 0.999) {
                if (occMult <= 0.001 && event instanceof Cancellable c) {
                    c.setCancelled(true);
                } else {
                    invokeDoubleSetter(event, "setFinalDamage", baseDmg * occMult);
                }
            }
            applyBallisticHit(vehicle, victim.getLocation(), baseDmg * 0.5, false);
            return;
        }

        // Direct hit on vehicle seat/hitbox entity
        if (event instanceof Cancellable c) c.setCancelled(true);
        applyBallisticHit(vehicle, victim.getLocation(), baseDmg, false);
    }

    private void onProjectileExplode(Event event) {
        if (!isEnabled()) return;
        Object projectile = invokeNoArg(event, "getProjectile");
        if (projectile == null) return;
        Location center = extractProjectileLocation(projectile);
        if (center == null || center.getWorld() == null) return;

        double radius = getConfigDouble("integrations.weaponmechanics.explosive-radius", 6.0);
        double explMult = getConfigDouble("integrations.weaponmechanics.explosive-damage-multiplier", 2.2);
        double radiusSq = radius * radius;

        for (ActiveVehicle vehicle : vehicleManager.getActiveVehicles()) {
            Location vLoc = vehicle.getLocation();
            if (vLoc == null || vLoc.getWorld() != center.getWorld()) continue;
            double distSq = vLoc.distanceSquared(center);
            if (distSq > radiusSq) continue;
            double falloff = 1.0 - (Math.sqrt(distSq) / Math.max(0.5, radius)) * 0.65;
            applyBallisticHit(vehicle, center, 10.0 * falloff * explMult, true);
        }
    }

    private void onProjectileEnd(Event event) {
        if (!isEnabled()) return;
        Object projectile = invokeNoArg(event, "getProjectile");
        if (projectile == null) return;
        Object shooterObj = invokeNoArg(projectile, "getShooter");
        LivingEntity shooter = shooterObj instanceof LivingEntity le ? le : null;
        Location endLoc = extractProjectileLocation(projectile);
        if (endLoc == null || endLoc.getWorld() == null) return;

        Vector motion = extractVector(projectile, "getMotion");
        Location startLoc = motion != null ? endLoc.clone().subtract(motion.clone().normalize().multiply(Math.min(6.0, Math.max(1.5, motion.length() * 2.0)))) : endLoc.clone();

        ActiveVehicle closest = null;
        double closestDistSq = Double.MAX_VALUE;
        for (ActiveVehicle vehicle : vehicleManager.getActiveVehicles()) {
            Location vLoc = vehicle.getLocation();
            if (vLoc == null || vLoc.getWorld() != endLoc.getWorld()) continue;
            double distSq = vLoc.distanceSquared(endLoc);
            if (distSq > 64.0) continue; // fast spatial reject (8 blocks)
            if (shooter != null && isShooterInside(shooter, vehicle)) continue;
            VehicleStatSpec s = vehicle.getTemplate().stats();
            double halfW = Math.max(0.8, s.hitboxWidth() * 0.55);
            double halfL = Math.max(1.0, s.hitboxLength() * 0.55);
            double height = Math.max(1.2, s.hitboxHeight());
            if (rayIntersectsVehicleBox(
                    startLoc.getX(), startLoc.getY(), startLoc.getZ(),
                    endLoc.getX(), endLoc.getY(), endLoc.getZ(),
                    vLoc.getX(), vLoc.getY(), vLoc.getZ(),
                    halfW, halfL, height)) {
                if (distSq < closestDistSq) {
                    closestDistSq = distSq;
                    closest = vehicle;
                }
            }
        }
        if (closest != null) {
            applyBallisticHit(closest, endLoc, 4.0, false);
        }
    }

    // =========================================================================
    // Damage, Protection & GTA-Style Visual Explosion
    // =========================================================================

    void applyBallisticHit(ActiveVehicle vehicle, Location hitLoc, double weaponDamage, boolean explosive) {
        if (vehicle == null || weaponDamage <= 0.0) return;
        if (!canTakeWeaponDamage(vehicle)) return;

        OwnedVehicle ov = vehicle.getOwnedVehicle();
        VehicleTemplate tpl = vehicle.getTemplate();
        double baseY = vehicle.getLocation() != null ? vehicle.getLocation().getY() : hitLoc.getY();
        double maxHealth = tpl.stats().maxHealth();

        double dmgScale = getConfigDouble("integrations.weaponmechanics.damage-scale", 1.8);
        double classMult = getClassMultiplier(tpl);
        double armorRed = getArmorReduction(ov.getArmorTier());
        double tireMaxH = getConfigDouble("integrations.weaponmechanics.tire-hit-max-height", 0.65);
        double tireMult = getConfigDouble("integrations.weaponmechanics.tire-damage-multiplier", 1.5);
        double runFlatRed = getConfigDouble("integrations.weaponmechanics.run-flat-tire-reduction", 0.85);

        boolean tireHit = !explosive && hitLoc != null && isTireHit(hitLoc.getY(), baseY, tireMaxH);
        double pctDamage = computeBallisticDamage(weaponDamage, dmgScale, classMult, armorRed, tireHit, ov.getArmorTier(), tireMult, runFlatRed);

        if (explosive) {
            ov.setBodyHealth(ov.getBodyHealth() - pctDamage * 0.70);
            ov.setEngineHealth(ov.getEngineHealth() - pctDamage * 0.55);
            ov.setTireHealth(ov.getTireHealth() - pctDamage * (ov.getArmorTier() >= 2 ? 0.15 : 0.45));
            ov.setBatteryHealth(ov.getBatteryHealth() - pctDamage * 0.30);
        } else if (tireHit) {
            ov.setTireHealth(ov.getTireHealth() - pctDamage);
        } else {
            ov.setBodyHealth(ov.getBodyHealth() - pctDamage * 0.65);
            ov.setEngineHealth(ov.getEngineHealth() - pctDamage * 0.35);
        }
        ov.syncOverallHealth(maxHealth);

        // Metal spark / impact audio feedback
        World world = vehicle.getLocation() != null ? vehicle.getLocation().getWorld() : null;
        if (Bukkit.getServer() != null && world != null && hitLoc != null) {
            world.spawnParticle(ov.getArmorTier() > 0 ? Particle.CRIT : Particle.ELECTRIC_SPARK, hitLoc, 5, 0.15, 0.15, 0.15, 0.08);
            world.playSound(hitLoc, ov.getArmorTier() > 0 ? Sound.BLOCK_ANVIL_PLACE : Sound.ENTITY_IRON_GOLEM_HURT, 0.45f, ov.getArmorTier() > 0 ? 1.8f : 1.3f);
        }

        // Reset shot counter once repaired back above zero; otherwise check GTA visual explosion
        boolean atZero = ov.getEngineHealth() <= 0.1 || ov.getBodyHealth() <= 0.1;
        if (!atZero) {
            shotsAtZero.remove(vehicle.getVehicleUuid());
            return;
        }
        vehicle.setEngineOnFire(true);
        FileConfiguration cfg = configSupplier.get();
        if (cfg != null && !cfg.getBoolean("integrations.weaponmechanics.visual-explosion.enabled", true)) {
            return;
        }
        int threshold = cfg != null ? Math.max(1, cfg.getInt("integrations.weaponmechanics.visual-explosion.shots-at-zero-threshold", 3)) : 3;
        long cooldownMs = (cfg != null ? Math.max(1L, cfg.getLong("integrations.weaponmechanics.visual-explosion.cooldown-seconds", 12L)) : 12L) * 1000L;
        int count = shotsAtZero.merge(vehicle.getVehicleUuid(), 1, Integer::sum);
        if (shouldTriggerVisualExplosion(true, count, threshold, lastExplosionMs.getOrDefault(vehicle.getVehicleUuid(), 0L), System.currentTimeMillis(), cooldownMs)) {
            triggerVisualExplosion(vehicle);
        }
    }

    private void triggerVisualExplosion(ActiveVehicle vehicle) {
        UUID id = vehicle.getVehicleUuid();
        lastExplosionMs.put(id, System.currentTimeMillis());
        shotsAtZero.put(id, 0);
        Location loc = vehicle.getLocation();
        if (Bukkit.getServer() == null || loc == null || loc.getWorld() == null) return;
        World w = loc.getWorld();
        Location center = loc.clone().add(0, 1.0, 0);
        // Purely visual/audio GTA-style explosion — zero block griefing, stays repairable
        w.spawnParticle(Particle.EXPLOSION_EMITTER, center, 2, 0.6, 0.3, 0.6, 0.0);
        w.spawnParticle(Particle.LAVA, center, 28, 1.1, 0.6, 1.1, 0.05);
        w.spawnParticle(Particle.LARGE_SMOKE, center, 35, 1.4, 0.9, 1.4, 0.04);
        w.spawnParticle(Particle.FLAME, center, 30, 1.2, 0.6, 1.2, 0.08);
        w.playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 2.2f, 0.85f);
    }

    boolean canTakeWeaponDamage(ActiveVehicle vehicle) {
        OwnedVehicle ov = vehicle.getOwnedVehicle();
        if (ov.isImpounded()) return false;
        if (showroomListingManager != null && showroomListingManager.isListed(vehicle.getVehicleUuid())) return false;
        FileConfiguration cfg = configSupplier.get();
        boolean requireDriver = cfg == null || cfg.getBoolean("integrations.weaponmechanics.require-driver-inside", true);
        if (requireDriver && vehicle.getDriverUuid() == null) return false;
        if (worldGuardBridge != null && vehicle.getLocation() != null && !worldGuardBridge.isPvpAllowed(vehicle.getLocation())) {
            return false;
        }
        return true;
    }

    ActiveVehicle resolveVehicle(Entity entity) {
        if (entity == null) return null;
        var direct = vehicleManager.getVehicleByEntity(entity);
        if (direct.isPresent()) return direct.get();
        if (entity instanceof Player p) {
            Entity mount = p.getVehicle();
            if (mount != null) {
                return vehicleManager.getVehicleByEntity(mount).orElse(null);
            }
        }
        return null;
    }

    boolean isShooterInside(LivingEntity shooter, ActiveVehicle vehicle) {
        if (shooter == null || vehicle == null) return false;
        if (vehicle.getSeatedPlayers().containsValue(shooter.getUniqueId())) return true;
        Entity mount = shooter.getVehicle();
        return mount != null && vehicleManager.getVehicleByEntity(mount)
                .map(v -> v.getVehicleUuid().equals(vehicle.getVehicleUuid()))
                .orElse(false);
    }

    private double getClassMultiplier(VehicleTemplate tpl) {
        if (tpl == null) return 1.0;
        FileConfiguration cfg = configSupplier.get();
        String key;
        if (tpl.isEmergencyVehicle()) {
            key = "EMERGENCY";
        } else if (tpl.requiredRoleGroup() != null && tpl.requiredRoleGroup().equalsIgnoreCase("transit")) {
            key = "COMMERCIAL";
        } else if (tpl.id() != null && (tpl.id().contains("truck") || tpl.id().contains("bus") || tpl.id().contains("van"))) {
            key = "COMMERCIAL";
        } else {
            key = tpl.category().name();
        }
        double def = switch (key) {
            case "BIKE" -> 1.35;
            case "BOAT" -> 0.9;
            case "PLANE" -> 1.1;
            case "EMERGENCY" -> 0.65;
            case "COMMERCIAL" -> 0.75;
            default -> 1.0;
        };
        return cfg != null ? cfg.getDouble("integrations.weaponmechanics.class-multipliers." + key, def) : def;
    }

    private double getArmorReduction(int tier) {
        return switch (Math.max(0, Math.min(3, tier))) {
            case 1 -> getConfigDouble("integrations.weaponmechanics.armor-damage-reduction.tier-1", 0.35);
            case 2 -> getConfigDouble("integrations.weaponmechanics.armor-damage-reduction.tier-2", 0.65);
            case 3 -> getConfigDouble("integrations.weaponmechanics.armor-damage-reduction.tier-3", 0.85);
            default -> 0.0;
        };
    }

    double getConfigDouble(String path, double def) {
        FileConfiguration cfg = configSupplier.get();
        return cfg != null ? cfg.getDouble(path, def) : def;
    }

    // =========================================================================
    // Pure Testable Helpers
    // =========================================================================

    public static boolean isEnclosedVehicle(VehicleTemplate tpl) {
        if (tpl == null) return false;
        VehicleCategory cat = tpl.category();
        return cat != VehicleCategory.BIKE && cat != VehicleCategory.BOAT && cat != VehicleCategory.HOVERCRAFT;
    }

    public static boolean isTireHit(double hitY, double vehicleBaseY, double maxTireHeight) {
        double relY = hitY - vehicleBaseY;
        return relY >= -0.25 && relY <= maxTireHeight;
    }

    public static double computeBallisticDamage(
            double weaponDamage,
            double damageScale,
            double classMultiplier,
            double armorReduction,
            boolean tireHit,
            int armorTier,
            double tireDamageMultiplier,
            double runFlatReduction
    ) {
        double dmg = Math.max(0.0, weaponDamage) * Math.max(0.0, damageScale) * Math.max(0.0, classMultiplier);
        if (tireHit) {
            dmg *= Math.max(0.0, tireDamageMultiplier);
            if (armorTier >= 2) {
                dmg *= (1.0 - Math.max(0.0, Math.min(1.0, runFlatReduction)));
            }
        } else {
            dmg *= (1.0 - Math.max(0.0, Math.min(0.95, armorReduction)));
        }
        return dmg;
    }

    public static double computeOccupantDamageMultiplier(int armorTier, boolean enclosed, double tier3Reduction) {
        if (!enclosed || armorTier < 3) return 1.0;
        return Math.max(0.0, 1.0 - Math.max(0.0, Math.min(1.0, tier3Reduction)));
    }

    public static boolean shouldTriggerVisualExplosion(
            boolean atZero,
            int shotsCount,
            int threshold,
            long lastExplosionMs,
            long nowMs,
            long cooldownMs
    ) {
        return atZero && shotsCount >= Math.max(1, threshold) && (nowMs - lastExplosionMs) >= cooldownMs;
    }

    /** Slab-method segment-vs-AABB entry parameter {@code t} in {@code [0.0, 1.0]}, or {@code -1.0} if no hit. */
    public static double rayVehicleEntryT(
            double x0, double y0, double z0,
            double x1, double y1, double z1,
            double vx, double vy, double vz,
            double halfW, double halfL, double height
    ) {
        double radius = Math.max(halfW, halfL);
        double minX = vx - radius, maxX = vx + radius;
        double minY = vy, maxY = vy + height;
        double minZ = vz - radius, maxZ = vz + radius;

        double dx = x1 - x0, dy = y1 - y0, dz = z1 - z0;
        double tMin = 0.0, tMax = 1.0;

        double[] orig = {x0, y0, z0};
        double[] dir = {dx, dy, dz};
        double[] bMin = {minX, minY, minZ};
        double[] bMax = {maxX, maxY, maxZ};

        for (int i = 0; i < 3; i++) {
            if (Math.abs(dir[i]) < 1e-8) {
                if (orig[i] < bMin[i] || orig[i] > bMax[i]) return -1.0;
            } else {
                double inv = 1.0 / dir[i];
                double t1 = (bMin[i] - orig[i]) * inv;
                double t2 = (bMax[i] - orig[i]) * inv;
                if (t1 > t2) {
                    double tmp = t1;
                    t1 = t2;
                    t2 = tmp;
                }
                tMin = Math.max(tMin, t1);
                tMax = Math.min(tMax, t2);
                if (tMin > tMax) return -1.0;
            }
        }
        return tMin;
    }

    /** Slab-method segment-vs-AABB test (axis-aligned around vehicle center for fast raycast hits). */
    public static boolean rayIntersectsVehicleBox(
            double x0, double y0, double z0,
            double x1, double y1, double z1,
            double vx, double vy, double vz,
            double halfW, double halfL, double height
    ) {
        return rayVehicleEntryT(x0, y0, z0, x1, y1, z1, vx, vy, vz, halfW, halfL, height) >= 0.0;
    }

    // =========================================================================
    // Reflection Helpers
    // =========================================================================

    static Object invokeNoArg(Object target, String methodName) {
        if (target == null) return null;
        try {
            Method m = target.getClass().getMethod(methodName);
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static void invokeDoubleSetter(Object target, String methodName, double value) {
        if (target == null) return;
        try {
            Method m = target.getClass().getMethod(methodName, double.class);
            m.invoke(target, value);
        } catch (Throwable ignored) {
        }
    }

    private static Location extractProjectileLocation(Object projectile) {
        Object loc = invokeNoArg(projectile, "getBukkitLocation");
        if (loc instanceof Location l) return l;
        Object raw = invokeNoArg(projectile, "getLocation");
        if (raw instanceof Location l) return l;
        Object worldObj = invokeNoArg(projectile, "getWorld");
        if (worldObj instanceof World w && raw instanceof Vector v) {
            return new Location(w, v.getX(), v.getY(), v.getZ());
        }
        return null;
    }

    private static Vector extractVector(Object target, String methodName) {
        Object res = invokeNoArg(target, methodName);
        return res instanceof Vector v ? v : null;
    }

    static double toDouble(Object o, double def) {
        return o instanceof Number n ? n.doubleValue() : def;
    }
}
