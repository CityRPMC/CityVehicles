package com.cityvehicles;

import com.cityvehicles.integration.CityRealtyBridge;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.render.VehicleRenderer;
import com.cityvehicles.showroom.ShowroomListingManager;
import com.cityvehicles.storage.DatabaseManager;
import com.cityvehicles.transfer.TempTransfer;
import com.cityvehicles.transfer.TransferManager;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class Feature7TransfersShowroomCityCorpTest {

    private static Player mockPlayer(UUID uuid) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uuid;
                    case "isOnline" -> true;
                    case "hasPermission" -> false;
                    case "equals" -> args[0] == proxy;
                    case "hashCode" -> uuid.hashCode();
                    default -> null;
                }
        );
    }

    private static VehicleTemplate makeTemplate(String id, String displayName) {
        VehicleStatSpec stats = VehicleStatSpec.defaultForCategory(VehicleCategory.CAR);
        return new VehicleTemplate(
                id, displayName, VehicleCategory.CAR, stats,
                List.of(new SeatSpec("driver", 0, true, 0.0, 0.5, 0.0, 0f)),
                List.of(), 10000.0, true, 0,
                Material.MINECART, null, null, new VisualSpec.ItemParts(List.of())
        );
    }

    @Test
    void testDurationParsingSupportsAllUnitsAndRejectsInvalid() {
        assertEquals(30L * 60_000L, TransferManager.parseDurationMs("30m"));
        assertEquals(15L * 60_000L, TransferManager.parseDurationMs("15min"));
        assertEquals(12L * 3_600_000L, TransferManager.parseDurationMs("12h"));
        assertEquals(2L * 3_600_000L, TransferManager.parseDurationMs("2hrs"));
        assertEquals(7L * 86_400_000L, TransferManager.parseDurationMs("7d"));
        assertEquals(3L * 86_400_000L, TransferManager.parseDurationMs("3days"));
        assertEquals(14L * 86_400_000L, TransferManager.parseDurationMs("2w"));
        assertEquals(7L * 86_400_000L, TransferManager.parseDurationMs("1wk"));
        assertEquals(30L * 86_400_000L, TransferManager.parseDurationMs("1mo"));
        assertEquals(60L * 86_400_000L, TransferManager.parseDurationMs("2months"));

        assertEquals(-1L, TransferManager.parseDurationMs(""));
        assertEquals(-1L, TransferManager.parseDurationMs(null));
        assertEquals(-1L, TransferManager.parseDurationMs("0h"));
        assertEquals(-1L, TransferManager.parseDurationMs("abc"));
        assertEquals(-1L, TransferManager.parseDurationMs("-5d"));
        assertEquals(-1L, TransferManager.parseDurationMs("10y"));
    }

    @Test
    void testFingerprintAndFormatTimeRemaining() {
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", UUID.randomUUID());
        ov.setLicensePlate("TR-07");
        ov.setCurrentHealth(100.0);

        String fp1 = TransferManager.computeFingerprint(ov);
        assertNotNull(fp1);
        assertFalse(fp1.isBlank());
        ov.setCurrentHealth(85.0);
        assertNotEquals(fp1, TransferManager.computeFingerprint(ov));

        long now = 1_000_000L;
        assertEquals("0s", TransferManager.formatTimeRemaining(now - 5_000L, now));
        assertTrue(TransferManager.formatTimeRemaining(now + 45_000L, now).contains("s"));
        assertTrue(TransferManager.formatTimeRemaining(now + 12 * 60_000L, now).contains("m"));
        assertTrue(TransferManager.formatTimeRemaining(now + 3 * 3_600_000L, now).contains("h"));
        assertTrue(TransferManager.formatTimeRemaining(now + 2 * 86_400_000L, now).contains("d"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void testLendedVehicleLocksTitleAndBlocksResaleAndGrantsLesseeDriveAccess(@TempDir Path tmpDir) throws Exception {
        DatabaseManager db = new DatabaseManager(tmpDir.resolve("lend.db"), Logger.getAnonymousLogger());
        db.initializeSchema();
        VehicleManager vm = new VehicleManager(db, new VehicleRenderer(1, 1, 64, Logger.getAnonymousLogger()));
        TransferManager tm = new TransferManager(vm, null, db, null, YamlConfiguration::new, Logger.getAnonymousLogger());

        UUID ownerId = UUID.randomUUID();
        UUID lesseeId = UUID.randomUUID();
        UUID strangerId = UUID.randomUUID();
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", ownerId);
        ov.setLicensePlate("LEND-01");

        TempTransfer active = new TempTransfer();
        active.id = UUID.randomUUID().toString();
        active.vehicleUuid = ov.getVehicleUuid().toString();
        active.plate = "LEND-01";
        active.ownerUuid = ownerId.toString();
        active.lesseeUuid = lesseeId.toString();
        active.startedAtMs = System.currentTimeMillis() - 1000L;
        active.endsAtMs = System.currentTimeMillis() + 3_600_000L;
        active.status = TempTransfer.Status.ACTIVE;

        Field activeMapField = TransferManager.class.getDeclaredField("activeByVehicle");
        activeMapField.setAccessible(true);
        ((Map<UUID, TempTransfer>) activeMapField.get(tm)).put(ov.getVehicleUuid(), active);

        assertTrue(tm.isTitleLocked(ov));
        assertTrue(tm.describeLock(ov).toLowerCase().contains("lended"));

        Player owner = mockPlayer(ownerId);
        Player lessee = mockPlayer(lesseeId);
        Player stranger = mockPlayer(strangerId);

        assertEquals(Boolean.TRUE, tm.overrideDrive(lessee, ov));
        assertEquals(Boolean.FALSE, tm.overrideDrive(stranger, ov));
        assertEquals(Boolean.FALSE, tm.overrideDrive(owner, ov));
        assertEquals(Boolean.TRUE, tm.overrideAccess(lessee, ov, GaragePermission.RIDE));
        assertEquals(Boolean.FALSE, tm.overrideAccess(lessee, ov, GaragePermission.TUNE));
        assertEquals(Boolean.FALSE, tm.overrideAccess(stranger, ov, GaragePermission.RIDE));

        db.shutdownAndFlush(List.of(), List.of());
    }

    @Test
    @SuppressWarnings("unchecked")
    void testShowroomPerPlotCapPersistenceAndLagHideToggle(@TempDir Path tmpDir) throws Exception {
        DatabaseManager db = new DatabaseManager(tmpDir.resolve("sr.db"), Logger.getAnonymousLogger());
        db.initializeSchema();
        VehicleManager vm = new VehicleManager(db, new VehicleRenderer(1, 1, 64, Logger.getAnonymousLogger()));
        vm.registerTemplate(makeTemplate("cv_sedan", "City Sedan"));
        TransferManager tm = new TransferManager(vm, null, db, null, YamlConfiguration::new, Logger.getAnonymousLogger());
        CityRealtyBridge realty = new CityRealtyBridge() {
            @Override
            public boolean isAvailable() { return true; }

            @Override
            public Optional<String> getPlotIdAt(Location location) {
                return Optional.of("plot_downtown_1");
            }
        };

        ShowroomListingManager sm = new ShowroomListingManager(
                tmpDir, Logger.getAnonymousLogger(), vm, null, null, null, realty, tm, null);

        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("showroom.max-per-plot", 5);
        cfg.set("showroom.max-per-player-outside-plot", 5);

        UUID seller = UUID.randomUUID();
        Location loc = new Location(null, 10, 64, 10);

        Field mapField = ShowroomListingManager.class.getDeclaredField("listingsByVehicle");
        mapField.setAccessible(true);
        Map<UUID, ShowroomListingManager.ShowroomListing> map = (Map<UUID, ShowroomListingManager.ShowroomListing>) mapField.get(sm);

        for (int i = 0; i < 4; i++) {
            UUID vid = UUID.randomUUID();
            map.put(vid, new ShowroomListingManager.ShowroomListing(
                    vid, seller, null, 15000.0 + i * 1000, "world", 10 + i * 3, 64, 10, 0f, "plot_downtown_1", System.currentTimeMillis()));
        }
        assertEquals(4, sm.countListingsInPlot("plot_downtown_1"));
        assertTrue(sm.canPlaceListing(loc, seller, cfg), "5th listing should be allowed under cap=5");

        UUID fifth = UUID.randomUUID();
        map.put(fifth, new ShowroomListingManager.ShowroomListing(
                fifth, seller, "ApexMotors", 25000.0, "world", 25, 64, 10, 0f, "plot_downtown_1", System.currentTimeMillis()));
        assertEquals(5, sm.countListingsInPlot("plot_downtown_1"));
        assertFalse(sm.canPlaceListing(loc, seller, cfg), "6th listing must be blocked by per-plot cap=5");

        // Persistence round-trip
        sm.save();
        ShowroomListingManager reloaded = new ShowroomListingManager(
                tmpDir, Logger.getAnonymousLogger(), vm, null, null, null, realty, tm, null);
        reloaded.load();
        assertEquals(5, reloaded.getAllListings().size());
        assertEquals(5, reloaded.countListingsInPlot("plot_downtown_1"));
        assertEquals("ApexMotors", reloaded.getListing(fifth).orElseThrow().corpName());

        // Admin lag hide/show toggle
        assertFalse(sm.isHidden());
        sm.setShowroomsHidden(true);
        assertTrue(sm.isHidden());
        sm.setShowroomsHidden(false);
        assertFalse(sm.isHidden());

        db.shutdownAndFlush(List.of(), List.of());
    }

    @Test
    void testUnredeemedKeyDisplayNameIsChestShopFriendly() {
        String label = VehicleItemManager.formatUnredeemedKeyDisplayName("City Sedan");
        assertEquals("City Sedan Key", label);
        assertFalse(label.contains("🔑"));
        assertFalse(label.contains(":"));
        assertTrue(label.endsWith(" Key"));
        assertEquals("City Sedan Key", VehicleItemManager.formatUnredeemedKeyDisplayName("City Sedan Key"));
        assertEquals("Vehicle Key", VehicleItemManager.formatUnredeemedKeyDisplayName(null));
    }

    @Test
    void testConfigAndPluginYmlContainFeature7Defaults() {
        try (InputStream cfgIn = getClass().getClassLoader().getResourceAsStream("config.yml");
             InputStream plIn = getClass().getClassLoader().getResourceAsStream("plugin.yml")) {
            assertNotNull(cfgIn);
            assertNotNull(plIn);
            YamlConfiguration cfg = YamlConfiguration.loadConfiguration(new InputStreamReader(cfgIn, StandardCharsets.UTF_8));
            YamlConfiguration pl = YamlConfiguration.loadConfiguration(new InputStreamReader(plIn, StandardCharsets.UTF_8));

            assertEquals(5, cfg.getInt("showroom.max-per-plot"));
            assertEquals(60, cfg.getInt("transfers.offer-timeout-seconds"));
            assertFalse(cfg.contains("agreements"), "Legacy agreements config section must be removed");
            assertTrue(pl.getStringList("softdepend").contains("CityRealty"));
        } catch (Exception e) {
            fail("Failed to load config.yml / plugin.yml: " + e.getMessage());
        }
    }
}
