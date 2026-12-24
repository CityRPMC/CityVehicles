package com.cityvehicles.audio;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Zero-dependency binary parser for classic NBS (v0) and OpenNBS (v1–v5) note-block song files.
 */
public final class NbsParser {

    private NbsParser() {}

    public static NbsSong parse(InputStream in, String fallbackId) throws IOException {
        byte[] data = in.readAllBytes();
        Reader r = new Reader(data);

        int firstShort = r.readUShortLE();
        int version = 0;
        int songLength;
        if (firstShort == 0) {
            version = r.readUByte();
            r.readUByte(); // vanillaInstrumentCount
            if (version >= 3) {
                songLength = r.readUShortLE();
            } else {
                songLength = 0;
            }
        } else {
            songLength = firstShort;
        }

        int layerCount = r.readUShortLE();
        String title = r.readString();
        String author = r.readString();
        r.readString(); // originalAuthor
        r.readString(); // description

        int tempo = r.readUShortLE();
        double tps = Math.max(2.0, tempo / 100.0);

        r.skip(1); // autoSaving
        r.skip(1); // autoSavingDuration
        r.skip(1); // timeSignature
        r.skip(4); // minutesSpent
        r.skip(4); // leftClicks
        r.skip(4); // rightClicks
        r.skip(4); // blocksAdded
        r.skip(4); // blocksRemoved
        r.readString(); // midiOrSchematicName

        if (version >= 4) {
            r.skip(1); // loop
            r.skip(1); // maxLoopCount
            r.skip(2); // loopStartTick
        }

        // Parse note blocks indexed by tick & layer
        record RawNote(int layer, int instrument, int key, int velocity, int pitchCents) {}
        Map<Integer, List<RawNote>> rawByTick = new HashMap<>();
        int maxTick = songLength;
        int tick = -1;

        while (r.remaining() >= 2) {
            int tickJump = r.readUShortLE();
            if (tickJump == 0) break;
            tick += tickJump;
            if (tick > maxTick) maxTick = tick;

            int layer = -1;
            while (r.remaining() >= 2) {
                int layerJump = r.readUShortLE();
                if (layerJump == 0) break;
                layer += layerJump;

                if (r.remaining() < 2) break;
                int instrument = r.readUByte();
                int key = r.readUByte();
                int velocity = 100;
                int pitchCents = 0;
                if (version >= 4) {
                    if (r.remaining() < 4) break;
                    velocity = r.readUByte();
                    r.skip(1); // panning
                    pitchCents = r.readShortLE();
                }
                rawByTick.computeIfAbsent(tick, k -> new ArrayList<>())
                        .add(new RawNote(layer, instrument, key, velocity, pitchCents));
            }
        }

        // Parse optional layer metadata to scale per-layer volume (0..100)
        Map<Integer, Float> layerVolume = new HashMap<>();
        int layersToRead = Math.max(layerCount, 0);
        for (int i = 0; i < layersToRead && r.remaining() >= 4; i++) {
            try {
                r.readString(); // layer name
                if (version >= 4 && r.remaining() >= 1) {
                    r.skip(1); // locked
                }
                if (r.remaining() >= 1) {
                    int vol = r.readUByte();
                    layerVolume.put(i, Math.max(0.0f, Math.min(1.0f, vol / 100.0f)));
                }
                if (version >= 2 && r.remaining() >= 1) {
                    r.skip(1); // stereo
                }
            } catch (IOException ignored) {
                break;
            }
        }

        Map<Integer, List<NbsSong.Note>> finalNotes = new HashMap<>();
        for (Map.Entry<Integer, List<RawNote>> entry : rawByTick.entrySet()) {
            List<NbsSong.Note> out = new ArrayList<>(entry.getValue().size());
            for (RawNote rn : entry.getValue()) {
                float lVol = layerVolume.getOrDefault(rn.layer(), 1.0f);
                float v = Math.max(0.0f, Math.min(1.0f, (rn.velocity() / 100.0f) * lVol));
                if (v <= 0.01f) continue;
                out.add(new NbsSong.Note(rn.instrument(), rn.key(), v, rn.pitchCents()));
            }
            if (!out.isEmpty()) {
                finalNotes.put(entry.getKey(), List.copyOf(out));
            }
        }

        return new NbsSong(fallbackId, title, author, tps, Math.max(1, maxTick + 1), finalNotes);
    }

    private static final class Reader {
        private final byte[] buf;
        private int pos;

        private Reader(byte[] buf) {
            this.buf = buf;
            this.pos = 0;
        }

        private int remaining() {
            return buf.length - pos;
        }

        private void skip(int n) {
            pos = Math.min(buf.length, pos + Math.max(0, n));
        }

        private int readUByte() throws IOException {
            if (pos >= buf.length) throw new IOException("Unexpected EOF reading ubyte");
            return buf[pos++] & 0xFF;
        }

        private int readUShortLE() throws IOException {
            if (pos + 2 > buf.length) throw new IOException("Unexpected EOF reading ushort");
            int lo = buf[pos++] & 0xFF;
            int hi = buf[pos++] & 0xFF;
            return lo | (hi << 8);
        }

        private int readShortLE() throws IOException {
            return (short) readUShortLE();
        }

        private int readIntLE() throws IOException {
            if (pos + 4 > buf.length) throw new IOException("Unexpected EOF reading int");
            int b0 = buf[pos++] & 0xFF;
            int b1 = buf[pos++] & 0xFF;
            int b2 = buf[pos++] & 0xFF;
            int b3 = buf[pos++] & 0xFF;
            return b0 | (b1 << 8) | (b2 << 16) | (b3 << 24);
        }

        private String readString() throws IOException {
            int len = readIntLE();
            if (len < 0 || len > remaining()) {
                throw new IOException("Invalid NBS string length: " + len);
            }
            String s = new String(buf, pos, len, StandardCharsets.UTF_8);
            pos += len;
            return s;
        }
    }
}
