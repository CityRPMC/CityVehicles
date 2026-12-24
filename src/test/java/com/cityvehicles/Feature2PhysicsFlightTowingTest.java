package com.cityvehicles;

import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.physics.AirMovement;
import com.cityvehicles.physics.DriverHudFormatter;
import com.cityvehicles.physics.PhysicsEngine;
import com.cityvehicles.prefs.PlayerPrefsManager;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class Feature2PhysicsFlightTowingTest {

    private static World fakeWorld(String name) {
        return (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[]{World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "equals" -> args[0] == proxy;
                    case "hashCode" -> name.hashCode();
                    default -> null;
                }
        );
    }

    private static ActiveVehicle makeActive(String id, VehicleCategory cat, World w, double x, double z) {
        VehicleStatSpec stats = VehicleStatSpec.defaultForCategory(cat);
        VehicleTemplate tpl = new VehicleTemplate(id, id, cat, stats,
                List.of(new SeatSpec("driver", 0, true, 0, 0.5, 0, 0f)),
                List.of(), 10_000.0, true, 27, Material.MINECART, null, null, new VisualSpec.ItemParts(List.of()));
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), id, UUID.randomUUID());
        return new ActiveVehicle(ov, tpl, new Location(w, x, 64.0, z));
    }

    @Test
    void testAircraftNeverReverseAndSDescends() {
        // Holding S from standstill must NEVER produce negative speed on planes or helicopters
        assertEquals(0.0, AirMovement.stepAircraftSpeed(VehicleCategory.PLANE, 0.0, 200.0, 2.0, 3.0, false, true), 1e-6);
        assertEquals(0.0, AirMovement.stepAircraftSpeed(VehicleCategory.HELICOPTER, 0.0, 120.0, 2.0, 3.0, false, true), 1e-6);
        // Holding S from low forward speed clamps cleanly to 0.0
        assertEquals(0.0, AirMovement.stepAircraftSpeed(VehicleCategory.PLANE, 1.5, 200.0, 2.0, 3.0, false, true), 1e-6);
        assertEquals(0.0, AirMovement.stepAircraftSpeed(VehicleCategory.HELICOPTER, 1.5, 120.0, 2.0, 3.0, false, true), 1e-6);
        // Holding W accelerates forward cleanly
        assertTrue(AirMovement.stepAircraftSpeed(VehicleCategory.PLANE, 20.0, 200.0, 2.5, 3.0, true, false) > 20.0);

        // Descent via S on helicopter
        assertEquals(-0.24, AirMovement.computeHelicopterVerticalDelta(true, false, true, false, 0.28, 0.24), 1e-6);
        assertEquals(0.28, AirMovement.computeHelicopterVerticalDelta(true, true, false, false, 0.28, 0.24), 1e-6);
        assertEquals(0.0, AirMovement.computeHelicopterVerticalDelta(true, false, false, false, 0.28, 0.24), 1e-6);
        // Descent via S on airborne plane
        assertEquals(-0.28, AirMovement.computePlaneVerticalDelta(true, false, true, false, 90.0, 48.0), 1e-6);
    }

    @Test
    void testSkyCeilingClampAt300() {
        var below = AirMovement.clampToCeiling(180.0, 179.7, 300.0);
        assertEquals(180.0, below.nextY(), 1e-6);
        assertFalse(below.hitCeiling());

        var above = AirMovement.clampToCeiling(300.3, 299.9, 300.0);
        assertEquals(300.0, above.nextY(), 1e-6);
        assertTrue(above.hitCeiling());
    }

    @Test
    void testFlightHudShowsAltitudeMaxAltAndStall() {
        var prefs = PlayerPrefsManager.PlayerPrefs.DEFAULT;
        String stallHud = DriverHudFormatter.formatDriverHud(
                10.0, "1", 80, 100, "", false, 0.0, null, prefs,
                VehicleCategory.PLANE, 140.0, 300.0, 48.0, false);
        assertTrue(stallHud.contains("ALT 140m"));
        assertTrue(stallHud.contains("[STALL]"));

        String ceilingHud = DriverHudFormatter.formatDriverHud(
                90.0, "1", 80, 100, "", false, 0.0, null, prefs,
                VehicleCategory.HELICOPTER, 300.0, 300.0, 0.0, false);
        assertTrue(ceilingHud.contains("ALT 300m"));
        assertTrue(ceilingHud.contains("[MAX ALT]"));

        String takeoffHud = DriverHudFormatter.formatDriverHud(
                55.0, "1", 80, 100, "", false, 0.0, null, prefs,
                VehicleCategory.PLANE, 64.0, 300.0, 48.0, true);
        assertTrue(takeoffHud.contains("[TAKEOFF]"));
    }

    @Test
    void testAutoCancelingTurnSignalsAndHeavyReverseBeep() {
        // Left/Right auto-cancel once engaged and wheel returns near center
        assertTrue(PhysicsEngine.shouldAutoCancelTurnSignal(-1, 0.5f, true));
        assertTrue(PhysicsEngine.shouldAutoCancelTurnSignal(1, -1.0f, true));
        assertFalse(PhysicsEngine.shouldAutoCancelTurnSignal(-1, 0.0f, false));
        assertFalse(PhysicsEngine.shouldAutoCancelTurnSignal(-1, -18.0f, true));
        // Hazards NEVER auto-cancel
        assertFalse(PhysicsEngine.shouldAutoCancelTurnSignal(2, 0.0f, true));

        // Heavy reverse warning chirp vehicles
        assertTrue(PhysicsEngine.isHeavyReverseBeepVehicle("cv_box_truck"));
        assertTrue(PhysicsEngine.isHeavyReverseBeepVehicle("cv_dump_truck"));
        assertTrue(PhysicsEngine.isHeavyReverseBeepVehicle("cv_garbage_truck"));
        assertTrue(PhysicsEngine.isHeavyReverseBeepVehicle("cv_city_bus"));
        assertTrue(PhysicsEngine.isHeavyReverseBeepVehicle("cv_tow_truck"));
        assertTrue(PhysicsEngine.isHeavyReverseBeepVehicle("cv_forklift"));
        assertFalse(PhysicsEngine.isHeavyReverseBeepVehicle("cv_sedan"));
        assertFalse(PhysicsEngine.isHeavyReverseBeepVehicle("cv_kitty_coupe"));
    }

    @Test
    void testSpatialChunkBucketLookupFiltersDistantVehicles() {
        World world = fakeWorld("city");
        ActiveVehicle origin = makeActive("cv_sedan", VehicleCategory.CAR, world, 0.0, 0.0);
        ActiveVehicle neighbor = makeActive("cv_sedan", VehicleCategory.CAR, world, 20.0, 8.0); // chunk (1,0)
        ActiveVehicle far = makeActive("cv_sedan", VehicleCategory.CAR, world, 200.0, 200.0); // chunk (12,12)

        var index = PhysicsEngine.buildSpatialChunkIndex(List.of(origin, neighbor, far));
        var nearby = PhysicsEngine.queryNearbyChunkVehicles(index, "city", 0, 0);
        assertEquals(2, nearby.size());
        assertTrue(nearby.contains(origin));
        assertTrue(nearby.contains(neighbor));
        assertFalse(nearby.contains(far));
    }

    @Test
    void testFeature2ConfigDefaults() {
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(Path.of("src/main/resources/config.yml").toFile());
        assertEquals(300.0, cfg.getDouble("physics.flight.max-altitude-y"), 1e-6);
        assertFalse(cfg.getBoolean("physics.ignition.enabled", true));
        assertTrue(cfg.getBoolean("physics.collisions.car-vs-car-enabled", false));
        assertTrue(cfg.getBoolean("physics.collisions.pedestrian-players-only", false));
        assertFalse(cfg.getBoolean("physics.collisions.block-break-for-drills", true));
        assertEquals(38.0, cfg.getDouble("physics.handling.reverse-max-speed-kmh"), 1e-6);
    }
}
