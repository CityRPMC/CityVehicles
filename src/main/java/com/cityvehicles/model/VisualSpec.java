package com.cityvehicles.model;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;

import java.util.List;

/**
 * Describes how a vehicle template is rendered in the world:
 * <ul>
 *   <li>{@link ItemParts} — one {@code ItemDisplay} per part riding an invisible carrier entity
 *       (supports Nexo/VehiclesPlus {@code skin}, {@code bikeskin}, {@code wheel}, {@code rotor}, and {@code turret} parts).</li>
 *   <li>{@link ModelEngine} — a ModelEngine ({@code MEG}) {@code .bbmodel} blueprint with skeletal animations,
 *       steering bones, optional seat bones, and live bone tinting.</li>
 * </ul>
 */
public sealed interface VisualSpec permits VisualSpec.ItemParts, VisualSpec.ModelEngine {

    /**
     * A single pack-rendered part. Offsets are vehicle-local blocks ({@code x} = right, {@code y} = up, {@code z} = forward).
     * When {@code nativeTransform} is {@code true}, renders with {@code ItemDisplayTransform.NONE}, direct meter offsets
     * (no VehiclesPlus {@code vpSkinHeight}/{@code vpSkinYawOffset}), explicit {@code scale}, and optional {@code tintableItemModel}.
     */
    record ItemPart(
            String id,
            BoneRole role,
            Material material,
            Integer customModelData,
            NamespacedKey itemModel,
            float offsetX,
            float offsetY,
            float offsetZ,
            float yawOffsetDeg,
            boolean paintable,
            String turretId,
            float explosionPower,
            Material ammoMaterial,
            float scale,
            boolean nativeTransform,
            NamespacedKey tintableItemModel
    ) {
        public ItemPart {
            if (material == null) {
                material = Material.LEATHER_BOOTS;
            }
            if (role == null) {
                role = BoneRole.CHASSIS;
            }
            if (scale < 0f) {
                scale = 0f;
            }
        }

        public ItemPart(
                String id,
                BoneRole role,
                Material material,
                Integer customModelData,
                NamespacedKey itemModel,
                float offsetX,
                float offsetY,
                float offsetZ,
                float yawOffsetDeg,
                boolean paintable,
                String turretId,
                float explosionPower,
                Material ammoMaterial
        ) {
            this(id, role, material, customModelData, itemModel, offsetX, offsetY, offsetZ, yawOffsetDeg,
                    paintable, turretId, explosionPower, ammoMaterial, 0f, false, null);
        }

        public ItemPart(
                String id,
                BoneRole role,
                Material material,
                Integer customModelData,
                NamespacedKey itemModel,
                float offsetX,
                float offsetY,
                float offsetZ,
                float yawOffsetDeg
        ) {
            this(id, role, material, customModelData, itemModel, offsetX, offsetY, offsetZ, yawOffsetDeg,
                    role == BoneRole.CHASSIS, null, 0f, null, 0f, false, null);
        }
    }

    record ItemParts(List<ItemPart> parts) implements VisualSpec {
        public ItemParts {
            parts = parts == null ? List.of() : List.copyOf(parts);
        }
    }

    /**
     * A ModelEngine ({@code MEG}) blueprint configuration.
     *
     * @param modelId            blueprint id in {@code plugins/ModelEngine/blueprints/}
     * @param driveAnimation     looping animation whose speed follows vehicle speed (e.g. wheel spin)
     * @param idleAnimation      looping animation played while the engine runs and the vehicle is stationary
     * @param doorOpenAnimation  played when a passenger enters
     * @param doorCloseAnimation played when a passenger leaves
     * @param steeringBones      bones rotated around Y by the steering angle (front wheels, steering wheel)
     * @param paintBones         bones tinted when the vehicle is painted (empty = auto-detect body bones)
     * @param headlightBones     optional bones whose emissive brightness toggles with headlights
     * @param driveSpeedPerKmh   animation speed multiplier per km/h for {@code driveAnimation}
     */
    record ModelEngine(
            String modelId,
            String driveAnimation,
            String idleAnimation,
            String doorOpenAnimation,
            String doorCloseAnimation,
            List<String> steeringBones,
            List<String> paintBones,
            List<String> headlightBones,
            double driveSpeedPerKmh
    ) implements VisualSpec {
        public ModelEngine {
            steeringBones = steeringBones == null ? List.of() : List.copyOf(steeringBones);
            paintBones = paintBones == null ? List.of() : List.copyOf(paintBones);
            headlightBones = headlightBones == null ? List.of() : List.copyOf(headlightBones);
            if (driveSpeedPerKmh <= 0) {
                driveSpeedPerKmh = 0.05;
            }
        }

        public ModelEngine(
                String modelId,
                String driveAnimation,
                String idleAnimation,
                String doorOpenAnimation,
                String doorCloseAnimation,
                List<String> steeringBones,
                List<String> paintBones,
                double driveSpeedPerKmh
        ) {
            this(modelId, driveAnimation, idleAnimation, doorOpenAnimation, doorCloseAnimation,
                    steeringBones, paintBones, List.of(), driveSpeedPerKmh);
        }
    }
}
