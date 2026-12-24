package com.cityvehicles.model;

import org.bukkit.Color;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * RGB underglow lighting presets for vehicles (rendered client-side with zero TPS overhead).
 * Supports named presets, custom {@code #RRGGBB} hex colors, and animated {@code rainbow} mode.
 */
public enum UnderglowPreset {
    OFF("off", "Off", null, 0.0),
    CYAN("cyan", "Neon Cyan", "#00EEFF", 500.0),
    PINK("pink", "Hot Pink", "#FF3399", 500.0),
    GREEN("green", "Toxic Green", "#39FF14", 500.0),
    RED("red", "Crimson Red", "#FF2A2A", 500.0),
    PURPLE("purple", "Royal Purple", "#A855F7", 500.0),
    GOLD("gold", "Solar Gold", "#FFD700", 600.0),
    ORANGE("orange", "Sunset Orange", "#FF6B1A", 500.0),
    WHITE("white", "Ice White", "#F0F8FF", 450.0),
    RAINBOW("rainbow", "RGB Rainbow", "rainbow", 1000.0);

    private final String id;
    private final String displayName;
    private final String spec;
    private final double defaultPrice;

    UnderglowPreset(String id, String displayName, String spec, double defaultPrice) {
        this.id = id;
        this.displayName = displayName;
        this.spec = spec;
        this.defaultPrice = defaultPrice;
    }

    public String id() {
        return id;
    }

    public String displayName() {
        return displayName;
    }

    public String spec() {
        return spec;
    }

    public double defaultPrice() {
        return defaultPrice;
    }

    public static Optional<UnderglowPreset> fromId(String raw) {
        if (raw == null || raw.isBlank()) return Optional.empty();
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        for (UnderglowPreset p : values()) {
            if (p.id.equals(lower)) return Optional.of(p);
        }
        return Optional.empty();
    }

    public static Optional<UnderglowPreset> fromSpec(String spec) {
        if (spec == null || spec.isBlank() || "off".equalsIgnoreCase(spec) || "none".equalsIgnoreCase(spec)) {
            return Optional.of(OFF);
        }
        String norm = spec.trim();
        for (UnderglowPreset p : values()) {
            if (p.spec != null && p.spec.equalsIgnoreCase(norm)) return Optional.of(p);
            if (p.id.equalsIgnoreCase(norm)) return Optional.of(p);
        }
        return Optional.empty();
    }

    public static List<String> allIds() {
        return List.of("off", "cyan", "pink", "green", "red", "purple", "gold", "orange", "white", "rainbow");
    }

    /**
     * Parses a preset name, {@code rainbow}, {@code off}/{@code none}, or {@code #RRGGBB}/{@code RRGGBB} hex string.
     * Returns {@code null} for {@code off}/{@code none}, or the normalized spec ({@code "rainbow"} or {@code "#RRGGBB"}).
     * Throws {@link IllegalArgumentException} for invalid inputs.
     */
    public static String parseColorSpec(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Empty underglow color");
        }
        String clean = raw.trim().toLowerCase(Locale.ROOT);
        if (clean.equals("off") || clean.equals("none") || clean.equals("clear")) {
            return null;
        }
        if (clean.equals("rainbow") || clean.equals("rgb")) {
            return "rainbow";
        }
        Optional<UnderglowPreset> preset = fromId(clean);
        if (preset.isPresent()) {
            return preset.get().spec();
        }
        String hex = clean.startsWith("#") ? clean.substring(1) : clean;
        if (hex.matches("[0-9a-f]{6}")) {
            return "#" + hex.toUpperCase(Locale.ROOT);
        }
        throw new IllegalArgumentException("Invalid underglow color: " + raw);
    }

    /** Resolves the live Bukkit {@link Color} for a stored underglow spec at the given tick count. */
    public static Color resolveBukkitColor(String spec, long tickCount) {
        if (spec == null || spec.isBlank() || "off".equalsIgnoreCase(spec)) {
            return Color.fromRGB(0x00EEFF);
        }
        if ("rainbow".equalsIgnoreCase(spec)) {
            float hue = ((tickCount % 120L) / 120.0f);
            int rgb = java.awt.Color.HSBtoRGB(hue, 0.95f, 1.0f) & 0xFFFFFF;
            return Color.fromRGB(rgb);
        }
        Optional<UnderglowPreset> preset = fromId(spec);
        String resolved = preset.map(UnderglowPreset::spec).orElse(spec);
        if (resolved == null) {
            return Color.fromRGB(0x00EEFF);
        }
        String hex = resolved.startsWith("#") ? resolved.substring(1) : resolved;
        if (hex.matches("[0-9a-fA-F]{6}")) {
            return Color.fromRGB(Integer.parseInt(hex, 16) & 0xFFFFFF);
        }
        return Color.fromRGB(0x00EEFF);
    }

    public static String displayNameFor(String spec) {
        if (spec == null || spec.isBlank() || "off".equalsIgnoreCase(spec)) return "Off";
        if ("rainbow".equalsIgnoreCase(spec)) return "RGB Rainbow";
        return fromSpec(spec).map(UnderglowPreset::displayName).orElse(spec.toUpperCase(Locale.ROOT));
    }

    public static double priceFor(String spec, double defaultCost) {
        if (spec == null || spec.isBlank() || "off".equalsIgnoreCase(spec)) return 0.0;
        if ("rainbow".equalsIgnoreCase(spec)) return Math.max(defaultCost * 2.0, RAINBOW.defaultPrice());
        return fromSpec(spec).map(p -> p == OFF ? 0.0 : defaultCost).orElse(defaultCost);
    }
}
