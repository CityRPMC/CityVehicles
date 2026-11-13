package com.cityvehicles;

import com.cityvehicles.importer.VehiclesPlusMigrator;
import com.cityvehicles.model.BoneRole;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.RimDesign;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleSoundSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.render.BlockColorPalette;
import com.cityvehicles.storage.DatabaseManager;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CityVehiclesTest {

    @Test
    void testBundledVehiclesPlusTemplatesSoundsWheelsAndRims() {
        VehiclesPlusMigrator migrator = new VehiclesPlusMigrator();
        Map<String, VehicleTemplate> registry = new LinkedHashMap<>();
        int loaded = migrator.loadBundledTemplatesFromJar(getClass().getClassLoader(), registry);

        assertTrue(loaded >= 100, "Expected >= 100 bundled .hjson templates, got: " + loaded);

        // Verify legacy & color codes are stripped cleanly from display names
        for (VehicleTemplate tpl : registry.values()) {
            assertFalse(tpl.displayName().contains("&c") || tpl.displayName().contains("§"),
                    "Display name should strip legacy color codes: " + tpl.displayName());
            long driverCount = tpl.seats().stream().filter(SeatSpec::driver).count();
            assertEquals(1, driverCount, "Every template must have exactly 1 driver seat: " + tpl.id());
        }

        // Verify sounds, horn, and exhaust parsed from .hjson
        long withEngineSounds = registry.values().stream()
                .filter(t -> t.sounds().idle() != null || t.sounds().driving() != null)
                .count();
        assertTrue(withEngineSounds >= 50, "Expected >= 50 templates with custom engine sound loops, got: " + withEngineSounds);

        // Verify default rim loads cleanly
        Map<String, RimDesign> rims = new LinkedHashMap<>();
        migrator.loadRims(getClass().getClassLoader(), null, null, rims);
        assertTrue(rims.containsKey("default"), "Bundled default.hjson rim should load");
    }

    @Test
    void testTurretPlaneAndWheelHjsonFeatures() {
        String tankHjson = """
                {
                  name: test_tank
                  displayName: "&cHeavy &7Battle Tank"
                  typeId: tanks
                  exitWhileMoving: false
                  typeStrategies: [
                    { liftoffSpeed: 62.5 }
                  ]
                  sounds: {
                    idle: { sound: tank.idle, volume: 1.0, pitch: 0.9, duration: 2.0 }
                    driving: { sound: BLOCK_NOTE_BLOCK_BASS, volume: 1.0, pitch: 0.8, duration: 1.0 }
                  }
                  horn: {
                    enabled: true
                    sound: { sound: car.horn, volume: 1.2, pitch: 1.0 }
                  }
                  exhaust: {
                    enabled: true
                    particle: SMOKE_LARGE
                    xoffset: -2.1
                    yoffset: 0.6
                    zoffset: -0.5
                  }
                  parts: [
                    { type: skin, item: { material: LEATHER_BOOTS, custommodeldata: 243 } }
                    { type: wheel, xoffset: 1.4, yoffset: -0.4, zoffset: 0.9, steering: true }
                    { type: wheel, xoffset: -1.4, yoffset: -0.4, zoffset: 0.9, steering: false }
                    { type: seat, xoffset: 0.5, yoffset: -0.8, zoffset: 0.4, steer: true }
                    { type: turretseat, xoffset: -0.4, yoffset: 0.2, zoffset: 0.0, steer: false, controllingTurret: main_cannon }
                    { type: turret, identifier: main_cannon, explosionSize: 3.5, ammo: { material: FIRE_CHARGE }, item: { material: LEATHER_BOOTS, custommodeldata: 244 } }
                  ]
                }
                """;
        VehicleTemplate tpl = new VehiclesPlusMigrator().parseHjsonTemplateFromString(tankHjson, "test_tank");
        assertEquals("Heavy Battle Tank", tpl.displayName());
        assertEquals(VehicleCategory.TANK, tpl.category());
        assertFalse(tpl.stats().exitWhileMoving());
        assertEquals(62.5, tpl.stats().liftoffSpeedKmh(), 1e-6);
        assertEquals("tank.idle", tpl.sounds().idle().soundKey());
        assertTrue(tpl.sounds().driving().soundKey().contains("note_block.bass"));
        assertTrue(tpl.sounds().hornEnabled());
        assertTrue(tpl.sounds().exhaustEnabled());
        assertEquals(-0.5, tpl.sounds().exhaustLocalX(), 1e-6);
        assertEquals(-2.1, tpl.sounds().exhaustLocalZ(), 1e-6);

        assertEquals(2, tpl.seats().size());
        assertTrue(tpl.seats().get(0).driver());
        assertTrue(tpl.seats().get(1).isTurretGunner());
        assertEquals("main_cannon", tpl.seats().get(1).controllingTurretId());

        VisualSpec.ItemParts parts = assertInstanceOf(VisualSpec.ItemParts.class, tpl.visual());
        assertEquals(4, parts.parts().size());
        assertEquals(1, parts.parts().stream().filter(p -> p.role() == BoneRole.FRONT_WHEEL).count());
        assertEquals(1, parts.parts().stream().filter(p -> p.role() == BoneRole.REAR_WHEEL).count());
        VisualSpec.ItemPart turret = parts.parts().stream().filter(p -> p.role() == BoneRole.TURRET_YAW).findFirst().orElseThrow();
        assertEquals(Material.FIRE_CHARGE, turret.ammoMaterial());
        assertEquals(3.5f, turret.explosionPower(), 1e-4f);
    }

    @Test
    void testMigrateLiveVehiclesPlusDatabaseIntoTempDir(@TempDir Path tempDir) throws Exception {
        Path liveVpDb = Path.of("/Users/sharansawlani/.gemini/antigravity/brain/8e34c933-b8eb-4e6f-9f50-6e93f291ebfd/scratch/data.db");
        if (!Files.isRegularFile(liveVpDb)) {
            return;
        }
        Path targetDbFile = tempDir.resolve("migrated_cityvehicles.db");
        DatabaseManager targetDb = new DatabaseManager(targetDbFile);
        targetDb.initializeSchema();

        VehiclesPlusMigrator migrator = new VehiclesPlusMigrator();
        Map<String, VehicleTemplate> registry = new LinkedHashMap<>();
        migrator.loadBundledTemplatesFromJar(getClass().getClassLoader(), registry);

        VehiclesPlusMigrator.MigrationReport report = migrator.migrateAll(null, liveVpDb, targetDb, registry);
        assertEquals(1580, report.vehiclesMigrated(), "Should migrate all 1,580 owned vehicles");
        assertTrue(report.emptyGaragesSkipped() > 14000, "Should skip 14,000+ empty placeholder garages");
        assertTrue(report.garagesMigrated() > 400 && report.garagesMigrated() < 1000,
                "Should keep only active garages, got: " + report.garagesMigrated());

        List<OwnedVehicle> loadedVehicles = targetDb.loadAllVehicles();
        List<Garage> loadedGarages = targetDb.loadAllGarages();
        assertEquals(1580, loadedVehicles.size());
        assertEquals(report.garagesMigrated(), loadedGarages.size());

        long withResolvedOwner = loadedVehicles.stream().filter(v -> v.getOwnerUuid() != null).count();
        assertEquals(1325, withResolvedOwner, "All 1,325 garage-linked vehicles must resolve their owner UUID");

        // Verify async dirty queue + shutdown flush round-trip
        UUID testId = UUID.randomUUID();
        OwnedVehicle newCar = new OwnedVehicle(testId, "cyber-duck", UUID.randomUUID());
        newCar.setPaintRgb(0x1976D2);
        targetDb.queueSaveVehicle(newCar);
        targetDb.shutdownAndFlush(null, null);

        List<OwnedVehicle> afterAsync = targetDb.loadAllVehicles();
        assertEquals(1581, afterAsync.size());
    }

    @Test
    void testPermissionsAndColorPaletteHelpers() {
        assertEquals("cityvehicles.buy.cyber-duck", CityPermissions.nodeFor("buy", "Cyber-Duck"));
        assertEquals("car.idle", VehicleSoundSpec.normalizeSoundKey("car.idle"));
        assertEquals(Material.RED_CONCRETE, BlockColorPalette.matchPaintMaterial(0x8E2020));
        assertEquals(Material.BLACK_CONCRETE, BlockColorPalette.matchPaintMaterial(0x080A0F));
    }
}
