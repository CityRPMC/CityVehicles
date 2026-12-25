package com.cityvehicles.traffic;

import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.render.VehicleRenderer;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;
import java.util.logging.Logger;

/**
 * Ultra-low-CPU Ambient NPC Road Traffic engine:
 * <ul>
 *   <li>Runs at <b>10Hz</b> (every 2 ticks) with cached config values refreshed on reload.</li>
 *   <li>Proximity-spawns near online players up to {@code max-traffic} and despawns beyond {@code despawn-radius}.</li>
 *   <li>Auto-throttles spawning/density when server MSPT exceeds {@code mspt-throttle-threshold}.</li>
 *   <li>Uses <b>zero</b> {@code getNearbyEntities} scans — staggered forward-cone obstacle checks only.</li>
 *   <li>Player boarding of ambient buses/taxis is gated by {@code traffic.allow-player-boarding} (default {@code false}).</li>
 * </ul>
 */
public class AmbientTrafficManager {

    private static final double KMH_TO_BLOCKS_PER_10HZ_TICK = 1.0 / 36.0;

    // Verified against the current 39-vehicle manifest.json fleet
    private static final Set<String> RIDEABLE_AMBIENT_IDS = Set.of(
            "cv_city_bus", "cv_taxi", "cv_limousine"
    );

    private static final Set<String> FIXED_LIVERY_IDS = Set.of(
            "cv_taxi", "cv_city_bus", "cv_police", "cv_ambulance", "cv_fire_truck", "cv_kitty_coupe"
    );

    private static final List<Integer> CIVILIAN_TRAFFIC_COLORS = List.of(
            0xECEFF1, 0x263238, 0x546E7A, 0xB71C1C, 0x1565C0,
            0x2E7D32, 0xF5F5F5, 0x424242, 0x6D4C41, 0x37474F
    );

    private static final class TrafficAgent {
        final ActiveVehicle vehicle;
        final int slotIndex;
        RoadNode fromNode;
        RoadNode toNode;
        double segmentT;
        long stopUntilTick;
        long honkReadyTick;
        boolean blocked;

        TrafficAgent(ActiveVehicle vehicle, int slotIndex, RoadNode fromNode, RoadNode toNode) {
            this.vehicle = vehicle;
            this.slotIndex = slotIndex;
            this.fromNode = fromNode;
            this.toNode = toNode;
        }
    }

    private final VehicleManager vehicleManager;
    private final VehicleRenderer renderer;
    private final Path roadsFile;
    private final Logger logger;

    private final RoadGraph roadGraph = new RoadGraph();
    private final Map<UUID, TrafficAgent> agents = new ConcurrentHashMap<>();
    private final Map<UUID, String> adminSelectedNode = new ConcurrentHashMap<>();

    // Cached config fields refreshed via reloadConfig() (zero per-tick YAML lookups)
    private boolean enabled = true;
    private boolean cfgAllowPlayerBoarding = false;
    private int cfgMaxTraffic = 20;
    private double cfgSpawnRadiusMin = 36.0;
    private double cfgSpawnRadiusMax = 88.0;
    private double cfgDespawnRadius = 104.0;
    private double cfgMsptThreshold = 38.0;
    private List<String> cfgPool = List.of(
            "cv_sedan", "cv_hatchback", "cv_delivery_van", "cv_pickup",
            "cv_luxury_suv", "cv_sport_coupe", "cv_muscle", "cv_taxi"
    );
    private Set<Material> cfgRoadScanMaterials = Set.of(
            Material.DEEPSLATE, Material.COBBLED_DEEPSLATE, Material.COBBLED_DEEPSLATE_SLAB,
            Material.BASALT, Material.YELLOW_TERRACOTTA, Material.BAMBOO_STAIRS,
            Material.SMOOTH_QUARTZ, Material.SMOOTH_QUARTZ_STAIRS,
            Material.GRAY_CONCRETE, Material.BLACK_CONCRETE
    );
    private int cfgRoadScanSpacing = 12;

