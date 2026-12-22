package com.cityvehicles.render;

import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.BoneRole;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VisualSpec;
import com.ticxo.modelengine.api.ModelEngineAPI;
import com.ticxo.modelengine.api.animation.handler.AnimationHandler;
import com.ticxo.modelengine.api.animation.property.IAnimationProperty;
import com.ticxo.modelengine.api.entity.Dummy;
import com.ticxo.modelengine.api.model.ActiveModel;
import com.ticxo.modelengine.api.model.ModeledEntity;
import com.ticxo.modelengine.api.model.bone.ManualAnimator;
import com.ticxo.modelengine.api.model.bone.ModelBone;
import org.bukkit.Color;
import org.bukkit.Location;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Renders ModelEngine ({@code MEG}) blueprints for vehicles through the public ModelEngine R4 API.
 *
 * <p>Performs zero-config bone discovery on spawn (wheels with spatial front/rear fallback, steering wheel,
 * seats ordered driver-first then front-to-back, headlights, brakelights, and paintable body bones), while
 * still honoring any explicit bone overrides in {@link VisualSpec.ModelEngine}.
 *
 * <p>This is the only class referencing ModelEngine types and is only loaded when the ModelEngine plugin is
 * enabled on the server, so CityVehicles runs cleanly with or without ModelEngine installed.
 */
final class ModelEngineBridge {

    private final Logger logger;
    private final int renderRadius;

    private record LocalPos(double x, double y, double z) {}

    /** Per-vehicle state kept in {@link ActiveVehicle#getExternalModelHandle()}. */
    private static final class Handle {
        final Dummy<?> dummy;
        final ModeledEntity modeledEntity;
        final ActiveModel model;
        final VisualSpec.ModelEngine spec;
        final Map<String, BoneRole> detectedRoles;
        final Set<String> headlightBones;
        final Set<String> brakelightBones;
        final List<String> seatBoneOrder;
        Boolean lastLightsState;
        Boolean lastBrakingState;

        Handle(
                Dummy<?> dummy,
                ModeledEntity modeledEntity,
                ActiveModel model,
                VisualSpec.ModelEngine spec,
                Map<String, BoneRole> detectedRoles,
                Set<String> headlightBones,
                Set<String> brakelightBones,
                List<String> seatBoneOrder
        ) {
            this.dummy = dummy;
            this.modeledEntity = modeledEntity;
            this.model = model;
            this.spec = spec;
            this.detectedRoles = detectedRoles;
            this.headlightBones = headlightBones;
            this.brakelightBones = brakelightBones;
            this.seatBoneOrder = seatBoneOrder;
        }
    }

    ModelEngineBridge(Logger logger, int renderRadius) {
        this.logger = logger;
        this.renderRadius = renderRadius;
    }

