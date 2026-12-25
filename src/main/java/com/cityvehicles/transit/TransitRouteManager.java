package com.cityvehicles.transit;

import com.cityvehicles.api.transit.TransitBoardEvent;
import com.cityvehicles.api.transit.TransitRouteApi;
import com.cityvehicles.api.transit.TransitStationArriveEvent;
import com.cityvehicles.api.transit.TransitStationDepartEvent;
import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.integration.CityTravelBridge;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.render.VehicleRenderer;
import com.cityvehicles.traffic.RoadGraph;
import com.cityvehicles.traffic.RoadNode;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Manages live autonomous bus transit routes ({@code routes.yml}), persistent auto-respawn,
 * {@code CityTravel} network/fare sync (while keeping trains/metros instant), Pl3xMap bus-stop import,
 * passenger station HUD/announcements, and automatic low-TPS instant-travel fallback.
 */
public class TransitRouteManager implements TransitRouteApi {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final double KMH_TO_BLOCKS_PER_TICK = 1.0 / 72.0;

    public record RouteRuntimeConfig(
            String autoSpawnTemplate,
            int shuttleCount,
            String cityTravelNetwork,
            double fallbackFare
    ) {}

    private final VehicleManager vehicleManager;
    private final VehicleRenderer renderer;
    private final Path routesFile;
    private final Logger logger;

    private final Map<String, TransitRoute> routes = new ConcurrentHashMap<>();
    private final Map<String, RouteRuntimeConfig> routeMeta = new ConcurrentHashMap<>();
    private final Map<UUID, ActiveVehicle> activeShuttles = new ConcurrentHashMap<>();

    private CityTravelBridge cityTravelBridge;
    private EconomyBridge economy;
    private CityTaxesBridge taxesBridge;
    private MessageService messageService;

    private boolean cfgMonorailEnabled = false;
    private double cfgLowTpsTrigger = 16.5;
    private double cfgLowTpsResume = 18.5;
    private boolean cfgRespectCityTravelFares = true;
    private String cfgDefaultBusTemplate = "cv_city_bus";
    private double cfgDefaultBusSpeed = 36.0;
    private int cfgDefaultDwellSeconds = 6;
    private List<String> cfgTrainKeywords = List.of("train", "metro", "rail", "subway");

    private volatile boolean lowTpsInstantMode = false;
    private long tpsCheckCounter = 0L;
    private BukkitTask loopTask;
    private com.cityvehicles.ops.PerformanceMonitor performanceMonitor;

    public void setPerformanceMonitor(com.cityvehicles.ops.PerformanceMonitor performanceMonitor) {
        this.performanceMonitor = performanceMonitor;
    }

    public TransitRouteManager(VehicleManager vehicleManager, VehicleRenderer renderer, Path dataFolder, Logger logger) {
        this.vehicleManager = vehicleManager;
        this.renderer = renderer;
        this.routesFile = dataFolder.resolve("routes.yml");
        this.logger = logger;
    }

    public void setIntegrations(
            CityTravelBridge cityTravelBridge,
            EconomyBridge economy,
            CityTaxesBridge taxesBridge,
            MessageService messageService
    ) {
        this.cityTravelBridge = cityTravelBridge;
        this.economy = economy;
        this.taxesBridge = taxesBridge;
        this.messageService = messageService;
    }

    public void reloadConfig(FileConfiguration cfg) {
        if (cfg == null) return;
        this.cfgMonorailEnabled = cfg.getBoolean("transit.monorail-enabled", false);
        this.cfgLowTpsTrigger = cfg.getDouble("transit.low-tps-instant-threshold", 16.5);
        this.cfgLowTpsResume = Math.max(this.cfgLowTpsTrigger + 0.5, cfg.getDouble("transit.low-tps-resume-threshold", 18.5));
        this.cfgRespectCityTravelFares = cfg.getBoolean("transit.citytravel.respect-fares", true);
        this.cfgDefaultBusTemplate = cfg.getString("transit.default-bus-template", "cv_city_bus");
        this.cfgDefaultBusSpeed = Math.max(10.0, cfg.getDouble("transit.default-bus-speed-kmh", 36.0));
        this.cfgDefaultDwellSeconds = Math.max(1, cfg.getInt("transit.default-station-dwell-seconds", 6));
        List<String> kws = cfg.getStringList("transit.citytravel.train-network-keywords");
        this.cfgTrainKeywords = (kws == null || kws.isEmpty()) ? List.of("train", "metro", "rail", "subway") : List.copyOf(kws);
    }

