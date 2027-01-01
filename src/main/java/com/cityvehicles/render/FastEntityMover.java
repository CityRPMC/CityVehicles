package com.cityvehicles.render;

import io.papermc.paper.entity.TeleportFlag;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * High-frequency entity position updater that invokes NMS {@code Entity#snapTo(double, double, double, float, float)}
 * (or equivalent versioned method) so Paper's {@code ServerEntity#sendChanges()} emits clean delta packets at 20 Hz
 * without triggering {@code TeleportTransition} passenger resyncs or rubber-banding.
 * <p>Falls back cleanly to {@link Entity#teleport(Location, TeleportFlag...)} for cross-world moves,
 * non-CraftEntity mocks/proxies, or if NMS resolution fails on an unexpected server build.
 */
public final class FastEntityMover {

    private static final String[] MOVE_METHOD_CANDIDATES = {
            "snapTo", "moveTo", "absSnapTo", "absMoveTo", "setLocation"
    };
    private static final MethodType MOVE_METHOD_TYPE = MethodType.methodType(
            void.class, double.class, double.class, double.class, float.class, float.class
    );

    private static final Map<Class<?>, MethodHandle> GET_HANDLE_CACHE = new ConcurrentHashMap<>();
    private static final MethodHandle NO_HANDLE = MethodHandles.empty(MethodType.methodType(Object.class, Object.class));

    private static volatile boolean nmsResolved;
    private static volatile MethodHandle setPositionHandle;
    private static volatile boolean loggedInvokeError;

    private FastEntityMover() {
    }

    /**
     * Moves {@code entity} to {@code target} smoothly on the same world using NMS {@code snapTo},
     * falling back to {@code Entity#teleport(target, RETAIN_PASSENGERS)} when unavailable.
     */
    @SuppressWarnings("removal")
    public static void move(Entity entity, Location target) {
        if (entity == null || target == null) {
            return;
        }
        if (entity.getWorld() == target.getWorld() && tryNmsMove(entity, target)) {
            return;
        }
        entity.teleport(target, TeleportFlag.EntityState.RETAIN_PASSENGERS);
    }

    private static boolean tryNmsMove(Entity entity, Location target) {
        MethodHandle getHandle = resolveGetHandle(entity.getClass());
        if (getHandle == NO_HANDLE) {
            return false;
        }
        MethodHandle setPos = resolveSetPosition(getHandle, entity);
        if (setPos == null) {
            return false;
        }
        try {
            Object handle = getHandle.invoke(entity);
            if (handle == null) {
                return false;
            }
            setPos.invoke(handle, target.getX(), target.getY(), target.getZ(), target.getYaw(), target.getPitch());
            return true;
        } catch (Throwable t) {
            if (!loggedInvokeError) {
                loggedInvokeError = true;
                Logger log = Bukkit.getServer() != null ? Bukkit.getLogger() : Logger.getLogger(FastEntityMover.class.getName());
                log.warning("[CityVehicles] FastEntityMover NMS move failed; falling back to Bukkit teleport: " + t);
            }
            return false;
        }
    }

    private static MethodHandle resolveGetHandle(Class<?> entityClass) {
        return GET_HANDLE_CACHE.computeIfAbsent(entityClass, cls -> {
            // Skip JDK dynamic proxies (unit tests) without touching NMS classes
            if (java.lang.reflect.Proxy.isProxyClass(cls)) {
                return NO_HANDLE;
            }
            String name = cls.getName();
            if (!name.startsWith("org.bukkit.craftbukkit.")) {
                return NO_HANDLE;
            }
            try {
                MethodHandles.Lookup lookup = MethodHandles.publicLookup();
                java.lang.reflect.Method m = cls.getMethod("getHandle");
                return lookup.unreflect(m).asType(MethodType.methodType(Object.class, Object.class));
            } catch (Throwable t) {
                return NO_HANDLE;
            }
        });
    }

    private static MethodHandle resolveSetPosition(MethodHandle getHandle, Entity entity) {
        if (nmsResolved) {
            return setPositionHandle;
        }
        synchronized (FastEntityMover.class) {
            if (nmsResolved) {
                return setPositionHandle;
            }
            MethodHandle found = null;
            try {
                Class<?> nmsEntityClass = null;
                try {
                    nmsEntityClass = Class.forName("net.minecraft.world.entity.Entity");
                } catch (ClassNotFoundException ignored) {
                    Object handle = getHandle.invoke(entity);
                    if (handle != null) {
                        Class<?> c = handle.getClass();
                        while (c != null && c != Object.class) {
                            if (c.getSimpleName().equals("Entity")) {
                                nmsEntityClass = c;
                                break;
                            }
                            c = c.getSuperclass();
                        }
                    }
                }
                if (nmsEntityClass != null) {
                    MethodHandles.Lookup lookup = MethodHandles.publicLookup();
                    for (String candidate : MOVE_METHOD_CANDIDATES) {
                        try {
                            MethodHandle mh = lookup.findVirtual(nmsEntityClass, candidate, MOVE_METHOD_TYPE);
                            found = mh.asType(MethodType.methodType(
                                    void.class, Object.class, double.class, double.class, double.class, float.class, float.class
                            ));
                            break;
                        } catch (NoSuchMethodException | IllegalAccessException ignored) {
                            // Try next candidate
                        }
                    }
                }
            } catch (Throwable ignored) {
                found = null;
            }
            setPositionHandle = found;
            nmsResolved = true;
            return found;
        }
    }
}
