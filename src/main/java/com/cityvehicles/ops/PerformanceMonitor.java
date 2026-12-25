package com.cityvehicles.ops;

import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.showroom.ShowroomListingManager;
import com.cityvehicles.transit.TransitRouteManager;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.Collection;
import java.util.EnumMap;
import java.util.Map;

/**
 * Tracks per-subsystem tick budgets (EMA avg &amp; peak microseconds), live entity counts,
 * and drives the 2-stage automatic low-TPS lag-mitigation ladder:
 * <ul>
 *   <li>{@link DegradeTier#NORMAL} — full fidelity.</li>
 *   <li>{@link DegradeTier#ELEVATED} (default &lt; 15.0 TPS, resume &gt;= 16.5 TPS) — pauses non-essential
 *       cosmetic particles and doubles hitbox/HUD update intervals.</li>
 *   <li>{@link DegradeTier#CRITICAL} (default &lt; 10.0 TPS, resume &gt;= 12.0 TPS) — also pauses dynamic
 *       headlight beams, restricts NBS radio to seated occupants, and optionally auto-hides showroom displays.</li>
 * </ul>
 */
public class PerformanceMonitor {

    public enum DegradeTier {
        NORMAL,
        ELEVATED,
        CRITICAL
    }

    public enum Subsystem {
        PHYSICS("Physics"),
        RENDER("Render"),
        HEADLIGHTS("Lights"),
        TRANSIT("Transit"),
        TRAFFIC("Traffic"),
        RADIO("Radio"),
        EV_CHARGERS("EV");

        private final String label;

