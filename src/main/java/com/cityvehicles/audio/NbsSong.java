package com.cityvehicles.audio;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Immutable parsed OpenNBS / classic NBS note-block song ready for O(1) per-tick playback.
 */
public final class NbsSong {

    public record Note(int instrument, int key, float volume, int pitchCents) {}

    private final String id;
    private final String title;
    private final String author;
    private final double ticksPerSecond;
    private final int lengthTicks;
    private final int noteCount;
    private final Map<Integer, List<Note>> notesByTick;

    public NbsSong(
            String id,
            String title,
            String author,
            double ticksPerSecond,
            int lengthTicks,
            Map<Integer, List<Note>> notesByTick
    ) {
        this.id = id;
        this.title = (title == null || title.isBlank()) ? prettifyId(id) : title.trim();
        this.author = author == null ? "" : author.trim();
        this.ticksPerSecond = Math.max(2.0, ticksPerSecond);
        this.lengthTicks = Math.max(1, lengthTicks);
        this.notesByTick = notesByTick == null ? Map.of() : Collections.unmodifiableMap(notesByTick);
        int count = 0;
        for (List<Note> list : this.notesByTick.values()) {
            count += list.size();
        }
        this.noteCount = count;
    }

    public String getId() {
        return id;
    }

    public String getTitle() {
        return title;
    }

    public String getAuthor() {
        return author;
    }

    public double getTicksPerSecond() {
        return ticksPerSecond;
    }

    public int getLengthTicks() {
        return lengthTicks;
    }

    public int getNoteCount() {
        return noteCount;
    }

    public List<Note> getNotesAt(int tick) {
        List<Note> notes = notesByTick.get(tick);
        return notes != null ? notes : List.of();
    }

    /** Formats a clean display title (including author when present). */
    public String getDisplayLabel() {
        if (!author.isBlank() && !title.toLowerCase().contains(author.toLowerCase())) {
            return author + " - " + title;
        }
        return title;
    }

    /** Maps all 16 OpenNBS vanilla instrument IDs (0..15) to Minecraft namespaced note-block sound keys. */
    public static String mapInstrumentKey(int id) {
        return switch (id) {
            case 0 -> "minecraft:block.note_block.harp";
            case 1 -> "minecraft:block.note_block.bass";
            case 2 -> "minecraft:block.note_block.basedrum";
            case 3 -> "minecraft:block.note_block.snare";
            case 4 -> "minecraft:block.note_block.hat";
            case 5 -> "minecraft:block.note_block.guitar";
            case 6 -> "minecraft:block.note_block.flute";
            case 7 -> "minecraft:block.note_block.bell";
            case 8 -> "minecraft:block.note_block.chime";
            case 9 -> "minecraft:block.note_block.xylophone";
            case 10 -> "minecraft:block.note_block.iron_xylophone";
            case 11 -> "minecraft:block.note_block.cow_bell";
            case 12 -> "minecraft:block.note_block.didgeridoo";
            case 13 -> "minecraft:block.note_block.bit";
            case 14 -> "minecraft:block.note_block.banjo";
            case 15 -> "minecraft:block.note_block.pling";
            default -> "minecraft:block.note_block.harp";
        };
    }

    /**
     * Converts an OpenNBS key (where 33 = F#3 and 57 = F#5, 45 = F#4) plus optional fine pitch cents
     * into a Minecraft note-block pitch multiplier clamped to {@code [0.5f, 2.0f]}.
     * Keys outside {@code [33, 57]} are folded by octaves so melodies stay audible.
     */
    public static float computePitch(int key, int pitchCents) {
        int folded = key;
        while (folded < 33) folded += 12;
        while (folded > 57) folded -= 12;
        double semitones = (folded - 45) + (pitchCents / 100.0);
        float pitch = (float) Math.pow(2.0, semitones / 12.0);
        return Math.max(0.5f, Math.min(2.0f, pitch));
    }

    public static String prettifyId(String raw) {
        if (raw == null || raw.isBlank()) return "Unknown Track";
        String cleaned = raw.replace(".nbs", "").replace('_', ' ').replace('-', ' ').trim();
        String[] parts = cleaned.split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append(' ');
            String w = parts[i];
            if (!w.isEmpty()) {
                sb.append(Character.toUpperCase(w.charAt(0)));
                if (w.length() > 1) sb.append(w.substring(1));
            }
        }
        return sb.toString();
    }
}
