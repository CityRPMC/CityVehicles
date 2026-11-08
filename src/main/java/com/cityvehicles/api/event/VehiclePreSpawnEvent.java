package com.cityvehicles.api.event;

import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class VehiclePreSpawnEvent extends Event implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final OwnedVehicle ownedVehicle;
    private final VehicleTemplate template;
    private final Player spawner;
    private Location spawnLocation;
    private boolean cancelled;

    public VehiclePreSpawnEvent(OwnedVehicle ownedVehicle, VehicleTemplate template, @Nullable Player spawner, Location spawnLocation) {
        this.ownedVehicle = ownedVehicle;
        this.template = template;
        this.spawner = spawner;
        this.spawnLocation = spawnLocation;
    }

    public OwnedVehicle getOwnedVehicle() {
        return ownedVehicle;
    }

    public VehicleTemplate getTemplate() {
        return template;
    }

    @Nullable
    public Player getSpawner() {
        return spawner;
    }

    public Location getSpawnLocation() {
        return spawnLocation;
    }

    public void setSpawnLocation(Location spawnLocation) {
        this.spawnLocation = spawnLocation;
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
