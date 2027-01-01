package com.cityvehicles;

import com.cityvehicles.importer.VehiclesPlusMigrator;
import com.cityvehicles.item.VehicleItemManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class LegacyVoucherConverterTest {

    @Test
    void dryRunCountsTrunkSlotsAccurately(@TempDir Path tempDir) throws Exception {
        Path db = tempDir.resolve("vp.db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE garages (name varchar(36) NOT NULL, data TEXT NOT NULL)");
            st.execute("CREATE TABLE vehicles (vehicleUUID varchar(36) NOT NULL, data TEXT NOT NULL)");
            st.execute("INSERT INTO garages VALUES ('Alice', '{\"name\":\"Alice\",\"owner\":\"00000000-0000-0000-0000-000000000001\",\"vehicles\":[\"11111111-1111-1111-1111-111111111111\"]}')");
            st.execute("INSERT INTO vehicles VALUES ('11111111-1111-1111-1111-111111111111', " +
                    "'{\"uuid\":\"11111111-1111-1111-1111-111111111111\",\"vehicleModel\":\"bike\"," +
                    "\"trunkSlots\":{\"0\":\"base64data1\",\"1\":\"base64data2\",\"2\":\"\",\"3\":null}}')");
            st.execute("INSERT INTO vehicles VALUES ('22222222-2222-2222-2222-222222222222', " +
                    "'{\"uuid\":\"22222222-2222-2222-2222-222222222222\",\"vehicleModel\":\"Van\"," +
                    "\"trunk\":{\"slots\":{\"0\":\"itemA\"}}}')");
        }

        VehiclesPlusMigrator migrator = new VehiclesPlusMigrator();
        var report = migrator.dryRunMigration(db, Set.of("cv_bicycle", "cv_delivery_van"));
        assertEquals(2, report.totalVehicles());
        assertEquals(2, report.vehiclesWithTrunkItems());
        assertEquals(3, report.totalTrunkItemSlots());
        assertTrue(report.unmappedLegacyModels().isEmpty());
    }

    @Test
    void resolvesAllKnownLegacyNexoVoucherIdsAndRejectsUnrelated() {
        Map<String, String> cases = Map.ofEntries(
                Map.entry("alpharomeo159", "cv_190e"),
                Map.entry("gmwe92", "cv_m4"),
                Map.entry("gnwm4", "cv_m4"),
                Map.entry("bulgogicentodieci", "cv_hypercar"),
                Map.entry("bulgogisupersport", "cv_hypercar"),
                Map.entry("cargobob", "cv_helicopter"),
                Map.entry("ch77_ranabot", "cv_helicopter"),
                Map.entry("city_bus", "cv_city_bus"),
                Map.entry("civilian_vehicle_1", "cv_mini_goober"),
                Map.entry("civilian_vehicle_5", "cv_offroad_jeep"),
                Map.entry("civilian_vehicle_9", "cv_contester"),
                Map.entry("luxury_vehicle_1", "cv_porsche"),
                Map.entry("luxury_vehicle_4", "cv_luxury_sedan"),
                Map.entry("motorcycle_1", "cv_sportbike"),
                Map.entry("greenmotorbike", "cv_sportbike"),
                Map.entry("pizza_boy", "cv_scooter"),
                Map.entry("tesla_cybertruck", "cv_cybertruck"),
                Map.entry("nissan_skyline_hello_kitty", "cv_kitty_coupe"),
                Map.entry("bmw_e30_1985", "cv_e30"),
                Map.entry("alfa_romeo_159", "cv_190e"),
                Map.entry("bike", "cv_bicycle"),
                Map.entry("taxi", "cv_taxi"),
                Map.entry("tank", "cv_bummer_ev"),
                Map.entry("tanker", "cv_box_truck"),
                Map.entry("scooter", "cv_scooter")
        );
        for (var e : cases.entrySet()) {
            assertEquals(e.getValue(), VehiclesPlusMigrator.resolveLegacyVoucherTemplateId(e.getKey()),
                    "Mismatch for " + e.getKey());
        }
        assertNull(VehiclesPlusMigrator.resolveLegacyVoucherTemplateId("tmls_corn"));
        assertNull(VehiclesPlusMigrator.resolveLegacyVoucherTemplateId("wheel_clamp"));
        assertNull(VehiclesPlusMigrator.resolveLegacyVoucherTemplateId("cat_fish"));
        assertNull(VehiclesPlusMigrator.resolveLegacyVoucherTemplateId(""));
        assertNull(VehiclesPlusMigrator.resolveLegacyVoucherTemplateId(null));
    }

    @Test
    void parsesPaperVoucherFromComponentDataAndLoreFallback() {
        assertEquals("cv_bicycle", VehicleItemManager.parseLegacyVoucherFromDataAndText(
                "[minecraft:custom_data={vehicle:\"bike\"}]", "Vehicle Voucher", List.of()));
        assertEquals("cv_m4", VehicleItemManager.parseLegacyVoucherFromDataAndText(
                null, "Vehicle Voucher", List.of("Vehicle: GNW-e92", "Color: none", "Right click to redeem it.")));
        assertNull(VehicleItemManager.parseLegacyVoucherFromDataAndText(
                null, "Concert Ticket", List.of("Vehicle: bike")));
        assertNull(VehicleItemManager.parseLegacyVoucherFromDataAndText(
                null, "Vehicle Voucher", List.of("Vehicle: not_a_real_car")));
    }

    @Test
    void parsesLegacyFuelCanFromComponentDataAndLoreFallback() {
        var fromNbt = VehicleItemManager.parseLegacyFuelFromDataAndText(
                "[minecraft:custom_data={FUEL_TYPE:\"gasoline\",liters:50.0d}]", null, List.of());
        assertNotNull(fromNbt);
        assertEquals("GASOLINE", fromNbt.fuelType());
        assertEquals(50.0, fromNbt.liters());

        var fromLore = VehicleItemManager.parseLegacyFuelFromDataAndText(
                null, "diesel Fuel", List.of("Type: diesel", "Amount: 35.5L"));
        assertNotNull(fromLore);
        assertEquals("DIESEL", fromLore.fuelType());
        assertEquals(35.5, fromLore.liters());

        var clamped = VehicleItemManager.parseLegacyFuelFromDataAndText(
                "[minecraft:custom_data={FUEL_TYPE:\"jet\",liters:250.0d}]", null, List.of());
        assertNotNull(clamped);
        assertEquals("AVIATION_JET", clamped.fuelType());
        assertEquals(100.0, clamped.liters());

        assertNull(VehicleItemManager.parseLegacyFuelFromDataAndText(
                null, "Leather Cap", List.of("Just a hat")));
    }
}
