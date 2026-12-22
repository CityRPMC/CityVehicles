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
 * Supports opt-in high-speed crash trauma injuries and EMS ambulance stabilization perks.
 */
public class CityHealthBridge {

    private Method getInstanceMethod;
    private Method getMedicalAuthMethod;
    private Method canPracticeMethod;
    private Method infectInjuryMethod;
    private Object injuryDiseaseInstance;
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
                Class<?> injuryCls = Class.forName("org.theannachen.cityHealth.disease.core.InjuryDisease");
                injuryDiseaseInstance = injuryCls.getDeclaredConstructor().newInstance();
                infectInjuryMethod = injuryCls.getMethod("onInfect", Player.class, String.class);
            } catch (Throwable ignored) {
                injuryDiseaseInstance = null;
                infectInjuryMethod = null;
            }
            initialized = true;
            return true;
        } catch (Throwable ignored) {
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
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Inflicts trauma after a high-speed impact when {@code enabled} is true and {@code impactSpeedKmh >= thresholdKmh}.
     */
    public boolean triggerCrashTrauma(Player player, double impactSpeedKmh, boolean enabled, double thresholdKmh, double chance) {
        if (!enabled || player == null || impactSpeedKmh < thresholdKmh) return false;
        if (chance < 1.0 && ThreadLocalRandom.current().nextDouble() > Math.max(0.0, chance)) {
            return false;
        }
        if (ensureHooked() && injuryDiseaseInstance != null && infectInjuryMethod != null) {
            try {
                infectInjuryMethod.invoke(injuryDiseaseInstance, player, "vehicle_crash");
                return true;
            } catch (Throwable ignored) {
            }
        }
        // Mild vanilla fallback only if CityHealth injury class wasn't loaded
        player.addPotionEffect(new PotionEffect(PotionEffectType.NAUSEA, 80, 0, true, false));
        player.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 100, 0, true, false));
        return true;
    }

    /**
     * Stabilizes passengers riding inside an ambulance (or with an authorized CityHealth medic driver).
     */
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
