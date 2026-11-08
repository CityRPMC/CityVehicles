package com.cityvehicles.model;

import org.bukkit.Material;

import java.util.List;
import java.util.Map;

/**
 * Immutable vehicle blueprint compiled from a Blockbench (.bbmodel) rig, VehiclesPlus (.hjson) config,
 * InfiniteVehicles (.yml) compound model, or the in-game / Web 3D Workshop Builder.
 */
public record VehicleTemplate(
        String id,
        String displayName,
        VehicleCategory category,
        SourceFormat sourceFormat,
        VehicleStatSpec stats,
        Map<String, BoneNode> bones,
        List<DisplayCubeSpec> cubes,
        List<SeatSpec> seats,
        Map<String, BoneAnimation> animations,
        List<Integer> showroomColors,
        double buyPrice,
        String buyPermission,
        String drivePermission,
        int trunkRows,
        Material legacySkinMaterial,
        Integer legacyCustomModelData,
        VisualSpec visual
) {
    /**
     * Constructor for templates rendered with the legacy block-display cube rig (no pack visual).
     */
    public VehicleTemplate(
            String id, String displayName, VehicleCategory category, SourceFormat sourceFormat,
            VehicleStatSpec stats, Map<String, BoneNode> bones, List<DisplayCubeSpec> cubes,
            List<SeatSpec> seats, Map<String, BoneAnimation> animations, List<Integer> showroomColors,
            double buyPrice, String buyPermission, String drivePermission, int trunkRows,
            Material legacySkinMaterial, Integer legacyCustomModelData
    ) {
        this(id, displayName, category, sourceFormat, stats, bones, cubes, seats, animations, showroomColors,
                buyPrice, buyPermission, drivePermission, trunkRows, legacySkinMaterial, legacyCustomModelData, null);
    }

    public VehicleTemplate withVisual(VisualSpec newVisual) {
        return new VehicleTemplate(id, displayName, category, sourceFormat, stats, bones, cubes, seats, animations,
                showroomColors, buyPrice, buyPermission, drivePermission, trunkRows, legacySkinMaterial,
                legacyCustomModelData, newVisual);
    }

    public enum SourceFormat {
        BBMODEL_ZERO_PACK,
        VEHICLES_PLUS_HJSON,
        INFINITE_VEHICLES_YML,
        MT_VEHICLES_YML,
        WORKSHOP_VOXEL_BLUEPRINT
    }

    public VehicleTemplate {
        bones = bones == null ? Map.of() : Map.copyOf(bones);
        cubes = cubes == null ? List.of() : List.copyOf(cubes);
        seats = seats == null ? List.of() : List.copyOf(seats);
        animations = animations == null ? Map.of() : Map.copyOf(animations);
        showroomColors = showroomColors == null || showroomColors.isEmpty()
                ? List.of(0xD32F2F, 0x1976D2, 0x388E3C, 0xFBC02D, 0x212121, 0xF5F5F5)
                : List.copyOf(showroomColors);
        if (trunkRows < 0 || trunkRows > 6) {
            trunkRows = 3;
        }
    }

    public SeatSpec driverSeat() {
        for (SeatSpec seat : seats) {
            if (seat.driver()) {
                return seat;
            }
        }
        return seats.isEmpty()
                ? new SeatSpec("p_driver", 0, true, 0.0, 0.35, 0.0, 0f, "p_driver")
                : seats.getFirst();
    }
}
