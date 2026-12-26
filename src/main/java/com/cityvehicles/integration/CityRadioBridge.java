package com.cityvehicles.integration;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Zero-compile-dependency reflective soft-hook bridge to the standalone {@code CityRadio} plugin
 * ({@code CityRPMC/CityRadio}). When installed, CityVehicles cars automatically share CityRadio's
 * station lineup, 100Hz async clock, and per-player mute state with Minetorio speakers and other
 * world-audio plugins.
 */
public class CityRadioBridge {

    public static final String PROVIDER_ID = "cityvehicles";

    private final Object injectedApi;
    private Object cachedApi;
    private boolean initialized;

    private Method getStationDescriptorsMethod;
    private Method getNowPlayingMethod;
    private Method getCurrentTrackIdMethod;
    private Method getTrackDisplayLabelMethod;
    private Method isValidStationMethod;
    private Method getPersonalStationIdMethod;
    private Method saveTrackMethod;
    private Method removeSavedTrackMethod;
    private Method isTrackSavedMethod;
    private Method getSavedTrackDescriptorsMethod;
    private Method skipTrackMethod;
    private Method getLoadedNbsCountMethod;
    private Method syncExternalSourcesMethod;
    private Method clearExternalSourcesMethod;
    private Method isPlayerMutedMethod;
    private Method setPlayerMutedMethod;
    private Method stopDiscForPlayerMethod;

    public CityRadioBridge() {
        this.injectedApi = null;
    }

    /** Test-friendly constructor accepting any API object implementing CityRadioApi's method signatures. */
    public CityRadioBridge(Object directApi) {
        this.injectedApi = directApi;
    }

    private Object resolveApi() {
        if (injectedApi != null) {
            if (!initialized) {
                bindMethods(injectedApi);
            }
            return cachedApi;
        }
        Plugin plugin = ReflectiveHook.findEnabledPlugin("CityRadio");
        if (plugin == null) {
            initialized = false;
            cachedApi = null;
            return null;
        }
        if (initialized && cachedApi != null) {
            return cachedApi;
        }
        try {
            Method getApi = ReflectiveHook.findMethod(plugin.getClass(), "getApi");
            if (getApi == null) {
                BridgeLogger.logFailureOnce("CityRadio", "getApi", new NoSuchMethodException("CityRadioPlugin.getApi() missing"));
                return null;
            }
            Object api = getApi.invoke(plugin);
            if (api == null) return null;
            bindMethods(api);
            return cachedApi;
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityRadio", "resolveApi", t);
            initialized = false;
            cachedApi = null;
            return null;
        }
    }

    private void bindMethods(Object api) {
        Class<?> cls = api.getClass();
        getStationDescriptorsMethod = ReflectiveHook.findMethod(cls, "getStationDescriptors");
        getNowPlayingMethod = ReflectiveHook.findMethod(cls, "getNowPlaying", String.class);
        getCurrentTrackIdMethod = ReflectiveHook.findMethod(cls, "getCurrentTrackId", String.class);
        getTrackDisplayLabelMethod = ReflectiveHook.findMethod(cls, "getTrackDisplayLabel", String.class);
        isValidStationMethod = ReflectiveHook.findMethod(cls, "isValidStation", String.class);
        getPersonalStationIdMethod = ReflectiveHook.findMethod(cls, "getPersonalStationId", UUID.class);
        saveTrackMethod = ReflectiveHook.findMethod(cls, "saveTrack", UUID.class, String.class);
        removeSavedTrackMethod = ReflectiveHook.findMethod(cls, "removeSavedTrack", UUID.class, String.class);
        isTrackSavedMethod = ReflectiveHook.findMethod(cls, "isTrackSaved", UUID.class, String.class);
        getSavedTrackDescriptorsMethod = ReflectiveHook.findMethod(cls, "getSavedTrackDescriptors", UUID.class);
        skipTrackMethod = ReflectiveHook.findMethod(cls, "skipTrack", String.class);
        getLoadedNbsCountMethod = ReflectiveHook.findMethod(cls, "getLoadedNbsCount");
        syncExternalSourcesMethod = ReflectiveHook.findMethod(cls, "syncExternalStationSources", String.class, List.class);
        clearExternalSourcesMethod = ReflectiveHook.findMethod(cls, "clearExternalSources", String.class);
        isPlayerMutedMethod = ReflectiveHook.findMethod(cls, "isPlayerMuted", UUID.class);
        setPlayerMutedMethod = ReflectiveHook.findMethod(cls, "setPlayerMuted", UUID.class, boolean.class);
        stopDiscForPlayerMethod = ReflectiveHook.findMethod(cls, "stopDiscForPlayer", Player.class);
        cachedApi = api;
        initialized = true;
    }

