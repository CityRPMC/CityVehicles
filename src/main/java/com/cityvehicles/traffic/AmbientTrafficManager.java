package com.cityvehicles.traffic;

import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.render.VehicleRenderer;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Logger;

/**
 * Ultra-low-CPU Ambient NPC Road Traffic engine:
 * <ul>
 *   <li>Runs at <b>10Hz</b> (every 2 ticks) with 2-tick client-side interpolation for 60 FPS motion at half the server cost.</li>
 *   <li>Proximity-spawns near online players up to {@code max-traffic} and despawns beyond {@code despawn-radius}.</li>
 *   <li>Auto-throttles spawning/density when server MSPT exceeds {@code mspt-throttle-threshold}.</li>
 *   <li>Uses <b>zero</b> {@code getNearbyEntities} scans — staggered 4-tick squared-distance + forward-cone checks
 *       only against {@code world.getPlayers()} and {@code vehicleManager.getActiveVehicles()}.</li>
 *   <li>Non-stealable; ambient taxis and buses are rideable as passengers.</li>
 * </ul>
 */
public class AmbientTrafficManager {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final double KMH_TO_BLOCKS_PER_10HZ_TICK = 1.0 / 36.0; // 10 ticks/sec

    private static final Set<String> RIDEABLE_AMBIENT_IDS = Set.of(
            "cv_cab", "cv_london", "cv_hybrid", "cv_airport", "cv_classic", "cv_tuk",
            "cv_coach", "cv_decker", "cv_heritage", "cv_minibus", "cv_tour", "cv_transit",
            "ar_city_bus", "ar_school_bus", "ar_yellow_taxi"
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
    private final FileConfiguration config;
    private final Path roadsFile;
    private final Logger logger;

    private final RoadGraph roadGraph = new RoadGraph();
    private final Map<UUID, TrafficAgent> agents = new ConcurrentHashMap<>();
    private final Map<UUID, String> adminSelectedNode = new ConcurrentHashMap<>();
    private boolean enabled;
    private long tick10Hz;
    private int nextSlot;

    public AmbientTrafficManager(VehicleManager vehicleManager, VehicleRenderer renderer,
                                 FileConfiguration config, Path dataFolder, Logger logger) {
        this.vehicleManager = vehicleManager;
        this.renderer = renderer;
        this.config = config;
        this.roadsFile = dataFolder.resolve("roads.yml");
        this.logger = logger;
        this.enabled = config.getBoolean("traffic.enabled", true);
    }

    public RoadGraph getRoadGraph() {
        return roadGraph;
    }

    public boolean isEnabled() {
        return enabled;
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

    /** 10Hz ambient traffic loop (runs every 2 server ticks). */
    public void tick10Hz() {
        if (!enabled || roadGraph.size() < 2) return;
        tick10Hz++;

        double mspt = readServerMspt();
        double threshold = config.getDouble("traffic.mspt-throttle-threshold", 38.0);
        boolean throttled = mspt > threshold;
        int maxTraffic = throttled ? Math.max(0, config.getInt("traffic.max-traffic", 20) / 2)
                : Math.max(0, config.getInt("traffic.max-traffic", 20));
        double despawnRadius = config.getDouble("traffic.despawn-radius", 104.0);
        double despawnSq = despawnRadius * despawnRadius;

        Collection<? extends Player> players = Bukkit.getOnlinePlayers();
        if (players.isEmpty()) {
            if (!agents.isEmpty()) despawnAll();
            return;
        }

        // 1. Update active agents & despawn distant/excess ones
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

            // Staggered zero-entity-scan obstacle check (every 4th 10Hz tick per car)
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
                    agent.stopUntilTick = tick10Hz + 20L; // 2-second intersection stop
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

        // 2. Proximity spawn (1 vehicle attempt every 10 ticks when below cap and MSPT is healthy)
        if (!throttled && tick10Hz % 10 == 0 && agents.size() < maxTraffic) {
            trySpawnNearRandomPlayer(players);
        }
    }

    /** Lightweight particle preview rendered ONLY for admins currently holding the Road Wand. */
    public void tickWandPreview(java.util.function.Predicate<ItemStack> isRoadWand) {
        if (roadGraph.size() == 0) return;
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
        double minR = config.getDouble("traffic.spawn-radius-min", 36.0);
        double maxR = config.getDouble("traffic.spawn-radius-max", 88.0);
        double minSq = minR * minR;
        double maxSq = maxR * maxR;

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

        // Avoid stacking right on top of another active vehicle
        for (ActiveVehicle existing : vehicleManager.getActiveVehicles()) {
            Location el = existing.getLocation();
            if (el.getWorld() == world && start.distanceSquared(el.getX(), el.getY(), el.getZ()) < 64.0) {
                return;
            }
        }

        List<String> pool = config.getStringList("traffic.pool");
        if (pool.isEmpty()) {
            pool = List.of("cv_cab", "cv_hybrid", "cv_london", "ar_yellow_taxi", "ar_retro_convertible", "ar_city_bus", "cv_minibus");
        }
        String tplId = pool.get(ThreadLocalRandom.current().nextInt(pool.size()));
        VehicleTemplate tpl = vehicleManager.getTemplate(tplId).orElse(null);
        if (tpl == null) return;

        float yaw = (float) Math.toDegrees(Math.atan2(-(next.x() - start.x()), (next.z() - start.z())));
        Location spawnLoc = new Location(world, start.x(), start.y(), start.z(), yaw, 0f);
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), tpl.id(), null);
        ov.setCustomName("City " + tpl.displayName());
        ov.setCurrentFuel(tpl.stats().baseFuelTankLiters());
        ov.setCurrentHealth(tpl.stats().maxHealth());
        if (!tpl.showroomColors().isEmpty() && tpl.id().startsWith("ar_")) {
            ov.setPaintRgb(tpl.showroomColors().get(ThreadLocalRandom.current().nextInt(tpl.showroomColors().size())));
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
