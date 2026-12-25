package com.cityvehicles;

import com.cityvehicles.interaction.RadioManager;
import org.bukkit.Location;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for the async wall-clock {@link RadioManager} scheduler.
 */
class AsyncRadioClockTest {

    @TempDir
    Path tempDir;

    private static byte[] buildMinimalNbs() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0); out.write(0); // marker
        out.write(5); out.write(16); // version 5, 16 vanilla insts
        out.write(20); out.write(0); // length 20
        out.write(1); out.write(0);  // layers 1
        for (String s : new String[]{"Test", "Author", "", "Desc"}) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            out.write(b.length); out.write(0); out.write(0); out.write(0);
            out.write(b);
        }
        out.write(0xE8); out.write(0x03); // 1000 = 10 TPS
        out.write(new byte[]{0, 10, 4});
        out.write(new byte[20]);
        out.write(new byte[]{0, 0, 0, 0}); // midi name empty
        out.write(new byte[]{0, 0, 0, 0}); // loop fields
        for (int t = 0; t < 20; t++) {
            out.write(1); out.write(0); // tick jump
            out.write(1); out.write(0); // layer jump
            out.write(new byte[]{0, 45, 100, 100, 0, 0});
            out.write(0); out.write(0); // end layer
        }
        out.write(0); out.write(0); // end notes
        out.write(new byte[]{0, 0, 0, 0, 0, 100, 100});
        out.write(0);
        return out.toByteArray();
    }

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
    void testWallClockTempoClampsSpikesAndGuardsStaleSnapshots() throws Exception {
        Path radioDir = tempDir.resolve("radio");
        Files.createDirectories(radioDir);
        Files.write(radioDir.resolve("test_song.nbs"), buildMinimalNbs());

        RadioManager radio = new RadioManager();
        radio.loadLibraryAndStations(getClass().getClassLoader(), tempDir, null, Logger.getAnonymousLogger());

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

        // Also verify standalone custom_nbs station advances smoothly by wall-clock time
        var nbsSnap = Map.of("custom_nbs", List.of(new RadioManager.ListenerTarget(dummy, new Location(null, 0, 64, 0), 0.5f)));
        radio.setAsyncSnapshotForTest(nbsSnap, t0 + 300_000_000L, t0 + 300_000_000L);
        radio.tickAsyncClock(t0 + 450_000_000L);
        radio.tickAsyncClock(t0 + 600_000_000L);
        assertTrue(radio.getCurrentNbsTick("custom_nbs") > 0, "NBS station should advance on wall-clock time");
    }
}
