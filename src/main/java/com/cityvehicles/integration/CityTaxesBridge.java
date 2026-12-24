package com.cityvehicles.integration;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;

/**
 * Zero-hard-dependency reflective soft-hook bridge to {@code CityTaxes}.
 * Routes sales taxes, CityCorp-style ChestShop taxes, speed camera fines, impound buyouts,
 * and vanity plate fees directly into the city treasury ({@code TaxMan#deposit(OfflinePlayer, double)})
 * and updates {@code TaxReport} revenue counters.
 *
 * <p><b>Verified against CityTaxes source:</b> {@code TaxPlayer#deposit(OfflinePlayer, double)}
 * calls {@code VaultAddon#deposit(this.getOfflinePlayer(), amount)} — it only credits the
 * treasury account and never withdraws from the payer, so there is no double-charge risk.
 */
public class CityTaxesBridge {

    private Method getDatabaseManagerMethod;
    private Method getTaxManMethod;
    private Method getTaxReportMethod;
    private Method taxManDepositMethod;
    private Method addCorpRevenueMethod;
    private Method addCustomGainedMethod;
    private boolean initialized;

    private boolean ensureHooked() {
        Plugin candidate = Bukkit.getServer() != null ? Bukkit.getPluginManager().getPlugin("CityTaxes") : null;
        if (candidate == null || !candidate.isEnabled()) {
            initialized = false;
            return false;
        }
        if (initialized) return true;
        try {
            Class<?> mainClass = Class.forName("com.olziedev.citytaxes.CityTaxes");
            getDatabaseManagerMethod = mainClass.getMethod("getDatabaseManager");
            Object dbManager = getDatabaseManagerMethod.invoke(null);
            if (dbManager == null) return false;
            getTaxManMethod = dbManager.getClass().getMethod("getTaxMan");
            Object taxMan = getTaxManMethod.invoke(dbManager);
            if (taxMan != null) {
                taxManDepositMethod = taxMan.getClass().getMethod("deposit", OfflinePlayer.class, double.class);
            }
            try {
                getTaxReportMethod = dbManager.getClass().getMethod("getTaxReport");
                Object report = getTaxReportMethod.invoke(dbManager);
                if (report != null) {
                    addCorpRevenueMethod = report.getClass().getMethod("addCorpRevenue", double.class);
                    addCustomGainedMethod = report.getClass().getMethod("addCustomGained", String.class, double.class);
                }
            } catch (NoSuchMethodException ignored) {
                // Optional TaxReport counters on older CityTaxes builds
            }
            initialized = true;
            return true;
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityTaxes", "ensureHooked", t);
            initialized = false;
            return false;
        }
    }

    public boolean isAvailable() {
        return ensureHooked();
    }

    public boolean depositToTreasury(OfflinePlayer payer, double amount, String reason) {
        return depositInternal(payer, amount, false, "VEHICLE_TAX");
    }

    /** Matches {@code CityCorp}'s {@code TaxTypeEntry#giveTheGovernment}: deposits via {@code TaxMan} and logs corp revenue. */
    public boolean depositCorpTaxToTreasury(OfflinePlayer payer, double amount, String reason) {
        return depositInternal(payer, amount, true, "CORPORATE_TAX");
    }

    private boolean depositInternal(OfflinePlayer payer, double amount, boolean asCorpRevenue, String customKey) {
        if (amount <= 0.0 || !ensureHooked()) return false;
        try {
            Object dbManager = getDatabaseManagerMethod.invoke(null);
            if (dbManager == null) return false;
            Object taxMan = getTaxManMethod.invoke(dbManager);
            if (taxMan == null) return false;
            Method depM = taxManDepositMethod != null
                    ? taxManDepositMethod
                    : taxMan.getClass().getMethod("deposit", OfflinePlayer.class, double.class);
            boolean ok = Boolean.TRUE.equals(depM.invoke(taxMan, payer, amount));
            if (ok && getTaxReportMethod != null) {
                try {
                    Object report = getTaxReportMethod.invoke(dbManager);
                    if (report != null) {
                        if (asCorpRevenue && addCorpRevenueMethod != null) {
                            addCorpRevenueMethod.invoke(report, amount);
                        } else if (!asCorpRevenue && addCustomGainedMethod != null) {
                            addCustomGainedMethod.invoke(report, customKey, amount);
                        }
                    }
                } catch (Throwable reportErr) {
                    BridgeLogger.logFailureOnce("CityTaxes", "taxReport", reportErr);
                }
            }
            return ok;
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityTaxes", "depositToTreasury", t);
            return false;
        }
    }

    public static double calculateSalesTax(double basePrice, double ratePercent) {
        if (basePrice <= 0.0 || ratePercent <= 0.0) return 0.0;
        return Math.round(basePrice * (ratePercent / 100.0) * 100.0) / 100.0;
    }
}
