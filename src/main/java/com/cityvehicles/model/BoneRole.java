package com.cityvehicles.model;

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

    public static BoneRole inferFromBoneName(String boneName) {
        if (boneName == null || boneName.isBlank()) {
            return CHASSIS;
        }
        String lower = boneName.toLowerCase();
        if (lower.contains("paint") || lower.contains("body") || lower.contains("shell") || lower.contains("fender") || lower.contains("bumper")) {
            return PAINTABLE_BODY;
        }
        if (lower.contains("frontwheel") || lower.contains("wheel_f") || lower.contains("front_wheel") || lower.contains("fw_")) {
            return FRONT_WHEEL;
        }
        if (lower.contains("rearwheel") || lower.contains("backwheel") || lower.contains("wheel_r") || lower.contains("wheel_b") || lower.contains("wheel")) {
            return REAR_WHEEL;
        }
        if (lower.contains("steer") || lower.contains("handlebar") || lower.contains("yoke")) {
            return STEERING_WHEEL;
        }
        if (lower.contains("frontdoor") || lower.contains("door_f") || lower.equals("door") || lower.equals("doors")) {
            return FRONT_DOOR;
        }
        if (lower.contains("reardoor") || lower.contains("backdoor") || lower.contains("door_r")) {
            return REAR_DOOR;
        }
        if (lower.contains("engine") || lower.contains("hood") || lower.contains("bonnet")) {
            return HOOD_ENGINE;
        }
        if (lower.contains("boot") || lower.contains("trunk") || lower.contains("tailgate")) {
            return TRUNK_BOOT;
        }
        if (lower.equals("red") || lower.contains("siren_red") || lower.contains("light_red")) {
            return SIREN_RED;
        }
        if (lower.equals("blue") || lower.contains("siren_blue") || lower.contains("light_blue")) {
            return SIREN_BLUE;
        }
        if (lower.contains("siren") || lower.contains("lightbar") || lower.contains("beacon")) {
            return SIREN_LIGHT;
        }
        if (lower.contains("throttle")) {
            return THROTTLE_LEVER;
        }
        if (lower.contains("propeller") || lower.equals("prop")) {
            return PROPELLER;
        }
        if (lower.equals("sign") || lower.contains("roof_sign") || lower.contains("taxisign")) {
            return ROOF_SIGN;
        }
        if (lower.contains("brake") || lower.contains("taillight")) {
            return BRAKELIGHT;
        }
        if (lower.contains("light") || lower.contains("headlight") || lower.contains("lamp")) {
            return HEADLIGHT;
        }
        if (lower.contains("p_driver") || lower.contains("driverseat") || lower.contains("seat_driver")) {
            return DRIVER_SEAT;
        }
        if (lower.startsWith("p_seat") || lower.contains("seat")) {
            return PASSENGER_SEAT;
        }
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
        if (lower.contains("drill") || lower.contains("bore") || lower.contains("cutter")) {
            return DRILL_HEAD;
        }
        if (lower.contains("fork") || lower.contains("mast") || lower.contains("lift")) {
            return FORKLIFT_MAST;
        }
        if (lower.contains("dump_bed") || lower.contains("dumpbed") || lower.equals("tipper")) {
            return DUMP_BED;
        }
        if (lower.contains("hitch") || lower.contains("tow") || lower.contains("coupler")) {
            return TOW_HITCH;
        }
        if (lower.contains("exhaust") || lower.contains("muffler") || lower.contains("pipe")) {
            return EXHAUST_PORT;
        }
        if (lower.contains("glass") || lower.contains("window") || lower.contains("windshield") || lower.contains("visor")) {
            return GLASS_WINDOW;
        }
        if (lower.contains("indoor") || lower.contains("interior") || lower.contains("cabin") || lower.contains("floor") || lower.contains("dash")) {
            return INTERIOR;
        }
        return CHASSIS;
    }
}
