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
public class Feature4AudioRadioSirenVehicleSenseTest {

    @TempDir
    Path tempDir;

    private static byte[] buildMinimalOpenNbsV5(String title, String author, int ticks) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try {
            // Header: marker=0, version=5, vanillaInsts=16, length, layers=1
            writeUShort(out, 0);
            out.write(5);
            out.write(16);
            writeUShort(out, ticks);
            writeUShort(out, 1);
            writeNbsStr(out, title);
            writeNbsStr(out, author);
            writeNbsStr(out, "");
            writeNbsStr(out, "Test track");
            writeUShort(out, 1000); // 10.0 TPS
            out.write(new byte[]{0, 10, 4});
            out.write(new byte[20]); // 5 ints
            writeNbsStr(out, "test.mid");
            out.write(new byte[]{0, 0, 0, 0}); // loop fields
            // Write one note per tick
            for (int t = 0; t < ticks; t++) {
                writeUShort(out, 1); // tick jump
                writeUShort(out, 1); // layer jump
                out.write(0);        // harp
                out.write(45 + (t % 5));
                out.write(100);      // velocity
                out.write(100);      // pan
                writeUShort(out, 0); // pitch
                writeUShort(out, 0); // end layer
            }
            writeUShort(out, 0);     // end notes
            writeNbsStr(out, "Layer 1");
            out.write(new byte[]{0, 100, 100});
            out.write(0);            // custom inst count
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return out.toByteArray();
    }

    private static void writeUShort(java.io.ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
    }

    private static void writeNbsStr(java.io.ByteArrayOutputStream out, String s) throws Exception {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        int n = b.length;
        out.write(n & 0xFF);
        out.write((n >>> 8) & 0xFF);
        out.write((n >>> 16) & 0xFF);
        out.write((n >>> 24) & 0xFF);
        out.write(b);
    }

    @Test
    void noCopyrightedNbsManifestBundledAndInstrumentMappingWorks() throws Exception {
        ClassLoader cl = getClass().getClassLoader();
        try (InputStream in = cl.getResourceAsStream("radio/manifest.json")) {
            assertNull(in, "CityVehicles must NOT bundle copyrighted radio/manifest.json — songs live in private CityRadio");
        }

        // Verify NbsParser parses standalone OpenNBS v5 cleanly
        byte[] raw = buildMinimalOpenNbsV5("City Anthem", "CityRP", 200);
        NbsSong song = NbsParser.parse(new java.io.ByteArrayInputStream(raw), "city_anthem");
        assertEquals("City Anthem", song.getTitle());
        assertEquals(200, song.getNoteCount());
        assertEquals(10.0, song.getTicksPerSecond(), 1e-4);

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
    void radioManagerStandaloneFolderAndCityRadioBridgeWork() throws Exception {
        // 1. Standalone fallback scans plugins/CityVehicles/radio/*.nbs and creates README.txt
        Path customDir = tempDir.resolve("radio");
        Files.createDirectories(customDir);
        Files.write(customDir.resolve("custom_city_anthem.nbs"), buildMinimalOpenNbsV5("Custom Anthem", "Tester", 200));

        RadioManager radio = new RadioManager();
        radio.loadLibraryAndStations(getClass().getClassLoader(), tempDir, null, null);

        assertFalse(radio.isUsingCityRadio());
        assertEquals(1, radio.getLoadedNbsCount(), "Expected 1 custom NBS track in standalone mode");
        assertNotNull(radio.getNbsSong("custom_city_anthem"));
        assertTrue(Files.exists(customDir.resolve("README.txt")));
        assertTrue(radio.getStation("custom_nbs").tracks().contains("custom_city_anthem"));
        assertEquals(RadioManager.StationType.DISC, radio.getStation("minecraft_fm").type());
        assertEquals(RadioManager.StationType.SYNTH, radio.getStation("chill_lofi").type());

        FakeCityRadioApi fakeApi = new FakeCityRadioApi();

        RadioManager bridged = new RadioManager();
        bridged.setCityRadioBridge(new com.cityvehicles.integration.CityRadioBridge(fakeApi));
        bridged.loadLibraryAndStations(getClass().getClassLoader(), tempDir, null, null);
        assertTrue(bridged.isUsingCityRadio());
        assertEquals(239, bridged.getLoadedNbsCount());
        assertNotNull(bridged.getStation("ovo_hiphop"));
        assertEquals("Track One", bridged.getNowPlaying("ovo_hiphop"));
        assertEquals("Track Two", bridged.skipTrack("ovo_hiphop"));

        // Verify active car pushes external source into CityRadio
        Map<String, VehicleTemplate> templates = new LinkedHashMap<>();
        new VehiclesPlusMigrator().loadBundledTemplatesFromJar(getClass().getClassLoader(), templates);
        VehicleTemplate tpl = templates.getOrDefault("cv_luxury_sedan", templates.values().iterator().next());
        com.cityvehicles.model.OwnedVehicle ov = new com.cityvehicles.model.OwnedVehicle(java.util.UUID.randomUUID(), tpl.id(), java.util.UUID.randomUUID());
        ov.setBatteryHealth(100.0);
        ov.setActiveRadioStation("ovo_hiphop");
        com.cityvehicles.model.ActiveVehicle av = new com.cityvehicles.model.ActiveVehicle(ov, tpl, new org.bukkit.Location(null, 5, 64, 5));
        av.getSeatedPlayers().put(0, java.util.UUID.randomUUID());
        bridged.tickRadio(List.of(av));
        assertEquals(1, fakeApi.synced.size());
        assertEquals("ovo_hiphop", fakeApi.synced.getFirst().get("station"));
    }

    public static class FakeCityRadioApi {
        public List<java.util.Map<String, Object>> synced = List.of();
        private int trackIdx = 0;
        private final List<String> fakeSongs = List.of("Track One", "Track Two");

        public List<java.util.Map<String, String>> getStationDescriptors() {
            return List.of(
                    java.util.Map.of("id", "ovo_hiphop", "name", "88.5 OVO & Hip-Hop FM", "type", "NBS"),
                    java.util.Map.of("id", "minecraft_fm", "name", "106.3 Minecraft Discs FM", "type", "DISC")
            );
        }

        public String getNowPlaying(String st) { return fakeSongs.get(trackIdx % fakeSongs.size()); }
        public String skipTrack(String st) { return fakeSongs.get(++trackIdx % fakeSongs.size()); }
        public int getLoadedNbsCount() { return 239; }
        public void syncExternalStationSources(String providerId, List<java.util.Map<String, Object>> sources) { this.synced = sources; }
        public void clearExternalSources(String providerId) { this.synced = List.of(); }
        public boolean isPlayerMuted(java.util.UUID uid) { return false; }
        public void setPlayerMuted(java.util.UUID uid, boolean muted) {}
        public void stopDiscForPlayer(org.bukkit.entity.Player p) {}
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
