package com.cityvehicles.integration;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;

/**
 * Shared zero-hard-dependency reflection helpers for optional external plugin bridges.
 * Every lookup is null-safe for headless unit tests and logs failures via {@link BridgeLogger}.
 */
public final class ReflectiveHook {

    private ReflectiveHook() {}

    /** Returns the named plugin if Bukkit is running and the plugin is enabled, otherwise {@code null}. */
    public static Plugin findEnabledPlugin(String pluginName) {
        if (pluginName == null || pluginName.isBlank() || Bukkit.getServer() == null) {
            return null;
        }
        Plugin p = Bukkit.getPluginManager().getPlugin(pluginName);
        return (p != null && p.isEnabled()) ? p : null;
    }

    /** Loads a class by name, returning {@code null} when absent on the classpath. */
    public static Class<?> findClass(String className) {
        if (className == null || className.isBlank()) {
            return null;
        }
        try {
            return Class.forName(className);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Resolves a public method by name and parameter types, returning {@code null} when absent. */
    public static Method findMethod(Class<?> cls, String name, Class<?>... paramTypes) {
        if (cls == null || name == null || name.isBlank()) {
            return null;
        }
        try {
            return cls.getMethod(name, paramTypes);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Invokes {@code method} on {@code target} with {@code args}. On failure, records the error
     * via {@link BridgeLogger#logFailureOnce} and returns {@code null}.
     */
    public static Object invoke(String bridgeName, String operation, Method method, Object target, Object... args) {
        if (method == null) {
            return null;
        }
        try {
            return method.invoke(target, args);
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce(bridgeName, operation, t);
            return null;
        }
    }
}
