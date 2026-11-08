package com.cityvehicles.api.event;

import com.cityvehicles.model.ActiveVehicle;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class VehicleLockStateChangeEvent extends Event implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final ActiveVehicle activeVehicle;
    private final Player actor;
    private final boolean newLockedState;
    private boolean cancelled;

    public VehicleLockStateChangeEvent(@Nullable ActiveVehicle activeVehicle, @Nullable Player actor, boolean newLockedState) {
        this.activeVehicle = activeVehicle;
        this.actor = actor;
        this.newLockedState = newLockedState;
    }

    @Nullable
    public ActiveVehicle getActiveVehicle() {
        return activeVehicle;
    }

    @Nullable
    public Player getActor() {
        return actor;
    }

    public boolean isNewLockedState() {
        return newLockedState;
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
