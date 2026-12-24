package com.cityvehicles.model;

import org.bukkit.Color;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Customizable headlight beam tint presets controlling virtual {@code Material.LIGHT} intensity
 * and optional colored beam glint particles.
 */
public enum HeadlightTint {
    WHITE("white", "Pure White", "#FFFCE8", 14, 10, 0.0),
    WARM("warm", "Warm Halogen", "#FFD27D", 13, 9, 150.0),
    ICE("ice", "Ice Blue Xenon", "#80E5FF", 15, 10, 300.0),
    XENON("xenon", "UV Violet", "#C792FF", 14, 10, 350.0),
    AMBER("amber", "Rally Amber", "#FFAA22", 13, 9, 250.0),
    PINK("pink", "Kawaii Pink", "#FF85C8", 14, 9, 350.0);

    private final String id;
    private final String displayName;
    private final String hex;
    private final int nearLightLevel;
    private final int farLightLevel;
    private final double defaultPrice;

    HeadlightTint(String id, String displayName, String hex, int nearLightLevel, int farLightLevel, double defaultPrice) {
        this.id = id;
        this.displayName = displayName;
        this.hex = hex;
        this.nearLightLevel = nearLightLevel;
        this.farLightLevel = farLightLevel;
        this.defaultPrice = defaultPrice;
    }

    public String id() {
        return id;
    }

    public String displayName() {
        return displayName;
    }

    public String hex() {
        return hex;
    }

    public int nearLightLevel() {
        return nearLightLevel;
    }

    public int farLightLevel() {
        return farLightLevel;
    }

    public double defaultPrice() {
        return defaultPrice;
    }

    public Color bukkitColor() {
        int rgb = Integer.parseInt(hex.substring(1), 16) & 0xFFFFFF;
        return Color.fromRGB(rgb);
    }

    public static HeadlightTint fromId(String id) {
        if (id == null || id.isBlank()) return WHITE;
        String lower = id.trim().toLowerCase(Locale.ROOT);
        for (HeadlightTint t : values()) {
            if (t.id.equals(lower)) return t;
        }
        return WHITE;
    }

    public static List<String> allIds() {
        return Arrays.stream(values()).map(HeadlightTint::id).toList();
    }
}
