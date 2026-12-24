package com.cityvehicles.interaction;

import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.prefs.PlayerPrefsManager;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Multi-station Car Radio system playing procedural synth/note melodies to nearby unmuted players
 * within {@code radio.hearing-radius}.
 */
public class RadioManager {

    public record RadioStation(String id, String displayName, float[] pitches) {}

    private final Map<String, RadioStation> stations = new LinkedHashMap<>();
    private final List<String> stationOrder;
    private int tickCounter = 0;
    private double hearingRadius = 28.0;
    private PlayerPrefsManager prefsManager;

    public RadioManager() {
        registerStation("synthwave_fm", "88.5 Synthwave FM", new float[]{0.75f, 0.90f, 1.0f, 1.12f, 1.0f, 0.90f, 0.75f, 0.67f});
        registerStation("night_drive", "94.1 Night Drive Lo-Fi", new float[]{0.60f, 0.75f, 0.90f, 1.12f, 1.0f, 0.90f, 0.75f, 0.67f});
        registerStation("bass_arena", "101.9 Bass Arena", new float[]{0.50f, 0.50f, 0.60f, 0.67f, 0.75f, 0.90f, 0.75f, 0.67f});
        registerStation("retro_cruiser", "106.3 Retro Cruiser", new float[]{0.67f, 0.84f, 1.0f, 1.33f, 1.25f, 1.0f, 0.84f, 0.75f});
        this.stationOrder = List.copyOf(stations.keySet());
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

    private void registerStation(String id, String displayName, float[] pitches) {
        stations.put(id, new RadioStation(id, displayName, pitches));
    }

    public Collection<RadioStation> getStations() {
        return Collections.unmodifiableCollection(stations.values());
    }

    public RadioStation getStation(String id) {
        return id != null ? stations.get(id) : null;
    }

    public boolean setStation(ActiveVehicle vehicle, String stationId) {
        if (vehicle == null) return false;
        if (stationId == null || stationId.isBlank() || "off".equalsIgnoreCase(stationId)) {
            vehicle.getOwnedVehicle().setActiveRadioStation(null);
            return true;
        }
        if (!stations.containsKey(stationId)) {
            return false;
        }
        vehicle.getOwnedVehicle().setActiveRadioStation(stationId);
        return true;
    }

    public String cycleNextStation(ActiveVehicle vehicle) {
        String current = vehicle.getOwnedVehicle().getActiveRadioStation();
        if (current == null || current.isBlank()) {
            String first = stationOrder.getFirst();
            vehicle.getOwnedVehicle().setActiveRadioStation(first);
            return stations.get(first).displayName();
        }
        int idx = stationOrder.indexOf(current);
        if (idx < 0 || idx + 1 >= stationOrder.size()) {
            vehicle.getOwnedVehicle().setActiveRadioStation(null);
            return "OFF";
        }
        String next = stationOrder.get(idx + 1);
        vehicle.getOwnedVehicle().setActiveRadioStation(next);
        return stations.get(next).displayName();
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

    /** Stops radio playback automatically when a vehicle has no occupants. */
    public static boolean shouldPlayVehicleRadio(ActiveVehicle vehicle) {
        return vehicle != null
                && !vehicle.getSeatedPlayers().isEmpty()
                && vehicle.getOwnedVehicle().getActiveRadioStation() != null;
    }

    public void tickRadio(Collection<ActiveVehicle> activeVehicles) {
        tickCounter++;
        if (tickCounter % 6 != 0) return; // Play note beat every 6 ticks (200 BPM eighth-notes)
        if (hearingRadius <= 0.0) return;
        int step = (tickCounter / 6) % 8;
        double maxDistSq = hearingRadius * hearingRadius;

        for (ActiveVehicle vehicle : activeVehicles) {
            if (!shouldPlayVehicleRadio(vehicle)) continue;
            String stationId = vehicle.getOwnedVehicle().getActiveRadioStation();
            RadioStation station = stations.get(stationId);
            if (station == null) continue;

            Location loc = vehicle.getLocation();
            World world = loc.getWorld();
            if (world == null) continue;

            float pitch = station.pitches()[step % station.pitches().length];
            for (Player listener : world.getPlayers()) {
                double dSq = listener.getLocation().distanceSquared(loc);
                if (dSq > maxDistSq) continue;
                boolean muted = prefsManager != null && prefsManager.isRadioMuted(listener.getUniqueId());
                if (!shouldHearRadio(Math.sqrt(dSq), hearingRadius, muted)) continue;
                float vol = computeRadioVolume(Math.sqrt(dSq), hearingRadius);
                listener.playSound(loc, Sound.BLOCK_NOTE_BLOCK_BIT, vol, pitch);
                if (step % 2 == 0) {
                    listener.playSound(loc, Sound.BLOCK_NOTE_BLOCK_HAT, vol * 0.45f, 1.4f);
                }
            }
        }
    }
}
