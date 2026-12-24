package com.cityvehicles.economy;

import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;

import java.text.NumberFormat;
import java.util.Locale;
import java.util.logging.Logger;

/**
 * Clean Vault economy bridge for CityVehicles.
 * Fails closed when {@code economy.require-vault} is enabled so players can never obtain free vehicles or upgrades
 * if the economy provider is missing.
 */
public final class EconomyBridge {

    private final Logger logger;
    private final boolean requireVault;
    private Economy vaultEconomy;

    public EconomyBridge(Logger logger, boolean requireVault) {
        this.logger = logger;
        this.requireVault = requireVault;
        hookVault();
    }

    public void hookVault() {
        if (Bukkit.getServer() == null || Bukkit.getPluginManager().getPlugin("Vault") == null) {
            this.vaultEconomy = null;
            return;
        }
        try {
            RegisteredServiceProvider<Economy> rsp = Bukkit.getServicesManager().getRegistration(Economy.class);
            if (rsp != null) {
                this.vaultEconomy = rsp.getProvider();
                logger.info("Hooked Vault economy provider: " + this.vaultEconomy.getName());
            }
        } catch (LinkageError e) {
            logger.warning("Vault found but API linkage failed: " + e.getMessage());
            this.vaultEconomy = null;
        }
    }

    public boolean isAvailable() {
        if (vaultEconomy == null) {
            hookVault();
        }
        return vaultEconomy != null;
    }

    public double getBalance(OfflinePlayer player) {
        if (!isAvailable() || player == null) {
            return 0.0;
        }
        return vaultEconomy.getBalance(player);
    }

    public boolean has(OfflinePlayer player, double amount) {
        if (amount <= 0.0) {
            return true;
        }
        if (!isAvailable()) {
            return !requireVault;
        }
        return vaultEconomy.has(player, amount);
    }

    /**
     * Attempts to withdraw {@code amount} from {@code player}.
     *
     * @return {@code true} if the charge succeeded (or {@code amount <= 0}).
     */
    public boolean withdraw(Player player, double amount) {
        return withdraw((OfflinePlayer) player, amount);
    }

    public boolean withdraw(OfflinePlayer player, double amount) {
        if (amount <= 0.0) {
            return true;
        }
        if (player == null) {
            return false;
        }
        if (!isAvailable()) {
            return !requireVault;
        }
        if (!vaultEconomy.has(player, amount)) {
            return false;
        }
        EconomyResponse resp = vaultEconomy.withdrawPlayer(player, amount);
        return resp != null && resp.transactionSuccess();
    }

    public boolean deposit(OfflinePlayer player, double amount) {
        if (amount <= 0.0 || !isAvailable() || player == null) {
            return false;
        }
        EconomyResponse resp = vaultEconomy.depositPlayer(player, amount);
        return resp != null && resp.transactionSuccess();
    }

    public String format(double amount) {
        if (isAvailable()) {
            try {
                return vaultEconomy.format(amount);
            } catch (Exception ignored) {
            }
        }
        return "$" + NumberFormat.getNumberInstance(Locale.US).format(Math.round(amount * 100.0) / 100.0);
    }
}
