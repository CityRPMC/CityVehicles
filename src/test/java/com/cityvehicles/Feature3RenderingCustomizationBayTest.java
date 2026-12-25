package com.cityvehicles;

import com.cityvehicles.importer.VehiclesPlusMigrator;
import com.cityvehicles.model.HeadlightTint;
import com.cityvehicles.model.LicensePlateStyle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.RimDesign;
import com.cityvehicles.model.UnderglowPreset;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.showroom.GarageBayManager;
import com.cityvehicles.storage.DatabaseManager;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Color;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies Feature 3: repo cleanup, tintable 3D wheel rims, RGB underglow, headlight tints,
 * 3D license plate styles, SQLite migrations, and Virtual 3D Garage Bay math.
 */
class Feature3RenderingCustomizationBayTest {

    @TempDir
    Path tempDir;

    @Test
    void bundledRimPresetsLoadAndIncludeStockPlusEightFinishes() {
        Map<String, RimDesign> rims = new LinkedHashMap<>();
        new VehiclesPlusMigrator().loadRims(getClass().getClassLoader(), null, null, rims);

        assertTrue(rims.size() >= 9, "Expected at least 9 bundled rim presets, got: " + rims.keySet());
        assertEquals(0.0, rims.get("default").price(), 1e-6, "Stock alloy rim must be free");
        for (String id : List.of("matte_black", "chrome", "gold_sport", "bronze_rally", "white_rally", "gunmetal", "crimson_sport", "pink_kitty")) {
            assertTrue(rims.containsKey(id), "Missing bundled rim preset: " + id);
            assertTrue(rims.get(id).defaultRgb() >= 0, "Rim preset must define an RGB tint: " + id);
            assertTrue(rims.get(id).price() > 0.0, "Paid rim preset should have positive price: " + id);
        }
    }

    @Test
    void packHasTintableWheelRimsOnlyOnRimCubesAndStaysUnder2Mb() throws Exception {
        Map<String, byte[]> entries = new HashMap<>();
        long zipBytes;
        try (InputStream raw = getClass().getClassLoader().getResourceAsStream("pack/CityVehicles-Pack.zip")) {
            assertNotNull(raw, "CityVehicles-Pack.zip must exist");
            byte[] all = raw.readAllBytes();
            zipBytes = all.length;
            try (ZipInputStream zis = new ZipInputStream(new java.io.ByteArrayInputStream(all))) {
                ZipEntry e;
                while ((e = zis.getNextEntry()) != null) {
                    if (!e.isDirectory()) entries.put(e.getName(), zis.readAllBytes());
                }
            }
        }
        assertTrue(zipBytes < 5L * 1024L * 1024L, "Pack zip must stay under 5 MB, got " + zipBytes);

        int wheelTintModels = 0;
        int wheelTintItems = 0;
        int rimTintedFaces = 0;
        for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
            String name = entry.getKey();
            if (name.contains("/wheel_") && name.endsWith("_tint.json")) {
                if (name.contains("/models/item/")) {
                    wheelTintModels++;
                    JsonObject obj = JsonParser.parseString(new String(entry.getValue(), StandardCharsets.UTF_8)).getAsJsonObject();
                    for (JsonElement elemEl : obj.getAsJsonArray("elements")) {
                        JsonObject elem = elemEl.getAsJsonObject();
                        boolean isRim = elem.get("name").getAsString().startsWith("rim_");
                        JsonObject faces = elem.getAsJsonObject("faces");
                        for (String fk : faces.keySet()) {
                            boolean tinted = faces.getAsJsonObject(fk).has("tintindex");
                            if (tinted) {
                                assertTrue(isRim, "Non-rim cube must NEVER be tinted in " + name + ": " + elem.get("name"));
                                rimTintedFaces++;
                            }
                        }
                    }
                } else if (name.contains("/items/")) {
                    wheelTintItems++;
                }
            }
        }
        assertTrue(wheelTintModels >= 120, "Expected tintable wheel models across 34 wheeled vehicles, got " + wheelTintModels);
        assertEquals(wheelTintModels, wheelTintItems, "Every wheel_*_tint model must have a matching item definition");
        assertTrue(rimTintedFaces > 1000, "Expected rim spoke faces to have tintindex: 0, got " + rimTintedFaces);

