package com.cityvehicles.model;

import org.bukkit.Material;

/**
 * Represents a single 3D Display Entity cube/element in a resource-pack-free compound or skeletal rig.
 * Coordinates in {@code from}, {@code to}, and {@code pivot} are stored in Minecraft world blocks
 * (1 Blockbench unit = 1/16th of a block = 0.0625 blocks).
 */
public record DisplayCubeSpec(
        String id,
        String name,
        String parentBone,
        BoneRole role,
        Material blockMaterial,
        Material itemMaterial,
        Integer customModelData,
        int rgbTint,
        float[] from,
        float[] to,
        float[] pivot,
        float[] rotationEulerDeg,
        boolean dyeable,
        boolean emissive,
        String textContent,
        String blockDataString
) {
    public DisplayCubeSpec(
            String id,
            String name,
            String parentBone,
            BoneRole role,
            Material blockMaterial,
            Material itemMaterial,
            Integer customModelData,
            int rgbTint,
            float[] from,
            float[] to,
            float[] pivot,
            float[] rotationEulerDeg,
            boolean dyeable,
            boolean emissive,
            String textContent
    ) {
        this(id, name, parentBone, role, blockMaterial, itemMaterial, customModelData, rgbTint,
                from, to, pivot, rotationEulerDeg, dyeable, emissive, textContent, null);
    }

    public DisplayCubeSpec {
        if (from == null || from.length != 3) {
            from = new float[]{0f, 0f, 0f};
        }
        if (to == null || to.length != 3) {
            to = new float[]{0.25f, 0.25f, 0.25f};
        }
        if (pivot == null || pivot.length != 3) {
            pivot = new float[]{0f, 0f, 0f};
        }
        if (rotationEulerDeg == null || rotationEulerDeg.length != 3) {
            rotationEulerDeg = new float[]{0f, 0f, 0f};
        }
        if (blockMaterial == null) {
            blockMaterial = Material.IRON_BLOCK;
        }
    }

    public float widthX() {
        return Math.max(0.0125f, Math.abs(to[0] - from[0]));
    }

    public float heightY() {
        return Math.max(0.0125f, Math.abs(to[1] - from[1]));
    }

    public float depthZ() {
        return Math.max(0.0125f, Math.abs(to[2] - from[2]));
    }

    public float minX() {
        return Math.min(from[0], to[0]);
    }

    public float minY() {
        return Math.min(from[1], to[1]);
    }

    public float minZ() {
        return Math.min(from[2], to[2]);
    }
}
