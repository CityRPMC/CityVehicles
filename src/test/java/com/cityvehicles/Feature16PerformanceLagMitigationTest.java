package com.cityvehicles;

import com.cityvehicles.interaction.RadioManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.ops.PerformanceMonitor;
import com.cityvehicles.ops.PerformanceMonitor.DegradeTier;
import com.cityvehicles.ops.PerformanceMonitor.Subsystem;
import com.cityvehicles.physics.PhysicsEngine;
import com.cityvehicles.render.VehicleRenderer;
import com.cityvehicles.showroom.ShowroomListingManager;
import com.cityvehicles.storage.DatabaseManager;
import org.bukkit.Location;
import org.bukkit.configuration.file.YamlConfiguration;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for Feature 16 (F19): {@link PerformanceMonitor} 2-stage low-TPS hysteresis,
 * subsystem avg/peak tracking, packed-long spatial chunk keys, yaw-only offset fast path parity,
 * O(1) persistent parked-vehicle chunk index, showroom auto-hide vs manual-hide precedence,
 * idle radio short-circuit, and {@code config.yml} defaults.
 */
class Feature16PerformanceLagMitigationTest {

    @Test
    void testDegradeTierHysteresisWithUserThresholds() {
        // User thresholds: Tier 1 = 15.0 (resume 16.5), Tier 2 = 10.0 (resume 12.0)
        assertEquals(DegradeTier.NORMAL, PerformanceMonitor.evaluateTier(DegradeTier.NORMAL, 20.0, 15.0, 16.5, 10.0, 12.0));
        assertEquals(DegradeTier.NORMAL, PerformanceMonitor.evaluateTier(DegradeTier.NORMAL, 15.0, 15.0, 16.5, 10.0, 12.0));
        assertEquals(DegradeTier.ELEVATED, PerformanceMonitor.evaluateTier(DegradeTier.NORMAL, 14.9, 15.0, 16.5, 10.0, 12.0));

        // Stay ELEVATED between 15.0 and 16.5 (hysteresis)
        assertEquals(DegradeTier.ELEVATED, PerformanceMonitor.evaluateTier(DegradeTier.ELEVATED, 16.0, 15.0, 16.5, 10.0, 12.0));
        assertEquals(DegradeTier.NORMAL, PerformanceMonitor.evaluateTier(DegradeTier.ELEVATED, 16.5, 15.0, 16.5, 10.0, 12.0));

        // Drop straight into CRITICAL below 10.0
        assertEquals(DegradeTier.CRITICAL, PerformanceMonitor.evaluateTier(DegradeTier.NORMAL, 9.5, 15.0, 16.5, 10.0, 12.0));
        assertEquals(DegradeTier.CRITICAL, PerformanceMonitor.evaluateTier(DegradeTier.ELEVATED, 9.9, 15.0, 16.5, 10.0, 12.0));

        // Stay CRITICAL between 10.0 and 12.0, step up to ELEVATED at 12.0, NORMAL at 16.5
        assertEquals(DegradeTier.CRITICAL, PerformanceMonitor.evaluateTier(DegradeTier.CRITICAL, 11.9, 15.0, 16.5, 10.0, 12.0));
        assertEquals(DegradeTier.ELEVATED, PerformanceMonitor.evaluateTier(DegradeTier.CRITICAL, 12.0, 15.0, 16.5, 10.0, 12.0));
        assertEquals(DegradeTier.ELEVATED, PerformanceMonitor.evaluateTier(DegradeTier.CRITICAL, 16.0, 15.0, 16.5, 10.0, 12.0));
        assertEquals(DegradeTier.NORMAL, PerformanceMonitor.evaluateTier(DegradeTier.CRITICAL, 17.0, 15.0, 16.5, 10.0, 12.0));
    }

