package com.cityvehicles.render;

import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.BoneAnimation;
import com.cityvehicles.model.BoneNode;
import com.cityvehicles.model.BoneRole;
import com.cityvehicles.model.DisplayCubeSpec;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleTemplate;
import io.papermc.paper.entity.TeleportFlag;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.inventory.meta.components.CustomModelDataComponent;
import org.bukkit.util.Transformation;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * High-performance 3D Display Entity renderer.
 *
 * <p>Spawns and updates hierarchical {@link BlockDisplay}, {@link ItemDisplay}, {@link TextDisplay},
 * {@link Interaction} hitboxes, and seat mounts with JOML {@link Matrix4f} bone transformations
 * and client-side interpolation (`interpolationDuration`, `teleportDuration`).
 * All spawned entities are marked {@code setPersistent(false)} so chunk unloads never orphan ghost entities.
 */
public class VehicleRenderer {

    private final int interpolationTicks;
    private final int teleportDurationTicks;
    private final float viewRange;

    public VehicleRenderer(int interpolationTicks, int teleportDurationTicks, int viewDistanceBlocks) {
        this.interpolationTicks = Math.max(1, interpolationTicks);
        this.teleportDurationTicks = Math.max(1, teleportDurationTicks);
        this.viewRange = Math.max(0.5f, viewDistanceBlocks / 64.0f);
    }

