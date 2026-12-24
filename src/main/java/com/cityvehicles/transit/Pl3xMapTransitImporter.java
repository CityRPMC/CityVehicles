package com.cityvehicles.transit;

import com.cityvehicles.traffic.RoadNode;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure JSON importer & exporter bridging Pl3xMap marker layers with CityVehicles'
 * street {@link RoadNode} graph and bus {@link TransitRoute} definitions.
 */
public final class Pl3xMapTransitImporter {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public record Pl3xStop(String key, String label, String image, double x, double z) {
        public boolean isBusStop() {
            return image != null && image.toLowerCase(Locale.ROOT).contains("bus");
        }
    }

    private Pl3xMapTransitImporter() {}

    /**
     * Parses a Pl3xMap {@code transit.json} marker file into deduplicated stops.
     * When {@code busOnly} is {@code true}, only {@code busmenu} stops are kept (Metro/train markers stay instant).
     */
    public static List<Pl3xStop> parseTransitMarkerJson(String json, boolean busOnly) {
        List<Pl3xStop> out = new ArrayList<>();
        if (json == null || json.isBlank()) return out;

        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        JsonArray markers = root.has("markers") && root.get("markers").isJsonArray()
                ? root.getAsJsonArray("markers")
                : new JsonArray();

        Set<String> seenKeys = new HashSet<>();
        Set<String> seenCoords = new HashSet<>();
        for (JsonElement el : markers) {
            if (!el.isJsonObject()) continue;
            JsonObject marker = el.getAsJsonObject();
            String type = marker.has("type") ? marker.get("type").getAsString() : "";
            if (!"icon".equalsIgnoreCase(type)) continue;
            if (!marker.has("data") || !marker.get("data").isJsonObject()) continue;

            JsonObject data = marker.getAsJsonObject("data");
            String key = data.has("key") ? data.get("key").getAsString().trim() : "";
            String image = data.has("image") ? data.get("image").getAsString().trim() : "";
            if (busOnly && !image.toLowerCase(Locale.ROOT).contains("bus")) continue;
            if (!data.has("point") || !data.get("point").isJsonObject()) continue;

            JsonObject point = data.getAsJsonObject("point");
            double x = point.has("x") ? point.get("x").getAsDouble() : 0.0;
            double z = point.has("z") ? point.get("z").getAsDouble() : 0.0;

            String coordKey = Math.round(x) + ":" + Math.round(z);
            if ((!key.isEmpty() && !seenKeys.add(key.toLowerCase(Locale.ROOT))) || !seenCoords.add(coordKey)) {
                continue;
            }

            String label = key;
            if (marker.has("options") && marker.get("options").isJsonObject()) {
                JsonObject opts = marker.getAsJsonObject("options");
                if (opts.has("tooltip") && opts.get("tooltip").isJsonObject()) {
                    JsonObject tt = opts.getAsJsonObject("tooltip");
                    if (tt.has("content") && !tt.get("content").isJsonNull()) {
                        label = tt.get("content").getAsString().trim();
                    }
                }
            }
            out.add(new Pl3xStop(key.isEmpty() ? ("stop_" + out.size()) : key, label, image, x, z));
        }
        return out;
    }

    /**
     * Exports connected {@link RoadNode} edges and {@link TransitRoute} loops as a Pl3xMap-compatible
     * marker layer JSON ({@code cityvehicles_roads.json}) for visual inspection on the web map.
     */
    public static String exportRoadGraphToPl3xMapJson(
            String worldName,
            Collection<RoadNode> nodes,
            Collection<TransitRoute> routes
    ) {
        JsonObject root = new JsonObject();
        root.addProperty("key", "cityvehicles_roads");
        root.addProperty("label", "CityVehicles Roads & Buses");
        root.addProperty("updateInterval", 30);
        root.addProperty("showControls", true);
        root.addProperty("defaultHidden", true);
        root.addProperty("priority", 15);
        root.addProperty("zIndex", 450);

        JsonArray markers = new JsonArray();
        Map<String, RoadNode> nodeMap = new HashMap<>();
        if (nodes != null) {
            for (RoadNode n : nodes) {
                if (worldName != null && !worldName.equalsIgnoreCase(n.worldName())) continue;
                nodeMap.put(n.id(), n);
            }
            for (RoadNode n : nodeMap.values()) {
                JsonObject circle = new JsonObject();
                circle.addProperty("type", "circle");
                JsonObject data = new JsonObject();
                data.addProperty("key", "cv_node_" + n.id());
                data.add("point", pointObj(n.x(), n.z()));
                data.addProperty("radius", n.stopNode() ? 2.5 : 1.5);
                circle.add("data", data);
                JsonObject opts = new JsonObject();
                opts.addProperty("strokeColor", n.stopNode() ? "#FF5252" : "#00E5FF");
                opts.addProperty("fillColor", n.stopNode() ? "#FF5252" : "#00E5FF");
                JsonObject tt = new JsonObject();
                tt.addProperty("content", n.id() + (n.stopNode() ? " (STOP)" : "") + " · " + Math.round(n.speedLimitKmh()) + " km/h");
                opts.add("tooltip", tt);
                circle.add("options", opts);
                markers.add(circle);

                for (String nextId : n.nextNodeIds()) {
                    RoadNode next = nodeMap.get(nextId);
                    if (next == null) continue;
                    JsonObject line = new JsonObject();
                    line.addProperty("type", "polyline");
                    JsonObject ldata = new JsonObject();
                    ldata.addProperty("key", "cv_edge_" + n.id() + "_" + next.id());
                    JsonArray pts = new JsonArray();
                    pts.add(pointObj(n.x(), n.z()));
                    pts.add(pointObj(next.x(), next.z()));
                    ldata.add("points", pts);
                    line.add("data", ldata);
                    JsonObject lopts = new JsonObject();
                    lopts.addProperty("strokeColor", "#00BCD4");
                    lopts.addProperty("strokeWeight", 2);
                    line.add("options", lopts);
                    markers.add(line);
                }
            }
        }

        if (routes != null) {
            for (TransitRoute r : routes) {
                if (worldName != null && !worldName.equalsIgnoreCase(r.worldName())) continue;
                if (r.waypoints().size() < 2) continue;
                JsonObject poly = new JsonObject();
                poly.addProperty("type", "polyline");
                JsonObject rdata = new JsonObject();
                rdata.addProperty("key", "cv_route_" + r.id());
                JsonArray pts = new JsonArray();
                for (TransitRoute.Waypoint wp : r.waypoints()) {
                    pts.add(pointObj(wp.x(), wp.z()));
                }
                if (r.loop()) {
                    TransitRoute.Waypoint first = r.waypoints().getFirst();
                    pts.add(pointObj(first.x(), first.z()));
                }
                rdata.add("points", pts);
                poly.add("data", rdata);
                JsonObject ropts = new JsonObject();
                ropts.addProperty("strokeColor", "#FFB300");
                ropts.addProperty("strokeWeight", 4);
                JsonObject tt = new JsonObject();
                tt.addProperty("content", "Bus Route: " + r.id());
                ropts.add("tooltip", tt);
                poly.add("options", ropts);
                markers.add(poly);
            }
        }

        root.add("markers", markers);
        return GSON.toJson(root);
    }

    private static JsonObject pointObj(double x, double z) {
        JsonObject p = new JsonObject();
        p.addProperty("x", Math.round(x * 100.0) / 100.0);
        p.addProperty("z", Math.round(z * 100.0) / 100.0);
        return p;
    }
}
