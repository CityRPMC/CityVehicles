package com.cityvehicles;

import com.cityvehicles.model.BoneRole;
import com.cityvehicles.prefs.PlayerPrefsManager;
import com.cityvehicles.render.VehicleRenderer;
import com.cityvehicles.render.VehicleVisibilityCuller;
import com.cityvehicles.render.VehicleVisibilityCuller.CullingProfile;
import com.cityvehicles.render.VehicleVisibilityCuller.VehicleCandidate;
import com.cityvehicles.render.VehicleVisibilityCuller.VisibilityLevel;
import com.cityvehicles.storage.DatabaseManager;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for client FPS optimizations: Display frustum bounds, hologram-style per-player
 * visibility culling (detail radius, nearest-N parked cap, Low-FPS profile), SQLite migration
 * for {@code low_fps_mode}, and {@code config.yml} defaults.
 */
class Feature17ClientFpsCullingTest {

    @Test
    void testDisplayFrustumBoundsAreAlwaysPositive() {
        float[] body = VehicleRenderer.computePartDisplayBounds(BoneRole.CHASSIS, 2.35, 4.9, 2.15);
        assertTrue(body[0] >= 5.5f && body[1] >= 2.5f, "Body frustum bounds must encompass full vehicle");

        float[] wheel = VehicleRenderer.computePartDisplayBounds(BoneRole.FRONT_WHEEL, 2.35, 4.9, 2.15);
        assertEquals(1.6f, wheel[0], 0.001f);
        assertEquals(1.6f, wheel[1], 0.001f);

        float[] steer = VehicleRenderer.computePartDisplayBounds(BoneRole.STEERING_WHEEL, 2.35, 4.9, 2.15);
        assertTrue(steer[0] > 0f && steer[1] > 0f);
        assertTrue(VehicleRenderer.isDetailSubPart(BoneRole.FRONT_WHEEL));
        assertTrue(VehicleRenderer.isDetailSubPart(BoneRole.HEADLIGHT));
        assertFalse(VehicleRenderer.isDetailSubPart(BoneRole.CHASSIS));
    }

    @Test
    void testVisibilityCullerRangesAndParkedCap() {
        UUID riding = UUID.randomUUID();
        UUID movingFar = UUID.randomUUID();
        UUID parkedClose = UUID.randomUUID();
        UUID parkedMid = UUID.randomUUID();
        UUID parkedOverCap = UUID.randomUUID();
        UUID outOfRange = UUID.randomUUID();

        CullingProfile profile = new CullingProfile(72.0, 32.0, 20.0, 2);
        List<VehicleCandidate> candidates = List.of(
                new VehicleCandidate(riding, 10000.0, true, true),          // riding -> always FULL
                new VehicleCandidate(movingFar, 50.0 * 50.0, true, false),  // moving past detail -> BODY_ONLY (bypasses cap)
                new VehicleCandidate(parkedOverCap, 40.0 * 40.0, false, false),
                new VehicleCandidate(parkedClose, 10.0 * 10.0, false, false),
                new VehicleCandidate(parkedMid, 35.0 * 35.0, false, false),
                new VehicleCandidate(outOfRange, 90.0 * 90.0, false, false)
        );

        Map<UUID, VisibilityLevel> res = VehicleVisibilityCuller.computePlayerVisibility(candidates, profile);
        assertEquals(VisibilityLevel.FULL, res.get(riding));
        assertEquals(VisibilityLevel.BODY_ONLY, res.get(movingFar));
        assertEquals(VisibilityLevel.FULL, res.get(parkedClose));
        assertEquals(VisibilityLevel.BODY_ONLY, res.get(parkedMid));
        assertEquals(VisibilityLevel.HIDDEN, res.get(parkedOverCap), "3rd parked car must be hidden by cap=2");
        assertEquals(VisibilityLevel.HIDDEN, res.get(outOfRange));
    }

