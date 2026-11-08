package com.cityvehicles.interaction;

import com.cityvehicles.model.ActiveVehicle;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Multi-station Car Radio system inspired by MWOF's vehicle radio, playing procedural synth/note
 * melodies to vehicle occupants and nearby listeners.
 */
public class RadioManager {

    public record RadioStation(String id, String displayName, float[] pitches) {}

    private final Map<String, RadioStation> stations = new LinkedHashMap<>();
    private final List<String> stationOrder;
    private int tickCounter = 0;

    public RadioManager() {
        registerStation("synthwave_fm", "88.5 Synthwave FM", new float[]{0.75f, 0.90f, 1.0f, 1.12f, 1.0f, 0.90f, 0.75f, 0.67f});
        registerStation("night_drive", "94.1 Night Drive Lo-Fi", new float[]{0.60f, 0.75f, 0.90f, 1.12f, 1.0f, 0.90f, 0.75f, 0.67f});
        registerStation("bass_arena", "101.9 Bass Arena", new float[]{0.50f, 0.50f, 0.60f, 0.67f, 0.75f, 0.90f, 0.75f, 0.67f});
        registerStation("retro_cruiser", "106.3 Retro Cruiser", new float[]{0.67f, 0.84f, 1.0f, 1.33f, 1.25f, 1.0f, 0.84f, 0.75f});
        this.stationOrder = List.copyOf(stations.keySet());
    }

    private void registerStation(String id, String displayName, float[] pitches) {
        stations.put(id, new RadioStation(id, displayName, pitches));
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

    public void tickRadio(Collection<ActiveVehicle> activeVehicles) {
        tickCounter++;
        if (tickCounter % 6 != 0) return; // Play note beat every 6 ticks (200 BPM eighth-notes)
        int step = (tickCounter / 6) % 8;

        for (ActiveVehicle vehicle : activeVehicles) {
            String stationId = vehicle.getOwnedVehicle().getActiveRadioStation();
            if (stationId == null) continue;
            RadioStation station = stations.get(stationId);
            if (station == null) continue;

            Location loc = vehicle.getLocation();
            World world = loc.getWorld();
            if (world == null) continue;

            float pitch = station.pitches()[step % station.pitches().length];
            world.playSound(loc, Sound.BLOCK_NOTE_BLOCK_BIT, 0.55f, pitch);
            if (step % 2 == 0) {
                world.playSound(loc, Sound.BLOCK_NOTE_BLOCK_HAT, 0.25f, 1.4f);
            }
        }
    }
}
