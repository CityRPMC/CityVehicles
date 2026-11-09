package com.cityvehicles.listener;

import com.cityvehicles.api.event.VehicleLeaveEvent;
import com.cityvehicles.api.event.VehicleLockStateChangeEvent;
import com.cityvehicles.gui.GuiManager;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.workshop.WorkshopManager;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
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
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.Optional;
import java.util.UUID;

/**
 * Handles all physical interactions with 3D vehicles:
 * <ul>
 *   <li>Zone hitbox raycasts (clicking Hood opens engine bay, clicking Trunk opens boot & cargo, clicking Doors mounts seat).</li>
 *   <li>Shift + Right-Click opens the Vehicle Dashboard GUI.</li>
 *   <li>Custom item interactions (Keyfob, Voucher, Jerrycan, MWOF Paint Spray Gun, Paint Bucket, Repair Kit, Fire Extinguisher, Wheel Clamp, Workshop Wrench).</li>
 *   <li>Prisoner seat lock enforcement on {@link EntityDismountEvent}.</li>
 * </ul>
 */
public class VehicleInteractionListener implements Listener {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    private final VehicleManager vehicleManager;
    private final VehicleItemManager itemManager;
    private final GuiManager guiManager;
    private final WorkshopManager workshopManager;

    public VehicleInteractionListener(
            VehicleManager vehicleManager,
            VehicleItemManager itemManager,
            GuiManager guiManager,
            WorkshopManager workshopManager
    ) {
        this.vehicleManager = vehicleManager;
        this.itemManager = itemManager;
        this.guiManager = guiManager;
        this.workshopManager = workshopManager;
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
            ActiveVehicle active = vehicleManager.getActiveVehicle(targetUuid).orElse(null);
            boolean nextLocked = !ov.isLocked();
            VehicleLockStateChangeEvent lockEvent = new VehicleLockStateChangeEvent(active, player, nextLocked);
            Bukkit.getPluginManager().callEvent(lockEvent);
            if (lockEvent.isCancelled()) return;

            ov.setLocked(nextLocked);
            Location soundLoc = active != null ? active.getLocation() : player.getLocation();
            player.getWorld().playSound(soundLoc, Sound.BLOCK_NOTE_BLOCK_BELL, 1.0f, nextLocked ? 0.85f : 1.45f);
            player.sendMessage(MM.deserialize(nextLocked
                    ? "<red>🔒 Remotely LOCKED <gold>" + ov.getCustomName()
                    : "<green>🔓 Remotely UNLOCKED <gold>" + ov.getCustomName()));
            return;
        }

        // 3. Vehicle Voucher redemption
        if (kind == VehicleItemManager.ItemKind.VOUCHER && (action == Action.RIGHT_CLICK_AIR || action == Action.RIGHT_CLICK_BLOCK)) {
            event.setCancelled(true);
            String tplId = itemManager.getVoucherTemplateId(held);
            Optional<VehicleTemplate> tplOpt = vehicleManager.getTemplate(tplId);
            if (tplOpt.isEmpty()) {
                player.sendMessage(MM.deserialize("<red>Unknown blueprint on voucher: " + tplId));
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
            player.sendMessage(MM.deserialize("<green>🎟 Redeemed voucher for <gold>" + tpl.displayName() + "</gold>! Use <yellow>/garage</yellow> to spawn it."));
            return;
        }

        // 4. Workshop Wrench interactions (Pos1 / Pos2 / Bone Tagging)
        if (kind == VehicleItemManager.ItemKind.WORKSHOP_WRENCH) {
            event.setCancelled(true);
            String mode = itemManager.getWrenchTagMode(held);
            if (player.isSneaking() && (action == Action.RIGHT_CLICK_AIR || action == Action.RIGHT_CLICK_BLOCK)) {
                String nextMode = workshopManager.cycleNextTagMode(mode);
                player.getInventory().setItemInMainHand(itemManager.createWorkshopWrench(nextMode));
                player.sendMessage(MM.deserialize("<aqua>🛠 Workshop Wrench mode: <yellow>" + nextMode));
                player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.3f);
                return;
            }
            if (event.getClickedBlock() != null) {
                Location bLoc = event.getClickedBlock().getLocation();
                if (action == Action.LEFT_CLICK_BLOCK) {
                    workshopManager.getOrCreateSession(player.getUniqueId()).setPos1(bLoc);
                    player.sendMessage(MM.deserialize(String.format("<green>✔ Workshop Pos1 set to (%d, %d, %d)", bLoc.getBlockX(), bLoc.getBlockY(), bLoc.getBlockZ())));
                } else if (action == Action.RIGHT_CLICK_BLOCK) {
                    if ("SCAN_BOUNDS".equals(mode)) {
                        workshopManager.getOrCreateSession(player.getUniqueId()).setPos2(bLoc);
                        player.sendMessage(MM.deserialize(String.format("<green>✔ Workshop Pos2 set to (%d, %d, %d). Run <yellow>/vworkshop scan</yellow>!", bLoc.getBlockX(), bLoc.getBlockY(), bLoc.getBlockZ())));
                    } else {
                        workshopManager.tagBlock(player.getUniqueId(), bLoc, mode);
                        player.sendMessage(MM.deserialize(String.format("<aqua>✔ Tagged block (%d, %d, %d) as bone <yellow>%s", bLoc.getBlockX(), bLoc.getBlockY(), bLoc.getBlockZ(), mode)));
                    }
                }
            }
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

        // Showroom dealership purchase interaction
        if (vehicle.isShowroomDisplay()) {
            OwnedVehicle bought = new OwnedVehicle(UUID.randomUUID(), vehicle.getTemplate().id(), player.getUniqueId());
            bought.setCustomName(vehicle.getTemplate().displayName());
            bought.setPaintRgb(owned.getPaintRgb());
            vehicleManager.registerOwnedVehicle(bought);
            player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.2f);
            player.sendMessage(MM.deserialize("<green>✔ Purchased showroom vehicle <gold>" + vehicle.getTemplate().displayName() + "</gold>! Check <yellow>/garage</yellow>."));
            return;
        }

