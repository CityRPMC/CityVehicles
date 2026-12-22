package com.cityvehicles.traffic;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Human- and tool-editable street graph ({@code plugins/CityVehicles/roads.yml}) powering ambient traffic.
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
            if (!node.worldName().equals(worldName)) continue;
            double dSq = node.distanceSquared(x, y, z);
            if (dSq < bestSq) {
                bestSq = dSq;
                best = node;
            }
        }
        return Optional.ofNullable(best);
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

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