    /**
     * Spawns all transient Display, Seat, and Interaction entities for an {@link ActiveVehicle}.
     */
    public void spawnRenderEntities(ActiveVehicle vehicle) {
        Location baseLoc = vehicle.getLocation();
        World world = baseLoc.getWorld();
        if (world == null) return;

        VehicleTemplate template = vehicle.getTemplate();
        int customPaintRgb = vehicle.getOwnedVehicle().getPaintRgb();
        Material paintMat = customPaintRgb >= 0 ? BlockColorPalette.matchPaintMaterial(customPaintRgb) : null;

        // 1. Spawn root Interaction entity for general raycast / hitbox targeting
        Interaction rootInteraction = world.spawn(baseLoc, Interaction.class, inter -> {
            inter.setPersistent(false);
            inter.setInteractionWidth((float) Math.max(1.5, template.stats().hitboxWidth()));
            inter.setInteractionHeight((float) Math.max(1.4, template.stats().hitboxHeight()));
            inter.setResponsive(true);
        });
        vehicle.setRootInteractionUuid(rootInteraction.getUniqueId());

        // 2. Spawn zone Interaction hitboxes (hood/engine at front, trunk/boot at rear, doors on sides)
        spawnZoneHitbox(vehicle, "hood", 1.1f, 0.9f);
        spawnZoneHitbox(vehicle, "trunk", 1.1f, 0.9f);
        spawnZoneHitbox(vehicle, "door_left", 0.9f, 1.3f);
        spawnZoneHitbox(vehicle, "door_right", 0.9f, 1.3f);

        // 3. Spawn Seat mounts (invisible TextDisplay mounts with client-side teleportDuration interpolation)
        for (SeatSpec seat : template.seats()) {
            Location seatLoc = computeWorldOffset(baseLoc, seat.xOffset(), seat.yOffset(), seat.zOffset());
            seatLoc.setYaw(baseLoc.getYaw() + seat.yawOffset());
            TextDisplay seatMount = world.spawn(seatLoc, TextDisplay.class, disp -> {
                disp.setPersistent(false);
                disp.text(Component.empty());
                disp.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
                disp.setTeleportDuration(teleportDurationTicks);
                disp.setInvulnerable(true);
                disp.setSilent(true);
            });
            vehicle.getSeatMountUuids().put(seat.index(), seatMount.getUniqueId());
        }

        float yawRad = (float) Math.toRadians(-baseLoc.getYaw() + vehicle.getSlipAngleDeg());
        float pitchRad = (float) Math.toRadians(vehicle.getBodyPitchDeg());
        float rollRad = (float) Math.toRadians(vehicle.getBodyRollDeg());
        Quaternionf initialOrientation = new Quaternionf()
                .rotateY(yawRad)
                .rotateX(pitchRad)
                .rotateZ(rollRad);

        Location displayOrigin = baseLoc.clone();
        displayOrigin.setYaw(0f);
        displayOrigin.setPitch(0f);

        // 4. Spawn 3D Display Entities for every cube in the template with their exact initial Transformation pre-set
        for (DisplayCubeSpec cube : template.cubes()) {
            Transformation initialTransform = computeCubeTransformation(vehicle, template, cube, initialOrientation);
            vehicle.getLastCubeTransformations().put(cube.id(), initialTransform);

            if (cube.textContent() != null && !cube.textContent().isBlank()) {
                TextDisplay td = world.spawn(displayOrigin, TextDisplay.class, disp -> {
                    disp.setPersistent(false);
                    disp.text(Component.text(cube.textContent()));
                    disp.setViewRange(viewRange);
                    disp.setInterpolationDuration(0);
                    disp.setTeleportDuration(teleportDurationTicks);
                    disp.setTransformation(initialTransform);
                });
                vehicle.getCubeDisplayUuids().put(cube.id(), td.getUniqueId());
            } else if (cube.itemMaterial() != null) {
                ItemDisplay id = world.spawn(displayOrigin, ItemDisplay.class, disp -> {
                    disp.setPersistent(false);
                    ItemStack stack = new ItemStack(cube.itemMaterial());
                    ItemMeta meta = stack.getItemMeta();
                    if (meta != null) {
                        if (cube.customModelData() != null) {
                            CustomModelDataComponent cmdComp = meta.getCustomModelDataComponent();
                            cmdComp.setFloats(List.of(cube.customModelData().floatValue()));
                            meta.setCustomModelDataComponent(cmdComp);
                        }
                        if (cube.dyeable() && customPaintRgb >= 0 && meta instanceof LeatherArmorMeta leatherMeta) {
                            leatherMeta.setColor(Color.fromRGB(customPaintRgb));
                        }
                        stack.setItemMeta(meta);
                    }
                    disp.setItemStack(stack);
                    disp.setViewRange(viewRange);
                    disp.setInterpolationDuration(0);
                    disp.setTeleportDuration(teleportDurationTicks);
                    disp.setTransformation(initialTransform);
                });
                vehicle.getCubeDisplayUuids().put(cube.id(), id.getUniqueId());
            } else {
                Material effectiveBlock = (cube.dyeable() && paintMat != null) ? paintMat : cube.blockMaterial();
                BlockDisplay bd = world.spawn(displayOrigin, BlockDisplay.class, disp -> {
                    disp.setPersistent(false);
                    BlockData blockData = null;
                    if (paintMat == null && cube.blockDataString() != null && !cube.blockDataString().isBlank()) {
                        try {
                            blockData = Bukkit.createBlockData(cube.blockDataString());
                        } catch (IllegalArgumentException ignored) {
                        }
                    }
                    if (blockData == null) {
                        blockData = effectiveBlock.createBlockData();
                    }
                    disp.setBlock(blockData);
                    disp.setViewRange(viewRange);
                    disp.setInterpolationDuration(0);
                    disp.setTeleportDuration(teleportDurationTicks);
                    disp.setTransformation(initialTransform);
                    if (cube.emissive() && vehicle.getOwnedVehicle().isLightsEnabled()) {
                        disp.setBrightness(new Display.Brightness(15, 15));
                    }
                });
                vehicle.getCubeDisplayUuids().put(cube.id(), bd.getUniqueId());
            }
        }

        // Position zone hitboxes at initial offsets
        double halfLen = template.stats().hitboxLength() * 0.42;
        double halfWid = template.stats().hitboxWidth() * 0.48;
        teleportEntityIfPresent(vehicle.getZoneHitboxUuids().get("hood"), computeWorldOffset(baseLoc, 0, 0.2, halfLen));
        teleportEntityIfPresent(vehicle.getZoneHitboxUuids().get("trunk"), computeWorldOffset(baseLoc, 0, 0.2, -halfLen));
        teleportEntityIfPresent(vehicle.getZoneHitboxUuids().get("door_left"), computeWorldOffset(baseLoc, -halfWid, 0.2, 0));
        teleportEntityIfPresent(vehicle.getZoneHitboxUuids().get("door_right"), computeWorldOffset(baseLoc, halfWid, 0.2, 0));
    }

    private void spawnZoneHitbox(ActiveVehicle vehicle, String zoneName, float width, float height) {
        World world = vehicle.getLocation().getWorld();
        if (world == null) return;
        Interaction hitbox = world.spawn(vehicle.getLocation(), Interaction.class, inter -> {
            inter.setPersistent(false);
            inter.setInteractionWidth(width);
            inter.setInteractionHeight(height);
            inter.setResponsive(true);
        });
        vehicle.getZoneHitboxUuids().put(zoneName, hitbox.getUniqueId());
    }

