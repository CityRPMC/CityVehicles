package com.cityvehicles;

import com.cityvehicles.transfer.TransferManager;
import com.cityvehicles.command.CityCommands;
import com.cityvehicles.integration.CityVehiclesExpansion;
import com.cityvehicles.interaction.RadioManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.ops.SystemDoctor;
import com.cityvehicles.ops.VehicleTaxService;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.physics.PhysicsEngine;
import com.cityvehicles.prefs.PlayerPrefsManager;
import com.cityvehicles.prefs.PlayerPrefsManager.HudMode;
import com.cityvehicles.prefs.PlayerPrefsManager.PlayerPrefs;
import com.cityvehicles.prefs.PlayerPrefsManager.SpeedUnit;
import com.cityvehicles.render.VehicleRenderer;
import com.cityvehicles.storage.DatabaseManager;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permissible;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class V119FullStackTest {

    @AfterEach
    void resetStaticPermissions() {
        CityPermissions.configureMarriageBridge(null, false);
        CityPermissions.setAccessPolicy(null);
        CityPermissions.setKeysGrantDriving(false);
    }

    private static Player mockPlayer(UUID uuid, Map<String, Boolean> perms) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uuid;
                    case "isOnline" -> true;
                    case "hasPermission" -> perms.getOrDefault((String) args[0], false);
                    case "isPermissionSet" -> perms.containsKey((String) args[0]);
                    case "getEffectivePermissions" -> perms.entrySet().stream()
                            .map(e -> new PermissionAttachmentInfo((Permissible) proxy, e.getKey(), null, e.getValue()))
                            .collect(Collectors.toSet());
                    case "equals" -> args[0] == proxy;
                    case "hashCode" -> uuid.hashCode();
                    default -> null;
                }
        );
    }

    private static World mockWorld(String name) {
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

    private static Command mockCommand(String name) {
        return new Command(name) {
            @Override
            public boolean execute(@NotNull CommandSender sender, @NotNull String label, @NotNull String[] args) {
                return true;
            }
        };
    }

    private static VehicleTemplate makeTemplate(String id, String displayName, VehicleCategory cat, double speed, double price) {
        VehicleStatSpec base = VehicleStatSpec.defaultForCategory(cat);
        VehicleStatSpec stats = new VehicleStatSpec(
                speed, base.maxSpeedUpgradeBonusKmh(), base.maxSpeedUpgradeStepKmh(), base.maxSpeedUpgradeCost(),
                base.baseFuelTankLiters(), base.maxFuelTankBonusLiters(), base.fuelTankUpgradeStepLiters(), base.fuelTankUpgradeCost(),
                base.fuelConsumptionRate(), base.fuelTypeId(),
                base.baseAcceleration(), base.maxAccelerationBonus(), base.accelerationUpgradeStep(), base.accelerationUpgradeCost(),
                base.baseTurningRadius(), base.maxTurningRadiusBonus(), base.turningUpgradeStep(), base.turningUpgradeCost(),
                base.brakeForce(), 200.0, base.liftoffSpeedKmh(),
                base.handbrakeDriftEnabled(), base.realisticGearboxEnabled(), base.realisticSteering(), base.exitWhileMoving(),
                base.hitboxLength(), base.hitboxWidth(), base.hitboxHeight(),
                base.surfaceMultipliers()
        );
        return new VehicleTemplate(id, displayName, cat, stats,
                List.of(new SeatSpec("driver", 0, true, 0, 0.5, 0, 0f)),
                List.of(), price, true, 0, Material.MINECART, null, null, new VisualSpec.ItemParts(List.of()));
    }

    @Test
    void testOdometerAndPlayerPrefsSqliteRoundTrip(@TempDir Path tmpDir) throws Exception {
        Path dbPath = tmpDir.resolve("v119.db");
        DatabaseManager db = new DatabaseManager(dbPath, Logger.getAnonymousLogger());
        db.initializeSchema();

        UUID owner = UUID.randomUUID();
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", owner);
        ov.setLicensePlate("ODO-01");
        ov.addOdometerKm(PhysicsEngine.computeOdometerDeltaKm(2500.0));
        ov.addOdometerKm(-10.0);
        ov.addOdometerKm(Double.NaN);
        assertEquals(2.5, ov.getOdometerKm(), 0.0001);
        db.saveVehicle(ov);

        PlayerPrefsManager prefs = new PlayerPrefsManager(db);
        prefs.setSpeedUnit(owner, SpeedUnit.MPH);
        prefs.setHudMode(owner, HudMode.COMPACT);
        prefs.setRadioMuted(owner, true);
        db.shutdownAndFlush(List.of(), List.of());

        DatabaseManager db2 = new DatabaseManager(dbPath, Logger.getAnonymousLogger());
        db2.initializeSchema();
        List<OwnedVehicle> loadedVehicles = db2.loadAllVehicles();
        assertEquals(1, loadedVehicles.size());
        assertEquals(2.5, loadedVehicles.getFirst().getOdometerKm(), 0.0001);

        PlayerPrefsManager reloadedPrefs = new PlayerPrefsManager(db2);
        reloadedPrefs.load();
        PlayerPrefs p = reloadedPrefs.get(owner);
        assertEquals(SpeedUnit.MPH, p.speedUnit());
        assertEquals(HudMode.COMPACT, p.hudMode());
        assertTrue(p.radioMuted());
        assertEquals(50.0, PlayerPrefsManager.convertToDisplaySpeed(80.4672, SpeedUnit.MPH), 0.1);
        assertEquals("7.7 mi", PlayerPrefsManager.formatDistance(12.4, SpeedUnit.MPH));
        assertEquals("7.7 mi", PlayerPrefsManager.formatDistance(12.4, null));
        db2.shutdownAndFlush(List.of(), List.of());
    }

    @Test
    void testHudFormattingUnitsAndModes() {
        String fullMph = PhysicsEngine.formatDriverHud(
                100.0, "D4", 60, 180, " <green>[TOWING]</green>", true, 80.0, 60.0,
                new PlayerPrefs(SpeedUnit.MPH, HudMode.FULL, false));
        assertTrue(fullMph.contains("62 mph"));
        assertTrue(fullMph.contains("[D4]"));
        assertTrue(fullMph.contains("❤ 180"));
        assertTrue(fullMph.contains("▮▮▮"));
        assertTrue(fullMph.contains("▯▯"));
        assertTrue(fullMph.contains("[CRUISE 50]"));
        assertTrue(fullMph.contains("[CAMERA 37]"));
        assertTrue(fullMph.contains("[TOWING]"));

        String compactMph = PhysicsEngine.formatDriverHud(
                80.0, "D3", 25, 100, "", false, 0.0, null,
                new PlayerPrefs(SpeedUnit.MPH, HudMode.COMPACT, false));
        assertTrue(compactMph.contains("50 mph"));
        assertTrue(compactMph.contains("[D3]"));
        assertFalse(compactMph.contains("❤"));

        String minimalMph = PhysicsEngine.formatDriverHud(
                40.0, "D2", 10, 100, "", false, 0.0, null,
                new PlayerPrefs(SpeedUnit.MPH, HudMode.MINIMAL, false));
        assertTrue(minimalMph.contains("25 mph"));
        assertFalse(minimalMph.contains("[D2]"));
        assertFalse(minimalMph.contains("❤"));

        String offHud = PhysicsEngine.formatDriverHud(
                80.0, "D3", 50, 100, "<red>[CLAMPED]</red>", true, 60.0, 50.0,
                new PlayerPrefs(SpeedUnit.MPH, HudMode.OFF, false));
        assertEquals("", offHud);
    }

    @Test
    void testRadioHearingRadiusAndMuteFiltering() {
        assertEquals(0.60f, RadioManager.computeRadioVolume(0.0, 28.0), 0.01f);
        assertEquals(0.35f, RadioManager.computeRadioVolume(14.0, 28.0), 0.01f);
        assertEquals(0.10f, RadioManager.computeRadioVolume(28.0, 28.0), 0.01f);
        assertEquals(0.0f, RadioManager.computeRadioVolume(28.1, 28.0), 0.001f);
        assertEquals(0.0f, RadioManager.computeRadioVolume(5.0, 0.0), 0.001f);

        assertTrue(RadioManager.shouldHearRadio(10.0, 28.0, false));
        assertFalse(RadioManager.shouldHearRadio(10.0, 28.0, true));
        assertFalse(RadioManager.shouldHearRadio(35.0, 28.0, false));

        RadioManager rm = new RadioManager();
        VehicleTemplate tpl = makeTemplate("cv_sedan", "City Sedan", VehicleCategory.CAR, 95, 10000);
        ActiveVehicle av = new ActiveVehicle(new OwnedVehicle(UUID.randomUUID(), "cv_sedan", UUID.randomUUID()), tpl, new Location(null, 0, 64, 0));
        assertTrue(rm.setStation(av, "custom_nbs"));
        assertEquals("custom_nbs", av.getOwnedVehicle().getActiveRadioStation());
        assertFalse(rm.setStation(av, "nonexistent_fm"));
        assertTrue(rm.setStation(av, "off"));
        assertNull(av.getOwnedVehicle().getActiveRadioStation());
    }

    @Test
    void testTransferManagerEmptyPendingOfferAndDurationParsing(@TempDir Path tmpDir) throws Exception {
        assertEquals(30L * 60_000L, TransferManager.parseDurationMs("30m"));
        assertEquals(12L * 3_600_000L, TransferManager.parseDurationMs("12h"));
        assertEquals(7L * 86_400_000L, TransferManager.parseDurationMs("7d"));

        DatabaseManager db = new DatabaseManager(tmpDir.resolve("tr.db"), Logger.getAnonymousLogger());
        db.initializeSchema();
        VehicleManager vm = new VehicleManager(db, new VehicleRenderer(1, 1, 64, Logger.getAnonymousLogger()));
        TransferManager tm = new TransferManager(vm, null, db, null, YamlConfiguration::new, Logger.getAnonymousLogger());
        assertTrue(tm.getPendingOffer(UUID.randomUUID()).isEmpty());
        db.shutdownAndFlush(List.of(), List.of());
    }

    @Test
    void testVehicleLuxuryTaxCalculation() {
        VehicleTemplate econ = makeTemplate("cv_sedan", "Sedan", VehicleCategory.CAR, 90, 20000.0);
        VehicleTemplate lux1 = makeTemplate("cv_porsche", "Porsche", VehicleCategory.CAR, 140, 100000.0);
        VehicleTemplate lux2 = makeTemplate("cv_hypercar", "Hypercar", VehicleCategory.CAR, 175, 250000.0);
        Map<String, VehicleTemplate> map = Map.of(econ.id(), econ, lux1.id(), lux1, lux2.id(), lux2);

        UUID owner = UUID.randomUUID();
        OwnedVehicle v1 = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", owner);
        OwnedVehicle v2 = new OwnedVehicle(UUID.randomUUID(), "cv_porsche", owner);
        OwnedVehicle v3 = new OwnedVehicle(UUID.randomUUID(), "cv_hypercar", owner);
        v3.setImpounded(true); // impounded excluded

        double tax = VehicleTaxService.computeFleetLuxuryTax(List.of(v1, v2, v3), map::get, 50000.0, 0.5);
        assertEquals(500.0, tax, 0.01);
        assertEquals(0.0, VehicleTaxService.computeFleetLuxuryTax(List.of(v1, v2), map::get, 50000.0, 0.0), 0.01);
    }

    @Test
    void testDisconnectGracePeriodAndWorldUnloadFilters() {
        World city = mockWorld("city");
        World spawn = mockWorld("spawn");
        VehicleTemplate tpl = makeTemplate("cv_sedan", "Sedan", VehicleCategory.CAR, 90, 10000.0);

        UUID ownerOld = UUID.randomUUID();
        UUID ownerRecent = UUID.randomUUID();
        long now = 1_000_000L;
        long grace = 300_000L; // 5m

        ActiveVehicle expiredCar = new ActiveVehicle(new OwnedVehicle(UUID.randomUUID(), "cv_sedan", ownerOld), tpl, new Location(city, 0, 64, 0));
        ActiveVehicle recentCar = new ActiveVehicle(new OwnedVehicle(UUID.randomUUID(), "cv_sedan", ownerRecent), tpl, new Location(city, 5, 64, 0));
        ActiveVehicle testDrive = new ActiveVehicle(new OwnedVehicle(UUID.randomUUID(), "cv_sedan", ownerOld), tpl, new Location(city, 10, 64, 0));
        testDrive.configureTestDrive(ownerOld, 60_000L);
        ActiveVehicle showroom = new ActiveVehicle(new OwnedVehicle(UUID.randomUUID(), "cv_sedan", ownerOld), tpl, new Location(spawn, 0, 64, 0));
        showroom.setShowroomDisplay(true);
        ActiveVehicle occupied = new ActiveVehicle(new OwnedVehicle(UUID.randomUUID(), "cv_sedan", ownerOld), tpl, new Location(spawn, 5, 64, 0));
        occupied.getSeatedPlayers().put(0, UUID.randomUUID());

        Map<UUID, Long> disconnects = Map.of(
                ownerOld, now - 400_000L,
                ownerRecent, now - 60_000L
        );
        List<ActiveVehicle> all = List.of(expiredCar, recentCar, testDrive, showroom, occupied);
        assertEquals(List.of(expiredCar.getVehicleUuid()),
                VehicleManager.findDisconnectExpiredVehicleUuids(all, disconnects, grace, now));
        assertTrue(VehicleManager.findDisconnectExpiredVehicleUuids(all, disconnects, 0L, now).isEmpty());

        assertEquals(List.of(expiredCar.getVehicleUuid(), recentCar.getVehicleUuid(), testDrive.getVehicleUuid()),
                VehicleManager.findVehicleUuidsInWorld(all, "CITY"));
        assertEquals(List.of(showroom.getVehicleUuid(), occupied.getVehicleUuid()),
                VehicleManager.findVehicleUuidsInWorld(all, "spawn"));
    }

    @Test
    void testSystemDoctorDiagnosticsAndSqliteBackup(@TempDir Path tmpDir) throws Exception {
        DatabaseManager db = new DatabaseManager(tmpDir.resolve("live.db"), Logger.getAnonymousLogger());
        db.initializeSchema();
        UUID owner = UUID.randomUUID();
        OwnedVehicle okCar = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", owner);
        okCar.setLicensePlate("DOC-01");
        okCar.setOdometerKm(42.3);
        db.saveVehicle(okCar);

        OwnedVehicle orphan = new OwnedVehicle(UUID.randomUUID(), "cv_missing_model", owner);
        orphan.setLicensePlate("OLD-99");
        orphan.setImpounded(true);

        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("economy.require-vault", true);
        cfg.set("ownership.share-with-spouse", true);
        cfg.set("integrations.citytaxes.vehicle-tax-enabled", true);

        Map<String, Boolean> hooks = Map.of(
                "Vault", false,
                "MarriagePaper", false,
                "CityTaxes", false,
                "PlaceholderAPI", true
        );
        var report = SystemDoctor.collect("1.18", hooks, Set.of("cv_sedan"), List.of(okCar, orphan), 1, 2, 0, 3, 2048L, cfg);
        assertEquals(1, report.impoundedCount());
        assertEquals(1, report.orphanedVehiclePlatesOrIds().size());
        assertEquals(4, report.warnings().size()); // Vault, MarriagePaper, CityTaxes, orphan
        String joined = String.join("\n", SystemDoctor.formatReportLines(report));
        assertTrue(joined.contains("PlaceholderAPI"));
        assertTrue(joined.contains("OLD-99"));
        assertTrue(joined.contains("2.0 KB"));

        // Verify online SQLite VACUUM INTO backup produces a valid readable snapshot
        Path backupPath = tmpDir.resolve("backups/snap.db");
        db.backupTo(backupPath);
        assertTrue(Files.exists(backupPath));
        assertTrue(Files.size(backupPath) > 0L);

        DatabaseManager backupDb = new DatabaseManager(backupPath, Logger.getAnonymousLogger());
        List<OwnedVehicle> restored = backupDb.loadAllVehicles();
        assertEquals(1, restored.size());
        assertEquals("DOC-01", restored.getFirst().getLicensePlate());
        assertEquals(42.3, restored.getFirst().getOdometerKm(), 0.0001);

        backupDb.shutdownAndFlush(List.of(), List.of());
        db.shutdownAndFlush(List.of(), List.of());
    }

    @Test
    void testExpandedPapiOdometerAndSpeedPreferences(@TempDir Path tmpDir) throws Exception {
        DatabaseManager db = new DatabaseManager(tmpDir.resolve("papi119.db"), Logger.getAnonymousLogger());
        db.initializeSchema();
        VehicleManager vm = new VehicleManager(db, new VehicleRenderer(1, 1, 64, Logger.getAnonymousLogger()));
        PlayerPrefsManager prefsMgr = new PlayerPrefsManager(db);
        UUID owner = UUID.randomUUID();
        prefsMgr.setSpeedUnit(owner, SpeedUnit.MPH);

        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", owner);
        ov.setOdometerKm(100.0);
        VehicleTemplate tpl = makeTemplate("cv_sedan", "City Sedan", VehicleCategory.CAR, 120, 10000);
        ActiveVehicle active = new ActiveVehicle(ov, tpl, new Location(null, 0, 64, 0));
        active.setCurrentSpeedKmh(100.0);

        PlayerPrefs mphPrefs = prefsMgr.get(owner);
        assertEquals("0.0", CityVehiclesExpansion.resolveVehiclePlaceholder(null, "odometer", mphPrefs));
        assertEquals("0.0", CityVehiclesExpansion.resolveVehiclePlaceholder(null, "odometer_mi", mphPrefs));
        assertEquals("mph", CityVehiclesExpansion.resolveVehiclePlaceholder(null, "speed_unit", mphPrefs));
        assertEquals("0", CityVehiclesExpansion.resolveVehiclePlaceholder(null, "speed_preferred", mphPrefs));

        assertEquals("62.1", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "odometer", mphPrefs));
        assertEquals("62.1", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "odometer_mi", mphPrefs));
        assertEquals("mph", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "speed_unit", mphPrefs));
        assertEquals("62", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "speed_preferred", mphPrefs));

        CityVehiclesExpansion exp = new CityVehiclesExpansion(vm, "1.18");
        exp.setPrefsManager(prefsMgr);
        assertEquals("mph", exp.onRequest(mockPlayer(owner, Map.of()), "speed_unit"));
        db.shutdownAndFlush(List.of(), List.of());
    }

    @Test
    void testMessageServiceSendOrFallbackAndNewTabCompletions(@TempDir Path tmpDir) throws Exception {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("prefix", "[CV] ");
        cfg.set("enable-minimessage", true);
        cfg.set("messages.custom", "<green>Custom %x%");
        MessageService ms = new MessageService(cfg, Logger.getAnonymousLogger());

        Component custom = MessageService.renderOrFallback(ms, "custom", Map.of("x", "42"), "<red>Fallback %x%");
        assertEquals("[CV] Custom 42", PlainTextComponentSerializer.plainText().serialize(custom));
        Component fallback = MessageService.renderOrFallback(ms, "missing", Map.of("x", "99"), "<yellow>Fallback %x%");
        assertEquals("[CV] Fallback 99", PlainTextComponentSerializer.plainText().serialize(fallback));
        Component nullMs = MessageService.renderOrFallback(null, "missing", Map.of("x", "7"), "<aqua>Null %x%");
        assertEquals("Null 7", PlainTextComponentSerializer.plainText().serialize(nullMs));

        DatabaseManager db = new DatabaseManager(tmpDir.resolve("tab119.db"), Logger.getAnonymousLogger());
        db.initializeSchema();
        VehicleManager vm = new VehicleManager(db, new VehicleRenderer(1, 1, 64, Logger.getAnonymousLogger()));
        CityCommands cmds = new CityCommands(null, vm, db, null, null, null, null, tmpDir);
        Player admin = mockPlayer(UUID.randomUUID(), Map.of("cityvehicles.admin", true, "cityvehicles.use", true));
        Command vCmd = mockCommand("cv");
        Command adminCmd = mockCommand("cvadmin");

        assertTrue(cmds.onTabComplete(admin, vCmd, "v", new String[]{""}).containsAll(List.of("prefs", "radio")));
        assertTrue(cmds.onTabComplete(admin, vCmd, "v", new String[]{"prefs", ""}).containsAll(List.of("hud", "radio", "engine", "hints", "lowfuel")));
        assertFalse(cmds.onTabComplete(admin, vCmd, "v", new String[]{"prefs", ""}).contains("unit"));
        assertTrue(cmds.onTabComplete(admin, vCmd, "v", new String[]{"prefs", "hud", ""}).containsAll(List.of("full", "compact", "minimal", "off")));
        assertTrue(cmds.onTabComplete(admin, vCmd, "v", new String[]{"prefs", "radio", ""}).containsAll(List.of("on", "off")));
        assertTrue(cmds.onTabComplete(admin, vCmd, "v", new String[]{"prefs", "engine", ""}).containsAll(List.of("on", "off")));
        assertTrue(cmds.onTabComplete(admin, vCmd, "v", new String[]{"prefs", "hints", ""}).containsAll(List.of("on", "off")));
        assertTrue(cmds.onTabComplete(admin, vCmd, "v", new String[]{"prefs", "lowfuel", ""}).containsAll(List.of("on", "off")));
        assertTrue(cmds.onTabComplete(admin, vCmd, "v", new String[]{"radio", ""}).containsAll(List.of("custom_nbs", "minecraft_fm", "chill_lofi", "mystation", "save", "off", "mute")));
        assertFalse(cmds.onTabComplete(admin, vCmd, "v", new String[]{"radio", ""}).contains("skip"));
        assertTrue(cmds.onTabComplete(admin, vCmd, "v", new String[]{"tickets", ""}).containsAll(List.of("gui", "list", "pay")));
        assertTrue(cmds.onTabComplete(admin, vCmd, "v", new String[]{"temptransfer", "Bob", ""}).containsAll(List.of("30m", "1h", "7d", "2w", "1mo")));
        assertTrue(cmds.onTabComplete(admin, vCmd, "v", new String[]{"forsale", ""}).contains("cancel"));
        assertTrue(cmds.onTabComplete(admin, vCmd, "v", new String[]{"shared", ""}).contains("gui"));
        assertTrue(cmds.onTabComplete(admin, adminCmd, "cva", new String[]{""}).containsAll(List.of("doctor", "backup")));
        assertTrue(cmds.onTabComplete(admin, adminCmd, "cva", new String[]{"showroom", ""}).containsAll(List.of("hide", "show", "toggle")));
        db.shutdownAndFlush(List.of(), List.of());
    }
}