    @Test
    void testLowFpsProfileAppliesTighterBounds() {
        UUID carAt20m = UUID.randomUUID();
        UUID carAt45m = UUID.randomUUID();
        List<VehicleCandidate> list = List.of(
                new VehicleCandidate(carAt20m, 20.0 * 20.0, false, false),
                new VehicleCandidate(carAt45m, 45.0 * 45.0, false, false)
        );
        Map<UUID, VisibilityLevel> normal = VehicleVisibilityCuller.computePlayerVisibility(list, CullingProfile.DEFAULT_NORMAL);
        assertEquals(VisibilityLevel.FULL, normal.get(carAt20m));
        assertEquals(VisibilityLevel.BODY_ONLY, normal.get(carAt45m));

        Map<UUID, VisibilityLevel> lowFps = VehicleVisibilityCuller.computePlayerVisibility(list, CullingProfile.DEFAULT_LOW_FPS);
        assertEquals(VisibilityLevel.BODY_ONLY, lowFps.get(carAt20m));
        assertEquals(VisibilityLevel.HIDDEN, lowFps.get(carAt45m));
    }

    @Test
    void testLowFpsModeSqliteMigrationAndPersistence(@TempDir Path tmpDir) throws Exception {
        Path dbFile = tmpDir.resolve("prefs_lowfps.db");
        UUID legacyUid = UUID.fromString("00000000-0000-0000-0000-000000000042");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
             Statement st = conn.createStatement()) {
            st.execute("""
                CREATE TABLE cv_player_prefs (
                    player_uuid VARCHAR(36) PRIMARY KEY,
                    speed_unit VARCHAR(8) NOT NULL DEFAULT 'MPH',
                    hud_mode VARCHAR(12) NOT NULL DEFAULT 'FULL',
                    radio_muted INTEGER NOT NULL DEFAULT 0,
                    engine_muted INTEGER NOT NULL DEFAULT 0,
                    show_control_hints INTEGER NOT NULL DEFAULT 1,
                    low_fuel_warnings INTEGER NOT NULL DEFAULT 1
                );
            """);
            st.execute("INSERT INTO cv_player_prefs VALUES ('" + legacyUid + "', 'MPH', 'COMPACT', 0, 0, 1, 1);");
        }

        DatabaseManager db = new DatabaseManager(dbFile, Logger.getAnonymousLogger());
        db.initializeSchema();
        PlayerPrefsManager prefs = new PlayerPrefsManager(db, Logger.getAnonymousLogger());
        prefs.load();
        assertFalse(prefs.isLowFpsMode(legacyUid), "Migrated row defaults low_fps_mode to false");

        assertTrue(prefs.toggleLowFpsMode(legacyUid));
        db.shutdownAndFlush(List.of(), List.of());

        DatabaseManager db2 = new DatabaseManager(dbFile, Logger.getAnonymousLogger());
        db2.initializeSchema();
        PlayerPrefsManager prefs2 = new PlayerPrefsManager(db2, Logger.getAnonymousLogger());
        prefs2.load();
        assertTrue(prefs2.isLowFpsMode(legacyUid));
        assertEquals(PlayerPrefsManager.HudMode.COMPACT, prefs2.get(legacyUid).hudMode());
        db2.shutdownAndFlush(List.of(), List.of());
    }

    @Test
    void testCullingConfigDefaults() throws Exception {
        try (var in = getClass().getClassLoader().getResourceAsStream("config.yml")) {
            assertNotNull(in);
            YamlConfiguration cfg = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
            assertEquals(72, cfg.getInt("rendering.view-distance-blocks"));
            assertEquals(32, cfg.getInt("rendering.detail-view-distance-blocks"));
            assertTrue(cfg.getBoolean("performance.culling.enabled"));
            assertEquals(72, cfg.getInt("performance.culling.max-view-distance-blocks"));
            assertEquals(32, cfg.getInt("performance.culling.detail-distance-blocks"));
            assertEquals(20, cfg.getInt("performance.culling.sign-distance-blocks"));
            assertEquals(30, cfg.getInt("performance.culling.max-visible-parked-vehicles"));
            assertEquals(40, cfg.getInt("performance.culling.low-fps-view-distance-blocks"));
            assertEquals(16, cfg.getInt("performance.culling.low-fps-detail-distance-blocks"));
            assertEquals(12, cfg.getInt("performance.culling.low-fps-sign-distance-blocks"));
            assertEquals(12, cfg.getInt("performance.culling.low-fps-max-visible-parked"));
        }
    }
}
