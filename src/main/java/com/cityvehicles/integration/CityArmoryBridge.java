package com.cityvehicles.integration;

import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.VehicleStatSpec;
import org.bukkit.Bukkit;
import org.bukkit.Location;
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

import java.lang.reflect.Method;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Zero-dependency reflection bridge for {@code CityArmory} ({@code com.cityguns.*}).
 * Reuses {@link WeaponMechanicsBridge}'s shared ballistic, armor, tire, WorldGuard,
 * and GTA-style visual explosion core so both plugins share identical combat balance.
 */
public class CityArmoryBridge implements Listener {

    private static final String EVT_PROJECTILE_HIT_ENTITY = "com.cityguns.api.event.GunProjectileHitEntityEvent";
    private static final String EVT_DAMAGE_ENTITY = "com.cityguns.api.event.GunDamageEntityEvent";
    private static final String EVT_EXPLODE = "com.cityguns.api.event.GunExplodeEvent";
    private static final String EVT_PROJECTILE_END = "com.cityguns.api.event.GunProjectileEndEvent";

    private final VehicleManager vehicleManager;
    private final WeaponMechanicsBridge sharedCore;
    private final Supplier<FileConfiguration> configSupplier;

    private Object weaponRegistry;
    private Method getWeaponMethod;
    private boolean registered;

    public CityArmoryBridge(
            VehicleManager vehicleManager,
            WeaponMechanicsBridge sharedCore,
            Supplier<FileConfiguration> configSupplier
    ) {
        this.vehicleManager = vehicleManager;
        this.sharedCore = sharedCore;
        this.configSupplier = configSupplier;
    }

    public boolean isRegistered() {
        return registered;
    }

