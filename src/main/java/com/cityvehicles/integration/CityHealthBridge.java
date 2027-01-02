package com.cityvehicles.integration;

import com.cityvehicles.model.ActiveVehicle;
import org.bukkit.Bukkit;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Zero-hard-dependency reflective soft-hook bridge to {@code CityRPMC/CityHealth}.
 * Uses the real verified CityHealth pipeline:
 * <ul>
 *   <li>{@code DiseaseRegistry.getById(String)} ({@code broken_leg}, {@code broken_arm}, {@code bleeding})</li>
 *   <li>Safety checks: {@code WorldPolicy.allows}, {@code NewPlayerProtection.protects},
 *       {@code PlayerCache.isLoaded}, {@code InjuryDisease.canAffect}</li>
 *   <li>Thread-safe queueing via {@code DiseaseQueue.queue(DiseaseJob.infect(disease, player))}
 *       (falling back to {@code Disease.onInfect(Player)} if {@code DiseaseQueue} is unavailable)</li>
 *   <li>Licensed medic verification via {@code MedicalAuthorization.canPractice(Player)}</li>
 * </ul>
 */
public class CityHealthBridge {

    private static final List<String> ALL_CRASH_INJURY_IDS = List.of("broken_leg", "broken_arm", "bleeding");
    private static final long ROLL_DEBOUNCE_MS = 3_000L;
    private static final long DEFAULT_COOLDOWN_SECONDS = 180L;

    private final Map<UUID, Long> lastRollAttemptMs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastInflictedTraumaMs = new ConcurrentHashMap<>();

    private Method getInstanceMethod;
    private Method getMedicalAuthMethod;
    private Method canPracticeMethod;

    private Method getByIdMethod;
    private Method isInfectedMethod;
    private Method onInfectSingleMethod;

    private Method jobInfectMethod;
    private Method queueSubmitMethod;

    private Method worldPolicyAllowsMethod;
    private Method newPlayerProtectsMethod;
    private Method playerCacheLoadedMethod;
    private Method injuryCanAffectMethod;

    private boolean initialized;

    private boolean ensureHooked() {
        Plugin candidate = ReflectiveHook.findEnabledPlugin("CityHealth");
        if (candidate == null) {
            initialized = false;
            return false;
        }
        if (initialized) return true;
        try {
            Class<?> mainClass = Class.forName("org.theannachen.cityHealth.CityHealth");
            getInstanceMethod = mainClass.getMethod("getInstance");
            getMedicalAuthMethod = mainClass.getMethod("getMedicalAuthorization");
            Object inst = getInstanceMethod.invoke(null);
            if (inst != null) {
                Object auth = getMedicalAuthMethod.invoke(inst);
                if (auth != null) {
                    canPracticeMethod = ReflectiveHook.findMethod(auth.getClass(), "canPractice", Player.class);
                }
            }

            Class<?> regCls = ReflectiveHook.findClass("org.theannachen.cityHealth.disease.core.DiseaseRegistry");
            Class<?> diseaseCls = ReflectiveHook.findClass("org.theannachen.cityHealth.disease.core.Disease");
            getByIdMethod = ReflectiveHook.findMethod(regCls, "getById", String.class);
            isInfectedMethod = ReflectiveHook.findMethod(diseaseCls, "isInfected", Player.class);
            onInfectSingleMethod = ReflectiveHook.findMethod(diseaseCls, "onInfect", Player.class);
            if (getByIdMethod == null || diseaseCls == null) {
                BridgeLogger.logFailureOnce("CityHealth", "diseaseRegistry",
                        new NoSuchMethodException("DiseaseRegistry.getById or Disease class missing"));
            }

            Class<?> jobCls = ReflectiveHook.findClass("org.theannachen.cityHealth.disease.core.DiseaseJob");
            Class<?> queueCls = ReflectiveHook.findClass("org.theannachen.cityHealth.disease.core.DiseaseQueue");
            if (jobCls != null && queueCls != null && diseaseCls != null) {
                jobInfectMethod = ReflectiveHook.findMethod(jobCls, "infect", diseaseCls, Player.class);
                queueSubmitMethod = ReflectiveHook.findMethod(queueCls, "queue", jobCls);
            }

            worldPolicyAllowsMethod = ReflectiveHook.findMethod(
                    ReflectiveHook.findClass("org.theannachen.cityHealth.utils.WorldPolicy"), "allows", Player.class);
            newPlayerProtectsMethod = ReflectiveHook.findMethod(
                    ReflectiveHook.findClass("org.theannachen.cityHealth.protection.NewPlayerProtection"), "protects", Player.class);
            playerCacheLoadedMethod = ReflectiveHook.findMethod(
                    ReflectiveHook.findClass("org.theannachen.cityHealth.utils.PlayerCache"), "isLoaded", UUID.class);
            injuryCanAffectMethod = ReflectiveHook.findMethod(
                    ReflectiveHook.findClass("org.theannachen.cityHealth.disease.core.InjuryDisease"), "canAffect", Player.class);

            initialized = true;
            return true;
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityHealth", "ensureHooked", t);
            initialized = false;
            return false;
        }
    }

