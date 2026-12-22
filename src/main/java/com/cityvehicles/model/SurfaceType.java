package com.cityvehicles.model;

import org.bukkit.Material;

public enum SurfaceType {
    SOLID(1.0, 1.0),
    DUSTY(0.90, 0.88),
    SNOWY(0.88, 0.78),
    SLIPPERY(0.85, 0.45),
    WATER(0.65, 0.60),
    AIR(1.0, 0.85);

    private final double defaultSpeedMultiplier;
    private final double defaultTractionMultiplier;

    SurfaceType(double defaultSpeedMultiplier, double defaultTractionMultiplier) {
        this.defaultSpeedMultiplier = defaultSpeedMultiplier;
        this.defaultTractionMultiplier = defaultTractionMultiplier;
    }

    public double getDefaultSpeedMultiplier() {
        return defaultSpeedMultiplier;
    }

    public double getDefaultTractionMultiplier() {
        return defaultTractionMultiplier;
    }

    public static SurfaceType fromBlockMaterial(Material material) {
        if (material == null || material.isAir()) {
            return AIR;
        }
        if (material == Material.WATER || material == Material.BUBBLE_COLUMN) {
            return WATER;
        }
        String name = material.name();
        if (name.contains("ICE")) {
            return SLIPPERY;
        }
        if (name.contains("SNOW") || name.contains("POWDER")) {
            return SNOWY;
        }
        if (name.contains("SAND") || name.contains("GRAVEL") || name.contains("DIRT") || name.contains("MUD") || name.contains("SOUL")) {
            return DUSTY;
        }
        return SOLID;
    }
}
