package com.cityvehicles.model;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;

/**
 * Swappable 3D wheel rim design loaded from {@code rims/*.hjson}.
 */
public record RimDesign(
        String id,
        String displayName,
        Material material,
        Integer customModelData,
        NamespacedKey itemModel,
        int defaultRgb,
        double price
) {
    public RimDesign {
        if (material == null) {
            material = Material.LEATHER_CHESTPLATE;
        }
        if (displayName == null || displayName.isBlank()) {
            displayName = id;
        }
        if (price < 0) {
            price = 0;
        }
    }
}