    private long tick10Hz;
    private int nextSlot;
    private BukkitTask trafficTask;
    private BukkitTask previewTask;
    private com.cityvehicles.ops.PerformanceMonitor performanceMonitor;

    public void setPerformanceMonitor(com.cityvehicles.ops.PerformanceMonitor performanceMonitor) {
        this.performanceMonitor = performanceMonitor;
    }

    public AmbientTrafficManager(VehicleManager vehicleManager, VehicleRenderer renderer,
                                 FileConfiguration config, Path dataFolder, Logger logger) {
        this.vehicleManager = vehicleManager;
        this.renderer = renderer;
        this.roadsFile = dataFolder.resolve("roads.yml");
        this.logger = logger;
        reloadConfig(config);
    }

    public void reloadConfig(FileConfiguration config) {
        if (config == null) return;
        this.enabled = config.getBoolean("traffic.enabled", true);
        this.cfgAllowPlayerBoarding = config.getBoolean("traffic.allow-player-boarding", false);
        this.cfgMaxTraffic = Math.max(0, config.getInt("traffic.max-traffic", 20));
        this.cfgSpawnRadiusMin = Math.max(8.0, config.getDouble("traffic.spawn-radius-min", 36.0));
        this.cfgSpawnRadiusMax = Math.max(this.cfgSpawnRadiusMin + 4.0, config.getDouble("traffic.spawn-radius-max", 88.0));
        this.cfgDespawnRadius = Math.max(this.cfgSpawnRadiusMax + 8.0, config.getDouble("traffic.despawn-radius", 104.0));
        this.cfgMsptThreshold = Math.max(10.0, config.getDouble("traffic.mspt-throttle-threshold", 38.0));
        List<String> pool = config.getStringList("traffic.pool");
        if (pool != null && !pool.isEmpty()) {
            this.cfgPool = List.copyOf(pool);
        }
        this.cfgRoadScanSpacing = Math.max(4, Math.min(32, config.getInt("traffic.road-scan-spacing", 12)));
        List<String> matNames = config.getStringList("traffic.road-scan-materials");
        if (matNames != null && !matNames.isEmpty()) {
            Set<Material> parsed = new HashSet<>();
            for (String m : matNames) {
                Material mat = Material.matchMaterial(m);
                if (mat != null) parsed.add(mat);
            }
            if (!parsed.isEmpty()) this.cfgRoadScanMaterials = Set.copyOf(parsed);
        }
        if (!enabled) {
            despawnAll();
        }
    }

