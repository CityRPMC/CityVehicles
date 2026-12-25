package com.cityvehicles;

import com.cityvehicles.integration.CityCorpBridge;
import com.cityvehicles.integration.CityMarriageBridge;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VipFxWrap;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.permission.VehicleAccessPolicy;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for Feature 12 (F7): atomic {@link CityPermissions.PermissionContext} snapshot,
 * full {@code canDriveOwnedVehicle} access-path matrix, transfer/showroom permissions,
 * cleaned {@code plugin.yml} LuckPerms tree, and {@code docs/PERMISSIONS.md}.
 */
class Feature12PermissionsLuckPermsTest {

    @AfterEach
    void cleanupContext() {
        CityPermissions.resetDefaults();
    }

    @Test
    void testCanDriveOwnedVehicleFullAccessMatrix() {
        UUID ownerId = UUID.randomUUID();
        UUID sharedId = UUID.randomUUID();
        UUID spouseId = UUID.randomUUID();
        UUID garageRiderId = UUID.randomUUID();
        UUID garageLockOnlyId = UUID.randomUUID();
        UUID corpMemberId = UUID.randomUUID();
        UUID lesseeId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        UUID strangerId = UUID.randomUUID();

        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", ownerId);
        ov.setGarageName("shared_team");
        ov.addSharedDriver(sharedId);

        Garage sharedGarage = new Garage("shared_team", "Shared Team", ownerId, false);
        sharedGarage.getRoles().put("rider", java.util.EnumSet.of(GaragePermission.RIDE));
        sharedGarage.getRoles().put("lock_only", java.util.EnumSet.of(GaragePermission.LOCK));
        sharedGarage.getMemberRoles().put(garageRiderId, "rider");
        sharedGarage.getMemberRoles().put(garageLockOnlyId, "lock_only");

        // 1. Owner, 2. Shared driver, 4. Garage RIDE vs LOCK, 6. Admin, 8. Stranger
        assertTrue(CityPermissions.canDriveOwnedVehicle(mockPlayer(ownerId, Map.of()), ov, sharedGarage));
        assertTrue(CityPermissions.canDriveOwnedVehicle(mockPlayer(sharedId, Map.of()), ov, sharedGarage));
        assertTrue(CityPermissions.canDriveOwnedVehicle(mockPlayer(garageRiderId, Map.of()), ov, sharedGarage));
        assertFalse(CityPermissions.canDriveOwnedVehicle(mockPlayer(garageLockOnlyId, Map.of()), ov, sharedGarage));
        assertTrue(CityPermissions.canDriveOwnedVehicle(mockPlayer(adminId, Map.of("cityvehicles.admin", true)), ov, sharedGarage));
        assertFalse(CityPermissions.canDriveOwnedVehicle(mockPlayer(strangerId, Map.of()), ov, sharedGarage));

        // 3. Spouse access respects shareWithSpouse toggle
        CityMarriageBridge marriageBridge = new CityMarriageBridge();
        marriageBridge.setTestSnapshot(Map.of(ownerId, Set.of(spouseId), spouseId, Set.of(ownerId)));
        CityPermissions.configureMarriageBridge(marriageBridge, false);
        assertFalse(CityPermissions.canDriveOwnedVehicle(mockPlayer(spouseId, Map.of()), ov, sharedGarage));
        CityPermissions.configureMarriageBridge(marriageBridge, true);
        assertTrue(CityPermissions.canDriveOwnedVehicle(mockPlayer(spouseId, Map.of()), ov, sharedGarage));
        assertFalse(CityPermissions.canDriveOwnedVehicle(mockPlayer(strangerId, Map.of()), ov, sharedGarage));

        // 5. Corporate fleet corp:<name> membership via CityCorpBridge
        OwnedVehicle corpCar = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", ownerId);
        corpCar.setGarageName("corp:acme");
        CityCorpBridge corpBridge = new CityCorpBridge() {
            @Override
            public boolean isCorpMember(UUID playerUuid, String corpName) {
                return "acme".equalsIgnoreCase(corpName) && corpMemberId.equals(playerUuid);
            }
        };
        CityPermissions.configureBridges(null, corpBridge, false);
        assertTrue(CityPermissions.canDriveOwnedVehicle(mockPlayer(corpMemberId, Map.of()), corpCar, null));
        assertFalse(CityPermissions.canDriveOwnedVehicle(mockPlayer(strangerId, Map.of()), corpCar, null));

        // 7. Active rental override (lessee allowed, owner blocked while lended out)
        CityPermissions.setAccessPolicy(new VehicleAccessPolicy() {
            @Override
            public Boolean overrideDrive(Player player, OwnedVehicle vehicle) {
                if (lesseeId.equals(player.getUniqueId())) return true;
                if (ownerId.equals(player.getUniqueId())) return false;
                return null;
            }

            @Override
            public Boolean overrideAccess(Player player, OwnedVehicle vehicle, GaragePermission perm) {
                return null;
            }

            @Override
            public boolean isTitleLocked(OwnedVehicle vehicle) {
                return true;
            }

            @Override
            public String describeLock(OwnedVehicle vehicle) {
                return "Currently rented";
            }
        });
        assertTrue(CityPermissions.canDriveOwnedVehicle(mockPlayer(lesseeId, Map.of()), ov, sharedGarage));
        assertFalse(CityPermissions.canDriveOwnedVehicle(mockPlayer(ownerId, Map.of()), ov, sharedGarage));
        assertTrue(CityPermissions.isTitleLocked(ov));
    }

