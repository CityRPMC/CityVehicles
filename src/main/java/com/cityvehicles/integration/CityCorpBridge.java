package com.cityvehicles.integration;

import com.cityvehicles.item.VehicleItemManager;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * Zero-hard-dependency reflective soft-hook bridge to {@code CityCorp}.
 * Supports corporate garages ({@code corp:<name>}), depositing dealership/pump revenues
 * into a corporation's bank account, and blocking bound Smart Keys from CityCorp ChestShops.
 */
public class CityCorpBridge {

    private static final MiniMessage MM = MiniMessage.miniMessage();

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
            Class<?> corpClass;
            try {
                corpClass = Class.forName("com.olziedev.citycorp.corp.Corporation");
            } catch (ClassNotFoundException ignored) {
                corpClass = Class.forName("com.olziedev.citycorp.entities.Corporation");
            }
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

    /**
     * Dynamically hooks CityCorp's {@code ShopCreateEvent} and {@code CorpShopCreateEvent} to prevent
     * players from selling already-bound/lended Smart Keys in ChestShops (unredeemed crafted keys sell freely).
     */
    @SuppressWarnings("unchecked")
    public void registerBoundKeyShopGuard(Plugin plugin, VehicleItemManager itemManager) {
        if (plugin == null || itemManager == null || Bukkit.getServer() == null) return;
        Plugin cc = Bukkit.getPluginManager().getPlugin("CityCorp");
        if (cc == null || !cc.isEnabled()) return;

        String[] eventClassNames = {
                "com.olziedev.citycorp.api.events.shop.ShopCreateEvent",
                "com.olziedev.citycorp.api.events.corp.shop.CorpShopCreateEvent"
        };
        Listener dummyListener = new Listener() {};
        for (String clsName : eventClassNames) {
            try {
                Class<? extends Event> eventClass = (Class<? extends Event>) Class.forName(clsName);
                Bukkit.getPluginManager().registerEvent(
                        eventClass,
                        dummyListener,
                        EventPriority.MONITOR,
                        (listener, event) -> handleShopCreateEvent(plugin, itemManager, event),
                        plugin,
                        true
                );
            } catch (Throwable t) {
                BridgeLogger.logFailureOnce("CityCorp", "registerShopGuard:" + clsName, t);
            }
        }
    }

    private void handleShopCreateEvent(Plugin plugin, VehicleItemManager itemManager, Event event) {
        try {
            Object shop = event.getClass().getMethod("getShop").invoke(event);
            Object creatorObj = event.getClass().getMethod("getCreator").invoke(event);
            if (shop == null || !(creatorObj instanceof Player creator)) return;
            Object itemObj = shop.getClass().getMethod("getItemStack").invoke(shop);
            if (!(itemObj instanceof ItemStack stack)) return;
            VehicleItemManager.ItemKind kind = itemManager.getItemKind(stack);
            if (kind != VehicleItemManager.ItemKind.VEHICLE_KEY && kind != VehicleItemManager.ItemKind.KEYFOB) return;
            if (itemManager.getKeyfobVehicleUuid(stack) == null) return; // Unredeemed crafted keys are allowed!

            Method deleteMethod = shop.getClass().getMethod("delete", Player.class);
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                try {
                    deleteMethod.invoke(shop, creator);
                } catch (Throwable t) {
                    BridgeLogger.logFailureOnce("CityCorp", "deleteBoundKeyShop", t);
                }
            });
            creator.sendMessage(MM.deserialize(
                    "<red>🔑 Bound/lended vehicle keys cannot be sold in ChestShops! "
                            + "<gray>Sell <yellow>unredeemed crafted keys</yellow> in ChestShops, or use "
                            + "<white>/v forsale <price></white> / <white>/v transfer <player></white> for owned vehicles."));
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("CityCorp", "handleShopCreateEvent", t);
        }
    }
}
