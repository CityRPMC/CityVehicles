package com.cityvehicles;

import com.cityvehicles.audio.NbsParser;
import com.cityvehicles.audio.NbsSong;
import com.cityvehicles.importer.VehiclesPlusMigrator;
import com.cityvehicles.interaction.RadioManager;
import com.cityvehicles.model.SirenMode;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.physics.DriverHudFormatter;
import com.cityvehicles.prefs.PlayerPrefsManager;
import com.cityvehicles.storage.DatabaseManager;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies Feature 4: OpenNBS parser + 19 bundled songs, multi-mode car radio (NBS + Minecraft discs + custom),
 * emergency-only multi-mode sirens, EV/bicycle vehicle-sense guardrails, and engine_muted SQLite migration.
 */
class Feature4AudioRadioSirenVehicleSenseTest {

    @TempDir
    Path tempDir;

    @Test
    void allBundledNbsSongsParseCleanlyAndMapInstruments() throws Exception {
        ClassLoader cl = getClass().getClassLoader();
        JsonArray manifest;
        try (InputStream in = cl.getResourceAsStream("radio/manifest.json")) {
            assertNotNull(in, "radio/manifest.json must exist");
            manifest = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonArray();
        }
        assertEquals(222, manifest.size(), "Expected exactly 222 verified real NBS tracks, got " + manifest.size());

        for (JsonElement el : manifest) {
            String file = el.getAsString();
            try (InputStream songIn = cl.getResourceAsStream("radio/nbs/" + file)) {
                assertNotNull(songIn, "Missing bundled NBS track: " + file);
                NbsSong song = NbsParser.parse(songIn, file.replace(".nbs", ""));
                assertFalse(song.getTitle().isBlank(), "Empty title for " + file);
                assertTrue(song.getTicksPerSecond() >= 2.0, "Invalid TPS for " + file);
                assertTrue(song.getNoteCount() > 100, "Too few notes parsed in " + file + ": " + song.getNoteCount());
                double durSec = song.getLengthTicks() / song.getTicksPerSecond();
                assertTrue(durSec >= 15.0 && durSec <= 1800.0,
                        "Unrealistic duration for " + file + ": " + durSec + "s");
            }
        }

        // Verify all 16 OpenNBS vanilla instruments map without errors and pitch folding stays in [0.5, 2.0]
        for (int i = 0; i < 16; i++) {
            String key = NbsSong.mapInstrumentKey(i);
            assertNotNull(key);
            assertTrue(key.startsWith("minecraft:block.note_block."));
        }
        assertEquals(1.0f, NbsSong.computePitch(45, 0), 1e-4f);
        assertTrue(NbsSong.computePitch(10, 0) >= 0.5f && NbsSong.computePitch(10, 0) <= 2.0f);
        assertTrue(NbsSong.computePitch(85, 0) >= 0.5f && NbsSong.computePitch(85, 0) <= 2.0f);
    }

    @Test
    void radioManagerLoadsStationsCustomNbsAndSupportsSkip() throws Exception {
        // Copy one bundled NBS file into temp radio/ as a custom server track
        Path customDir = tempDir.resolve("radio");
        Files.createDirectories(customDir);
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("radio/nbs/fair_trade.nbs")) {
            assertNotNull(in);
            Files.write(customDir.resolve("custom_city_anthem.nbs"), in.readAllBytes());
        }

        RadioManager radio = new RadioManager();
        radio.loadLibraryAndStations(getClass().getClassLoader(), tempDir, null, null);

        assertEquals(223, radio.getLoadedNbsCount(), "Expected 222 bundled + 1 custom NBS track");
        for (String req : List.of("fair_trade", "hotline_bling", "all_of_the_lights", "runaway",
                "day_n_nite", "viva_la_vida", "mr_brightside", "we_are_young",
                "vg_only_thing_i_know_for_real", "vg_live_and_learn", "hail_to_the_king", "in_the_end", "chase_jojo",
                "custom_city_anthem")) {
            assertNotNull(radio.getNbsSong(req), "Missing required track: " + req);
        }
        assertEquals("Drake & Travis Scott - Fair Trade", radio.getNowPlaying("ovo_hiphop"));

        for (String stId : List.of("ovo_hiphop", "city_pop", "classic_rock", "golden_oldies", "arcade_nbs", "video_games", "minecraft_fm", "chill_lofi")) {
            assertNotNull(radio.getStation(stId), "Missing default station: " + stId);
        }
        assertEquals(RadioManager.StationType.DISC, radio.getStation("minecraft_fm").type());
        assertTrue(radio.getStation("arcade_nbs").tracks().contains("custom_city_anthem"));

