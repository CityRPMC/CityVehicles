package com.cityvehicles.api.transit;

import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.transit.TransitRoute;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

public class TransitStationArriveEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();

    private final ActiveVehicle shuttle;
    private final TransitRoute route;
    private final TransitRoute.Waypoint station;

    public TransitStationArriveEvent(ActiveVehicle shuttle, TransitRoute route, TransitRoute.Waypoint station) {
        this.shuttle = shuttle;
        this.route = route;
        this.station = station;
    }

    public ActiveVehicle getShuttle() {
        return shuttle;
    }

    public TransitRoute getRoute() {
        return route;
    }

    public TransitRoute.Waypoint getStation() {
        return station;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
