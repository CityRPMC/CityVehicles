package com.cityvehicles.api.event;

import com.cityvehicles.model.ActiveVehicle;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

public class VehicleDespawnEvent extends Event implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final ActiveVehicle activeVehicle;
    private final DespawnReason reason;
    private boolean cancelled;

    public enum DespawnReason {
        RETURNED_TO_GARAGE,
        CHUNK_UNLOADED,
        IMPOUNDED,
        DESTROYED,
        PLUGIN_SHUTDOWN,
        ADMIN_REMOVED
    }

    public VehicleDespawnEvent(ActiveVehicle activeVehicle, DespawnReason reason) {
        this.activeVehicle = activeVehicle;
        this.reason = reason;
    }

    public ActiveVehicle getActiveVehicle() {
        return activeVehicle;
    }

    public DespawnReason getReason() {
        return reason;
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
