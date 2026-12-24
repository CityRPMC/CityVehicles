package com.cityvehicles.integration;

import org.bukkit.Bukkit;
import org.bukkit.Location;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * Zero-dependency reflection bridge to live {@code Minetorio-1.0.5.jar}.
 * <p>Provides direct power inspection/draining from {@code Battery2}, {@code BatteryBank}, and
 * {@code CrudeBattery} blocks, plus Minetorio factory network authorization checks.
 */
public class MinetorioBridge {

    private boolean resolved = false;
    private boolean available = false;

    private Method mtApiGetDevice;
    private Class<?> battery2Class;
    private Method batteryGetStored;
    private Method batteryGetCapacity;
    private Method batteryHasPower;
    private Method batteryRemovePower;
    private Method deviceIsAuthorizedUuid;
    private Method deviceGetGrid;
    private Method deviceGetPlacerUuid;
    private Method gridHasPower;
    private Method gridConsumePower;

    public boolean isAvailable() {
        resolveIfNeeded();
        return available;
    }

    private void resolveIfNeeded() {
        if (resolved) return;
        resolved = true;
        try {
            if (Bukkit.getServer() == null || !Bukkit.getPluginManager().isPluginEnabled("Minetorio")) {
                return;
            }
            Class<?> mtApi = Class.forName("com.MT.xxxtrigger50xxx.API.MTAPI");
            Class<?> deviceClass = Class.forName("com.MT.xxxtrigger50xxx.Devices.Device");
            Class<?> gridClass = Class.forName("com.MT.xxxtrigger50xxx.PowerGrid.PowerGrid");
            battery2Class = Class.forName("com.MT.xxxtrigger50xxx.Devices.Battery2");

            mtApiGetDevice = mtApi.getMethod("getDevice", Location.class);
            batteryGetStored = battery2Class.getMethod("getStored");
            batteryGetCapacity = battery2Class.getMethod("getCapacity");
            batteryHasPower = battery2Class.getMethod("hasPower", int.class);
            batteryRemovePower = battery2Class.getMethod("removePower", int.class);
            deviceIsAuthorizedUuid = deviceClass.getMethod("isAuthorized", UUID.class);
            deviceGetGrid = deviceClass.getMethod("getGrid");
            deviceGetPlacerUuid = deviceClass.getMethod("getPlacerUUID");
            gridHasPower = gridClass.getMethod("hasPower", int.class);
            gridConsumePower = gridClass.getMethod("consumePower", deviceClass, int.class);
            available = true;
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("Minetorio", "init", t);
            available = false;
        }
    }

    private Object getDevice(Location loc) {
        if (loc == null || !isAvailable()) return null;
        try {
            return mtApiGetDevice.invoke(null, loc);
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("Minetorio", "getDevice", t);
            return null;
        }
    }

    /** Returns {@code true} iff a Minetorio {@code Battery2} (incl. {@code BatteryBank}/{@code CrudeBattery}) sits at {@code loc}. */
    public boolean isBatteryBlock(Location loc) {
        Object dev = getDevice(loc);
        return dev != null && battery2Class.isInstance(dev);
    }

    /** Returns stored power inside the battery at {@code loc}, or {@code -1} if not a battery. */
    public int getBatteryStoredPower(Location loc) {
        Object dev = getDevice(loc);
        if (dev == null || !battery2Class.isInstance(dev)) return -1;
        try {
            Object val = batteryGetStored.invoke(dev);
            return val instanceof Number n ? n.intValue() : 0;
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("Minetorio", "getStored", t);
            return -1;
        }
    }

    /** Returns capacity of the battery at {@code loc}, or {@code -1} if not a battery. */
    public int getBatteryCapacity(Location loc) {
        Object dev = getDevice(loc);
        if (dev == null || !battery2Class.isInstance(dev)) return -1;
        try {
            Object val = batteryGetCapacity.invoke(dev);
            return val instanceof Number n ? n.intValue() : 0;
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("Minetorio", "getCapacity", t);
            return -1;
        }
    }

    /** Returns the placer UUID of the Minetorio device at {@code loc}, or {@code null}. */
    public UUID getDeviceOwnerUuid(Location loc) {
        Object dev = getDevice(loc);
        if (dev == null) return null;
        try {
            Object val = deviceGetPlacerUuid.invoke(dev);
            return val instanceof UUID u ? u : null;
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("Minetorio", "getPlacerUUID", t);
            return null;
        }
    }

    /**
     * Drains {@code powerCost} from the Minetorio battery at {@code loc}, falling back to its
     * connected {@code PowerGrid} if the battery alone doesn't hold enough charge.
     * Returns {@code false} when no battery exists or power is insufficient.
     */
    public boolean drainBatteryPower(Location loc, int powerCost) {
        if (powerCost <= 0) return true;
        Object dev = getDevice(loc);
        if (dev == null || !battery2Class.isInstance(dev)) return false;
        try {
            Object has = batteryHasPower.invoke(dev, powerCost);
            if (Boolean.TRUE.equals(has)) {
                batteryRemovePower.invoke(dev, powerCost);
                return true;
            }
            Object grid = deviceGetGrid.invoke(dev);
            if (grid != null) {
                Object gHas = gridHasPower.invoke(grid, powerCost);
                if (Boolean.TRUE.equals(gHas)) {
                    gridConsumePower.invoke(grid, dev, powerCost);
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("Minetorio", "drainBatteryPower", t);
            return false;
        }
    }

    /** Returns {@code true} if {@code playerUuid} is the placer or authorized/shared on the Minetorio device network at {@code loc}. */
    public boolean isNetworkMember(Location loc, UUID playerUuid) {
        if (playerUuid == null) return false;
        Object dev = getDevice(loc);
        if (dev == null) return false;
        try {
            Object auth = deviceIsAuthorizedUuid.invoke(dev, playerUuid);
            if (Boolean.TRUE.equals(auth)) return true;
            Object placer = deviceGetPlacerUuid.invoke(dev);
            return playerUuid.equals(placer);
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("Minetorio", "isAuthorized", t);
            return false;
        }
    }
}