    public boolean isAvailable() {
        return ensureHooked();
    }

    public boolean isAuthorizedMedic(Player player) {
        if (player == null || !ensureHooked() || getInstanceMethod == null || getMedicalAuthMethod == null) return false;
        Object inst = ReflectiveHook.invoke("CityHealth", "getInstance", getInstanceMethod, null);
        if (inst == null) return false;
        Object auth = ReflectiveHook.invoke("CityHealth", "getMedicalAuthorization", getMedicalAuthMethod, inst);
        if (auth == null) return false;
        Method m = canPracticeMethod != null ? canPracticeMethod : ReflectiveHook.findMethod(auth.getClass(), "canPractice", Player.class);
        Object res = ReflectiveHook.invoke("CityHealth", "canPractice", m, auth, player);
        return Boolean.TRUE.equals(res);
    }

    /**
     * Pure testable injury candidate ranking for vehicle crashes and pedestrian strikes.
     */
    public static List<String> selectInjuryCandidates(double impactSpeedKmh, double thresholdKmh, boolean pedestrian) {
        if (pedestrian) {
            return List.of("broken_leg", "bleeding", "broken_arm");
        }
        if (impactSpeedKmh >= thresholdKmh + 40.0) {
            return List.of("broken_leg", "broken_arm", "bleeding");
        }
        return List.of("bleeding", "broken_arm");
    }

    /**
     * Pure testable debounce and post-injury cooldown check to prevent multi-tick roll spam
     * and repeat injuries from a single crash sequence.
     */
    public static boolean shouldAllowTraumaRoll(
            long nowMs,
            Long lastRollMs,
            Long lastInflictedMs,
            long debounceMs,
            long cooldownMs
    ) {
        if (lastRollMs != null && debounceMs > 0L && (nowMs - lastRollMs) < debounceMs) {
            return false;
        }
        if (lastInflictedMs != null && cooldownMs > 0L && (nowMs - lastInflictedMs) < cooldownMs) {
            return false;
        }
        return true;
    }

    /**
     * Inflicts a real registered CityHealth injury after a high-speed vehicle crash when enabled.
     */
    public boolean triggerCrashTrauma(Player player, double impactSpeedKmh, boolean enabled, double thresholdKmh, double chance) {
        return triggerCrashTrauma(player, impactSpeedKmh, enabled, thresholdKmh, chance, false, DEFAULT_COOLDOWN_SECONDS);
    }

    /**
     * Inflicts a real registered CityHealth injury after a high-speed crash or pedestrian strike.
     */
    public boolean triggerCrashTrauma(
            Player player,
            double impactSpeedKmh,
            boolean enabled,
            double thresholdKmh,
            double chance,
            boolean pedestrian
    ) {
        return triggerCrashTrauma(player, impactSpeedKmh, enabled, thresholdKmh, chance, pedestrian, DEFAULT_COOLDOWN_SECONDS);
    }