    @Test
    void testSubsystemTimingAndResetPeaks() {
        PerformanceMonitor mon = new PerformanceMonitor();
        mon.recordNanos(Subsystem.PHYSICS, 100_000L); // 100 us
        mon.recordNanos(Subsystem.PHYSICS, 500_000L); // 500 us -> peak=500, avg=140
        var stats = mon.getStats(Subsystem.PHYSICS);
        assertEquals(2L, stats.samples());
        assertEquals(500.0, stats.peakMicros(), 0.01);
        assertEquals(140.0, stats.avgMicros(), 0.01);

        mon.setCurrentTierForTest(DegradeTier.CRITICAL);
        assertTrue(mon.shouldPauseCosmeticParticles());
        assertTrue(mon.shouldThrottleHitboxesAndHud());
        assertTrue(mon.shouldPauseHeadlightBeams());
        assertTrue(mon.shouldRestrictRadioToOccupants());

        mon.resetPeaks();
        var afterReset = mon.getStats(Subsystem.PHYSICS);
        assertEquals(0.0, afterReset.peakMicros(), 0.001);
        assertEquals(0L, afterReset.samples());
        // Resetting peak counters must NOT disturb the active degrade tier
        assertEquals(DegradeTier.CRITICAL, mon.getCurrentTier());
    }

    @Test
    void testPackChunkKeyHandlesNegativeCoordsWithoutCollision() {
        long k1 = PhysicsEngine.packChunkKey(-5, -12);
        long k2 = PhysicsEngine.packChunkKey(-5, 12);
        long k3 = PhysicsEngine.packChunkKey(5, -12);
        long k4 = PhysicsEngine.packChunkKey(-5, -12);
        assertEquals(k1, k4);
        assertNotEquals(k1, k2);
        assertNotEquals(k1, k3);
        assertNotEquals(k2, k3);

        // Null-world vehicles are skipped safely by buildFastSpatialIndex
        assertTrue(PhysicsEngine.buildFastSpatialIndex(List.of()).isEmpty());
    }

    @Test
    void testYawOnlyComputeWorldOffsetMatchesQuaternionParity() {
        double[] yaws = {0.0, 45.0, 90.0, -90.0, 180.0, 237.5};
        double[][] offsets = {{1.2, 0.5, 2.7}, {-0.8, 0.0, -1.9}, {0.0, 1.3, 3.0}};
        for (double yaw : yaws) {
            Location center = new Location(null, 10.5, 64.0, -22.25, (float) yaw, 0f);
            Quaternionf q = new Quaternionf().rotateY((float) Math.toRadians(-yaw));
            for (double[] off : offsets) {
                Location fast = VehicleRenderer.computeWorldOffset(center, off[0], off[1], off[2], 0f, 0f);
                Vector3f expected = new Vector3f((float) off[0], (float) off[1], (float) off[2]).rotate(q);
                assertEquals(center.getX() + expected.x, fast.getX(), 1e-4, "X mismatch at yaw=" + yaw);
                assertEquals(center.getY() + expected.y, fast.getY(), 1e-4, "Y mismatch at yaw=" + yaw);
                assertEquals(center.getZ() + expected.z, fast.getZ(), 1e-4, "Z mismatch at yaw=" + yaw);
            }
        }
    }

    @Test
    void testPersistentChunkIndexLifecycle(@TempDir Path tmpDir) throws Exception {
        DatabaseManager db = new DatabaseManager(tmpDir.resolve("idx.db"), Logger.getAnonymousLogger());
        db.initializeSchema();
        VehicleRenderer renderer = new VehicleRenderer(1, 1, 96, Logger.getAnonymousLogger(), false);
        VehicleManager vm = new VehicleManager(db, renderer);

        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", UUID.randomUUID());
        ov.setPersistentSpawn(true);
        ov.setPersistentWorld("world");
        ov.setPersistentX(32.5); // chunk 2
        ov.setPersistentY(64.0);
        ov.setPersistentZ(-17.0); // chunk -2
        vm.registerOwnedVehicle(ov);

        assertEquals(Set.of(ov.getVehicleUuid()), vm.getIndexedPersistentVehiclesInChunk("world", 2, -2));
        assertEquals(1, vm.countUnloadedPersistentVehicles());

        // Moving parked position updates index cleanly
        ov.setPersistentX(65.0); // chunk 4
        vm.updatePersistentChunkIndex(ov);
        assertTrue(vm.getIndexedPersistentVehiclesInChunk("world", 2, -2).isEmpty());
        assertEquals(Set.of(ov.getVehicleUuid()), vm.getIndexedPersistentVehiclesInChunk("world", 4, -2));

        // Impounding removes vehicle from chunk index
        vm.impoundVehicle(ov, "Test impound");
        assertTrue(vm.getIndexedPersistentVehiclesInChunk("world", 4, -2).isEmpty());
        assertEquals(0, vm.countUnloadedPersistentVehicles());

        db.shutdownAndFlush(List.of(ov), List.of());
    }

