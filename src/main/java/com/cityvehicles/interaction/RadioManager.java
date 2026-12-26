package com.cityvehicles.interaction;

import com.cityvehicles.audio.NbsParser;
import com.cityvehicles.audio.NbsSong;
import com.cityvehicles.integration.CityRadioBridge;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.prefs.PlayerPrefsManager;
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
 * Dual-mode Car Radio manager:
 * <ul>
 *   <li><b>CityRadio Bridge Mode</b> — when the {@code CityRadio} plugin is installed, delegates stations,
 *       now-playing, skip, mute, vanilla discs, and synchronized 100Hz playback via {@link CityRadioBridge}
 *       so cars stay in sync with Minetorio speakers and other world-audio plugins.</li>
 *   <li><b>Standalone Fallback Mode</b> — when {@code CityRadio} is absent (e.g. open-source/public servers),
 *       loads any user-supplied {@code .nbs} files from {@code plugins/CityVehicles/radio/}, plus
 *       {@code minecraft_fm} (vanilla music discs) and {@code chill_lofi} (procedural synth groove).</li>
 * </ul>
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
    private CityRadioBridge cityRadioBridge;

    public RadioManager() {
        registerDefaultStations(List.of());
    }

    public void setCityRadioBridge(CityRadioBridge cityRadioBridge) {
        this.cityRadioBridge = cityRadioBridge;
    }

    public boolean isUsingCityRadio() {
        return cityRadioBridge != null && cityRadioBridge.isAvailable();
    }

    private void registerDefaultStations(List<String> customNbsIds) {
        stations.clear();
        playback.clear();

        registerStation(new RadioStation(
                "custom_nbs", "101.9 Custom NoteBlock FM", StationType.NBS,
                List.copyOf(customNbsIds),
                new float[]{0.67f, 0.84f, 1.0f, 1.33f}
        ));
        registerStation(new RadioStation(
                "minecraft_fm", "106.3 Minecraft Discs FM", StationType.DISC,
                List.of(
                        "minecraft:music_disc.pigstep", "minecraft:music_disc.otherside", "minecraft:music_disc.relic", "minecraft:music_disc.creator",
                        "minecraft:music_disc.cat", "minecraft:music_disc.chirp", "minecraft:music_disc.stal", "minecraft:music_disc.wait",
                        "minecraft:music_disc.mellohi", "minecraft:music_disc.mall"
                ),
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
     * Loads radio stations from {@code CityRadio} when available, or falls back cleanly to standalone mode
     * scanning {@code plugins/CityVehicles/radio/*.nbs} for custom server tracks plus built-in vanilla disc
     * and procedural synth stations.
     */
    public void loadLibraryAndStations(ClassLoader classLoader, Path pluginDataDir, FileConfiguration config, Logger logger) {
        stopAllDiscs();
        nbsLibrary.clear();
        if (config != null) {
            this.enabled = config.getBoolean("radio.enabled", true);
        }

        // Always ensure plugins/CityVehicles/radio/ exists with a helpful README for server admins
        List<String> customIds = new ArrayList<>();
        if (pluginDataDir != null) {
            Path customDir = pluginDataDir.resolve("radio");
            try {
                Files.createDirectories(customDir);
                Path readme = customDir.resolve("README.txt");
                if (!Files.exists(readme)) {
                    Files.writeString(readme,
                            "Drop OpenNBS (.nbs) files into this folder to add custom tracks to your car radio!\n"
                                    + "They will automatically appear on the custom_nbs station (101.9 Custom NoteBlock FM).\n"
                                    + "If the CityRadio plugin is installed, CityVehicles automatically bridges to CityRadio instead.\n",
                            StandardCharsets.UTF_8);
                }
                if (!isUsingCityRadio()) {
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
                }
            } catch (Exception e) {
                if (logger != null) logger.warning("Could not prepare custom radio folder: " + e.getMessage());
            }
        }

        // Mode 1: Bridged to CityRadio
        if (isUsingCityRadio()) {
            stopAsyncClock();
            syncStationsFromCityRadio();
            if (logger != null) {
                logger.info("Car Radio bridged to CityRadio (" + cityRadioBridge.getLoadedNbsCount()
                        + " NBS tracks across " + stations.size() + " stations).");
            }
            return;
        }

        // Mode 2: Standalone fallback (config.yml or copyright-free defaults)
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
                        tracks.add(t.trim().toLowerCase(Locale.ROOT));
                    }
                }
                if (type == StationType.NBS && ("custom_nbs".equals(id) || "arcade_nbs".equals(id))) {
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

        if (logger != null) {
            logger.info("Car Radio standalone mode: loaded " + nbsLibrary.size()
                    + " custom .nbs tracks from plugins/CityVehicles/radio/ across " + stations.size() + " stations.");
        }
    }

    private void syncStationsFromCityRadio() {
        List<CityRadioBridge.StationDescriptor> descs = cityRadioBridge.getStationDescriptors();
        if (descs.isEmpty()) return;
        stations.clear();
        playback.clear();
        for (CityRadioBridge.StationDescriptor d : descs) {
            StationType type = switch (d.type()) {
                case "DISC" -> StationType.DISC;
                case "SYNTH" -> StationType.SYNTH;
                default -> StationType.NBS;
            };
            registerStation(new RadioStation(d.id(), d.displayName(), type, List.of(), new float[]{1.0f}));
        }
        this.stationOrder = List.copyOf(stations.keySet());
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

    public void syncPlayerMute(UUID playerId, boolean muted) {
        if (isUsingCityRadio()) {
            cityRadioBridge.setPlayerMuted(playerId, muted);
        }
    }

    public synchronized void startAsyncClock() {
        if (isUsingCityRadio()) {
            stopAsyncClock();
            return;
        }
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
     * Pure wall-clock NBS / synth stepper running at 100Hz on a daemon thread (used in standalone mode).
     */
    public void tickAsyncClock(long nowNanos) {
        long prev = this.lastAsyncTickNanos;
        this.lastAsyncTickNanos = nowNanos;
        if (!enabled || hearingRadius <= 0.0 || isUsingCityRadio()) {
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
        return isUsingCityRadio() ? cityRadioBridge.getLoadedNbsCount() : nbsLibrary.size();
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
        if (isUsingCityRadio()) {
            syncStationsFromCityRadio();
        }
        return Collections.unmodifiableCollection(stations.values());
    }

    public RadioStation getStation(String id) {
        if (id == null) return null;
        String lower = id.toLowerCase(Locale.ROOT);
        if (isUsingCityRadio()) {
            syncStationsFromCityRadio();
            if (lower.startsWith("player:")) {
                return cityRadioBridge.isValidStation(lower)
                        ? new RadioStation(lower, "My Station", StationType.NBS, List.of(), new float[]{1.0f})
                        : null;
            }
        }
        return stations.get(lower);
    }

    public String getStationDisplayName(String stationId) {
        if (stationId == null || stationId.isBlank()) return "OFF";
        String lower = stationId.toLowerCase(Locale.ROOT);
        if (lower.startsWith("player:")) return "My Station";
        RadioStation st = getStation(lower);
        return st != null ? st.displayName() : stationId;
    }

    public boolean supportsMyStation() {
        return isUsingCityRadio() && cityRadioBridge.supportsMyStation();
    }

    public String getPersonalStationId(UUID playerId) {
        if (!isUsingCityRadio() || playerId == null) return null;
        return cityRadioBridge.getPersonalStationId(playerId);
    }

    public String getCurrentTrackId(String stationId) {
        if (!isUsingCityRadio() || stationId == null) return null;
        return cityRadioBridge.getCurrentTrackId(stationId);
    }

    public String getTrackDisplayLabel(String trackId) {
        if (!isUsingCityRadio() || trackId == null) return trackId != null ? trackId : "";
        return cityRadioBridge.getTrackDisplayLabel(trackId);
    }

    public boolean saveTrack(UUID playerId, String trackId) {
        if (!isUsingCityRadio() || playerId == null || trackId == null) return false;
        return cityRadioBridge.saveTrack(playerId, trackId);
    }

    public boolean removeSavedTrack(UUID playerId, String trackId) {
        if (!isUsingCityRadio() || playerId == null || trackId == null) return false;
        return cityRadioBridge.removeSavedTrack(playerId, trackId);
    }

    public boolean isTrackSaved(UUID playerId, String trackId) {
        if (!isUsingCityRadio() || playerId == null || trackId == null) return false;
        return cityRadioBridge.isTrackSaved(playerId, trackId);
    }

    public List<Map<String, String>> getSavedTrackDescriptors(UUID playerId) {
        if (!isUsingCityRadio() || playerId == null) return List.of();
        return cityRadioBridge.getSavedTrackDescriptors(playerId);
    }

    public boolean setStation(ActiveVehicle vehicle, String stationId) {
        if (vehicle == null) return false;
        if (stationId == null || stationId.isBlank() || "off".equalsIgnoreCase(stationId)) {
            vehicle.getOwnedVehicle().setActiveRadioStation(null);
            return true;
        }
        String key = stationId.toLowerCase(Locale.ROOT);
        if (isUsingCityRadio()) {
            syncStationsFromCityRadio();
            if (key.startsWith("player:")) {
                if (!cityRadioBridge.isValidStation(key)) return false;
                vehicle.getOwnedVehicle().setActiveRadioStation(key);
                return true;
            }
        }
        if (!stations.containsKey(key)) {
            return false;
        }
        vehicle.getOwnedVehicle().setActiveRadioStation(key);
        return true;
    }

    public String cycleNextStation(ActiveVehicle vehicle) {
        if (isUsingCityRadio()) {
            syncStationsFromCityRadio();
        }
        if (stationOrder.isEmpty()) return "OFF";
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
        if (isUsingCityRadio()) {
            return cityRadioBridge.getNowPlaying(stationId);
        }
        RadioStation st = getStation(stationId);
        if (st == null) return "Off";
        StationPlayback pb = playback.computeIfAbsent(st.id(), k -> new StationPlayback());
        if (st.type() == StationType.SYNTH) {
            return "Chill Lo-Fi Loop";
        }
        if (st.tracks().isEmpty()) {
            return "Drop .nbs files in plugins/CityVehicles/radio/";
        }
        int idx;
        synchronized (pb) {
            idx = Math.floorMod(pb.trackIndex, st.tracks().size());
        }
        String trackId = st.tracks().get(idx);
        if (st.type() == StationType.DISC) {
            return DISC_DISPLAY_NAMES.getOrDefault(trackId, trackId.replace("minecraft:music_disc.", ""));
        }
        NbsSong song = nbsLibrary.get(trackId);
        return song != null ? song.getDisplayLabel() : NbsSong.prettifyId(trackId);
    }

    /** Advances a station to the next track in its playlist and returns the new track's display name. */
    public String skipTrack(String stationId) {
        if (isUsingCityRadio()) {
            return cityRadioBridge.skipTrack(stationId);
        }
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

    /** Linear distance attenuation from {@code 0.60f} at 0m down to {@code 0.10f} at {@code hearingRadius}; {@code 0f} beyond. */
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
        return (vehicle.getTemplate() != null && vehicle.getTemplate().isHumanPowered())
                || vehicle.getOwnedVehicle().getBatteryHealth() > 0.1;
    }

    public void stopDiscForPlayer(Player player) {
        if (player == null) return;
        if (isUsingCityRadio()) {
            cityRadioBridge.stopDiscForPlayer(player);
        }
        String active = activeDiscPerPlayer.remove(player.getUniqueId());
        if (active != null) {
            player.stopSound(active, SoundCategory.RECORDS);
        }
    }

    public void stopAllDiscs() {
        asyncStationListeners = Map.of();
        if (cityRadioBridge != null && cityRadioBridge.isAvailable()) {
            cityRadioBridge.clearExternalSources();
        }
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
            if (isUsingCityRadio()) {
                cityRadioBridge.clearExternalSources();
            }
            if (!activeDiscPerPlayer.isEmpty()) stopAllDiscs();
            return;
        }

        // Bridged mode: push active vehicle sources to CityRadio's shared 100Hz clock
        if (isUsingCityRadio()) {
            long startNs = System.nanoTime();
            boolean occupantsOnly = performanceMonitor != null && performanceMonitor.shouldRestrictRadioToOccupants();
            List<Map<String, Object>> sources = new ArrayList<>();
            if (activeVehicles != null) {
                for (ActiveVehicle v : activeVehicles) {
                    if (!shouldPlayVehicleRadio(v)) continue;
                    Location loc = v.getLocation();
                    if (loc == null) continue;
                    Map<String, Object> src = new HashMap<>(4);
                    src.put("station", v.getOwnedVehicle().getActiveRadioStation().toLowerCase(Locale.ROOT));
                    src.put("location", loc.clone());
                    src.put("radius", hearingRadius);
                    if (occupantsOnly) {
                        src.put("occupants", new ArrayList<>(v.getSeatedPlayers().values()));
                    }
                    sources.add(src);
                }
            }
            if (sources.isEmpty()) {
                cityRadioBridge.clearExternalSources();
            } else {
                cityRadioBridge.syncExternalStationSources(sources);
            }
            if (performanceMonitor != null) {
                performanceMonitor.recordNanos(com.cityvehicles.ops.PerformanceMonitor.Subsystem.RADIO, System.nanoTime() - startNs);
            }
            return;
        }

        // Standalone fallback mode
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
