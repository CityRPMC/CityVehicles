package com.cityvehicles.model;

import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Represents a personal or shared team/faction/company garage with customizable roles and 16 granular permissions.
 */
public class Garage {
    private final String name;
    private String displayName;
    private UUID ownerUuid;
    private boolean personal;
    private final Map<String, EnumSet<GaragePermission>> roles = new LinkedHashMap<>();
    private final Map<UUID, String> memberRoles = new LinkedHashMap<>();
    private final Set<UUID> vehicleUuids = new LinkedHashSet<>();

    public Garage(String name, String displayName, UUID ownerUuid, boolean personal) {
        this.name = name;
        this.displayName = displayName != null ? displayName : name;
        this.ownerUuid = ownerUuid;
        this.personal = personal;
        initDefaultRoles();
        if (ownerUuid != null) {
            memberRoles.put(ownerUuid, "owner");
        }
    }

    private void initDefaultRoles() {
        roles.put("default", EnumSet.noneOf(GaragePermission.class));
        roles.put("member", EnumSet.of(
                GaragePermission.RIDE,
                GaragePermission.OPEN_TRUNK,
                GaragePermission.LOCK,
                GaragePermission.SPAWN,
                GaragePermission.REPAIR,
                GaragePermission.REMOVE
        ));
        roles.put("manager", EnumSet.of(
                GaragePermission.RIDE,
                GaragePermission.OPEN_TRUNK,
                GaragePermission.LOCK,
                GaragePermission.SPAWN,
                GaragePermission.REPAIR,
                GaragePermission.REMOVE,
                GaragePermission.BUY,
                GaragePermission.UPGRADE,
                GaragePermission.TUNE,
                GaragePermission.VEHICLE_RENAME,
                GaragePermission.MANAGE_MEMBERS
        ));
        roles.put("owner", EnumSet.allOf(GaragePermission.class));
    }

    public String getName() {
        return name;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public UUID getOwnerUuid() {
        return ownerUuid;
    }

    public void setOwnerUuid(UUID ownerUuid) {
        this.ownerUuid = ownerUuid;
    }

    public boolean isPersonal() {
        return personal;
    }

    public void setPersonal(boolean personal) {
        this.personal = personal;
    }

    public Map<String, EnumSet<GaragePermission>> getRoles() {
        return roles;
    }

    public Map<UUID, String> getMemberRoles() {
        return memberRoles;
    }

    public Set<UUID> getVehicleUuids() {
        return Collections.synchronizedSet(vehicleUuids);
    }

    public boolean hasPermission(UUID playerUuid, GaragePermission permission) {
        if (playerUuid == null) {
            return false;
        }
        if (playerUuid.equals(ownerUuid)) {
            return true;
        }
        String roleName = memberRoles.get(playerUuid);
        if (roleName == null) {
            return false;
        }
        EnumSet<GaragePermission> perms = roles.get(roleName);
        if (perms == null) {
            perms = roles.get("default");
        }
        return perms != null && perms.contains(permission);
    }
}
