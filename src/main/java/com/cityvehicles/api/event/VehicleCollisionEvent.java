package com.cityvehicles.api.event;

import com.cityvehicles.model.ActiveVehicle;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class VehicleCollisionEvent extends Event implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final ActiveVehicle activeVehicle;
    private final double impactSpeedKmh;
    private final Location impactLocation;
    private final Entity hitEntity;
    private double vehicleDamage;
    private double entityDamage;
    private boolean cancelled;

    public VehicleCollisionEvent(ActiveVehicle activeVehicle, double impactSpeedKmh, Location impactLocation,
                                 @Nullable Entity hitEntity, double vehicleDamage, double entityDamage) {
        this.activeVehicle = activeVehicle;
        this.impactSpeedKmh = impactSpeedKmh;
        this.impactLocation = impactLocation;
        this.hitEntity = hitEntity;
        this.vehicleDamage = vehicleDamage;
        this.entityDamage = entityDamage;
    }

    public ActiveVehicle getActiveVehicle() {
        return activeVehicle;
    }

    public double getImpactSpeedKmh() {
        return impactSpeedKmh;
    }

    public Location getImpactLocation() {
        return impactLocation;
    }

    @Nullable
    public Entity getHitEntity() {
        return hitEntity;
    }

    public double getVehicleDamage() {
        return vehicleDamage;
    }

    public void setVehicleDamage(double vehicleDamage) {
        this.vehicleDamage = Math.max(0.0, vehicleDamage);
    }

    public double getEntityDamage() {
        return entityDamage;
    }

    public void setEntityDamage(double entityDamage) {
        this.entityDamage = Math.max(0.0, entityDamage);
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(boolean cancelled) {
        this.cancelled = cancelled;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
