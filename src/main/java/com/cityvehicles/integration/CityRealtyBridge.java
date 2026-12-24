package com.cityvehicles.integration;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.Optional;

/**
 * Zero-hard-dependency reflective soft-hook bridge to {@code CityRealty}.
 * Used to enforce the per-plot showroom display vehicle cap inside {@code CityRealty} plots.
 */
public class CityRealtyBridge {

    private Method getPlotManagerMethod;
    private Method getPlotAtLocationMethod;
    private Class<?> generalPlotClass;
    private Method getPlotIdMethod;
    private Method getDisplayNameMethod;
    private boolean initialized;

    private boolean ensureHooked() {
        Plugin candidate = Bukkit.getServer() != null ? Bukkit.getPluginManager().getPlugin("CityRealty") : null;
        if (candidate == null || !candidate.isEnabled()) {
            initialized = false;
            return false;
        }
        if (initialized) return true;
        try {
            Class<?> mainClass = Class.forName("com.olziedev.cityrealty.CityRealty");
            getPlotManagerMethod = mainClass.getMethod("getPlotManager");
            Object plotManager = getPlotManagerMethod.invoke(null);
            if (plotManager == null) return false;
            generalPlotClass = Class.forName("com.olziedev.cityrealty.realty.GeneralPlot");
            getPlotAtLocationMethod = plotManager.getClass().getMethod("getPlot", Location.class, Class.class);
            getPlotIdMethod = generalPlotClass.getMethod("getPlotID");
            getDisplayNameMethod = generalPlotClass.getMethod("getDisplayname");
            initialized = true;
            return true;
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityRealty", "ensureHooked", t);
            initialized = false;
            return false;
        }
    }

    private Object resolvePlot(Location loc) {
        if (loc == null || loc.getWorld() == null || !ensureHooked()) return null;
        try {
            Object pm = getPlotManagerMethod.invoke(null);
            if (pm == null) return null;
            return getPlotAtLocationMethod.invoke(pm, loc, generalPlotClass);
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityRealty", "resolvePlot", t);
            return null;
        }
    }

    public boolean isAvailable() {
        return ensureHooked();
    }

    public Optional<String> getPlotIdAt(Location loc) {
        Object plot = resolvePlot(loc);
        if (plot == null) return Optional.empty();
        try {
            Object id = getPlotIdMethod.invoke(plot);
            return id != null && !String.valueOf(id).isBlank() ? Optional.of(String.valueOf(id)) : Optional.empty();
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityRealty", "getPlotID", t);
            return Optional.empty();
        }
    }

    public Optional<String> getPlotDisplayNameAt(Location loc) {
        Object plot = resolvePlot(loc);
        if (plot == null) return Optional.empty();
        try {
            Object name = getDisplayNameMethod.invoke(plot);
            return name != null && !String.valueOf(name).isBlank() ? Optional.of(String.valueOf(name)) : Optional.empty();
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityRealty", "getDisplayname", t);
            return Optional.empty();
        }
    }
}
