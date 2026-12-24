package com.cityvehicles;

import com.cityvehicles.enforcement.EnforcementManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.permission.CityPermissions;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class Feature8PoliceEnforcementTest {

    private static VehicleTemplate makeTemplate(String id, VehicleCategory cat) {
        return new VehicleTemplate(
                id, id, cat, VehicleStatSpec.defaultForCategory(cat),
                List.of(new SeatSpec("driver", 0, true, 0, 0.5, 0, 0f)),
                List.of(), 10000.0, true, 0,
                Material.MINECART, null, null, new VisualSpec.ItemParts(List.of())
        );
    }

    @Test
    void testRealisticLicensePlateFormatsAndFleetPrefixes() {
        UUID u = UUID.fromString("12345678-9abc-def0-1234-56789abcdef0");
        String civ = OwnedVehicle.generateRealisticPlate(u, "cv_sedan");
        assertTrue(civ.matches("^[A-HJ-NPR-Z]{3}-\\d{4}$"), "Civilian plate must match LLL-DDDD without I/O/Q: " + civ);
        assertEquals(civ, OwnedVehicle.generateRealisticPlate(u, "cv_sedan"), "Plate generation must be deterministic");

        // Verify no ambiguous I, O, Q across 50 random UUIDs
        for (int i = 0; i < 50; i++) {
            String p = OwnedVehicle.generateRealisticPlate(UUID.randomUUID(), "cv_sedan");
            assertTrue(p.matches("^[A-HJ-NPR-Z]{3}-\\d{4}$"), "Bad plate: " + p);
            assertFalse(p.contains("I") || p.contains("O") || p.contains("Q"));
        }

        assertTrue(OwnedVehicle.generateRealisticPlate(u, "cv_patrol").matches("^PD-\\d{4}$"));
        assertTrue(OwnedVehicle.generateRealisticPlate(u, "cv_interceptor").matches("^PD-\\d{4}$"));
        assertTrue(OwnedVehicle.generateRealisticPlate(u, "cv_police_heli").matches("^PD-\\d{4}$"));
        assertTrue(OwnedVehicle.generateRealisticPlate(u, "cv_swat_truck").matches("^PD-\\d{4}$"));
        assertTrue(OwnedVehicle.generateRealisticPlate(u, "cv_ambulance").matches("^EMS-\\d{3}$"));
        assertTrue(OwnedVehicle.generateRealisticPlate(u, "cv_fire_truck").matches("^FD-\\d{3}$"));
    }

    @Test
    void testTowDropoffRewardPersistsAndOverridesConfigDefault(@TempDir Path tmpDir) {
        EnforcementManager enf = new EnforcementManager(tmpDir, Logger.getAnonymousLogger());
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("impound.tow-dropoff-payout", 250.0);

        assertEquals(250.0, enf.getTowDropoffReward(cfg), 0.01);
        enf.setTowDropoffReward(425.5);
        assertEquals(425.5, enf.getTowDropoffReward(cfg), 0.01);

        EnforcementManager reloaded = new EnforcementManager(tmpDir, Logger.getAnonymousLogger());
        reloaded.load();
        assertEquals(425.5, reloaded.getTowDropoffReward(cfg), 0.01);
    }

    @Test
    void testSpeedRadarForwardConeAndRangeFiltering() {
        VehicleTemplate cruiserTpl = makeTemplate("cv_patrol", VehicleCategory.CAR);
        VehicleTemplate carTpl = makeTemplate("cv_sedan", VehicleCategory.CAR);

        // Yaw 0 faces +Z in Minecraft
        ActiveVehicle cruiser = new ActiveVehicle(
                new OwnedVehicle(UUID.randomUUID(), "cv_patrol", UUID.randomUUID()),
                cruiserTpl, new Location(null, 0, 64, 0, 0f, 0f));

        OwnedVehicle aheadOv = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", UUID.randomUUID());
        aheadOv.setLicensePlate("SPD-9999");
        ActiveVehicle ahead = new ActiveVehicle(aheadOv, carTpl, new Location(null, 2, 64, 20, 0f, 0f));
        ahead.setCurrentSpeedKmh(92.0);

        OwnedVehicle behindOv = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", UUID.randomUUID());
        behindOv.setLicensePlate("BHD-0001");
        ActiveVehicle behind = new ActiveVehicle(behindOv, carTpl, new Location(null, 0, 64, -15, 0f, 0f));
        behind.setCurrentSpeedKmh(120.0);

        OwnedVehicle farOv = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", UUID.randomUUID());
        farOv.setLicensePlate("FAR-0002");
        ActiveVehicle far = new ActiveVehicle(farOv, carTpl, new Location(null, 0, 64, 80, 0f, 0f));
        far.setCurrentSpeedKmh(130.0);

        OwnedVehicle parkedOv = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", UUID.randomUUID());
        parkedOv.setLicensePlate("PRK-0003");
        ActiveVehicle parked = new ActiveVehicle(parkedOv, carTpl, new Location(null, 0, 64, 8, 0f, 0f));
        parked.setCurrentSpeedKmh(0.0);

        Optional<EnforcementManager.RadarReading> reading = EnforcementManager.scanAheadForRadar(
                cruiser, List.of(cruiser, ahead, behind, far, parked), 45.0, 28.0);
        assertTrue(reading.isPresent());
        assertEquals("SPD-9999", reading.get().plate());
        assertEquals(92.0, reading.get().speedKmh(), 0.01);

        // Toggle radar state
        EnforcementManager enf = new EnforcementManager(Path.of("/tmp"), Logger.getAnonymousLogger());
        UUID officer = UUID.randomUUID();
        assertFalse(enf.isRadarEnabled(officer));
        assertTrue(enf.toggleRadar(officer));
        assertTrue(enf.isRadarEnabled(officer));
        assertFalse(enf.toggleRadar(officer));
        assertFalse(enf.isRadarEnabled(officer));
    }

    @Test
    void testEscortedPrisonerTrackingOnActiveVehicle() {
        ActiveVehicle cruiser = new ActiveVehicle(
                new OwnedVehicle(UUID.randomUUID(), "cv_patrol", UUID.randomUUID()),
                makeTemplate("cv_patrol", VehicleCategory.CAR),
                new Location(null, 0, 64, 0));
        UUID officer = UUID.randomUUID();
        UUID suspect = UUID.randomUUID();
        cruiser.trackEscortedPrisoner(officer, suspect);
        var popped = cruiser.popEscortedPrisoners(officer);
        assertEquals(1, popped.size());
        assertTrue(popped.contains(suspect));
        assertTrue(cruiser.popEscortedPrisoners(officer).isEmpty());
    }

    @Test
    void testConfigPluginYmlAndNexoClampBlueprintDefaults() throws Exception {
        try (InputStream cfgIn = getClass().getClassLoader().getResourceAsStream("config.yml");
             InputStream plIn = getClass().getClassLoader().getResourceAsStream("plugin.yml")) {
            assertNotNull(cfgIn);
            assertNotNull(plIn);
            YamlConfiguration cfg = YamlConfiguration.loadConfiguration(new InputStreamReader(cfgIn, StandardCharsets.UTF_8));
            YamlConfiguration pl = YamlConfiguration.loadConfiguration(new InputStreamReader(plIn, StandardCharsets.UTF_8));

            assertFalse(cfg.getBoolean("enforcement.speed-cameras.enabled", true), "Speed cameras must default to disabled");
            assertFalse(cfg.getBoolean("integrations.citypolice.require-on-duty", true), "No on-duty status required");
            assertEquals("wheel_clamp", cfg.getString("enforcement.wheel-clamp.nexo-item-id"));
            assertTrue(cfg.getBoolean("enforcement.wheel-clamp.require-physical-item"));
            assertTrue(cfg.getBoolean("enforcement.wheel-clamp.return-item-on-unclamp"));
            assertEquals(5000.0, cfg.getDouble("enforcement.tickets.max-fine"), 0.01);
            assertEquals(2500.0, cfg.getDouble("impound.max-tow-reward"), 0.01);
            assertTrue(cfg.getStringList("impound.worldguard-regions").contains("impound"));

            assertTrue(pl.contains("permissions." + CityPermissions.POLICE_TICKET));
            assertTrue(pl.contains("permissions." + CityPermissions.POLICE_RADAR));
        }

        Path nexoClamp = Path.of("docs/nexo_wheel_clamp.yml");
        assertTrue(Files.exists(nexoClamp), "docs/nexo_wheel_clamp.yml must exist");
        String yaml = Files.readString(nexoClamp);
        assertTrue(yaml.contains("wheel_clamp"));
    }
}
