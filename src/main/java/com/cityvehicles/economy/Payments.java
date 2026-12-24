package com.cityvehicles.economy;

import com.cityvehicles.audit.AuditLog;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.model.OwnedVehicle;
import org.bukkit.OfflinePlayer;

import java.util.logging.Logger;

/**
 * Shared atomic-style payment helpers that check deposit results, automatically refund the payer
 * on downstream deposit failure, log warnings when anything fails, and optionally append to {@link AuditLog}.
 */
public final class Payments {

    public record TransferResult(boolean success, boolean refunded, String failureReason) {}

    private Payments() {}

    /**
     * Withdraws {@code amount} from {@code from} and deposits it into {@code to}.
     * Automatically refunds {@code from} and logs a warning if the deposit fails.
     */
    public static TransferResult transferPlayerToPlayer(
            EconomyBridge economy,
            OfflinePlayer from,
            OfflinePlayer to,
            double amount,
            AuditLog audit,
            String action,
            OwnedVehicle ov,
            String details,
            Logger logger
    ) {
        if (amount <= 0.0) {
            if (audit != null && action != null) {
                audit.log(actorName(from), action, ov, details);
            }
            return new TransferResult(true, false, null);
        }
        if (economy == null || from == null || to == null) {
            return new TransferResult(false, false, "missing_party");
        }
        if (!economy.withdraw(from, amount)) {
            return new TransferResult(false, false, "withdraw_failed");
        }
        boolean deposited = economy.deposit(to, amount);
        if (!deposited) {
            boolean refunded = economy.deposit(from, amount);
            if (logger != null) {
                logger.warning(String.format(
                        "Payment deposit failed (%s -> %s, %.2f, action=%s); refund %s",
                        actorName(from), actorName(to), amount, action, refunded ? "SUCCEEDED" : "FAILED"));
            }
            return new TransferResult(false, refunded, "deposit_failed");
        }
        if (audit != null && action != null) {
            audit.log(actorName(from), action, ov, details);
        }
        return new TransferResult(true, false, null);
    }

    /**
     * Withdraws {@code amount} from {@code from} and deposits it into the CityTaxes treasury when available.
     * Automatically refunds {@code from} and logs a warning if the treasury deposit fails.
     */
    public static TransferResult transferToTreasury(
            EconomyBridge economy,
            CityTaxesBridge taxes,
            OfflinePlayer from,
            double amount,
            String reason,
            AuditLog audit,
            String action,
            OwnedVehicle ov,
            Logger logger
    ) {
        if (amount <= 0.0) {
            if (audit != null && action != null) {
                audit.log(actorName(from), action, ov, reason);
            }
            return new TransferResult(true, false, null);
        }
        if (economy == null || from == null) {
            return new TransferResult(false, false, "missing_payer");
        }
        if (!economy.withdraw(from, amount)) {
            return new TransferResult(false, false, "withdraw_failed");
        }
        if (taxes != null && taxes.isAvailable()) {
            boolean deposited = taxes.depositToTreasury(from, amount, reason);
            if (!deposited) {
                boolean refunded = economy.deposit(from, amount);
                if (logger != null) {
                    logger.warning(String.format(
                            "Treasury deposit failed (payer=%s, %.2f, reason=%s); refund %s",
                            actorName(from), amount, reason, refunded ? "SUCCEEDED" : "FAILED"));
                }
                return new TransferResult(false, refunded, "treasury_deposit_failed");
            }
        }
        if (audit != null && action != null) {
            audit.log(actorName(from), action, ov, reason);
        }
        return new TransferResult(true, false, null);
    }

    public static boolean depositOrLog(boolean ok, Logger logger, String context) {
        if (!ok && logger != null) {
            logger.warning("Deposit failed: " + context);
        }
        return ok;
    }

    private static String actorName(OfflinePlayer p) {
        if (p == null) return "SYSTEM";
        String n = p.getName();
        return (n != null && !n.isBlank()) ? n : String.valueOf(p.getUniqueId());
    }
}
