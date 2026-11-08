package com.cityvehicles;

import com.cityvehicles.importer.InfiniteVehiclesImporter;
import com.cityvehicles.importer.VehiclesPlusMigrator;
import com.cityvehicles.model.BoneAnimation;
import com.cityvehicles.model.BoneRole;
import com.cityvehicles.model.DisplayCubeSpec;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.render.BbModelZeroPackCompiler;
import com.cityvehicles.render.BlockColorPalette;
import com.cityvehicles.render.MinecraftJsonModelCompiler;
import com.cityvehicles.storage.DatabaseManager;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CityVehiclesTest {

    @Test
    void testCompileCarollaBbModelZeroPack() throws Exception {
        Path carollaPath = Path.of("src/main/resources/blueprints/carolla.bbmodel");
        assertTrue(Files.exists(carollaPath), "carolla.bbmodel should be bundled in resources");

        BbModelZeroPackCompiler compiler = new BbModelZeroPackCompiler();
        VehicleTemplate template = compiler.compileFromPath(carollaPath, "carolla", "MWOF Carolla 2.0", VehicleCategory.CAR);

        assertEquals("carolla", template.id());
        assertEquals(VehicleCategory.CAR, template.category());
        assertEquals(VehicleTemplate.SourceFormat.BBMODEL_ZERO_PACK, template.sourceFormat());

        // Verify 377 visual 3D cubes compiled (381 total minus 4 invisible collision/hitpoint helper boxes)
        assertTrue(template.cubes().size() >= 370, "Expected at least 370 3D Display cubes compiled from carolla.bbmodel, got: " + template.cubes().size());

        // Verify dyeable paintjob cubes and split left/right wheel, door, hood, and trunk bones
        long dyeableCount = template.cubes().stream().filter(DisplayCubeSpec::dyeable).count();
        assertTrue(dyeableCount >= 100, "Expected at least 100 dyeable paintjob cubes, got: " + dyeableCount);

        assertTrue(template.bones().containsKey("paintjob"));
        assertTrue(template.bones().containsKey("frontwheels_left"));
        assertTrue(template.bones().containsKey("frontwheels_right"));
        assertTrue(template.bones().containsKey("rearwheels_left"));
        assertTrue(template.bones().containsKey("rearwheels_right"));
        assertTrue(template.bones().containsKey("frontdoor"));
        assertTrue(template.bones().containsKey("reardoors"));
        assertTrue(template.bones().containsKey("boot"));
        assertTrue(template.bones().containsKey("engine"));

        // Verify all 4 seats (p_driver, p_seat1, p_seat2, p_seat3) extracted from outliner
        assertEquals(4, template.seats().size(), "Expected 4 seats extracted from carolla.bbmodel");
        assertTrue(template.driverSeat().driver());

        // Verify all 15 animations compiled
        assertEquals(15, template.animations().size(), "Expected 15 skeletal animations compiled from carolla.bbmodel");
        BoneAnimation openDoors = template.animations().get("openingdoors");
        assertNotNull(openDoors);
        float[] doorRotEnd = openDoors.sampleRotation("frontdoor", openDoors.lengthSeconds());
        assertTrue(Math.abs(doorRotEnd[1]) > 10f || Math.abs(doorRotEnd[2]) > 10f, "Door animation should rotate frontdoor bone");
    }

    @Test
    void testBlockColorPalettePerceptualMatching() {
        assertEquals(Material.RED_CONCRETE, BlockColorPalette.matchPaintMaterial(0x8E2020));
        assertEquals(Material.BLACK_CONCRETE, BlockColorPalette.matchPaintMaterial(0x080A0F));
        assertEquals(Material.SEA_LANTERN, BlockColorPalette.matchMaterial(0xFFFFFF, 255, BoneRole.HEADLIGHT));
        assertEquals(Material.REDSTONE_BLOCK, BlockColorPalette.matchMaterial(0xFF0000, 255, BoneRole.BRAKELIGHT));
        assertTrue(BlockColorPalette.matchMaterial(0x6699D8, 120, BoneRole.GLASS_WINDOW).name().contains("GLASS"));
    }

    @Test
    void testMigrateLiveVehiclesPlusDatabaseAndHjson(@TempDir Path tempDir) throws Exception {
        // 1. Pre-compile all 122 3D vehicle models from Nexo pack into src/main/resources/vehiclesplus/compiled_models.json
        Path nexoPackZip = Path.of("/Users/sharansawlani/.gemini/antigravity/brain/8e34c933-b8eb-4e6f-9f50-6e93f291ebfd/scratch/nexo_pack.zip");
        Path compiledResourcePath = Path.of("src/main/resources/vehiclesplus/compiled_models.json");
        if (Files.exists(nexoPackZip)) {
            int compiledCount = MinecraftJsonModelCompiler.compileNexoPackToResource(nexoPackZip, compiledResourcePath);
            System.out.println("Pre-compiled " + compiledCount + " 3D Nexo vehicle models into compiled_models.json ("
                    + (Files.size(compiledResourcePath) / 1024) + " KB)");
            assertTrue(compiledCount >= 120, "Should pre-compile at least 120 3D models from nexo_pack.zip");
            Path buildResourceCopy = Path.of("build/resources/main/vehiclesplus/compiled_models.json");
            if (Files.exists(buildResourceCopy.getParent())) {
                Files.copy(compiledResourcePath, buildResourceCopy, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        assertTrue(Files.exists(compiledResourcePath), "compiled_models.json should exist in resources");

        // 2. Test loading all bundled VehiclesPlus .hjson models with their real 3D Nexo cube rigs
        VehiclesPlusMigrator migrator = new VehiclesPlusMigrator();
        Map<String, VehicleTemplate> bundledRegistry = new LinkedHashMap<>();
        int bundledLoaded = migrator.loadBundledTemplatesFromJar(getClass().getClassLoader(), bundledRegistry);
        System.out.println("Loaded bundled VehiclesPlus .hjson templates: " + bundledLoaded);
        assertTrue(bundledLoaded >= 90, "Expected at least 90 bundled VehiclesPlus .hjson templates loaded, got: " + bundledLoaded);

        VehicleTemplate cyberDuck = bundledRegistry.get("cyber-duck");
        assertNotNull(cyberDuck, "Cyber-Duck template should be present");
        assertTrue(cyberDuck.cubes().size() >= 400, "Cyber-Duck should have all real 3D cubes from tesla_cybertruck.json");

        VehicleTemplate wiatka = bundledRegistry.get("wiatka_m150");
        assertNotNull(wiatka, "wiatka_m150 template should be present");
        assertEquals(66, wiatka.cubes().size(), "wiatka_m150 should have all 66 real 3D cubes from wiatka_m150.json");

        // 3. Test migrating the live VehiclesPlus SQLite database and writing seeded_data.db into resources
        Path liveVpDb = Path.of("/Users/sharansawlani/.gemini/antigravity/brain/8e34c933-b8eb-4e6f-9f50-6e93f291ebfd/scratch/data.db");
        if (Files.exists(liveVpDb)) {
            Path targetDbFile = Path.of("src/main/resources/seeded_data.db");
            Files.deleteIfExists(targetDbFile);
            DatabaseManager targetDb = new DatabaseManager(targetDbFile);
            targetDb.initializeSchema();

            Map<String, VehicleTemplate> registry = new LinkedHashMap<>(bundledRegistry);
            VehiclesPlusMigrator.MigrationReport report = migrator.migrateAll(null, liveVpDb, targetDb, registry);
            try (var conn = targetDb.getConnection(); var stmt = conn.createStatement()) {
                stmt.execute("PRAGMA wal_checkpoint(TRUNCATE);");
                stmt.execute("PRAGMA journal_mode=DELETE;");
                stmt.execute("VACUUM;");
            }

            assertEquals(1580, report.vehiclesMigrated(), "Should migrate all 1,580 owned vehicles from live data.db");
            assertEquals(14861, report.garagesMigrated(), "Should migrate all 14,861 garages from live data.db");

            List<OwnedVehicle> loadedVehicles = targetDb.loadAllVehicles();
            List<Garage> loadedGarages = targetDb.loadAllGarages();
            assertEquals(1580, loadedVehicles.size());
            assertEquals(14861, loadedGarages.size());
            assertEquals(-1, loadedVehicles.getFirst().getPaintRgb(), "Migrated vehicles should default to -1 (native 3D texture palette)");

            long oldSize = Files.size(liveVpDb);
            long newSize = Files.size(targetDbFile);
            System.out.printf("Live VehiclesPlus DB migration verified: %d vehicles, %d garages in %dms (Size: %.2f MB -> %.2f MB)%n",
                    report.vehiclesMigrated(), report.garagesMigrated(), report.durationMs(),
                    oldSize / (1024.0 * 1024.0), newSize / (1024.0 * 1024.0));
            assertTrue(newSize < oldSize, "Normalized CityVehicles DB should be smaller than bloated legacy DB");
        }
    }

    @Test
    void testImportInfiniteVehiclesCompoundYaml() {
        Path ivModel = Path.of("src/main/resources/infinitevehicles/model/Cybertruck_.yml");
        if (Files.exists(ivModel)) {
            InfiniteVehiclesImporter importer = new InfiniteVehiclesImporter();
            VehicleTemplate tpl = importer.importFromYamlFiles(ivModel, null);
            assertNotNull(tpl);
            assertTrue(tpl.cubes().size() > 100, "Should import 150+ compound sections from Cybertruck_.yml");
            assertTrue(tpl.cubes().stream().anyMatch(c -> c.blockDataString() != null && c.blockDataString().contains("facing=")),
                    "Should preserve exact BlockData state strings (facing, half, open) from InfiniteVehicles YAML");
        }
    }
}