    @Test
    void testShowroomAutoHideNeverOverridesManualHide(@TempDir Path tmpDir) throws Exception {
        DatabaseManager db = new DatabaseManager(tmpDir.resolve("sr.db"), Logger.getAnonymousLogger());
        db.initializeSchema();
        VehicleRenderer renderer = new VehicleRenderer(1, 1, 96, Logger.getAnonymousLogger(), false);
        VehicleManager vm = new VehicleManager(db, renderer);
        ShowroomListingManager sm = new ShowroomListingManager(
                tmpDir, Logger.getAnonymousLogger(), vm, null, null, null, null, null, null);

        assertFalse(sm.isHidden());
        sm.setAutoHiddenForLag(true);
        assertTrue(sm.isHidden());
        assertTrue(sm.isAutoHiddenForLag());
        sm.setAutoHiddenForLag(false);
        assertFalse(sm.isHidden());

        // Manual hide MUST remain hidden after auto-hide clears
        sm.setShowroomsHidden(true);
        sm.setAutoHiddenForLag(true);
        sm.setAutoHiddenForLag(false);
        assertTrue(sm.isHidden());
        assertTrue(sm.isManuallyHidden());

        // Unloading non-existent vehicle signboard is a safe no-op
        sm.unloadForVehicle(UUID.randomUUID());
        assertEquals(0, sm.getSpawnedSignEntityCount());

        db.shutdownAndFlush(List.of(), List.of());
    }

    @Test
    void testRadioIdleShortCircuitAndDisabledGuard() {
        RadioManager radio = new RadioManager();
        PerformanceMonitor mon = new PerformanceMonitor();
        radio.setPerformanceMonitor(mon);

        // Idle call with empty vehicle list must short-circuit without recording a radio tick
        radio.tickRadio(List.of());
        assertEquals(0L, mon.getStats(Subsystem.RADIO).samples());

        radio.setEnabled(false);
        assertFalse(radio.isEnabled());
        radio.tickRadio(List.of());
        assertEquals(0L, mon.getStats(Subsystem.RADIO).samples());
    }

    @Test
    void testPerformanceConfigDefaults() throws Exception {
        try (var in = getClass().getClassLoader().getResourceAsStream("config.yml")) {
            assertNotNull(in);
            YamlConfiguration cfg = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
            assertTrue(cfg.getBoolean("performance.sleep-stationary-vehicles"));
            assertEquals(4, cfg.getInt("performance.hud-update-interval-ticks"));
            assertTrue(cfg.getBoolean("performance.auto-degrade.enabled"));
            assertEquals(15.0, cfg.getDouble("performance.auto-degrade.tier1-tps"), 0.01);
            assertEquals(16.5, cfg.getDouble("performance.auto-degrade.tier1-resume-tps"), 0.01);
            assertEquals(10.0, cfg.getDouble("performance.auto-degrade.tier2-tps"), 0.01);
            assertEquals(12.0, cfg.getDouble("performance.auto-degrade.tier2-resume-tps"), 0.01);
            assertTrue(cfg.getBoolean("performance.auto-degrade.auto-hide-showrooms-on-critical"));
        }
    }
}