        // Check if player is holding a specialized automotive tool
        ItemStack held = player.getInventory().getItemInMainHand();
        VehicleItemManager.ItemKind kind = itemManager.getItemKind(held);
        if (kind != null && handleToolOnVehicle(player, vehicle, held, kind)) {
            return;
        }

        // Shift + Right-Click opens the Vehicle Dashboard GUI
        if (player.isSneaking()) {
            if (owned.isLocked() && owned.getOwnerUuid() != null && !owned.getOwnerUuid().equals(player.getUniqueId())
                    && !player.hasPermission("cityvehicles.admin")) {
                player.sendMessage(MM.deserialize("<red>🔒 This vehicle is locked."));
                return;
            }
            guiManager.openVehicleDashboard(player, vehicle);
            return;
        }

        // Check which specific zone hitbox was clicked (hood, trunk, or door/chassis)
        String clickedZone = identifyZone(vehicle, clicked.getUniqueId());
        if ("hood".equals(clickedZone)) {
            boolean nextHood = !vehicle.isHoodOpen();
            vehicle.setHoodOpen(nextHood);
            vehicle.playAnimation(nextHood ? "openingengine" : "closingengine");
            vehicleManager.getRenderer().updateTransforms(vehicle, 0.05);
            player.getWorld().playSound(vehicle.getLocation(), Sound.BLOCK_IRON_TRAPDOOR_OPEN, 0.8f, nextHood ? 0.9f : 1.2f);
            player.sendMessage(MM.deserialize(nextHood
                    ? "<yellow>🔧 Opened Engine Hood. Right-click with a <green>Repair Kit</green> to service the engine."
                    : "<gray>🔧 Closed Engine Hood."));
            return;
        }

        if ("trunk".equals(clickedZone)) {
            if (owned.isLocked() && owned.getOwnerUuid() != null && !owned.getOwnerUuid().equals(player.getUniqueId())) {
                player.sendMessage(MM.deserialize("<red>🔒 Vehicle trunk is locked."));
                return;
            }
            vehicle.setTrunkOpen(true);
            vehicle.playAnimation("openingboot");
            vehicleManager.getRenderer().updateTransforms(vehicle, 0.05);
            player.getWorld().playSound(vehicle.getLocation(), Sound.BLOCK_CHEST_OPEN, 0.8f, 1.1f);
            player.openInventory(vehicle.getTrunkInventory());
            return;
        }

