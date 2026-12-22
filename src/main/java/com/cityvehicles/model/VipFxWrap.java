package com.cityvehicles.model;

import org.bukkit.NamespacedKey;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * GPU-animated {@code .png.mcmeta} vehicle wraps rendered directly on paintable body faces
 * with zero server TPS overhead (all animation runs client-side on the GPU).
 */
public enum VipFxWrap {
    MAGMA("magma", "Magma", true, "#FF6A1A"),
    INFERNO("inferno", "Inferno", true, "#FFAE19"),
    FROST("frost", "Frost", false, "#7FD8FF"),
    GOLD("gold", "Shining Gold", true, "#FFD84D"),
    SUNSET("sunset", "Sunset", false, "#FF6E9C"),
    CHECKMATE("checkmate", "Checkmate", false, "#F0F2F5"),
    AURORA("aurora", "Aurora", true, "#22E8B5"),
    SAKURA("sakura", "Sakura", false, "#FFB2CE"),
    NEON("neon", "Neon Grid", true, "#00EEFF"),
    TOXIC("toxic", "Toxic", true, "#8CFF2E"),
    KITTY("kitty", "Hello Kitty", false, "#FF78B8");

    private final String id;
    private final String displayName;
    private final boolean emissive;
    private final String swatchHex;

    VipFxWrap(String id, String displayName, boolean emissive, String swatchHex) {
        this.id = id;
        this.displayName = displayName;
        this.emissive = emissive;
        this.swatchHex = swatchHex;
    }

    public String id() {
        return id;
    }

    public String displayName() {
        return displayName;
    }

    public boolean emissive() {
        return emissive;
    }

    public String swatchHex() {
        return swatchHex;
    }

    public static Optional<VipFxWrap> fromId(String raw) {
        if (raw == null || raw.isBlank()) return Optional.empty();
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        for (VipFxWrap w : values()) {
            if (w.id.equals(lower)) return Optional.of(w);
        }
        return Optional.empty();
    }

    public static List<String> allIds() {
        return Arrays.stream(values()).map(VipFxWrap::id).toList();
    }

    /** Resolves {@code <ns>:<id>/body_fx_<fx>} from a part's {@code tintableItemModel} (e.g. {@code <ns>:<id>/body_tint}). */
    public static NamespacedKey resolveItemModel(NamespacedKey tintableBodyModel, String fxId) {
        if (tintableBodyModel == null || fxId == null || fxId.isBlank()) return null;
        String key = tintableBodyModel.getKey();
        if (key.endsWith("/body_tint")) {
            String base = key.substring(0, key.length() - "body_tint".length());
            return new NamespacedKey(tintableBodyModel.getNamespace(), base + "body_fx_" + fxId.toLowerCase(Locale.ROOT));
        }
        return null;
    }
}
