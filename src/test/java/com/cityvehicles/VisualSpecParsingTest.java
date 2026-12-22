package com.cityvehicles;

import com.cityvehicles.importer.VehiclesPlusMigrator;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies the 62-vehicle fleet-only native rig standard and optional ModelEngine blueprint parsing.
 */
class VisualSpecParsingTest {

    @Test
    void fleetOnlyNativeRigsLoadCleanly() {
        Map<String, VehicleTemplate> registry = new LinkedHashMap<>();
        int loaded = new VehiclesPlusMigrator().loadBundledTemplatesFromJar(getClass().getClassLoader(), registry);

        assertEquals(62, loaded, "Expected exactly 62 bundled fleet templates (no legacy VehiclesPlus templates)");
        assertFalse(registry.containsKey("cyber-duck"), "Legacy VehiclesPlus templates must be removed");

        long nativeCount = registry.values().stream().filter(VehicleTemplate::isNativeRig).count();
        assertEquals(62, nativeCount, "All 62 bundled fleet templates must use native ItemDisplay rigs");

        VehicleTemplate patrol = registry.get("cv_patrol");
        assertNotNull(patrol);
        VisualSpec.ItemParts patrolParts = assertInstanceOf(VisualSpec.ItemParts.class, patrol.visual());
        assertTrue(patrolParts.parts().size() >= 6);
    }

    @Test
    void modelEngineExampleParses() throws Exception {
        String hjson;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("vehicles/example-modelengine-car.hjson.example")) {
            assertNotNull(in);
            hjson = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        VehicleTemplate tpl = new VehiclesPlusMigrator().parseHjsonTemplateFromString(hjson, "example");
        assertEquals("example_meg_car", tpl.id());
        VisualSpec.ModelEngine me = assertInstanceOf(VisualSpec.ModelEngine.class, tpl.visual());
        assertEquals("example_car", me.modelId());
        assertEquals("drive", me.driveAnimation());
        assertEquals("door_close", me.doorCloseAnimation());
        assertEquals(3, me.steeringBones().size());
        assertEquals(5, me.paintBones().size());
        assertEquals(2, tpl.seats().size());
        assertEquals(100.0, tpl.stats().baseMaxSpeedKmh(), 1e-9);
    }
}
