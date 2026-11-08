package com.cityvehicles.importer;

import com.cityvehicles.model.BoneNode;
import com.cityvehicles.model.BoneRole;
import com.cityvehicles.model.DisplayCubeSpec;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Importer for InfiniteVehicles (.yml) COMPOUND models and vehicle configuration files.
 * Supports both map-based (`parts: { part-1: ... }`) and list-based (`parts: [ { sections: [...] } ]`)
 * compound definitions, preserving exact BlockData states (`minecraft:blackstone_stairs[facing=south,half=top,...]`)
 * and converting them into native resource-pack-free {@link VehicleTemplate} blueprints.
 */
public final class InfiniteVehiclesImporter {

    public VehicleTemplate importFromYamlFiles(Path modelYamlPath, Path vehicleYamlPath) {
        YamlConfiguration modelCfg = YamlConfiguration.loadConfiguration(modelYamlPath.toFile());
        YamlConfiguration vehicleCfg = vehicleYamlPath != null && vehicleYamlPath.toFile().exists()
                ? YamlConfiguration.loadConfiguration(vehicleYamlPath.toFile())
                : new YamlConfiguration();
        return parseConfigurations(modelCfg, vehicleCfg, modelYamlPath.getFileName().toString().replace(".yml", ""));
    }

    public VehicleTemplate parseConfigurations(YamlConfiguration modelCfg, YamlConfiguration vehicleCfg, String fallbackId) {
        String id = vehicleCfg.getString("id", modelCfg.getString("id", fallbackId));
        String name = vehicleCfg.getString("name", id);

        String catHint = id;
        ConfigurationSection controllersSec = vehicleCfg.getConfigurationSection("controllers");
        if (controllersSec != null && !controllersSec.getKeys(false).isEmpty()) {
            catHint = String.join("_", controllersSec.getKeys(false));
        }
        VehicleCategory category = VehicleCategory.fromTypeString(catHint);

        Map<String, BoneNode> rawBones = new LinkedHashMap<>();
        List<DisplayCubeSpec> rawCubes = new ArrayList<>();
        List<SeatSpec> rawSeats = new ArrayList<>();

        // 1. Parse seats (supports both ConfigurationSection map and List<Map>)
        parseSeatsFromConfig(modelCfg, rawSeats);
        if (rawSeats.isEmpty()) {
            parseSeatsFromConfig(vehicleCfg, rawSeats);
        }
        if (rawSeats.isEmpty()) {
            rawSeats.add(new SeatSpec("p_driver", 0, true, 0.0, 0.35, 0.0, 0f, "chassis"));
        }

        // 2. Parse parts (supports both ConfigurationSection map and List<Map>)
        ConfigurationSection partsSec = modelCfg.getConfigurationSection("parts");
        if (partsSec != null) {
            int partIdx = 0;
            for (String key : partsSec.getKeys(false)) {
                ConfigurationSection pSec = partsSec.getConfigurationSection(key);
                if (pSec == null) continue;
                String partId = pSec.getString("id", key);
                BoneRole role = BoneRole.inferFromBoneName(partId);
                List<DisplayCubeSpec> partCubes = new ArrayList<>();

                ConfigurationSection sectionsSec = pSec.getConfigurationSection("sections");
                if (sectionsSec != null) {
                    int secIdx = 0;
                    for (String secKey : sectionsSec.getKeys(false)) {
                        ConfigurationSection sSec = sectionsSec.getConfigurationSection(secKey);
                        if (sSec == null) continue;
                        DisplayCubeSpec c = parseSectionCube(partId, secKey, role, sSec.getValues(false), secIdx++);
                        partCubes.add(c);
                        rawCubes.add(c);
                    }
                } else if (pSec.contains("material") || pSec.contains("offset")) {
                    DisplayCubeSpec c = parseSectionCube(partId, partId, role, pSec.getValues(false), partIdx);
                    partCubes.add(c);
                    rawCubes.add(c);
                }
                rawBones.put(partId, new BoneNode(partId, null, role, new float[]{0f, 0f, 0f}, new float[]{0f, 0f, 0f}, List.of(), partCubes));
                partIdx++;
            }
        } else {
            List<Map<?, ?>> partsList = modelCfg.getMapList("parts");
            int partIdx = 0;
            for (Map<?, ?> partMap : partsList) {
                String partId = partMap.get("id") != null ? String.valueOf(partMap.get("id")) : "part_" + partIdx;
                BoneRole role = BoneRole.inferFromBoneName(partId);
                List<DisplayCubeSpec> partCubes = new ArrayList<>();

                Object sectionsObj = partMap.get("sections");
                if (sectionsObj instanceof List<?> secList) {
                    int secIdx = 0;
                    for (Object secItem : secList) {
                        if (!(secItem instanceof Map<?, ?> secMap)) continue;
                        String secId = secMap.get("id") != null ? String.valueOf(secMap.get("id")) : partId + "_" + secIdx;
                        DisplayCubeSpec cube = parseSectionCube(partId, secId, role, secMap, secIdx);
                        partCubes.add(cube);
                        rawCubes.add(cube);
                        secIdx++;
                    }
                } else if (partMap.containsKey("material") || partMap.containsKey("offset")) {
                    DisplayCubeSpec cube = parseSectionCube(partId, partId, role, partMap, partIdx);
                    partCubes.add(cube);
                    rawCubes.add(cube);
                }
                rawBones.put(partId, new BoneNode(partId, null, role, new float[]{0f, 0f, 0f}, new float[]{0f, 0f, 0f}, List.of(), partCubes));
                partIdx++;
            }
        }

        // 3. Center horizontally and ground minY at y = 0.0 so compound blocks sit cleanly on the road
        float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE;
        float minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        float minZ = Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (DisplayCubeSpec c : rawCubes) {
            minX = Math.min(minX, c.minX());
            maxX = Math.max(maxX, c.minX() + c.widthX());
            minY = Math.min(minY, c.minY());
            maxY = Math.max(maxY, c.minY() + c.heightY());
            minZ = Math.min(minZ, c.minZ());
            maxZ = Math.max(maxZ, c.minZ() + c.depthZ());
        }
        float shiftX = rawCubes.isEmpty() ? 0f : -((minX + maxX) * 0.5f);
        float shiftY = rawCubes.isEmpty() ? 0f : -minY;
        float shiftZ = rawCubes.isEmpty() ? 0f : -((minZ + maxZ) * 0.5f);

        List<DisplayCubeSpec> cubes = new ArrayList<>(rawCubes.size());
        Map<String, List<DisplayCubeSpec>> byBone = new LinkedHashMap<>();
        for (DisplayCubeSpec c : rawCubes) {
            DisplayCubeSpec shifted = new DisplayCubeSpec(
                    c.id(),
                    c.name(),
                    c.parentBone(),
                    c.role(),
                    c.blockMaterial(),
                    c.itemMaterial(),
                    c.customModelData(),
                    c.rgbTint(),
                    new float[]{c.from()[0] + shiftX, c.from()[1] + shiftY, c.from()[2] + shiftZ},
                    new float[]{c.to()[0] + shiftX, c.to()[1] + shiftY, c.to()[2] + shiftZ},
                    new float[]{c.pivot()[0] + shiftX, c.pivot()[1] + shiftY, c.pivot()[2] + shiftZ},
                    c.rotationEulerDeg(),
                    c.dyeable(),
                    c.emissive(),
                    c.textContent(),
                    c.blockDataString()
            );
            cubes.add(shifted);
            byBone.computeIfAbsent(c.parentBone(), k -> new ArrayList<>()).add(shifted);
        }

        Map<String, BoneNode> bones = new LinkedHashMap<>();
        for (Map.Entry<String, BoneNode> entry : rawBones.entrySet()) {
            BoneNode b = entry.getValue();
            bones.put(entry.getKey(), new BoneNode(
                    b.name(), b.parentName(), b.role(), b.pivot(), b.rotationEulerDeg(),
                    b.childBones(), byBone.getOrDefault(entry.getKey(), List.of())
            ));
        }

        List<SeatSpec> seats = new ArrayList<>(rawSeats.size());
        for (SeatSpec s : rawSeats) {
            seats.add(new SeatSpec(
                    s.id(), s.index(), s.driver(),
                    s.xOffset(), Math.max(0.25, s.yOffset() - 1.5), s.zOffset(),
                    s.yawOffset(), s.parentBone()
            ));
        }

        double maxHealth = modelCfg.getDouble("max-health", 200.0);
        VehicleStatSpec defaults = VehicleStatSpec.defaultForCategory(category);
        double width = rawCubes.isEmpty() ? defaults.hitboxWidth() : Math.max(1.2, maxX - minX);
        double height = rawCubes.isEmpty() ? defaults.hitboxHeight() : Math.max(1.2, maxY - minY);
        double length = rawCubes.isEmpty() ? defaults.hitboxLength() : Math.max(1.8, maxZ - minZ);

        VehicleStatSpec stats = new VehicleStatSpec(
                defaults.baseMaxSpeedKmh(), defaults.maxSpeedUpgradeBonusKmh(), defaults.maxSpeedUpgradeStepKmh(), defaults.maxSpeedUpgradeCost(),
                defaults.baseFuelTankLiters(), defaults.maxFuelTankBonusLiters(), defaults.fuelTankUpgradeStepLiters(), defaults.fuelTankUpgradeCost(),
                defaults.fuelConsumptionRate(), defaults.fuelTypeId(),
                defaults.baseAcceleration(), defaults.maxAccelerationBonus(), defaults.accelerationUpgradeStep(), defaults.accelerationUpgradeCost(),
                defaults.baseTurningRadius(), defaults.maxTurningRadiusBonus(), defaults.turningUpgradeStep(), defaults.turningUpgradeCost(),
                defaults.brakeForce(), maxHealth,
                defaults.handbrakeDriftEnabled(), defaults.realisticGearboxEnabled(), defaults.hornEnabled(), defaults.hornSound(),
                length, width, height, defaults.surfaceMultipliers()
        );

        return new VehicleTemplate(
                id,
                name,
                category,
                VehicleTemplate.SourceFormat.INFINITE_VEHICLES_YML,
                stats,
                bones,
                cubes,
                seats,
                Map.of(),
                List.of(0xD32F2F, 0x1976D2, 0x388E3C, 0xFBC02D, 0x212121, 0xECEFF1),
                18000.0,
                "cityvehicles.buy." + id.toLowerCase(),
                "cityvehicles.drive." + id.toLowerCase(),
                3,
                null,
                null
        );
    }

