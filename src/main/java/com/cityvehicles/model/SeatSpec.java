package com.cityvehicles.model;

/**
 * Defines a driver or passenger seat offset relative to the vehicle center and optional bone attachment.
 */
public record SeatSpec(
        String id,
        int index,
        boolean driver,
        double xOffset,
        double yOffset,
        double zOffset,
        float yawOffset,
        String parentBone
) {
    public SeatSpec {
        if (id == null || id.isBlank()) {
            id = driver ? "p_driver" : "p_seat" + index;
        }
        if (parentBone == null || parentBone.isBlank()) {
            parentBone = id;
        }
    }
}