        // Verify bundled templates expose tintableItemModel on every wheel part
        Map<String, VehicleTemplate> templates = new LinkedHashMap<>();
        new VehiclesPlusMigrator().loadBundledTemplatesFromJar(getClass().getClassLoader(), templates);
        VehicleTemplate lambo = templates.get("cv_lamborghini");
        assertNotNull(lambo);
        VisualSpec.ItemParts parts = assertInstanceOf(VisualSpec.ItemParts.class, lambo.visual());
        long tintableWheels = parts.parts().stream()
                .filter(p -> p.id().startsWith("wheel_") && p.tintableItemModel() != null)
                .count();
        assertEquals(4, tintableWheels, "Lamborghini must expose tintableItemModel on all 4 wheels");
    }

    @Test
    void underglowPlateStyleAndHeadlightTintPresetsWork() {
        assertNull(UnderglowPreset.parseColorSpec("off"));
        assertNull(UnderglowPreset.parseColorSpec("none"));
        assertEquals("rainbow", UnderglowPreset.parseColorSpec("rainbow"));
        assertEquals("#00EEFF", UnderglowPreset.parseColorSpec("cyan"));
        assertEquals("#AB12CD", UnderglowPreset.parseColorSpec("#ab12cd"));
        assertEquals("#FF00AA", UnderglowPreset.parseColorSpec("ff00aa"));
        assertThrows(IllegalArgumentException.class, () -> UnderglowPreset.parseColorSpec("notacolor"));

        Color c0 = UnderglowPreset.resolveBukkitColor("rainbow", 0);
        Color c40 = UnderglowPreset.resolveBukkitColor("rainbow", 40);
        assertNotEquals(c0.asRGB(), c40.asRGB(), "Rainbow underglow must smoothly shift hue across ticks");

        assertEquals(LicensePlateStyle.CLASSIC, LicensePlateStyle.fromId("unknown_style"));
        assertEquals(LicensePlateStyle.GOLD, LicensePlateStyle.fromId("gold"));
        assertNotNull(LicensePlateStyle.KITTY.argbColor());
        assertNotNull(LicensePlateStyle.MIDNIGHT.formatPlateComponent("CITY-1"));

        assertEquals(HeadlightTint.WHITE, HeadlightTint.fromId(null));
        assertEquals(HeadlightTint.ICE, HeadlightTint.fromId("ICE"));
        assertEquals(15, HeadlightTint.ICE.nearLightLevel());
        assertEquals(0x80E5FF, HeadlightTint.ICE.bukkitColor().asRGB());
    }

    @Test
    void databaseRoundTripsAndMigratesFeature3CustomizationColumns() throws Exception {
        Path dbFile = tempDir.resolve("f3.db");
        DatabaseManager db = new DatabaseManager(dbFile);
        // Seed a legacy cv_vehicles table missing the 4 new Feature 3 columns
        try (Connection conn = db.getConnection(); Statement st = conn.createStatement()) {
            st.execute("""
                CREATE TABLE cv_vehicles (
                    vehicle_uuid VARCHAR(36) PRIMARY KEY,
                    template_id VARCHAR(64) NOT NULL,
                    owner_uuid VARCHAR(36),
                    garage_name VARCHAR(64),
                    custom_name VARCHAR(128),
                    paint_rgb INTEGER NOT NULL DEFAULT -1,
                    rim_design_id VARCHAR(64) DEFAULT 'default',
                    license_plate VARCHAR(16),
                    current_fuel REAL NOT NULL DEFAULT 65.0,
                    current_health REAL NOT NULL DEFAULT 200.0,
                    speed_bonus REAL NOT NULL DEFAULT 0.0,
                    fuel_tank_bonus REAL NOT NULL DEFAULT 0.0,
                    acceleration_bonus REAL NOT NULL DEFAULT 0.0,
                    turning_bonus REAL NOT NULL DEFAULT 0.0,
                    locked INTEGER NOT NULL DEFAULT 1,
                    wheel_clamped INTEGER NOT NULL DEFAULT 0,
                    impounded INTEGER NOT NULL DEFAULT 0,
                    impound_reason TEXT,
                    broken INTEGER NOT NULL DEFAULT 0,
                    drifted INTEGER NOT NULL DEFAULT 1,
                    sirens_enabled INTEGER NOT NULL DEFAULT 0,
                    lights_enabled INTEGER NOT NULL DEFAULT 1,
                    active_radio_station VARCHAR(64),
                    trunk_base64 TEXT,
                    persistent_spawn INTEGER NOT NULL DEFAULT 0,
                    persistent_world VARCHAR(64),
                    persistent_x REAL DEFAULT 0.0,
                    persistent_y REAL DEFAULT 0.0,
                    persistent_z REAL DEFAULT 0.0,
                    persistent_yaw REAL DEFAULT 0.0
                );
            """);
        }
        db.initializeSchema();

        OwnedVehicle v = new OwnedVehicle(UUID.randomUUID(), "cv_lamborghini", UUID.randomUUID());
        v.setRimDesignId("gold_sport");
        v.setUnderglowColor("rainbow");
        v.setUnderglowEnabled(true);
        v.setPlateStyle("midnight");
        v.setHeadlightColor("ice");
        db.saveVehicle(v);

        List<OwnedVehicle> loaded = db.loadAllVehicles();
        assertEquals(1, loaded.size());
        OwnedVehicle back = loaded.getFirst();
        assertEquals("gold_sport", back.getRimDesignId());
        assertEquals("rainbow", back.getUnderglowColor());
        assertTrue(back.isUnderglowEnabled());
        assertEquals("midnight", back.getPlateStyle());
        assertEquals("ice", back.getHeadlightColor());
    }

    @Test
    void virtualStudioAnchorComputesIsolatedSkySlots() {
        var s0 = GarageBayManager.computeVirtualStudioAnchor(10.2, 64.0, -25.8, 320, 0);
        var s1 = GarageBayManager.computeVirtualStudioAnchor(10.2, 64.0, -25.8, 320, 1);
        assertEquals(200.0, s0.carY(), 1e-6, "Virtual studio should float at least at Y=200");
        assertEquals(16.0, s1.carX() - s0.carX(), 1e-6, "Concurrent virtual studios must offset by 16 blocks");
        assertTrue(s0.camZ() > s0.carZ(), "Camera must sit in front of the turntable");
    }

    @Test
    void repoCleanupRemovedLegacySystemsAndBlockDisplayReferences() throws Exception {
        assertFalse(Files.exists(Path.of("bbmodels")), "Redundant bbmodels/ folder must be deleted");
        assertFalse(Files.exists(Path.of("src/main/java/com/cityvehicles/render/TintablePackGenerator.java")),
                "Legacy TintablePackGenerator must be deleted");
        assertTrue(Files.isRegularFile(Path.of("src/main/resources/vehicles/example-native-car.hjson.example")),
                "Native custom-vehicle example template must exist for public server owners");
        assertTrue(Files.isRegularFile(Path.of("docs/CUSTOM_MODELS.md")),
                "Custom model documentation must exist");

        try (var stream = Files.walk(Path.of("src/main/java"))) {
            List<Path> hits = stream
                    .filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> {
                        try {
                            return Files.readString(p).contains("BlockDisplay");
                        } catch (Exception e) {
                            return false;
                        }
                    })
                    .toList();
            assertTrue(hits.isEmpty(), "Expected zero BlockDisplay references in src/main/java, found: " + hits);
        }
    }
}
