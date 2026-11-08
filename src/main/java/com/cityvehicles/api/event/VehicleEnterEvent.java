package com.cityvehicles.api.event;

import com.cityvehicles.model.ActiveVehicle;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

public class VehicleEnterEvent extends Event implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final ActiveVehicle activeVehicle;
    private final Player player;
    private final int seatIndex;
    private boolean cancelled;

    public VehicleEnterEvent(ActiveVehicle activeVehicle, Player player, int seatIndex) {
        this.activeVehicle = activeVehicle;
        this.player = player;
        this.seatIndex = seatIndex;
    }

    public ActiveVehicle getActiveVehicle() {
        return activeVehicle;
    }

    public Player getPlayer() {
        return player;
    }

    public int getSeatIndex() {
        return seatIndex;
    }

    public boolean isDriverSeat() {
        return seatIndex == 0;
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
