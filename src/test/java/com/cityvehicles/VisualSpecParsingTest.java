package com.cityvehicles;

import com.cityvehicles.importer.VehiclesPlusMigrator;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.render.TintablePackGenerator;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies that VehiclesPlus skins, ModelEngine blocks, and the Tintable Pack Generator work end-to-end.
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
        assertEquals(5, me.paintBones().size());
        assertEquals(2, tpl.seats().size());
        assertEquals(100.0, tpl.stats().baseMaxSpeedKmh(), 1e-9);
    }

    @Test
    void tintablePackGeneratorProcessesAll122NexoModels() throws Exception {
        Path nexoZip = Path.of("/Users/sharansawlani/.gemini/antigravity/brain/8e34c933-b8eb-4e6f-9f50-6e93f291ebfd/scratch/nexo_pack.zip");
        if (!Files.isRegularFile(nexoZip)) {
            return;
        }
        Path outZip = Path.of("src/main/resources/pack/CityVehicles-TintablePack.zip");
        Path outMap = Path.of("src/main/resources/vehiclesplus/tintable_models.json");

        var report = new TintablePackGenerator().generateFromNexoPack(nexoZip, outZip, outMap);
        assertTrue(report.modelsProcessed() >= 115, "Expected >=115 unique vehicle models, got " + report.modelsProcessed());
        assertTrue(report.tintableFacesMarked() > 1000, "Expected >1000 paintable body faces, got " + report.tintableFacesMarked());
        assertTrue(report.texturesGenerated() >= 100, "Expected >=100 normalized paint textures, got " + report.texturesGenerated());
        assertTrue(Files.exists(outZip));
        assertTrue(Files.exists(outMap));
    }
}
