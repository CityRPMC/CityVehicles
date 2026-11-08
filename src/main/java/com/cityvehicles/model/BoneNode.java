package com.cityvehicles.model;

import java.util.List;

/**
 * A skeletal bone node in a hierarchical vehicle rig (e.g. from .bbmodel outliner or compound groups).
 * Pivot is in block coordinates (1/16th of Blockbench units).
 */
public record BoneNode(
        String name,
        String parentName,
        BoneRole role,
        float[] pivot,
        float[] rotationEulerDeg,
        List<String> childBones,
        List<DisplayCubeSpec> cubes
) {
    public BoneNode {
        if (pivot == null || pivot.length != 3) {
            pivot = new float[]{0f, 0f, 0f};
        }
        if (rotationEulerDeg == null || rotationEulerDeg.length != 3) {
            rotationEulerDeg = new float[]{0f, 0f, 0f};
        }
        childBones = childBones == null ? List.of() : List.copyOf(childBones);
        cubes = cubes == null ? List.of() : List.copyOf(cubes);
    }
}
