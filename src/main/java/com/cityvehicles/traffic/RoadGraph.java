package com.cityvehicles.traffic;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Human- and tool-editable street graph ({@code plugins/CityVehicles/roads.yml}) powering
 * ambient traffic, smart A* bus routing, and automatic in-world road block scanning.
 */
public class RoadGraph {

    private final Map<String, RoadNode> nodes = new ConcurrentHashMap<>();

    public Collection<RoadNode> getNodes() {
        return Collections.unmodifiableCollection(nodes.values());
    }

    public int size() {
        return nodes.size();
    }

    public Optional<RoadNode> getNode(String id) {
        return id == null ? Optional.empty() : Optional.ofNullable(nodes.get(id));
    }

    public void putNode(RoadNode node) {
        nodes.put(node.id(), node);
    }

    public String nextAutoId() {
        int n = nodes.size() + 1;
        while (nodes.containsKey("n" + n)) n++;
        return "n" + n;
    }

    public boolean connect(String fromId, String toId) {
        RoadNode from = nodes.get(fromId);
        if (from == null || !nodes.containsKey(toId) || fromId.equals(toId)) return false;
        if (!from.nextNodeIds().contains(toId)) {
            from.nextNodeIds().add(toId);
        }
        return true;
    }

    public boolean toggleStop(String id) {
        RoadNode node = nodes.get(id);
        if (node == null) return false;
        nodes.put(id, new RoadNode(node.id(), node.worldName(), node.x(), node.y(), node.z(),
                node.speedLimitKmh(), !node.stopNode(), node.nextNodeIds()));
        return !node.stopNode();
    }

    public boolean setSpeed(String id, double speedKmh) {
        RoadNode node = nodes.get(id);
        if (node == null) return false;
        nodes.put(id, new RoadNode(node.id(), node.worldName(), node.x(), node.y(), node.z(),
                Math.max(5.0, Math.min(120.0, speedKmh)), node.stopNode(), node.nextNodeIds()));
        return true;
    }

    public void clear() {
        nodes.clear();
    }

    public Optional<RoadNode> findNearestNode(String worldName, double x, double y, double z, double maxDist) {
        double bestSq = maxDist * maxDist;
        RoadNode best = null;
        for (RoadNode node : nodes.values()) {
            if (!node.worldName().equalsIgnoreCase(worldName)) continue;
            double dSq = node.distanceSquared(x, y, z);
            if (dSq < bestSq) {
                bestSq = dSq;
                best = node;
            }
        }
        return Optional.ofNullable(best);
    }

    /** 2D XZ nearest-node lookup (used for Pl3xMap stop markers that only specify X/Z). */
    public Optional<RoadNode> findNearestNode(String worldName, double x, double z, double maxDist) {
        double bestSq = maxDist * maxDist;
        RoadNode best = null;
        for (RoadNode node : nodes.values()) {
            if (!node.worldName().equalsIgnoreCase(worldName)) continue;
            double dx = node.x() - x;
            double dz = node.z() - z;
            double dSq = dx * dx + dz * dz;
            if (dSq < bestSq) {
                bestSq = dSq;
                best = node;
            }
        }
        return Optional.ofNullable(best);
    }

    /**
     * Pure testable A* shortest-path street router between two road nodes.
     * Returns an ordered list from {@code startId} to {@code goalId}, or an empty list if unreachable.
     */
    public List<RoadNode> findPathAStar(String startId, String goalId) {
        if (startId == null || goalId == null) return List.of();
        RoadNode start = nodes.get(startId);
        RoadNode goal = nodes.get(goalId);
        if (start == null || goal == null) return List.of();
        if (startId.equals(goalId)) return List.of(start);

        record QueueEntry(String id, double fScore) {}
        Map<String, Double> gScore = new HashMap<>();
        Map<String, String> cameFrom = new HashMap<>();
        PriorityQueue<QueueEntry> open = new PriorityQueue<>(Comparator.comparingDouble(QueueEntry::fScore));

        gScore.put(startId, 0.0);
        open.add(new QueueEntry(startId, dist3(start, goal)));

        while (!open.isEmpty()) {
            QueueEntry current = open.poll();
            if (current.id().equals(goalId)) {
                List<RoadNode> path = new ArrayList<>();
                String cursor = goalId;
                while (cursor != null) {
                    RoadNode node = nodes.get(cursor);
                    if (node != null) path.add(node);
                    cursor = cameFrom.get(cursor);
                }
                Collections.reverse(path);
                return path;
            }
            RoadNode curNode = nodes.get(current.id());
            if (curNode == null) continue;
            double curG = gScore.getOrDefault(current.id(), Double.POSITIVE_INFINITY);
            for (String nextId : curNode.nextNodeIds()) {
                RoadNode nextNode = nodes.get(nextId);
                if (nextNode == null) continue;
                double tentativeG = curG + dist3(curNode, nextNode);
                if (tentativeG < gScore.getOrDefault(nextId, Double.POSITIVE_INFINITY)) {
                    cameFrom.put(nextId, current.id());
                    gScore.put(nextId, tentativeG);
                    open.add(new QueueEntry(nextId, tentativeG + dist3(nextNode, goal)));
                }
            }
        }
        return List.of();
    }

