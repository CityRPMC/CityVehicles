package com.cityvehicles.permission;

import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import org.bukkit.entity.Player;

/**
 * Pluggable access override consulted by {@link CityPermissions} before normal ownership rules.
 * Used by the P2P agreement framework so a rented-out car is usable only by the renter, and so
 * vehicles under contract cannot have their title sold, moved, or deleted (anti-scam).
 */
public interface VehicleAccessPolicy {

    /** Return {@code TRUE}/{@code FALSE} to override access, or {@code null} to fall through. */
    Boolean overrideAccess(Player player, OwnedVehicle vehicle, GaragePermission permission);

    /** Return {@code TRUE}/{@code FALSE} to override driver-seat rights, or {@code null} to fall through. */
    Boolean overrideDrive(Player player, OwnedVehicle vehicle);

    /** True when the vehicle's title may not be sold, transferred, moved between garages, re-plated, or deleted. */
    boolean isTitleLocked(OwnedVehicle vehicle);

    /** Human-readable reason shown to players when an action is blocked by {@link #isTitleLocked}. */
    String describeLock(OwnedVehicle vehicle);
}
