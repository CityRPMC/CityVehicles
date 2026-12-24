package com.cityvehicles.integration;

import com.cityvehicles.economy.EconomyBridge;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Zero-hard-dependency reflective soft-hook bridge to {@code CityRPMC/CityTravel}
 * ({@code com.olziedev.citytravel.CityTravel}).
 * Reads transit networks, stations, schedules, and charges fares (Vault or Virtual Travel Card)
 * so CityVehicles' live buses respect CityTravel's economy while keeping trains/metros instant.
 */
public class CityTravelBridge {

    public record CityTravelStop(long id, String name, String worldName, double x, double y, double z, boolean useTravelCard) {}
    public record CityTravelNetwork(long id, String name, boolean isTrainNetwork, List<CityTravelStop> stops) {}
    public record FareResult(boolean paid, double amount, boolean usedVirtualCard, String failureReason) {}

    private Plugin plugin;
    private Method getTravelManagerMethod;
    private Method getDatabaseManagerMethod;
    private boolean initialized;

    private boolean ensureHooked() {
        if (initialized && plugin != null && plugin.isEnabled()) {
            return true;
        }
        Plugin candidate = Bukkit.getServer() != null ? Bukkit.getPluginManager().getPlugin("CityTravel") : null;
        if (candidate == null || !candidate.isEnabled()) {
            plugin = null;
            initialized = false;
            return false;
        }
        try {
            Class<?> mainClass = Class.forName("com.olziedev.citytravel.CityTravel");
            getTravelManagerMethod = mainClass.getMethod("getTravelManager");
            getDatabaseManagerMethod = mainClass.getMethod("getDatabaseManager");
            plugin = candidate;
            initialized = true;
            return true;
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityTravel", "ensureHooked", t);
            plugin = null;
            initialized = false;
            return false;
        }
    }

    public boolean isAvailable() {
        return ensureHooked();
    }

