package com.cityvehicles.transit;

import java.util.ArrayList;
import java.util.List;

/**
 * Smooth waypoint route definition for trams, metros, monorails, streetcars, gondolas, and buses.
 * Designed for direct integration with {@code CityTravel} via {@code TransitRouteApi}.
 */
public record TransitRoute(
        String id,
        String worldName,
        boolean loop,
        double speedLimitKmh,
        List<Waypoint> waypoints
) {
    public TransitRoute {
        waypoints = waypoints == null ? List.of() : List.copyOf(waypoints);
        if (speedLimitKmh <= 1.0) {
            speedLimitKmh = 36.0;
        }
    }

    public record Waypoint(
            double x,
            double y,
            double z,
            String stationId,
            String stationName,
            int dwellSeconds
    ) {
        public boolean isStation() {
            return stationId != null && !stationId.isBlank();
        }
    }

    public record Station(
            String routeId,
            String stationId,
            String stationName,
            String worldName,
            double x,
            double y,
            double z
    ) {}

    public List<Station> extractStations() {
        List<Station> out = new ArrayList<>();
        for (Waypoint wp : waypoints) {
            if (wp.isStation()) {
                out.add(new Station(id, wp.stationId(),
                        wp.stationName() != null ? wp.stationName() : wp.stationId(),
                        worldName, wp.x(), wp.y(), wp.z()));
            }
        }
        return out;
    }

    /** Returns the next waypoint index after {@code index}, or -1 if a non-loop route has ended. */
    public int nextWaypointIndex(int index) {
        if (waypoints.size() < 2) return -1;
        int next = index + 1;
        if (next < waypoints.size()) return next;
        return loop ? 0 : -1;
    }

    /** Interpolates world position and yaw between waypoint {@code segIdx} and the following waypoint. */
    public double[] interpolate(int segIdx, double t) {
        Waypoint a = waypoints.get(segIdx);
        int nextIdx = nextWaypointIndex(segIdx);
        if (nextIdx < 0) {
            return new double[]{a.x(), a.y(), a.z(), 0.0};
        }
        Waypoint b = waypoints.get(nextIdx);
        double clamped = Math.max(0.0, Math.min(1.0, t));
        double x = a.x() + (b.x() - a.x()) * clamped;
        double y = a.y() + (b.y() - a.y()) * clamped;
        double z = a.z() + (b.z() - a.z()) * clamped;
        double yaw = Math.toDegrees(Math.atan2(-(b.x() - a.x()), (b.z() - a.z())));
        return new double[]{x, y, z, yaw};
    }

    public double segmentLength(int segIdx) {
        int nextIdx = nextWaypointIndex(segIdx);
        if (nextIdx < 0) return 0.0;
        Waypoint a = waypoints.get(segIdx);
        Waypoint b = waypoints.get(nextIdx);
        double dx = b.x() - a.x();
        double dy = b.y() - a.y();
        double dz = b.z() - a.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