        Subsystem(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public record SubsystemStats(double avgMicros, double peakMicros, long samples) {}

    public record EntityBreakdown(
            int totalEntities,
            int itemDisplays,
            int interactions,
            int textDisplays,
            int playerVehicles,
            int showroomVehicles,
            int trafficVehicles,
            int transitVehicles,
            int showroomSignEntities
    ) {}

    private static final class MutableStats {
        double avgMicros;
        double peakMicros;
        long samples;

        synchronized void record(double micros) {
            if (samples == 0L) {
                avgMicros = micros;
            } else {
                avgMicros = avgMicros * 0.90 + micros * 0.10;
            }
            if (micros > peakMicros) {
                peakMicros = micros;
            }
            samples++;
        }

        synchronized SubsystemStats snapshot() {
            return new SubsystemStats(avgMicros, peakMicros, samples);
        }

        synchronized void resetPeak() {
            peakMicros = 0.0;
            samples = 0L;
        }
    }

    private final Map<Subsystem, MutableStats> statsMap = new EnumMap<>(Subsystem.class);

    private volatile boolean autoDegradeEnabled = true;
    private volatile double tier1TriggerTps = 15.0;
    private volatile double tier1ResumeTps = 16.5;
    private volatile double tier2TriggerTps = 10.0;
    private volatile double tier2ResumeTps = 12.0;
    private volatile boolean autoHideShowroomsOnCritical = true;

    private volatile DegradeTier currentTier = DegradeTier.NORMAL;
    private volatile double lastMeasuredTps = 20.0;

    public PerformanceMonitor() {
        for (Subsystem s : Subsystem.values()) {
            statsMap.put(s, new MutableStats());
        }
    }

    public PerformanceMonitor(FileConfiguration config) {
        this();
        reloadConfig(config);
    }

    public void reloadConfig(FileConfiguration config) {
        if (config == null) return;
        this.autoDegradeEnabled = config.getBoolean("performance.auto-degrade.enabled", true);
        double t1 = Math.max(1.0, Math.min(19.5, config.getDouble("performance.auto-degrade.tier1-tps", 15.0)));
        double t1Resume = Math.min(20.0, Math.max(t1 + 0.5, config.getDouble("performance.auto-degrade.tier1-resume-tps", 16.5)));
        double t2 = Math.max(0.5, Math.min(t1 - 0.5, config.getDouble("performance.auto-degrade.tier2-tps", 10.0)));
        double t2Resume = Math.min(t1, Math.max(t2 + 0.5, config.getDouble("performance.auto-degrade.tier2-resume-tps", 12.0)));
        this.tier1TriggerTps = t1;
        this.tier1ResumeTps = t1Resume;
        this.tier2TriggerTps = t2;
        this.tier2ResumeTps = t2Resume;
        this.autoHideShowroomsOnCritical = config.getBoolean("performance.auto-degrade.auto-hide-showrooms-on-critical", true);
        if (!autoDegradeEnabled) {
            this.currentTier = DegradeTier.NORMAL;
        }
    }

    /**
     * Pure testable hysteresis evaluator for the 2-stage low-TPS lag-mitigation ladder.
     */
    public static DegradeTier evaluateTier(
            DegradeTier current,
            double currentTps,
            double tier1Trigger,
            double tier1Resume,
            double tier2Trigger,
            double tier2Resume
    ) {
        if (currentTps < tier2Trigger) {
            return DegradeTier.CRITICAL;
        }
        if (current == DegradeTier.CRITICAL) {
            if (currentTps < tier2Resume) {
                return DegradeTier.CRITICAL;
            }
            return currentTps < tier1Resume ? DegradeTier.ELEVATED : DegradeTier.NORMAL;
        }
        if (current == DegradeTier.ELEVATED) {
            return currentTps < tier1Resume ? DegradeTier.ELEVATED : DegradeTier.NORMAL;
        }
        return currentTps < tier1Trigger ? DegradeTier.ELEVATED : DegradeTier.NORMAL;
    }

    /**
     * Polls current server TPS (run once per second on the main thread) and toggles lag-mitigation tiers.
     */
    public void tickTpsCheck(ShowroomListingManager showroomManager) {
        double tps = 20.0;
        try {
            if (Bukkit.getServer() != null) {
                tps = TransitRouteManager.readServerTps();
            }
        } catch (Throwable ignored) {
        }
        this.lastMeasuredTps = tps;

        DegradeTier prev = this.currentTier;
        DegradeTier next = autoDegradeEnabled
                ? evaluateTier(prev, tps, tier1TriggerTps, tier1ResumeTps, tier2TriggerTps, tier2ResumeTps)
                : DegradeTier.NORMAL;
        this.currentTier = next;

        if (showroomManager != null) {
            if (next == DegradeTier.CRITICAL && prev != DegradeTier.CRITICAL && autoHideShowroomsOnCritical) {
                showroomManager.setAutoHiddenForLag(true);
            } else if (next != DegradeTier.CRITICAL && prev == DegradeTier.CRITICAL) {
                showroomManager.setAutoHiddenForLag(false);
            } else if (!autoDegradeEnabled && showroomManager.isAutoHiddenForLag()) {
                showroomManager.setAutoHiddenForLag(false);
            }
        }
    }

    public void recordNanos(Subsystem subsystem, long elapsedNanos) {
        if (subsystem == null || elapsedNanos < 0L) return;
        MutableStats s = statsMap.get(subsystem);
        if (s != null) {
            s.record(elapsedNanos / 1000.0);
        }
    }

    public SubsystemStats getStats(Subsystem subsystem) {
        MutableStats s = statsMap.get(subsystem);
        return s != null ? s.snapshot() : new SubsystemStats(0.0, 0.0, 0L);
    }

    public void resetPeaks() {
        for (MutableStats s : statsMap.values()) {
            s.resetPeak();
        }
    }

    public DegradeTier getCurrentTier() {
        return currentTier;
    }

    public void setCurrentTierForTest(DegradeTier tier) {
        this.currentTier = tier != null ? tier : DegradeTier.NORMAL;
    }

    public double getLastMeasuredTps() {
        return lastMeasuredTps;
    }

    public double getTier1TriggerTps() {
        return tier1TriggerTps;
    }

    public double getTier2TriggerTps() {
        return tier2TriggerTps;
    }

    public boolean isAutoDegradeEnabled() {
        return autoDegradeEnabled;
    }

    public boolean isAutoHideShowroomsOnCritical() {
        return autoHideShowroomsOnCritical;
    }

    public boolean shouldPauseCosmeticParticles() {
        return currentTier != DegradeTier.NORMAL;
    }

    public boolean shouldThrottleHitboxesAndHud() {
        return currentTier != DegradeTier.NORMAL;
    }

    public boolean shouldPauseHeadlightBeams() {
        return currentTier == DegradeTier.CRITICAL;
    }

    public boolean shouldRestrictRadioToOccupants() {
        return currentTier == DegradeTier.CRITICAL;
    }

    /**
     * Counts all transient Bukkit entities tracked across active vehicles plus showroom signboard entities.
     */
    public static EntityBreakdown countLiveEntities(Collection<ActiveVehicle> activeVehicles, int showroomSignEntities) {
        int itemDisplays = 0;
        int interactions = 0;
        int textDisplays = 0;
        int playerVehicles = 0;
        int showroomVehicles = 0;
        int trafficVehicles = 0;
        int transitVehicles = 0;

        if (activeVehicles != null) {
            for (ActiveVehicle v : activeVehicles) {
                if (v == null) continue;
                itemDisplays += (v.getModelCarrierUuid() != null ? 1 : 0)
                        + v.getPartDisplayUuids().size()
                        + (v.getBedrockFallbackUuid() != null ? 1 : 0);
                interactions += (v.getRootInteractionUuid() != null ? 1 : 0)
                        + v.getBodyHitboxUuids().size()
                        + v.getZoneHitboxUuids().size();
                textDisplays += v.getSeatMountUuids().size()
                        + (v.getPlateDisplayUuid() != null ? 1 : 0)
                        + (v.getClampDisplayUuid() != null ? 1 : 0);

                if (v.isShowroomDisplay()) {
                    showroomVehicles++;
                } else if (v.isAmbientTraffic()) {
                    trafficVehicles++;
                } else if (v.isAutonomousTransit()) {
                    transitVehicles++;
                } else {
                    playerVehicles++;
                }
            }
        }
        int signs = Math.max(0, showroomSignEntities);
        int total = itemDisplays + interactions + textDisplays + signs;
        return new EntityBreakdown(
                total, itemDisplays, interactions, textDisplays,
                playerVehicles, showroomVehicles, trafficVehicles, transitVehicles, signs
        );
    }
}
