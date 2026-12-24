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
import java.util.concurrent.ThreadLocalRandom;

/**
 * Zero-hard-dependency reflective soft-hook bridge to {@code CityHealth}.
 * Uses {@code DiseaseRegistry.getById(String)} to look up real registered injuries
 * ({@code broken_leg}, {@code broken_arm}, {@code bleeding}) instead of trying to
 * instantiate the protected {@code InjuryDisease} constructor (fixes B2).
 */
public class CityHealthBridge {

    private static final String[] CRASH_INJURY_IDS = {"bleeding", "broken_arm", "broken_leg"};

    private Method getInstanceMethod;
    private Method getMedicalAuthMethod;
    private Method canPracticeMethod;
    private Method getByIdMethod;
    private Method onInfectMethod;
    private boolean initialized;

    private boolean ensureHooked() {
        Plugin candidate = Bukkit.getPluginManager().getPlugin("CityHealth");
        if (candidate == null || !candidate.isEnabled()) {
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
                    canPracticeMethod = auth.getClass().getMethod("canPractice", Player.class);
                }
            }
            try {
                Class<?> regCls = Class.forName("org.theannachen.cityHealth.disease.core.DiseaseRegistry");
                getByIdMethod = regCls.getMethod("getById", String.class);
                Class<?> diseaseCls = Class.forName("org.theannachen.cityHealth.disease.core.Disease");
                onInfectMethod = diseaseCls.getMethod("onInfect", Player.class, String.class);
            } catch (Throwable t) {
                BridgeLogger.logFailureOnce("CityHealth", "diseaseRegistry", t);
                getByIdMethod = null;
                onInfectMethod = null;
            }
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
        try {
            Object inst = getInstanceMethod.invoke(null);
            if (inst == null) return false;
            Object auth = getMedicalAuthMethod.invoke(inst);
            if (auth == null) return false;
            Method m = canPracticeMethod != null ? canPracticeMethod : auth.getClass().getMethod("canPractice", Player.class);
            return Boolean.TRUE.equals(m.invoke(auth, player));
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityHealth", "isAuthorizedMedic", t);
            return false;
        }
    }

    /**
     * Inflicts a real registered CityHealth injury after a high-speed impact when enabled.
     * Falls back to mild vanilla Nausea/Slowness ONLY when CityHealth is not installed.
     */
    public boolean triggerCrashTrauma(Player player, double impactSpeedKmh, boolean enabled, double thresholdKmh, double chance) {
        if (!enabled || player == null || impactSpeedKmh < thresholdKmh) return false;
        if (chance < 1.0 && ThreadLocalRandom.current().nextDouble() > Math.max(0.0, chance)) {
            return false;
        }
        if (ensureHooked() && getByIdMethod != null && onInfectMethod != null) {
            try {
                // Higher speed impacts bias toward broken bones; moderate crashes toward bleeding
                String injuryId = impactSpeedKmh >= thresholdKmh + 40.0
                        ? CRASH_INJURY_IDS[ThreadLocalRandom.current().nextInt(CRASH_INJURY_IDS.length)]
                        : CRASH_INJURY_IDS[ThreadLocalRandom.current().nextInt(2)];
                Object disease = getByIdMethod.invoke(null, injuryId);
                if (disease != null) {
                    onInfectMethod.invoke(disease, player, null);
                    return true;
                }
            } catch (Throwable t) {
                BridgeLogger.logFailureOnce("CityHealth", "triggerCrashTrauma", t);
            }
            return false;
        }
        // Fallback only when CityHealth is absent
        player.addPotionEffect(new PotionEffect(PotionEffectType.NAUSEA, 80, 0, true, false));
        player.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 100, 0, true, false));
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
