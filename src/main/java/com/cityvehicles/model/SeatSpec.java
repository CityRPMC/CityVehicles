package com.cityvehicles.model;

/**
 * Defines a driver, passenger, or turret-gunner seat offset relative to the vehicle center
 * (and optional ModelEngine bone attachment).
 */
public record SeatSpec(
        String id,
        int index,
        boolean driver,
        double xOffset,
        double yOffset,
        double zOffset,
        float yawOffset,
        String controllingTurretId,
        String megBoneName
) {
    public SeatSpec {
        if (id == null || id.isBlank()) {
            id = driver ? "p_driver" : "p_seat" + index;
        }
        if (controllingTurretId != null && controllingTurretId.isBlank()) {
            controllingTurretId = null;
        }
        if (megBoneName != null && megBoneName.isBlank()) {
            megBoneName = null;
        }
    }

    public SeatSpec(String id, int index, boolean driver, double xOffset, double yOffset, double zOffset, float yawOffset) {
        this(id, index, driver, xOffset, yOffset, zOffset, yawOffset, null, null);
    }

    public boolean isTurretGunner() {
        return controllingTurretId != null;
    }
}
