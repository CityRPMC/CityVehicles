package com.cityvehicles.model;

public enum VehicleCategory {
    CAR(true, false, false, false),
    BIKE(true, false, false, false),
    BOAT(false, true, false, false),
    PLANE(true, false, true, false),
    HELICOPTER(true, false, true, false),
    HOVERCRAFT(true, true, false, false),
    SUBMARINE(false, true, false, true),
    TANK(true, false, false, false),
    DRILL(true, false, false, false),
    FORKLIFT(true, false, false, false);

    private final boolean landCapable;
    private final boolean waterCapable;
    private final boolean airCapable;
    private final boolean underwaterCapable;

    VehicleCategory(boolean landCapable, boolean waterCapable, boolean airCapable, boolean underwaterCapable) {
        this.landCapable = landCapable;
        this.waterCapable = waterCapable;
        this.airCapable = airCapable;
        this.underwaterCapable = underwaterCapable;
    }

    public boolean isLandCapable() {
        return landCapable;
    }

    public boolean isWaterCapable() {
        return waterCapable;
    }

    public boolean isAirCapable() {
        return airCapable;
    }

    public boolean isUnderwaterCapable() {
        return underwaterCapable;
    }

    public static VehicleCategory fromTypeString(String raw) {
        if (raw == null || raw.isBlank()) {
            return CAR;
        }
        String normalized = raw.trim().toUpperCase();
        if (normalized.contains("HELI") || normalized.contains("CHOPPER")) return HELICOPTER;
        if (normalized.contains("PLANE") || normalized.contains("JET") || normalized.contains("AIRCRAFT")) return PLANE;
        if (normalized.contains("SUB")) return SUBMARINE;
        if (normalized.contains("HOVER")) return HOVERCRAFT;
        if (normalized.contains("BOAT") || normalized.contains("SHIP") || normalized.contains("YACHT") || normalized.contains("JETSKI")) return BOAT;
        if (normalized.contains("BIKE") || normalized.contains("MOTOR") || normalized.contains("CYCLE") || normalized.contains("SCOOTER")) return BIKE;
        if (normalized.contains("TANK") || normalized.contains("APC") || normalized.contains("ARTILLERY")) return TANK;
        if (normalized.contains("DRILL") || normalized.contains("MINER") || normalized.contains("TUNNEL")) return DRILL;
        if (normalized.contains("FORKLIFT") || normalized.contains("TOW") || normalized.contains("CRANE") || normalized.contains("TRACTOR")) return FORKLIFT;
        return CAR;
    }
}
