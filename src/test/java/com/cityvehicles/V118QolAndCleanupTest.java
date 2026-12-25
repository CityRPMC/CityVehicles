package com.cityvehicles;

import com.cityvehicles.transfer.TransferManager;
import com.cityvehicles.command.CityCommands;
import com.cityvehicles.enforcement.EnforcementManager;
import com.cityvehicles.enforcement.TicketManager;
import com.cityvehicles.fuel.FuelPumpManager;
import com.cityvehicles.gui.GuiManager;
import com.cityvehicles.integration.CityMarriageBridge;
import com.cityvehicles.integration.CityVehiclesExpansion;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.listener.VehicleInteractionListener;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VipFxWrap;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.permission.VehicleAccessPolicy;
import com.cityvehicles.physics.PhysicsEngine;
import com.cityvehicles.render.VehicleRenderer;
import com.cityvehicles.storage.DatabaseManager;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.Material;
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
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class V118QolAndCleanupTest {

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

    private static Command mockCommand(String name) {
        return new Command(name) {
            @Override
            public boolean execute(@NotNull CommandSender sender, @NotNull String label, @NotNull String[] args) {
                return true;
            }
        };
    }

    private static VehicleTemplate makeTemplate(String id, String displayName, VehicleCategory cat, double speed, double price, int seats) {
        List<SeatSpec> seatList = new java.util.ArrayList<>();
        for (int i = 0; i < seats; i++) {
            seatList.add(new SeatSpec("seat_" + i, i, i == 0, 0.0, 0.5, 0.0, 0f));
        }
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
        return new VehicleTemplate(id, displayName, cat, stats, seatList, List.of(), price, true, 0,
                Material.MINECART, null, null, new VisualSpec.ItemParts(List.of()));
    }

    @Test
    void testTabCompletionFixesAndDynamicCompletions(@TempDir Path tmpDir) throws Exception {
        DatabaseManager db = new DatabaseManager(tmpDir.resolve("tab.db"), Logger.getAnonymousLogger());
        db.initializeSchema();
        VehicleRenderer renderer = new VehicleRenderer(1, 1, 64, Logger.getAnonymousLogger());
        VehicleManager vm = new VehicleManager(db, renderer);
        vm.registerTemplate(makeTemplate("cv_sedan", "City Sedan", VehicleCategory.CAR, 95, 10000, 4));
        vm.registerTemplate(makeTemplate("cv_kitty_coupe", "Hello Kitty Skyline", VehicleCategory.CAR, 120, 125000, 4));

        EnforcementManager enf = new EnforcementManager(tmpDir, Logger.getAnonymousLogger());
        enf.addImpoundZone(new EnforcementManager.ImpoundZone("lot_a", "world", 0, 64, 0, 10));
        enf.addSpeedCamera(new EnforcementManager.SpeedCamera("cam_1", "world", 10, 64, 10, 8, 60, 250));
        TicketManager tickets = new TicketManager(db, Logger.getAnonymousLogger());
        UUID playerId = UUID.randomUUID();
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", playerId);
        ov.setLicensePlate("TAB-01");
        var issuedTicket = tickets.issue(ov, "SpeedCam:cam_1", 250.0, "Speeding", false);
        TransferManager tm = new TransferManager(vm, null, db, null, YamlConfiguration::new, Logger.getAnonymousLogger());

        CityCommands cmds = new CityCommands(null, vm, db, null, null, null, null, tmpDir);
        cmds.setEcosystem(enf, tm, tickets, null, null, null);

        Player admin = mockPlayer(playerId, Map.of("cityvehicles.admin", true, "cityvehicles.use", true));
        Command vCmd = mockCommand("cv");
        Command adminCmd = mockCommand("cvadmin");

        assertTrue(cmds.onTabComplete(admin, vCmd, "v", new String[]{""}).containsAll(List.of("cruise", "decline", "fx", "transfer", "temptransfer", "forsale", "recall", "return")));
        assertTrue(cmds.onTabComplete(admin, vCmd, "v", new String[]{"temptransfer", "Alex", ""}).containsAll(List.of("30m", "1h", "7d", "2w", "1mo")));
        assertTrue(cmds.onTabComplete(admin, vCmd, "v", new String[]{"forsale", ""}).contains("cancel"));
        assertTrue(cmds.onTabComplete(admin, vCmd, "v", new String[]{"tickets", ""}).contains("pay"));
        assertTrue(cmds.onTabComplete(admin, vCmd, "v", new String[]{"tickets", "pay", ""}).containsAll(List.of("all", String.valueOf(issuedTicket.id()))));
        assertTrue(cmds.onTabComplete(admin, vCmd, "v", new String[]{""}).contains("plates"));
        assertFalse(cmds.onTabComplete(admin, vCmd, "v", new String[]{""}).contains("insurance"));
        assertFalse(cmds.onTabComplete(admin, vCmd, "v", new String[]{""}).contains("register"));
        assertTrue(cmds.onTabComplete(admin, vCmd, "v", new String[]{"plate", ""}).containsAll(List.of("set", "style", "list")));
        assertTrue(cmds.onTabComplete(admin, vCmd, "v", new String[]{"cruise", ""}).containsAll(List.of("off", "30", "45", "60")));

        // Admin completions at args.length == 2 and 3
        assertTrue(cmds.onTabComplete(admin, adminCmd, "cva", new String[]{"impoundzone", ""}).containsAll(List.of("create", "remove", "list")));
        assertTrue(cmds.onTabComplete(admin, adminCmd, "cva", new String[]{"impoundzone", "remove", ""}).contains("lot_a"));
        assertTrue(cmds.onTabComplete(admin, adminCmd, "cva", new String[]{"camera", ""}).containsAll(List.of("create", "remove", "list")));
        assertTrue(cmds.onTabComplete(admin, adminCmd, "cva", new String[]{"camera", "remove", ""}).contains("cam_1"));
        assertNull(cmds.onTabComplete(admin, adminCmd, "cva", new String[]{"giveitem", ""}), "giveitem arg2 should complete online player names");
        assertTrue(cmds.onTabComplete(admin, adminCmd, "cva", new String[]{"giveitem", "Steve", ""}).containsAll(VehicleItemManager.allToolItemIds()));
        assertTrue(cmds.onTabComplete(admin, adminCmd, "cva", new String[]{"givefx", "Steve", ""}).contains("kitty"));
        assertTrue(cmds.onTabComplete(admin, adminCmd, "cva", new String[]{"pump", "add", ""}).containsAll(List.of("GASOLINE", "DIESEL", "AVIATION_JET")));
        assertTrue(cmds.onTabComplete(admin, adminCmd, "cva", new String[]{"pump", "add", "GASOLINE", ""}).contains("corp:"));

        db.shutdownAndFlush(List.of(), List.of());
    }

    @Test
    void testFourComponentRestoreAll() {
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", UUID.randomUUID());
        ov.setEngineHealth(10.0);
        ov.setBodyHealth(0.0);
        ov.setTireHealth(5.0);
        ov.setBatteryHealth(2.0);
        ov.syncOverallHealth(250.0);
        assertTrue(ov.isBroken());
        assertTrue(ov.getCurrentHealth() < 50.0);

        ov.restoreAllComponents(250.0);
        assertEquals(100.0, ov.getEngineHealth(), 0.01);
        assertEquals(100.0, ov.getBodyHealth(), 0.01);
        assertEquals(100.0, ov.getTireHealth(), 0.01);
        assertEquals(100.0, ov.getBatteryHealth(), 0.01);
        assertEquals(250.0, ov.getCurrentHealth(), 0.01);
        assertFalse(ov.isBroken());
    }

    @Test
    void testFuelPumpGradeCompatibilityAndCorpYamlPersistence(@TempDir Path tmpDir) {
        assertTrue(FuelPumpManager.isFuelGradeCompatible("GASOLINE", "gasoline"));
        assertTrue(FuelPumpManager.isFuelGradeCompatible("DIESEL", "DIESEL"));
        assertTrue(FuelPumpManager.isFuelGradeCompatible(null, "GASOLINE"));
        assertFalse(FuelPumpManager.isFuelGradeCompatible("DIESEL", "GASOLINE"));
        assertFalse(FuelPumpManager.isFuelGradeCompatible("AVIATION_JET", "DIESEL"));

        FuelPumpManager mgr = new FuelPumpManager(tmpDir, Logger.getAnonymousLogger());
        mgr.addPump("world", 10, 64, 20, "DIESEL", "ShellCorp");
        mgr.addPump("world", 12, 64, 20, "GASOLINE");

        FuelPumpManager reloaded = new FuelPumpManager(tmpDir, Logger.getAnonymousLogger());
        reloaded.load();
        var corpPump = reloaded.getPump("world", 10, 64, 20).orElseThrow();
        assertEquals("DIESEL", corpPump.fuelType());
        assertEquals("ShellCorp", corpPump.corpName());

        var cityPump = reloaded.getPump("world", 12, 64, 20).orElseThrow();
        assertEquals("GASOLINE", cityPump.fuelType());
        assertNull(cityPump.corpName());
    }

    @Test
    void testCruiseControlPhysics() {
        // Coasting holds target cruise speed (accelerates up gently, snaps when close)
        var climb = PhysicsEngine.stepSpeedWithCruise(30.0, 50.0, 120.0, 1.5, 2.0, false, false, false);
        assertTrue(climb.keepCruiseActive());
        assertTrue(climb.nextSpeedKmh() > 30.0 && climb.nextSpeedKmh() <= 50.0);

        // Coasting above target smoothly decays down toward target
        var coastDown = PhysicsEngine.stepSpeedWithCruise(80.0, 50.0, 120.0, 1.5, 2.0, false, false, false);
        assertTrue(coastDown.keepCruiseActive());
        assertTrue(coastDown.nextSpeedKmh() < 80.0 && coastDown.nextSpeedKmh() >= 50.0);

        // Forward throttle acts as speed limiter capped at min(maxSpeed, cruiseTarget)
        var limited = PhysicsEngine.stepSpeedWithCruise(50.0, 50.0, 120.0, 1.5, 2.0, true, false, false);
        assertTrue(limited.keepCruiseActive());
        assertEquals(50.0, limited.nextSpeedKmh(), 0.01);

        // Reduced surface maxSpeed clamps effective cruise target
        var surfaceCap = PhysicsEngine.stepSpeedWithCruise(45.0, 80.0, 40.0, 1.5, 2.0, false, false, false);
        assertTrue(surfaceCap.keepCruiseActive());
        assertTrue(surfaceCap.nextSpeedKmh() < 45.0);

        // Backward cancels cruise immediately
        var cancelBrake = PhysicsEngine.stepSpeedWithCruise(50.0, 50.0, 120.0, 1.5, 2.0, false, true, false);
        assertFalse(cancelBrake.keepCruiseActive());
        assertTrue(cancelBrake.nextSpeedKmh() < 50.0);

        // Handbrake cancels cruise immediately
        var cancelHb = PhysicsEngine.stepSpeedWithCruise(50.0, 50.0, 120.0, 1.5, 2.0, false, false, true);
        assertFalse(cancelHb.keepCruiseActive());
        assertTrue(cancelHb.nextSpeedKmh() < 50.0);
    }

    @Test
    void testDirectionAndDistanceFormatter() {
        assertEquals("0m here", CityCommands.formatDirectionAndDistance(10, 10, 10.4, 10.4));
        assertEquals("50m N", CityCommands.formatDirectionAndDistance(0, 0, 0, -50));
        assertEquals("71m NE", CityCommands.formatDirectionAndDistance(0, 0, 50, -50));
        assertEquals("50m E", CityCommands.formatDirectionAndDistance(0, 0, 50, 0));
        assertEquals("71m SE", CityCommands.formatDirectionAndDistance(0, 0, 50, 50));
        assertEquals("50m S", CityCommands.formatDirectionAndDistance(0, 0, 0, 50));
        assertEquals("71m SW", CityCommands.formatDirectionAndDistance(0, 0, -50, 50));
        assertEquals("50m W", CityCommands.formatDirectionAndDistance(0, 0, -50, 0));
        assertEquals("71m NW", CityCommands.formatDirectionAndDistance(0, 0, -50, -50));
    }

    @Test
    void testJoinAlertSummaryZeroSpamAndClickableActions() {
        assertNull(VehicleInteractionListener.buildJoinAlertSummary(0, 0.0, "$0.00", 0, 0, 0));

        String combined = VehicleInteractionListener.buildJoinAlertSummary(2, 500.0, "$500.00", 1, 3, 1);
        assertNotNull(combined);
        assertTrue(combined.contains("2 unpaid tickets"));
        assertTrue(combined.contains("$500.00"));
        assertTrue(combined.contains("/cv tickets"));
        assertTrue(combined.contains("1 impounded"));
        assertTrue(combined.contains("/cv garage"));
        assertTrue(combined.contains("3 expiring reg/insurance"));
        assertTrue(combined.contains("1 ending rental"));
        assertTrue(combined.contains("/cv transfers"));
    }

    @Test
    void testGarageAndDealershipFilterSortAndSearch() {
        VehicleTemplate tFast = makeTemplate("cv_lamborghini", "Lamborghini Aventador SVJ", VehicleCategory.CAR, 165, 250000, 2);
        VehicleTemplate tKitty = makeTemplate("cv_kitty_coupe", "Hello Kitty Skyline", VehicleCategory.CAR, 120, 125000, 4);
        VehicleTemplate tBus = makeTemplate("cv_city_bus", "City Transit Bus", VehicleCategory.CAR, 70, 80000, 8);
        VehicleTemplate tHeli = makeTemplate("cv_helicopter", "City Helicopter", VehicleCategory.HELICOPTER, 140, 400000, 4);
        Map<String, VehicleTemplate> tMap = Map.of(
                tFast.id(), tFast,
                tKitty.id(), tKitty,
                tBus.id(), tBus,
                tHeli.id(), tHeli
        );

        UUID owner = UUID.randomUUID();
        OwnedVehicle v1 = new OwnedVehicle(UUID.randomUUID(), "cv_lamborghini", owner);
        v1.setCustomName("Zeta Lambo");
        v1.setLicensePlate("ZZZ-99");
        v1.setCurrentHealth(120.0);

        OwnedVehicle v2 = new OwnedVehicle(UUID.randomUUID(), "cv_kitty_coupe", owner);
        v2.setCustomName("Alpha Kitty");
        v2.setLicensePlate("AAA-01");
        v2.setCurrentHealth(200.0);
        v2.addSharedDriver(UUID.randomUUID());

        OwnedVehicle v3 = new OwnedVehicle(UUID.randomUUID(), "cv_city_bus", owner);
        v3.setCustomName("Metro Bus");
        v3.setLicensePlate("MMM-50");
        v3.setImpounded(true);
        v3.setCurrentHealth(180.0);

        List<OwnedVehicle> all = List.of(v1, v2, v3);
        Set<UUID> activeIds = Set.of(v1.getVehicleUuid());

        assertEquals(List.of(v1), GuiManager.filterAndSortGarageVehicles(all, "ACTIVE", "NAME", activeIds, tMap::get));
        assertEquals(List.of(v3), GuiManager.filterAndSortGarageVehicles(all, "IMPOUNDED", "NAME", activeIds, tMap::get));
        assertEquals(List.of(v2), GuiManager.filterAndSortGarageVehicles(all, "SHARED", "NAME", activeIds, tMap::get));
        assertEquals(List.of(v1, v2, v3), GuiManager.filterAndSortGarageVehicles(all, "ALL", "SPEED", activeIds, tMap::get));
        assertEquals(List.of(v2, v3, v1), GuiManager.filterAndSortGarageVehicles(all, "ALL", "PLATE", activeIds, tMap::get));
        assertEquals(List.of(v2, v3, v1), GuiManager.filterAndSortGarageVehicles(all, "ALL", "HEALTH", activeIds, tMap::get));

        List<VehicleTemplate> catalog = List.of(tFast, tKitty, tBus, tHeli);
        assertEquals(List.of(tKitty), GuiManager.filterAndSortTemplates(catalog, "ALL", "NAME", "kitty", false));
        assertEquals(List.of(tHeli), GuiManager.filterAndSortTemplates(catalog, "HELICOPTER", "NAME", "", false));
        assertEquals(List.of(tBus, tKitty, tFast), GuiManager.filterAndSortTemplates(catalog, "CAR", "PRICE", "", false));
        assertEquals(List.of(tBus, tKitty, tFast), GuiManager.filterAndSortTemplates(catalog, "CAR", "SEATS", "", false));
        assertEquals(List.of(tFast, tHeli, tKitty, tBus), GuiManager.filterAndSortTemplates(catalog, "ALL", "SPEED", "", false));
    }

    @Test
    void testExpandedPlaceholderApiValues(@TempDir Path tmpDir) throws Exception {
        DatabaseManager db = new DatabaseManager(tmpDir.resolve("papi.db"), Logger.getAnonymousLogger());
        db.initializeSchema();
        VehicleRenderer renderer = new VehicleRenderer(1, 1, 64, Logger.getAnonymousLogger());
        VehicleManager vm = new VehicleManager(db, renderer);
        UUID owner = UUID.randomUUID();
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_kitty_coupe", owner);
        ov.setCustomName("My Kitty");
        ov.setLicensePlate("KIT-99");
        ov.setVipFxId("kitty");
        ov.setLocked(true);
        ov.setEngineHealth(80.0);
        ov.setBodyHealth(60.0);
        ov.setTireHealth(40.0);
        ov.setBatteryHealth(90.0);
        ov.setCurrentFuel(30.0);
        ov.syncOverallHealth(200.0);
        vm.registerOwnedVehicle(ov);

        OwnedVehicle imp = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", owner);
        imp.setImpounded(true);
        vm.registerOwnedVehicle(imp);

        VehicleTemplate tpl = makeTemplate("cv_kitty_coupe", "Hello Kitty Skyline", VehicleCategory.CAR, 120, 125000, 4);
        ActiveVehicle active = new ActiveVehicle(ov, tpl, new Location(null, 0, 64, 0));
        active.setCurrentSpeedKmh(75.4);
        active.setCruiseSpeedKmh(60.0);

        // Riding fallbacks when null
        assertEquals("0", CityVehiclesExpansion.resolveVehiclePlaceholder(null, "engine_health"));
        assertEquals("None", CityVehiclesExpansion.resolveVehiclePlaceholder(null, "vipfx"));
        assertEquals("false", CityVehiclesExpansion.resolveVehiclePlaceholder(null, "locked"));
        assertEquals("-", CityVehiclesExpansion.resolveVehiclePlaceholder(null, "template"));

        // Riding active values (standardized to MPH)
        assertEquals("47", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "speed"));
        assertEquals("37", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "cruise_speed"));
        assertEquals("80", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "engine_health"));
        assertEquals("60", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "body_health"));
        assertEquals("40", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "tire_health"));
        assertEquals("90", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "battery_health"));
        assertEquals("200", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "health_max"));
        assertEquals("67", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "health_pct"));
        assertEquals("50.0", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "fuel_max"));
        assertEquals("Hello Kitty", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "vipfx"));
        assertEquals("Hello Kitty Skyline", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "template"));
        assertEquals("cv_kitty_coupe", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "template_id"));
        assertEquals("true", CityVehiclesExpansion.resolveVehiclePlaceholder(active, "locked"));

        // Offline/player counts
        CityVehiclesExpansion exp = new CityVehiclesExpansion(vm, "1.18");
        Player ownerPlayer = mockPlayer(owner, Map.of("cityvehicles.garage.limit.25", true));
        assertEquals("2", exp.onRequest(ownerPlayer, "owned_count"));
        assertEquals("0", exp.onRequest(ownerPlayer, "active_count"));
        assertEquals("1", exp.onRequest(ownerPlayer, "impounded_count"));
        assertEquals("25", exp.onRequest(ownerPlayer, "garage_limit"));

        db.shutdownAndFlush(List.of(), List.of());
    }

    @Test
    void testMessageServiceFormattingFallbackAndButtons() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("prefix", "[CV] ");
        cfg.set("enable-minimessage", true);
        cfg.set("messages.hello", "<green>Hello %name%!");
        MessageService ms = new MessageService(cfg, Logger.getAnonymousLogger());

        Component rendered = ms.render("hello", Map.of("name", "Sharan"));
        assertEquals("[CV] Hello Sharan!", PlainTextComponentSerializer.plainText().serialize(rendered));

        // Legacy fallback when enable-minimessage is false
        cfg.set("enable-minimessage", false);
        cfg.set("messages.legacy", "&aLegacy &e%val%");
        Component legacy = ms.render("legacy", Map.of("val", "OK"));
        assertEquals("[CV] Legacy OK", PlainTextComponentSerializer.plainText().serialize(legacy));

        String btn = MessageService.acceptDeclineButtons("/cv accept", "/cv decline", "Accept it", "Decline it");
        assertTrue(btn.contains("<click:run_command:'/cv accept'>"));
        assertTrue(btn.contains("<click:run_command:'/cv decline'>"));
        assertTrue(btn.contains("<hover:show_text:'Accept it'>"));
        assertTrue(btn.contains("<hover:show_text:'Decline it'>"));
    }

    @Test
    void testMarriageSpouseAccessRespectsConfigAndContractLock() {
        UUID ownerId = UUID.randomUUID();
        UUID spouseId = UUID.randomUUID();
        UUID strangerId = UUID.randomUUID();

        OwnedVehicle car = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", ownerId);
        Player spouse = mockPlayer(spouseId, Map.of("cityvehicles.ride.*", true));
        Player stranger = mockPlayer(strangerId, Map.of("cityvehicles.ride.*", true));

        CityMarriageBridge bridge = new CityMarriageBridge();
        bridge.loadSnapshot(List.<UUID[]>of(new UUID[]{ownerId, spouseId}));

        // Disabled by default
        CityPermissions.configureMarriageBridge(bridge, false);
        assertFalse(CityPermissions.canDriveOwnedVehicle(spouse, car, null));
        assertFalse(CityPermissions.hasVehicleAccess(spouse, car, null, GaragePermission.LOCK));

        // Enabled: spouse can drive, lock, and spawn, NOT remove/delete; stranger still blocked
        CityPermissions.configureMarriageBridge(bridge, true);
        assertTrue(CityPermissions.canDriveOwnedVehicle(spouse, car, null));
        assertTrue(CityPermissions.hasVehicleAccess(spouse, car, null, GaragePermission.RIDE));
        assertTrue(CityPermissions.hasVehicleAccess(spouse, car, null, GaragePermission.LOCK));
        assertTrue(CityPermissions.hasVehicleAccess(spouse, car, null, GaragePermission.SPAWN));
        assertFalse(CityPermissions.hasVehicleAccess(spouse, car, null, GaragePermission.DELETE));
        assertFalse(CityPermissions.canDriveOwnedVehicle(stranger, car, null));

        // Active contract VehicleAccessPolicy overrides spouse access
        CityPermissions.setAccessPolicy(new VehicleAccessPolicy() {
            @Override
            public Boolean overrideAccess(Player player, OwnedVehicle vehicle, GaragePermission permission) {
                return Boolean.FALSE;
            }

            @Override
            public Boolean overrideDrive(Player player, OwnedVehicle vehicle) {
                return Boolean.FALSE;
            }

            @Override
            public boolean isTitleLocked(OwnedVehicle vehicle) {
                return true;
            }

            @Override
            public String describeLock(OwnedVehicle vehicle) {
                return "Locked under contract";
            }
        });
        assertFalse(CityPermissions.canDriveOwnedVehicle(spouse, car, null));
        assertFalse(CityPermissions.hasVehicleAccess(spouse, car, null, GaragePermission.LOCK));
    }
}