    private void parseSeatsFromConfig(YamlConfiguration cfg, List<SeatSpec> seatsOut) {
        ConfigurationSection seatsSec = cfg.getConfigurationSection("seats");
        if (seatsSec != null) {
            int idx = seatsOut.size();
            for (String key : seatsSec.getKeys(false)) {
                ConfigurationSection sSec = seatsSec.getConfigurationSection(key);
                if (sSec == null) continue;
                boolean main = sSec.getBoolean("main", idx == 0);
                double ox = sSec.getDouble("offset.x", 0.0);
                double oy = sSec.getDouble("offset.y", 1.85);
                double oz = sSec.getDouble("offset.z", 0.0);
                seatsOut.add(new SeatSpec(main ? "p_driver" : "p_seat" + idx, idx, main, ox, oy, oz, 0f, "chassis"));
                idx++;
            }
            return;
        }
        List<Map<?, ?>> seatMaps = cfg.getMapList("seats");
        int seatIdx = seatsOut.size();
        for (Map<?, ?> sMap : seatMaps) {
            boolean main = Boolean.TRUE.equals(sMap.get("main")) || seatIdx == 0;
            double ox = 0.0, oy = 1.85, oz = 0.0;
            Object offsetObj = sMap.get("offset");
            if (offsetObj instanceof Map<?, ?> offMap) {
                ox = toDouble(offMap.get("x"), 0.0);
                oy = toDouble(offMap.get("y"), 1.85);
                oz = toDouble(offMap.get("z"), 0.0);
            }
            seatsOut.add(new SeatSpec(main ? "p_driver" : "p_seat" + seatIdx, seatIdx, main, ox, oy, oz, 0f, "chassis"));
            seatIdx++;
        }
    }