    public boolean isAvailable() {
        return resolveApi() != null;
    }

    public record StationDescriptor(String id, String displayName, String type) {}

    @SuppressWarnings("unchecked")
    public List<StationDescriptor> getStationDescriptors() {
        Object api = resolveApi();
        if (api == null || getStationDescriptorsMethod == null) return List.of();
        Object res = ReflectiveHook.invoke("CityRadio", "getStationDescriptors", getStationDescriptorsMethod, api);
        if (!(res instanceof List<?> list)) return List.of();
        List<StationDescriptor> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) continue;
            Object idObj = map.get("id");
            if (idObj == null) continue;
            String id = String.valueOf(idObj).toLowerCase(Locale.ROOT);
            String name = map.get("name") != null ? String.valueOf(map.get("name")) : id;
            String type = map.get("type") != null ? String.valueOf(map.get("type")).toUpperCase(Locale.ROOT) : "NBS";
            out.add(new StationDescriptor(id, name, type));
        }
        return out;
    }

    public String getNowPlaying(String stationId) {
        Object api = resolveApi();
        if (api == null || getNowPlayingMethod == null || stationId == null) return "Off";
        Object res = ReflectiveHook.invoke("CityRadio", "getNowPlaying", getNowPlayingMethod, api, stationId);
        return res instanceof String s ? s : "Off";
    }

    public String getCurrentTrackId(String stationId) {
        Object api = resolveApi();
        if (api == null || getCurrentTrackIdMethod == null || stationId == null) return null;
        Object res = ReflectiveHook.invoke("CityRadio", "getCurrentTrackId", getCurrentTrackIdMethod, api, stationId);
        return res instanceof String s ? s : null;
    }

    public String getTrackDisplayLabel(String trackId) {
        Object api = resolveApi();
        if (api == null || getTrackDisplayLabelMethod == null || trackId == null) return trackId != null ? trackId : "";
        Object res = ReflectiveHook.invoke("CityRadio", "getTrackDisplayLabel", getTrackDisplayLabelMethod, api, trackId);
        return res instanceof String s ? s : trackId;
    }

    public boolean isValidStation(String stationId) {
        Object api = resolveApi();
        if (api == null || isValidStationMethod == null || stationId == null) return false;
        Object res = ReflectiveHook.invoke("CityRadio", "isValidStation", isValidStationMethod, api, stationId);
        return Boolean.TRUE.equals(res);
    }

    public boolean supportsMyStation() {
        return resolveApi() != null && saveTrackMethod != null && getSavedTrackDescriptorsMethod != null;
    }

    public String getPersonalStationId(UUID playerId) {
        if (playerId == null) return null;
        Object api = resolveApi();
        if (api != null && getPersonalStationIdMethod != null) {
            Object res = ReflectiveHook.invoke("CityRadio", "getPersonalStationId", getPersonalStationIdMethod, api, playerId);
            if (res instanceof String s && !s.isBlank()) return s;
        }
        return "player:" + playerId.toString().toLowerCase(Locale.ROOT);
    }

    public boolean saveTrack(UUID playerId, String trackId) {
        Object api = resolveApi();
        if (api == null || saveTrackMethod == null || playerId == null || trackId == null) return false;
        Object res = ReflectiveHook.invoke("CityRadio", "saveTrack", saveTrackMethod, api, playerId, trackId);
        return Boolean.TRUE.equals(res);
    }

    public boolean removeSavedTrack(UUID playerId, String trackId) {
        Object api = resolveApi();
        if (api == null || removeSavedTrackMethod == null || playerId == null || trackId == null) return false;
        Object res = ReflectiveHook.invoke("CityRadio", "removeSavedTrack", removeSavedTrackMethod, api, playerId, trackId);
        return Boolean.TRUE.equals(res);
    }

    public boolean isTrackSaved(UUID playerId, String trackId) {
        Object api = resolveApi();
        if (api == null || isTrackSavedMethod == null || playerId == null || trackId == null) return false;
        Object res = ReflectiveHook.invoke("CityRadio", "isTrackSaved", isTrackSavedMethod, api, playerId, trackId);
        return Boolean.TRUE.equals(res);
    }

    public List<Map<String, String>> getSavedTrackDescriptors(UUID playerId) {
        Object api = resolveApi();
        if (api == null || getSavedTrackDescriptorsMethod == null || playerId == null) return List.of();
        Object res = ReflectiveHook.invoke("CityRadio", "getSavedTrackDescriptors", getSavedTrackDescriptorsMethod, api, playerId);
        if (!(res instanceof List<?> list)) return List.of();
        List<Map<String, String>> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) continue;
            Object idObj = map.get("id");
            if (idObj == null) continue;
            String id = String.valueOf(idObj);
            String label = map.get("label") != null ? String.valueOf(map.get("label")) : id;
            out.add(Map.of("id", id, "label", label));
        }
        return out;
    }

    public String skipTrack(String stationId) {
        Object api = resolveApi();
        if (api == null || skipTrackMethod == null || stationId == null) return null;
        Object res = ReflectiveHook.invoke("CityRadio", "skipTrack", skipTrackMethod, api, stationId);
        return res instanceof String s ? s : null;
    }

    public int getLoadedNbsCount() {
        Object api = resolveApi();
        if (api == null || getLoadedNbsCountMethod == null) return 0;
        Object res = ReflectiveHook.invoke("CityRadio", "getLoadedNbsCount", getLoadedNbsCountMethod, api);
        return res instanceof Number n ? n.intValue() : 0;
    }

    public void syncExternalStationSources(List<Map<String, Object>> sources) {
        Object api = resolveApi();
        if (api == null || syncExternalSourcesMethod == null) return;
        ReflectiveHook.invoke("CityRadio", "syncExternalStationSources", syncExternalSourcesMethod, api, PROVIDER_ID, sources);
    }

    public void clearExternalSources() {
        Object api = resolveApi();
        if (api == null || clearExternalSourcesMethod == null) return;
        ReflectiveHook.invoke("CityRadio", "clearExternalSources", clearExternalSourcesMethod, api, PROVIDER_ID);
    }

    public boolean isPlayerMuted(UUID playerId) {
        Object api = resolveApi();
        if (api == null || isPlayerMutedMethod == null || playerId == null) return false;
        Object res = ReflectiveHook.invoke("CityRadio", "isPlayerMuted", isPlayerMutedMethod, api, playerId);
        return Boolean.TRUE.equals(res);
    }

    public void setPlayerMuted(UUID playerId, boolean muted) {
        Object api = resolveApi();
        if (api == null || setPlayerMutedMethod == null || playerId == null) return;
        ReflectiveHook.invoke("CityRadio", "setPlayerMuted", setPlayerMutedMethod, api, playerId, muted);
    }

    public void stopDiscForPlayer(Player player) {
        Object api = resolveApi();
        if (api == null || stopDiscForPlayerMethod == null || player == null) return;
        ReflectiveHook.invoke("CityRadio", "stopDiscForPlayer", stopDiscForPlayerMethod, api, player);
    }
}