    /**
     * Re-colors all dyeable body parts in real time (e.g. when sprayed with the MWOF Paint Spray Gun or Paint Bucket).
     */
    public void applyPaintColor(ActiveVehicle vehicle, int newPaintRgb) {
        vehicle.getOwnedVehicle().setPaintRgb(newPaintRgb);
        Material paintMat = BlockColorPalette.matchPaintMaterial(newPaintRgb);

        for (DisplayCubeSpec cube : vehicle.getTemplate().cubes()) {
            if (!cube.dyeable()) continue;
            UUID entityId = vehicle.getCubeDisplayUuids().get(cube.id());
            if (entityId == null) continue;
            Entity entity = Bukkit.getEntity(entityId);
            if (entity instanceof BlockDisplay bd) {
                bd.setBlock(paintMat.createBlockData());
            } else if (entity instanceof ItemDisplay id) {
                ItemStack stack = id.getItemStack();
                if (stack != null && stack.getItemMeta() instanceof LeatherArmorMeta leatherMeta) {
                    leatherMeta.setColor(Color.fromRGB(newPaintRgb));
                    stack.setItemMeta(leatherMeta);
                    id.setItemStack(stack);
                }
            }
        }
    }

    /**
     * Advances active animations, computes hierarchical JOML bone matrices, and updates all
     * constituent Display, Seat, and Interaction entities for a single 20Hz physics tick.
     */
    public void updateTransforms(ActiveVehicle vehicle, double deltaSeconds) {
        Location loc = vehicle.getLocation();
        World world = loc.getWorld();
        if (world == null) return;

        VehicleTemplate template = vehicle.getTemplate();

        // Advance active keyframe animation timers
        for (Map.Entry<String, Double> entry : vehicle.getActiveAnimations().entrySet()) {
            String animName = entry.getKey();
            BoneAnimation anim = template.animations().get(animName);
            if (anim == null) {
                vehicle.getActiveAnimations().remove(animName);
                continue;
            }
            double nextTime = entry.getValue() + deltaSeconds;
            if (!anim.loop() && nextTime > anim.lengthSeconds()) {
                vehicle.getActiveAnimations().remove(animName);
            } else {
                entry.setValue(nextTime);
            }
        }

        // Teleport root interaction and zone hitboxes
        teleportEntityIfPresent(vehicle.getRootInteractionUuid(), loc);
        double halfLen = template.stats().hitboxLength() * 0.42;
        double halfWid = template.stats().hitboxWidth() * 0.48;
        teleportEntityIfPresent(vehicle.getZoneHitboxUuids().get("hood"), computeWorldOffset(loc, 0, 0.2, halfLen));
        teleportEntityIfPresent(vehicle.getZoneHitboxUuids().get("trunk"), computeWorldOffset(loc, 0, 0.2, -halfLen));
        teleportEntityIfPresent(vehicle.getZoneHitboxUuids().get("door_left"), computeWorldOffset(loc, -halfWid, 0.2, 0));
        teleportEntityIfPresent(vehicle.getZoneHitboxUuids().get("door_right"), computeWorldOffset(loc, halfWid, 0.2, 0));

        // Update Seat Mount locations
        for (SeatSpec seat : template.seats()) {
            UUID seatEntityId = vehicle.getSeatMountUuids().get(seat.index());
            if (seatEntityId != null) {
                Location seatWorldLoc = computeWorldOffset(loc, seat.xOffset(), seat.yOffset(), seat.zOffset());
                seatWorldLoc.setYaw(loc.getYaw() + seat.yawOffset());
                teleportEntityIfPresent(seatEntityId, seatWorldLoc);
            }
        }

        // Overall vehicle yaw/pitch/roll + drift slip angle quaternion
        float yawRad = (float) Math.toRadians(-loc.getYaw() + vehicle.getSlipAngleDeg());
        float pitchRad = (float) Math.toRadians(vehicle.getBodyPitchDeg());
        float rollRad = (float) Math.toRadians(vehicle.getBodyRollDeg());
        Quaternionf vehicleOrientation = new Quaternionf()
                .rotateY(yawRad)
                .rotateX(pitchRad)
                .rotateZ(rollRad);

        boolean lightsOn = vehicle.getOwnedVehicle().isLightsEnabled();
        boolean sirensOn = vehicle.getOwnedVehicle().isSirensEnabled();
        int sirenPhase = sirensOn ? (vehicle.incrementAndGetSirenTick() / 5) % 2 : 0;

        // Update all Display cubes
        Location displayOrigin = loc.clone();
        displayOrigin.setYaw(0f);
        displayOrigin.setPitch(0f);

        for (DisplayCubeSpec cube : template.cubes()) {
            UUID dispUuid = vehicle.getCubeDisplayUuids().get(cube.id());
            if (dispUuid == null) continue;
            Entity entity = Bukkit.getEntity(dispUuid);
            if (!(entity instanceof Display display)) continue;

            // Teleport display to vehicle origin (with client-side teleportDuration smoothing)
            if (display.getLocation().distanceSquared(displayOrigin) > 1e-6) {
                display.teleport(displayOrigin);
            }

            // Compute local cube transformation matrix relative to vehicle origin and parent bone
            Transformation transformation = computeCubeTransformation(vehicle, template, cube, vehicleOrientation);
            Transformation prev = vehicle.getLastCubeTransformations().get(cube.id());
            if (!transformationApproximatelyEqual(prev, transformation)) {
                vehicle.getLastCubeTransformations().put(cube.id(), transformation);
                display.setInterpolationDuration(interpolationTicks);
                display.setInterpolationDelay(0);
                display.setTransformation(transformation);
            }

            // Dynamic headlight / brake light / police siren emissive brightness
            if (cube.role() == BoneRole.SIREN_LIGHT && sirensOn && display instanceof BlockDisplay bd) {
                bd.setBlock((sirenPhase == 0 ? Material.RED_CONCRETE : Material.BLUE_CONCRETE).createBlockData());
                bd.setBrightness(new Display.Brightness(15, 15));
            } else if (cube.emissive()) {
                display.setBrightness(lightsOn ? new Display.Brightness(15, 15) : null);
            }
        }
    }

