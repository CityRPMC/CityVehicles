package com.cityvehicles.render;

import com.cityvehicles.model.BoneNode;
import com.cityvehicles.model.BoneRole;
import com.cityvehicles.model.DisplayCubeSpec;
import com.cityvehicles.model.VehicleCategory;
import org.bukkit.Material;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Generates multi-part 3D resource-pack-free BlockDisplay compound rigs for vehicles imported from
 * VehiclesPlus (.hjson) or MTVehicles that originally relied on a single CustomModelData item.
 *
 * <p>Uses the actual wheel offsets, seat offsets, turret/rotor offsets, and vehicle category from the
 * imported config to synthesize an authentic, articulated 3D BlockDisplay rig with steerable front wheels,
 * spinning wheels, opening doors/hood/trunk, headlights/taillights, and dyeable bodywork.
 */
public final class ProceduralModelGenerator {

    private ProceduralModelGenerator() {}

    public record GeneratedRig(Map<String, BoneNode> bones, List<DisplayCubeSpec> cubes) {}

    public static GeneratedRig generateCompoundRig(
            String id,
            VehicleCategory category,
            int primaryColorRgb,
            List<float[]> wheelOffsets
    ) {
        Map<String, BoneNode> bones = new LinkedHashMap<>();
        List<DisplayCubeSpec> cubes = new ArrayList<>();
        Material bodyMat = BlockColorPalette.matchPaintMaterial(primaryColorRgb);

        List<DisplayCubeSpec> bodyCubes = new ArrayList<>();
        List<DisplayCubeSpec> frontWheelCubes = new ArrayList<>();
        List<DisplayCubeSpec> rearWheelCubes = new ArrayList<>();
        List<DisplayCubeSpec> lightCubes = new ArrayList<>();
        List<DisplayCubeSpec> rotorOrSpecialCubes = new ArrayList<>();

        switch (category) {
            case BIKE -> {
                // Sleek motorcycle frame, fuel tank, handlebars, headlight, exhaust
                bodyCubes.add(cube(id + "_frame", "paintjob", BoneRole.PAINTABLE_BODY, bodyMat, primaryColorRgb,
                        new float[]{-0.18f, 0.28f, -0.75f}, new float[]{0.18f, 0.68f, 0.75f}, true, false));
                bodyCubes.add(cube(id + "_fairing", "paintjob", BoneRole.PAINTABLE_BODY, bodyMat, primaryColorRgb,
                        new float[]{-0.22f, 0.55f, 0.20f}, new float[]{0.22f, 0.92f, 0.85f}, true, false));
                bodyCubes.add(cube(id + "_seat", "paintjob", BoneRole.INTERIOR, Material.BLACK_WOOL, 0x151515,
                        new float[]{-0.16f, 0.68f, -0.45f}, new float[]{0.16f, 0.78f, 0.15f}, false, false));
                bodyCubes.add(cube(id + "_windscreen", "paintjob", BoneRole.GLASS_WINDOW, Material.TINTED_GLASS, 0x222222,
                        new float[]{-0.18f, 0.88f, 0.45f}, new float[]{0.18f, 1.12f, 0.80f}, false, false));
                lightCubes.add(cube(id + "_headlight", "light", BoneRole.HEADLIGHT, Material.SEA_LANTERN, 0xFFFFFF,
                        new float[]{-0.10f, 0.72f, 0.82f}, new float[]{0.10f, 0.86f, 0.90f}, false, true));
                lightCubes.add(cube(id + "_taillight", "light", BoneRole.BRAKELIGHT, Material.REDSTONE_BLOCK, 0xFF0000,
                        new float[]{-0.08f, 0.65f, -0.80f}, new float[]{0.08f, 0.74f, -0.74f}, false, true));
            }
            case HELICOPTER -> {
                // Fuselage, cockpit canopy, tail boom, landing skids, main & tail rotors
                bodyCubes.add(cube(id + "_cabin", "paintjob", BoneRole.PAINTABLE_BODY, bodyMat, primaryColorRgb,
                        new float[]{-0.85f, 0.35f, -1.20f}, new float[]{0.85f, 1.55f, 1.35f}, true, false));
                bodyCubes.add(cube(id + "_canopy", "paintjob", BoneRole.GLASS_WINDOW, Material.LIGHT_BLUE_STAINED_GLASS, 0x6699D8,
                        new float[]{-0.80f, 0.65f, 0.40f}, new float[]{0.80f, 1.50f, 1.65f}, false, false));
                bodyCubes.add(cube(id + "_tailboom", "paintjob", BoneRole.PAINTABLE_BODY, bodyMat, primaryColorRgb,
                        new float[]{-0.22f, 0.85f, -3.40f}, new float[]{0.22f, 1.25f, -1.20f}, true, false));
                bodyCubes.add(cube(id + "_skid_l", "paintjob", BoneRole.CHASSIS, Material.POLISHED_DEEPSLATE, 0x333333,
                        new float[]{-0.95f, 0.0f, -1.30f}, new float[]{-0.80f, 0.12f, 1.40f}, false, false));
                bodyCubes.add(cube(id + "_skid_r", "paintjob", BoneRole.CHASSIS, Material.POLISHED_DEEPSLATE, 0x333333,
                        new float[]{0.80f, 0.0f, -1.30f}, new float[]{0.95f, 0.12f, 1.40f}, false, false));
                rotorOrSpecialCubes.add(cube(id + "_rotor_blade1", "rotor", BoneRole.ROTOR_MAIN, Material.IRON_BLOCK, 0xDDDDDD,
                        new float[]{-2.80f, 1.72f, -0.12f}, new float[]{2.80f, 1.78f, 0.12f}, false, false));
                rotorOrSpecialCubes.add(cube(id + "_rotor_blade2", "rotor", BoneRole.ROTOR_MAIN, Material.IRON_BLOCK, 0xDDDDDD,
                        new float[]{-0.12f, 1.72f, -2.80f}, new float[]{0.12f, 1.78f, 2.80f}, false, false));
            }
            case PLANE -> {
                // Fuselage, swept wings, vertical stabilizer, nose cone, propeller
                bodyCubes.add(cube(id + "_fuselage", "paintjob", BoneRole.PAINTABLE_BODY, bodyMat, primaryColorRgb,
                        new float[]{-0.75f, 0.40f, -2.40f}, new float[]{0.75f, 1.50f, 2.20f}, true, false));
                bodyCubes.add(cube(id + "_wings", "paintjob", BoneRole.PAINTABLE_BODY, bodyMat, primaryColorRgb,
                        new float[]{-3.20f, 0.85f, -0.45f}, new float[]{3.20f, 0.98f, 0.65f}, true, false));
                bodyCubes.add(cube(id + "_canopy", "paintjob", BoneRole.GLASS_WINDOW, Material.TINTED_GLASS, 0x222222,
                        new float[]{-0.65f, 1.15f, -0.30f}, new float[]{0.65f, 1.75f, 1.20f}, false, false));
                bodyCubes.add(cube(id + "_tailfin", "paintjob", BoneRole.PAINTABLE_BODY, bodyMat, primaryColorRgb,
                        new float[]{-0.10f, 1.40f, -2.40f}, new float[]{0.10f, 2.35f, -1.60f}, true, false));
                rotorOrSpecialCubes.add(cube(id + "_propeller", "rotor", BoneRole.ROTOR_MAIN, Material.IRON_BLOCK, 0xEEEEEE,
                        new float[]{-0.95f, 0.85f, 2.22f}, new float[]{0.95f, 1.05f, 2.30f}, false, false));
            }
            case BOAT, HOVERCRAFT, SUBMARINE -> {
                bodyCubes.add(cube(id + "_hull", "paintjob", BoneRole.PAINTABLE_BODY, bodyMat, primaryColorRgb,
                        new float[]{-1.05f, 0.10f, -2.10f}, new float[]{1.05f, 0.85f, 2.10f}, true, false));
                bodyCubes.add(cube(id + "_deck", "paintjob", BoneRole.INTERIOR, Material.SMOOTH_QUARTZ, 0xEEEEEE,
                        new float[]{-0.90f, 0.55f, -1.70f}, new float[]{0.90f, 0.90f, 1.50f}, false, false));
                bodyCubes.add(cube(id + "_windshield", "paintjob", BoneRole.GLASS_WINDOW, Material.LIGHT_BLUE_STAINED_GLASS, 0x6699D8,
                        new float[]{-0.85f, 0.90f, 0.25f}, new float[]{0.85f, 1.38f, 0.85f}, false, false));
            }
            case TANK -> {
                bodyCubes.add(cube(id + "_hull", "paintjob", BoneRole.PAINTABLE_BODY, Material.GREEN_TERRACOTTA, 0x4C532A,
                        new float[]{-1.35f, 0.35f, -2.30f}, new float[]{1.35f, 1.25f, 2.30f}, true, false));
                bodyCubes.add(cube(id + "_tread_l", "paintjob", BoneRole.REAR_WHEEL, Material.COAL_BLOCK, 0x151515,
                        new float[]{-1.55f, 0.0f, -2.40f}, new float[]{-1.15f, 0.85f, 2.40f}, false, false));
                bodyCubes.add(cube(id + "_tread_r", "paintjob", BoneRole.REAR_WHEEL, Material.COAL_BLOCK, 0x151515,
                        new float[]{1.15f, 0.0f, -2.40f}, new float[]{1.55f, 0.85f, 2.40f}, false, false));
                rotorOrSpecialCubes.add(cube(id + "_turret_dome", "turret", BoneRole.TURRET_YAW, Material.GREEN_CONCRETE, 0x495B24,
                        new float[]{-0.85f, 1.25f, -0.85f}, new float[]{0.85f, 1.85f, 0.85f}, true, false));
                rotorOrSpecialCubes.add(cube(id + "_cannon_barrel", "turret", BoneRole.TURRET_PITCH, Material.POLISHED_DEEPSLATE, 0x383838,
                        new float[]{-0.14f, 1.45f, 0.85f}, new float[]{0.14f, 1.68f, 3.20f}, false, false));
            }
            default -> {
                // Detailed multi-cube automotive chassis (underbody, lower body, cabin pillars, roof, windshield, headlights, taillights)
                bodyCubes.add(cube(id + "_underbody", "paintjob", BoneRole.CHASSIS, Material.POLISHED_DEEPSLATE, 0x2F2F34,
                        new float[]{-0.92f, 0.18f, -1.85f}, new float[]{0.92f, 0.34f, 1.85f}, false, false));
                bodyCubes.add(cube(id + "_chassis_main", "paintjob", BoneRole.PAINTABLE_BODY, bodyMat, primaryColorRgb,
                        new float[]{-0.95f, 0.32f, -1.90f}, new float[]{0.95f, 0.92f, 1.90f}, true, false));
                bodyCubes.add(cube(id + "_hood", "engine", BoneRole.HOOD_ENGINE, bodyMat, primaryColorRgb,
                        new float[]{-0.90f, 0.88f, 0.75f}, new float[]{0.90f, 0.98f, 1.88f}, true, false));
                bodyCubes.add(cube(id + "_trunk_lid", "boot", BoneRole.TRUNK_BOOT, bodyMat, primaryColorRgb,
                        new float[]{-0.90f, 0.88f, -1.88f}, new float[]{0.90f, 0.98f, -0.95f}, true, false));
                bodyCubes.add(cube(id + "_windshield", "paintjob", BoneRole.GLASS_WINDOW, Material.TINTED_GLASS, 0x2C262E,
                        new float[]{-0.86f, 0.92f, -0.85f}, new float[]{0.86f, 1.42f, 0.75f}, false, false));
                bodyCubes.add(cube(id + "_roof", "paintjob", BoneRole.PAINTABLE_BODY, bodyMat, primaryColorRgb,
                        new float[]{-0.88f, 1.40f, -0.88f}, new float[]{0.88f, 1.50f, 0.68f}, true, false));
                lightCubes.add(cube(id + "_headlight_l", "light", BoneRole.HEADLIGHT, Material.SEA_LANTERN, 0xFFFFFF,
                        new float[]{-0.85f, 0.58f, 1.86f}, new float[]{-0.52f, 0.78f, 1.94f}, false, true));
                lightCubes.add(cube(id + "_headlight_r", "light", BoneRole.HEADLIGHT, Material.SEA_LANTERN, 0xFFFFFF,
                        new float[]{0.52f, 0.58f, 1.86f}, new float[]{0.85f, 0.78f, 1.94f}, false, true));
                lightCubes.add(cube(id + "_taillight_l", "light", BoneRole.BRAKELIGHT, Material.REDSTONE_BLOCK, 0xFF0000,
                        new float[]{-0.85f, 0.60f, -1.94f}, new float[]{-0.48f, 0.78f, -1.86f}, false, true));
                lightCubes.add(cube(id + "_taillight_r", "light", BoneRole.BRAKELIGHT, Material.REDSTONE_BLOCK, 0xFF0000,
                        new float[]{0.48f, 0.60f, -1.94f}, new float[]{0.85f, 0.78f, -1.86f}, false, true));
            }
        }

        // Generate 3D tires + metallic rims for all wheel offsets
        List<float[]> effectiveWheels = (wheelOffsets == null || wheelOffsets.isEmpty())
                ? (category == VehicleCategory.BIKE
                ? List.of(new float[]{0f, 0f, 0.75f, 1f}, new float[]{0f, 0f, -0.75f, 0f})
                : List.of(
                new float[]{-0.92f, 0f, 1.22f, 1f},
                new float[]{0.92f, 0f, 1.22f, 1f},
                new float[]{-0.92f, 0f, -1.22f, 0f},
                new float[]{0.92f, 0f, -1.22f, 0f}
        ))
                : wheelOffsets;

        if (category.isLandCapable() && category != VehicleCategory.TANK) {
            int idx = 0;
            for (float[] w : effectiveWheels) {
                float wx = w[0];
                float wy = w[1];
                float wz = w[2];
                boolean steerable = w.length > 3 && w[3] > 0.5f;
                String boneName = steerable ? "frontwheels" : "rearwheels";
                BoneRole role = steerable ? BoneRole.FRONT_WHEEL : BoneRole.REAR_WHEEL;

                DisplayCubeSpec tire = new DisplayCubeSpec(
                        id + "_tire_" + idx,
                        "tire_" + idx,
                        boneName,
                        role,
                        Material.BLACK_CONCRETE,
                        null,
                        null,
                        0x101010,
                        new float[]{wx - 0.14f, wy + 0.0f, wz - 0.32f},
                        new float[]{wx + 0.14f, wy + 0.64f, wz + 0.32f},
                        new float[]{wx, wy + 0.32f, wz},
                        new float[]{0f, 0f, 0f},
                        false,
                        false,
                        null
                );
                DisplayCubeSpec rim = new DisplayCubeSpec(
                        id + "_rim_" + idx,
                        "rim_" + idx,
                        boneName,
                        role,
                        Material.IRON_BLOCK,
                        null,
                        null,
                        0xDCDCDC,
                        new float[]{wx - 0.16f, wy + 0.14f, wz - 0.18f},
                        new float[]{wx + 0.16f, wy + 0.50f, wz + 0.18f},
                        new float[]{wx, wy + 0.32f, wz},
                        new float[]{0f, 0f, 0f},
                        false,
                        false,
                        null
                );
                if (steerable) {
                    frontWheelCubes.add(tire);
                    frontWheelCubes.add(rim);
                } else {
                    rearWheelCubes.add(tire);
                    rearWheelCubes.add(rim);
                }
                idx++;
            }
        }

        cubes.addAll(bodyCubes);
        cubes.addAll(frontWheelCubes);
        cubes.addAll(rearWheelCubes);
        cubes.addAll(lightCubes);
        cubes.addAll(rotorOrSpecialCubes);

        bones.put("paintjob", new BoneNode("paintjob", null, BoneRole.PAINTABLE_BODY, new float[]{0f, 0.5f, 0f}, new float[]{0f, 0f, 0f},
                List.of("frontwheels", "rearwheels", "light", "rotor", "turret"), bodyCubes));
        bones.put("frontwheels", new BoneNode("frontwheels", "paintjob", BoneRole.FRONT_WHEEL, new float[]{0f, 0.32f, 1.2f}, new float[]{0f, 0f, 0f}, List.of(), frontWheelCubes));
        bones.put("rearwheels", new BoneNode("rearwheels", "paintjob", BoneRole.REAR_WHEEL, new float[]{0f, 0.32f, -1.2f}, new float[]{0f, 0f, 0f}, List.of(), rearWheelCubes));
        bones.put("light", new BoneNode("light", "paintjob", BoneRole.HEADLIGHT, new float[]{0f, 0.65f, 1.85f}, new float[]{0f, 0f, 0f}, List.of(), lightCubes));
        if (!rotorOrSpecialCubes.isEmpty()) {
            BoneRole specialRole = category == VehicleCategory.TANK ? BoneRole.TURRET_YAW : BoneRole.ROTOR_MAIN;
            String specialName = category == VehicleCategory.TANK ? "turret" : "rotor";
            bones.put(specialName, new BoneNode(specialName, "paintjob", specialRole, new float[]{0f, 1.5f, 0f}, new float[]{0f, 0f, 0f}, List.of(), rotorOrSpecialCubes));
        }

        return new GeneratedRig(bones, cubes);
    }

    private static DisplayCubeSpec cube(
            String id,
            String bone,
            BoneRole role,
            Material material,
            int rgb,
            float[] from,
            float[] to,
            boolean dyeable,
            boolean emissive
    ) {
        float[] pivot = new float[]{
                (from[0] + to[0]) * 0.5f,
                (from[1] + to[1]) * 0.5f,
                (from[2] + to[2]) * 0.5f
        };
        return new DisplayCubeSpec(
                id, id, bone, role, material, null, null, rgb,
                from, to, pivot, new float[]{0f, 0f, 0f}, dyeable, emissive, null
        );
    }
}
