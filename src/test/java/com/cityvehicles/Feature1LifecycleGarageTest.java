package com.cityvehicles;

import com.cityvehicles.gui.GuiManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.render.VehicleRenderer;
import com.cityvehicles.storage.DatabaseManager;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class Feature1LifecycleGarageTest {

    private static final Logger LOG = Logger.getLogger("Feature1Test");

    private static VehicleTemplate makeTemplate(String id, String name, int trunkSlots) {
        VehicleStatSpec stats = VehicleStatSpec.defaultForCategory(VehicleCategory.CAR);
        return new VehicleTemplate(id, name, VehicleCategory.CAR, stats,
                List.of(new SeatSpec("driver", 0, true, 0, 0.5, 0, 0f)),
                List.of(), 10_000.0, true, trunkSlots, Material.MINECART, null, null, new VisualSpec.ItemParts(List.of()));
    }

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

    @Test
    void testEffectiveTrunkSizeScalingAndZeroTruncation() {
        assertEquals(0, ActiveVehicle.computeEffectiveTrunkSize(0, null));
        assertEquals(9, ActiveVehicle.computeEffectiveTrunkSize(9, null));
        assertEquals(18, ActiveVehicle.computeEffectiveTrunkSize(18, null));
        assertEquals(27, ActiveVehicle.computeEffectiveTrunkSize(27, null));
        assertEquals(36, ActiveVehicle.computeEffectiveTrunkSize(30, null)); // rounds up to multiple of 9
        assertEquals(54, ActiveVehicle.computeEffectiveTrunkSize(72, null)); // capped at 54
    }

    @Test
    void testRememberParkedAtAndFavoriteSqliteRoundTrip(@TempDir Path tmp) throws Exception {
        DatabaseManager db = new DatabaseManager(tmp.resolve("f1.db"), LOG);
        db.initializeSchema();
        UUID owner = UUID.randomUUID();
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", owner);
        ov.setGarageName(owner.toString());
        ov.setCustomName("My Cruiser");
        ov.setFavorite(true);
        ov.setPersistentSpawn(true);
        ov.rememberParkedAt(new Location(fakeWorld("city"), 12.5, 64.0, -45.25, 90f, 0f));

        db.saveVehicle(ov);
        List<OwnedVehicle> loaded = db.loadAllVehicles();
        assertEquals(1, loaded.size());
        OwnedVehicle r = loaded.getFirst();
        assertTrue(r.isFavorite());
        assertTrue(r.isPersistentSpawn());
        assertEquals("city", r.getPersistentWorld());
        assertEquals(12.5, r.getPersistentX(), 0.001);
        assertEquals(64.0, r.getPersistentY(), 0.001);
        assertEquals(-45.25, r.getPersistentZ(), 0.001);
        assertEquals(90f, r.getPersistentYaw(), 0.001);
        db.shutdownAndFlush(List.of(), List.of());
    }

    @Test
    void testIsBoxClearDetectsWallsAndLowCeilings() {
        // Open space passes
        assertTrue(VehicleManager.isBoxClear(c -> false, 0.0, 64.0, 0.0, 1.0, 2.0, 2.0));
        // Solid wall on front-right corner fails
        assertFalse(VehicleManager.isBoxClear(
                c -> c[0] == 0 && c[1] == 64 && c[2] == 1,
                0.0, 64.0, 0.0, 1.0, 2.0, 2.0));
        // Low ceiling at y=65 fails for a 2.0-tall vehicle
        assertFalse(VehicleManager.isBoxClear(
                c -> c[1] == 65,
                0.0, 64.0, 0.0, 1.0, 2.0, 2.0));
        // Block far overhead at y=67 passes for a 2.0-tall vehicle
        assertTrue(VehicleManager.isBoxClear(
                c -> c[1] == 67,
                0.0, 64.0, 0.0, 1.0, 2.0, 2.0));
    }

    @Test
    void testFavoriteSortingAndLimit(@TempDir Path tmp) throws Exception {
        DatabaseManager db = new DatabaseManager(tmp.resolve("fav.db"), LOG);
        db.initializeSchema();
        VehicleManager vm = new VehicleManager(db, new VehicleRenderer(1, 1, 64, LOG));

        UUID owner = UUID.randomUUID();
        OwnedVehicle alpha = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", owner);
        alpha.setCustomName("Alpha");
        OwnedVehicle zuluFav = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", owner);
        zuluFav.setCustomName("Zulu");
        zuluFav.setFavorite(true);
        OwnedVehicle bravoFav = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", owner);
        bravoFav.setCustomName("Bravo");
        bravoFav.setFavorite(true);

        vm.registerOwnedVehicle(alpha);
        vm.registerOwnedVehicle(zuluFav);
        vm.registerOwnedVehicle(bravoFav);
        assertEquals(2, vm.countFavoriteVehicles(owner));

        // 1-arg getOrCreatePersonalGarage returns owner's garage cleanly
        Garage g = vm.getOrCreatePersonalGarage(owner);
        assertEquals(owner.toString(), g.getName());

        List<OwnedVehicle> sorted = GuiManager.filterAndSortGarageVehicles(
                new ArrayList<>(List.of(alpha, zuluFav, bravoFav)),
                "ALL", "NAME", Set.of(),
                id -> makeTemplate(id, id, 27));
        assertEquals("Bravo", sorted.get(0).getCustomName());
        assertEquals("Zulu", sorted.get(1).getCustomName());
        assertEquals("Alpha", sorted.get(2).getCustomName());
        db.shutdownAndFlush(List.of(), List.of());
    }

    @Test
    void testRekeyInvalidatesPreviousKeyGeneration() {
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", UUID.randomUUID());
        assertEquals(0, ov.getKeyGeneration());
        int next = ov.rekey();
        assertEquals(1, next);
        assertEquals(1, ov.getKeyGeneration());
        assertNotEquals(0, ov.getKeyGeneration(), "Lost key generation 0 must be invalidated after rekey");
    }

    @Test
    void testDisconnectTrackingPrunedAfterVehiclesStored(@TempDir Path tmp) throws Exception {
        DatabaseManager db = new DatabaseManager(tmp.resolve("disc.db"), LOG);
        db.initializeSchema();
        VehicleManager vm = new VehicleManager(db, new VehicleRenderer(1, 1, 64, LOG));
        UUID owner = UUID.randomUUID();
        vm.recordOwnerDisconnected(owner, 1000L);
        assertEquals(0, vm.cleanupDisconnectedOwnerVehicles(500L));
        // Second call still clean after pruning owner with 0 active vehicles
        assertEquals(0, vm.cleanupDisconnectedOwnerVehicles(500L));
        db.shutdownAndFlush(List.of(), List.of());
    }
}
