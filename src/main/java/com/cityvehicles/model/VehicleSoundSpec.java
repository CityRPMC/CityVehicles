package com.cityvehicles.model;

import org.bukkit.Sound;

import java.util.Locale;

/**
 * Audio & exhaust specification parsed from VehiclesPlus {@code .hjson} configs
 * ({@code sounds}, {@code horn}, and {@code exhaust} sections).
 */
public record VehicleSoundSpec(
        SoundClip start,
        SoundClip idle,
        SoundClip accelerate,
        SoundClip driving,
        SoundClip slowingDown,
        boolean hornEnabled,
        SoundClip horn,
        boolean exhaustEnabled,
        String exhaustParticle,
        double exhaustLocalX,
        double exhaustLocalY,
        double exhaustLocalZ
) {
    public record SoundClip(String soundKey, float volume, float pitch, double durationSeconds) {
        public SoundClip {
            soundKey = normalizeSoundKey(soundKey);
            if (volume <= 0f) volume = 1.0f;
            if (pitch <= 0f) pitch = 1.0f;
            if (durationSeconds <= 0.05) durationSeconds = 1.0;
        }
    }

    public static VehicleSoundSpec defaults() {
        return new VehicleSoundSpec(
                null, null, null, null, null,
                true,
                new SoundClip("minecraft:block.note_block.bass", 1.0f, 0.9f, 0.5),
                true,
                "SMOKE",
                -0.45, 0.25, -1.6
        );
    }

    /**
     * Converts legacy Bukkit enum names (e.g. {@code BLOCK_NOTE_BLOCK_BASS}) into namespaced sound keys
     * while preserving custom resource-pack sound keys (e.g. {@code car.idle}, {@code pixelmine:car.start}).
     */
    @SuppressWarnings("removal")
    public static String normalizeSoundKey(String raw) {
        if (raw == null || raw.isBlank()) {
            return "minecraft:block.note_block.bass";
        }
        String trimmed = raw.trim();
        if (trimmed.contains(".") || trimmed.contains(":")) {
            return trimmed.toLowerCase(Locale.ROOT);
        }
        try {
            Sound bukkitSound = Sound.valueOf(trimmed.toUpperCase(Locale.ROOT));
            return bukkitSound.getKey().toString();
        } catch (Throwable ignored) {
            String lower = trimmed.toLowerCase(Locale.ROOT);
            if (lower.startsWith("block_note_block_")) {
                return "minecraft:block.note_block." + lower.substring("block_note_block_".length());
            }
            return lower.replace('_', '.');
        }
    }
}