    @Test
    void testPermissionContextResetAndTransferShowroomGating() {
        CityPermissions.setKeysGrantDriving(true);
        CityPermissions.configureMarriageBridge(new CityMarriageBridge(), true);
        assertTrue(CityPermissions.isKeysGrantDriving());
        assertTrue(CityPermissions.isShareWithSpouse());

        CityPermissions.resetDefaults();
        assertSame(CityPermissions.PermissionContext.EMPTY, CityPermissions.getContext());
        assertFalse(CityPermissions.isKeysGrantDriving());
        assertFalse(CityPermissions.isShareWithSpouse());
        assertNull(CityPermissions.getPoliceBridge());
        assertNull(CityPermissions.getCorpBridge());
        assertNull(CityPermissions.getAccessPolicy());

        Player allowed = mockPlayer(UUID.randomUUID(), Map.of(
                CityPermissions.TRANSFER, true,
                CityPermissions.SHOWROOM, true
        ));
        Player denied = mockPlayer(UUID.randomUUID(), Map.of(
                CityPermissions.TRANSFER, false,
                CityPermissions.SHOWROOM, false
        ));
        Player admin = mockPlayer(UUID.randomUUID(), Map.of(CityPermissions.ADMIN, true));

        assertTrue(CityPermissions.canTransfer(allowed));
        assertTrue(CityPermissions.canListShowroom(allowed));
        assertFalse(CityPermissions.canTransfer(denied));
        assertFalse(CityPermissions.canListShowroom(denied));
        assertTrue(CityPermissions.canTransfer(admin));
        assertTrue(CityPermissions.canListShowroom(admin));

        // Optional granular permissions: pump.manage, charger.manage, bay, plate.lookup
        Player granularAllow = mockPlayer(UUID.randomUUID(), Map.of(
                CityPermissions.PUMP_MANAGE, true,
                CityPermissions.CHARGER_MANAGE, true,
                CityPermissions.BAY, true,
                CityPermissions.PLATE_LOOKUP, true
        ));
        Player granularDeny = mockPlayer(UUID.randomUUID(), Map.of(
                CityPermissions.PUMP_MANAGE, false,
                CityPermissions.CHARGER_MANAGE, false,
                CityPermissions.BAY, false,
                CityPermissions.PLATE_LOOKUP, false
        ));
        Player policeOfficer = mockPlayer(UUID.randomUUID(), Map.of(CityPermissions.POLICE, true));

        assertTrue(CityPermissions.canManagePump(granularAllow));
        assertTrue(CityPermissions.canManageCharger(granularAllow));
        assertTrue(CityPermissions.canUseBay(granularAllow));
        assertTrue(CityPermissions.canLookupPlate(granularAllow));

        assertFalse(CityPermissions.canManagePump(granularDeny));
        assertFalse(CityPermissions.canManageCharger(granularDeny));
        assertFalse(CityPermissions.canUseBay(granularDeny));
        assertFalse(CityPermissions.canLookupPlate(granularDeny));

        assertTrue(CityPermissions.canLookupPlate(policeOfficer));
        assertTrue(CityPermissions.canManagePump(admin));
        assertTrue(CityPermissions.canManageCharger(admin));
        assertTrue(CityPermissions.canUseBay(admin));
        assertTrue(CityPermissions.canLookupPlate(admin));
    }

