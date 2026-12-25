package com.cityvehicles;

import com.cityvehicles.fuel.EvChargerManager;
import com.cityvehicles.fuel.FuelPumpManager;
import com.cityvehicles.importer.VehiclesPlusMigrator;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.physics.PhysicsEngine;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class Feature6FuelPumpsEvChargersTest {

    @TempDir
    Path tempDir;

    @Test
    void testAll69VehiclesFuelTypesAndBoostedHeavyAviationTanks() {
        Map<String, VehicleTemplate> templates = new LinkedHashMap<>();
        new VehiclesPlusMigrator().loadBundledTemplatesFromJar(getClass().getClassLoader(), templates);
        assertEquals(69, templates.size());

        for (VehicleTemplate tpl : templates.values()) {
            String ft = tpl.stats().fuelTypeId();
            if ("cv_bicycle".equals(tpl.id())) {
                assertEquals("NONE", ft);
                assertEquals(0.0, tpl.stats().baseFuelTankLiters(), 1e-6);
                assertEquals(0.0, tpl.stats().fuelConsumptionRate(), 1e-6);
            } else if ("cv_cybertruck".equals(tpl.id()) || "cv_bionic5".equals(tpl.id())
                    || "cv_bummer_ev".equals(tpl.id()) || "cv_tycoon_ev".equals(tpl.id())
                    || "cv_minisub".equals(tpl.id()) || "cv_dump_truck".equals(tpl.id())) {
                assertEquals("ELECTRIC", ft);
            } else {
                assertEquals("GASOLINE", ft, "Expected unified GASOLINE on " + tpl.id());
            }
        }

        assertEquals(82.0, templates.get("cv_bionic5").stats().baseFuelTankLiters(), 1e-6);
        assertEquals(115.0, templates.get("cv_bummer_ev").stats().baseFuelTankLiters(), 1e-6);
        assertEquals(96.0, templates.get("cv_tycoon_ev").stats().baseFuelTankLiters(), 1e-6);
        assertEquals(110.0, templates.get("cv_minisub").stats().baseFuelTankLiters(), 1e-6);
        assertEquals(220.0, templates.get("cv_biplane").stats().baseFuelTankLiters(), 1e-6);
        assertEquals(360.0, templates.get("cv_vestra").stats().baseFuelTankLiters(), 1e-6);

        // Verify boosted heavy & aviation tank sizes
        assertEquals(120.0, templates.get("cv_delivery_van").stats().baseFuelTankLiters(), 1e-6);
        assertEquals(160.0, templates.get("cv_ambulance").stats().baseFuelTankLiters(), 1e-6);
        assertEquals(160.0, templates.get("cv_tow_truck").stats().baseFuelTankLiters(), 1e-6);
        assertEquals(180.0, templates.get("cv_box_truck").stats().baseFuelTankLiters(), 1e-6);
        assertEquals(220.0, templates.get("cv_fire_truck").stats().baseFuelTankLiters(), 1e-6);
        assertEquals(220.0, templates.get("cv_garbage_truck").stats().baseFuelTankLiters(), 1e-6);
        assertEquals(240.0, templates.get("cv_dump_truck").stats().baseFuelTankLiters(), 1e-6);
        assertEquals(260.0, templates.get("cv_city_bus").stats().baseFuelTankLiters(), 1e-6);
        assertEquals(260.0, templates.get("cv_prop_plane").stats().baseFuelTankLiters(), 1e-6);
        assertEquals(300.0, templates.get("cv_helicopter").stats().baseFuelTankLiters(), 1e-6);
        assertEquals(340.0, templates.get("cv_police_heli").stats().baseFuelTankLiters(), 1e-6);
        assertEquals(450.0, templates.get("cv_private_jet").stats().baseFuelTankLiters(), 1e-6);
        assertEquals("GASOLINE", templates.get("cv_forklift").stats().fuelTypeId());
    }

    @Test
    void testPartialMinetorioGasolineLoreReplacement() {
        List<String> updated = VehicleItemManager.replaceGasolineLitersInLore(
                List.of("Type: gasoline", "Amount: 50.0L"), 32.4);
        assertEquals(List.of("Type: gasoline", "Amount: 32.4L"), updated);
        assertEquals(32.4, VehicleItemManager.parseGasolineLitersFromLore(updated), 1e-6);

        List<String> appended = VehicleItemManager.replaceGasolineLitersInLore(
                List.of("Type: gasoline"), 18.0);
        assertEquals(List.of("Type: gasoline", "Amount: 18.0L"), appended);
    }

    @Test
    void testStockedFuelPumpDepositConsumeTrustAndPersistence() {
        UUID owner = UUID.randomUUID();
        UUID friend = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();

        FuelPumpManager mgr = new FuelPumpManager(tempDir, null);
        var pump = mgr.addPlayerPump("city", 10, 64, 10, owner, 4.75, 100.0);
        assertFalse(pump.isUnlimited());
        assertEquals(0.0, pump.stockLiters(), 1e-6);

        double added = mgr.depositStock(pump, 60.0);
        assertEquals(60.0, added, 1e-6);
        pump = mgr.getPump("city", 10, 64, 10).orElseThrow();
        double added2 = mgr.depositStock(pump, 80.0);
        assertEquals(40.0, added2, 1e-6, "Stock must clamp cleanly to maxStockLiters");

        pump = mgr.getPump("city", 10, 64, 10).orElseThrow();
        mgr.consumeStock(pump, 25.0);
        pump = mgr.getPump("city", 10, 64, 10).orElseThrow();
        pump = mgr.updatePumpConfig(pump, 5.25, "ShellCorp", true, friend, null);

        assertTrue(FuelPumpManager.isFreeFuelFor(owner, pump));
        assertTrue(FuelPumpManager.isFreeFuelFor(friend, pump));
        assertFalse(FuelPumpManager.isFreeFuelFor(stranger, pump));

        FuelPumpManager reloaded = new FuelPumpManager(tempDir, null);
        reloaded.load();
        var r = reloaded.getPump("city", 10, 64, 10).orElseThrow();
        assertEquals(owner, r.ownerUuid());
        assertEquals(5.25, r.pricePerLiter(), 1e-6);
        assertEquals(75.0, r.stockLiters(), 1e-6);
        assertEquals("ShellCorp", r.corpName());
        assertTrue(r.freeForTrusted());
        assertTrue(r.trustedPlayers().contains(friend));
    }

    @Test
    void testEvChargerBatteryFlagFreeForNetworkAndPersistence() {
        UUID owner = UUID.randomUUID();
        UUID friend = UUID.randomUUID();
        UUID networkMember = UUID.randomUUID();
        UUID outsider = UUID.randomUUID();

        EvChargerManager mgr = new EvChargerManager(tempDir, null);
        var ch = mgr.addPlayerCharger("city", 20, 65, 30, 5.0, owner, 2.50, true);
        ch = mgr.updateChargerConfig(ch, 2.50, "VoltCorp", true, friend, null);

        assertTrue(EvChargerManager.isFreeChargingFor(owner, ch, false));
        assertTrue(EvChargerManager.isFreeChargingFor(friend, ch, false));
        assertTrue(EvChargerManager.isFreeChargingFor(networkMember, ch, true));
        assertFalse(EvChargerManager.isFreeChargingFor(outsider, ch, false));

        ch = mgr.updateChargerConfig(ch, null, null, false, null, null);
        assertFalse(EvChargerManager.isFreeChargingFor(friend, ch, false));
        assertFalse(EvChargerManager.isFreeChargingFor(networkMember, ch, true));
        assertTrue(EvChargerManager.isFreeChargingFor(owner, ch, false));

        EvChargerManager reloaded = new EvChargerManager(tempDir, null);
        reloaded.load();
        var r = reloaded.getCharger("city", 20, 65, 30).orElseThrow();
        assertEquals(owner, r.ownerUuid());
        assertEquals("VoltCorp", r.corpName());
        assertEquals(2.50, r.pricePerUnit(), 1e-6);
        assertFalse(r.freeForNetwork());
        assertTrue(r.requiresBatteryPower());
        assertTrue(r.trustedPlayers().contains(friend));
    }

    @Test
    void testLowFuelWarningStateMachine() {
        assertEquals(-1, PhysicsEngine.evaluateLowFuelWarningTier(50, 0));
        assertEquals(20, PhysicsEngine.evaluateLowFuelWarningTier(20, 0));
        assertEquals(-1, PhysicsEngine.evaluateLowFuelWarningTier(18, 20));
        assertEquals(10, PhysicsEngine.evaluateLowFuelWarningTier(10, 20));
        assertEquals(-1, PhysicsEngine.evaluateLowFuelWarningTier(5, 10));
        assertEquals(10, PhysicsEngine.evaluateLowFuelWarningTier(8, 0));
        assertEquals(0, PhysicsEngine.evaluateLowFuelWarningTier(30, 10));
    }

    @Test
    void testConfigPluginAndMinetorioTextures() throws Exception {
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(Path.of("src/main/resources/config.yml").toFile());
        assertEquals(5.0, cfg.getDouble("fuel.pump.vehicle-radius"), 1e-6);
        assertEquals(2000.0, cfg.getDouble("fuel.pump.max-stock-liters"), 1e-6);
        assertEquals(0.0, cfg.getDouble("ev-charger.default-price-per-unit"), 1e-6);
        assertEquals(50, cfg.getInt("ev-charger.power-per-second"));
        assertTrue(cfg.getBoolean("ev-charger.require-minetorio-battery-below", false));

        String pluginYmlRaw = Files.readString(Path.of("src/main/resources/plugin.yml"));
        assertFalse(pluginYmlRaw.contains("cityvehicles.fuel:"), "Admin-only /v fuel no longer needs dead cityvehicles.fuel node");

        assertTrue(VehicleItemManager.allToolItemIds().containsAll(List.of("gas_pump", "ev_charger")));
        assertFalse(VehicleItemManager.GAS_PUMP_TEXTURE.isBlank());
        assertFalse(VehicleItemManager.EV_CHARGER_TEXTURE.isBlank());

        YamlConfiguration techYml = YamlConfiguration.loadConfiguration(Path.of("docs/minetorio_cityvehicles_tech.yml").toFile());
        assertNotNull(techYml.getConfigurationSection("cv_fuel_infrastructure"));
    }
}