    /**
     * Inflicts a real registered CityHealth injury after a high-speed crash or pedestrian strike.
     * Honors CityHealth's own {@code WorldPolicy}, {@code NewPlayerProtection}, {@code PlayerCache},
     * and {@code InjuryDisease.canAffect} guards, enforces a 3s multi-tick roll debounce and
     * per-player cooldown, avoids stacking multiple crash injuries, and queues through {@code DiseaseQueue}.
     * Falls back to mild vanilla Nausea/Slowness ONLY when CityHealth is not installed.
     */
    public boolean triggerCrashTrauma(
            Player player,
            double impactSpeedKmh,
            boolean enabled,
            double thresholdKmh,
            double chance,
            boolean pedestrian,
            long cooldownSeconds
    ) {
        if (!enabled || player == null || impactSpeedKmh < thresholdKmh) return false;
        UUID uuid = player.getUniqueId();
        long nowMs = System.currentTimeMillis();
        long cooldownMs = Math.max(0L, cooldownSeconds) * 1000L;
        if (!shouldAllowTraumaRoll(nowMs, lastRollAttemptMs.get(uuid), lastInflictedTraumaMs.get(uuid), ROLL_DEBOUNCE_MS, cooldownMs)) {
            return false;
        }
        lastRollAttemptMs.put(uuid, nowMs);

        double traumaResist = CitySwagBridge.getCrashTraumaReduction(uuid);
        double effectiveChance = Math.max(0.0, chance) * Math.max(0.0, 1.0 - traumaResist);
        if (effectiveChance <= 0.0) {
            return false;
        }
        if (effectiveChance < 1.0 && ThreadLocalRandom.current().nextDouble() >= effectiveChance) {
            return false;
        }
        if (ensureHooked() && getByIdMethod != null) {
            // Respect CityHealth's own safety guards
            if (worldPolicyAllowsMethod != null
                    && Boolean.FALSE.equals(ReflectiveHook.invoke("CityHealth", "WorldPolicy.allows", worldPolicyAllowsMethod, null, player))) {
                return false;
            }
            if (newPlayerProtectsMethod != null
                    && Boolean.TRUE.equals(ReflectiveHook.invoke("CityHealth", "NewPlayerProtection.protects", newPlayerProtectsMethod, null, player))) {
                return false;
            }
            if (playerCacheLoadedMethod != null
                    && Boolean.FALSE.equals(ReflectiveHook.invoke("CityHealth", "PlayerCache.isLoaded", playerCacheLoadedMethod, null, uuid))) {
                return false;
            }
            if (injuryCanAffectMethod != null
                    && Boolean.FALSE.equals(ReflectiveHook.invoke("CityHealth", "InjuryDisease.canAffect", injuryCanAffectMethod, null, player))) {
                return false;
            }

            // Anti-stacking guard: never pile another crash injury onto an already-injured player
            if (isInfectedMethod != null) {
                for (String existingId : ALL_CRASH_INJURY_IDS) {
                    Object existing = ReflectiveHook.invoke("CityHealth", "DiseaseRegistry.getById", getByIdMethod, null, existingId);
                    if (existing != null
                            && Boolean.TRUE.equals(ReflectiveHook.invoke("CityHealth", "Disease.isInfected", isInfectedMethod, existing, player))) {
                        return false;
                    }
                }
            }

            List<String> candidates = new ArrayList<>(selectInjuryCandidates(impactSpeedKmh, thresholdKmh, pedestrian));
            Collections.shuffle(candidates, ThreadLocalRandom.current());
            for (String injuryId : candidates) {
                Object disease = ReflectiveHook.invoke("CityHealth", "DiseaseRegistry.getById", getByIdMethod, null, injuryId);
                if (disease == null) continue;
                if (isInfectedMethod != null
                        && Boolean.TRUE.equals(ReflectiveHook.invoke("CityHealth", "Disease.isInfected", isInfectedMethod, disease, player))) {
                    continue;
                }
                if (jobInfectMethod != null && queueSubmitMethod != null) {
                    Object job = ReflectiveHook.invoke("CityHealth", "DiseaseJob.infect", jobInfectMethod, null, disease, player);
                    if (job != null) {
                        Object queued = ReflectiveHook.invoke("CityHealth", "DiseaseQueue.queue", queueSubmitMethod, null, job);
                        if (Boolean.TRUE.equals(queued)) {
                            lastInflictedTraumaMs.put(uuid, nowMs);
                            return true;
                        }
                    }
                } else if (onInfectSingleMethod != null) {
                    ReflectiveHook.invoke("CityHealth", "Disease.onInfect", onInfectSingleMethod, disease, player);
                    lastInflictedTraumaMs.put(uuid, nowMs);
                    return true;
                }
            }
            return false;
        }
        // Fallback only when CityHealth is absent
        player.addPotionEffect(new PotionEffect(PotionEffectType.NAUSEA, 80, 0, true, false));
        player.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 100, 0, true, false));
        lastInflictedTraumaMs.put(uuid, nowMs);
        return true;
    }

    public void tickAmbulanceStabilization(ActiveVehicle vehicle, Player passenger, boolean enabled) {
        if (!enabled || vehicle == null || passenger == null || !passenger.isOnline()) return;
        boolean isAmbulance = "cv_ambulance".equalsIgnoreCase(vehicle.getTemplate().id())
                || "hospital".equalsIgnoreCase(vehicle.getTemplate().requiredRoleGroup());
        if (!isAmbulance) {
            var driverUuid = vehicle.getDriverUuid();
            Player driver = driverUuid != null ? Bukkit.getPlayer(driverUuid) : null;
            if (driver == null || !isAuthorizedMedic(driver)) return;
        }
        AttributeInstance maxHpAttr = passenger.getAttribute(Attribute.MAX_HEALTH);
        double maxHp = maxHpAttr != null ? maxHpAttr.getValue() : 20.0;
        if (passenger.getHealth() < maxHp) {
            passenger.setHealth(Math.min(maxHp, passenger.getHealth() + 1.0));
        }
        passenger.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 60, 0, true, false));
    }
}
