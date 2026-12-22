package com.cityvehicles.transit;

import com.cityvehicles.api.transit.TransitRouteApi;
import com.cityvehicles.api.transit.TransitStationArriveEvent;
import com.cityvehicles.api.transit.TransitStationDepartEvent;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.render.VehicleRenderer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Manages smooth waypoint transit routes, station dwells, automatic sliding doors,
 * and autonomous driverless loops for trams, metros, monorails, streetcars, gondolas, and buses.
 */
public class TransitRouteManager implements TransitRouteApi {

    private static final double KMH_TO_BLOCKS_PER_TICK = 1.0 / 72.0;

    private final VehicleManager vehicleManager;
    private final VehicleRenderer renderer;
    private final Path routesFile;
    private final Logger logger;

    private final Map<String, TransitRoute> routes = new ConcurrentHashMap<>();
    private final Map<UUID, ActiveVehicle> activeShuttles = new ConcurrentHashMap<>();

    public TransitRouteManager(VehicleManager vehicleManager, VehicleRenderer renderer, Path dataFolder, Logger logger) {
        this.vehicleManager = vehicleManager;
        this.renderer = renderer;
        this.routesFile = dataFolder.resolve("routes.yml");
        this.logger = logger;
    }

    public void load() {
        routes.clear();
        if (!Files.isRegularFile(routesFile)) return;
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(routesFile.toFile());
            ConfigurationSection root = yaml.getConfigurationSection("routes");
            if (root == null) return;
            for (String routeId : root.getKeys(false)) {
                ConfigurationSection rs = root.getConfigurationSection(routeId);
                if (rs == null) continue;
                String worldName = rs.getString("world", "world");
                boolean loop = rs.getBoolean("loop", true);
                double speed = rs.getDouble("speed-kmh", 36.0);
                List<TransitRoute.Waypoint> waypoints = new ArrayList<>();
                for (Map<?, ?> raw : rs.getMapList("waypoints")) {
                    double x = toDouble(raw.get("x"), 0.0);
                    double y = toDouble(raw.get("y"), 64.0);
                    double z = toDouble(raw.get("z"), 0.0);
                    String sid = raw.get("station-id") != null ? String.valueOf(raw.get("station-id")) : null;
                    String sname = raw.get("station-name") != null ? String.valueOf(raw.get("station-name")) : null;
                    int dwell = (int) toDouble(raw.get("dwell-seconds"), 0);
                    waypoints.add(new TransitRoute.Waypoint(x, y, z, sid, sname, Math.max(0, dwell)));
                }
                TransitRoute route = new TransitRoute(routeId.toLowerCase(Locale.ROOT), worldName, loop, speed, waypoints);
                routes.put(route.id(), route);
            }
            if (logger != null && !routes.isEmpty()) {
                logger.info("Loaded " + routes.size() + " transit routes from routes.yml.");
            }
        } catch (Exception e) {
            if (logger != null) {
                logger.warning("Failed to load routes.yml: " + e.getMessage());
            }
        }
    }

    public void save() {
        try {
            Files.createDirectories(routesFile.getParent());
            YamlConfiguration yaml = new YamlConfiguration();
            for (TransitRoute route : routes.values()) {
                String base = "routes." + route.id();
                yaml.set(base + ".world", route.worldName());
                yaml.set(base + ".loop", route.loop());
                yaml.set(base + ".speed-kmh", route.speedLimitKmh());
                List<Map<String, Object>> list = new ArrayList<>();
                for (TransitRoute.Waypoint wp : route.waypoints()) {
                    Map<String, Object> map = new LinkedHashMap<>();
                    map.put("x", round2(wp.x()));
                    map.put("y", round2(wp.y()));
                    map.put("z", round2(wp.z()));
                    if (wp.isStation()) {
                        map.put("station-id", wp.stationId());
                        map.put("station-name", wp.stationName() != null ? wp.stationName() : wp.stationId());
                        map.put("dwell-seconds", wp.dwellSeconds());
                    }
                    list.add(map);
                }
                yaml.set(base + ".waypoints", list);
            }
            yaml.save(routesFile.toFile());
        } catch (IOException e) {
            if (logger != null) {
                logger.warning("Failed to save routes.yml: " + e.getMessage());
            }
        }
    }

    public TransitRoute createRoute(String id, String worldName, boolean loop, double speedKmh) {
        String key = id.trim().toLowerCase(Locale.ROOT);
        TransitRoute route = new TransitRoute(key, worldName, loop, speedKmh, List.of());
        routes.put(key, route);
        save();
        return route;
    }

    public boolean addWaypoint(String routeId, TransitRoute.Waypoint wp) {
        TransitRoute existing = routes.get(routeId.toLowerCase(Locale.ROOT));
        if (existing == null) return false;
        List<TransitRoute.Waypoint> next = new ArrayList<>(existing.waypoints());
        next.add(wp);
        routes.put(existing.id(), new TransitRoute(existing.id(), existing.worldName(), existing.loop(), existing.speedLimitKmh(), next));
        save();
        return true;
    }

    public boolean deleteRoute(String routeId) {
        String key = routeId.toLowerCase(Locale.ROOT);
        TransitRoute removed = routes.remove(key);
        if (removed == null) return false;
        for (ActiveVehicle s : new ArrayList<>(activeShuttles.values())) {
            if (key.equals(s.getActiveRouteId())) {
                despawnShuttle(s.getVehicleUuid());
            }
        }
        save();
        return true;
    }

    @Override
    public Collection<TransitRoute> getRoutes() {
        return Collections.unmodifiableCollection(routes.values());
    }

    @Override
    public Optional<TransitRoute> getRoute(String routeId) {
        if (routeId == null) return Optional.empty();
        return Optional.ofNullable(routes.get(routeId.toLowerCase(Locale.ROOT)));
    }

    @Override
    public List<TransitRoute.Station> getAllStations() {
        List<TransitRoute.Station> out = new ArrayList<>();
        for (TransitRoute r : routes.values()) {
            out.addAll(r.extractStations());
        }
        return out;
    }

    @Override
    public Collection<ActiveVehicle> getActiveShuttles() {
        return Collections.unmodifiableCollection(activeShuttles.values());
    }

    @Override
    public Optional<ActiveVehicle> spawnAutonomousShuttle(String routeId, String templateId) {
        TransitRoute route = routes.get(routeId.toLowerCase(Locale.ROOT));
        if (route == null || route.waypoints().size() < 2) return Optional.empty();
        VehicleTemplate template = vehicleManager.getTemplate(templateId).orElse(null);
        if (template == null) return Optional.empty();
        World world = Bukkit.getWorld(route.worldName());
        if (world == null) return Optional.empty();

        double[] start = route.interpolate(0, 0.0);
        Location spawnLoc = new Location(world, start[0], start[1], start[2], (float) start[3], 0f);
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), template.id(), null);
        ov.setCustomName(template.displayName() + " [" + route.id() + "]");
        ov.setCurrentFuel(template.stats().baseFuelTankLiters());
        ov.setCurrentHealth(template.stats().maxHealth());
        ov.setLocked(false);

        ActiveVehicle shuttle = vehicleManager.spawnTransientVehicle(ov, template, spawnLoc);
        shuttle.setAutonomousTransit(true);
        shuttle.setActiveRouteId(route.id());
        shuttle.setActiveRouteSegment(0);
        shuttle.setRouteSegmentT(0.0);
        shuttle.setStationDwellUntilTick(0L);
        activeShuttles.put(shuttle.getVehicleUuid(), shuttle);
        return Optional.of(shuttle);
    }

    @Override
    public boolean despawnShuttle(UUID vehicleUuid) {
        ActiveVehicle removed = activeShuttles.remove(vehicleUuid);
        if (removed == null) return false;
        vehicleManager.removeTransientVehicle(vehicleUuid);
        return true;
    }

    public void despawnAll() {
        for (UUID id : new ArrayList<>(activeShuttles.keySet())) {
            despawnShuttle(id);
        }
    }

    /** 20Hz autonomous shuttle loop (minimal CPU: simple linear lerp + station dwell). */
    public void tickAutonomousShuttles() {
        for (ActiveVehicle shuttle : activeShuttles.values()) {
            String rid = shuttle.getActiveRouteId();
            TransitRoute route = rid != null ? routes.get(rid) : null;
            if (route == null || route.waypoints().size() < 2) continue;

            Location loc = shuttle.getLocation();
            World world = loc.getWorld();
            if (world == null || !world.isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4)) continue;

            long tick = shuttle.incrementAndGetTick();
            shuttle.stepDoorSlide();

            // Dwelling at a station
            if (shuttle.getStationDwellUntilTick() > 0L) {
                shuttle.setCurrentSpeedKmh(0.0);
                if (tick >= shuttle.getStationDwellUntilTick()) {
                    TransitRoute.Waypoint cur = route.waypoints().get(shuttle.getActiveRouteSegment());
                    shuttle.setStationDwellUntilTick(0L);
                    shuttle.setDoorsOpen(false);
                    if (cur.isStation()) {
                        Bukkit.getPluginManager().callEvent(new TransitStationDepartEvent(shuttle, route, cur));
                    }
                    world.playSound(loc, Sound.BLOCK_NOTE_BLOCK_CHIME, 0.7f, 1.3f);
                }
                renderer.updateTransforms(shuttle, 0.05);
                continue;
            }

            int seg = shuttle.getActiveRouteSegment();
            double segLen = Math.max(0.25, route.segmentLength(seg));
            double targetSpeed = route.speedLimitKmh();
            int nextIdx = route.nextWaypointIndex(seg);
            if (nextIdx < 0) {
                shuttle.setCurrentSpeedKmh(0.0);
                renderer.updateTransforms(shuttle, 0.05);
                continue;
            }

            double nextT = shuttle.getRouteSegmentT() + (targetSpeed * KMH_TO_BLOCKS_PER_TICK) / segLen;
            if (nextT >= 1.0) {
                shuttle.setActiveRouteSegment(nextIdx);
                shuttle.setRouteSegmentT(0.0);
                TransitRoute.Waypoint arrived = route.waypoints().get(nextIdx);
                double[] pos = route.interpolate(nextIdx, 0.0);
                shuttle.setLocation(new Location(world, pos[0], pos[1], pos[2], (float) pos[3], 0f));
                if (arrived.isStation() && arrived.dwellSeconds() > 0) {
                    shuttle.setCurrentSpeedKmh(0.0);
                    shuttle.setDoorsOpen(true);
                    shuttle.setStationDwellUntilTick(tick + arrived.dwellSeconds() * 20L);
                    Bukkit.getPluginManager().callEvent(new TransitStationArriveEvent(shuttle, route, arrived));
                    world.playSound(shuttle.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 0.8f, 1.15f);
                }
            } else {
                shuttle.setRouteSegmentT(nextT);
                shuttle.setCurrentSpeedKmh(targetSpeed);
                shuttle.setWheelSpinAngleDeg(shuttle.getWheelSpinAngleDeg() + (float) (targetSpeed * KMH_TO_BLOCKS_PER_TICK * 48.0));
                double[] pos = route.interpolate(seg, nextT);
                shuttle.setLocation(new Location(world, pos[0], pos[1], pos[2], (float) pos[3], 0f));
            }
            renderer.updateTransforms(shuttle, 0.05);
        }
    }

    private static double toDouble(Object o, double def) {
        if (o instanceof Number n) return n.doubleValue();
        try {
            return o != null ? Double.parseDouble(String.valueOf(o)) : def;
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
