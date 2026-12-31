package com.cityvehicles.integration;

import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * Zero-dependency, PlugMan-safe reflective bridge to {@code CitySwag} (Phase 7 Jewelry perks):
 * <ul>
 *   <li>Copper Jewelry {@code vehicleRepairBonus} (+4% to +18% faster vehicle repairs)</li>
 *   <li>Diamond Jewelry {@code crashTraumaReduction} (-10% to -35% high-speed crash injury risk)</li>
 * </ul>
 */
public final class CitySwagBridge {

    private static volatile Plugin cachedPlugin;
    private static volatile Object cachedEffectBridge;
    private static volatile Method getActiveFitMethod;
    private static volatile Method repairBonusMethod;
    private static volatile Method crashReductionMethod;

    private CitySwagBridge() {}

    public static double getVehicleRepairBonus(UUID playerUuid) {
        Object fit = resolveActiveFit(playerUuid);
        if (fit == null) return 0.0;
        try {
            Method m = repairBonusMethod;
            if (m == null || m.getDeclaringClass() != fit.getClass()) {
                m = fit.getClass().getMethod("vehicleRepairBonus");
                repairBonusMethod = m;
            }
            Object res = m.invoke(fit);
            return res instanceof Number n ? Math.max(0.0, Math.min(1.0, n.doubleValue())) : 0.0;
        } catch (Throwable ignored) {
            return 0.0;
        }
    }

    public static double getCrashTraumaReduction(UUID playerUuid) {
        Object fit = resolveActiveFit(playerUuid);
        if (fit == null) return 0.0;
        try {
            Method m = crashReductionMethod;
            if (m == null || m.getDeclaringClass() != fit.getClass()) {
                m = fit.getClass().getMethod("crashTraumaReduction");
                crashReductionMethod = m;
            }
            Object res = m.invoke(fit);
            return res instanceof Number n ? Math.max(0.0, Math.min(0.85, n.doubleValue())) : 0.0;
        } catch (Throwable ignored) {
            return 0.0;
        }
    }

    private static Object resolveActiveFit(UUID playerUuid) {
        if (playerUuid == null) return null;
        Plugin swag = ReflectiveHook.findEnabledPlugin("CitySwag");
        if (swag == null) {
            cachedPlugin = null;
            cachedEffectBridge = null;
            return null;
        }
        try {
            if (swag != cachedPlugin || cachedEffectBridge == null || getActiveFitMethod == null) {
                Object bridge = swag.getClass().getMethod("getEffectManager").invoke(swag);
                if (bridge == null) return null;
                getActiveFitMethod = bridge.getClass().getMethod("getActiveFit", UUID.class);
                cachedEffectBridge = bridge;
                cachedPlugin = swag;
                repairBonusMethod = null;
                crashReductionMethod = null;
            }
            return getActiveFitMethod.invoke(cachedEffectBridge, playerUuid);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
