package com.cityvehicles.render;

import com.cityvehicles.model.ActiveVehicle;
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

import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;

/**
 * Renders ModelEngine blueprints for vehicles through the public ModelEngine API.
 *
 * <p>This is the only class that references ModelEngine types. It is only loaded when the ModelEngine plugin is
 * enabled, so CityVehicles still runs on servers without it.
 */
final class ModelEngineBridge {

    private static final List<String> NON_PAINT_BONE_KEYWORDS = List.of(
            "wheel", "tire", "tyre", "rim", "window", "glass", "windshield",
            "light", "lamp", "headlight", "taillight", "seat", "chair", "interior",
            "dashboard", "steer", "plate", "license", "engine", "exhaust", "grill",
            "mirror", "wiper", "rotor", "propeller", "track", "tread"
    );

    private final Logger logger;
    private final int renderRadius;

    /** Per-vehicle state kept in {@link ActiveVehicle#getExternalModelHandle()}. */
    private record Handle(Dummy<?> dummy, ModeledEntity modeledEntity, ActiveModel model, VisualSpec.ModelEngine spec) {}

    ModelEngineBridge(Logger logger, int renderRadius) {
        this.logger = logger;
        this.renderRadius = renderRadius;
    }

    boolean spawn(ActiveVehicle vehicle, VisualSpec.ModelEngine spec) {
        if (ModelEngineAPI.getBlueprint(spec.modelId()) == null) {
            logger.warning("ModelEngine model '" + spec.modelId() + "' for vehicle '" + vehicle.getTemplate().id()
                    + "' was not found. Falling back to block rig.");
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

        for (String boneName : spec.steeringBones()) {
            model.getBone(boneName).ifPresent(bone -> bone.setManualAnimator(new SteeringAnimator(vehicle)));
        }
        vehicle.setExternalModelHandle(new Handle(dummy, modeledEntity, model, spec));
        if (vehicle.getOwnedVehicle().getPaintRgb() >= 0) {
            applyPaint(vehicle, vehicle.getOwnedVehicle().getPaintRgb());
        }
        return true;
    }

    void applyPaint(ActiveVehicle vehicle, int paintRgb) {
        if (!(vehicle.getExternalModelHandle() instanceof Handle handle)) return;
        Color tint = paintRgb >= 0 ? Color.fromRGB(paintRgb & 0xFFFFFF) : Color.WHITE;
        VisualSpec.ModelEngine spec = handle.spec();

        if (!spec.paintBones().isEmpty()) {
            for (String boneName : spec.paintBones()) {
                handle.model().getBone(boneName).ifPresent(bone -> bone.setDefaultTint(tint));
            }
            return;
        }

        int tintedCount = 0;
        for (ModelBone bone : handle.model().getBones().values()) {
            String boneId = bone.getBoneId();
            if (spec.steeringBones().contains(boneId) || isNonPaintBone(boneId)) {
                continue;
            }
            bone.setDefaultTint(tint);
            tintedCount++;
        }
        if (tintedCount == 0) {
            for (ModelBone bone : handle.model().getBones().values()) {
                if (!spec.steeringBones().contains(bone.getBoneId())) {
                    bone.setDefaultTint(tint);
                }
            }
        }
    }

    private static boolean isNonPaintBone(String boneId) {
        if (boneId == null) return false;
        String lower = boneId.toLowerCase(Locale.ROOT);
        for (String kw : NON_PAINT_BONE_KEYWORDS) {
            if (lower.contains(kw)) return true;
        }
        return false;
    }

    void update(ActiveVehicle vehicle, boolean engineRunning) {
        if (!(vehicle.getExternalModelHandle() instanceof Handle handle)) return;
        Location loc = vehicle.getLocation();
        float yaw = loc.getYaw() - vehicle.getSlipAngleDeg();
        handle.dummy().setLocation(loc);
        handle.dummy().setYBodyRot(yaw);
        handle.dummy().setYHeadRot(yaw);

        AnimationHandler animations = handle.model().getAnimationHandler();
        double speedKmh = Math.abs(vehicle.getCurrentSpeedKmh());
        String drive = handle.spec().driveAnimation();
        String idle = handle.spec().idleAnimation();

        if (drive != null) {
            if (speedKmh > 0.5) {
                IAnimationProperty property = animations.getAnimation(drive);
                if (property == null) {
                    property = animations.playAnimation(drive, 0.1, 0.1, 1.0, false);
                }
                if (property != null) {
                    property.setSpeed(speedKmh * handle.spec().driveSpeedPerKmh());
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
        String anim = open ? handle.spec().doorOpenAnimation() : handle.spec().doorCloseAnimation();
        if (anim != null) {
            handle.model().getAnimationHandler().playAnimation(anim, 0.05, 0.05, 1.0, true);
        }
    }

    void destroy(ActiveVehicle vehicle) {
        if (!(vehicle.getExternalModelHandle() instanceof Handle handle)) return;
        handle.modeledEntity().destroy();
        ModelEngineAPI.removeModeledEntity(handle.dummy().getUUID());
        vehicle.setExternalModelHandle(null);
    }

    /** Rotates a bone around its local Y axis by the vehicle's current steering angle. */
    private static final class SteeringAnimator implements ManualAnimator {
        private final ActiveVehicle vehicle;

        private SteeringAnimator(ActiveVehicle vehicle) {
            this.vehicle = vehicle;
        }

        @Override
        public boolean applyBoneDefaultLocal() {
            return true;
        }

        @Override
        public void animate(ModelBone bone) {
            float radians = (float) Math.toRadians(-vehicle.getSteeringAngleDeg());
            bone.getLocalTransform().mutateLeftQuaternion(q -> q.rotateY(radians));
        }
    }
}
