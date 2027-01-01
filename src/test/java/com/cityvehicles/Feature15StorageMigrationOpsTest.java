package com.cityvehicles;

import com.cityvehicles.importer.VehiclesPlusMigrator;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.ops.SystemDoctor;
import com.cityvehicles.prefs.PlayerPrefsManager;
import com.cityvehicles.storage.DatabaseManager;
import com.cityvehicles.transfer.TempTransfer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for Feature 15 (F18): SQLite {@code schema_version} tracking, full backup/restore drill,
 * read-only VehiclesPlus {@code --dry-run} audit, enhanced 3-state {@link SystemDoctor} diagnostics,
 * and fresh {@code README.md} / {@code docs/CUTOVER_CHECKLIST.md}.
 */
class Feature15StorageMigrationOpsTest {

    @Test
    void testSchemaVersionAndFullBackupRestoreDrill(@TempDir Path tmpDir) throws Exception {
        Path dbFile = tmpDir.resolve("live.db");
        Path backupFile = tmpDir.resolve("backup.db");
        DatabaseManager db = new DatabaseManager(dbFile, Logger.getAnonymousLogger());
        db.initializeSchema();
        assertEquals(DatabaseManager.CURRENT_SCHEMA_VERSION, db.getSchemaVersion());
        assertEquals(0, db.getPendingWriteCount());

        // Simulate upgrading an older schema v1 metadata marker
        try (Connection conn = db.getConnection(); Statement st = conn.createStatement()) {
            st.execute("UPDATE cv_schema_meta SET meta_value = '1' WHERE meta_key = 'schema_version'");
        }
        assertEquals(1, db.getSchemaVersion());
        db.initializeSchema();
        assertEquals(DatabaseManager.CURRENT_SCHEMA_VERSION, db.getSchemaVersion());

        // Populate every persisted domain before backup
        UUID owner = UUID.randomUUID();
        UUID lessee = UUID.randomUUID();
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_kitty_coupe", owner);
        ov.setLicensePlate("KT-7777");
        ov.setPaintRgb(0xFF69B4);
        ov.setVipFxId("kitty");
        ov.setOdometerKm(42.5);
        ov.setEngineHealth(88.0);
        ov.setBodyHealth(76.0);
        ov.setTireHealth(65.0);
        ov.setBatteryHealth(92.0);
        db.saveVehicle(ov);

        Garage g = new Garage("personal_" + owner.toString().substring(0, 8), "Owner Garage", owner, true);
        g.getVehicleUuids().add(ov.getVehicleUuid());
        db.saveGarage(g);

        PlayerPrefsManager prefs = new PlayerPrefsManager(db, Logger.getAnonymousLogger());
        prefs.setHudMode(owner, PlayerPrefsManager.HudMode.OFF);
        prefs.setShowControlHints(owner, false);
        prefs.setLowFuelWarnings(owner, false);

        db.insertTicket(ov.getVehicleUuid(), ov.getLicensePlate(), owner, "Officer", 350.0, "Speeding",
                System.currentTimeMillis(), 0L);

        db.shutdownAndFlush(List.of(ov), List.of(g));

        // Take online hot backup and verify every table restores cleanly
        DatabaseManager live2 = new DatabaseManager(dbFile, Logger.getAnonymousLogger());
        live2.initializeSchema();
        live2.backupTo(backupFile);
        live2.shutdownAndFlush(List.of(), List.of());

        DatabaseManager restored = new DatabaseManager(backupFile, Logger.getAnonymousLogger());
        assertEquals(DatabaseManager.CURRENT_SCHEMA_VERSION, restored.getSchemaVersion());
        List<OwnedVehicle> restoredVehicles = restored.loadAllVehicles();
        assertEquals(1, restoredVehicles.size());
        OwnedVehicle rv = restoredVehicles.getFirst();
        assertEquals("KT-7777", rv.getLicensePlate());
        assertEquals("kitty", rv.getVipFxId());
        assertEquals(42.5, rv.getOdometerKm(), 0.001);
        assertEquals(88.0, rv.getEngineHealth(), 0.001);
        assertEquals(76.0, rv.getBodyHealth(), 0.001);
        assertEquals(65.0, rv.getTireHealth(), 0.001);
        assertEquals(92.0, rv.getBatteryHealth(), 0.001);
        assertEquals(1, restored.loadAllGarages().size());
        assertEquals(1, restored.loadTickets().size());

        PlayerPrefsManager restoredPrefs = new PlayerPrefsManager(restored, Logger.getAnonymousLogger());
        restoredPrefs.load();
        assertEquals(PlayerPrefsManager.HudMode.OFF, restoredPrefs.get(owner).hudMode());
        assertFalse(restoredPrefs.isShowControlHints(owner));
        assertFalse(restoredPrefs.isLowFuelWarnings(owner));
        restored.shutdownAndFlush(List.of(), List.of());
    }

