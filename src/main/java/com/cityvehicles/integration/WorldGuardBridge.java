package com.cityvehicles.integration;

import org.bukkit.Location;
import org.bukkit.configuration.file.FileConfiguration;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Logger;

/**
 * Optional reflection-safe WorldGuard bridge registering {@code cv-allow-vehicles},
 * {@code cityvehicles-spawn}, and {@code cityvehicles-drive} flags plus configurable
 * city {@code speed-zones} for live speed-camera alerts — zero hard dependency on WorldGuard.
 */
public class WorldGuardBridge {

    public record SpeedZone(String name, String worldName, double minX, double maxX, double minZ, double maxZ, double limitKmh) {
        public boolean contains(String world, double x, double z) {
            return worldName.equals(world) && x >= minX && x <= maxX && z >= minZ && z <= maxZ;
        }
    }

    private Object allowVehiclesFlag;
    private Object spawnFlag;
    private Object driveFlag;
    private boolean wgHooked;
    private final List<SpeedZone> speedZones = new ArrayList<>();

    /** Call during {@code onLoad()} before WorldGuard finishes freezing its flag registry. */
    public void registerFlagIfPresent(Logger logger) {
        try {
            Class<?> wgClass = Class.forName("com.sk89q.worldguard.WorldGuard");
            Class<?> stateFlagClass = Class.forName("com.sk89q.worldguard.protection.flags.StateFlag");
            Class<?> flagClass = Class.forName("com.sk89q.worldguard.protection.flags.Flag");
            Object wg = wgClass.getMethod("getInstance").invoke(null);
            Object registry = wg.getClass().getMethod("getFlagRegistry").invoke(wg);
            Method register = registry.getClass().getMethod("register", flagClass);
            Method get = registry.getClass().getMethod("get", String.class);

            this.allowVehiclesFlag = registerOrGet(registry, register, get, stateFlagClass, "cv-allow-vehicles", true);
            this.spawnFlag = registerOrGet(registry, register, get, stateFlagClass, "cityvehicles-spawn", true);
            this.driveFlag = registerOrGet(registry, register, get, stateFlagClass, "cityvehicles-drive", true);
            this.wgHooked = true;
            if (logger != null) {
                logger.info("Hooked WorldGuard flags: cv-allow-vehicles, cityvehicles-spawn, cityvehicles-drive");
            }
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("WorldGuard", "hookWorldGuard", t);
            this.wgHooked = false;
        }
    }

    private static Object registerOrGet(Object registry, Method register, Method get, Class<?> stateFlagClass, String name, boolean def) throws Exception {
        Object existing = get.invoke(registry, name);
        if (existing != null) {
            return existing;
        }
        Object flag = stateFlagClass.getConstructor(String.class, boolean.class).newInstance(name, def);
        try {
            register.invoke(registry, flag);
            return flag;
        } catch (Throwable conflict) {
            return get.invoke(registry, name);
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
            } catch (Exception e) {
                BridgeLogger.logFailureOnce("WorldGuard", "loadSpeedZones", e);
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

    public boolean isSpawnAllowed(Location loc) {
        return testStateFlag(loc, allowVehiclesFlag) && testStateFlag(loc, spawnFlag);
    }

    public boolean isDriveAllowed(Location loc) {
        return testStateFlag(loc, allowVehiclesFlag) && testStateFlag(loc, driveFlag);
    }

    public boolean isVehicleAllowed(Location loc) {
        return isDriveAllowed(loc);
    }

    /** Returns {@code true} when WorldGuard's {@code pvp} flag allows PvP at {@code loc} (or WG is absent). */
    public boolean isPvpAllowed(Location loc) {
        if (!wgHooked || loc == null || loc.getWorld() == null) {
            return true;
        }
        try {
            Class<?> flagsClass = Class.forName("com.sk89q.worldguard.protection.flags.Flags");
            Object pvpFlag = flagsClass.getField("PVP").get(null);
            return testStateFlag(loc, pvpFlag);
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("WorldGuard", "isPvpAllowed", t);
            return true;
        }
    }

    /** Returns true when {@code loc} falls inside any named WorldGuard region (case-insensitive). */
    public boolean isInAnyRegion(Location loc, Collection<String> regionIds) {
        if (!wgHooked || loc == null || loc.getWorld() == null || regionIds == null || regionIds.isEmpty()) {
            return false;
        }
        try {
            Class<?> wgClass = Class.forName("com.sk89q.worldguard.WorldGuard");
            Class<?> adapterClass = Class.forName("com.sk89q.worldedit.bukkit.BukkitAdapter");
            Object wg = wgClass.getMethod("getInstance").invoke(null);
            Object platform = wg.getClass().getMethod("getPlatform").invoke(wg);
            Object container = platform.getClass().getMethod("getRegionContainer").invoke(platform);
            Object query = container.getClass().getMethod("createQuery").invoke(container);
            Object weLoc = adapterClass.getMethod("adapt", Location.class).invoke(null, loc);
            Object applicable = query.getClass().getMethod("getApplicableRegions", Class.forName("com.sk89q.worldedit.util.Location")).invoke(query, weLoc);
            if (applicable == null) return false;
            Object regionsObj = applicable.getClass().getMethod("getRegions").invoke(applicable);
            if (!(regionsObj instanceof Collection<?> regions)) return false;
            for (Object region : regions) {
                if (region == null) continue;
                Object idObj = region.getClass().getMethod("getId").invoke(region);
                if (idObj == null) continue;
                String id = String.valueOf(idObj).toLowerCase(Locale.ROOT);
                for (String wanted : regionIds) {
                    if (wanted != null && id.equals(wanted.trim().toLowerCase(Locale.ROOT))) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("WorldGuard", "isInAnyRegion", t);
            return false;
        }
    }

    private boolean testStateFlag(Location loc, Object flag) {
        if (!wgHooked || flag == null || loc == null || loc.getWorld() == null) {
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
            java.lang.reflect.Array.set(arr, 0, flag);
            Object res = testState.invoke(query, weLoc, null, arr);
            return !(res instanceof Boolean b) || b;
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("WorldGuard", "testStateFlag", t);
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