    private DisplayCubeSpec parseSectionCube(String partId, String secId, BoneRole role, Map<?, ?> secMap, int secIdx) {
        String matName = secMap.get("material") != null ? String.valueOf(secMap.get("material")) : "IRON_BLOCK";
        Material mat = parseMaterialSafe(matName, Material.IRON_BLOCK);
        String blockDataStr = extractString(secMap.get("data"), "value", null);

        float ox = (float) extractCoord(secMap.get("offset"), "x", 0.0);
        float oy = (float) extractCoord(secMap.get("offset"), "y", 0.0);
        float oz = (float) extractCoord(secMap.get("offset"), "z", 0.0);

        float sx = (float) extractCoord(secMap.get("scale"), "x", 1.0);
        float sy = (float) extractCoord(secMap.get("scale"), "y", 1.0);
        float sz = (float) extractCoord(secMap.get("scale"), "z", 1.0);

        float rx = (float) extractCoord(secMap.get("rotation"), "x", 0.0);
        float ry = (float) extractCoord(secMap.get("rotation"), "y", 0.0);
        float rz = (float) extractCoord(secMap.get("rotation"), "z", 0.0);

        // In InfiniteVehicles, offset is the BlockDisplay min-corner translation
        float[] from = new float[]{ox, oy, oz};
        float[] to = new float[]{ox + sx, oy + sy, oz + sz};
        float[] pivot = new float[]{ox + sx * 0.5f, oy + sy * 0.5f, oz + sz * 0.5f};

        boolean dyeable = (mat.name().endsWith("_CONCRETE") || mat.name().endsWith("_TERRACOTTA") || mat.name().endsWith("_WOOL"))
                && !mat.name().startsWith("BLACK_") && !mat.name().startsWith("GRAY_");
        boolean isItemOnly = mat.name().endsWith("_HEAD") || mat.name().endsWith("_SKULL") || mat.name().contains("ARMOR") || mat.name().contains("HOE");
        return new DisplayCubeSpec(
                partId + "_" + secId + "_" + secIdx,
                secId,
                partId,
                role,
                isItemOnly ? Material.IRON_BLOCK : mat,
                isItemOnly ? mat : null,
                null,
                0xFFFFFF,
                from,
                to,
                pivot,
                new float[]{rx, ry, rz},
                dyeable,
                mat == Material.SEA_LANTERN || mat == Material.GLOWSTONE,
                null,
                blockDataStr
        );
    }

    private static Material parseMaterialSafe(String name, Material fallback) {
        if (name == null || name.isBlank()) return fallback;
        try {
            return Material.valueOf(name.trim().toUpperCase().replace("MINECRAFT:", ""));
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }

    private static double extractCoord(Object holder, String key, double fallback) {
        if (holder instanceof ConfigurationSection sec) {
            return sec.getDouble(key, fallback);
        }
        if (holder instanceof Map<?, ?> map) {
            return toDouble(map.get(key), fallback);
        }
        return fallback;
    }

    private static String extractString(Object holder, String key, String fallback) {
        if (holder instanceof ConfigurationSection sec) {
            return sec.getString(key, fallback);
        }
        if (holder instanceof Map<?, ?> map) {
            Object val = map.get(key);
            return val != null ? String.valueOf(val) : fallback;
        }
        return fallback;
    }

    private static double toDouble(Object o, double fallback) {
        if (o instanceof Number n) {
            return n.doubleValue();
        }
        if (o != null) {
            try {
                return Double.parseDouble(String.valueOf(o));
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }
}