    /** Pure testable classifier keeping train/metro networks instant rather than spawning live buses. */
    public static boolean isTrainNetworkName(String name, Collection<String> trainKeywords) {
        if (name == null || name.isBlank()) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        Collection<String> keywords = (trainKeywords == null || trainKeywords.isEmpty())
                ? List.of("train", "metro", "rail", "subway")
                : trainKeywords;
        for (String kw : keywords) {
            if (kw != null && !kw.isBlank() && lower.contains(kw.trim().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    public List<CityTravelNetwork> getNetworks(Collection<String> trainKeywords) {
        List<CityTravelNetwork> out = new ArrayList<>();
        if (!ensureHooked()) return out;
        try {
            Object tm = getTravelManagerMethod.invoke(null);
            if (tm == null) return out;
            Object listObj = tm.getClass().getMethod("getNetworks").invoke(tm);
            if (!(listObj instanceof Collection<?> rawNetworks)) return out;
            for (Object net : rawNetworks) {
                if (net == null) continue;
                out.add(readNetwork(net, trainKeywords));
            }
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityTravel", "getNetworks", t);
        }
        return out;
    }

    public Optional<CityTravelNetwork> getNetworkByName(String name, Collection<String> trainKeywords) {
        if (name == null || name.isBlank() || !ensureHooked()) return Optional.empty();
        try {
            Object tm = getTravelManagerMethod.invoke(null);
            if (tm == null) return Optional.empty();
            Object net = tm.getClass().getMethod("getNetworkByName", String.class).invoke(tm, name.trim());
            if (net == null) return Optional.empty();
            return Optional.of(readNetwork(net, trainKeywords));
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityTravel", "getNetworkByName", t);
            return Optional.empty();
        }
    }

    private static CityTravelNetwork readNetwork(Object net, Collection<String> trainKeywords) throws Exception {
        long id = ((Number) net.getClass().getMethod("getId").invoke(net)).longValue();
        String name = String.valueOf(net.getClass().getMethod("getName").invoke(net));
        boolean isTrain = isTrainNetworkName(name, trainKeywords);
        List<CityTravelStop> stops = new ArrayList<>();
        Object rawStations = net.getClass().getMethod("getStations").invoke(net);
        if (rawStations instanceof Collection<?> stations) {
            for (Object st : stations) {
                if (st == null) continue;
                long sid = ((Number) st.getClass().getMethod("getId").invoke(st)).longValue();
                String sname = String.valueOf(st.getClass().getMethod("getName").invoke(st));
                boolean useCard = Boolean.TRUE.equals(st.getClass().getMethod("isUseTravelCard").invoke(st));
                Object travelLoc = st.getClass().getMethod("getLocation").invoke(st);
                if (travelLoc == null) continue;
                Object bukkitLoc = travelLoc.getClass().getMethod("getLocation").invoke(travelLoc);
                if (bukkitLoc instanceof Location loc && loc.getWorld() != null) {
                    stops.add(new CityTravelStop(sid, sname, loc.getWorld().getName(), loc.getX(), loc.getY(), loc.getZ(), useCard));
                }
            }
        }
        return new CityTravelNetwork(id, name, isTrain, stops);
    }

    public double lookupFare(String fromStationName, String toStationName) {
        if (toStationName == null || toStationName.isBlank() || !ensureHooked()) return 0.0;
        try {
            Object tm = getTravelManagerMethod.invoke(null);
            if (tm == null) return 0.0;
            Method byName = tm.getClass().getMethod("getStationByName", String.class);
            Object toSt = byName.invoke(tm, toStationName.trim());
            if (toSt == null) return 0.0;
            Object fromSt = (fromStationName != null && !fromStationName.isBlank())
                    ? byName.invoke(tm, fromStationName.trim())
                    : toSt;
            if (fromSt == null) fromSt = toSt;
            Object cost = toSt.getClass().getMethod("getCost", toSt.getClass()).invoke(toSt, fromSt);
            return cost instanceof Number n ? Math.max(0.0, n.doubleValue()) : 0.0;
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityTravel", "lookupFare", t);
            return 0.0;
        }
    }

    public FareResult chargeFare(
            Player player,
            String fromStationName,
            String toStationName,
            EconomyBridge economy,
            CityTaxesBridge taxesBridge
    ) {
        if (player == null || !ensureHooked()) {
            return new FareResult(true, 0.0, false, null);
        }
        try {
            Object tm = getTravelManagerMethod.invoke(null);
            Object db = getDatabaseManagerMethod.invoke(null);
            if (tm == null || db == null) return new FareResult(true, 0.0, false, null);

            Method byName = tm.getClass().getMethod("getStationByName", String.class);
            Object toSt = toStationName != null ? byName.invoke(tm, toStationName.trim()) : null;
            if (toSt == null) return new FareResult(true, 0.0, false, null);
            Object fromSt = (fromStationName != null && !fromStationName.isBlank())
                    ? byName.invoke(tm, fromStationName.trim())
                    : toSt;
            if (fromSt == null) fromSt = toSt;

            double cost = ((Number) toSt.getClass().getMethod("getCost", toSt.getClass()).invoke(toSt, fromSt)).doubleValue();
            if (cost <= 0.0) {
                return new FareResult(true, 0.0, false, null);
            }
            boolean useCard = Boolean.TRUE.equals(toSt.getClass().getMethod("isUseTravelCard").invoke(toSt));
            if (useCard) {
                Object tp = db.getClass().getMethod("getPlayer", UUID.class).invoke(db, player.getUniqueId());
                if (tp == null) return new FareResult(false, cost, true, "CityTravel player profile unavailable");
                boolean hasCard = Boolean.TRUE.equals(tp.getClass().getMethod("hasPlayerGotVirtualCard", Player.class).invoke(tp, player));
                if (!hasCard) {
                    return new FareResult(false, cost, true, "You need a CityTravel Virtual Card to board this bus.");
                }
                boolean deducted = Boolean.TRUE.equals(tp.getClass().getMethod("deductFromVirtualCard", double.class).invoke(tp, cost));
                if (!deducted) {
                    return new FareResult(false, cost, true, "Insufficient Virtual Travel Card balance ($" + String.format("%.2f", cost) + ").");
                }
                return new FareResult(true, cost, true, null);
            }
            if (economy == null || !economy.withdraw(player, cost)) {
                return new FareResult(false, cost, false, "Insufficient funds ($" + String.format("%.2f", cost) + ").");
            }
            if (taxesBridge != null && taxesBridge.isAvailable()) {
                taxesBridge.depositToTreasury(player, cost, "Transit fare: " + toStationName);
            }
            return new FareResult(true, cost, false, null);
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityTravel", "chargeFare", t);
            return new FareResult(true, 0.0, false, null);
        }
    }
}
