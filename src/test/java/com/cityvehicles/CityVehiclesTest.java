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
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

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

    @Test
    void testPhase1UnifiedFleetPackTemplatesAndDeduplication() throws Exception {
        VehiclesPlusMigrator migrator = new VehiclesPlusMigrator();
        Map<String, VehicleTemplate> registry = new LinkedHashMap<>();
        int loaded = migrator.loadBundledTemplatesFromJar(getClass().getClassLoader(), registry);

        assertEquals(166, loaded, "Expected 166 bundled templates (104 VehiclesPlus + 62 fleet), got: " + loaded);

        // Kart deduplication: 3 unique kept, 12 color clones absent
        assertTrue(registry.containsKey("ar_comet_kart"));
        assertTrue(registry.containsKey("ar_hornet_kart"));
        assertTrue(registry.containsKey("ar_volt_kart"));
        for (String clone : List.of(
                "ar_arctic_kart", "ar_bubblegum_kart", "ar_carbon_kart", "ar_cobalt_kart",
                "ar_ember_kart", "ar_emerald_kart", "ar_lagoon_kart", "ar_lilac_kart",
                "ar_lime_kart", "ar_scarlet_kart", "ar_solar_kart", "ar_ultraviolet_kart"
        )) {
            assertFalse(registry.containsKey(clone), "Deduplicated kart clone must be absent: " + clone);
        }

        // Verify all 62 fleet vehicles have native rigs and role gating
        VehicleTemplate patrol = registry.get("cv_patrol");
        assertNotNull(patrol);
        assertEquals("police", patrol.requiredRoleGroup());
        assertTrue(patrol.isNativeRig());
        assertNotNull(patrol.iconItemModel());

        VehicleTemplate engine = registry.get("cv_engine");
        assertNotNull(engine);
        assertEquals("fire", engine.requiredRoleGroup());

        VehicleTemplate ambulance = registry.get("cv_ambulance");
        assertNotNull(ambulance);
        assertEquals("hospital", ambulance.requiredRoleGroup());

        VehicleTemplate tram = registry.get("cv_tram");
        assertNotNull(tram);
        assertEquals("transit", tram.requiredRoleGroup());

        VehicleTemplate comet = registry.get("ar_comet_kart");
        assertNull(comet.requiredRoleGroup());
        assertTrue(comet.isNativeRig());
        VisualSpec.ItemParts cometParts = assertInstanceOf(VisualSpec.ItemParts.class, comet.visual());
        assertNotNull(cometParts.parts().getFirst().tintableItemModel());

        // Verify unified CityVehicles-Pack.zip contains every itemModel/tintableItemModel/iconItemModel
        Set<String> packEntries = new HashSet<>();
        try (InputStream rawIn = getClass().getClassLoader().getResourceAsStream("pack/CityVehicles-Pack.zip")) {
            assertNotNull(rawIn, "Unified pack/CityVehicles-Pack.zip must be bundled");
            try (ZipInputStream zis = new ZipInputStream(rawIn)) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    packEntries.add(entry.getName());
                }
            }
        }
        assertTrue(packEntries.size() >= 2000, "Unified pack should have >= 2000 entries, got: " + packEntries.size());

        int verifiedRefs = 0;
        for (VehicleTemplate tpl : registry.values()) {
            if (!tpl.isNativeRig()) continue;
            if (tpl.iconItemModel() != null) {
                String p = "assets/" + tpl.iconItemModel().getNamespace() + "/items/" + tpl.iconItemModel().getKey() + ".json";
                assertTrue(packEntries.contains(p), "Missing iconItemModel in pack: " + p + " for " + tpl.id());
                verifiedRefs++;
            }
            if (tpl.visual() instanceof VisualSpec.ItemParts ip) {
                for (VisualSpec.ItemPart part : ip.parts()) {
                    if (part.itemModel() != null) {
                        String p = "assets/" + part.itemModel().getNamespace() + "/items/" + part.itemModel().getKey() + ".json";
                        assertTrue(packEntries.contains(p), "Missing itemModel in pack: " + p + " for " + tpl.id());
                        verifiedRefs++;
                    }
                    if (part.tintableItemModel() != null) {
                        String p = "assets/" + part.tintableItemModel().getNamespace() + "/items/" + part.tintableItemModel().getKey() + ".json";
                        assertTrue(packEntries.contains(p), "Missing tintableItemModel in pack: " + p + " for " + tpl.id());
                        verifiedRefs++;
                    }
                }
            }
        }
        assertTrue(verifiedRefs >= 400, "Expected >= 400 verified fleet item refs in pack, got: " + verifiedRefs);
    }

    @Test
    void testRoleGatedPermissionsDoNotLeakToWildcard() {
        VehiclesPlusMigrator migrator = new VehiclesPlusMigrator();
        Map<String, VehicleTemplate> registry = new LinkedHashMap<>();
        migrator.loadBundledTemplatesFromJar(getClass().getClassLoader(), registry);

        VehicleTemplate comet = registry.get("ar_comet_kart");
        VehicleTemplate patrol = registry.get("cv_patrol");
        VehicleTemplate engine = registry.get("cv_engine");
        VehicleTemplate ambulance = registry.get("cv_ambulance");
        VehicleTemplate tram = registry.get("cv_tram");

        // Regular player with cityvehicles.buy.* ONLY
        Player civilian = fakePlayerWithPerms(Map.of("cityvehicles.buy.*", true));
        assertTrue(CityPermissions.canBuyVehicle(civilian, comet), "Wildcard should allow civilian kart");
        assertFalse(CityPermissions.canBuyVehicle(civilian, patrol), "Wildcard must NOT grant police cruiser");
        assertFalse(CityPermissions.canBuyVehicle(civilian, engine), "Wildcard must NOT grant fire engine");
        assertFalse(CityPermissions.canBuyVehicle(civilian, ambulance), "Wildcard must NOT grant ambulance");
        assertFalse(CityPermissions.canBuyVehicle(civilian, tram), "Wildcard must NOT grant tram");

        // Officer with cityvehicles.buy.police
        Player officer = fakePlayerWithPerms(Map.of("cityvehicles.buy.*", true, "cityvehicles.buy.police", true));
        assertTrue(CityPermissions.canBuyVehicle(officer, patrol), "Police role node should grant police cruiser");
        assertFalse(CityPermissions.canBuyVehicle(officer, engine), "Police role node must NOT grant fire engine");

        // Explicit per-vehicle allow/deny always overrides role & wildcard
        Player explicitAllow = fakePlayerWithPerms(Map.of("cityvehicles.buy.cv_patrol", true));
        assertTrue(CityPermissions.canBuyVehicle(explicitAllow, patrol));
        Player explicitDeny = fakePlayerWithPerms(Map.of("cityvehicles.buy.police", true, "cityvehicles.buy.cv_patrol", false));
        assertFalse(CityPermissions.canBuyVehicle(explicitDeny, patrol));
    }

    private static Player fakePlayerWithPerms(Map<String, Boolean> perms) {
        Map<String, Boolean> copy = new HashMap<>(perms);
        return (Player) Proxy.newProxyInstance(
                CityVehiclesTest.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("isPermissionSet".equals(name) && args != null && args.length == 1) {
                        return copy.containsKey(String.valueOf(args[0]));
                    }
                    if ("hasPermission".equals(name) && args != null && args.length == 1) {
                        return Boolean.TRUE.equals(copy.get(String.valueOf(args[0])));
                    }
                    if ("getUniqueId".equals(name)) {
                        return UUID.nameUUIDFromBytes("test-player".getBytes(StandardCharsets.UTF_8));
                    }
                    return null;
                }
        );
    }
}
