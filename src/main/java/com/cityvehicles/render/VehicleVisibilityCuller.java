package com.cityvehicles.render;

import com.cityvehicles.integration.FloodgateBridge;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.prefs.PlayerPrefsManager;
import com.cityvehicles.showroom.ShowroomListingManager;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Hologram-style per-player visibility culler for {@code ItemDisplay} and {@code TextDisplay} vehicle entities.
 * <p>Unlike {@code Display#setViewRange} alone (which still tracks and transmits spawn/metadata packets from the server),
 * this culler uses {@code Player#hideEntity} / {@code Player#showEntity} on state transitions only:
 * <ul>
 *   <li>{@link VisibilityLevel#FULL} — body + wheels/steering/details + plate + clamp badge.</li>
 *   <li>{@link VisibilityLevel#BODY_ONLY} — body chassis only (hides detail sub-parts, plates, and badges).</li>
 *   <li>{@link VisibilityLevel#HIDDEN} — hides the entire vehicle when out of range or beyond the nearest-N parked cap.</li>
 * </ul>
 * Supports a tighter per-player {@code lowFpsMode} profile toggled via {@code /v prefs lowfps}.
 */
public class VehicleVisibilityCuller {

    public enum VisibilityLevel {
        HIDDEN,
        BODY_ONLY,
        FULL
    }

    public record CullingProfile(
            double maxViewDistance,
            double detailDistance,
            double signDistance,
            int maxVisibleParked
    ) {
        public static final CullingProfile DEFAULT_NORMAL = new CullingProfile(72.0, 32.0, 20.0, 30);
        public static final CullingProfile DEFAULT_LOW_FPS = new CullingProfile(40.0, 16.0, 12.0, 12);
    }

    public record VehicleCandidate(
            UUID vehicleUuid,
            double distanceSq,
            boolean isDrivingOrOccupied,
            boolean isRidingThisVehicle
    ) {}

    private final Plugin plugin;
    private final PlayerPrefsManager prefsManager;

    private volatile boolean enabled = true;
    private volatile CullingProfile normalProfile = CullingProfile.DEFAULT_NORMAL;
    private volatile CullingProfile lowFpsProfile = CullingProfile.DEFAULT_LOW_FPS;

    // Tracks last applied visibility level per player -> vehicle so hide/show only fires on transitions
    private final Map<UUID, Map<UUID, VisibilityLevel>> lastVehicleVis = new ConcurrentHashMap<>();
    private final Map<UUID, Set<UUID>> hiddenSignEntities = new ConcurrentHashMap<>();

    public VehicleVisibilityCuller(Plugin plugin, PlayerPrefsManager prefsManager, FileConfiguration config) {
        this.plugin = plugin;
        this.prefsManager = prefsManager;
        reloadConfig(config);
    }

    public void reloadConfig(FileConfiguration config) {
        if (config == null) return;
        this.enabled = config.getBoolean("performance.culling.enabled", true);
        double maxView = Math.max(16.0, config.getDouble("performance.culling.max-view-distance-blocks", 72.0));
        double detail = Math.max(8.0, Math.min(maxView, config.getDouble("performance.culling.detail-distance-blocks", 32.0)));
        double sign = Math.max(6.0, Math.min(maxView, config.getDouble("performance.culling.sign-distance-blocks", 20.0)));
        int maxParked = Math.max(1, config.getInt("performance.culling.max-visible-parked-vehicles", 30));
        this.normalProfile = new CullingProfile(maxView, detail, sign, maxParked);

        double lowView = Math.max(12.0, Math.min(maxView, config.getDouble("performance.culling.low-fps-view-distance-blocks", 40.0)));
        double lowDetail = Math.max(6.0, Math.min(lowView, config.getDouble("performance.culling.low-fps-detail-distance-blocks", 16.0)));
        double lowSign = Math.max(6.0, Math.min(lowView, config.getDouble("performance.culling.low-fps-sign-distance-blocks", 12.0)));
        int lowMaxParked = Math.max(1, Math.min(maxParked, config.getInt("performance.culling.low-fps-max-visible-parked", 12)));
        this.lowFpsProfile = new CullingProfile(lowView, lowDetail, lowSign, lowMaxParked);
    }

    public boolean isEnabled() {
        return enabled;
    }

    public CullingProfile getNormalProfile() {
        return normalProfile;
    }

    public CullingProfile getLowFpsProfile() {
        return lowFpsProfile;
    }

    /**
     * Pure testable visibility assignment for a single player given candidate vehicles in their world.
     * Riding vehicles always stay {@link VisibilityLevel#FULL}; occupied/moving vehicles bypass the parked cap;
     * parked/showroom vehicles beyond {@code profile.maxVisibleParked()} are culled to {@link VisibilityLevel#HIDDEN}.
     */
    public static Map<UUID, VisibilityLevel> computePlayerVisibility(
            List<VehicleCandidate> candidates,
            CullingProfile profile
    ) {
        Map<UUID, VisibilityLevel> result = new LinkedHashMap<>();
        if (candidates == null || candidates.isEmpty() || profile == null) {
            return result;
        }
        double maxSq = profile.maxViewDistance() * profile.maxViewDistance();
        double detailSq = profile.detailDistance() * profile.detailDistance();
        int cap = Math.max(1, profile.maxVisibleParked());

        List<VehicleCandidate> parkedInRange = new ArrayList<>();
        for (VehicleCandidate c : candidates) {
            if (c.isRidingThisVehicle()) {
                result.put(c.vehicleUuid(), VisibilityLevel.FULL);
                continue;
            }
            if (c.distanceSq() > maxSq) {
                result.put(c.vehicleUuid(), VisibilityLevel.HIDDEN);
                continue;
            }
            if (c.isDrivingOrOccupied()) {
                result.put(c.vehicleUuid(), c.distanceSq() <= detailSq ? VisibilityLevel.FULL : VisibilityLevel.BODY_ONLY);
                continue;
            }
            parkedInRange.add(c);
        }

        if (!parkedInRange.isEmpty()) {
            parkedInRange.sort(Comparator.comparingDouble(VehicleCandidate::distanceSq));
            for (int i = 0; i < parkedInRange.size(); i++) {
                VehicleCandidate c = parkedInRange.get(i);
                if (i >= cap) {
                    result.put(c.vehicleUuid(), VisibilityLevel.HIDDEN);
                } else {
                    result.put(c.vehicleUuid(), c.distanceSq() <= detailSq ? VisibilityLevel.FULL : VisibilityLevel.BODY_ONLY);
                }
            }
        }
        return result;
    }

    /** 2Hz visibility pass across all online Java players (Bedrock fallback visibility is handled separately). */
    public void tickAll(Collection<ActiveVehicle> activeVehicles, ShowroomListingManager showrooms) {
        if (!enabled || plugin == null || Bukkit.getServer() == null) return;
        for (Player player : Bukkit.getOnlinePlayers()) {
            refreshPlayer(player, activeVehicles, showrooms);
        }
    }

    /** Immediately recalculates and applies hologram-style culling for one player. */
    public void refreshPlayer(Player player, Collection<ActiveVehicle> activeVehicles, ShowroomListingManager showrooms) {
        if (!enabled || plugin == null || player == null || !player.isOnline() || Bukkit.getServer() == null) return;
        UUID playerUuid = player.getUniqueId();
        if (FloodgateBridge.isBedrockPlayer(playerUuid)) return;

        boolean lowFps = prefsManager != null && prefsManager.isLowFpsMode(playerUuid);
        CullingProfile profile = lowFps ? lowFpsProfile : normalProfile;
        Location pLoc = player.getLocation();
        World pWorld = pLoc.getWorld();
        if (pWorld == null) return;

        Map<UUID, ActiveVehicle> worldVehicles = new LinkedHashMap<>();
        List<VehicleCandidate> candidates = new ArrayList<>();
        if (activeVehicles != null) {
            for (ActiveVehicle av : activeVehicles) {
                if (av == null || av.getLocation() == null || av.getLocation().getWorld() != pWorld) continue;
                UUID vid = av.getVehicleUuid();
                worldVehicles.put(vid, av);
                double distSq = av.getLocation().distanceSquared(pLoc);
                boolean riding = av.getSeatedPlayers().containsValue(playerUuid);
                boolean occupiedOrMoving = !av.getSeatedPlayers().isEmpty()
                        || Math.abs(av.getCurrentSpeedKmh()) > 0.25
                        || av.isAutonomousTransit();
                candidates.add(new VehicleCandidate(vid, distSq, occupiedOrMoving, riding));
            }
        }

        Map<UUID, VisibilityLevel> nextMap = computePlayerVisibility(candidates, profile);
        Map<UUID, VisibilityLevel> prevMap = lastVehicleVis.computeIfAbsent(playerUuid, k -> new ConcurrentHashMap<>());
        prevMap.keySet().retainAll(worldVehicles.keySet());

        for (Map.Entry<UUID, VisibilityLevel> entry : nextMap.entrySet()) {
            UUID vid = entry.getKey();
            VisibilityLevel next = entry.getValue();
            VisibilityLevel prev = prevMap.get(vid);
            if (prev == next) continue;
            ActiveVehicle av = worldVehicles.get(vid);
            if (av != null) {
                applyVisibilityLevel(player, av, next);
            }
            prevMap.put(vid, next);
        }

        // Cull showroom [FOR SALE] signboards beyond signDistance
        if (showrooms != null) {
            double signSq = profile.signDistance() * profile.signDistance();
            Set<UUID> hiddenSigns = hiddenSignEntities.computeIfAbsent(playerUuid, k -> ConcurrentHashMap.newKeySet());
            Map<UUID, UUID> signMap = showrooms.getSignDisplayMapView();
            Set<UUID> liveSignIds = new HashSet<>(signMap.values());
            hiddenSigns.retainAll(liveSignIds);
            for (Map.Entry<UUID, UUID> e : signMap.entrySet()) {
                UUID signId = e.getValue();
                Entity signEnt = Bukkit.getEntity(signId);
                if (signEnt == null || !signEnt.isValid() || signEnt.getWorld() != pWorld) continue;
                boolean shouldHide = signEnt.getLocation().distanceSquared(pLoc) > signSq;
                if (shouldHide && hiddenSigns.add(signId)) {
                    player.hideEntity(plugin, signEnt);
                } else if (!shouldHide && hiddenSigns.remove(signId)) {
                    player.showEntity(plugin, signEnt);
                }
            }
        }
    }

    private void applyVisibilityLevel(Player player, ActiveVehicle av, VisibilityLevel level) {
        Entity carrier = resolve(av.getModelCarrierUuid(), av.getCachedModelCarrier());
        Entity plate = resolve(av.getPlateDisplayUuid(), av.getCachedPlateDisplay());
        Entity clamp = resolve(av.getClampDisplayUuid(), av.getCachedClampDisplay());

        if (level == VisibilityLevel.HIDDEN) {
            if (carrier != null) player.hideEntity(plugin, carrier);
            for (var entry : av.getPartDisplayUuids().entrySet()) {
                Entity part = resolve(entry.getValue(), av.getCachedPartDisplays().get(entry.getKey()));
                if (part != null) player.hideEntity(plugin, part);
            }
            if (plate != null) player.hideEntity(plugin, plate);
            if (clamp != null) player.hideEntity(plugin, clamp);
            return;
        }

        if (carrier != null) player.showEntity(plugin, carrier);
        Map<String, Boolean> detailById = buildDetailFlags(av);
        for (var entry : av.getPartDisplayUuids().entrySet()) {
            Entity part = resolve(entry.getValue(), av.getCachedPartDisplays().get(entry.getKey()));
            if (part == null) continue;
            boolean isDetail = detailById.getOrDefault(entry.getKey(), false);
            if (level == VisibilityLevel.BODY_ONLY && isDetail) {
                player.hideEntity(plugin, part);
            } else {
                player.showEntity(plugin, part);
            }
        }
        if (plate != null) {
            if (level == VisibilityLevel.FULL) player.showEntity(plugin, plate);
            else player.hideEntity(plugin, plate);
        }
        if (clamp != null) {
            if (level == VisibilityLevel.FULL) player.showEntity(plugin, clamp);
            else player.hideEntity(plugin, clamp);
        }
    }

    private static Map<String, Boolean> buildDetailFlags(ActiveVehicle av) {
        if (av.getTemplate() == null || !(av.getTemplate().visual() instanceof VisualSpec.ItemParts spec)) {
            return Map.of();
        }
        Map<String, Boolean> flags = new LinkedHashMap<>();
        for (VisualSpec.ItemPart p : spec.parts()) {
            flags.put(p.id(), VehicleRenderer.isDetailSubPart(p.role()));
        }
        return flags;
    }

    private static Entity resolve(UUID uuid, Entity cached) {
        if (cached != null && cached.isValid()) return cached;
        return uuid != null ? Bukkit.getEntity(uuid) : null;
    }

    public void clearPlayer(UUID playerUuid) {
        if (playerUuid == null) return;
        lastVehicleVis.remove(playerUuid);
        hiddenSignEntities.remove(playerUuid);
    }

    public void clearVehicle(UUID vehicleUuid) {
        if (vehicleUuid == null) return;
        for (Map<UUID, VisibilityLevel> map : lastVehicleVis.values()) {
            map.remove(vehicleUuid);
        }
    }
}