        // Default: Mount seat if unlocked
        if (owned.isLocked() && owned.getOwnerUuid() != null && !owned.getOwnerUuid().equals(player.getUniqueId())
                && !player.hasPermission("cityvehicles.admin")) {
            player.sendMessage(MM.deserialize("<red>🔒 This vehicle is locked! Use your Keyfob to unlock."));
            player.playSound(vehicle.getLocation(), Sound.BLOCK_IRON_DOOR_CLOSE, 0.8f, 0.7f);
            return;
        }
        vehicleManager.seatInNextAvailableSeat(vehicle, player);
    }

    private boolean handleToolOnVehicle(Player player, ActiveVehicle vehicle, ItemStack held, VehicleItemManager.ItemKind kind) {
        OwnedVehicle owned = vehicle.getOwnedVehicle();
        VehicleTemplate tpl = vehicle.getTemplate();

        switch (kind) {
            case JERRYCAN -> {
                double canLiters = itemManager.getJerrycanLiters(held);
                if (canLiters <= 0.05) {
                    player.sendMessage(MM.deserialize("<red>⛽ This Jerrycan is empty! Refill it at a Gas Station or with <yellow>/fuel fill</yellow>."));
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
                itemManager.updateJerrycanMeta(held, itemManager.getJerrycanFuelType(held), canLiters - poured, itemManager.getJerrycanMaxLiters(held));
                player.getWorld().playSound(vehicle.getLocation(), Sound.ITEM_BUCKET_EMPTY, 1.0f, 1.1f);
                player.sendMessage(MM.deserialize(String.format("<green>⛽ Poured <gold>%.1fL</gold> into tank (Now: <yellow>%.1fL / %.1fL</yellow>).", poured, owned.getCurrentFuel(), maxTank)));
                return true;
            }
            case PAINT_SPRAY_GUN, PAINT_BUCKET -> {
                int newRgb = itemManager.getPaintRgb(held);
                vehicleManager.getRenderer().applyPaintColor(vehicle, newRgb);
                vehicleManager.saveOwnedVehicle(owned);
                String hex = String.format("#%06X", newRgb & 0xFFFFFF);
                Particle.DustOptions dust = new Particle.DustOptions(Color.fromRGB(newRgb & 0xFFFFFF), 1.6f);
                player.getWorld().spawnParticle(Particle.DUST, vehicle.getLocation().add(0, 0.9, 0), 30, 0.8, 0.4, 0.8, dust);
                player.getWorld().playSound(vehicle.getLocation(), Sound.ENTITY_BREEZE_SHOOT, 0.7f, 1.6f);
                player.sendMessage(MM.deserialize("<green>🎨 Sprayed vehicle bodywork with <color:" + hex + ">████ " + hex + "</color>!"));
                return true;
            }
            case REPAIR_KIT -> {
                owned.setCurrentHealth(tpl.stats().maxHealth());
                owned.setBroken(false);
                vehicle.setWaterStalled(false);
                vehicle.setEngineOnFire(false);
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
                boolean nextClamp = !owned.isWheelClamped();
                vehicleManager.setWheelClamped(owned, nextClamp);
                player.getWorld().playSound(vehicle.getLocation(), Sound.BLOCK_IRON_TRAPDOOR_CLOSE, 1.0f, 0.7f);
                player.sendMessage(MM.deserialize(nextClamp
                        ? "<gold>🚓 Applied Police Wheel Clamp to vehicle!"
                        : "<green>🚓 Removed Police Wheel Clamp from vehicle."));
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    @EventHandler
    public void onDamageInteractionEntity(EntityDamageByEntityEvent event) {
        Optional<ActiveVehicle> opt = vehicleManager.getVehicleByEntity(event.getEntity());
        if (opt.isEmpty()) return;
        // Prevent vanilla entity damage on our transient Interaction/ArmorStand entities
        event.setCancelled(true);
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

        // Enforce CityCrime / CityPolice prisoner seat locking!
        if (seatIdx >= 0 && vehicle.isSeatLocked(seatIdx)) {
            event.setCancelled(true);
            player.sendMessage(MM.deserialize("<red>🔒 Your seat is locked from the outside!"));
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

    /**
     * Vehicle entities are non-persistent, so the server deletes them when their chunk unloads.
     * Store the vehicle back in its garage instead of leaving an invisible "ghost" registered.
     */
    @EventHandler
    public void onEntitiesUnload(EntitiesUnloadEvent event) {
        Set<UUID> toDespawn = new HashSet<>();
        for (Entity entity : event.getEntities()) {
            vehicleManager.getVehicleByEntity(entity).ifPresent(v -> toDespawn.add(v.getVehicleUuid()));
        }
        if (toDespawn.isEmpty()) return;
        Bukkit.getScheduler().runTask(JavaPlugin.getProvidingPlugin(VehicleInteractionListener.class), () -> {
            for (UUID vehicleUuid : toDespawn) {
                vehicleManager.despawnVehicle(vehicleUuid);
            }
        });
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        vehicleManager.getVehicleForPassenger(player)
                .ifPresent(v -> vehicleManager.handlePassengerDismount(v, player));
    }

    private String identifyZone(ActiveVehicle vehicle, UUID clickedUuid) {
        for (Map.Entry<String, UUID> entry : vehicle.getZoneHitboxUuids().entrySet()) {
            if (entry.getValue().equals(clickedUuid)) {
                return entry.getKey();
            }
        }
        return "chassis";
    }
}
