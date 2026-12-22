package com.cityvehicles.integration;

import org.bukkit.Location;
import org.bukkit.configuration.file.FileConfiguration;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Logger;

/**
 * Optional reflection-safe WorldGuard bridge ({@code cv-allow-vehicles} flag) plus configurable
 * city {@code speed-zones} for live speed-camera alerts — zero hard dependency on WorldGuard.
 */
public class WorldGuardBridge {

    public record SpeedZone(String name, String worldName, double minX, double maxX, double minZ, double maxZ, double limitKmh) {
        public boolean contains(String world, double x, double z) {
            return worldName.equals(world) && x >= minX && x <= maxX && z >= minZ && z <= maxZ;
        }
    }

    private Object allowVehiclesFlag;
    private boolean wgHooked;
    private final List<SpeedZone> speedZones = new ArrayList<>();

    /** Call during {@code onLoad()} before WorldGuard finishes freezing its flag registry. */
    public void registerFlagIfPresent(Logger logger) {
        try {
            Class<?> wgClass = Class.forName("com.sk89q.worldguard.WorldGuard");
            Class<?> stateFlagClass = Class.forName("com.sk89q.worldguard.protection.flags.StateFlag");
            Object wg = wgClass.getMethod("getInstance").invoke(null);
            Object registry = wg.getClass().getMethod("getFlagRegistry").invoke(wg);
            Object flag = stateFlagClass.getConstructor(String.class, boolean.class).newInstance("cv-allow-vehicles", true);
            Method register = registry.getClass().getMethod("register", Class.forName("com.sk89q.worldguard.protection.flags.Flag"));
            register.invoke(registry, flag);
            this.allowVehiclesFlag = flag;
            this.wgHooked = true;
            if (logger != null) logger.info("Hooked WorldGuard flag: cv-allow-vehicles");
        } catch (Throwable ignored) {
            this.wgHooked = false;
        }
    }

    public boolean isWorldGuardHooked() {
        return wgHooked;
    }

    public void loadSpeedZones(FileConfiguration config) {
        speedZones.clear();
        if (config == null) return;
        for (Map<?, ?> raw : config.getMapList("speed-zones")) {
            try {
                String name = raw.get("name") != null ? String.valueOf(raw.get("name")) : "Speed Zone";
                String world = raw.get("world") != null ? String.valueOf(raw.get("world")) : "world";
                double minX = toDouble(raw.get("min-x"), 0);
                double maxX = toDouble(raw.get("max-x"), 0);
                double minZ = toDouble(raw.get("min-z"), 0);
                double maxZ = toDouble(raw.get("max-z"), 0);
                double limit = toDouble(raw.get("limit-kmh"), 60.0);
                speedZones.add(new SpeedZone(name, world, Math.min(minX, maxX), Math.max(minX, maxX),
                        Math.min(minZ, maxZ), Math.max(minZ, maxZ), limit));
            } catch (Exception ignored) {
            }
        }
    }

    public Optional<SpeedZone> findSpeedZone(String worldName, double x, double z) {
        if (worldName == null || speedZones.isEmpty()) return Optional.empty();
        for (SpeedZone zone : speedZones) {
            if (zone.contains(worldName, x, z)) {
                return Optional.of(zone);
            }
        }
        return Optional.empty();
    }

    public boolean isVehicleAllowed(Location loc) {
        if (!wgHooked || allowVehiclesFlag == null || loc == null || loc.getWorld() == null) {
            return true;
        }
        try {
            Class<?> wgClass = Class.forName("com.sk89q.worldguard.WorldGuard");
            Class<?> adapterClass = Class.forName("com.sk89q.worldedit.bukkit.BukkitAdapter");
            Object wg = wgClass.getMethod("getInstance").invoke(null);
            Object container = wg.getClass().getMethod("getPlatform").invoke(wg);
            Object regionContainer = container.getClass().getMethod("getRegionContainer").invoke(container);
            Object query = regionContainer.getClass().getMethod("createQuery").invoke(regionContainer);
            Object weLoc = adapterClass.getMethod("adapt", Location.class).invoke(null, loc);
            Method testState = query.getClass().getMethod(
                    "testState",
                    Class.forName("com.sk89q.worldedit.util.Location"),
                    Class.forName("com.sk89q.worldguard.protection.association.RegionAssociable"),
                    Class.forName("[Lcom.sk89q.worldguard.protection.flags.StateFlag;")
            );
            Object arr = java.lang.reflect.Array.newInstance(Class.forName("com.sk89q.worldguard.protection.flags.StateFlag"), 1);
            java.lang.reflect.Array.set(arr, 0, allowVehiclesFlag);
            Object res = testState.invoke(query, weLoc, null, arr);
            return !(res instanceof Boolean b) || b;
        } catch (Throwable t) {
            return true;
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
}