    /**
     * Automatically scans road surface blocks around {@code center} on a grid and generates
     * bidirectionally connected street nodes, flagging 3+ way intersections as STOP nodes.
     */
    public int scanWorldRoadBlocks(
            World world,
            Location center,
            int radiusBlocks,
            int nodeSpacingBlocks,
            Set<Material> roadMaterials,
            double defaultSpeedKmh
    ) {
        if (world == null || center == null || roadMaterials == null || roadMaterials.isEmpty()) return 0;
        int spacing = Math.max(4, Math.min(32, nodeSpacingBlocks));
        int radius = Math.max(spacing, Math.min(512, radiusBlocks));
        int cx = center.getBlockX();
        int cz = center.getBlockZ();
        String worldName = world.getName();

        Map<String, String> gridToNodeId = new HashMap<>();
        int created = 0;

        for (int gx = cx - radius; gx <= cx + radius; gx += spacing) {
            for (int gz = cz - radius; gz <= cz + radius; gz += spacing) {
                Block surface = world.getHighestBlockAt(gx, gz);
                if (!roadMaterials.contains(surface.getType())) continue;
                // Ensure 2 blocks of vertical air clearance above road surface
                if (!world.getBlockAt(gx, surface.getY() + 1, gz).isPassable()
                        || !world.getBlockAt(gx, surface.getY() + 2, gz).isPassable()) {
                    continue;
                }
                if (findNearestNode(worldName, gx + 0.5, surface.getY() + 1.0, gz + 0.5, spacing * 0.6).isPresent()) {
                    continue;
                }
                String id = "scan_" + gx + "_" + gz;
                putNode(new RoadNode(id, worldName, gx + 0.5, surface.getY() + 1.0, gz + 0.5,
                        Math.max(10.0, Math.min(120.0, defaultSpeedKmh)), false, new ArrayList<>()));
                gridToNodeId.put(gx + ":" + gz, id);
                created++;
            }
        }

        // Connect adjacent grid road nodes bidirectionally
        for (var entry : gridToNodeId.entrySet()) {
            String[] parts = entry.getKey().split(":");
            int gx = Integer.parseInt(parts[0]);
            int gz = Integer.parseInt(parts[1]);
            String id = entry.getValue();
            String east = gridToNodeId.get((gx + spacing) + ":" + gz);
            String south = gridToNodeId.get(gx + ":" + (gz + spacing));
            if (east != null) {
                connect(id, east);
                connect(east, id);
            }
            if (south != null) {
                connect(id, south);
                connect(south, id);
            }
        }

        // Auto-flag 3+ way intersections as STOP nodes
        for (String id : gridToNodeId.values()) {
            RoadNode n = nodes.get(id);
            if (n != null && n.nextNodeIds().size() >= 3 && !n.stopNode()) {
                putNode(new RoadNode(n.id(), n.worldName(), n.x(), n.y(), n.z(),
                        n.speedLimitKmh(), true, n.nextNodeIds()));
            }
        }
        return created;
    }

    public Optional<RoadNode> pickNextNode(RoadNode current) {
        List<String> valid = new ArrayList<>();
        for (String nid : current.nextNodeIds()) {
            if (nodes.containsKey(nid)) valid.add(nid);
        }
        if (valid.isEmpty()) return Optional.empty();
        String chosen = valid.size() == 1
                ? valid.getFirst()
                : valid.get(ThreadLocalRandom.current().nextInt(valid.size()));
        return Optional.ofNullable(nodes.get(chosen));
    }

    public void loadFromYaml(Path file) {
        nodes.clear();
        if (!Files.isRegularFile(file)) return;
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file.toFile());
        ConfigurationSection root = yaml.getConfigurationSection("nodes");
        if (root == null) return;
        for (String id : root.getKeys(false)) {
            ConfigurationSection ns = root.getConfigurationSection(id);
            if (ns == null) continue;
            nodes.put(id, new RoadNode(
                    id,
                    ns.getString("world", "world"),
                    ns.getDouble("x"),
                    ns.getDouble("y"),
                    ns.getDouble("z"),
                    ns.getDouble("speed-kmh", 38.0),
                    ns.getBoolean("stop", false),
                    ns.getStringList("next")
            ));
        }
    }

    public void saveToYaml(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        YamlConfiguration yaml = new YamlConfiguration();
        for (RoadNode node : nodes.values()) {
            String base = "nodes." + node.id();
            yaml.set(base + ".world", node.worldName());
            yaml.set(base + ".x", round2(node.x()));
            yaml.set(base + ".y", round2(node.y()));
            yaml.set(base + ".z", round2(node.z()));
            yaml.set(base + ".speed-kmh", node.speedLimitKmh());
            yaml.set(base + ".stop", node.stopNode());
            yaml.set(base + ".next", node.nextNodeIds());
        }
        yaml.save(file.toFile());
    }

    /** Fast squared-distance + forward-cone obstacle check (zero Bukkit entity scans). */
    public static boolean isObstacleAhead(
            double selfX, double selfZ, float selfYawDeg,
            double otherX, double otherZ, double maxRangeBlocks
    ) {
        double dx = otherX - selfX;
        double dz = otherZ - selfZ;
        double distSq = dx * dx + dz * dz;
        if (distSq < 0.01 || distSq > maxRangeBlocks * maxRangeBlocks) return false;
        double yawRad = Math.toRadians(-selfYawDeg);
        double fx = Math.sin(yawRad);
        double fz = Math.cos(yawRad);
        double dist = Math.sqrt(distSq);
        double dot = (dx * fx + dz * fz) / dist;
        return dot > 0.72; // ~44-degree forward cone
    }

    private static double dist3(RoadNode a, RoadNode b) {
        double dx = b.x() - a.x();
        double dy = b.y() - a.y();
        double dz = b.z() - a.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
