package com.cityvehicles.traffic;

import java.util.ArrayList;
import java.util.List;

/**
 * A directed node in the street graph for ultra-low-CPU ambient NPC road traffic.
 */
public record RoadNode(
        String id,
        String worldName,
        double x,
        double y,
        double z,
        double speedLimitKmh,
        boolean stopNode,
        List<String> nextNodeIds
) {
    public RoadNode {
        nextNodeIds = nextNodeIds == null ? new ArrayList<>() : new ArrayList<>(nextNodeIds);
        if (speedLimitKmh <= 1.0) {
            speedLimitKmh = 38.0;
        }
    }

    public double distanceSquared(double ox, double oy, double oz) {
        double dx = x - ox;
        double dy = y - oy;
        double dz = z - oz;
        return dx * dx + dy * dy + dz * dz;
    }
}
