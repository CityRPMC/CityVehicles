package com.cityvehicles.listener;

import com.cityvehicles.api.event.VehicleLeaveEvent;
import com.cityvehicles.api.event.VehicleLockStateChangeEvent;
import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.gui.GuiManager;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.permission.CityPermissions;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Handles physical interactions with 3D vehicles, security/permission enforcement,
 * showroom purchases, custom automotive tools, dismount locks, and persistent parked chunk streaming.
 */
public class VehicleInteractionListener implements Listener {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    private final Plugin plugin;
    private final VehicleManager vehicleManager;
    private final VehicleItemManager itemManager;
    private final GuiManager guiManager;
    private final EconomyBridge economy;

    public VehicleInteractionListener(
            Plugin plugin,
            VehicleManager vehicleManager,
            VehicleItemManager itemManager,
            GuiManager guiManager,
            EconomyBridge economy
    ) {
        this.plugin = plugin;
        this.vehicleManager = vehicleManager;
        this.itemManager = itemManager;
        this.guiManager = guiManager;
        this.economy = economy;
    }

    @EventHandler
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        Player player = event.getPlayer();
        ItemStack held = player.getInventory().getItemInMainHand();
        VehicleItemManager.ItemKind kind = itemManager.getItemKind(held);
        if (kind == null) return;

        Action action = event.getAction();

