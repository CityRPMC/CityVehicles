package com.cityvehicles.model;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Multi-mode emergency siren state for police, fire, and EMS vehicles.
 * {@link #LIGHTS} keeps red/blue lightbars flashing silently for parked traffic stops & scenes.
 */
public enum SirenMode {
    OFF("off", "Off"),
    LIGHTS("lights", "Lights Only (Silent)"),
    WAIL("wail", "Wail"),
    YELP("yelp", "Yelp"),
    HILO("hilo", "Hi-Lo");

    private final String id;
    private final String displayName;

    SirenMode(String id, String displayName) {
        this.id = id;
        this.displayName = displayName;
    }

    public String id() {
        return id;
    }

    public String displayName() {
        return displayName;
    }

    public boolean hasLightbar() {
        return this != OFF;
    }

    public boolean hasAudio() {
        return this != OFF && this != LIGHTS;
    }

    public SirenMode next() {
        SirenMode[] vals = values();
        return vals[(ordinal() + 1) % vals.length];
    }

    public static SirenMode fromId(String raw) {
        if (raw == null || raw.isBlank()) return OFF;
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if ("on".equals(lower)) return WAIL;
        for (SirenMode m : values()) {
            if (m.id.equals(lower)) return m;
        }
        return OFF;
    }

    public static List<String> allIds() {
        return Arrays.stream(values()).map(SirenMode::id).toList();
    }
}