    public void start(Plugin plugin, Predicate<ItemStack> isRoadWand) {
        stop();
        if (plugin == null) return;
        if (enabled) {
            this.trafficTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tick10Hz, 4L, 2L);
        }
        if (isRoadWand != null) {
            this.previewTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> tickWandPreview(isRoadWand), 10L, 10L);
        }
    }

    public void stop() {
        if (trafficTask != null) {
            trafficTask.cancel();
            trafficTask = null;
        }
        if (previewTask != null) {
            previewTask.cancel();
            previewTask = null;
        }
    }

    public RoadGraph getRoadGraph() {
        return roadGraph;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public boolean isPlayerBoardingAllowed() {
        return cfgAllowPlayerBoarding;
    }

    public Set<Material> getRoadScanMaterials() {
        return cfgRoadScanMaterials;
    }

    public int getRoadScanSpacing() {
        return cfgRoadScanSpacing;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        if (!enabled) {
            despawnAll();
        }
    }

    public int getActiveCount() {
        return agents.size();
    }

    public void load() {
        roadGraph.loadFromYaml(roadsFile);
        if (logger != null && roadGraph.size() > 0) {
            logger.info("Loaded " + roadGraph.size() + " road nodes from roads.yml.");
        }
    }

    public void save() {
        try {
            roadGraph.saveToYaml(roadsFile);
        } catch (Exception e) {
            if (logger != null) {
                logger.warning("Failed to save roads.yml: " + e.getMessage());
            }
        }
    }

    public String getSelectedNode(UUID adminUuid) {
        return adminSelectedNode.get(adminUuid);
    }

    public void setSelectedNode(UUID adminUuid, String nodeId) {
        if (nodeId == null) {
            adminSelectedNode.remove(adminUuid);
        } else {
            adminSelectedNode.put(adminUuid, nodeId);
        }
    }

    public static boolean isRideableAmbient(VehicleTemplate template) {
        return template != null && RIDEABLE_AMBIENT_IDS.contains(template.id().toLowerCase(Locale.ROOT));
    }

    public void despawnAll() {
        for (UUID id : new ArrayList<>(agents.keySet())) {
            agents.remove(id);
            vehicleManager.removeTransientVehicle(id);
        }
    }

    /** 10Hz ambient traffic loop (runs every 2 server ticks with cached config). */
    public void tick10Hz() {
        if (!enabled || roadGraph.size() < 2 || Bukkit.getServer() == null) return;
        long startNs = System.nanoTime();
        try {
            tick10HzInternal();
        } finally {
            if (performanceMonitor != null) {
                performanceMonitor.recordNanos(com.cityvehicles.ops.PerformanceMonitor.Subsystem.TRAFFIC, System.nanoTime() - startNs);
            }
        }
    }

    private void tick10HzInternal() {
        tick10Hz++;

        double mspt = readServerMspt();
        boolean throttled = mspt > cfgMsptThreshold;
        int maxTraffic = throttled ? Math.max(0, cfgMaxTraffic / 2) : cfgMaxTraffic;
        double despawnSq = cfgDespawnRadius * cfgDespawnRadius;

        Collection<? extends Player> players = Bukkit.getOnlinePlayers();
        if (players.isEmpty()) {
            if (!agents.isEmpty()) despawnAll();
            return;
        }

        for (TrafficAgent agent : new ArrayList<>(agents.values())) {
            ActiveVehicle v = agent.vehicle;
            Location loc = v.getLocation();
            World world = loc.getWorld();
            if (world == null || !world.isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4)) {
                despawnAgent(v.getVehicleUuid());
                continue;
            }
            if (agents.size() > maxTraffic || !isAnyPlayerWithin(players, loc, despawnSq)) {
                if (v.getSeatedPlayers().isEmpty()) {
                    despawnAgent(v.getVehicleUuid());
                    continue;
                }
            }

            if ((tick10Hz + agent.slotIndex) % 4 == 0) {
                agent.blocked = checkObstacleAhead(v, world, loc);
                if (agent.blocked && tick10Hz >= agent.honkReadyTick) {
                    agent.honkReadyTick = tick10Hz + 30L;
                    world.playSound(loc, Sound.BLOCK_NOTE_BLOCK_BASS, SoundCategory.MASTER, 0.55f, 1.25f);
                }
            }

            if (agent.stopUntilTick > 0L) {
                v.setCurrentSpeedKmh(0.0);
                if (tick10Hz >= agent.stopUntilTick) {
                    agent.stopUntilTick = 0L;
                }
                continue;
            }
            if (agent.blocked) {
                v.setCurrentSpeedKmh(Math.max(0.0, v.getCurrentSpeedKmh() - 10.0));
                continue;
            }

            double segLen = Math.max(0.5, Math.sqrt(agent.fromNode.distanceSquared(
                    agent.toNode.x(), agent.toNode.y(), agent.toNode.z())));
            double speed = agent.fromNode.speedLimitKmh();
            double stepT = (speed * KMH_TO_BLOCKS_PER_10HZ_TICK) / segLen;
            agent.segmentT += stepT;

            if (agent.segmentT >= 1.0) {
                RoadNode arrived = agent.toNode;
                RoadNode next = roadGraph.pickNextNode(arrived).orElse(null);
                if (next == null) {
                    despawnAgent(v.getVehicleUuid());
                    continue;
                }
                agent.fromNode = arrived;
                agent.toNode = next;
                agent.segmentT = 0.0;
                if (arrived.stopNode()) {
                    agent.stopUntilTick = tick10Hz + 20L;
                }
            }

            double t = agent.segmentT;
            double nx = agent.fromNode.x() + (agent.toNode.x() - agent.fromNode.x()) * t;
            double ny = agent.fromNode.y() + (agent.toNode.y() - agent.fromNode.y()) * t;
            double nz = agent.fromNode.z() + (agent.toNode.z() - agent.fromNode.z()) * t;
            float yaw = (float) Math.toDegrees(Math.atan2(
                    -(agent.toNode.x() - agent.fromNode.x()),
                    (agent.toNode.z() - agent.fromNode.z())
            ));

            v.setCurrentSpeedKmh(speed);
            v.setWheelSpinAngleDeg(v.getWheelSpinAngleDeg() + (float) (speed * KMH_TO_BLOCKS_PER_10HZ_TICK * 48.0));
            v.setLocation(new Location(world, nx, ny, nz, yaw, 0f));
            renderer.updateTransforms(v, 0.1);
        }

        if (!throttled && tick10Hz % 10 == 0 && agents.size() < maxTraffic) {
            trySpawnNearRandomPlayer(players);
        }
    }

    /** Lightweight particle preview rendered ONLY for admins currently holding the Road Wand. */
    public void tickWandPreview(Predicate<ItemStack> isRoadWand) {
        if (roadGraph.size() == 0 || Bukkit.getServer() == null) return;
        Particle.DustOptions laneDust = new Particle.DustOptions(Color.fromRGB(0x00E5FF), 0.9f);
        Particle.DustOptions stopDust = new Particle.DustOptions(Color.fromRGB(0xFF1744), 1.25f);
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!isRoadWand.test(p.getInventory().getItemInMainHand())) continue;
            World w = p.getWorld();
            String wn = w.getName();
            Location pl = p.getLocation();
            for (RoadNode node : roadGraph.getNodes()) {
                if (!node.worldName().equals(wn)) continue;
                if (node.distanceSquared(pl.getX(), pl.getY(), pl.getZ()) > 48.0 * 48.0) continue;
                w.spawnParticle(Particle.DUST, node.x(), node.y() + 0.6, node.z(), 1, 0, 0, 0, 0,
                        node.stopNode() ? stopDust : laneDust);
                for (String nextId : node.nextNodeIds()) {
                    RoadNode next = roadGraph.getNode(nextId).orElse(null);
                    if (next == null || !next.worldName().equals(wn)) continue;
                    Vector dir = new Vector(next.x() - node.x(), next.y() - node.y(), next.z() - node.z());
                    double len = dir.length();
                    if (len < 0.5 || len > 40.0) continue;
                    int steps = Math.max(2, Math.min(8, (int) (len / 2.5)));
                    for (int i = 1; i < steps; i++) {
                        double frac = (double) i / steps;
                        w.spawnParticle(Particle.DUST,
                                node.x() + dir.getX() * frac,
                                node.y() + dir.getY() * frac + 0.4,
                                node.z() + dir.getZ() * frac,
                                1, 0, 0, 0, 0, laneDust);
                    }
                }
            }
        }
    }

    private void trySpawnNearRandomPlayer(Collection<? extends Player> players) {
        List<Player> list = new ArrayList<>(players);
        Player anchor = list.get(ThreadLocalRandom.current().nextInt(list.size()));
        World world = anchor.getWorld();
        Location pl = anchor.getLocation();
        double minSq = cfgSpawnRadiusMin * cfgSpawnRadiusMin;
        double maxSq = cfgSpawnRadiusMax * cfgSpawnRadiusMax;

        List<RoadNode> candidates = new ArrayList<>();
        for (RoadNode node : roadGraph.getNodes()) {
            if (!node.worldName().equals(world.getName()) || node.nextNodeIds().isEmpty()) continue;
            double dSq = node.distanceSquared(pl.getX(), pl.getY(), pl.getZ());
            if (dSq >= minSq && dSq <= maxSq) {
                candidates.add(node);
            }
        }
        if (candidates.isEmpty()) return;

        RoadNode start = candidates.get(ThreadLocalRandom.current().nextInt(candidates.size()));
        RoadNode next = roadGraph.pickNextNode(start).orElse(null);
        if (next == null) return;

        for (ActiveVehicle existing : vehicleManager.getActiveVehicles()) {
            Location el = existing.getLocation();
            if (el.getWorld() == world && start.distanceSquared(el.getX(), el.getY(), el.getZ()) < 64.0) {
                return;
            }
        }

        if (cfgPool.isEmpty()) return;
        String tplId = cfgPool.get(ThreadLocalRandom.current().nextInt(cfgPool.size()));
        VehicleTemplate tpl = vehicleManager.getTemplate(tplId).orElse(null);
        if (tpl == null) return;

        float yaw = (float) Math.toDegrees(Math.atan2(-(next.x() - start.x()), (next.z() - start.z())));
        Location spawnLoc = new Location(world, start.x(), start.y(), start.z(), yaw, 0f);
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), tpl.id(), null);
        ov.setCustomName("City " + tpl.displayName());
        ov.setCurrentFuel(tpl.stats().baseFuelTankLiters());
        ov.setCurrentHealth(tpl.stats().maxHealth());
        // Apply random civilian colors to paintable cv_* fleet vehicles (skip fixed-livery taxis/buses/emergency)
        if (!FIXED_LIVERY_IDS.contains(tpl.id().toLowerCase(Locale.ROOT))) {
            List<Integer> palette = !tpl.showroomColors().isEmpty() ? tpl.showroomColors() : CIVILIAN_TRAFFIC_COLORS;
            ov.setPaintRgb(palette.get(ThreadLocalRandom.current().nextInt(palette.size())));
        }

        ActiveVehicle v = vehicleManager.spawnTransientVehicle(ov, tpl, spawnLoc);
        v.setAmbientTraffic(true);
        agents.put(v.getVehicleUuid(), new TrafficAgent(v, nextSlot++, start, next));
    }

    private boolean checkObstacleAhead(ActiveVehicle self, World world, Location loc) {
        double sx = loc.getX();
        double sz = loc.getZ();
        float yaw = loc.getYaw();
        double range = Math.max(6.5, self.getTemplate().stats().hitboxLength() + 3.5);

        for (Player p : world.getPlayers()) {
            if (self.getSeatedPlayers().containsValue(p.getUniqueId())) continue;
            Location pl = p.getLocation();
            if (Math.abs(pl.getY() - loc.getY()) <= 2.5
                    && RoadGraph.isObstacleAhead(sx, sz, yaw, pl.getX(), pl.getZ(), range)) {
                return true;
            }
        }
        for (ActiveVehicle other : vehicleManager.getActiveVehicles()) {
            if (other.getVehicleUuid().equals(self.getVehicleUuid())) continue;
            Location ol = other.getLocation();
            if (ol.getWorld() != world) continue;
            if (Math.abs(ol.getY() - loc.getY()) <= 2.5
                    && RoadGraph.isObstacleAhead(sx, sz, yaw, ol.getX(), ol.getZ(), range + 1.5)) {
                return true;
            }
        }
        return false;
    }

    private void despawnAgent(UUID vehicleUuid) {
        agents.remove(vehicleUuid);
        vehicleManager.removeTransientVehicle(vehicleUuid);
    }

    private static boolean isAnyPlayerWithin(Collection<? extends Player> players, Location loc, double maxSq) {
        World w = loc.getWorld();
        for (Player p : players) {
            if (p.getWorld() == w && p.getLocation().distanceSquared(loc) <= maxSq) {
                return true;
            }
        }
        return false;
    }

    private static double readServerMspt() {
        try {
            return Bukkit.getAverageTickTime();
        } catch (Throwable t) {
            return 10.0;
        }
    }
}
