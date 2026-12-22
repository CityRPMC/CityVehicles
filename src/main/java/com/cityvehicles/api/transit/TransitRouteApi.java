package com.cityvehicles.api.transit;

import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.transit.TransitRoute;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Public service interface registered on {@code Bukkit.getServicesManager()} for {@code CityTravel}
 * and third-party plugins to inspect transit routes, stations, and autonomous shuttles.
 */
public interface TransitRouteApi {

    Collection<TransitRoute> getRoutes();

    Optional<TransitRoute> getRoute(String routeId);

    List<TransitRoute.Station> getAllStations();

    Collection<ActiveVehicle> getActiveShuttles();

    Optional<ActiveVehicle> spawnAutonomousShuttle(String routeId, String templateId);

    boolean despawnShuttle(UUID vehicleUuid);
}
