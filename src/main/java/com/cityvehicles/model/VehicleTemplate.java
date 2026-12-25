package com.cityvehicles.model;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;

import java.util.List;
import java.util.Locale;

/**
 * Immutable vehicle blueprint loaded from a VehiclesPlus {@code .hjson} configuration
 * (supporting both Nexo/pack {@link VisualSpec.ItemParts} and {@link VisualSpec.ModelEngine} blueprints).
 */
public record VehicleTemplate(
        String id,
        String displayName,
        VehicleCategory category,
        VehicleStatSpec stats,
        List<SeatSpec> seats,
        List<Integer> showroomColors,
        double buyPrice,
        boolean sitWithoutRidePermission,
        int trunkSlots,
        Material iconMaterial,
        Integer iconCustomModelData,
        VehicleSoundSpec sounds,
        VisualSpec visual,
        NamespacedKey iconItemModel,
        String requiredRoleGroup,
        FlatbedSpec flatbed
) {
    /** Local-space flatbed deck geometry for winch-on-deck car carriers (e.g. {@code cv_tow_truck}). */
    public record FlatbedSpec(double deckY, double deckZ, double rampEndZ, double maxVehicleLength) {
        /** Computes interpolated local (y, z, pitchDeg) along the winch path for {@code progress} in [0, 1]. */
        public double[] interpolateWinch(double progress) {
            double p = Math.max(0.0, Math.min(1.0, progress));
            double z = rampEndZ + (deckZ - rampEndZ) * p;
            double y = deckY * Math.min(1.0, p / 0.72);
            double pitch = (p > 0.02 && p < 0.72) ? -14.0 : 0.0;
            return new double[]{y, z, pitch};
        }
    }

    public VehicleTemplate {
        seats = seats == null ? List.of() : List.copyOf(seats);
        showroomColors = showroomColors == null || showroomColors.isEmpty()
                ? List.of(0xD32F2F, 0x1976D2, 0x388E3C, 0xFBC02D, 0x212121, 0xF5F5F5)
                : List.copyOf(showroomColors);
        if (trunkSlots < 0) trunkSlots = 0;
        if (trunkSlots > 54) trunkSlots = 54;
        if (trunkSlots > 0 && trunkSlots % 9 != 0) {
            trunkSlots = Math.min(54, ((trunkSlots + 8) / 9) * 9);
        }
        if (iconMaterial == null) {
            iconMaterial = Material.LEATHER_BOOTS;
        }
        if (sounds == null) {
            sounds = VehicleSoundSpec.defaults();
        }
        if (requiredRoleGroup != null) {
            String trimmed = requiredRoleGroup.trim().toLowerCase(Locale.ROOT);
            requiredRoleGroup = trimmed.isEmpty() ? null : trimmed;
        }
    }

    public VehicleTemplate(
            String id,
            String displayName,
            VehicleCategory category,
            VehicleStatSpec stats,
            List<SeatSpec> seats,
            List<Integer> showroomColors,
            double buyPrice,
            boolean sitWithoutRidePermission,
            int trunkSlots,
            Material iconMaterial,
            Integer iconCustomModelData,
            VehicleSoundSpec sounds,
            VisualSpec visual,
            NamespacedKey iconItemModel,
            String requiredRoleGroup
    ) {
        this(id, displayName, category, stats, seats, showroomColors, buyPrice, sitWithoutRidePermission,
                trunkSlots, iconMaterial, iconCustomModelData, sounds, visual, iconItemModel, requiredRoleGroup, null);
    }

    public VehicleTemplate(
            String id,
            String displayName,
            VehicleCategory category,
            VehicleStatSpec stats,
            List<SeatSpec> seats,
            List<Integer> showroomColors,
            double buyPrice,
            boolean sitWithoutRidePermission,
            int trunkSlots,
            Material iconMaterial,
            Integer iconCustomModelData,
            VehicleSoundSpec sounds,
            VisualSpec visual
    ) {
        this(id, displayName, category, stats, seats, showroomColors, buyPrice, sitWithoutRidePermission,
                trunkSlots, iconMaterial, iconCustomModelData, sounds, visual, null, null, null);
    }

    public boolean isFlatbedCarrier() {
        return flatbed != null;
    }

    /** True when the template uses native ItemDisplayTransform.NONE rigs (direct meter seat offsets). */
    public boolean isNativeRig() {
        if (visual instanceof VisualSpec.ItemParts ip) {
            for (VisualSpec.ItemPart part : ip.parts()) {
                if (part.nativeTransform()) {
                    return true;
                }
            }
        }
        return false;
    }

    public boolean hasTrunk() {
        return trunkSlots > 0;
    }

    /** True for pedal-powered bicycles (no fuel, no engine, no radio, no exhaust). */
    public boolean isHumanPowered() {
        String ft = stats != null ? stats.fuelTypeId() : null;
        return "cv_bicycle".equalsIgnoreCase(id)
                || (ft != null && "NONE".equalsIgnoreCase(ft))
                || (stats != null && stats.fuelConsumptionRate() <= 0.0);
    }

    /** True for battery-electric vehicles such as the Cyber Duck or BAD Dumpy (no exhaust, battery HUD icon). */
    public boolean isElectric() {
        String ft = stats != null ? stats.fuelTypeId() : null;
        return "cv_cybertruck".equalsIgnoreCase(id)
                || (ft != null && "ELECTRIC".equalsIgnoreCase(ft));
    }

    /** True ONLY for emergency service vehicles (police, fire, EMS/hospital). */
    public boolean isEmergencyVehicle() {
        return "police".equals(requiredRoleGroup)
                || "fire".equals(requiredRoleGroup)
                || "hospital".equals(requiredRoleGroup);
    }

    public boolean hasEngine() {
        return !isHumanPowered();
    }

    public boolean hasRadio() {
        return !isHumanPowered();
    }

    public SeatSpec driverSeat() {
        for (SeatSpec seat : seats) {
            if (seat.driver()) {
                return seat;
            }
        }
        return seats.isEmpty()
                ? new SeatSpec("p_driver", 0, true, 0.0, -1.0, 0.0, 0f)
                : seats.getFirst();
    }

    /**
     * Strips legacy Minecraft {@code &a} / {@code §a} color codes from VehiclesPlus display names
     * so they format cleanly inside Adventure / MiniMessage UI components.
     */
    public static String cleanDisplayName(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String stripped = raw.replaceAll("(?i)[&§][0-9A-FK-ORX]", "").trim();
        return stripped.isEmpty() ? fallback : stripped;
    }
}