    private static boolean transformationApproximatelyEqual(Transformation a, Transformation b) {
        if (a == null || b == null) return false;
        return a.getTranslation().equals(b.getTranslation(), 1e-4f)
                && a.getLeftRotation().equals(b.getLeftRotation(), 1e-4f)
                && a.getScale().equals(b.getScale(), 1e-4f)
                && a.getRightRotation().equals(b.getRightRotation(), 1e-4f);
    }

    private Transformation computeCubeTransformation(
            ActiveVehicle vehicle,
            VehicleTemplate template,
            DisplayCubeSpec cube,
            Quaternionf vehicleOrientation
    ) {
        BoneNode bone = template.bones().get(cube.parentBone());

        // Start with vehicle root orientation
        Matrix4f mat = new Matrix4f().rotate(vehicleOrientation);

        // Apply bone hierarchy & procedural/keyframe bone articulation
        if (bone != null) {
            float[] bonePivot = bone.pivot();
            if ((bone.role() == BoneRole.FRONT_WHEEL || bone.role() == BoneRole.REAR_WHEEL)
                    && Math.abs(bonePivot[0]) < 0.05f && Math.abs(cube.pivot()[0]) > 0.05f) {
                bonePivot = cube.pivot();
            }
            float[] boneRotDeg = getArticulatedBoneRotation(vehicle, template, bone);
            float[] bonePosOffset = getArticulatedBonePosition(vehicle, template, bone);

            mat.translate(bonePivot[0] + bonePosOffset[0], bonePivot[1] + bonePosOffset[1], bonePivot[2] + bonePosOffset[2]);
            if (boneRotDeg[0] != 0f || boneRotDeg[1] != 0f || boneRotDeg[2] != 0f) {
                if (bone.role() == BoneRole.FRONT_WHEEL || bone.role() == BoneRole.REAR_WHEEL) {
                    // Steer around vertical Y first, then spin around the wheel's local horizontal X axle
                    mat.rotateY((float) Math.toRadians(boneRotDeg[1]))
                       .rotateX((float) Math.toRadians(boneRotDeg[0]))
                       .rotateZ((float) Math.toRadians(boneRotDeg[2]));
                } else {
                    mat.rotateXYZ(
                            (float) Math.toRadians(boneRotDeg[0]),
                            (float) Math.toRadians(boneRotDeg[1]),
                            (float) Math.toRadians(boneRotDeg[2])
                    );
                }
            }
            mat.translate(-bonePivot[0], -bonePivot[1], -bonePivot[2]);
        }

        // Apply cube's own pivot and rotation
        float[] cPivot = cube.pivot();
        float[] cRot = cube.rotationEulerDeg();
        if (cRot[0] != 0f || cRot[1] != 0f || cRot[2] != 0f) {
            mat.translate(cPivot[0], cPivot[1], cPivot[2]);
            mat.rotateXYZ(
                    (float) Math.toRadians(cRot[0]),
                    (float) Math.toRadians(cRot[1]),
                    (float) Math.toRadians(cRot[2])
            );
            mat.translate(-cPivot[0], -cPivot[1], -cPivot[2]);
        }

        // Translate to cube's min corner and scale to cube dimensions (since BlockDisplay spans [0..1]^3)
        mat.translate(cube.minX(), cube.minY(), cube.minZ());

        Vector3f translation = new Vector3f();
        mat.getTranslation(translation);
        Quaternionf leftRotation = new Quaternionf();
        mat.getUnnormalizedRotation(leftRotation).normalize();
        Vector3f scale = new Vector3f(cube.widthX(), cube.heightY(), cube.depthZ());

        return new Transformation(translation, leftRotation, scale, new Quaternionf());
    }

