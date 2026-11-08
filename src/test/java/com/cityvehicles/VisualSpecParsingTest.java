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
 * Verifies that VehiclesPlus skins and ModelEngine blocks are parsed into pack-rendered visuals.
 */
class VisualSpecParsingTest {

    @Test
    void vehiclesPlusSkinBecomesItemPart() {
        Map<String, VehicleTemplate> registry = new LinkedHashMap<>();
        new VehiclesPlusMigrator().loadBundledTemplatesFromJar(getClass().getClassLoader(), registry);

        VehicleTemplate cyberDuck = registry.get("cyber-duck");
        assertNotNull(cyberDuck);
        VisualSpec.ItemParts parts = assertInstanceOf(VisualSpec.ItemParts.class, cyberDuck.visual());
        assertEquals(1, parts.parts().size());
        assertEquals(243, parts.parts().getFirst().customModelData());
        // Raw VehiclesPlus seat offsets are kept; the renderer adds the armor-stand seat height.
        assertEquals(-1.0, cyberDuck.seats().getFirst().yOffset(), 1e-9);

        long withVisual = registry.values().stream().filter(t -> t.visual() != null).count();
        assertTrue(withVisual >= 100, "Expected nearly all VehiclesPlus templates to use pack visuals, got " + withVisual);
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
        assertEquals(2, tpl.seats().size());
        assertEquals(100.0, tpl.stats().baseMaxSpeedKmh(), 1e-9);
    }
}
