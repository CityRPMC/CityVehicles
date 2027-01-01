package com.cityvehicles;

import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.economy.Payments;
import com.cityvehicles.enforcement.TicketManager;
import com.cityvehicles.interaction.RadioManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.listener.VehicleInteractionListener;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.physics.PhysicsEngine;
import com.cityvehicles.render.VehicleRenderer;
import com.cityvehicles.storage.DatabaseManager;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class BugfixAuditTest {

    private static final Logger LOG = Logger.getLogger("BugfixAuditTest");

    private static VehicleTemplate sampleTemplate(String id, double maxHealth) {
        VehicleStatSpec base = VehicleStatSpec.defaultForCategory(VehicleCategory.CAR);
        VehicleStatSpec stats = new VehicleStatSpec(
                120.0, base.maxSpeedUpgradeBonusKmh(), base.maxSpeedUpgradeStepKmh(), base.maxSpeedUpgradeCost(),
                base.baseFuelTankLiters(), base.maxFuelTankBonusLiters(), base.fuelTankUpgradeStepLiters(), base.fuelTankUpgradeCost(),
                base.fuelConsumptionRate(), "GASOLINE",
                base.baseAcceleration(), base.maxAccelerationBonus(), base.accelerationUpgradeStep(), base.accelerationUpgradeCost(),
                base.baseTurningRadius(), base.maxTurningRadiusBonus(), base.turningUpgradeStep(), base.turningUpgradeCost(),
                base.brakeForce(), maxHealth, base.liftoffSpeedKmh(),
                base.handbrakeDriftEnabled(), base.realisticGearboxEnabled(), base.realisticSteering(), base.exitWhileMoving(),
                base.hitboxLength(), base.hitboxWidth(), base.hitboxHeight(),
                base.surfaceMultipliers()
        );
        return new VehicleTemplate(id, id, VehicleCategory.CAR, stats,
                List.of(new SeatSpec("driver", 0, true, 0, 0.5, 0, 0f)),
                List.of(), 10_000.0, true, 27, Material.MINECART, null, null, new VisualSpec.ItemParts(List.of()));
    }

    private static OfflinePlayer fakeOffline(UUID id, String name) {
        return (OfflinePlayer) Proxy.newProxyInstance(
                OfflinePlayer.class.getClassLoader(),
                new Class<?>[]{OfflinePlayer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getName" -> name;
                    case "isOnline" -> false;
                    default -> null;
                }
        );
    }

    private static EconomyBridge fakeEconomy(Map<UUID, Double> balances, AtomicBoolean failDeposit) throws Exception {
        EconomyBridge bridge = new EconomyBridge(LOG, false);
        net.milkbowl.vault.economy.Economy econ = (net.milkbowl.vault.economy.Economy) Proxy.newProxyInstance(
                net.milkbowl.vault.economy.Economy.class.getClassLoader(),
                new Class<?>[]{net.milkbowl.vault.economy.Economy.class},
                (proxy, method, args) -> {
                    String n = method.getName();
                    if ("getName".equals(n)) return "FakeEcon";
                    if ("has".equals(n) && args.length == 2) {
                        OfflinePlayer p = (OfflinePlayer) args[0];
                        double amt = (Double) args[1];
                        return balances.getOrDefault(p.getUniqueId(), 0.0) >= amt;
                    }
                    if ("getBalance".equals(n)) {
                        OfflinePlayer p = (OfflinePlayer) args[0];
                        return balances.getOrDefault(p.getUniqueId(), 0.0);
                    }
                    if ("withdrawPlayer".equals(n)) {
                        OfflinePlayer p = (OfflinePlayer) args[0];
                        double amt = (Double) args[1];
                        double cur = balances.getOrDefault(p.getUniqueId(), 0.0);
                        if (cur < amt) {
                            return new net.milkbowl.vault.economy.EconomyResponse(
                                    amt, cur, net.milkbowl.vault.economy.EconomyResponse.ResponseType.FAILURE, "insufficient");
                        }
                        balances.put(p.getUniqueId(), cur - amt);
                        return new net.milkbowl.vault.economy.EconomyResponse(
                                amt, cur - amt, net.milkbowl.vault.economy.EconomyResponse.ResponseType.SUCCESS, "");
                    }
                    if ("depositPlayer".equals(n)) {
                        OfflinePlayer p = (OfflinePlayer) args[0];
                        double amt = (Double) args[1];
                        if (failDeposit.get() && p.getUniqueId().getMostSignificantBits() == 2L) {
                            return new net.milkbowl.vault.economy.EconomyResponse(
                                    amt, balances.getOrDefault(p.getUniqueId(), 0.0),
                                    net.milkbowl.vault.economy.EconomyResponse.ResponseType.FAILURE, "bank_down");
                        }
                        double next = balances.getOrDefault(p.getUniqueId(), 0.0) + amt;
                        balances.put(p.getUniqueId(), next);
                        return new net.milkbowl.vault.economy.EconomyResponse(
                                amt, next, net.milkbowl.vault.economy.EconomyResponse.ResponseType.SUCCESS, "");
                    }
                    return null;
                }
        );
        Field f = EconomyBridge.class.getDeclaredField("vaultEconomy");
        f.setAccessible(true);
        f.set(bridge, econ);
        return bridge;
    }

    @Test
    void testPaymentsTransferAndAutoRefundOnDepositFailure() throws Exception {
        UUID buyerId = new UUID(1L, 1L);
        UUID sellerId = new UUID(2L, 2L);
        Map<UUID, Double> balances = new java.util.HashMap<>();
        balances.put(buyerId, 500.0);
        balances.put(sellerId, 100.0);
        AtomicBoolean failSeller = new AtomicBoolean(true);
        EconomyBridge econ = fakeEconomy(balances, failSeller);

        OfflinePlayer buyer = fakeOffline(buyerId, "Buyer");
        OfflinePlayer seller = fakeOffline(sellerId, "Seller");

        Payments.TransferResult failed = Payments.transferPlayerToPlayer(
                econ, buyer, seller, 250.0, null, "P2P_SALE", null, "test", LOG);
        assertFalse(failed.success());
        assertTrue(failed.refunded());
        assertEquals("deposit_failed", failed.failureReason());
        assertEquals(500.0, balances.get(buyerId), 0.01);
        assertEquals(100.0, balances.get(sellerId), 0.01);

        failSeller.set(false);
        Payments.TransferResult ok = Payments.transferPlayerToPlayer(
                econ, buyer, seller, 250.0, null, "P2P_SALE", null, "test", LOG);
        assertTrue(ok.success());
        assertEquals(250.0, balances.get(buyerId), 0.01);
        assertEquals(350.0, balances.get(sellerId), 0.01);
    }

    @Test
    void testComponentHealthChangesSyncOverallHealthAndBrokenFlag() {
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", UUID.randomUUID());
        ov.restoreAllComponents(200.0);
        assertEquals(200.0, ov.getCurrentHealth(), 0.01);
        assertFalse(ov.isBroken());

        // Dropping battery health must immediately lower overall HP (weight 0.10)
        ov.setBatteryHealth(0.0);
        assertEquals(180.0, ov.getCurrentHealth(), 0.01);
        assertFalse(ov.isBroken());

        // Dropping engine health to 0 marks vehicle broken automatically
        ov.setEngineHealth(0.0);
        assertTrue(ov.isBroken());
        assertEquals(100.0, ov.getCurrentHealth(), 0.01);

        // Raw DB hydration preserves loaded currentHealth without overwriting with default maxHealth
        OwnedVehicle hydrated = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", UUID.randomUUID());
        hydrated.setCurrentHealth(142.5);
        hydrated.setComponentHealthRaw(50.0, 60.0, 70.0, 80.0);
        assertEquals(142.5, hydrated.getCurrentHealth(), 0.01);
    }

    @Test
    void testRadioSkipsEmptyVehicles() {
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", UUID.randomUUID());
        ov.setActiveRadioStation("synthwave_fm");
        ActiveVehicle av = new ActiveVehicle(ov, sampleTemplate("cv_sedan", 100.0), new Location(null, 0, 64, 0));

        assertFalse(RadioManager.shouldPlayVehicleRadio(av), "Empty parked cars must not play radio");
        av.getSeatedPlayers().put(0, UUID.randomUUID());
        assertTrue(RadioManager.shouldPlayVehicleRadio(av), "Occupied car with station must play radio");
        ov.setActiveRadioStation(null);
        assertFalse(RadioManager.shouldPlayVehicleRadio(av), "Car with no station must not play radio");
    }

    @Test
    void testAircraftProbeOffsetsIncludeTopRoofAndSidesAndCruiseRespectsSpeedZone() {
        List<double[]> climbing = PhysicsEngine.computeAircraftProbeOffsets(2.0, 3.0, 2.5, true, true);
        boolean hasRoof = climbing.stream().anyMatch(p -> p[3] > 0.5 && p[1] >= 2.5);
        boolean hasWingtipLeft = climbing.stream().anyMatch(p -> p[0] <= -2.0 && p[3] < 0.5);
        boolean hasWingtipRight = climbing.stream().anyMatch(p -> p[0] >= 2.0 && p[3] < 0.5);
        assertTrue(hasRoof, "Climbing aircraft must probe overhead roof corners");
        assertTrue(hasWingtipLeft && hasWingtipRight, "Aircraft must probe both wingtip sides");

        List<double[]> level = PhysicsEngine.computeAircraftProbeOffsets(2.0, 3.0, 2.5, true, false);
        assertFalse(level.stream().anyMatch(p -> p[3] > 0.5), "Level flight should not run roof probes");

        assertEquals(45.0, PhysicsEngine.resolveEffectiveCruiseTarget(90.0, 45.0), 0.01);
        assertEquals(40.0, PhysicsEngine.resolveEffectiveCruiseTarget(40.0, 60.0), 0.01);
        assertEquals(90.0, PhysicsEngine.resolveEffectiveCruiseTarget(90.0, 0.0), 0.01);
    }

    @Test
    void testDismountExitNeverDropsBelowRoadSurface() {
        assertEquals(64.0, VehicleInteractionListener.clampExitY(64.25, 62.0), 1e-6);
        assertEquals(64.0, VehicleInteractionListener.clampExitY(64.0, 63.9), 1e-6);
        assertEquals(65.5, VehicleInteractionListener.clampExitY(64.0, 65.5), 1e-6);

        org.bukkit.Location vehLoc = new org.bukkit.Location(null, 10.0, 64.2, 20.0, 0f, 0f);
        org.bukkit.Location fallback = VehicleInteractionListener.resolveSafeExitLocation(
                vehLoc, 0.4, 2.5, 5.0, 2.0, 90f, 0f);
        assertTrue(fallback.getY() >= vehLoc.getY() + 1.0,
                "Fallback exit must place player cleanly above the vehicle road level, got " + fallback.getY());
        assertEquals(90f, fallback.getYaw(), 1e-4);
    }

    @Test
    void testSyncDefaultModelNamesRunsOnceAndPreservesLaterRenames(@TempDir Path tmp) throws Exception {
        DatabaseManager db = new DatabaseManager(tmp.resolve("names.db"), LOG);
        db.initializeSchema();
        VehicleRenderer renderer = new VehicleRenderer(2, 3, 64, LOG);
        VehicleManager vm = new VehicleManager(db, renderer);

        VehicleTemplate tpl190e = new VehicleTemplate(
                "cv_190e", "Bends 190E", VehicleCategory.CAR,
                VehicleStatSpec.defaultForCategory(VehicleCategory.CAR),
                List.of(), List.of(), 1000.0, true, 0,
                org.bukkit.Material.MINECART, null, null, null
        );
        VehicleTemplate tplPlane = new VehicleTemplate(
                "cv_prop_plane", "Skyline Prop Plane", VehicleCategory.PLANE,
                VehicleStatSpec.defaultForCategory(VehicleCategory.PLANE),
                List.of(), List.of(), 1000.0, true, 0,
                org.bukkit.Material.MINECART, null, null, null
        );
        vm.getTemplateRegistryMap().put("cv_190e", tpl190e);
        vm.getTemplateRegistryMap().put("cv_prop_plane", tplPlane);

        UUID owner = UUID.randomUUID();
        OwnedVehicle car = new OwnedVehicle(UUID.randomUUID(), "cv_190e", owner);
        car.setCustomName("Alfa Romeo 159");
        OwnedVehicle plane = new OwnedVehicle(UUID.randomUUID(), "cv_prop_plane", owner);
        plane.setCustomName("Plane-v2");
        db.saveVehicle(car);
        db.saveVehicle(plane);

        vm.loadFromDatabase();
        assertEquals("Bends 190E", vm.getOwnedVehicle(car.getVehicleUuid()).orElseThrow().getCustomName());
        assertEquals("Skyline Prop Plane", vm.getOwnedVehicle(plane.getVehicleUuid()).orElseThrow().getCustomName());
        assertEquals("1", db.getMeta("synced_default_model_names"));

        // Subsequent custom rename by player must survive next boot
        OwnedVehicle loadedCar = vm.getOwnedVehicle(car.getVehicleUuid()).orElseThrow();
        loadedCar.setCustomName("My Custom Ride");
        db.saveVehicle(loadedCar);

        VehicleManager vm2 = new VehicleManager(db, renderer);
        vm2.getTemplateRegistryMap().put("cv_190e", tpl190e);
        vm2.getTemplateRegistryMap().put("cv_prop_plane", tplPlane);
        vm2.loadFromDatabase();
        assertEquals("My Custom Ride", vm2.getOwnedVehicle(car.getVehicleUuid()).orElseThrow().getCustomName());
        db.shutdownAndFlush(List.of(), List.of());
    }

    @Test
    void testMiniMessageEscapeBlocksFormattingInjection() {
        String malicious = "<red><click:run_command:'/op me'>Click</click>";
        String escaped = MessageService.escape(malicious);
        assertFalse(escaped.equals(malicious));
        assertTrue(escaped.contains("\\<red>"));
        assertEquals("", MessageService.escape(null));
    }

    @Test
    void testDuplicatePersonalGaragesMergedAndOwnerlessSharedGarageFallback(@TempDir Path tmp) throws Exception {
        DatabaseManager db = new DatabaseManager(tmp.resolve("garages.db"), LOG);
        db.initializeSchema();
        VehicleRenderer renderer = new VehicleRenderer(1, 1, 64, LOG);
        VehicleManager vm = new VehicleManager(db, renderer);

        UUID owner = UUID.randomUUID();
        Garage primary = new Garage(owner.toString(), "Personal Garage", owner, true);
        Garage dup = new Garage("dup_" + owner.toString().substring(0, 8), "Personal Garage", owner, true);
        OwnedVehicle ov1 = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", owner);
        ov1.setGarageName(primary.getName());
        primary.getVehicleUuids().add(ov1.getVehicleUuid());
        OwnedVehicle ov2 = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", owner);
        ov2.setGarageName(dup.getName());
        dup.getVehicleUuids().add(ov2.getVehicleUuid());

        db.saveGarage(primary);
        db.saveGarage(dup);
        db.saveVehicle(ov1);
        db.saveVehicle(ov2);

        // Shared garage holding an ownerless corp/server vehicle
        Garage shared = new Garage("shared_lot", "Shared Lot", owner, false);
        OwnedVehicle serverCar = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", null);
        serverCar.setGarageName(shared.getName());
        shared.getVehicleUuids().add(serverCar.getVehicleUuid());
        db.saveGarage(shared);
        db.saveVehicle(serverCar);

        vm.loadFromDatabase();
        assertTrue(vm.getGarage(dup.getName()).isEmpty(), "Duplicate personal garage must be merged & removed");
        assertEquals(primary.getName(), vm.getOwnedVehicle(ov2.getVehicleUuid()).orElseThrow().getGarageName());
        assertEquals(2, vm.getGarage(primary.getName()).orElseThrow().getVehicleUuids().size());

        // Deleting shared garage moves ownerless vehicle into fallback 'server' garage instead of stranding it
        assertTrue(vm.deleteSharedGarage("shared_lot"));
        assertEquals("server", vm.getOwnedVehicle(serverCar.getVehicleUuid()).orElseThrow().getGarageName());
        assertTrue(vm.getGarage("server").isPresent());
        db.shutdownAndFlush(List.of(), List.of());
    }

    @Test
    void testUnknownTemplateRefusesSpawnInsteadOfRandomFallback(@TempDir Path tmp) throws Exception {
        DatabaseManager db = new DatabaseManager(tmp.resolve("spawn.db"), LOG);
        db.initializeSchema();
        VehicleRenderer renderer = new VehicleRenderer(1, 1, 64, LOG);
        VehicleManager vm = new VehicleManager(db, renderer);
        vm.registerTemplate(sampleTemplate("cv_sedan", 100.0));

        OwnedVehicle orphan = new OwnedVehicle(UUID.randomUUID(), "cv_removed_model", UUID.randomUUID());
        Location loc = new Location(null, 0, 64, 0);
        // Must refuse spawn rather than substituting cv_sedan
        assertTrue(vm.spawnVehicle(orphan, loc, null).isEmpty());
        assertTrue(vm.getActiveVehicles().isEmpty());
        db.shutdownAndFlush(List.of(), List.of());
    }

    @Test
    void testPragmaTableInfoMigrationAndAsyncTicketInsertAuditPendingItems(@TempDir Path tmp) throws Exception {
        DatabaseManager db = new DatabaseManager(tmp.resolve("async.db"), LOG);
        db.initializeSchema();
        // Re-running initialize() uses PRAGMA table_info cleanly without throwing
        assertDoesNotThrow(db::initializeSchema);

        TicketManager tm = new TicketManager(db, LOG);
        tm.load();
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", UUID.randomUUID());
        ov.setLicensePlate("TST-999");
        var t1 = tm.issue(ov, "SpeedCam:1", 250.0, "Speeding", false);
        var t2 = tm.issue(ov, "SpeedCam:2", 150.0, "Speeding", false);
        assertEquals(t1.id() + 1, t2.id());

        AtomicReference<List<DatabaseManager.AuditRow>> auditRef = new AtomicReference<>();
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        db.insertAuditAsync(System.currentTimeMillis(), "Officer", "TICKET", ov.getVehicleUuid(), "TST-999", "test");
        db.queryAuditAsync("TST-999", 10, rows -> {
            auditRef.set(rows);
            latch.countDown();
        }, err -> latch.countDown());
        assertTrue(latch.await(5, java.util.concurrent.TimeUnit.SECONDS));
        assertNotNull(auditRef.get());
        assertFalse(auditRef.get().isEmpty());

        java.util.concurrent.CountDownLatch pendingLatch = new java.util.concurrent.CountDownLatch(1);
        AtomicReference<List<org.bukkit.inventory.ItemStack[]>> pendingRef = new AtomicReference<>();
        db.takePendingItemsAsync(UUID.randomUUID(), items -> {
            pendingRef.set(items);
            pendingLatch.countDown();
        }, err -> pendingLatch.countDown());
        assertTrue(pendingLatch.await(5, java.util.concurrent.TimeUnit.SECONDS));
        assertNotNull(pendingRef.get());
        assertTrue(pendingRef.get().isEmpty());

        db.shutdownAndFlush(List.of(), List.of());
    }

    @Test
    void testNoDuplicateUnzippedPackFolderInResources() {
        Path unzipped = Path.of("src/main/resources/pack/CityVehicles-Pack");
        Path zip = Path.of("src/main/resources/pack/CityVehicles-Pack.zip");
        assertTrue(Files.isRegularFile(zip), "CityVehicles-Pack.zip must exist");
        assertFalse(Files.exists(unzipped), "Duplicate unzipped CityVehicles-Pack/ folder must not ship in resources");
    }
}
