package com.cityvehicles.integration;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Zero-hard-dependency reflective soft-hook bridge to {@code CityMarriage} ({@code MarriagePaper}).
 *
 * <p><b>Performance note:</b> {@code MarriageHandler.getMarriages()} synchronously re-reads
 * {@code marriages.json} from disk on every invocation, so spouse relationships are cached
 * in a bidirectional map with a 5-second TTL.
 */
public class CityMarriageBridge {

    static final long CACHE_TTL_MS = 5_000L;

    private Method getMarriagesMethod;
    private Method getPartner1Method;
    private Method getPartner2Method;
    private boolean initialized;

    private volatile Map<UUID, Set<UUID>> cachedSpouses = Map.of();
    private volatile long cacheExpiresAtMs;
    private volatile boolean testSnapshotActive;

    private boolean ensureHooked() {
        if (testSnapshotActive) {
            return true;
        }
        Plugin candidate = Bukkit.getServer() != null ? Bukkit.getPluginManager().getPlugin("MarriagePaper") : null;
        if (candidate == null || !candidate.isEnabled()) {
            initialized = false;
            return false;
        }
        if (initialized) {
            return true;
        }
        try {
            Class<?> handlerClass = Class.forName("com.beauver.minecraft.plugins.marriagePaper.Util.MarriageHandler");
            Class<?> coupleClass = Class.forName("com.beauver.minecraft.plugins.marriagePaper.Classes.Couple");
            getMarriagesMethod = handlerClass.getMethod("getMarriages");
            getPartner1Method = coupleClass.getMethod("getPartner1");
            getPartner2Method = coupleClass.getMethod("getPartner2");
            initialized = true;
            return true;
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityMarriage", "ensureHooked", t);
            initialized = false;
            return false;
        }
    }

    public boolean isAvailable() {
        return ensureHooked();
    }

    public boolean areSpouses(UUID a, UUID b) {
        if (a == null || b == null || a.equals(b)) {
            return false;
        }
        return getSpouses(a).contains(b);
    }

    public Set<UUID> getSpouses(UUID playerId) {
        if (playerId == null) {
            return Set.of();
        }
        if (testSnapshotActive) {
            return cachedSpouses.getOrDefault(playerId, Set.of());
        }
        if (!ensureHooked()) {
            return Set.of();
        }
        long now = System.currentTimeMillis();
        if (now >= cacheExpiresAtMs) {
            refreshCache(now);
        }
        return cachedSpouses.getOrDefault(playerId, Set.of());
    }

    private synchronized void refreshCache(long now) {
        if (testSnapshotActive || now < cacheExpiresAtMs) {
            return;
        }
        Map<UUID, Set<UUID>> index = new HashMap<>();
        try {
            Object raw = getMarriagesMethod.invoke(null);
            if (raw instanceof List<?> couples) {
                for (Object couple : couples) {
                    if (couple == null) continue;
                    Object p1 = getPartner1Method.invoke(couple);
                    Object p2 = getPartner2Method.invoke(couple);
                    if (p1 instanceof UUID u1 && p2 instanceof UUID u2 && !u1.equals(u2)) {
                        index.computeIfAbsent(u1, k -> new HashSet<>()).add(u2);
                        index.computeIfAbsent(u2, k -> new HashSet<>()).add(u1);
                    }
                }
            }
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityMarriage", "refreshCache", t);
            // Leave empty snapshot on transient I/O or API errors
        }
        Map<UUID, Set<UUID>> immutable = new HashMap<>();
        for (Map.Entry<UUID, Set<UUID>> entry : index.entrySet()) {
            immutable.put(entry.getKey(), Collections.unmodifiableSet(entry.getValue()));
        }
        this.cachedSpouses = Collections.unmodifiableMap(immutable);
        this.cacheExpiresAtMs = now + CACHE_TTL_MS;
    }

    /** Injects an in-memory spouse graph for headless unit tests. */
    public void setTestSnapshot(Map<UUID, Set<UUID>> snapshot) {
        if (snapshot == null) {
            clearTestSnapshot();
            return;
        }
        Map<UUID, Set<UUID>> copy = new HashMap<>();
        for (Map.Entry<UUID, Set<UUID>> entry : snapshot.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                copy.put(entry.getKey(), Collections.unmodifiableSet(new HashSet<>(entry.getValue())));
            }
        }
        this.cachedSpouses = Collections.unmodifiableMap(copy);
        this.testSnapshotActive = true;
    }

    /** Convenience overload to load bidirectional spouse pairs for unit tests. */
    public void loadSnapshot(Collection<UUID[]> pairs) {
        Map<UUID, Set<UUID>> map = new HashMap<>();
        if (pairs != null) {
            for (UUID[] pair : pairs) {
                if (pair != null && pair.length >= 2 && pair[0] != null && pair[1] != null && !pair[0].equals(pair[1])) {
                    map.computeIfAbsent(pair[0], k -> new HashSet<>()).add(pair[1]);
                    map.computeIfAbsent(pair[1], k -> new HashSet<>()).add(pair[0]);
                }
            }
        }
        setTestSnapshot(map);
    }

    public void clearTestSnapshot() {
        this.testSnapshotActive = false;
        this.cachedSpouses = Map.of();
        this.cacheExpiresAtMs = 0L;
    }
}