        String first = radio.getNowPlaying("ovo_hiphop");
        String second = radio.skipTrack("ovo_hiphop");
        assertNotNull(first);
        assertNotNull(second);
        assertNotEquals(first, second, "Skipping track should advance to the next song");
    }

    @Test
    void sirenModesCycleAndSeparateLightbarFromAudio() {
        assertFalse(SirenMode.OFF.hasLightbar());
        assertFalse(SirenMode.OFF.hasAudio());
        assertTrue(SirenMode.LIGHTS.hasLightbar());
        assertFalse(SirenMode.LIGHTS.hasAudio());
        assertTrue(SirenMode.WAIL.hasAudio());
        assertTrue(SirenMode.YELP.hasAudio());
        assertTrue(SirenMode.HILO.hasAudio());

        assertEquals(SirenMode.LIGHTS, SirenMode.OFF.next());
        assertEquals(SirenMode.WAIL, SirenMode.LIGHTS.next());
        assertEquals(SirenMode.YELP, SirenMode.WAIL.next());
        assertEquals(SirenMode.HILO, SirenMode.YELP.next());
        assertEquals(SirenMode.OFF, SirenMode.HILO.next());
        assertEquals(SirenMode.WAIL, SirenMode.fromId("on"));
    }

    @Test
    void vehicleSenseGuardrailsApplyToBicycleCybertruckAndEmergencyVehicles() {
        Map<String, VehicleTemplate> templates = new LinkedHashMap<>();
        new VehiclesPlusMigrator().loadBundledTemplatesFromJar(getClass().getClassLoader(), templates);

        VehicleTemplate bike = templates.get("cv_bicycle");
        assertNotNull(bike);
        assertTrue(bike.isHumanPowered(), "cv_bicycle must be human-powered");
        assertFalse(bike.hasEngine(), "cv_bicycle must not have an engine");
        assertFalse(bike.hasRadio(), "cv_bicycle must not have a radio");
        assertEquals(0.0, bike.stats().fuelConsumptionRate(), 1e-9, "cv_bicycle must consume zero fuel");
        assertEquals("NONE", bike.stats().fuelTypeId());
        assertFalse(bike.sounds().exhaustEnabled(), "cv_bicycle must have no exhaust");

        VehicleTemplate cyber = templates.get("cv_cybertruck");
        assertNotNull(cyber);
        assertTrue(cyber.isElectric(), "cv_cybertruck must be electric");
        assertFalse(cyber.isHumanPowered());
        assertTrue(cyber.hasEngine());
        assertEquals("ELECTRIC", cyber.stats().fuelTypeId());
        assertFalse(cyber.sounds().exhaustEnabled(), "cv_cybertruck must have no exhaust");

        Set<String> expectedEmergency = Set.of("cv_police", "cv_police_heli", "cv_fire_truck", "cv_ambulance");
        for (VehicleTemplate tpl : templates.values()) {
            assertEquals(expectedEmergency.contains(tpl.id()), tpl.isEmergencyVehicle(),
                    "Wrong isEmergencyVehicle() for " + tpl.id());
        }

        String bikeHud = DriverHudFormatter.formatDriverHud(
                22, "1", 0, 100, "", false, 0, null,
                PlayerPrefsManager.PlayerPrefs.DEFAULT, VehicleCategory.BIKE, 64, 300, 0, true,
                true, false
        );
        assertTrue(bikeHud.contains("PEDAL"), "Bicycle HUD must show PEDAL: " + bikeHud);
        assertFalse(bikeHud.contains("⛽"), "Bicycle HUD must not show gas icon: " + bikeHud);

        String evHud = DriverHudFormatter.formatDriverHud(
                88, "3", 74, 100, "", false, 0, null,
                PlayerPrefsManager.PlayerPrefs.DEFAULT, VehicleCategory.CAR, 64, 300, 0, true,
                false, true
        );
        assertTrue(evHud.contains("🔋"), "EV HUD must show battery icon: " + evHud);
    }

    @Test
    void playerPrefsEngineMutedMigratesAndPersists() throws Exception {
        Path dbFile = tempDir.resolve("prefs_f4.db");
        DatabaseManager db = new DatabaseManager(dbFile);
        try (Connection conn = db.getConnection(); Statement st = conn.createStatement()) {
            st.execute("""
                CREATE TABLE cv_player_prefs (
                    player_uuid VARCHAR(36) PRIMARY KEY,
                    speed_unit VARCHAR(8) NOT NULL DEFAULT 'KMH',
                    hud_mode VARCHAR(12) NOT NULL DEFAULT 'FULL',
                    radio_muted INTEGER NOT NULL DEFAULT 0
                );
            """);
        }
        db.initializeSchema();

        UUID uid = UUID.randomUUID();
        PlayerPrefsManager mgr = new PlayerPrefsManager(db);
        mgr.setEngineMuted(uid, true);
        mgr.setRadioMuted(uid, true);
        db.shutdownAndFlush(List.of(), List.of());

        DatabaseManager db2 = new DatabaseManager(dbFile);
        PlayerPrefsManager reloaded = new PlayerPrefsManager(db2);
        reloaded.load();
        assertTrue(reloaded.isEngineMuted(uid));
        assertTrue(reloaded.isRadioMuted(uid));
        db2.shutdownAndFlush(List.of(), List.of());
    }
}
