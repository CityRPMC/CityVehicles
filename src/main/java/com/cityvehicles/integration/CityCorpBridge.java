package com.cityvehicles.integration;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * Zero-hard-dependency reflective soft-hook bridge to {@code CityCorp}.
 * Supports corporate garages ({@code corp:<name>}) and depositing dealership, rental,
 * and mechanic revenues directly into a corporation's bank account.
 */
public class CityCorpBridge {

    private Method getCorpManagerMethod;
    private Method getCorporationByNameMethod;
    private Method corpGetOwnerUuidMethod;
    private Method corpGetStaffUuidMethod;
    private Method corpDepositMethod;
    private boolean initialized;

    private boolean ensureHooked() {
        Plugin candidate = Bukkit.getPluginManager().getPlugin("CityCorp");
        if (candidate == null || !candidate.isEnabled()) {
            initialized = false;
            return false;
        }
        if (initialized) return true;
        try {
            Class<?> mainClass = Class.forName("com.olziedev.citycorp.CityCorp");
            getCorpManagerMethod = mainClass.getMethod("getCorpManager");
            Object corpManager = getCorpManagerMethod.invoke(null);
            if (corpManager == null) return false;
            getCorporationByNameMethod = corpManager.getClass().getMethod("getCorporation", String.class);
            Class<?> corpClass = Class.forName("com.olziedev.citycorp.entities.Corporation");
            corpGetOwnerUuidMethod = corpClass.getMethod("getOwnerUUID");
            corpGetStaffUuidMethod = corpClass.getMethod("getStaff", UUID.class);
            corpDepositMethod = corpClass.getMethod("deposit", OfflinePlayer.class, double.class);
            initialized = true;
            return true;
        } catch (Throwable ignored) {
            // Alternate package fallback for older CityCorp forks
            try {
                Class<?> mainClass = Class.forName("com.olziedev.citycorp.CityCorp");
                getCorpManagerMethod = mainClass.getMethod("getCorpManager");
                Object corpManager = getCorpManagerMethod.invoke(null);
                if (corpManager == null) return false;
                getCorporationByNameMethod = corpManager.getClass().getMethod("getCorporation", String.class);
                initialized = true;
                return true;
            } catch (Throwable t2) {
                BridgeLogger.logFailureOnce("CityCorp", "ensureHooked", t2);
                initialized = false;
                return false;
            }
        }
    }

    private Object resolveCorporation(String corpName) {
        if (corpName == null || corpName.isBlank() || !ensureHooked()) return null;
        try {
            Object corpManager = getCorpManagerMethod.invoke(null);
            if (corpManager == null) return null;
            return getCorporationByNameMethod.invoke(corpManager, corpName.trim());
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityCorp", "resolveCorporation", t);
            return null;
        }
    }

    public boolean isAvailable() {
        return ensureHooked();
    }

    public boolean corporationExists(String corpName) {
        return resolveCorporation(corpName) != null;
    }

    public boolean isCorpMember(UUID playerId, String corpName) {
        if (playerId == null) return false;
        Object corp = resolveCorporation(corpName);
        if (corp == null) return false;
        try {
            Method ownerM = corpGetOwnerUuidMethod != null ? corpGetOwnerUuidMethod : corp.getClass().getMethod("getOwnerUUID");
            Object ownerId = ownerM.invoke(corp);
            if (playerId.equals(ownerId)) return true;

            Method staffM = corpGetStaffUuidMethod != null ? corpGetStaffUuidMethod : corp.getClass().getMethod("getStaff", UUID.class);
            return staffM.invoke(corp, playerId) != null;
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityCorp", "isCorpMember", t);
            return false;
        }
    }

    public boolean depositToCorporation(String corpName, OfflinePlayer payer, double amount, String reason) {
        if (amount <= 0.0) return false;
        Object corp = resolveCorporation(corpName);
        if (corp == null) return false;
        try {
            Method depM = corpDepositMethod != null ? corpDepositMethod : corp.getClass().getMethod("deposit", OfflinePlayer.class, double.class);
            return Boolean.TRUE.equals(depM.invoke(corp, payer, amount));
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityCorp", "depositToCorporation", t);
            return false;
        }
    }
}