    boolean spawn(ActiveVehicle vehicle, VisualSpec.ModelEngine spec) {
        if (ModelEngineAPI.getBlueprint(spec.modelId()) == null) {
            logger.warning("ModelEngine blueprint '" + spec.modelId() + "' for vehicle '" + vehicle.getTemplate().id()
                    + "' was not found in plugins/ModelEngine/blueprints/. Falling back to simple display.");
            return false;
        }
        Location loc = vehicle.getLocation();
        Dummy<Void> dummy = new Dummy<>();
        dummy.setRenderRadius(renderRadius);
        dummy.setDetectingPlayers(true);
        dummy.setLocation(loc);
        dummy.setYBodyRot(loc.getYaw());
        dummy.setYHeadRot(loc.getYaw());

        ModeledEntity modeledEntity = ModelEngineAPI.createModeledEntity(dummy);
        ActiveModel model = ModelEngineAPI.createActiveModel(spec.modelId());
        if (model == null) {
            modeledEntity.destroy();
            return false;
        }
        modeledEntity.addModel(model, true);

        // 1. Compute vehicle-local positions for every bone (undoing yaw: +Z forward, +X left, +Y up).
        double yawRad = Math.toRadians(loc.getYaw());
        double sinYaw = Math.sin(yawRad);
        double cosYaw = Math.cos(yawRad);
        Map<String, LocalPos> localPositions = new HashMap<>();
        double wheelZSum = 0.0;
        int wheelCount = 0;

        for (ModelBone bone : model.getBones().values()) {
            String boneId = bone.getBoneId();
            Location bLoc = bone.getLocation();
            LocalPos lp;
            if (bLoc != null) {
                double dx = bLoc.getX() - loc.getX();
                double dy = bLoc.getY() - loc.getY();
                double dz = bLoc.getZ() - loc.getZ();
                double localX = dx * cosYaw + dz * sinYaw;
                double localZ = -dx * sinYaw + dz * cosYaw;
                lp = new LocalPos(localX, dy, localZ);
            } else {
                lp = new LocalPos(0.0, 0.0, 0.0);
            }
            localPositions.put(boneId, lp);
            if (BoneRole.isWheelBoneName(boneId)) {
                wheelZSum += lp.z();
                wheelCount++;
            }
        }
        double wheelCenterZ = wheelCount >= 2 ? (wheelZSum / wheelCount) : 0.0;

        // 2. Classify every bone with explicit spec overrides taking priority over auto-detection.
        Set<String> explicitSteering = new LinkedHashSet<>(spec.steeringBones());
        Set<String> explicitHeadlights = new LinkedHashSet<>(spec.headlightBones());
        Map<String, BoneRole> detectedRoles = new LinkedHashMap<>();
        Set<String> headlightBones = new LinkedHashSet<>(explicitHeadlights);
        Set<String> brakelightBones = new LinkedHashSet<>();
        List<String> seatCandidates = new ArrayList<>();

        for (ModelBone bone : model.getBones().values()) {
            String boneId = bone.getBoneId();
            LocalPos lp = localPositions.getOrDefault(boneId, new LocalPos(0.0, 0.0, 0.0));
            BoneRole inferred = BoneRole.isWheelBoneName(boneId)
                    ? BoneRole.classifyWheelByLocalZ(boneId, lp.z(), wheelCenterZ)
                    : BoneRole.inferFromBoneName(boneId);

            BoneRole role = inferred;
            if (explicitHeadlights.contains(boneId)) {
                role = BoneRole.HEADLIGHT;
            } else if (explicitSteering.contains(boneId) && inferred != BoneRole.STEERING_WHEEL) {
                role = BoneRole.FRONT_WHEEL;
            }
            detectedRoles.put(boneId, role);

            if (role == BoneRole.HEADLIGHT) {
                headlightBones.add(boneId);
            } else if (role == BoneRole.BRAKELIGHT) {
                brakelightBones.add(boneId);
            } else if (role == BoneRole.DRIVER_SEAT || role == BoneRole.PASSENGER_SEAT) {
                seatCandidates.add(boneId);
            }
        }

        // Order seats: DRIVER_SEAT first, then PASSENGER_SEAT front-to-back (localZ desc), left-to-right (localX desc), then id.
        seatCandidates.sort(Comparator
                .<String, Integer>comparing(id -> detectedRoles.get(id) == BoneRole.DRIVER_SEAT ? 0 : 1)
                .thenComparing(id -> -localPositions.getOrDefault(id, new LocalPos(0, 0, 0)).z())
                .thenComparing(id -> -localPositions.getOrDefault(id, new LocalPos(0, 0, 0)).x())
                .thenComparing(Comparator.naturalOrder()));

        // 3. Attach non-reversed manual animators for front wheels, rear wheels, and steering wheel.
        boolean spinWheels = spec.driveAnimation() == null;
        for (Map.Entry<String, BoneRole> entry : detectedRoles.entrySet()) {
            String boneId = entry.getKey();
            BoneRole role = entry.getValue();
            if (role == BoneRole.FRONT_WHEEL) {
                model.getBone(boneId).ifPresent(bone -> bone.setManualAnimator(new FrontWheelAnimator(vehicle, spinWheels)));
            } else if (role == BoneRole.REAR_WHEEL && spinWheels) {
                model.getBone(boneId).ifPresent(bone -> bone.setManualAnimator(new RearWheelAnimator(vehicle)));
            } else if (role == BoneRole.STEERING_WHEEL) {
                model.getBone(boneId).ifPresent(bone -> bone.setManualAnimator(new SteeringWheelAnimator(vehicle)));
            }
        }

        Handle handle = new Handle(
                dummy, modeledEntity, model, spec,
                detectedRoles, headlightBones, brakelightBones, List.copyOf(seatCandidates)
        );
        vehicle.setExternalModelHandle(handle);

        if (vehicle.getOwnedVehicle().getPaintRgb() >= 0) {
            applyPaint(vehicle, vehicle.getOwnedVehicle().getPaintRgb());
        }
        applyBoneLightState(handle, vehicle.getOwnedVehicle().isLightsEnabled(), vehicle.isBraking());
        return true;
    }

