package com.cityvehicles.model;

/**
 * All 16 granular garage role permissions from VehiclesPlus, preserved 1:1 during migration.
 */
public enum GaragePermission {
    RIDE("ride", "Drive or ride as passenger"),
    OPEN_TRUNK("openTrunk", "Open vehicle trunk storage"),
    LOCK("lock", "Lock and unlock doors"),
    SPAWN("spawn", "Spawn vehicle from garage"),
    REPAIR("repair", "Repair broken or damaged vehicles"),
    REMOVE("remove", "Despawn vehicle back to garage"),
    BUY("buy", "Purchase vehicles into this garage"),
    UPGRADE("upgrade", "Purchase engine, tank, and handling upgrades"),
    TUNE("tune", "Repaint, change rims, and toggle drift tuning"),
    VEHICLE_RENAME("vehicleRename", "Rename vehicles in garage"),
    DELETE("delete", "Scrap or delete vehicles"),
    TRANSFER_VEHICLE("transferVehicle", "Transfer vehicle ownership"),
    MANAGE_MEMBERS("manageMembers", "Add or kick garage members"),
    MANAGE_ROLES("manageRoles", "Create and edit garage roles"),
    RENAME("rename", "Rename this garage"),
    DELETE_GARAGE("deleteGarage", "Delete the entire garage");

    private final String jsonKey;
    private final String description;

    GaragePermission(String jsonKey, String description) {
        this.jsonKey = jsonKey;
        this.description = description;
    }

    public String getJsonKey() {
        return jsonKey;
    }

    public String getDescription() {
        return description;
    }

    public static GaragePermission fromJsonKey(String key) {
        for (GaragePermission perm : values()) {
            if (perm.jsonKey.equalsIgnoreCase(key) || perm.name().equalsIgnoreCase(key)) {
                return perm;
            }
        }
        return null;
    }
}
