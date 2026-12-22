package com.cityvehicles.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public enum BoneRole {
    CHASSIS,
    PAINTABLE_BODY,
    FRONT_WHEEL,
    REAR_WHEEL,
    STEERING_WHEEL,
    FRONT_DOOR,
    REAR_DOOR,
    HOOD_ENGINE,
    TRUNK_BOOT,
    HEADLIGHT,
    BRAKELIGHT,
    SIREN_LIGHT,
    SIREN_RED,
    SIREN_BLUE,
    DRIVER_SEAT,
    PASSENGER_SEAT,
    TURRET_YAW,
    TURRET_PITCH,
    ROTOR_MAIN,
    ROTOR_TAIL,
    PROPELLER,
    THROTTLE_LEVER,
    ROOF_SIGN,
    DRILL_HEAD,
    FORKLIFT_MAST,
    DUMP_BED,
    TOW_HITCH,
    EXHAUST_PORT,
    INTERIOR,
    GLASS_WINDOW,
    DECORATION;

    private static final Set<String> STEERING_KEYWORDS = Set.of(
            "steer", "steering", "handlebar", "handlebars", "yoke"
    );
    private static final Set<String> STEERING_CONTEXT_TOKENS = Set.of(
            "steer", "steering", "dash", "dashboard", "cockpit", "interior"
    );
    private static final Set<String> DRIVER_EXCLUDE_TOKENS = Set.of(
            "door", "doors", "window", "glass", "mirror", "side", "light", "lamp",
            "headlight", "taillight", "brake", "wheel", "tire", "tyre", "rim"
    );
    private static final Set<String> MOUNT_EXCLUDE_TOKENS = Set.of(
            "camera", "cam", "light", "lamp", "gun", "turret", "barrel", "cannon"
    );
    private static final Set<String> WHEEL_TOKENS = Set.of(
            "wheel", "wheels", "tire", "tires", "tyre", "tyres", "rim", "rims", "hubcap", "hub", "caster"
    );
    private static final Set<String> WHEEL_EXCLUDE_TOKENS = Set.of(
            "wheelwell", "well", "arch", "fender", "mudguard", "guard", "liner", "steering", "steer", "cover"
    );
    private static final Set<String> FRONT_WHEEL_TOKENS = Set.of(
            "front", "fr", "fl", "lf", "rf", "f", "fwd", "forward", "steer", "steerable"
    );
    private static final Set<String> REAR_WHEEL_TOKENS = Set.of(
            "rear", "back", "rr", "rl", "lr", "r", "b", "aft", "drive"
    );
    private static final Set<String> FRONT_DOOR_TOKENS = Set.of(
            "front", "fl", "fr", "lf", "rf", "f", "driver"
    );
    private static final Set<String> REAR_DOOR_TOKENS = Set.of(
            "rear", "back", "rl", "rr", "lr", "r", "b", "side", "passenger"
    );

    /**
     * Splits a bone name on non-alphanumeric separators, camelCase boundaries, and letter/digit transitions.
     * Examples: {@code frontLeftWheel} -&gt; {@code [front, left, wheel]}, {@code wheelFL} -&gt; {@code [wheel, fl]},
     * {@code steeringWheel} -&gt; {@code [steering, wheel]}, {@code p_seat2} -&gt; {@code [p, seat, 2]}.
     */
    public static List<String> tokenizeBoneName(String boneName) {
        if (boneName == null || boneName.isBlank()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        int len = boneName.length();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < len; i++) {
            char c = boneName.charAt(i);
            if (!Character.isLetterOrDigit(c)) {
                if (!current.isEmpty()) {
                    tokens.add(current.toString().toLowerCase(Locale.ROOT));
                    current.setLength(0);
                }
                continue;
            }
            if (!current.isEmpty()) {
                char prev = current.charAt(current.length() - 1);
                boolean splitUpper = Character.isLowerCase(prev) && Character.isUpperCase(c);
                boolean splitAcronym = Character.isUpperCase(prev) && Character.isUpperCase(c)
                        && (i + 1 < len) && Character.isLowerCase(boneName.charAt(i + 1));
                boolean splitDigit = Character.isDigit(prev) != Character.isDigit(c);
                if (splitUpper || splitAcronym || splitDigit) {
                    tokens.add(current.toString().toLowerCase(Locale.ROOT));
                    current.setLength(0);
                }
            }
            current.append(c);
        }
        if (!current.isEmpty()) {
            tokens.add(current.toString().toLowerCase(Locale.ROOT));
        }
        return Collections.unmodifiableList(tokens);
    }

    public static boolean isWheelBoneName(String boneName) {
        if (boneName == null || boneName.isBlank()) {
            return false;
        }
        String lower = boneName.toLowerCase(Locale.ROOT);
        if (isSteeringWheelName(lower, tokenizeSet(boneName))) {
            return false;
        }
        if (lower.contains("wheelwell") || lower.contains("wheel_arch") || lower.contains("wheelarch")
                || lower.contains("mudguard") || lower.contains("fender")) {
            return false;
        }
        Set<String> tokens = tokenizeSet(boneName);
        if (intersects(tokens, WHEEL_EXCLUDE_TOKENS)) {
            return false;
        }
        return intersects(tokens, WHEEL_TOKENS)
                || lower.contains("frontwheel")
                || lower.contains("rearwheel")
                || lower.contains("backwheel");
    }

    /**
     * Returns {@code true} when {@code boneName} identifies a wheel but does not explicitly specify
     * front vs rear (for example {@code wheel_1}, {@code tire_2}, {@code wheel_left}, or {@code wheel}).
     */
    public static boolean isAmbiguousWheelName(String boneName) {
        if (!isWheelBoneName(boneName)) {
            return false;
        }
        String lower = boneName.toLowerCase(Locale.ROOT);
        if (lower.contains("frontwheel") || lower.contains("rearwheel") || lower.contains("backwheel")
                || lower.contains("wheel_f") || lower.contains("wheel_r") || lower.contains("wheel_b")
                || lower.contains("fw_")) {
            return false;
        }
        Set<String> tokens = tokenizeSet(boneName);
        boolean hasFront = intersects(tokens, FRONT_WHEEL_TOKENS);
        boolean hasRear = intersects(tokens, REAR_WHEEL_TOKENS);
        return !hasFront && !hasRear;
    }

    /**
     * Classifies a wheel bone using its name first, falling back to vehicle-local Z position
     * ({@code +Z} forward) when the name is ambiguous (e.g. {@code wheel_1..4}).
     */
    public static BoneRole classifyWheelByLocalZ(String boneName, double localZ, double centerZ) {
        if (!isAmbiguousWheelName(boneName)) {
            return inferFromBoneName(boneName);
        }
        return localZ > centerZ ? FRONT_WHEEL : REAR_WHEEL;
    }

    public static boolean isPaintableRole(BoneRole role) {
        if (role == null) {
            return false;
        }
        return switch (role) {
            case PAINTABLE_BODY, CHASSIS, FRONT_DOOR, REAR_DOOR, HOOD_ENGINE, TRUNK_BOOT, DUMP_BED -> true;
            default -> false;
        };
    }

    public static BoneRole inferFromBoneName(String boneName) {
        if (boneName == null || boneName.isBlank()) {
            return CHASSIS;
        }
        String lower = boneName.toLowerCase(Locale.ROOT);
        List<String> tokenList = tokenizeBoneName(boneName);
        Set<String> tokens = new HashSet<>(tokenList);

        // 1. STEERING_WHEEL first so steering_wheel / steeringWheel never falls into wheel matching.
        if (isSteeringWheelName(lower, tokens)) {
            return STEERING_WHEEL;
        }

        // 2. DRIVER_SEAT before generic seats and doors.
        if (lower.contains("p_driver") || lower.contains("s_driver") || lower.contains("driverseat")
                || lower.contains("seat_driver") || lower.contains("driver_seat")
                || lower.contains("mount_driver") || lower.contains("chair_driver")
                || lower.contains("seat0") || lower.contains("seat_0")
                || tokens.contains("pilot")
                || (tokens.contains("seat") && tokens.contains("0"))
                || (tokens.contains("driver") && !intersects(tokens, DRIVER_EXCLUDE_TOKENS))) {
            return DRIVER_SEAT;
        }

        // 3. PASSENGER_SEAT.
        if (lower.startsWith("p_seat") || lower.contains("passenger")
                || tokens.contains("seat") || tokens.contains("seats")
                || tokens.contains("chair") || tokens.contains("chairs")
                || lower.startsWith("seat") || lower.startsWith("chair")
                || ((lower.startsWith("mount_") || tokens.contains("mount")) && !intersects(tokens, MOUNT_EXCLUDE_TOKENS))) {
            return PASSENGER_SEAT;
        }

        // 4. Wheels (explicit front/rear first; generic wheel defaults to REAR_WHEEL).
        if (isWheelBoneName(boneName)) {
            if (lower.contains("frontwheel") || lower.contains("wheel_f") || lower.contains("front_wheel")
                    || lower.contains("fw_") || intersects(tokens, FRONT_WHEEL_TOKENS)) {
                return FRONT_WHEEL;
            }
            if (lower.contains("rearwheel") || lower.contains("backwheel") || lower.contains("wheel_r")
                    || lower.contains("wheel_b") || intersects(tokens, REAR_WHEEL_TOKENS)) {
                return REAR_WHEEL;
            }
            return REAR_WHEEL;
        }

        // 5. Doors, hood, trunk, dump bed.
        if (tokens.contains("door") || tokens.contains("doors")
                || lower.contains("frontdoor") || lower.contains("reardoor") || lower.contains("backdoor")
                || lower.contains("door_f") || lower.contains("door_r")) {
            if (lower.contains("reardoor") || lower.contains("backdoor") || lower.contains("door_r")
                    || intersects(tokens, REAR_DOOR_TOKENS)) {
                return REAR_DOOR;
            }
            if (lower.contains("frontdoor") || lower.contains("door_f")
                    || lower.equals("door") || lower.equals("doors")
                    || intersects(tokens, FRONT_DOOR_TOKENS)) {
                return FRONT_DOOR;
            }
            return FRONT_DOOR;
        }
        if (lower.contains("hood") || lower.contains("bonnet") || lower.contains("engine")) {
            return HOOD_ENGINE;
        }
        if (lower.contains("boot") || lower.contains("trunk") || lower.contains("tailgate")) {
            return TRUNK_BOOT;
        }
        if (lower.contains("dump_bed") || lower.contains("dumpbed") || lower.equals("tipper")) {
            return DUMP_BED;
        }

        // 6. Sirens & lights (BRAKELIGHT before generic HEADLIGHT/light).
        if (lower.equals("red") || lower.contains("siren_red") || lower.contains("light_red")) {
            return SIREN_RED;
        }
        if (lower.equals("blue") || lower.contains("siren_blue") || lower.contains("light_blue")) {
            return SIREN_BLUE;
        }
        if (lower.contains("siren") || lower.contains("lightbar") || lower.contains("beacon")) {
            return SIREN_LIGHT;
        }
        if (lower.contains("brake") || lower.contains("brakelight") || lower.contains("taillight")
                || lower.contains("tail_light") || lower.contains("rear_light")
                || lower.contains("stop_light") || lower.contains("reverse_light")) {
            return BRAKELIGHT;
        }
        if (lower.contains("headlight") || lower.contains("head_light") || lower.contains("front_light")
                || lower.contains("foglight") || tokens.contains("drl")
                || lower.contains("lamp") || lower.contains("light")) {
            return HEADLIGHT;
        }

        // 7. Functional parts.
        if (lower.contains("turret_pitch") || lower.contains("barrel") || lower.contains("cannon")) {
            return TURRET_PITCH;
        }
        if (lower.contains("turret")) {
            return TURRET_YAW;
        }
        if (lower.contains("tail_rotor") || lower.contains("tailrotor")) {
            return ROTOR_TAIL;
        }
        if (lower.contains("rotor") || lower.contains("blade")) {
            return ROTOR_MAIN;
        }
        if (lower.contains("propeller") || lower.equals("prop")) {
            return PROPELLER;
        }
        if (lower.contains("throttle")) {
            return THROTTLE_LEVER;
        }
        if (lower.equals("sign") || lower.contains("roof_sign") || lower.contains("taxisign")) {
            return ROOF_SIGN;
        }
        if (lower.contains("drill") || lower.contains("bore") || lower.contains("cutter")) {
            return DRILL_HEAD;
        }
        if (lower.contains("fork") || lower.contains("mast") || lower.contains("lift")) {
            return FORKLIFT_MAST;
        }
        if (lower.contains("hitch") || lower.contains("tow") || lower.contains("coupler")) {
            return TOW_HITCH;
        }
        if (lower.contains("exhaust") || lower.contains("muffler") || lower.contains("pipe")) {
            return EXHAUST_PORT;
        }

        // 8. Glass, interior, paintable body (checked AFTER wheels/seats/lights).
        if (lower.contains("glass") || lower.contains("window") || lower.contains("windshield") || lower.contains("visor")) {
            return GLASS_WINDOW;
        }
        if (lower.contains("indoor") || lower.contains("interior") || lower.contains("cabin")
                || lower.contains("floor") || lower.contains("dash")) {
            return INTERIOR;
        }
        if (lower.contains("paint") || lower.contains("body") || lower.contains("shell")
                || lower.contains("fender") || lower.contains("bumper")
                || lower.contains("wheelwell") || lower.contains("wheel_arch") || lower.contains("wheelarch")) {
            return PAINTABLE_BODY;
        }
        return CHASSIS;
    }

    private static boolean isSteeringWheelName(String lower, Set<String> tokens) {
        if (tokens.contains("steerable")) {
            return false;
        }
        if (intersects(tokens, STEERING_KEYWORDS)
                || lower.contains("handlebar") || lower.contains("yoke") || lower.contains("steer")) {
            return true;
        }
        return intersects(tokens, WHEEL_TOKENS) && intersects(tokens, STEERING_CONTEXT_TOKENS);
    }

    private static Set<String> tokenizeSet(String boneName) {
        return new HashSet<>(tokenizeBoneName(boneName));
    }

    private static boolean intersects(Set<String> tokens, Set<String> targets) {
        for (String t : tokens) {
            if (targets.contains(t)) {
                return true;
            }
        }
        return false;
    }
}
