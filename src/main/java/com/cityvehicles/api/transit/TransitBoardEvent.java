package com.cityvehicles.api.transit;

import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.transit.TransitRoute;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

public class TransitBoardEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final ActiveVehicle shuttle;
    private final TransitRoute route;

    public TransitBoardEvent(Player player, ActiveVehicle shuttle, TransitRoute route) {
        this.player = player;
        this.shuttle = shuttle;
        this.route = route;
    }

    public Player getPlayer() {
        return player;
    }

    public ActiveVehicle getShuttle() {
        return shuttle;
    }

    public TransitRoute getRoute() {
        return route;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
