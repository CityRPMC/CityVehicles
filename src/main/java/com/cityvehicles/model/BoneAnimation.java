package com.cityvehicles.model;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Keyframe animation compiled from a Blockbench (.bbmodel) or procedural animation definition.
 */
public record BoneAnimation(
        String name,
        boolean loop,
        double lengthSeconds,
        Map<String, List<Keyframe>> boneRotations,
        Map<String, List<Keyframe>> bonePositions,
        Map<String, List<Keyframe>> boneScales
) {
    public record Keyframe(
            double timeSeconds,
            float x,
            float y,
            float z,
            String interpolation
    ) {}

    public BoneAnimation {
        boneRotations = boneRotations == null ? Map.of() : Map.copyOf(boneRotations);
        bonePositions = bonePositions == null ? Map.of() : Map.copyOf(bonePositions);
        boneScales = boneScales == null ? Map.of() : Map.copyOf(boneScales);
    }

    public float[] sampleRotation(String boneName, double elapsedSeconds) {
        return sampleChannel(boneRotations.get(boneName), elapsedSeconds, 0f, 0f, 0f);
    }

    public float[] samplePosition(String boneName, double elapsedSeconds) {
        return sampleChannel(bonePositions.get(boneName), elapsedSeconds, 0f, 0f, 0f);
    }

    public float[] sampleScale(String boneName, double elapsedSeconds) {
        return sampleChannel(boneScales.get(boneName), elapsedSeconds, 1f, 1f, 1f);
    }

    private float[] sampleChannel(List<Keyframe> keyframes, double elapsedSeconds, float defX, float defY, float defZ) {
        if (keyframes == null || keyframes.isEmpty()) {
            return new float[]{defX, defY, defZ};
        }
        double t = elapsedSeconds;
        if (lengthSeconds > 0.0001) {
            if (loop) {
                t = elapsedSeconds % lengthSeconds;
            } else {
                t = Math.min(elapsedSeconds, lengthSeconds);
            }
        }
        if (keyframes.size() == 1) {
            Keyframe k = keyframes.getFirst();
            return new float[]{k.x(), k.y(), k.z()};
        }
        Keyframe prev = keyframes.getFirst();
        if (t <= prev.timeSeconds()) {
            return new float[]{prev.x(), prev.y(), prev.z()};
        }
        for (int i = 1; i < keyframes.size(); i++) {
            Keyframe next = keyframes.get(i);
            if (t <= next.timeSeconds()) {
                double span = next.timeSeconds() - prev.timeSeconds();
                float alpha = span <= 0.00001 ? 1.0f : (float) ((t - prev.timeSeconds()) / span);
                if ("step".equalsIgnoreCase(prev.interpolation())) {
                    alpha = 0.0f;
                } else if ("catmullrom".equalsIgnoreCase(prev.interpolation()) || "smooth".equalsIgnoreCase(prev.interpolation())) {
                    // Smoothstep easing for smooth keyframes
                    alpha = alpha * alpha * (3.0f - 2.0f * alpha);
                }
                return new float[]{
                        lerp(prev.x(), next.x(), alpha),
                        lerp(prev.y(), next.y(), alpha),
                        lerp(prev.z(), next.z(), alpha)
                };
            }
            prev = next;
        }
        Keyframe last = keyframes.getLast();
        return new float[]{last.x(), last.y(), last.z()};
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    public static List<Keyframe> sortKeyframes(List<Keyframe> list) {
        return list.stream().sorted(Comparator.comparingDouble(Keyframe::timeSeconds)).toList();
    }
}