    void applyPaint(ActiveVehicle vehicle, int paintRgb) {
        if (!(vehicle.getExternalModelHandle() instanceof Handle handle)) return;
        Color tint = paintRgb >= 0 ? Color.fromRGB(paintRgb & 0xFFFFFF) : Color.WHITE;
        VisualSpec.ModelEngine spec = handle.spec;

        if (!spec.paintBones().isEmpty()) {
            for (String boneName : spec.paintBones()) {
                handle.model.getBone(boneName).ifPresent(bone -> bone.setDefaultTint(tint));
            }
            return;
        }

        int tintedCount = 0;
        for (ModelBone bone : handle.model.getBones().values()) {
            String boneId = bone.getBoneId();
            if (spec.steeringBones().contains(boneId)) {
                continue;
            }
            BoneRole role = handle.detectedRoles.getOrDefault(boneId, BoneRole.CHASSIS);
            if (!BoneRole.isPaintableRole(role)) {
                continue;
            }
            bone.setDefaultTint(tint);
            tintedCount++;
        }
        if (tintedCount == 0) {
            for (ModelBone bone : handle.model.getBones().values()) {
                if (!spec.steeringBones().contains(bone.getBoneId())) {
                    bone.setDefaultTint(tint);
                }
            }
        }
    }

    private static void applyBoneLightState(Handle handle, boolean lightsOn, boolean braking) {
        if (!handle.headlightBones.isEmpty() && (handle.lastLightsState == null || handle.lastLightsState != lightsOn)) {
            handle.lastLightsState = lightsOn;
            int lightVal = lightsOn ? 15 : -1;
            for (String boneName : handle.headlightBones) {
                handle.model.getBone(boneName).ifPresent(bone -> {
                    bone.setBlockLight(lightVal);
                    bone.setSkyLight(lightVal);
                });
            }
        }
        if (!handle.brakelightBones.isEmpty() && (handle.lastBrakingState == null || handle.lastBrakingState != braking)) {
            handle.lastBrakingState = braking;
            int lightVal = braking ? 15 : -1;
            for (String boneName : handle.brakelightBones) {
                handle.model.getBone(boneName).ifPresent(bone -> {
                    bone.setBlockLight(lightVal);
                    bone.setSkyLight(lightVal);
                });
            }
        }
    }

    Location getSeatBoneWorldLocation(ActiveVehicle vehicle, SeatSpec seat) {
        if (seat == null || !(vehicle.getExternalModelHandle() instanceof Handle handle)) {
            return null;
        }
        if (seat.megBoneName() != null) {
            Location explicit = getSeatBoneWorldLocation(vehicle, seat.megBoneName());
            if (explicit != null) {
                return explicit;
            }
        }
        int idx = seat.index();
        if (idx >= 0 && idx < handle.seatBoneOrder.size()) {
            return getSeatBoneWorldLocation(vehicle, handle.seatBoneOrder.get(idx));
        }
        return null;
    }

    Location getSeatBoneWorldLocation(ActiveVehicle vehicle, String boneName) {
        if (boneName == null || !(vehicle.getExternalModelHandle() instanceof Handle handle)) {
            return null;
        }
        Optional<ModelBone> opt = handle.model.getBone(boneName);
        if (opt.isEmpty()) return null;
        return opt.get().getLocation();
    }

