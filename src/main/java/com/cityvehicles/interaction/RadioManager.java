package com.cityvehicles.interaction;

import com.cityvehicles.audio.NbsParser;
import com.cityvehicles.audio.NbsSong;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.prefs.PlayerPrefsManager;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * Multi-mode Car Radio system supporting:
 * <ul>
 *   <li><b>NBS Stations</b> — real OpenNBS / classic NBS note-block hits (Drake, Hip-Hop, Pop, Arcade)</li>
 *   <li><b>Minecraft Discs FM</b> — rotating vanilla Minecraft music discs with clean {@code stopSound} cleanup</li>
 *   <li><b>Lo-Fi Synth</b> — warm multi-instrument fallback groove</li>
 * </ul>
 * All radio audio plays on {@link SoundCategory#RECORDS} so players can adjust it with Minecraft's
 * Jukebox/Note Block slider, and automatically stops in empty vehicles.
 */
public class RadioManager {

    public enum StationType { NBS, DISC, SYNTH }

    public record RadioStation(
            String id,
            String displayName,
            StationType type,
            List<String> tracks,
            float[] synthPitches
    ) {
        /** Backward-compatible constructor for tests/callers passing synth pitches directly. */
        public RadioStation(String id, String displayName, float[] pitches) {
            this(id, displayName, StationType.SYNTH, List.of(), pitches != null ? pitches : new float[]{1.0f});
        }

        public float[] pitches() {
            return synthPitches;
        }
    }

    public record ListenerTarget(Player player, Location soundLoc, float baseVolume) {}

    private static final long ASYNC_TICK_MS = 10L;
    private static final double MAX_DT_SECONDS = 0.15;
    private static final long STALE_SNAPSHOT_NANOS = 2_000_000_000L;

    private static final class StationPlayback {
        int trackIndex;
        double tickAccum;
        double synthAccum;
        int currentNbsTick;
        long discEndsAtMs;
        int synthStep;
    }

    private static final Map<String, String> DISC_DISPLAY_NAMES = Map.ofEntries(
            Map.entry("minecraft:music_disc.pigstep", "Pigstep (Lena Raine)"),
            Map.entry("minecraft:music_disc.otherside", "otherside (Lena Raine)"),
            Map.entry("minecraft:music_disc.relic", "Relic (Aaron Cherof)"),
            Map.entry("minecraft:music_disc.creator", "Creator (Lena Raine)"),
            Map.entry("minecraft:music_disc.cat", "Cat (C418)"),
            Map.entry("minecraft:music_disc.chirp", "Chirp (C418)"),
            Map.entry("minecraft:music_disc.stal", "Stal (C418)"),
            Map.entry("minecraft:music_disc.wait", "Wait (C418)"),
            Map.entry("minecraft:music_disc.mellohi", "Mellohi (C418)"),
            Map.entry("minecraft:music_disc.mall", "Mall (C418)"),
            Map.entry("minecraft:music_disc.blocks", "Blocks (C418)"),
            Map.entry("minecraft:music_disc.far", "Far (C418)")
    );

    private static final Map<String, Long> DISC_DURATION_MS = Map.ofEntries(
            Map.entry("minecraft:music_disc.pigstep", 148_000L),
            Map.entry("minecraft:music_disc.otherside", 195_000L),
            Map.entry("minecraft:music_disc.relic", 218_000L),
            Map.entry("minecraft:music_disc.creator", 176_000L),
            Map.entry("minecraft:music_disc.cat", 185_000L),
            Map.entry("minecraft:music_disc.chirp", 185_000L),
            Map.entry("minecraft:music_disc.stal", 150_000L),
            Map.entry("minecraft:music_disc.wait", 238_000L),
            Map.entry("minecraft:music_disc.mellohi", 96_000L),
            Map.entry("minecraft:music_disc.mall", 197_000L),
            Map.entry("minecraft:music_disc.blocks", 345_000L),
            Map.entry("minecraft:music_disc.far", 174_000L)
    );

    private final Map<String, NbsSong> nbsLibrary = new LinkedHashMap<>();
    private final Map<String, RadioStation> stations = new LinkedHashMap<>();
    private final Map<String, StationPlayback> playback = new ConcurrentHashMap<>();
    private final Map<UUID, String> activeDiscPerPlayer = new ConcurrentHashMap<>();
    private volatile Map<String, List<ListenerTarget>> asyncStationListeners = Map.of();
    private volatile long lastSnapshotNanos = 0L;
    private volatile long lastAsyncTickNanos = 0L;
    private volatile boolean asyncClockRunning = false;
    private ScheduledExecutorService asyncClock;
    private List<String> stationOrder = List.of();
    private int tickCounter = 0;
    private double hearingRadius = 28.0;
    private volatile boolean enabled = true;
    private PlayerPrefsManager prefsManager;
    private com.cityvehicles.ops.PerformanceMonitor performanceMonitor;

    public RadioManager() {
        registerDefaultStations(List.of());
    }

    private static final Map<String, String> CURATED_TRACK_TITLES = Map.ofEntries(
            // 88.5 OVO & Hip-Hop FM
            Map.entry("fair_trade", "Drake & Travis Scott - Fair Trade"),
            Map.entry("hotline_bling", "Drake - Hotline Bling"),
            Map.entry("all_of_the_lights", "Kanye West - All of the Lights"),
            Map.entry("runaway", "Kanye West - Runaway"),
            Map.entry("day_n_nite", "Kid Cudi - Day 'N' Nite"),
            Map.entry("highest_in_the_room", "Travis Scott - HIGHEST IN THE ROOM"),
            Map.entry("lucid_dreams", "Juice WRLD - Lucid Dreams"),
            Map.entry("industry_baby", "Lil Nas X & Jack Harlow - INDUSTRY BABY"),
            Map.entry("whats_poppin", "Jack Harlow - WHATS POPPIN"),
            Map.entry("rockstar", "Post Malone - rockstar"),
            Map.entry("rapstar", "Polo G - RAPSTAR"),
            Map.entry("godzilla", "Eminem - Godzilla"),
            Map.entry("redbone", "Childish Gambino - Redbone"),
            Map.entry("this_is_america", "Childish Gambino - This Is America"),
            Map.entry("ransom", "Lil Tecca - Ransom"),
            Map.entry("ridin_dirty", "Chamillionaire - Ridin'"),
            Map.entry("see_you_again", "Wiz Khalifa - See You Again"),
            Map.entry("work_hard_play_hard", "Wiz Khalifa - Work Hard, Play Hard"),
            // 94.1 City Pop & Anthems
            Map.entry("blinding_lights", "The Weeknd - Blinding Lights"),
            Map.entry("mr_brightside", "The Killers - Mr. Brightside"),
            Map.entry("we_are_young", "fun. - We Are Young"),
            Map.entry("viva_la_vida", "Coldplay - Viva La Vida"),
            Map.entry("sweater_weather", "The Neighbourhood - Sweater Weather"),
            Map.entry("billie_jean", "Michael Jackson - Billie Jean"),
            Map.entry("uptown_funk", "Bruno Mars - Uptown Funk"),
            Map.entry("get_lucky", "Daft Punk - Get Lucky"),
            Map.entry("take_on_me", "a-ha - Take On Me"),
            Map.entry("wake_me_up", "Avicii - Wake Me Up"),
            Map.entry("levels", "Avicii - Levels"),
            Map.entry("bohemian_rhapsody", "Queen - Bohemian Rhapsody"),
            Map.entry("september", "Earth, Wind & Fire - September"),
            Map.entry("counting_stars", "OneRepublic - Counting Stars"),
            Map.entry("believer", "Imagine Dragons - Believer"),
            Map.entry("party_rock_anthem", "LMFAO - Party Rock Anthem"),
            Map.entry("somebody_that_i_used_to_know", "Gotye - Somebody That I Used to Know"),
            Map.entry("i_gotta_feeling", "Black Eyed Peas - I Gotta Feeling"),
            // 101.9 Throwbacks, Rock & Arcade
            Map.entry("feel_good_inc", "Gorillaz - Feel Good Inc."),
            Map.entry("smells_like_teen_spirit", "Nirvana - Smells Like Teen Spirit"),
            Map.entry("hotel_california", "Eagles - Hotel California"),
            Map.entry("numb", "Linkin Park - Numb"),
            Map.entry("africa", "Toto - Africa"),
            Map.entry("faded", "Alan Walker - Faded"),
            Map.entry("deja_vu", "Initial D - Deja Vu"),
            Map.entry("sandstorm", "Darude - Sandstorm"),
            Map.entry("mr_blue_sky", "Electric Light Orchestra - Mr. Blue Sky"),
            Map.entry("seven_nation_army", "The White Stripes - Seven Nation Army"),
            Map.entry("boulevard_of_broken_dreams", "Green Day - Boulevard of Broken Dreams"),
            Map.entry("vice_city", "GTA Vice City Theme"),
            Map.entry("revenge", "CaptainSparklez - Revenge"),
            Map.entry("megalovania", "Undertale - Megalovania")
    );

    private void registerDefaultStations(List<String> customNbsIds) {
        stations.clear();
        playback.clear();

        List<String> arcade = new ArrayList<>(List.of(
                "feel_good_inc", "smells_like_teen_spirit", "hotel_california", "numb",
                "africa", "faded", "deja_vu", "sandstorm", "mr_blue_sky",
                "seven_nation_army", "boulevard_of_broken_dreams", "vice_city",
                "revenge", "megalovania"
        ));
        for (String cid : customNbsIds) {
            if (!arcade.contains(cid)) arcade.add(cid);
        }

        registerStation(new RadioStation(
                "ovo_hiphop", "88.5 OVO & Hip-Hop FM", StationType.NBS,
                List.of("fair_trade", "hotline_bling", "all_of_the_lights", "runaway",
                        "day_n_nite", "highest_in_the_room", "lucid_dreams", "industry_baby",
                        "whats_poppin", "rockstar", "rapstar", "godzilla",
                        "redbone", "this_is_america", "ransom", "ridin_dirty",
                        "see_you_again", "work_hard_play_hard"),
                new float[]{0.60f, 0.75f, 0.90f, 1.0f}
        ));
        registerStation(new RadioStation(
                "city_pop", "94.1 City Pop & Anthems", StationType.NBS,
                List.of("blinding_lights", "mr_brightside", "we_are_young", "viva_la_vida",
                        "sweater_weather", "billie_jean", "uptown_funk", "get_lucky",
                        "take_on_me", "wake_me_up", "levels", "bohemian_rhapsody",
                        "september", "counting_stars", "believer", "party_rock_anthem",
                        "somebody_that_i_used_to_know", "i_gotta_feeling"),
                new float[]{0.75f, 0.90f, 1.0f, 1.12f}
        ));
        registerStation(new RadioStation(
                "arcade_nbs", "101.9 Rock, Throwbacks & Arcade", StationType.NBS,
                arcade,
                new float[]{0.67f, 0.84f, 1.0f, 1.33f}
        ));
        registerStation(new RadioStation(
                "minecraft_fm", "106.3 Minecraft Discs FM", StationType.DISC,
                List.of("minecraft:music_disc.pigstep", "minecraft:music_disc.otherside",
                        "minecraft:music_disc.relic", "minecraft:music_disc.creator",
                        "minecraft:music_disc.cat", "minecraft:music_disc.chirp",
                        "minecraft:music_disc.stal", "minecraft:music_disc.wait",
                        "minecraft:music_disc.mellohi", "minecraft:music_disc.mall"),
                new float[]{1.0f}
        ));
        registerStation(new RadioStation(
                "chill_lofi", "109.7 Night Drive Lo-Fi", StationType.SYNTH,
                List.of(),
                new float[]{0.60f, 0.75f, 0.90f, 1.12f, 1.0f, 0.90f, 0.75f, 0.67f}
        ));
        this.stationOrder = List.copyOf(stations.keySet());
    }

    /**
     * Loads all bundled OpenNBS tracks from {@code radio/manifest.json}, scans {@code plugins/CityVehicles/radio/*.nbs}
     * for custom server tracks, and loads station definitions from {@code config.yml} ({@code radio.stations}).
     */
    public void loadLibraryAndStations(ClassLoader classLoader, Path pluginDataDir, FileConfiguration config, Logger logger) {
        stopAllDiscs();
        nbsLibrary.clear();
        List<String> customIds = new ArrayList<>();

        // 1. Bundled NBS library
        try (InputStream manifestIn = classLoader.getResourceAsStream("radio/manifest.json")) {
            if (manifestIn != null) {
                JsonArray arr = JsonParser.parseString(new String(manifestIn.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonArray();
                for (JsonElement el : arr) {
                    if (!el.isJsonPrimitive()) continue;
                    String fileName = el.getAsString();
                    String id = fileName.replace(".nbs", "").toLowerCase(Locale.ROOT);
                    try (InputStream songIn = classLoader.getResourceAsStream("radio/nbs/" + fileName)) {
                        if (songIn != null) {
                            nbsLibrary.put(id, NbsParser.parse(songIn, id));
                        }
                    } catch (Exception e) {
                        if (logger != null) logger.warning("Failed to parse bundled NBS track " + fileName + ": " + e.getMessage());
                    }
                }
            }
        } catch (Exception e) {
            if (logger != null) logger.warning("Could not read radio/manifest.json: " + e.getMessage());
        }

        // 2. Server-added custom .nbs tracks in plugins/CityVehicles/radio/
        if (pluginDataDir != null) {
            Path customDir = pluginDataDir.resolve("radio");
            try {
                Files.createDirectories(customDir);
                try (Stream<Path> files = Files.walk(customDir, 2)) {
                    for (Path f : files.filter(p -> p.toString().toLowerCase(Locale.ROOT).endsWith(".nbs")).sorted().toList()) {
                        String id = f.getFileName().toString().toLowerCase(Locale.ROOT).replace(".nbs", "");
                        try (InputStream in = Files.newInputStream(f)) {
                            nbsLibrary.put(id, NbsParser.parse(in, id));
                            customIds.add(id);
                        } catch (Exception e) {
                            if (logger != null) logger.warning("Failed to parse custom NBS track " + f.getFileName() + ": " + e.getMessage());
                        }
                    }
                }
            } catch (Exception e) {
                if (logger != null) logger.warning("Could not scan custom radio folder: " + e.getMessage());
            }
        }

        // 3. Stations from config.yml (or curated defaults if section missing/empty)
        ConfigurationSection section = config != null ? config.getConfigurationSection("radio.stations") : null;
        if (section != null && !section.getKeys(false).isEmpty()) {
            stations.clear();
            playback.clear();
            for (String key : section.getKeys(false)) {
                ConfigurationSection st = section.getConfigurationSection(key);
                if (st == null) continue;
                String id = key.toLowerCase(Locale.ROOT);
                String name = st.getString("name", id);
                String rawType = st.getString("type", "NBS").toUpperCase(Locale.ROOT);
                StationType type = switch (rawType) {
                    case "DISC" -> StationType.DISC;
                    case "SYNTH" -> StationType.SYNTH;
                    default -> StationType.NBS;
                };
                List<String> tracks = new ArrayList<>();
                for (String t : st.getStringList("tracks")) {
                    if (t != null && !t.isBlank()) {
                        tracks.add(type == StationType.NBS ? t.trim().toLowerCase(Locale.ROOT) : t.trim().toLowerCase(Locale.ROOT));
                    }
                }
                if (type == StationType.NBS && "arcade_nbs".equals(id)) {
                    for (String cid : customIds) {
                        if (!tracks.contains(cid)) tracks.add(cid);
                    }
                }
                registerStation(new RadioStation(
                        id, name, type, List.copyOf(tracks),
                        new float[]{0.60f, 0.75f, 0.90f, 1.12f, 1.0f, 0.90f, 0.75f, 0.67f}
                ));
            }
            this.stationOrder = List.copyOf(stations.keySet());
        } else {
            registerDefaultStations(customIds);
        }

        if (config != null) {
            this.enabled = config.getBoolean("radio.enabled", true);
        }
        if (logger != null) {
            logger.info("Car Radio loaded " + nbsLibrary.size() + " NBS tracks (" + customIds.size() + " custom) across " + stations.size() + " stations.");
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        if (!enabled) {
            asyncStationListeners = Map.of();
            stopAllDiscs();
        }
    }

    public synchronized void startAsyncClock() {
        stopAsyncClock();
        lastAsyncTickNanos = System.nanoTime();
        asyncClockRunning = true;
        ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "CityVehicles-RadioClock");
            t.setDaemon(true);
            return t;
        });
        this.asyncClock = exec;
        exec.scheduleAtFixedRate(() -> {
            try {
                tickAsyncClock(System.nanoTime());
            } catch (Throwable ignored) {
            }
        }, ASYNC_TICK_MS, ASYNC_TICK_MS, TimeUnit.MILLISECONDS);
    }

    public synchronized void stopAsyncClock() {
        asyncClockRunning = false;
        asyncStationListeners = Map.of();
        if (asyncClock != null) {
            asyncClock.shutdownNow();
            asyncClock = null;
        }
    }

    public boolean isAsyncClockRunning() {
        return asyncClockRunning;
    }

    public void setAsyncSnapshotForTest(Map<String, List<ListenerTarget>> snapshot, long snapshotNanos, long prevTickNanos) {
        this.asyncStationListeners = snapshot != null ? snapshot : Map.of();
        this.lastSnapshotNanos = snapshotNanos;
        this.lastAsyncTickNanos = prevTickNanos;
    }

    public int getCurrentNbsTick(String stationId) {
        RadioStation st = getStation(stationId);
        if (st == null) return 0;
        StationPlayback pb = playback.get(st.id());
        if (pb == null) return 0;
        synchronized (pb) {
            return pb.currentNbsTick;
        }
    }

    /**
     * Pure wall-clock NBS / synth stepper running at 100Hz on a daemon thread so tempo stays steady
     * even when server TPS drops. Clamps extreme {@code dt} spikes so GC pauses never burst notes.
     */
    public void tickAsyncClock(long nowNanos) {
        long prev = this.lastAsyncTickNanos;
        this.lastAsyncTickNanos = nowNanos;
        if (!enabled || hearingRadius <= 0.0) {
            return;
        }
        Map<String, List<ListenerTarget>> snapshot = this.asyncStationListeners;
        if (snapshot.isEmpty() || prev == 0L) {
            return;
        }
        long snapAge = nowNanos - this.lastSnapshotNanos;
        if (this.lastSnapshotNanos > 0L && snapAge > STALE_SNAPSHOT_NANOS) {
            return;
        }
        double dtSeconds = Math.min(MAX_DT_SECONDS, Math.max(0.0, (nowNanos - prev) / 1_000_000_000.0));
        if (dtSeconds <= 0.0) {
            return;
        }

        for (Map.Entry<String, List<ListenerTarget>> entry : snapshot.entrySet()) {
            RadioStation st = stations.get(entry.getKey());
            List<ListenerTarget> targets = entry.getValue();
            if (st == null || targets == null || targets.isEmpty()) continue;
            StationPlayback pb = playback.computeIfAbsent(st.id(), k -> new StationPlayback());
            synchronized (pb) {
                if (st.type() == StationType.NBS && !st.tracks().isEmpty()) {
                    NbsSong song = resolveCurrentNbsSong(st, pb);
                    if (song != null) {
                        pb.tickAccum += song.getTicksPerSecond() * dtSeconds;
                        while (pb.tickAccum >= 1.0) {
                            pb.tickAccum -= 1.0;
                            List<NbsSong.Note> notes = song.getNotesAt(pb.currentNbsTick);
                            if (!notes.isEmpty()) {
                                for (ListenerTarget target : targets) {
                                    Player listener = target.player();
                                    if (listener == null) continue;
                                    try {
                                        if (!listener.isOnline()) continue;
                                        for (NbsSong.Note note : notes) {
                                            String soundKey = NbsSong.mapInstrumentKey(note.instrument());
                                            float pitch = NbsSong.computePitch(note.key(), note.pitchCents());
                                            float vol = Math.max(0.05f, Math.min(1.0f, target.baseVolume() * note.volume() * 1.15f));
                                            listener.playSound(target.soundLoc(), soundKey, SoundCategory.RECORDS, vol, pitch);
                                        }
                                    } catch (Throwable ignored) {
                                    }
                                }
                            }
                            pb.currentNbsTick++;
                            if (pb.currentNbsTick >= song.getLengthTicks()) {
                                pb.currentNbsTick = 0;
                                pb.trackIndex = Math.floorMod(pb.trackIndex + 1, st.tracks().size());
                                break;
                            }
                        }
                        continue;
                    }
                }
                // SYNTH station or NBS fallback
                pb.synthAccum += (20.0 / 6.0) * dtSeconds;
                float[] pitches = st.synthPitches().length > 0 ? st.synthPitches() : new float[]{0.75f, 0.90f, 1.0f, 1.12f};
                while (pb.synthAccum >= 1.0) {
                    pb.synthAccum -= 1.0;
                    int step = pb.synthStep++ % 8;
                    float pitch = pitches[step % pitches.length];
                    for (ListenerTarget target : targets) {
                        Player listener = target.player();
                        if (listener == null) continue;
                        try {
                            if (!listener.isOnline()) continue;
                            float vol = target.baseVolume();
                            listener.playSound(target.soundLoc(), "minecraft:block.note_block.harp", SoundCategory.RECORDS, vol, pitch);
                            if (step % 4 == 0) {
                                listener.playSound(target.soundLoc(), "minecraft:block.note_block.bass", SoundCategory.RECORDS, vol * 0.8f, pitch * 0.5f);
                            }
                            if (step % 2 == 1) {
                                listener.playSound(target.soundLoc(), "minecraft:block.note_block.hat", SoundCategory.RECORDS, vol * 0.35f, 1.4f);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }
    }

    public void setPerformanceMonitor(com.cityvehicles.ops.PerformanceMonitor performanceMonitor) {
        this.performanceMonitor = performanceMonitor;
    }

    public int getLoadedNbsCount() {
        return nbsLibrary.size();
    }

    public NbsSong getNbsSong(String id) {
        return id != null ? nbsLibrary.get(id.toLowerCase(Locale.ROOT)) : null;
    }

    public void setHearingRadius(double hearingRadius) {
        this.hearingRadius = Math.max(0.0, hearingRadius);
    }

    public double getHearingRadius() {
        return hearingRadius;
    }

    public void setPrefsManager(PlayerPrefsManager prefsManager) {
        this.prefsManager = prefsManager;
    }

    private void registerStation(RadioStation station) {
        stations.put(station.id(), station);
        playback.put(station.id(), new StationPlayback());
    }

    public Collection<RadioStation> getStations() {
        return Collections.unmodifiableCollection(stations.values());
    }

    public RadioStation getStation(String id) {
        return id != null ? stations.get(id.toLowerCase(Locale.ROOT)) : null;
    }

    public boolean setStation(ActiveVehicle vehicle, String stationId) {
        if (vehicle == null) return false;
        if (stationId == null || stationId.isBlank() || "off".equalsIgnoreCase(stationId)) {
            vehicle.getOwnedVehicle().setActiveRadioStation(null);
            return true;
        }
        String key = stationId.toLowerCase(Locale.ROOT);
        if (!stations.containsKey(key)) {
            return false;
        }
        vehicle.getOwnedVehicle().setActiveRadioStation(key);
        return true;
    }

    public String cycleNextStation(ActiveVehicle vehicle) {
        String current = vehicle.getOwnedVehicle().getActiveRadioStation();
        if (current == null || current.isBlank()) {
            String first = stationOrder.getFirst();
            vehicle.getOwnedVehicle().setActiveRadioStation(first);
            return stations.get(first).displayName();
        }
        int idx = stationOrder.indexOf(current.toLowerCase(Locale.ROOT));
        if (idx < 0 || idx + 1 >= stationOrder.size()) {
            vehicle.getOwnedVehicle().setActiveRadioStation(null);
            return "OFF";
        }
        String next = stationOrder.get(idx + 1);
        vehicle.getOwnedVehicle().setActiveRadioStation(next);
        return stations.get(next).displayName();
    }

    /** Returns the human-readable title of the track currently playing on a station. */
    public String getNowPlaying(String stationId) {
        RadioStation st = getStation(stationId);
        if (st == null) return "Off";
        StationPlayback pb = playback.computeIfAbsent(st.id(), k -> new StationPlayback());
        if (st.type() == StationType.SYNTH) {
            return "Chill Lo-Fi Loop";
        }
        if (st.tracks().isEmpty()) {
            return "No tracks loaded";
        }
        int idx;
        synchronized (pb) {
            idx = Math.floorMod(pb.trackIndex, st.tracks().size());
        }
        String trackId = st.tracks().get(idx);
        if (st.type() == StationType.DISC) {
            return DISC_DISPLAY_NAMES.getOrDefault(trackId, trackId.replace("minecraft:music_disc.", ""));
        }
        String curated = CURATED_TRACK_TITLES.get(trackId);
        if (curated != null) {
            return curated;
        }
        NbsSong song = nbsLibrary.get(trackId);
        return song != null ? song.getDisplayLabel() : NbsSong.prettifyId(trackId);
    }

    /** Advances a station to the next track in its playlist and returns the new track's display name. */
    public String skipTrack(String stationId) {
        RadioStation st = getStation(stationId);
        if (st == null || st.tracks().isEmpty()) return null;
        StationPlayback pb = playback.computeIfAbsent(st.id(), k -> new StationPlayback());
        synchronized (pb) {
            pb.trackIndex = Math.floorMod(pb.trackIndex + 1, st.tracks().size());
            pb.currentNbsTick = 0;
            pb.tickAccum = 0.0;
            pb.synthAccum = 0.0;
            pb.discEndsAtMs = 0L;
        }
        return getNowPlaying(st.id());
    }

    /** Linear distance attenuation from {@code 0.65f} at 0m down to {@code 0.10f} at {@code hearingRadius}; {@code 0f} beyond. */
    public static float computeRadioVolume(double distanceBlocks, double hearingRadius) {
        if (hearingRadius <= 0.0 || distanceBlocks < 0.0 || distanceBlocks > hearingRadius) {
            return 0f;
        }
        double ratio = 1.0 - (distanceBlocks / hearingRadius);
        return (float) (0.10 + 0.50 * ratio);
    }

    public static boolean shouldHearRadio(double distanceBlocks, double hearingRadius, boolean muted) {
        return !muted && computeRadioVolume(distanceBlocks, hearingRadius) > 0f;
    }

    /** Stops radio playback automatically when a vehicle has no occupants or has a dead battery. */
    public static boolean shouldPlayVehicleRadio(ActiveVehicle vehicle) {
        if (vehicle == null || vehicle.getSeatedPlayers().isEmpty()
                || vehicle.getOwnedVehicle().getActiveRadioStation() == null) {
            return false;
        }
        if (vehicle.getTemplate() != null && !vehicle.getTemplate().hasRadio()) {
            return false;
        }
        boolean powered = (vehicle.getTemplate() != null && vehicle.getTemplate().isHumanPowered())
                || vehicle.getOwnedVehicle().getBatteryHealth() > 0.1;
        return powered;
    }

    public void stopDiscForPlayer(Player player) {
        if (player == null) return;
        String active = activeDiscPerPlayer.remove(player.getUniqueId());
        if (active != null) {
            player.stopSound(active, SoundCategory.RECORDS);
        }
    }

    public void stopAllDiscs() {
        asyncStationListeners = Map.of();
        if (Bukkit.getServer() == null) {
            activeDiscPerPlayer.clear();
            return;
        }
        for (Map.Entry<UUID, String> e : new ArrayList<>(activeDiscPerPlayer.entrySet())) {
            Player p = Bukkit.getPlayer(e.getKey());
            if (p != null && p.isOnline()) {
                p.stopSound(e.getValue(), SoundCategory.RECORDS);
            }
        }
        activeDiscPerPlayer.clear();
    }

    public void tickRadio(Collection<ActiveVehicle> activeVehicles) {
        if (!enabled || hearingRadius <= 0.0) {
            asyncStationListeners = Map.of();
            if (!activeDiscPerPlayer.isEmpty()) stopAllDiscs();
            return;
        }

        // Zero-allocation idle short-circuit when no occupied vehicle has a radio station active
        boolean anyActive = false;
        if (activeVehicles != null) {
            for (ActiveVehicle vehicle : activeVehicles) {
                if (!shouldPlayVehicleRadio(vehicle)) continue;
                String stId = vehicle.getOwnedVehicle().getActiveRadioStation().toLowerCase(Locale.ROOT);
                if (stations.containsKey(stId)) {
                    anyActive = true;
                    break;
                }
            }
        }
        if (!anyActive) {
            asyncStationListeners = Map.of();
            if (activeDiscPerPlayer.isEmpty()) {
                return;
            }
        }

        long startNs = System.nanoTime();
        tickCounter++;

        // Group active occupied radio vehicles by station so each station advances cleanly once per cycle
        Map<String, List<ActiveVehicle>> byStation = new HashMap<>();
        if (anyActive && activeVehicles != null) {
            for (ActiveVehicle vehicle : activeVehicles) {
                if (!shouldPlayVehicleRadio(vehicle)) continue;
                String stId = vehicle.getOwnedVehicle().getActiveRadioStation().toLowerCase(Locale.ROOT);
                if (!stations.containsKey(stId)) continue;
                byStation.computeIfAbsent(stId, k -> new ArrayList<>()).add(vehicle);
            }
        }

        double maxDistSq = hearingRadius * hearingRadius;
        long nowMs = System.currentTimeMillis();
        Set<UUID> playersHearingDiscThisTick = new HashSet<>();
        boolean useAsync = asyncClockRunning;
        Map<String, List<ListenerTarget>> nextSnapshot = useAsync ? new HashMap<>() : null;
        boolean occupantsOnly = performanceMonitor != null && performanceMonitor.shouldRestrictRadioToOccupants();

        for (Map.Entry<String, List<ActiveVehicle>> entry : byStation.entrySet()) {
            RadioStation st = stations.get(entry.getKey());
            List<ActiveVehicle> cars = entry.getValue();
            StationPlayback pb = playback.computeIfAbsent(st.id(), k -> new StationPlayback());

            if (st.type() == StationType.DISC) {
                tickDiscStation(st, pb, cars, maxDistSq, nowMs, playersHearingDiscThisTick);
            } else if (useAsync) {
                List<ListenerTarget> targets = snapshotListeners(cars, maxDistSq, occupantsOnly);
                if (!targets.isEmpty()) {
                    nextSnapshot.put(st.id(), targets);
                }
            } else {
                synchronized (pb) {
                    if (st.type() == StationType.NBS) tickNbsStation(st, pb, cars, maxDistSq);
                    else tickSynthStation(st, pb, cars, maxDistSq);
                }
            }
        }

        if (useAsync) {
            this.asyncStationListeners = nextSnapshot.isEmpty() ? Map.of() : nextSnapshot;
            this.lastSnapshotNanos = System.nanoTime();
        }

        // Cleanly stop vanilla music discs for anyone who walked out of range, muted, exited, or switched off DISC radio
        for (UUID uid : new ArrayList<>(activeDiscPerPlayer.keySet())) {
            if (!playersHearingDiscThisTick.contains(uid)) {
                String oldDisc = activeDiscPerPlayer.remove(uid);
                Player p = Bukkit.getServer() != null ? Bukkit.getPlayer(uid) : null;
                if (p != null && p.isOnline() && oldDisc != null) {
                    p.stopSound(oldDisc, SoundCategory.RECORDS);
                }
            }
        }
        if (performanceMonitor != null) {
            performanceMonitor.recordNanos(com.cityvehicles.ops.PerformanceMonitor.Subsystem.RADIO, System.nanoTime() - startNs);
        }
    }

    private List<ListenerTarget> snapshotListeners(List<ActiveVehicle> cars, double maxDistSq, boolean occupantsOnly) {
        List<ListenerTarget> out = new ArrayList<>();
        for (ActiveVehicle vehicle : cars) {
            Location loc = vehicle.getLocation();
            World world = loc != null ? loc.getWorld() : null;
            if (world == null) continue;
            Location soundLoc = loc.clone();
            if (occupantsOnly) {
                for (UUID uid : vehicle.getSeatedPlayers().values()) {
                    Player listener = Bukkit.getPlayer(uid);
                    if (listener == null || !listener.isOnline()) continue;
                    if (prefsManager != null && prefsManager.isRadioMuted(uid)) continue;
                    out.add(new ListenerTarget(listener, soundLoc, 1.0f));
                }
                continue;
            }
            for (Player listener : world.getPlayers()) {
                double dSq = listener.getLocation().distanceSquared(loc);
                if (dSq > maxDistSq) continue;
                boolean muted = prefsManager != null && prefsManager.isRadioMuted(listener.getUniqueId());
                double dist = Math.sqrt(dSq);
                if (!shouldHearRadio(dist, hearingRadius, muted)) continue;
                out.add(new ListenerTarget(listener, soundLoc, computeRadioVolume(dist, hearingRadius)));
            }
        }
        return out;
    }

    private void tickNbsStation(RadioStation st, StationPlayback pb, List<ActiveVehicle> cars, double maxDistSq) {
        if (st.tracks().isEmpty()) {
            tickSynthStation(st, pb, cars, maxDistSq);
            return;
        }
        NbsSong song = resolveCurrentNbsSong(st, pb);
        if (song == null) {
            tickSynthStation(st, pb, cars, maxDistSq);
            return;
        }

        pb.tickAccum += song.getTicksPerSecond() / 20.0;
        while (pb.tickAccum >= 1.0) {
            pb.tickAccum -= 1.0;
            int t = pb.currentNbsTick;
            List<NbsSong.Note> notes = song.getNotesAt(t);
            if (!notes.isEmpty()) {
                boolean occupantsOnly = performanceMonitor != null && performanceMonitor.shouldRestrictRadioToOccupants();
                for (ActiveVehicle vehicle : cars) {
                    Location loc = vehicle.getLocation();
                    World world = loc.getWorld();
                    if (world == null) continue;
                    if (occupantsOnly) {
                        for (UUID uid : vehicle.getSeatedPlayers().values()) {
                            Player listener = Bukkit.getPlayer(uid);
                            if (listener == null || !listener.isOnline()) continue;
                            boolean muted = prefsManager != null && prefsManager.isRadioMuted(uid);
                            if (muted) continue;
                            for (NbsSong.Note note : notes) {
                                String soundKey = NbsSong.mapInstrumentKey(note.instrument());
                                float pitch = NbsSong.computePitch(note.key(), note.pitchCents());
                                float vol = Math.max(0.05f, Math.min(1.0f, note.volume() * 1.15f));
                                listener.playSound(loc, soundKey, SoundCategory.RECORDS, vol, pitch);
                            }
                        }
                        continue;
                    }
                    for (Player listener : world.getPlayers()) {
                        double dSq = listener.getLocation().distanceSquared(loc);
                        if (dSq > maxDistSq) continue;
                        boolean muted = prefsManager != null && prefsManager.isRadioMuted(listener.getUniqueId());
                        double dist = Math.sqrt(dSq);
                        if (!shouldHearRadio(dist, hearingRadius, muted)) continue;
                        float baseVol = computeRadioVolume(dist, hearingRadius);
                        for (NbsSong.Note note : notes) {
                            String soundKey = NbsSong.mapInstrumentKey(note.instrument());
                            float pitch = NbsSong.computePitch(note.key(), note.pitchCents());
                            float vol = Math.max(0.05f, Math.min(1.0f, baseVol * note.volume() * 1.15f));
                            listener.playSound(loc, soundKey, SoundCategory.RECORDS, vol, pitch);
                        }
                    }
                }
            }
            pb.currentNbsTick++;
            if (pb.currentNbsTick >= song.getLengthTicks()) {
                pb.currentNbsTick = 0;
                pb.trackIndex = Math.floorMod(pb.trackIndex + 1, st.tracks().size());
                break;
            }
        }
    }

    private void tickDiscStation(
            RadioStation st, StationPlayback pb, List<ActiveVehicle> cars,
            double maxDistSq, long nowMs, Set<UUID> activeListeners
    ) {
        if (st.tracks().isEmpty()) return;
        int idx = Math.floorMod(pb.trackIndex, st.tracks().size());
        String discKey = st.tracks().get(idx);
        if (pb.discEndsAtMs <= 0L) {
            pb.discEndsAtMs = nowMs + DISC_DURATION_MS.getOrDefault(discKey, 180_000L);
        } else if (nowMs >= pb.discEndsAtMs) {
            pb.trackIndex = Math.floorMod(pb.trackIndex + 1, st.tracks().size());
            discKey = st.tracks().get(pb.trackIndex);
            pb.discEndsAtMs = nowMs + DISC_DURATION_MS.getOrDefault(discKey, 180_000L);
        }

        for (ActiveVehicle vehicle : cars) {
            Location loc = vehicle.getLocation();
            World world = loc.getWorld();
            if (world == null) continue;
            for (Player listener : world.getPlayers()) {
                double dSq = listener.getLocation().distanceSquared(loc);
                if (dSq > maxDistSq) continue;
                boolean muted = prefsManager != null && prefsManager.isRadioMuted(listener.getUniqueId());
                if (muted) continue;
                UUID uid = listener.getUniqueId();
                activeListeners.add(uid);
                String prevDisc = activeDiscPerPlayer.get(uid);
                if (!discKey.equals(prevDisc)) {
                    if (prevDisc != null) {
                        listener.stopSound(prevDisc, SoundCategory.RECORDS);
                    }
                    float vol = Math.max(0.25f, computeRadioVolume(Math.sqrt(dSq), hearingRadius));
                    listener.playSound(loc, discKey, SoundCategory.RECORDS, vol, 1.0f);
                    activeDiscPerPlayer.put(uid, discKey);
                }
            }
        }
    }

    private void tickSynthStation(RadioStation st, StationPlayback pb, List<ActiveVehicle> cars, double maxDistSq) {
        if (tickCounter % 6 != 0) return;
        int step = pb.synthStep++ % 8;
        float[] pitches = st.synthPitches().length > 0 ? st.synthPitches() : new float[]{0.75f, 0.90f, 1.0f, 1.12f};
        float pitch = pitches[step % pitches.length];

        for (ActiveVehicle vehicle : cars) {
            Location loc = vehicle.getLocation();
            World world = loc.getWorld();
            if (world == null) continue;
            for (Player listener : world.getPlayers()) {
                double dSq = listener.getLocation().distanceSquared(loc);
                if (dSq > maxDistSq) continue;
                boolean muted = prefsManager != null && prefsManager.isRadioMuted(listener.getUniqueId());
                double dist = Math.sqrt(dSq);
                if (!shouldHearRadio(dist, hearingRadius, muted)) continue;
                float vol = computeRadioVolume(dist, hearingRadius);
                listener.playSound(loc, Sound.BLOCK_NOTE_BLOCK_HARP, SoundCategory.RECORDS, vol, pitch);
                if (step % 4 == 0) {
                    listener.playSound(loc, Sound.BLOCK_NOTE_BLOCK_BASS, SoundCategory.RECORDS, vol * 0.8f, pitch * 0.5f);
                }
                if (step % 2 == 1) {
                    listener.playSound(loc, Sound.BLOCK_NOTE_BLOCK_HAT, SoundCategory.RECORDS, vol * 0.35f, 1.4f);
                }
            }
        }
    }

    private NbsSong resolveCurrentNbsSong(RadioStation st, StationPlayback pb) {
        int n = st.tracks().size();
        for (int tries = 0; tries < n; tries++) {
            int idx = Math.floorMod(pb.trackIndex + tries, n);
            NbsSong song = nbsLibrary.get(st.tracks().get(idx));
            if (song != null) {
                pb.trackIndex = idx;
                return song;
            }
        }
        return null;
    }
}
