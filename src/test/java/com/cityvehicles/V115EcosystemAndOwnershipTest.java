package com.cityvehicles;

import com.cityvehicles.enforcement.EnforcementManager;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.physics.PhysicsEngine;
import com.cityvehicles.storage.DatabaseManager;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permissible;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class V115EcosystemAndOwnershipTest {

    private static Player mockPlayer(UUID uuid, Map<String, Boolean> perms) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uuid;
                    case "hasPermission" -> perms.getOrDefault((String) args[0], false);
                    case "isPermissionSet" -> perms.containsKey((String) args[0]);
                    case "getEffectivePermissions" -> perms.entrySet().stream()
                            .map(e -> new PermissionAttachmentInfo((Permissible) proxy, e.getKey(), null, e.getValue()))
                            .collect(java.util.stream.Collectors.toSet());
                    case "equals" -> args[0] == proxy;
                    case "hashCode" -> uuid.hashCode();
                    default -> null;
                }
        );
    }

    private static VehicleTemplate sampleTemplate(String id, VehicleCategory cat, String roleGroup) {
        return new VehicleTemplate(
                id, id, cat,
                VehicleStatSpec.defaultForCategory(cat),
                List.of(),
                List.of(),
                1000.0,
                true,
                0,
                org.bukkit.Material.MINECART,
                null,
                null,
                new VisualSpec.ItemParts(List.of()),
                null,
                roleGroup,
                null
        );
    }

    @Test
    void testStrictDriverOwnershipAndSharedDrivers() {
        UUID ownerId = UUID.randomUUID();
        UUID sharedId = UUID.randomUUID();
        UUID strangerId = UUID.randomUUID();

        OwnedVehicle car = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", ownerId);
        Player owner = mockPlayer(ownerId, Map.of("cityvehicles.ride.*", true));
        Player shared = mockPlayer(sharedId, Map.of("cityvehicles.ride.*", true));
        Player stranger = mockPlayer(strangerId, Map.of("cityvehicles.ride.*", true));

        assertTrue(CityPermissions.canDriveOwnedVehicle(owner, car, null));
        assertFalse(CityPermissions.canDriveOwnedVehicle(shared, car, null));
        assertFalse(CityPermissions.canDriveOwnedVehicle(stranger, car, null));

        assertTrue(car.addSharedDriver(sharedId));
        assertFalse(car.addSharedDriver(ownerId));
        assertTrue(CityPermissions.canDriveOwnedVehicle(shared, car, null));
        assertTrue(CityPermissions.hasVehicleAccess(shared, car, null, com.cityvehicles.model.GaragePermission.LOCK));
        assertFalse(CityPermissions.hasVehicleAccess(shared, car, null, com.cityvehicles.model.GaragePermission.REMOVE));
        assertFalse(CityPermissions.canDriveOwnedVehicle(stranger, car, null));

        assertTrue(car.removeSharedDriver(sharedId));
        assertFalse(CityPermissions.canDriveOwnedVehicle(shared, car, null));

        // Regression test: migrated VehiclesPlus garages often define a "default" role containing RIDE & OPEN_TRUNK.
        // Non-members must NEVER inherit the "default" role and must NOT be able to drive or open the trunk.
        com.cityvehicles.model.Garage migrated = new com.cityvehicles.model.Garage("Owner", "Owner's Garage", ownerId, true);
        migrated.getRoles().put("default", java.util.EnumSet.of(
                com.cityvehicles.model.GaragePermission.RIDE,
                com.cityvehicles.model.GaragePermission.OPEN_TRUNK
        ));
        migrated.getRoles().put("member", java.util.EnumSet.of(
                com.cityvehicles.model.GaragePermission.RIDE,
                com.cityvehicles.model.GaragePermission.OPEN_TRUNK,
                com.cityvehicles.model.GaragePermission.LOCK
        ));
        migrated.getMemberRoles().put(ownerId, "owner");
        migrated.getMemberRoles().put(sharedId, "member");

        assertTrue(CityPermissions.canDriveOwnedVehicle(owner, car, migrated));
        assertTrue(CityPermissions.canDriveOwnedVehicle(shared, car, migrated));
        assertFalse(CityPermissions.canDriveOwnedVehicle(stranger, car, migrated));
        assertFalse(migrated.hasPermission(strangerId, com.cityvehicles.model.GaragePermission.OPEN_TRUNK));
        assertFalse(migrated.hasPermission(strangerId, com.cityvehicles.model.GaragePermission.RIDE));
    }

    @Test
    void testCategoryPermissionsAndNumericLimits() {
        VehicleTemplate plane = sampleTemplate("cv_prop_plane", VehicleCategory.PLANE, null);
        VehicleTemplate car = sampleTemplate("cv_sedan", VehicleCategory.CAR, null);

        Player pilot = mockPlayer(UUID.randomUUID(), Map.of(
                "cityvehicles.ride.*", false,
                "cityvehicles.ride.aircraft", true,
                "cityvehicles.garage.limit.25", true,
                "cityvehicles.active.5", true
        ));
        Player citizen = mockPlayer(UUID.randomUUID(), Map.of(
                "cityvehicles.ride.*", true,
                "cityvehicles.ride.aircraft", false
        ));

        assertTrue(CityPermissions.canDriveVehicle(pilot, plane));
        assertFalse(CityPermissions.canDriveVehicle(pilot, car));
        assertFalse(CityPermissions.canDriveVehicle(citizen, plane));
        assertTrue(CityPermissions.canDriveVehicle(citizen, car));

        assertEquals(25, CityPermissions.resolveGarageVehicleLimit(pilot, 10));
        assertEquals(5, CityPermissions.resolveActiveVehicleLimit(pilot, 2));
        assertEquals(10, CityPermissions.resolveGarageVehicleLimit(citizen, 10));
    }

    @Test
    void testDatabaseRoundTripForSharedDriversAndMetadata(@TempDir Path tmpDir) throws Exception {
        DatabaseManager db = new DatabaseManager(tmpDir.resolve("test_v115.db"), Logger.getAnonymousLogger());
        db.initializeSchema();

        UUID owner = UUID.randomUUID();
        UUID friend = UUID.randomUUID();
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_porsche", owner);
        ov.setLicensePlate("CITY-15");
        ov.addSharedDriver(friend);
        ov.setKeyGeneration(3);
        ov.setImpoundedAtMs(1_700_000_000_000L);
        ov.setImpoundHoldUntilMs(1_700_003_600_000L);
        ov.setImpoundZoneId("downtown_lot");
        ov.setRegistrationExpiresMs(1_800_000_000_000L);
        ov.setInsuredUntilMs(1_800_000_086_400L);
        ov.setInsuranceClaimUsed(true);

        db.saveVehicle(ov);
        List<OwnedVehicle> loaded = db.loadAllVehicles();
        assertEquals(1, loaded.size());

        OwnedVehicle back = loaded.getFirst();
        assertEquals("CITY-15", back.getLicensePlate());
        assertTrue(back.isSharedDriver(friend));
        assertEquals(3, back.getKeyGeneration());
        assertEquals(1_700_000_000_000L, back.getImpoundedAtMs());
        assertEquals(1_700_003_600_000L, back.getImpoundHoldUntilMs());
        assertEquals("downtown_lot", back.getImpoundZoneId());
        assertEquals(1_800_000_000_000L, back.getRegistrationExpiresMs());
        assertEquals(1_800_000_086_400L, back.getInsuredUntilMs());
        assertTrue(back.isInsuranceClaimUsed());
    }

    @Test
    void testTrailerFollowYawMath() {
        assertEquals(0f, PhysicsEngine.computeTrailerFollowYaw(0, 10, 0, 0, 45f), 0.1f);
        assertEquals(90f, PhysicsEngine.computeTrailerFollowYaw(-10, 0, 0, 0, 0f), 0.1f);
        assertEquals(-90f, PhysicsEngine.computeTrailerFollowYaw(10, 0, 0, 0, 0f), 0.1f);
        assertEquals(33f, PhysicsEngine.computeTrailerFollowYaw(5, 5, 5, 5, 33f), 0.01f);
    }

    @Test
    void testSpeedCameraTriggerSirenExemptionAndCooldown(@TempDir Path tmpDir) {
        EnforcementManager em = new EnforcementManager(tmpDir, Logger.getAnonymousLogger());
        EnforcementManager.SpeedCamera cam = new EnforcementManager.SpeedCamera("cam1", "world", 10, 64, 10, 15, 60, 300);
        UUID carId = UUID.randomUUID();
        long t0 = 100_000L;

        assertFalse(em.canTriggerCamera(cam, carId, "world", 10, 64, 10, 55, false, t0));
        assertFalse(em.canTriggerCamera(cam, carId, "world", 10, 64, 10, 110, true, t0));
        assertTrue(em.canTriggerCamera(cam, carId, "world", 10, 64, 10, 95, false, t0));
        assertFalse(em.canTriggerCamera(cam, carId, "world", 10, 64, 10, 95, false, t0 + 5_000L));
        assertTrue(em.canTriggerCamera(cam, carId, "world", 10, 64, 10, 95, false, t0 + 31_000L));
        assertEquals(50.0, CityTaxesBridge.calculateSalesTax(1000.0, 5.0), 0.001);
    }
}
