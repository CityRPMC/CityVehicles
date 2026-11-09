package com.cityvehicles.model;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;

import java.util.List;

/**
 * Describes how a vehicle template is drawn in the world.
 *
 * <ul>
 *   <li>{@link ItemParts} — one {@code ItemDisplay} per part showing a resource-pack item model
 *       (VehiclesPlus skins via CustomModelData, or any {@code item_model} key).</li>
 *   <li>{@link ModelEngine} — a ModelEngine blueprint (bones + animations) rendered by ModelEngine itself.</li>
 * </ul>
 * Templates without a visual spec fall back to the legacy block-display cube rig.
 */
public sealed interface VisualSpec permits VisualSpec.ItemParts, VisualSpec.ModelEngine {

    /**
     * A single pack-rendered part. Offsets are vehicle-local blocks (x = right, y = up, z = forward).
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
            float yawOffsetDeg
    ) {
        public ItemPart {
            if (material == null) {
                material = Material.LEATHER_BOOTS;
            }
            if (role == null) {
                role = BoneRole.CHASSIS;
            }
        }
    }

    record ItemParts(List<ItemPart> parts) implements VisualSpec {
        public ItemParts {
            parts = parts == null ? List.of() : List.copyOf(parts);
        }
    }

    /**
     * A ModelEngine blueprint. Animation names may be {@code null} when the model does not provide them.
     *
     * @param driveAnimation       looping animation whose speed follows vehicle speed (e.g. wheel spin)
     * @param idleAnimation        looping animation played while the engine runs and the vehicle is stationary
     * @param doorOpenAnimation    played when a passenger enters
     * @param doorCloseAnimation   played when a passenger leaves
     * @param steeringBones        bones rotated around Y by the steering angle (front wheels, steering wheel)
     * @param paintBones           bones tinted when the vehicle is painted (empty = auto-detect body bones)
     * @param driveSpeedPerKmh     animation speed multiplier per km/h for {@code driveAnimation}
     */
    record ModelEngine(
            String modelId,
            String driveAnimation,
            String idleAnimation,
            String doorOpenAnimation,
            String doorCloseAnimation,
            List<String> steeringBones,
            List<String> paintBones,
            double driveSpeedPerKmh
    ) implements VisualSpec {
        public ModelEngine {
            steeringBones = steeringBones == null ? List.of() : List.copyOf(steeringBones);
            paintBones = paintBones == null ? List.of() : List.copyOf(paintBones);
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
                double driveSpeedPerKmh
        ) {
            this(modelId, driveAnimation, idleAnimation, doorOpenAnimation, doorCloseAnimation, steeringBones, List.of(), driveSpeedPerKmh);
        }
    }
}
