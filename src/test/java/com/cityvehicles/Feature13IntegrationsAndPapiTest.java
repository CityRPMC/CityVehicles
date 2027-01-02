package com.cityvehicles;

import com.cityvehicles.integration.BridgeLogger;
import com.cityvehicles.integration.CityHealthBridge;
import com.cityvehicles.integration.CityVehiclesExpansion;
import com.cityvehicles.integration.ReflectiveHook;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.prefs.PlayerPrefsManager;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for Feature 13 (F15): shared {@link ReflectiveHook}, {@link BridgeLogger} failure tracking,
 * verified {@link CityHealthBridge} injury selection & config defaults, MPH-standardized PlaceholderAPI
 * values + new placeholders, and {@code docs/PLACEHOLDERS.md}.
 */
class Feature13IntegrationsAndPapiTest {

    @Test
    void testReflectiveHookAndBridgeLoggerFailureTracking() {
        assertNull(ReflectiveHook.findEnabledPlugin("CityHealth"), "Headless test server has no Bukkit plugins");
        assertNull(ReflectiveHook.findClass("does.not.exist.FakePlugin"));
        assertNull(ReflectiveHook.findMethod(null, "anything"));

        Class<?> strCls = ReflectiveHook.findClass("java.lang.String");
        assertNotNull(strCls);
        Method upper = ReflectiveHook.findMethod(strCls, "toUpperCase");
        assertNotNull(upper);
        assertEquals("CITYRP", ReflectiveHook.invoke("TestBridge", "toUpperCase", upper, "cityrp"));

        BridgeLogger.clearAll();
        // Force a reflective invocation failure (wrong arg type)
        Object failRes = ReflectiveHook.invoke("TestBridge", "badCall", upper, "cityrp", "unexpectedArg");
        assertNull(failRes);
        String logged = BridgeLogger.getLastFailure("TestBridge");
        assertNotNull(logged);
        assertTrue(logged.contains("badCall"));
        BridgeLogger.clearAll();
        assertNull(BridgeLogger.getLastFailure("TestBridge"));
    }

    @Test
    void testCityHealthInjurySelectionAndConfigDefaults() throws Exception {
        assertEquals(List.of("broken_leg", "bleeding", "broken_arm"),
                CityHealthBridge.selectInjuryCandidates(40.0, 35.0, true));
        assertEquals(List.of("broken_leg", "broken_arm", "bleeding"),
                CityHealthBridge.selectInjuryCandidates(120.0, 72.0, false));
        assertEquals(List.of("bleeding", "broken_arm"),
                CityHealthBridge.selectInjuryCandidates(85.0, 72.0, false));

        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(Path.of("src/main/resources/config.yml").toFile());
        assertTrue(cfg.getBoolean("integrations.cityhealth.crash-injuries-enabled", false));
        assertEquals(65.0, cfg.getDouble("integrations.cityhealth.crash-speed-threshold-mph"), 1e-6);
        assertEquals(35.0, cfg.getDouble("integrations.cityhealth.pedestrian-speed-threshold-mph"), 1e-6);
        assertEquals(0.08, cfg.getDouble("integrations.cityhealth.crash-injury-chance"), 1e-6);
        assertEquals(180L, cfg.getLong("integrations.cityhealth.crash-injury-cooldown-seconds"));
        assertTrue(cfg.getBoolean("integrations.cityhealth.ambulance-stabilization-enabled", false));

        assertTrue(CityHealthBridge.shouldAllowTraumaRoll(10_000L, null, null, 3_000L, 180_000L));
        assertFalse(CityHealthBridge.shouldAllowTraumaRoll(12_999L, 10_000L, null, 3_000L, 180_000L));
        assertTrue(CityHealthBridge.shouldAllowTraumaRoll(13_000L, 10_000L, null, 3_000L, 180_000L));
        assertFalse(CityHealthBridge.shouldAllowTraumaRoll(189_999L, 10_000L, 10_000L, 3_000L, 180_000L));
        assertTrue(CityHealthBridge.shouldAllowTraumaRoll(190_000L, 10_000L, 10_000L, 3_000L, 180_000L));
    }

    @Test
    void testPlaceholderApiMphEverywhereNewPlaceholdersAndDocs() throws Exception {
        UUID owner = UUID.randomUUID();
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", owner);
        ov.setOdometerKm(100.0);
        ov.setWheelClamped(true);
        ov.setPlateStyle("classic");
        ov.setUnderglowColor("rainbow");
        ov.setUnderglowEnabled(true);

        VehicleTemplate tpl = new VehicleTemplate(
                "cv_sedan", "City Sedan", VehicleCategory.CAR,
                VehicleStatSpec.defaultForCategory(VehicleCategory.CAR),
                List.of(new SeatSpec("driver", 0, true, 0, 0.5, 0, 0f)),
                List.of(), 10000.0, true, 0, Material.MINECART,
                null, null, new VisualSpec.ItemParts(List.of())
        );
        ActiveVehicle active = new ActiveVehicle(ov, tpl, new Location(null, 0, 64, 0));
        active.setCurrentSpeedKmh(100.0);
        active.setCruiseSpeedKmh(80.0);

        PlayerPrefsManager.PlayerPrefs prefs = new PlayerPrefsManager.PlayerPrefs(
                PlayerPrefsManager.SpeedUnit.MPH, PlayerPrefsManager.HudMode.COMPACT, false);

        // Speed & distance standardized to MPH / miles
        assertEquals("62", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "speed", prefs));
        assertEquals("62", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "speed_mph", prefs));
        assertEquals("62", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "speed_preferred", prefs));
        assertEquals("50", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "cruise_speed", prefs));
        assertEquals("50", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "cruise_speed_mph", prefs));
        assertEquals("62.1", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "odometer", prefs));
        assertEquals("62.1", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "odometer_mi", prefs));
        assertEquals("mph", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "speed_unit", prefs));

        // New placeholders
        assertEquals("COMPACT", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "hud_mode", prefs));
        assertEquals("COMPACT", CityVehiclesExpansion.resolveVehiclePlaceholder(null, "hud_mode", prefs));
        assertEquals("true", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "clamped", prefs));
        assertEquals("false", CityVehiclesExpansion.resolveVehiclePlaceholder(null, "clamped", prefs));
        assertNotEquals("-", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "plate_style", prefs));
        assertEquals("-", CityVehiclesExpansion.resolveVehiclePlaceholder(null, "plate_style", prefs));
        assertNotEquals("Off", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "underglow", prefs));
        assertEquals("Off", CityVehiclesExpansion.resolveVehiclePlaceholder(null, "underglow", prefs));

        // Docs exist and list key placeholders
        Path docs = Path.of("docs/PLACEHOLDERS.md");
        assertTrue(Files.exists(docs));
        String md = Files.readString(docs);
        for (String ph : List.of("%cityvehicles_speed%", "%cityvehicles_cruise_speed%", "%cityvehicles_odometer%",
                "%cityvehicles_clamped%", "%cityvehicles_hud_mode%", "%cityvehicles_plate_style%",
                "%cityvehicles_underglow%", "%cityvehicles_rentals_count%")) {
            assertTrue(md.contains(ph), "docs/PLACEHOLDERS.md missing placeholder: " + ph);
        }
    }
}
