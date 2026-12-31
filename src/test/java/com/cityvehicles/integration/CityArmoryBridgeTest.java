package com.cityvehicles.integration;

import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.render.VehicleRenderer;
import com.cityvehicles.storage.DatabaseManager;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class CityArmoryBridgeTest {

    @TempDir
    Path tempDir;

    private static World dummyWorld() {
        return (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[]{World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> "world";
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> 42;
                    default -> null;
                }
        );
    }

    private static Player dummyPlayer(UUID uid, Location loc, Location eyeLoc, Entity mount) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uid;
                    case "getLocation" -> loc;
                    case "getEyeLocation" -> eyeLoc;
                    case "getVehicle" -> mount;
                    case "isOnline" -> true;
                    case "isValid" -> true;
                    default -> null;
                }
        );
    }

    private static VehicleTemplate sedanTemplate() {
        VehicleStatSpec base = VehicleStatSpec.defaultForCategory(VehicleCategory.CAR);
        VehicleStatSpec stats = new VehicleStatSpec(
                100.0, 40.0, 10.0, 1000.0,
                60.0, 30.0, 10.0, 500.0, 1.0, "GASOLINE",
                20.0, 10.0, 2.5, 500.0,
                10.0, 4.0, 1.0, 500.0,
                base.brakeForce(), 200.0, base.liftoffSpeedKmh(),
                base.handbrakeDriftEnabled(), base.realisticGearboxEnabled(), base.realisticSteering(), base.exitWhileMoving(),
                4.0, 2.0, 1.6, base.surfaceMultipliers()
        );
        return new VehicleTemplate("cv_sedan", "Sedan", VehicleCategory.CAR, stats,
                List.of(new com.cityvehicles.model.SeatSpec("driver", 0, true, 0.4, 0.7, 0.2, 0f)),
                List.of(), 50_000.0, true, 27,
                Material.MINECART, null, null, new VisualSpec.ItemParts(List.of()));
    }

    /** Minimal reflective match for com.cityguns.api.event.GunDamageEntityEvent. */
    public static class FakeGunDamageEvent extends Event implements Cancellable {
        private final Entity shooter;
        private final Entity victim;
        private double damage;
        private final boolean melee;
        private boolean cancelled;

        FakeGunDamageEvent(Entity shooter, Entity victim, double damage, boolean melee) {
            this.shooter = shooter;
            this.victim = victim;
            this.damage = damage;
            this.melee = melee;
        }

        public Entity getShooter() { return shooter; }
        public Entity getVictim() { return victim; }
        public double getDamage() { return damage; }
        public void setDamage(double damage) { this.damage = damage; }
        public boolean isMelee() { return melee; }
        @Override public boolean isCancelled() { return cancelled; }
        @Override public void setCancelled(boolean cancel) { this.cancelled = cancel; }
        @Override public HandlerList getHandlers() { return new HandlerList(); }
    }

    /** Minimal reflective match for com.cityguns.api.event.GunExplodeEvent. */
    public static class FakeGunExplodeEvent extends Event {
        private final Location location;
        private final double radius;
        private final double damage;

        FakeGunExplodeEvent(Location location, double radius, double damage) {
            this.location = location;
            this.radius = radius;
            this.damage = damage;
        }

        public Location getLocation() { return location; }
        public double getRadius() { return radius; }
        public double getDamage() { return damage; }
        @Override public HandlerList getHandlers() { return new HandlerList(); }
    }

    /** Minimal reflective match for com.cityguns.api.event.GunProjectileEndEvent. */
    public static class FakeGunProjectileEndEvent extends Event {
        private final String weaponId;
        private final Entity shooter;
        private final Location endLocation;
        private final String reason;

        FakeGunProjectileEndEvent(String weaponId, Entity shooter, Location endLocation, String reason) {
            this.weaponId = weaponId;
            this.shooter = shooter;
            this.endLocation = endLocation;
            this.reason = reason;
        }

        public String getWeaponId() { return weaponId; }
        public Entity getShooter() { return shooter; }
        public Location getEndLocation() { return endLocation; }
        public String getReason() { return reason; }
        @Override public HandlerList getHandlers() { return new HandlerList(); }
    }

    @Test
    void testRayVehicleEntryTExactImpactHeights() {
        // Vehicle centered at (0, 64, 0), halfW=1.0, halfL=2.0 -> radius=2.0, y=[64, 65.8]
        // Shot from (0, 64.3, -10) to (0, 64.3, 10) enters box at z = -2.0 -> t = 8/20 = 0.4, y = 64.3 (tire hit)
        double tTire = WeaponMechanicsBridge.rayVehicleEntryT(0, 64.3, -10, 0, 64.3, 10, 0, 64, 0, 1.0, 2.0, 1.8);
        assertEquals(0.4, tTire, 1e-6);
        assertTrue(WeaponMechanicsBridge.isTireHit(64.3, 64.0, 0.65));

        // Slanted shot entering hood at y > 64.65 (not a tire hit)
        double tHood = WeaponMechanicsBridge.rayVehicleEntryT(0, 65.5, -10, 0, 64.5, 10, 0, 64, 0, 1.0, 2.0, 1.8);
        assertEquals(0.4, tHood, 1e-6);
        double hitY = 65.5 + tHood * (64.5 - 65.5);
        assertEquals(65.1, hitY, 1e-6);
        assertFalse(WeaponMechanicsBridge.isTireHit(hitY, 64.0, 0.65));

        // Miss completely
        assertEquals(-1.0, WeaponMechanicsBridge.rayVehicleEntryT(10, 65, -10, 10, 65, 10, 0, 64, 0, 1.0, 2.0, 1.8), 1e-6);
    }

    @Test
    void testCityArmoryBridgeOccupantGlassExplosionsAndRaycast() throws Exception {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("armory_test.db"), Logger.getAnonymousLogger());
        db.initializeSchema();
        VehicleManager vm = new VehicleManager(db, new VehicleRenderer(1, 1, 64, Logger.getAnonymousLogger(), false));
        World world = dummyWorld();

        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", UUID.randomUUID());
        ov.setArmorTier(3); // Tier 3 bulletproof glass + 85% hull armor + run-flat tires
        ActiveVehicle active = new ActiveVehicle(ov, sedanTemplate(), new Location(world, 0, 64, 0));
        UUID driverId = UUID.randomUUID();
        active.getSeatedPlayers().put(0, driverId);
        vm.getActiveByUuidMap().put(active.getVehicleUuid(), active);

        // Seat entity used so occupant's mount resolves back to ActiveVehicle
        UUID seatUuid = UUID.randomUUID();
        Entity seatMount = (Entity) Proxy.newProxyInstance(
                Entity.class.getClassLoader(),
                new Class<?>[]{Entity.class},
                (proxy, method, args) -> "getUniqueId".equals(method.getName()) ? seatUuid : null
        );
        java.lang.reflect.Field entityMapField = VehicleManager.class.getDeclaredField("activeByEntityUuid");
        entityMapField.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.Map<UUID, ActiveVehicle> entityMap = (java.util.Map<UUID, ActiveVehicle>) entityMapField.get(vm);
        entityMap.put(seatUuid, active);

        Player driver = dummyPlayer(driverId, new Location(world, 0, 64.8, 0), new Location(world, 0, 65.5, 0), seatMount);
        Player attacker = dummyPlayer(UUID.randomUUID(), new Location(world, 0, 64, -10), new Location(world, 0, 65.1, -10), null);

        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("integrations.cityarmory.enabled", true);
        cfg.set("integrations.weaponmechanics.tier-3-occupant-damage-reduction", 0.80);
        WeaponMechanicsBridge sharedCore = new WeaponMechanicsBridge(vm, null, null, () -> cfg);
        CityArmoryBridge bridge = new CityArmoryBridge(vm, sharedCore, () -> cfg);

        // 1. Self-hit by driver is cancelled with zero hull damage
        FakeGunDamageEvent selfShot = new FakeGunDamageEvent(driver, seatMount, 10.0, false);
        bridge.onGunDamageEntity(selfShot);
        assertTrue(selfShot.isCancelled());
        assertEquals(100.0, ov.getBodyHealth(), 1e-6);

        // 2. Occupant inside Tier 3 enclosed car receives 80% glass reduction (10 -> 2) and hull takes armored hit
        FakeGunDamageEvent occupantShot = new FakeGunDamageEvent(attacker, driver, 10.0, false);
        bridge.onGunDamageEntity(occupantShot);
        assertFalse(occupantShot.isCancelled());
        assertEquals(2.0, occupantShot.getDamage(), 1e-4);
        assertTrue(ov.getBodyHealth() < 100.0 && ov.getEngineHealth() < 100.0);

        // 3. GunProjectileEndEvent raycast past the vehicle damages hull via exact entry point
        double bodyBeforeRay = ov.getBodyHealth();
        FakeGunProjectileEndEvent rayMissIgnored = new FakeGunProjectileEndEvent(
                "ak47", attacker, new Location(world, 0, 65.1, 10), "ENTITY");
        bridge.onGunProjectileEnd(rayMissIgnored);
        assertEquals(bodyBeforeRay, ov.getBodyHealth(), 1e-6, "ENTITY end reason must not double-damage");

        FakeGunProjectileEndEvent rayHit = new FakeGunProjectileEndEvent(
                "ak47", attacker, new Location(world, 0, 65.1, 10), "BLOCK");
        bridge.onGunProjectileEnd(rayHit);
        assertTrue(ov.getBodyHealth() < bodyBeforeRay, "BLOCK-ending ray through vehicle should damage hull");

        // 4. Tire raycast hits tire health
        double tireBefore = ov.getTireHealth();
        Player lowShooter = dummyPlayer(UUID.randomUUID(), new Location(world, 0, 64, -10), new Location(world, 0, 64.3, -10), null);
        FakeGunProjectileEndEvent tireRay = new FakeGunProjectileEndEvent(
                "pistol", lowShooter, new Location(world, 0, 64.3, 10), "BLOCK");
        bridge.onGunProjectileEnd(tireRay);
        assertTrue(ov.getTireHealth() < tireBefore, "Low raycast should hit tires");

        // 5. GunExplodeEvent applies AoE damage within radius
        double bodyBeforeExp = ov.getBodyHealth();
        FakeGunExplodeEvent explode = new FakeGunExplodeEvent(new Location(world, 1.0, 64.0, 0.0), 6.0, 12.0);
        bridge.onGunExplode(explode);
        assertTrue(ov.getBodyHealth() < bodyBeforeExp, "Nearby explosion should damage vehicle");
    }
}