    public boolean isMonorailEnabled() {
        return cfgMonorailEnabled;
    }

    public boolean isLowTpsInstantMode() {
        return lowTpsInstantMode;
    }

    public double getLowTpsTrigger() {
        return cfgLowTpsTrigger;
    }

    /** Pure testable hysteresis evaluator switching buses between live motion and instant station travel. */
    public static boolean evaluateLowTpsState(boolean currentlyLowTps, double currentTps, double triggerThreshold, double resumeThreshold) {
        if (!currentlyLowTps) {
            return currentTps < triggerThreshold;
        }
        return currentTps < resumeThreshold;
    }

    public void start(Plugin plugin) {
        stop();
        if (plugin == null) return;
        this.loopTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickAutonomousShuttles, 2L, 1L);
    }

    public void stop() {
        if (loopTask != null) {
            loopTask.cancel();
            loopTask = null;
        }
    }

    public void load() {
        routes.clear();
        routeMeta.clear();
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
                double speed = rs.getDouble("speed-kmh", cfgDefaultBusSpeed);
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
                String key = routeId.toLowerCase(Locale.ROOT);
                routes.put(key, new TransitRoute(key, worldName, loop, speed, waypoints));

                String autoTpl = rs.getString("auto-spawn-template");
                int shuttleCount = Math.max(1, rs.getInt("shuttle-count", 1));
                String ctNet = rs.getString("citytravel-network");
                double fare = Math.max(0.0, rs.getDouble("fare", 0.0));
                if ((autoTpl != null && !autoTpl.isBlank()) || (ctNet != null && !ctNet.isBlank()) || fare > 0.0) {
                    routeMeta.put(key, new RouteRuntimeConfig(
                            autoTpl != null && !autoTpl.isBlank() ? autoTpl : null,
                            shuttleCount,
                            ctNet != null && !ctNet.isBlank() ? ctNet : null,
                            fare
                    ));
                }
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
                RouteRuntimeConfig meta = routeMeta.get(route.id());
                if (meta != null) {
                    if (meta.autoSpawnTemplate() != null) yaml.set(base + ".auto-spawn-template", meta.autoSpawnTemplate());
                    yaml.set(base + ".shuttle-count", meta.shuttleCount());
                    if (meta.cityTravelNetwork() != null) yaml.set(base + ".citytravel-network", meta.cityTravelNetwork());
                    if (meta.fallbackFare() > 0.0) yaml.set(base + ".fare", meta.fallbackFare());
                }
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

    public boolean setAutoSpawn(String routeId, String templateId, int count) {
        String key = routeId.toLowerCase(Locale.ROOT);
        if (!routes.containsKey(key)) return false;
        RouteRuntimeConfig prev = routeMeta.getOrDefault(key, new RouteRuntimeConfig(null, 1, null, 0.0));
        String tpl = (templateId == null || templateId.isBlank() || "none".equalsIgnoreCase(templateId)) ? null : templateId.trim();
        routeMeta.put(key, new RouteRuntimeConfig(tpl, Math.max(1, Math.min(8, count)), prev.cityTravelNetwork(), prev.fallbackFare()));
        save();
        return true;
    }

    public Optional<RouteRuntimeConfig> getRouteConfig(String routeId) {
        return routeId == null ? Optional.empty() : Optional.ofNullable(routeMeta.get(routeId.toLowerCase(Locale.ROOT)));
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
        routeMeta.remove(key);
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

    /** Spawns persistent shuttles evenly spaced around each route with {@code auto-spawn-template} set. */
    public int spawnConfiguredShuttles() {
        if (lowTpsInstantMode || Bukkit.getServer() == null) return 0;
        int spawned = 0;
        for (var entry : routeMeta.entrySet()) {
            String routeId = entry.getKey();
            RouteRuntimeConfig meta = entry.getValue();
            if (meta.autoSpawnTemplate() == null) continue;
            TransitRoute route = routes.get(routeId);
            if (route == null || route.waypoints().size() < 2) continue;
            long existing = activeShuttles.values().stream().filter(s -> routeId.equals(s.getActiveRouteId())).count();
            int needed = meta.shuttleCount() - (int) existing;
            for (int i = 0; i < needed; i++) {
                int startSeg = (int) Math.floor(((double) (existing + i) / meta.shuttleCount()) * route.waypoints().size()) % route.waypoints().size();
                if (spawnAutonomousShuttleAt(routeId, meta.autoSpawnTemplate(), startSeg).isPresent()) {
                    spawned++;
                }
            }
        }
        return spawned;
    }

    @Override
    public Optional<ActiveVehicle> spawnAutonomousShuttle(String routeId, String templateId) {
        return spawnAutonomousShuttleAt(routeId, templateId, 0);
    }

    private Optional<ActiveVehicle> spawnAutonomousShuttleAt(String routeId, String templateId, int startSegment) {
        TransitRoute route = routes.get(routeId.toLowerCase(Locale.ROOT));
        if (route == null || route.waypoints().size() < 2) return Optional.empty();
        if (!cfgMonorailEnabled && templateId != null && templateId.toLowerCase(Locale.ROOT).contains("monorail")) {
            return Optional.empty();
        }
        VehicleTemplate template = vehicleManager.getTemplate(templateId).orElse(null);
        if (template == null) return Optional.empty();
        World world = Bukkit.getWorld(route.worldName());
        if (world == null) return Optional.empty();

        int seg = Math.max(0, Math.min(route.waypoints().size() - 1, startSegment));
        double[] start = route.interpolate(seg, 0.0);
        Location spawnLoc = new Location(world, start[0], start[1], start[2], (float) start[3], 0f);
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), template.id(), null);
        ov.setCustomName(template.displayName() + " [" + route.id() + "]");
        ov.setCurrentFuel(template.stats().baseFuelTankLiters());
        ov.setCurrentHealth(template.stats().maxHealth());
        ov.setLocked(false);

        ActiveVehicle shuttle = vehicleManager.spawnTransientVehicle(ov, template, spawnLoc);
        shuttle.setAutonomousTransit(true);
        shuttle.setActiveRouteId(route.id());
        shuttle.setActiveRouteSegment(seg);
        shuttle.setRouteSegmentT(0.0);
        shuttle.setStationDwellUntilTick(0L);
        activeShuttles.put(shuttle.getVehicleUuid(), shuttle);
        return Optional.of(shuttle);
    }

    /** Handles boarding a live bus shuttle, enforcing CityTravel fares and low-TPS instant travel. */
    public boolean boardShuttle(Player player, ActiveVehicle shuttle) {
        if (player == null || shuttle == null) return false;
        String rid = shuttle.getActiveRouteId();
        TransitRoute route = rid != null ? routes.get(rid) : null;
        RouteRuntimeConfig meta = rid != null ? routeMeta.get(rid) : null;

        String fromStation = route != null ? findCurrentStationName(route, shuttle.getActiveRouteSegment()) : null;
        String nextStation = route != null ? findNextStationName(route, shuttle.getActiveRouteSegment()) : null;

        if (!chargeBoardingFare(player, meta, fromStation, nextStation)) {
            return false;
        }

        if (lowTpsInstantMode && route != null) {
            TransitRoute.Waypoint dest = findNextStationWaypoint(route, shuttle.getActiveRouteSegment()).orElse(null);
            if (dest != null && Bukkit.getWorld(route.worldName()) != null) {
                player.teleport(new Location(Bukkit.getWorld(route.worldName()), dest.x(), dest.y(), dest.z(), player.getLocation().getYaw(), player.getLocation().getPitch()));
                MessageService.sendOrFallback(messageService, player, "transit-low-tps-instant",
                        Map.of("station", dest.stationName() != null ? dest.stationName() : dest.stationId()),
                        "<yellow>⚡ Server busy — switched to instant bus travel to <gold>%station%</gold>.");
                return true;
            }
        }

        if (vehicleManager.seatAsPassengerOnly(shuttle, player)) {
            if (route != null) {
                Bukkit.getPluginManager().callEvent(new TransitBoardEvent(player, shuttle, route));
            }
            MessageService.sendOrFallback(messageService, player, "transit-boarded",
                    Map.of("name", shuttle.getTemplate().displayName()),
                    "<aqua>🚌 Boarded <gold>%name%</gold>. <gray>Press Shift to exit.");
            return true;
        }
        player.sendMessage(MM.deserialize("<yellow>This shuttle is currently full."));
        return false;
    }

    private boolean chargeBoardingFare(Player player, RouteRuntimeConfig meta, String fromStation, String toStation) {
        if (meta == null) return true;
        if (cfgRespectCityTravelFares && cityTravelBridge != null && cityTravelBridge.isAvailable()
                && meta.cityTravelNetwork() != null && toStation != null) {
            CityTravelBridge.FareResult res = cityTravelBridge.chargeFare(player, fromStation, toStation, economy, taxesBridge);
            if (!res.paid()) {
                MessageService.sendOrFallback(messageService, player, "transit-fare-failed",
                        Map.of("reason", res.failureReason() != null ? res.failureReason() : "Cannot pay transit fare"),
                        "<red>Could not board: <white>%reason%</white>");
                return false;
            }
            if (res.amount() > 0.0) {
                String method = res.usedVirtualCard() ? " (Virtual Travel Card)" : "";
                MessageService.sendOrFallback(messageService, player, "transit-fare-paid",
                        Map.of("amount", economy != null ? economy.format(res.amount()) : String.format("$%.2f", res.amount()), "method", method),
                        "<gray>Paid <gold>%amount%</gold> transit fare%method%.");
            }
            return true;
        }
        if (meta.fallbackFare() > 0.0 && economy != null) {
            if (!economy.withdraw(player, meta.fallbackFare())) {
                MessageService.sendOrFallback(messageService, player, "transit-fare-failed",
                        Map.of("reason", "Need " + economy.format(meta.fallbackFare())),
                        "<red>Could not board: <white>%reason%</white>");
                return false;
            }
            if (taxesBridge != null && taxesBridge.isAvailable()) {
                taxesBridge.depositToTreasury(player, meta.fallbackFare(), "Transit fare");
            }
            MessageService.sendOrFallback(messageService, player, "transit-fare-paid",
                    Map.of("amount", economy.format(meta.fallbackFare()), "method", ""),
                    "<gray>Paid <gold>%amount%</gold> transit fare%method%.");
        }
        return true;
    }

    /** Syncs non-train CityTravel bus networks into {@code routes.yml}, routing along {@code roadGraph} when available. */
    public int syncFromCityTravel(CityTravelBridge bridge, RoadGraph roadGraph, String specificNetworkOrNull, FileConfiguration cfg) {
        if (bridge == null || !bridge.isAvailable()) return 0;
        List<CityTravelBridge.CityTravelNetwork> networks = specificNetworkOrNull != null && !specificNetworkOrNull.isBlank()
                ? bridge.getNetworkByName(specificNetworkOrNull, cfgTrainKeywords).map(List::of).orElse(List.of())
                : bridge.getNetworks(cfgTrainKeywords);
        int synced = 0;
        for (CityTravelBridge.CityTravelNetwork net : networks) {
            if (net.isTrainNetwork() || net.stops().size() < 2) continue;
            String worldName = net.stops().getFirst().worldName();
            List<TransitRoute.Waypoint> waypoints = buildRoutedWaypoints(
                    worldName,
                    net.stops().stream().map(s -> new StopSeed(s.name().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_"), s.name(), s.x(), s.y(), s.z())).toList(),
                    roadGraph
            );
            String id = "ct_" + net.name().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_");
            routes.put(id, new TransitRoute(id, worldName, true, cfgDefaultBusSpeed, waypoints));
            routeMeta.put(id, new RouteRuntimeConfig(cfgDefaultBusTemplate, 1, net.name(), 0.0));
            synced++;
        }
        if (synced > 0) save();
        return synced;
    }

    /** Imports {@code busmenu} stops from a Pl3xMap {@code transit.json} file into a road-snapped loop route. */
    public int importFromPl3xMap(Path pl3xMapJson, String worldName, RoadGraph roadGraph) throws IOException {
        if (pl3xMapJson == null || !Files.isRegularFile(pl3xMapJson)) return 0;
        String json = Files.readString(pl3xMapJson);
        List<Pl3xMapTransitImporter.Pl3xStop> stops = Pl3xMapTransitImporter.parseTransitMarkerJson(json, true);
        if (stops.size() < 2) return 0;
        World world = Bukkit.getWorld(worldName);
        if (world == null) return 0;

        // Nearest-neighbor ordering for a clean city loop
        List<Pl3xMapTransitImporter.Pl3xStop> remaining = new ArrayList<>(stops);
        List<StopSeed> ordered = new ArrayList<>();
        Pl3xMapTransitImporter.Pl3xStop cur = remaining.removeFirst();
        ordered.add(new StopSeed(cur.key(), cur.label(), cur.x(), world.getHighestBlockYAt((int) cur.x(), (int) cur.z()) + 1.0, cur.z()));
        while (!remaining.isEmpty()) {
            int bestIdx = 0;
            double bestDistSq = Double.MAX_VALUE;
            for (int i = 0; i < remaining.size(); i++) {
                var c = remaining.get(i);
                double dx = c.x() - cur.x();
                double dz = c.z() - cur.z();
                double dSq = dx * dx + dz * dz;
                if (dSq < bestDistSq) {
                    bestDistSq = dSq;
                    bestIdx = i;
                }
            }
            cur = remaining.remove(bestIdx);
            ordered.add(new StopSeed(cur.key(), cur.label(), cur.x(), world.getHighestBlockYAt((int) cur.x(), (int) cur.z()) + 1.0, cur.z()));
        }

        List<TransitRoute.Waypoint> waypoints = buildRoutedWaypoints(worldName, ordered, roadGraph);
        String id = "pl3x_" + worldName.toLowerCase(Locale.ROOT);
        routes.put(id, new TransitRoute(id, worldName, true, cfgDefaultBusSpeed, waypoints));
        routeMeta.put(id, new RouteRuntimeConfig(cfgDefaultBusTemplate, 1, null, 0.0));
        save();
        return stops.size();
    }

    private record StopSeed(String id, String name, double x, double y, double z) {}

    private List<TransitRoute.Waypoint> buildRoutedWaypoints(String worldName, List<StopSeed> stops, RoadGraph roadGraph) {
        List<TransitRoute.Waypoint> wps = new ArrayList<>();
        for (int i = 0; i < stops.size(); i++) {
            StopSeed a = stops.get(i);
            wps.add(new TransitRoute.Waypoint(a.x(), a.y(), a.z(), a.id(), a.name(), cfgDefaultDwellSeconds));
            StopSeed b = stops.get((i + 1) % stops.size());
            if (roadGraph != null && roadGraph.size() >= 2) {
                RoadNode na = roadGraph.findNearestNode(worldName, a.x(), a.z(), 48.0).orElse(null);
                RoadNode nb = roadGraph.findNearestNode(worldName, b.x(), b.z(), 48.0).orElse(null);
                if (na != null && nb != null && !na.id().equals(nb.id())) {
                    List<RoadNode> path = roadGraph.findPathAStar(na.id(), nb.id());
                    for (RoadNode node : path) {
                        wps.add(new TransitRoute.Waypoint(node.x(), node.y(), node.z(), null, null, 0));
                    }
                }
            }
        }
        return wps;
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

    /** 20Hz autonomous shuttle loop with automatic low-TPS instant fallback and passenger HUD. */
    public void tickAutonomousShuttles() {
        if (Bukkit.getServer() == null) return;
        long startNs = System.nanoTime();
        try {
            tickAutonomousShuttlesInternal();
        } finally {
            if (performanceMonitor != null) {
                performanceMonitor.recordNanos(com.cityvehicles.ops.PerformanceMonitor.Subsystem.TRANSIT, System.nanoTime() - startNs);
            }
        }
    }

    private void tickAutonomousShuttlesInternal() {

        // Check server TPS once per second (every 20 ticks)
        if (++tpsCheckCounter % 20L == 0L) {
            double tps = readServerTps();
            boolean nextLowTps = evaluateLowTpsState(lowTpsInstantMode, tps, cfgLowTpsTrigger, cfgLowTpsResume);
            if (nextLowTps && !lowTpsInstantMode) {
                lowTpsInstantMode = true;
                handleEnterLowTpsMode();
            } else if (!nextLowTps && lowTpsInstantMode) {
                lowTpsInstantMode = false;
                spawnConfiguredShuttles();
            }
        }
        if (lowTpsInstantMode || activeShuttles.isEmpty()) return;

        for (ActiveVehicle shuttle : activeShuttles.values()) {
            String rid = shuttle.getActiveRouteId();
            TransitRoute route = rid != null ? routes.get(rid) : null;
            if (route == null || route.waypoints().size() < 2) continue;

            Location loc = shuttle.getLocation();
            World world = loc.getWorld();
            if (world == null || !world.isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4)) continue;

            long tick = shuttle.incrementAndGetTick();
            shuttle.stepDoorSlide();

            if (tick % 10L == 0L && !shuttle.getSeatedPlayers().isEmpty()) {
                String nextStop = findNextStationName(route, shuttle.getActiveRouteSegment());
                var hud = MM.deserialize("<aqua>🚌 <gold>" + MessageService.escape(route.id())
                        + "</gold> <dark_gray>|</dark_gray> <gray>Next Stop:</gray> <white>"
                        + MessageService.escape(nextStop != null ? nextStop : "Terminus") + "</white></aqua>");
                for (UUID pid : shuttle.getSeatedPlayers().values()) {
                    Player p = Bukkit.getPlayer(pid);
                    if (p != null && p.isOnline()) p.sendActionBar(hud);
                }
            }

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
                    String sName = arrived.stationName() != null ? arrived.stationName() : arrived.stationId();
                    for (UUID pid : shuttle.getSeatedPlayers().values()) {
                        Player p = Bukkit.getPlayer(pid);
                        if (p != null && p.isOnline()) {
                            MessageService.sendOrFallback(messageService, p, "transit-arrived",
                                    Map.of("station", sName),
                                    "<green>🚉 Arriving at <gold>%station%</gold> — doors opening!");
                        }
                    }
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

    private void handleEnterLowTpsMode() {
        for (ActiveVehicle shuttle : new ArrayList<>(activeShuttles.values())) {
            TransitRoute route = routes.get(shuttle.getActiveRouteId());
            if (route != null && !shuttle.getSeatedPlayers().isEmpty()) {
                TransitRoute.Waypoint dest = findNextStationWaypoint(route, shuttle.getActiveRouteSegment()).orElse(null);
                World w = Bukkit.getWorld(route.worldName());
                for (UUID pid : new HashSet<>(shuttle.getSeatedPlayers().values())) {
                    Player p = Bukkit.getPlayer(pid);
                    if (p != null && p.isOnline()) {
                        p.leaveVehicle();
                        if (dest != null && w != null) {
                            p.teleport(new Location(w, dest.x(), dest.y(), dest.z(), p.getLocation().getYaw(), p.getLocation().getPitch()));
                            MessageService.sendOrFallback(messageService, p, "transit-low-tps-instant",
                                    Map.of("station", dest.stationName() != null ? dest.stationName() : dest.stationId()),
                                    "<yellow>⚡ Server busy — switched to instant bus travel to <gold>%station%</gold>.");
                        }
                    }
                }
            }
            despawnShuttle(shuttle.getVehicleUuid());
        }
    }

    private static String findCurrentStationName(TransitRoute route, int segIdx) {
        if (route == null || route.waypoints().isEmpty()) return null;
        int n = route.waypoints().size();
        for (int i = 0; i < n; i++) {
            int idx = (segIdx - i + n) % n;
            TransitRoute.Waypoint wp = route.waypoints().get(idx);
            if (wp.isStation()) return wp.stationName() != null ? wp.stationName() : wp.stationId();
        }
        return null;
    }

    private static String findNextStationName(TransitRoute route, int segIdx) {
        return findNextStationWaypoint(route, segIdx)
                .map(wp -> wp.stationName() != null ? wp.stationName() : wp.stationId())
                .orElse(null);
    }

    private static Optional<TransitRoute.Waypoint> findNextStationWaypoint(TransitRoute route, int segIdx) {
        if (route == null || route.waypoints().isEmpty()) return Optional.empty();
        int n = route.waypoints().size();
        for (int i = 1; i <= n; i++) {
            int idx = (segIdx + i) % n;
            TransitRoute.Waypoint wp = route.waypoints().get(idx);
            if (wp.isStation()) return Optional.of(wp);
        }
        return Optional.empty();
    }

    public static double readServerTps() {
        try {
            double[] tps = Bukkit.getTPS();
            return (tps != null && tps.length > 0) ? tps[0] : 20.0;
        } catch (Throwable t) {
            return 20.0;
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