    @Test
    void testPluginYmlTreeCleanupRolesAndDocs() throws Exception {
        YamlConfiguration pl = YamlConfiguration.loadConfiguration(Path.of("src/main/resources/plugin.yml").toFile());

        // Dead nodes must all be removed
        List<String> deadNodes = List.of(
                "cityvehicles.fuel",
                "cityvehicles.rent",
                "cityvehicles.lease",
                "cityvehicles.lease.limit.2",
                "cityvehicles.police.siren",
                "cityvehicles.tow.repo",
                "cityvehicles.mechanic.craft",
                "cityvehicles.mechanic.install",
                "cityvehicles.mechanic.repair",
                "cityvehicles.corp.fleet",
                "cityvehicles.corp.dealership",
                "cityvehicles.corp.rental"
        );
        for (String dead : deadNodes) {
            assertFalse(pl.contains("permissions." + dead), "Dead node must be removed from plugin.yml: " + dead);
        }

        // Tow and police nodes must be role-assigned (default: op)
        assertEquals("op", pl.getString("permissions.cityvehicles.tow.default"));
        assertEquals("op", pl.getString("permissions.cityvehicles.tow.flatbed.default"));
        assertEquals("op", pl.getString("permissions.cityvehicles.tow.impound_dropoff.default"));
        assertEquals("op", pl.getString("permissions.cityvehicles.police.ticket.default"));
        assertEquals("op", pl.getString("permissions.cityvehicles.police.radar.default"));

        // New transfer/showroom + granular nodes
        assertEquals("true", pl.getString("permissions.cityvehicles.transfer.default"));
        assertEquals("true", pl.getString("permissions.cityvehicles.showroom.default"));
        assertEquals("true", pl.getString("permissions.cityvehicles.pump.manage.default"));
        assertEquals("true", pl.getString("permissions.cityvehicles.charger.manage.default"));
        assertEquals("true", pl.getString("permissions.cityvehicles.bay.default"));
        assertEquals("op", pl.getString("permissions.cityvehicles.plate.lookup.default"));

        // Full role-group coverage
        for (String role : List.of("police", "fire", "hospital", "transit")) {
            for (String action : List.of("buy", "spawn", "ride", "tune")) {
                assertTrue(pl.contains("permissions.cityvehicles." + action + "." + role),
                        "Missing role node: cityvehicles." + action + "." + role);
            }
        }

        // Category nodes declared
        for (String cat : List.of("car", "bike", "aircraft", "boat")) {
            assertTrue(pl.contains("permissions.cityvehicles.ride." + cat), "Missing ride category: " + cat);
        }

        // All 11 wrap research nodes present
        for (String fxId : VipFxWrap.allIds()) {
            assertTrue(pl.contains("permissions.cityvehicles.wrap.research." + fxId),
                    "Missing wrap research node: " + fxId);
        }

        // LuckPerms docs exist and include key groups
        Path docs = Path.of("docs/PERMISSIONS.md");
        assertTrue(Files.exists(docs));
        String md = Files.readString(docs);
        for (String group : List.of("default", "tow", "mechanic", "police", "fire", "hospital", "transit", "artist", "admin")) {
            assertTrue(md.contains(group), "docs/PERMISSIONS.md missing group: " + group);
        }
    }

    private static Player mockPlayer(UUID id, Map<String, Boolean> perms) {
        return (Player) java.lang.reflect.Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "isPermissionSet" -> perms.containsKey((String) args[0]);
                    case "hasPermission" -> Boolean.TRUE.equals(perms.get((String) args[0]));
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == double.class) return 0.0;
        return null;
    }
}
