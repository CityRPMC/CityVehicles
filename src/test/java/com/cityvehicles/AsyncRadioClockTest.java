package com.cityvehicles;

import com.cityvehicles.interaction.RadioManager;
import org.bukkit.Location;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for the async wall-clock {@link RadioManager} scheduler.
 */
class AsyncRadioClockTest {

    @Test
    void testStartStopAsyncClockLifecycle() {
        RadioManager radio = new RadioManager();
        assertFalse(radio.isAsyncClockRunning());
        radio.startAsyncClock();
        assertTrue(radio.isAsyncClockRunning());
        radio.stopAsyncClock();
        assertFalse(radio.isAsyncClockRunning());
    }

    @Test
    void testWallClockTempoClampsSpikesAndGuardsStaleSnapshots() {
        RadioManager radio = new RadioManager();
        radio.loadLibraryAndStations(getClass().getClassLoader(), null, null, Logger.getAnonymousLogger());

        AtomicInteger soundsPlayed = new AtomicInteger();
        Player dummy = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> {
                    if ("isOnline".equals(method.getName())) return true;
                    if ("playSound".equals(method.getName()) && args != null && args.length >= 3 && args[2] == SoundCategory.RECORDS) {
                        soundsPlayed.incrementAndGet();
                    }
                    return null;
                }
        );

        long t0 = 10_000_000_000L; // 10s
        var snapshot = Map.of("chill_lofi", List.of(new RadioManager.ListenerTarget(dummy, new Location(null, 0, 64, 0), 0.5f)));
        radio.setAsyncSnapshotForTest(snapshot, t0, t0);

        // Empty snapshot must do zero work
        radio.setAsyncSnapshotForTest(Map.of(), t0, t0);
        radio.tickAsyncClock(t0 + 50_000_000L);
        assertEquals(0, soundsPlayed.get());

        // Stale snapshot (> 2s old) must NOT emit any audio
        radio.setAsyncSnapshotForTest(snapshot, t0, t0);
        radio.tickAsyncClock(t0 + 3_000_000_000L);
        assertEquals(0, soundsPlayed.get(), "Stale snapshot (>2s) must not play audio");

        // Fresh snapshot: 1st call jumps 5s, clamped to 0.15s -> 0.5 steps (< 1.0, 0 sounds)
        radio.setAsyncSnapshotForTest(snapshot, t0, t0 - 5_000_000_000L);
        radio.tickAsyncClock(t0 + 100_000_000L);
        assertEquals(0, soundsPlayed.get(), "Clamped dt=0.15s should not dump a burst of notes");

        // Next 160ms step (clamped to 0.15s) brings accum to ~1.0; +20ms cleanly crosses 1.0 -> emits 1 step!
        radio.tickAsyncClock(t0 + 260_000_000L);
        radio.tickAsyncClock(t0 + 280_000_000L);
        assertTrue(soundsPlayed.get() >= 1, "Accumulated wall-clock time should emit synth step");

        // Also verify an NBS station (ovo_hiphop) advances smoothly by wall-clock time
        var nbsSnap = Map.of("ovo_hiphop", List.of(new RadioManager.ListenerTarget(dummy, new Location(null, 0, 64, 0), 0.5f)));
        radio.setAsyncSnapshotForTest(nbsSnap, t0 + 300_000_000L, t0 + 300_000_000L);
        radio.tickAsyncClock(t0 + 450_000_000L);
        radio.tickAsyncClock(t0 + 600_000_000L);
        assertTrue(radio.getCurrentNbsTick("ovo_hiphop") > 0, "NBS station should advance on wall-clock time");
    }
}
