package com.cityvehicles;

import com.cityvehicles.economy.RentalLeaseManager;
import com.cityvehicles.enforcement.EnforcementManager;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleSoundSpec;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.physics.PhysicsEngine;
import com.cityvehicles.storage.DatabaseManager;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class V115EcosystemAndOwnershipTest {

    private static Player mockPlayer(UUID uuid, Map<String, Boolean> perms) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> {
                    return switch (method.getName()) {
                        case "getUniqueId" -> uuid;
                        case "hasPermission" -> {
                            String node = (String) args[0];
                            yield perms.getOrDefault(node, false);
                        }
                        case "isPermissionSet" -> {
                            String node = (String) args[0];
                            yield perms.containsKey(node);
                        }
                        case "getEffectivePermissions" -> perms.entrySet().stream()
                                .map(e -> new PermissionAttachmentInfo((org.bukkit.permissions.Permissible) proxy, e.getKey(), null, e.getValue()))
                                .collect(java.util.stream.Collectors.toSet());
                        case "equals" -> args[0] == proxy;
                        case "hashCode" -> uuid.hashCode();
                        default -> null;
                    };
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
        assertFalse(car.addSharedDriver(ownerId), "Owner should not be duplicated into sharedDrivers");
        assertTrue(CityPermissions.canDriveOwnedVehicle(shared, car, null));
        assertTrue(CityPermissions.hasVehicleAccess(shared, car, null, GaragePermission.LOCK));
        assertFalse(CityPermissions.hasVehicleAccess(shared, car, null, GaragePermission.REMOVE));
        assertFalse(CityPermissions.canDriveOwnedVehicle(stranger, car, null));

        assertTrue(car.removeSharedDriver(sharedId));
        assertFalse(CityPermissions.canDriveOwnedVehicle(shared, car, null));
    }

    @Test
    void testCategoryPermissionsAndNumericLimits() {
        VehicleTemplate plane = sampleTemplate("cv_prop_plane", VehicleCategory.PLANE, null);
        VehicleTemplate car = sampleTemplate("cv_sedan", VehicleCategory.CAR, null);

        Player pilot = mockPlayer(UUID.randomUUID(), Map.of(
                "cityvehicles.ride.*", false,
                "cityvehicles.ride.aircraft", true,
                "cityvehicles.garage.limit.25", true,
                "cityvehicles.lease.limit.4", true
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
        assertEquals(4, CityPermissions.resolveLeaseLimit(pilot, 2));
        assertEquals(10, CityPermissions.resolveGarageVehicleLimit(citizen, 10));
    }

    @Test
    void testDatabaseRoundTripForSharedDriversRentalsAndLeases(@TempDir Path tmpDir) throws Exception {
        DatabaseManager db = new DatabaseManager(tmpDir.resolve("test_v115.db"), Logger.getAnonymousLogger());
        db.initializeSchema();

        UUID owner = UUID.randomUUID();
        UUID friend = UUID.randomUUID();
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_porsche", owner);
        ov.setLicensePlate("CITY-15");
        ov.addSharedDriver(friend);
        ov.setRentalExpiresAtMs(1_800_000_000_000L);
        ov.setRentalCorpName("ApexRentals");
        ov.setLeased(true);
        ov.setLeaseRemainingBalance(4500.50);
        ov.setLeaseInstallmentAmount(750.00);
        ov.setLeaseNextDueMs(1_800_000_086_400L);
        ov.setLeaseMissedPayments(1);
        ov.setRepoFlagged(true);
        ov.setLeaseCorpName("CityBank");

        db.saveVehicle(ov);
        List<OwnedVehicle> loaded = db.loadAllVehicles();
        assertEquals(1, loaded.size());

        OwnedVehicle back = loaded.getFirst();
        assertEquals("CITY-15", back.getLicensePlate());
        assertTrue(back.isSharedDriver(friend));
        assertEquals(1_800_000_000_000L, back.getRentalExpiresAtMs());
        assertEquals("ApexRentals", back.getRentalCorpName());
        assertTrue(back.isLeased());
        assertEquals(4500.50, back.getLeaseRemainingBalance(), 0.01);
        assertEquals(750.00, back.getLeaseInstallmentAmount(), 0.01);
        assertEquals(1, back.getLeaseMissedPayments());
        assertTrue(back.isRepoFlagged());
        assertEquals("CityBank", back.getLeaseCorpName());
    }

    @Test
    void testTrailerFollowYawMath() {
        // Hitch directly north (+Z) of towed car -> yaw 0
        assertEquals(0f, PhysicsEngine.computeTrailerFollowYaw(0, 10, 0, 0, 45f), 0.1f);
        // Hitch directly west (-X) of towed car -> yaw +90
        assertEquals(90f, PhysicsEngine.computeTrailerFollowYaw(-10, 0, 0, 0, 0f), 0.1f);
        // Hitch directly east (+X) of towed car -> yaw -90
        assertEquals(-90f, PhysicsEngine.computeTrailerFollowYaw(10, 0, 0, 0, 0f), 0.1f);
        // Zero delta keeps fallback yaw
        assertEquals(33f, PhysicsEngine.computeTrailerFollowYaw(5, 5, 5, 5, 33f), 0.01f);
    }

    @Test
    void testSpeedCameraTriggerSirenExemptionAndCooldown(@TempDir Path tmpDir) {
        EnforcementManager em = new EnforcementManager(tmpDir, Logger.getAnonymousLogger());
        EnforcementManager.SpeedCamera cam = new EnforcementManager.SpeedCamera("cam1", "world", 10, 64, 10, 15, 60, 300);
        UUID carId = UUID.randomUUID();
        long t0 = 100_000L;

        assertFalse(em.canTriggerCamera(cam, carId, "world", 10, 64, 10, 55, false, t0), "Below limit");
        assertFalse(em.canTriggerCamera(cam, carId, "world", 10, 64, 10, 110, true, t0), "Siren exempt");
        assertTrue(em.canTriggerCamera(cam, carId, "world", 10, 64, 10, 95, false, t0), "Should trigger");
        assertFalse(em.canTriggerCamera(cam, carId, "world", 10, 64, 10, 95, false, t0 + 5_000L), "Cooldown active");
        assertTrue(em.canTriggerCamera(cam, carId, "world", 10, 64, 10, 95, false, t0 + 31_000L), "Cooldown expired");
        assertEquals(50.0, CityTaxesBridge.calculateSalesTax(1000.0, 5.0), 0.001);
    }

    @Test
    void testLeasePaymentAndDefaultRepoTransitions() {
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_luxury_suv", UUID.randomUUID());
        ov.setLeased(true);
        ov.setLeaseRemainingBalance(2000.0);
        ov.setLeaseInstallmentAmount(500.0);
        long now = 1_000_000L;

        assertFalse(RentalLeaseManager.applyMissedLeasePayment(ov, 2, 86_400_000L, now));
        assertEquals(1, ov.getLeaseMissedPayments());
        assertFalse(ov.isRepoFlagged());

        assertTrue(RentalLeaseManager.applyMissedLeasePayment(ov, 2, 86_400_000L, now + 86_400_000L));
        assertEquals(2, ov.getLeaseMissedPayments());
        assertTrue(ov.isRepoFlagged());

        RentalLeaseManager.applyLeasePaymentState(ov, 1500.0, 86_400_000L, now + 100_000_000L);
        assertEquals(1500.0, ov.getLeaseRemainingBalance(), 0.01);
        assertEquals(0, ov.getLeaseMissedPayments());
        assertFalse(ov.isRepoFlagged());

        RentalLeaseManager.applyLeasePaymentState(ov, 0.0, 86_400_000L, now + 200_000_000L);
        assertFalse(ov.isLeased());
        assertEquals(0.0, ov.getLeaseRemainingBalance(), 0.01);
    }
}
