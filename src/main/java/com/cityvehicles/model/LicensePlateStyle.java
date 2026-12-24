package com.cityvehicles.model;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Color;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Visual background and text color themes for 3D rear-bumper {@code TextDisplay} license plates.
 */
public enum LicensePlateStyle {
    CLASSIC("classic", "Classic Dark", 0xD7161A24, "<white>", 0.0),
    WHITE("white", "Euro White", 0xE6F2F4F8, "<#161A24>", 250.0),
    MIDNIGHT("midnight", "Midnight Cyan", 0xEB0B0D12, "<#00EEFF>", 400.0),
    GOLD("gold", "VIP Gold", 0xEB221805, "<#FFD84D>", 750.0),
    POLICE("police", "CityPD Blue", 0xEB0E1E40, "<#7FD8FF>", 0.0),
    KITTY("kitty", "Kawaii Pink", 0xEBFF78B8, "<white>", 500.0),
    CRIMSON("crimson", "Track Red", 0xEB4A0C12, "<#FFD2D2>", 400.0),
    EMERALD("emerald", "City Emerald", 0xEB0A2E1C, "<#6EFFA8>", 400.0);

    private static final MiniMessage MM = MiniMessage.miniMessage();

    private final String id;
    private final String displayName;
    private final int argb;
    private final String textTag;
    private final double defaultPrice;

    LicensePlateStyle(String id, String displayName, int argb, String textTag, double defaultPrice) {
        this.id = id;
        this.displayName = displayName;
        this.argb = argb;
        this.textTag = textTag;
        this.defaultPrice = defaultPrice;
    }

    public String id() {
        return id;
    }

    public String displayName() {
        return displayName;
    }

    public int argb() {
        return argb;
    }

    public String textTag() {
        return textTag;
    }

    public double defaultPrice() {
        return defaultPrice;
    }

    public Color argbColor() {
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        return Color.fromARGB(a, r, g, b);
    }

    public Component formatPlateComponent(String plateText) {
        String safe = plateText != null ? plateText : "";
        return MM.deserialize(textTag + "<plate>", Placeholder.unparsed("plate", safe));
    }

    public static LicensePlateStyle fromId(String id) {
        if (id == null || id.isBlank()) return CLASSIC;
        String lower = id.trim().toLowerCase(Locale.ROOT);
        for (LicensePlateStyle s : values()) {
            if (s.id.equals(lower)) return s;
        }
        return CLASSIC;
    }

    public static List<String> allIds() {
        return Arrays.stream(values()).map(LicensePlateStyle::id).toList();
    }
}