    public void registerIfPresent(Plugin plugin) {
        if (registered || Bukkit.getServer() == null || !Bukkit.getPluginManager().isPluginEnabled("CityArmory")) {
            return;
        }
        try {
            Plugin armory = Bukkit.getPluginManager().getPlugin("CityArmory");
            if (armory != null) {
                Object reg = WeaponMechanicsBridge.invokeNoArg(armory, "getWeaponRegistry");
                if (reg != null) {
                    this.weaponRegistry = reg;
                    try {
                        this.getWeaponMethod = reg.getClass().getMethod("getWeapon", String.class);
                    } catch (NoSuchMethodException ignored) {
                    }
                }
            }
            registerEvent(plugin, EVT_PROJECTILE_HIT_ENTITY, this::onGunProjectileHitEntity);
            registerEvent(plugin, EVT_DAMAGE_ENTITY, this::onGunDamageEntity);
            registerEvent(plugin, EVT_EXPLODE, this::onGunExplode);
            registerEvent(plugin, EVT_PROJECTILE_END, this::onGunProjectileEnd);
            registered = true;
            plugin.getLogger().info("Hooked CityArmory (ballistics, explosives, drive-by filter, armor & visual explosions)");
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityArmory", "registerIfPresent", t);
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
                BridgeLogger.logFailureOnce("CityArmory", className, t);
            }
        };
        Bukkit.getPluginManager().registerEvent(eventClass, this, EventPriority.NORMAL, executor, plugin, false);
    }

    private boolean isEnabled() {
        FileConfiguration cfg = configSupplier.get();
        return cfg == null || cfg.getBoolean("integrations.cityarmory.enabled", true);
    }

    private double getTuningDouble(String key, double def) {
        FileConfiguration cfg = configSupplier.get();
        if (cfg != null && cfg.contains("integrations.cityarmory." + key)) {
            return cfg.getDouble("integrations.cityarmory." + key, def);
        }
        return sharedCore.getConfigDouble("integrations.weaponmechanics." + key, def);
    }

    double resolveWeaponBaseDamage(String weaponId) {
        if (weaponId != null && weaponRegistry != null && getWeaponMethod != null) {
            try {
                Object opt = getWeaponMethod.invoke(weaponRegistry, weaponId);
                if (opt instanceof Optional<?> o && o.isPresent()) {
                    Object template = o.get();
                    Object damageSpec = WeaponMechanicsBridge.invokeNoArg(template, "damage");
                    if (damageSpec != null) {
                        double base = WeaponMechanicsBridge.toDouble(
                                WeaponMechanicsBridge.invokeNoArg(damageSpec, "baseDamage"), -1.0);
                        if (base > 0.0) return base;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return 4.0;
    }

    // =========================================================================
    // Event Handlers (package-private for direct unit testing)
    // =========================================================================

    void onGunProjectileHitEntity(Event event) {
        if (!isEnabled()) return;
        Object shooterObj = WeaponMechanicsBridge.invokeNoArg(event, "getShooter");
        Object victimObj = WeaponMechanicsBridge.invokeNoArg(event, "getVictim");
        if (!(victimObj instanceof Entity victim)) return;

        LivingEntity shooter = shooterObj instanceof LivingEntity le ? le : null;
        ActiveVehicle hitVehicle = sharedCore.resolveVehicle(victim);
        if (hitVehicle == null) return;

        // Prevent shooting your own vehicle from inside (drivers & passengers can fire out)
        if (shooter != null && sharedCore.isShooterInside(shooter, hitVehicle)) {
            if (event instanceof Cancellable c) c.setCancelled(true);
            return;
        }

        // Direct hit on the vehicle's seat/hitbox entity cancels raw entity damage & routes to hull/tires
        if (vehicleManager.getVehicleByEntity(victim).isPresent()) {
            if (event instanceof Cancellable c) c.setCancelled(true);
            Location hitLoc = WeaponMechanicsBridge.invokeNoArg(event, "getHitLocation") instanceof Location l
                    ? l : victim.getLocation();
            String weaponId = WeaponMechanicsBridge.invokeNoArg(event, "getWeaponId") instanceof String s ? s : null;
            sharedCore.applyBallisticHit(hitVehicle, hitLoc, resolveWeaponBaseDamage(weaponId), false);
        }
    }

    void onGunDamageEntity(Event event) {
        if (!isEnabled()) return;
        Object victimObj = WeaponMechanicsBridge.invokeNoArg(event, "getVictim");
        if (!(victimObj instanceof Entity victim)) return;
        Object shooterObj = WeaponMechanicsBridge.invokeNoArg(event, "getShooter");
        LivingEntity shooter = shooterObj instanceof LivingEntity le ? le : null;

        ActiveVehicle vehicle = sharedCore.resolveVehicle(victim);
        if (vehicle == null) return;

        // Prevent self-hit on own vehicle/seat
        if (shooter != null && sharedCore.isShooterInside(shooter, vehicle)) {
            if (event instanceof Cancellable c) c.setCancelled(true);
            return;
        }

        double dmg = WeaponMechanicsBridge.toDouble(WeaponMechanicsBridge.invokeNoArg(event, "getDamage"), 4.0);
        if (dmg <= 0.0) dmg = 4.0;
        boolean melee = Boolean.TRUE.equals(WeaponMechanicsBridge.invokeNoArg(event, "isMelee"));

        // Occupant inside a vehicle: apply Tier 3 bulletproof glass protection on enclosed vehicles
        if (victim instanceof Player && vehicleManager.getVehicleByEntity(victim).isEmpty()) {
            double occMult = WeaponMechanicsBridge.computeOccupantDamageMultiplier(
                    vehicle.getOwnedVehicle().getArmorTier(),
                    WeaponMechanicsBridge.isEnclosedVehicle(vehicle.getTemplate()),
                    getTuningDouble("tier-3-occupant-damage-reduction", 0.80)
            );
            if (occMult < 0.999) {
                if (occMult <= 0.001 && event instanceof Cancellable c) {
                    c.setCancelled(true);
                } else {
                    WeaponMechanicsBridge.invokeDoubleSetter(event, "setDamage", dmg * occMult);
                }
            }
            if (!melee) {
                sharedCore.applyBallisticHit(vehicle, victim.getLocation(), dmg * 0.5, false);
            }
            return;
        }

        // Direct hit on vehicle seat/hitbox entity
        if (event instanceof Cancellable c) c.setCancelled(true);
        sharedCore.applyBallisticHit(vehicle, victim.getLocation(), dmg, false);
    }

    void onGunExplode(Event event) {
        if (!isEnabled()) return;
        Object locObj = WeaponMechanicsBridge.invokeNoArg(event, "getLocation");
        if (!(locObj instanceof Location center) || center.getWorld() == null) return;

        double defaultRadius = getTuningDouble("explosive-radius", 6.0);
        double eventRadius = WeaponMechanicsBridge.toDouble(WeaponMechanicsBridge.invokeNoArg(event, "getRadius"), 0.0);
        double radius = eventRadius > 0.0 ? eventRadius : defaultRadius;
        double baseDmg = WeaponMechanicsBridge.toDouble(WeaponMechanicsBridge.invokeNoArg(event, "getDamage"), 10.0);
        if (baseDmg <= 0.0) baseDmg = 10.0;
        double explMult = getTuningDouble("explosive-damage-multiplier", 2.2);
        double radiusSq = radius * radius;

        for (ActiveVehicle vehicle : vehicleManager.getActiveVehicles()) {
            Location vLoc = vehicle.getLocation();
            if (vLoc == null || vLoc.getWorld() != center.getWorld()) continue;
            double distSq = vLoc.distanceSquared(center);
            if (distSq > radiusSq) continue;
            double falloff = 1.0 - (Math.sqrt(distSq) / Math.max(0.5, radius)) * 0.65;
            sharedCore.applyBallisticHit(vehicle, center, baseDmg * falloff * explMult, true);
        }
    }

    void onGunProjectileEnd(Event event) {
        if (!isEnabled()) return;
        Object reasonObj = WeaponMechanicsBridge.invokeNoArg(event, "getReason");
        if (reasonObj instanceof String reason && "ENTITY".equalsIgnoreCase(reason)) {
            return; // Already handled by GunProjectileHitEntityEvent / GunDamageEntityEvent
        }
        Object shooterObj = WeaponMechanicsBridge.invokeNoArg(event, "getShooter");
        Object endObj = WeaponMechanicsBridge.invokeNoArg(event, "getEndLocation");
        if (!(shooterObj instanceof LivingEntity shooter) || !(endObj instanceof Location endLoc) || endLoc.getWorld() == null) {
            return;
        }
        Location startLoc = shooter.getEyeLocation();
        if (startLoc == null || startLoc.getWorld() != endLoc.getWorld()) return;

        double segMinX = Math.min(startLoc.getX(), endLoc.getX()) - 6.0;
        double segMaxX = Math.max(startLoc.getX(), endLoc.getX()) + 6.0;
        double segMinY = Math.min(startLoc.getY(), endLoc.getY()) - 6.0;
        double segMaxY = Math.max(startLoc.getY(), endLoc.getY()) + 6.0;
        double segMinZ = Math.min(startLoc.getZ(), endLoc.getZ()) - 6.0;
        double segMaxZ = Math.max(startLoc.getZ(), endLoc.getZ()) + 6.0;

        ActiveVehicle closest = null;
        double closestT = Double.MAX_VALUE;
        for (ActiveVehicle vehicle : vehicleManager.getActiveVehicles()) {
            Location vLoc = vehicle.getLocation();
            if (vLoc == null || vLoc.getWorld() != endLoc.getWorld()) continue;
            if (vLoc.getX() < segMinX || vLoc.getX() > segMaxX
                    || vLoc.getY() < segMinY || vLoc.getY() > segMaxY
                    || vLoc.getZ() < segMinZ || vLoc.getZ() > segMaxZ) {
                continue;
            }
            if (sharedCore.isShooterInside(shooter, vehicle)) continue;
            VehicleStatSpec s = vehicle.getTemplate().stats();
            double halfW = Math.max(0.8, s.hitboxWidth() * 0.55);
            double halfL = Math.max(1.0, s.hitboxLength() * 0.55);
            double height = Math.max(1.2, s.hitboxHeight());
            double t = WeaponMechanicsBridge.rayVehicleEntryT(
                    startLoc.getX(), startLoc.getY(), startLoc.getZ(),
                    endLoc.getX(), endLoc.getY(), endLoc.getZ(),
                    vLoc.getX(), vLoc.getY(), vLoc.getZ(),
                    halfW, halfL, height
            );
            if (t >= 0.0 && t < closestT) {
                closestT = t;
                closest = vehicle;
            }
        }
        if (closest != null) {
            double hitX = startLoc.getX() + closestT * (endLoc.getX() - startLoc.getX());
            double hitY = startLoc.getY() + closestT * (endLoc.getY() - startLoc.getY());
            double hitZ = startLoc.getZ() + closestT * (endLoc.getZ() - startLoc.getZ());
            Location impactLoc = new Location(endLoc.getWorld(), hitX, hitY, hitZ);
            String weaponId = WeaponMechanicsBridge.invokeNoArg(event, "getWeaponId") instanceof String s ? s : null;
            sharedCore.applyBallisticHit(closest, impactLoc, resolveWeaponBaseDamage(weaponId), false);
        }
    }
}