        // 1. Paint Spray Gun / Bucket color cycling on Left-Click
        if ((kind == VehicleItemManager.ItemKind.PAINT_SPRAY_GUN || kind == VehicleItemManager.ItemKind.PAINT_BUCKET)
                && (action == Action.LEFT_CLICK_AIR || action == Action.LEFT_CLICK_BLOCK)) {
            event.setCancelled(true);
            int nextRgb = itemManager.cycleSprayColor(held);
            String hex = String.format("#%06X", nextRgb);
            player.sendMessage(MM.deserialize("<gray>🎨 Selected automotive paint swatch: <color:" + hex + ">████ " + hex));
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.4f);
            return;
        }

        // 2. Remote Keyfob lock/unlock from a distance
        if (kind == VehicleItemManager.ItemKind.KEYFOB && (action == Action.RIGHT_CLICK_AIR || action == Action.RIGHT_CLICK_BLOCK)) {
            event.setCancelled(true);
            UUID targetUuid = itemManager.getKeyfobVehicleUuid(held);
            if (targetUuid == null) return;
            OwnedVehicle ov = vehicleManager.getOwnedVehicle(targetUuid).orElse(null);
            if (ov == null) {
                player.sendMessage(MM.deserialize("<red>Vehicle not found."));
                return;
            }
            Garage g = vehicleManager.getGarage(ov.getGarageName()).orElse(null);
            if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.LOCK)) {
                player.sendMessage(MM.deserialize("<red>You do not have permission to lock/unlock this vehicle."));
                return;
            }

            ActiveVehicle active = vehicleManager.getActiveVehicle(targetUuid).orElse(null);
            boolean nextLocked = !ov.isLocked();
            VehicleLockStateChangeEvent lockEvent = new VehicleLockStateChangeEvent(active, player, nextLocked);
            Bukkit.getPluginManager().callEvent(lockEvent);
            if (lockEvent.isCancelled()) return;

            ov.setLocked(nextLocked);
            vehicleManager.saveOwnedVehicle(ov);
            Location soundLoc = active != null ? active.getLocation() : player.getLocation();
            player.getWorld().playSound(soundLoc, Sound.BLOCK_NOTE_BLOCK_BELL, 1.0f, nextLocked ? 0.85f : 1.45f);
            String safeName = ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId();
            player.sendMessage(MM.deserialize(
                    nextLocked ? "<red>🔒 Remotely LOCKED <gold><name>" : "<green>🔓 Remotely UNLOCKED <gold><name>",
                    Placeholder.unparsed("name", safeName)
            ));
            return;
        }

        // 3. Vehicle Voucher redemption
        if (kind == VehicleItemManager.ItemKind.VOUCHER && (action == Action.RIGHT_CLICK_AIR || action == Action.RIGHT_CLICK_BLOCK)) {
            event.setCancelled(true);
            String tplId = itemManager.getVoucherTemplateId(held);
            Optional<VehicleTemplate> tplOpt = vehicleManager.getTemplate(tplId);
            if (tplOpt.isEmpty()) {
                player.sendMessage(MM.deserialize("<red>Unknown blueprint on voucher: <id>",
                        Placeholder.unparsed("id", tplId != null ? tplId : "unknown")));
                return;
            }
            VehicleTemplate tpl = tplOpt.get();
            OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), tpl.id(), player.getUniqueId());
            ov.setCustomName(tpl.displayName());
            ov.setCurrentFuel(tpl.stats().baseFuelTankLiters());
            ov.setCurrentHealth(tpl.stats().maxHealth());
            vehicleManager.registerOwnedVehicle(ov);

            held.setAmount(held.getAmount() - 1);
            player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.2f);
            player.sendMessage(MM.deserialize("<green>🎟 Redeemed voucher for <gold><name></gold>! Open <yellow>/garage</yellow> to spawn it.",
                    Placeholder.unparsed("name", tpl.displayName())));
        }
    }

    @EventHandler
    public void onInteractVehicleEntity(PlayerInteractEntityEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        Entity clicked = event.getRightClicked();
        Optional<ActiveVehicle> opt = vehicleManager.getVehicleByEntity(clicked);
        if (opt.isEmpty()) return;

        event.setCancelled(true);
        Player player = event.getPlayer();
        ActiveVehicle vehicle = opt.get();
        OwnedVehicle owned = vehicle.getOwnedVehicle();
        VehicleTemplate tpl = vehicle.getTemplate();
        Garage garage = vehicleManager.getGarage(owned.getGarageName()).orElse(null);

        // 1. Showroom dealership purchase interaction (Vault-enforced & LuckPerms-enforced)
        if (vehicle.isShowroomDisplay()) {
            if (!CityPermissions.canBuyVehicle(player, tpl)) {
                player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1.0f, 1.0f);
                player.sendMessage(MM.deserialize("<red>🔒 You lack permission (<gray>"
                        + CityPermissions.nodeFor("buy", tpl.id()) + "<red>) to purchase this vehicle."));
                return;
            }
            double price = vehicle.getShowroomPrice();
            if (!player.isSneaking()) {
                player.sendMessage(MM.deserialize("<gold>🛒 Showroom: <yellow><name></yellow> — Price: <green>"
                                + economy.format(price) + "</green>. <aqua>Shift + Right-Click</aqua> to buy!",
                        Placeholder.unparsed("name", tpl.displayName())));
                return;
            }
            if (price > 0.0 && !economy.withdraw(player, price)) {
                player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 1.0f, 1.0f);
                player.sendMessage(MM.deserialize("<red>Insufficient funds! Required: <gold>" + economy.format(price) + "</gold>."));
                return;
            }
            OwnedVehicle bought = new OwnedVehicle(UUID.randomUUID(), tpl.id(), player.getUniqueId());
            bought.setCustomName(tpl.displayName());
            bought.setPaintRgb(owned.getPaintRgb());
            bought.setCurrentFuel(tpl.stats().baseFuelTankLiters());
            bought.setCurrentHealth(tpl.stats().maxHealth());
            vehicleManager.registerOwnedVehicle(bought);
            player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.2f);
            player.sendMessage(MM.deserialize("<green>✔ Purchased showroom vehicle <gold><name></gold> for <green>"
                            + economy.format(price) + "</green>! Open <yellow>/garage</yellow>.",
                    Placeholder.unparsed("name", tpl.displayName())));
            return;
        }

        // 2. Specialized automotive tools (with ownership & permission checks FIRST)
        ItemStack held = player.getInventory().getItemInMainHand();
        VehicleItemManager.ItemKind kind = itemManager.getItemKind(held);
        if (kind != null && handleToolOnVehicle(player, vehicle, garage, held, kind)) {
            return;
        }

        boolean unlockedOrAuthorized = !owned.isLocked()
                || CityPermissions.hasVehicleAccess(player, owned, garage, GaragePermission.RIDE);

        // 3. Shift + Right-Click opens the Vehicle Dashboard GUI
        if (player.isSneaking()) {
            if (!unlockedOrAuthorized) {
                player.sendMessage(MM.deserialize("<red>🔒 This vehicle is locked."));
                return;
            }
            guiManager.openVehicleDashboard(player, vehicle);
            return;
        }

        // 4. Specific zone hitboxes (hood or trunk)
        String clickedZone = identifyZone(vehicle, clicked.getUniqueId());
        if ("hood".equals(clickedZone)) {
            if (owned.isLocked() && !CityPermissions.hasVehicleAccess(player, owned, garage, GaragePermission.REPAIR)) {
                player.sendMessage(MM.deserialize("<red>🔒 This vehicle's hood is locked."));
                return;
            }
            boolean nextHood = !vehicle.isHoodOpen();
            vehicle.setHoodOpen(nextHood);
            player.getWorld().playSound(vehicle.getLocation(), Sound.BLOCK_IRON_TRAPDOOR_OPEN, 0.8f, nextHood ? 0.9f : 1.2f);
            player.sendMessage(MM.deserialize(nextHood
                    ? String.format("<yellow>🔧 Engine Bay — HP: <red>%.0f/%.0f</red> | Fuel: <gold>%.1f/%.1fL (%s)</gold>",
                    owned.getCurrentHealth(), tpl.stats().maxHealth(),
                    owned.getCurrentFuel(), owned.getEffectiveFuelTankLiters(tpl), tpl.stats().fuelTypeId())
                    : "<gray>🔧 Closed Engine Hood."));
            return;
        }

        if ("trunk".equals(clickedZone) && tpl.hasTrunk() && vehicle.getTrunkInventory() != null) {
            if (owned.isLocked() && !CityPermissions.hasVehicleAccess(player, owned, garage, GaragePermission.OPEN_TRUNK)) {
                player.sendMessage(MM.deserialize("<red>🔒 Vehicle trunk is locked."));
                return;
            }
            vehicle.setTrunkOpen(true);
            player.getWorld().playSound(vehicle.getLocation(), Sound.BLOCK_CHEST_OPEN, 0.8f, 1.1f);
            player.openInventory(vehicle.getTrunkInventory());
            return;
        }

        // 5. Default: Mount seat if unlocked and permitted
        if (!unlockedOrAuthorized) {
            player.sendMessage(MM.deserialize("<red>🔒 This vehicle is locked! Use your Keyfob or Dashboard to unlock."));
            player.playSound(vehicle.getLocation(), Sound.BLOCK_IRON_DOOR_CLOSE, 0.8f, 0.7f);
            return;
        }
        if (!vehicleManager.seatInNextAvailableSeat(vehicle, player)) {
            if (!CityPermissions.canDriveVehicle(player, tpl)) {
                player.sendMessage(MM.deserialize("<red>You do not have permission (<gray>"
                        + CityPermissions.nodeFor("ride", tpl.id()) + "<red>) to drive this vehicle."));
            } else {
                player.sendMessage(MM.deserialize("<yellow>All seats in this vehicle are currently occupied."));
            }
        }
    }

    private boolean handleToolOnVehicle(
            Player player,
            ActiveVehicle vehicle,
            Garage garage,
            ItemStack held,
            VehicleItemManager.ItemKind kind
    ) {
        OwnedVehicle owned = vehicle.getOwnedVehicle();
        VehicleTemplate tpl = vehicle.getTemplate();

        switch (kind) {
            case JERRYCAN -> {
                if (owned.isLocked() && !CityPermissions.hasVehicleAccess(player, owned, garage, GaragePermission.REPAIR)) {
                    player.sendMessage(MM.deserialize("<red>🔒 Unlock the vehicle first before refueling."));
                    return true;
                }
                String canGrade = itemManager.getJerrycanFuelType(held);
                String reqGrade = tpl.stats().fuelTypeId();
                if (!reqGrade.equalsIgnoreCase(canGrade) && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>⛽ Wrong fuel grade! Vehicle requires <yellow>" + reqGrade
                            + "</yellow>, Jerrycan contains <gold>" + canGrade + "</gold>."));
                    return true;
                }
                double canLiters = itemManager.getJerrycanLiters(held);
                if (canLiters <= 0.05) {
                    player.sendMessage(MM.deserialize("<red>⛽ This Jerrycan is empty! Refill it with <yellow>/fuel fill</yellow>."));
                    return true;
                }
                double maxTank = owned.getEffectiveFuelTankLiters(tpl);
                double needed = Math.max(0.0, maxTank - owned.getCurrentFuel());
                if (needed <= 0.05) {
                    player.sendMessage(MM.deserialize("<green>⛽ Vehicle fuel tank is already 100% full!"));
                    return true;
                }
                double poured = Math.min(canLiters, Math.min(10.0, needed));
                owned.setCurrentFuel(owned.getCurrentFuel() + poured);
                vehicleManager.saveOwnedVehicle(owned);
                itemManager.updateJerrycanMeta(held, canGrade, canLiters - poured, itemManager.getJerrycanMaxLiters(held));
                player.getWorld().playSound(vehicle.getLocation(), Sound.ITEM_BUCKET_EMPTY, 1.0f, 1.1f);
                player.sendMessage(MM.deserialize(String.format(
                        "<green>⛽ Poured <gold>%.1fL</gold> into tank (Now: <yellow>%.1fL / %.1fL</yellow>).",
                        poured, owned.getCurrentFuel(), maxTank
                )));
                return true;
            }
            case PAINT_SPRAY_GUN, PAINT_BUCKET -> {
                if (!player.hasPermission(CityPermissions.PAINT) && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>You do not have permission (<gray>" + CityPermissions.PAINT + "<red>) to paint vehicles."));
                    return true;
                }
                if (!CityPermissions.hasVehicleAccess(player, owned, garage, GaragePermission.TUNE)
                        && !CityPermissions.hasVehicleAccess(player, owned, garage, GaragePermission.UPGRADE)) {
                    player.sendMessage(MM.deserialize("<red>🔒 You can only spray-paint vehicles you own or manage!"));
                    return true;
                }
                int newRgb = itemManager.getPaintRgb(held);
                vehicleManager.getRenderer().applyPaintColor(vehicle, newRgb);
                vehicleManager.saveOwnedVehicle(owned);
                String hex = String.format("#%06X", newRgb & 0xFFFFFF);
                Particle.DustOptions dust = new Particle.DustOptions(Color.fromRGB(newRgb & 0xFFFFFF), 1.6f);
                player.getWorld().spawnParticle(Particle.DUST, vehicle.getLocation().add(0, 0.9, 0), 30, 0.8, 0.4, 0.8, dust);
                player.getWorld().playSound(vehicle.getLocation(), Sound.ENTITY_BREEZE_SHOOT, 0.7f, 1.6f);
                player.sendMessage(MM.deserialize("<green>🎨 Sprayed bodywork with <color:" + hex + ">████ " + hex + "</color>!"));
                return true;
            }
            case REPAIR_KIT -> {
                if (owned.isLocked() && !CityPermissions.hasVehicleAccess(player, owned, garage, GaragePermission.REPAIR)) {
                    player.sendMessage(MM.deserialize("<red>🔒 Unlock the vehicle first before servicing the engine."));
                    return true;
                }
                owned.setCurrentHealth(tpl.stats().maxHealth());
                owned.setBroken(false);
                vehicle.setWaterStalled(false);
                vehicle.setEngineOnFire(false);
                vehicleManager.saveOwnedVehicle(owned);
                held.setAmount(held.getAmount() - 1);
                player.getWorld().playSound(vehicle.getLocation(), Sound.BLOCK_ANVIL_USE, 1.0f, 1.2f);
                player.sendMessage(MM.deserialize("<green>🔧 Repaired engine to 100% HP and cleared all mechanical faults!"));
                return true;
            }
            case FIRE_EXTINGUISHER -> {
                vehicle.setEngineOnFire(false);
                player.getWorld().spawnParticle(Particle.CLOUD, vehicle.getLocation().add(0, 0.8, 0), 35, 0.6, 0.4, 0.6, 0.05);
                player.getWorld().playSound(vehicle.getLocation(), Sound.BLOCK_FIRE_EXTINGUISH, 1.0f, 1.1f);
                player.sendMessage(MM.deserialize("<aqua>🧯 Extinguished engine fire!"));
                return true;
            }
            case WHEEL_CLAMP -> {
                if (!CityPermissions.isPolice(player)) {
                    player.sendMessage(MM.deserialize("<red>Only police officers can apply or remove wheel clamps."));
                    return true;
                }
                boolean nextClamp = !owned.isWheelClamped();
                vehicleManager.setWheelClamped(owned, nextClamp);
                player.getWorld().playSound(vehicle.getLocation(), Sound.BLOCK_IRON_TRAPDOOR_CLOSE, 1.0f, 0.7f);
                player.sendMessage(MM.deserialize(nextClamp
                        ? "<gold>🚓 Applied Police Wheel Clamp to vehicle!"
                        : "<green>🚓 Removed Police Wheel Clamp from vehicle."));
                return true;
            }
        }
        return false;
    }

    @EventHandler
    public void onDamageInteractionEntity(EntityDamageByEntityEvent event) {
        if (vehicleManager.getVehicleByEntity(event.getEntity()).isPresent()) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onEntityDismount(EntityDismountEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        Optional<ActiveVehicle> opt = vehicleManager.getVehicleForPassenger(player);
        if (opt.isEmpty()) return;

        ActiveVehicle vehicle = opt.get();
        int seatIdx = -1;
        for (Map.Entry<Integer, UUID> entry : vehicle.getSeatedPlayers().entrySet()) {
            if (entry.getValue().equals(player.getUniqueId())) {
                seatIdx = entry.getKey();
                break;
            }
        }

        // 1. Enforce prisoner seat locking
        if (seatIdx >= 0 && vehicle.isSeatLocked(seatIdx)) {
            event.setCancelled(true);
            player.sendMessage(MM.deserialize("<red>🔒 Your seat is locked from the outside!"));
            return;
        }

        // 2. Enforce exitWhileMoving = false (e.g. aircraft in motion)
        if (!vehicle.getTemplate().stats().exitWhileMoving() && Math.abs(vehicle.getCurrentSpeedKmh()) > 3.0) {
            event.setCancelled(true);
            player.sendActionBar(MM.deserialize("<red>⚠ Bring the vehicle to a stop before exiting!"));
            return;
        }

        VehicleLeaveEvent leaveEvent = new VehicleLeaveEvent(vehicle, player, Math.max(0, seatIdx));
        Bukkit.getPluginManager().callEvent(leaveEvent);
        if (leaveEvent.isCancelled()) {
            event.setCancelled(true);
            return;
        }

        vehicleManager.handlePassengerDismount(vehicle, player);
    }

    @EventHandler
    public void onEntitiesUnload(EntitiesUnloadEvent event) {
        Set<UUID> toUnload = new HashSet<>();
        for (Entity entity : event.getEntities()) {
            vehicleManager.getVehicleByEntity(entity).ifPresent(v -> toUnload.add(v.getVehicleUuid()));
        }
        if (toUnload.isEmpty()) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            for (UUID vehicleUuid : toUnload) {
                vehicleManager.unloadVehicleOnChunkUnload(vehicleUuid);
            }
        });
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        Chunk chunk = event.getChunk();
        Bukkit.getScheduler().runTask(plugin, () -> vehicleManager.spawnPersistentVehiclesInChunk(chunk));
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        vehicleManager.getVehicleForPassenger(player)
                .ifPresent(v -> vehicleManager.handlePassengerDismount(v, player));
    }

    private static String identifyZone(ActiveVehicle vehicle, UUID clickedUuid) {
        for (Map.Entry<String, UUID> entry : vehicle.getZoneHitboxUuids().entrySet()) {
            if (entry.getValue().equals(clickedUuid)) {
                return entry.getKey();
            }
        }
        return "chassis";
    }
}
