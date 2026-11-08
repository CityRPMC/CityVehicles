package com.cityvehicles.api;

import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

/**
 * Clean public developer API for CityVehicles.
 * Provides hooks for CityCrime (seat/prisoner locking, hotwire checks),
 * CityPolice (wheel clamps, impound lot, emergency sirens),
 * and CityCorp (showroom display vehicles, custom blueprint compilation).
 */
public interface VehiclesAPI {

    /**
     * O(1) lookup of an active spawned vehicle from any of its constituent Display, Interaction, or Seat entities.
     */
    Optional<ActiveVehicle> getVehicleByEntity(Entity entity);

    /**
     * Lookup an active spawned vehicle by its persistent vehicle UUID.
     */
    Optional<ActiveVehicle> getActiveVehicle(UUID vehicleUuid);

    /**
     * Get the vehicle a player is currently driving or riding in.
     */
    Optional<ActiveVehicle> getVehicleForPassenger(Player player);

    /**
     * Lookup a persistent OwnedVehicle record by UUID.
     */
    Optional<OwnedVehicle> getOwnedVehicle(UUID vehicleUuid);

    /**
     * Lookup a registered vehicle template/blueprint by ID.
     */
    Optional<VehicleTemplate> getTemplate(String templateId);

    /**
     * Register a new or compiled vehicle template at runtime.
     */
    void registerTemplate(VehicleTemplate template);

    /**
     * Return all registered vehicle templates.
     */
    Collection<VehicleTemplate> getAllTemplates();

    /**
     * Spawn an owned vehicle at the target location.
     */
    Optional<ActiveVehicle> spawnVehicle(OwnedVehicle ownedVehicle, Location location, Player spawner);

    /**
     * Despawn an active vehicle back to its garage.
     */
    boolean despawnVehicle(UUID vehicleUuid);

    /**
     * Force-seat an entity/player into a specific seat index, optionally locking the seat so they cannot dismount
     * via Shift (used for prisoner transport in CityCrime / CityPolice).
     */
    boolean seatPassenger(ActiveVehicle vehicle, Player passenger, int seatIndex, boolean lockSeat);

    /**
     * Lock or unlock a specific seat index (e.g. prisoner rear seat lock).
     */
    void setSeatLocked(ActiveVehicle vehicle, int seatIndex, boolean locked);

    /**
     * Apply or remove a police wheel clamp on a vehicle, immobilizing it until removed.
     */
    void setWheelClamped(OwnedVehicle vehicle, boolean clamped);

    /**
     * Impound a vehicle into the municipal impound lot with a reason. Despawns the vehicle if currently active.
     */
    void impoundVehicle(OwnedVehicle vehicle, String reason);

    /**
     * Release an impounded vehicle back to its owner's garage.
     */
    void releaseFromImpound(OwnedVehicle vehicle);

    /**
     * Toggle emergency sirens and red/blue lightbars on a vehicle.
     */
    void setSirensEnabled(ActiveVehicle vehicle, boolean enabled);

    /**
     * Spawn a persistent, non-driveable dealership showroom display vehicle that players can click to buy.
     */
    Optional<ActiveVehicle> spawnShowroomVehicle(String templateId, Location location, int paintRgb, double price);

    /**
     * Lookup a garage by name or player UUID.
     */
    Optional<Garage> getGarage(String garageName);
}