    void update(ActiveVehicle vehicle, boolean engineRunning) {
        if (!(vehicle.getExternalModelHandle() instanceof Handle handle)) return;
        Location loc = vehicle.getLocation();
        float yaw = loc.getYaw() - vehicle.getSlipAngleDeg();
        handle.dummy.setLocation(loc);
        handle.dummy.setYBodyRot(yaw);
        handle.dummy.setYHeadRot(yaw);

        applyBoneLightState(handle, vehicle.getOwnedVehicle().isLightsEnabled(), vehicle.isBraking());

        AnimationHandler animations = handle.model.getAnimationHandler();
        double speedKmh = Math.abs(vehicle.getCurrentSpeedKmh());
        String drive = handle.spec.driveAnimation();
        String idle = handle.spec.idleAnimation();

        if (drive != null) {
            if (speedKmh > 0.5) {
                IAnimationProperty property = animations.getAnimation(drive);
                if (property == null) {
                    property = animations.playAnimation(drive, 0.1, 0.1, 1.0, false);
                }
                if (property != null) {
                    property.setSpeed(speedKmh * handle.spec.driveSpeedPerKmh());
                }
            } else if (animations.isPlayingAnimation(drive)) {
                animations.stopAnimation(drive);
            }
        }
        if (idle != null) {
            boolean wantIdle = engineRunning && speedKmh <= 0.5;
            boolean playing = animations.isPlayingAnimation(idle);
            if (wantIdle && !playing) {
                animations.playAnimation(idle, 0.2, 0.2, 1.0, false);
            } else if (!wantIdle && playing) {
                animations.stopAnimation(idle);
            }
        }
    }

    void playDoorAnimation(ActiveVehicle vehicle, boolean open) {
        if (!(vehicle.getExternalModelHandle() instanceof Handle handle)) return;
        String anim = open ? handle.spec.doorOpenAnimation() : handle.spec.doorCloseAnimation();
        if (anim != null) {
            handle.model.getAnimationHandler().playAnimation(anim, 0.05, 0.05, 1.0, true);
        }
    }

    void destroy(ActiveVehicle vehicle) {
        if (!(vehicle.getExternalModelHandle() instanceof Handle handle)) return;
        handle.modeledEntity.destroy();
        ModelEngineAPI.removeModeledEntity(handle.dummy.getUUID());
        vehicle.setExternalModelHandle(null);
    }

    /** Steers a front wheel around local Y (A = left = +X) and optionally spins around local X. */
    private static final class FrontWheelAnimator implements ManualAnimator {
        private final ActiveVehicle vehicle;
        private final boolean spin;

        private FrontWheelAnimator(ActiveVehicle vehicle, boolean spin) {
            this.vehicle = vehicle;
            this.spin = spin;
        }

        @Override
        public boolean applyBoneDefaultLocal() {
            return true;
        }

        @Override
        public void animate(ModelBone bone) {
            float steerRad = (float) Math.toRadians(-vehicle.getSteeringAngleDeg());
            float spinRad = spin ? (float) Math.toRadians(vehicle.getWheelSpinAngleDeg()) : 0f;
            bone.getLocalTransform().mutateLeftQuaternion(q -> {
                q.rotateY(steerRad);
                if (spinRad != 0f) {
                    q.rotateX(spinRad);
                }
            });
        }
    }

    /** Spins a rear wheel around local X proportional to vehicle travel. */
    private static final class RearWheelAnimator implements ManualAnimator {
        private final ActiveVehicle vehicle;

        private RearWheelAnimator(ActiveVehicle vehicle) {
            this.vehicle = vehicle;
        }

        @Override
        public boolean applyBoneDefaultLocal() {
            return true;
        }

        @Override
        public void animate(ModelBone bone) {
            float spinRad = (float) Math.toRadians(vehicle.getWheelSpinAngleDeg());
            bone.getLocalTransform().mutateLeftQuaternion(q -> q.rotateX(spinRad));
        }
    }

    /** Rotates a steering wheel around local Z so A turns 12-o'clock left (+X). */
    private static final class SteeringWheelAnimator implements ManualAnimator {
        private final ActiveVehicle vehicle;

        private SteeringWheelAnimator(ActiveVehicle vehicle) {
            this.vehicle = vehicle;
        }

        @Override
        public boolean applyBoneDefaultLocal() {
            return true;
        }

        @Override
        public void animate(ModelBone bone) {
            float radians = (float) Math.toRadians(vehicle.getSteeringAngleDeg() * 2.2f);
            bone.getLocalTransform().mutateLeftQuaternion(q -> q.rotateZ(radians));
        }
    }
}