    @Test
    void testVehiclesPlusDryRunAuditsWithoutWriting(@TempDir Path tmpDir) throws Exception {
        Path vpDb = tmpDir.resolve("vp_data.db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + vpDb.toAbsolutePath());
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE garages (name TEXT PRIMARY KEY, data TEXT);");
            st.execute("CREATE TABLE vehicles (vehicleUUID TEXT PRIMARY KEY, data TEXT);");
            UUID owner = UUID.randomUUID();
            UUID v1 = UUID.randomUUID();
            UUID v2 = UUID.randomUUID();
            UUID v3 = UUID.randomUUID();
            st.execute("INSERT INTO garages VALUES ('active_g', '{\"name\":\"active_g\",\"owner\":\"" + owner + "\",\"personal\":true,\"vehicles\":[\"" + v1 + "\"]}');");
            st.execute("INSERT INTO garages VALUES ('empty_g', '{\"name\":\"empty_g\",\"owner\":\"" + owner + "\",\"personal\":true,\"vehicles\":[]}');");
            st.execute("INSERT INTO vehicles VALUES ('" + v1 + "', '{\"uuid\":\"" + v1 + "\",\"vehicleModel\":\"g-sun-kitty\",\"licensePlate\":\"DUP-123\",\"trunk\":{\"slots\":{\"0\":{\"item\":\"abc\"},\"1\":{\"item\":\"def\"}}}}');");
            st.execute("INSERT INTO vehicles VALUES ('" + v2 + "', '{\"uuid\":\"" + v2 + "\",\"vehicleModel\":\"Carolla\",\"licensePlate\":\"DUP-123\"}');");
            st.execute("INSERT INTO vehicles VALUES ('" + v3 + "', '{\"uuid\":\"" + v3 + "\",\"vehicleModel\":\"mystery_ufo_999\",\"licensePlate\":\"UFO-001\"}');");
        }

        VehiclesPlusMigrator migrator = new VehiclesPlusMigrator();
        var dry = migrator.dryRunMigration(vpDb, Set.of("cv_kitty_coupe", "cv_sedan"));
        assertEquals(3, dry.totalVehicles());
        assertEquals(1, dry.activeGarages());
        assertEquals(1, dry.emptyGaragesSkipped());
        assertEquals(1, dry.vehiclesWithTrunkItems());
        assertEquals(2, dry.totalTrunkItemSlots());
        assertEquals(1, dry.countsByTargetModel().get("cv_kitty_coupe"));
        assertTrue(dry.unmappedLegacyModels().containsKey("mystery_ufo_999"));
        assertEquals(List.of("DUP-123 (x2)"), dry.duplicatePlates());
    }

    @Test
    void testSystemDoctorThreeStateHooksAndDocs() throws Exception {
        Map<String, Boolean> hooks = new LinkedHashMap<>();
        hooks.put("Vault", true);
        hooks.put("Nexo", false);
        hooks.put("CityTaxes", false);

        Map<String, SystemDoctor.HookDetail> details = new LinkedHashMap<>();
        details.put("Vault", SystemDoctor.HookDetail.HOOKED);
        details.put("Nexo", SystemDoctor.HookDetail.NOT_INSTALLED);
        details.put("CityTaxes", SystemDoctor.HookDetail.failed("NoSuchMethodException: deposit"));

        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("economy.require-vault", true);
        var report = SystemDoctor.collect("1.18", hooks, details, Set.of("cv_sedan"),
                List.of(), 0, 1, 0, 0, 4096L, 2, 3, cfg);

        assertEquals(2, report.schemaVersion());
        assertEquals(3, report.pendingWrites());
        assertTrue(report.warnings().stream().anyMatch(w -> w.contains("CityTaxes") && w.contains("NoSuchMethodException")));

        String joined = String.join("\n", SystemDoctor.formatReportLines(report));
        assertTrue(joined.contains("schema v2"));
        assertTrue(joined.contains("queued: 3"));
        assertTrue(joined.contains("✔ Vault"));
        assertTrue(joined.contains("○ Nexo"));
        assertTrue(joined.contains("✖ CityTaxes (FAILED)"));

        assertTrue(Files.exists(Path.of("LICENSE")));
        assertTrue(Files.exists(Path.of("LICENSE-ASSETS.md")));
        String readme = Files.readString(Path.of("README.md"));
        assertTrue(readme.contains("docs/PERMISSIONS.md"));
        assertTrue(readme.contains("docs/PLACEHOLDERS.md"));
        assertTrue(readme.contains("docs/CUSTOM_MODELS.md"));
        assertFalse(readme.contains("/v contract"));
        assertFalse(readme.contains("/v sell"));
        assertFalse(readme.contains("/v insurance"));
        assertFalse(readme.contains("/v register"));
    }
}
