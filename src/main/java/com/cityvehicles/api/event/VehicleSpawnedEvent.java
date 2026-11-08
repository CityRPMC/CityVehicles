package com.cityvehicles.api.event;

import com.cityvehicles.model.ActiveVehicle;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class VehicleSpawnedEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final ActiveVehicle activeVehicle;
    private final Player spawner;

    public VehicleSpawnedEvent(ActiveVehicle activeVehicle, @Nullable Player spawner) {
        this.activeVehicle = activeVehicle;
        this.spawner = spawner;
    }

    public ActiveVehicle getActiveVehicle() {
        return activeVehicle;
    }

    @Nullable
    public Player getSpawner() {
        return spawner;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