    private float[] getArticulatedBoneRotation(ActiveVehicle vehicle, VehicleTemplate template, BoneNode bone) {
        float rx = bone.rotationEulerDeg()[0];
        float ry = bone.rotationEulerDeg()[1];
        float rz = bone.rotationEulerDeg()[2];

        // 1. Sample any active keyframe animations (e.g. MWOF openingdoors, openingboot, openingengine, rolling)
        for (Map.Entry<String, Double> active : vehicle.getActiveAnimations().entrySet()) {
            BoneAnimation anim = template.animations().get(active.getKey());
            if (anim != null) {
                float[] sampled = anim.sampleRotation(bone.name(), active.getValue());
                rx += sampled[0];
                ry += sampled[1];
                rz += sampled[2];
            }
        }

        // 2. Apply live procedural physics articulation based on BoneRole
        switch (bone.role()) {
            case FRONT_WHEEL -> {
                rx += vehicle.getWheelSpinAngleDeg();
                ry += vehicle.getSteeringAngleDeg();
            }
            case REAR_WHEEL -> rx += vehicle.getWheelSpinAngleDeg();
            case STEERING_WHEEL -> rz += vehicle.getSteeringAngleDeg() * 2.5f;
            case FRONT_DOOR, REAR_DOOR -> {
                if (vehicle.isDoorsOpen() && vehicle.getActiveAnimations().isEmpty()) {
                    ry += (bone.pivot()[0] < 0 ? -55f : 55f);
                }
            }
            case HOOD_ENGINE -> {
                if (vehicle.isHoodOpen() && vehicle.getActiveAnimations().isEmpty()) {
                    rx -= 48f;
                }
            }
            case TRUNK_BOOT -> {
                if (vehicle.isTrunkOpen() && vehicle.getActiveAnimations().isEmpty()) {
                    rx += 52f;
                }
            }
            case TURRET_YAW -> ry += vehicle.getTurretYawDeg();
            case TURRET_PITCH -> rx += vehicle.getTurretPitchDeg();
            case ROTOR_MAIN -> ry += vehicle.getRotorSpinDeg();
            case ROTOR_TAIL -> rx += vehicle.getRotorSpinDeg() * 1.8f;
            case DRILL_HEAD -> rz += vehicle.getDrillSpinDeg();
            default -> {
            }
        }
        return new float[]{rx, ry, rz};
    }

    private float[] getArticulatedBonePosition(ActiveVehicle vehicle, VehicleTemplate template, BoneNode bone) {
        float px = 0f, py = 0f, pz = 0f;
        for (Map.Entry<String, Double> active : vehicle.getActiveAnimations().entrySet()) {
            BoneAnimation anim = template.animations().get(active.getKey());
            if (anim != null) {
                float[] sampled = anim.samplePosition(bone.name(), active.getValue());
                px += sampled[0];
                py += sampled[1];
                pz += sampled[2];
            }
        }
        if (bone.role() == BoneRole.FORKLIFT_MAST) {
            py += vehicle.getForkliftHeightOffset();
        }
        return new float[]{px, py, pz};
    }

    public static Location computeWorldOffset(Location center, double localX, double localY, double localZ) {
        double yawRad = Math.toRadians(-center.getYaw());
        double cos = Math.cos(yawRad);
        double sin = Math.sin(yawRad);
        double worldX = localX * cos + localZ * sin;
        double worldZ = -localX * sin + localZ * cos;
        return center.clone().add(worldX, localY, worldZ);
    }

    private static void teleportEntityIfPresent(UUID uuid, Location target) {
        if (uuid == null || target == null) return;
        Entity entity = Bukkit.getEntity(uuid);
        if (entity != null) {
            Location cur = entity.getLocation();
            if (cur.getWorld() != target.getWorld()
                    || cur.distanceSquared(target) > 1e-6
                    || Math.abs(cur.getYaw() - target.getYaw()) > 0.05f) {
                entity.teleport(target, TeleportFlag.EntityState.RETAIN_PASSENGERS);
            }
        }
    }
}
