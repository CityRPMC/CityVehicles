package com.cityvehicles.listener;

import com.cityvehicles.transfer.TransferManager;
import com.cityvehicles.showroom.ShowroomListingManager;
import com.cityvehicles.api.event.VehicleLeaveEvent;
import com.cityvehicles.api.event.VehicleLockStateChangeEvent;
import com.cityvehicles.api.transit.TransitBoardEvent;
import com.cityvehicles.command.CityCommands;
import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.enforcement.TicketManager;
import com.cityvehicles.fuel.FuelPumpManager;
import com.cityvehicles.gui.GuiManager;
import com.cityvehicles.integration.WorldGuardBridge;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VipFxWrap;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.showroom.GarageBayManager;
import com.cityvehicles.traffic.AmbientTrafficManager;
import com.cityvehicles.traffic.RoadGraph;
import com.cityvehicles.traffic.RoadNode;
import com.cityvehicles.transit.TransitRouteManager;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.render.VehicleRenderer;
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
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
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
    private TransitRouteManager transitRouteManager;
    private AmbientTrafficManager trafficManager;
    private GarageBayManager garageBayManager;
    private FuelPumpManager fuelPumpManager;
    private com.cityvehicles.fuel.EvChargerManager evChargerManager;
    private com.cityvehicles.integration.MinetorioBridge minetorioBridge;
    private WorldGuardBridge worldGuardBridge;

    public void setFuelInfrastructure(com.cityvehicles.fuel.EvChargerManager evChargerManager, com.cityvehicles.integration.MinetorioBridge minetorioBridge) {
        this.evChargerManager = evChargerManager;
        this.minetorioBridge = minetorioBridge;
    }
    private com.cityvehicles.repair.RepairManager repairManager;
    private TicketManager ticketManager;
    private TransferManager transferManager;
    private ShowroomListingManager showroomListingManager;
    private com.cityvehicles.enforcement.EnforcementManager enforcementManager;
    private com.cityvehicles.audit.AuditLog auditLog;
    private MessageService messageService;
    private java.util.function.Consumer<UUID> quitCleanupHook;

    public void setRepairManager(com.cityvehicles.repair.RepairManager repairManager) {
        this.repairManager = repairManager;
    }

    public void setEcosystem(TicketManager ticketManager, TransferManager transferManager) {
        this.ticketManager = ticketManager;
        this.transferManager = transferManager;
    }

    public void setEnforcement(com.cityvehicles.enforcement.EnforcementManager enforcementManager, com.cityvehicles.audit.AuditLog auditLog) {
        this.enforcementManager = enforcementManager;
        this.auditLog = auditLog;
    }

    public void setShowroomListingManager(ShowroomListingManager showroomListingManager) {
        this.showroomListingManager = showroomListingManager;
    }

    public void setMessageService(MessageService messageService) {
        this.messageService = messageService;
    }

    public void setQuitCleanupHook(java.util.function.Consumer<UUID> quitCleanupHook) {
        this.quitCleanupHook = quitCleanupHook;
    }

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

    public void setTransitAndTraffic(TransitRouteManager transitRouteManager, AmbientTrafficManager trafficManager) {
        this.transitRouteManager = transitRouteManager;
        this.trafficManager = trafficManager;
    }

    public void setExtras(GarageBayManager garageBayManager, FuelPumpManager fuelPumpManager, WorldGuardBridge worldGuardBridge) {
        this.garageBayManager = garageBayManager;
        this.fuelPumpManager = fuelPumpManager;
        this.worldGuardBridge = worldGuardBridge;
    }

    @EventHandler
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        Player player = event.getPlayer();

        // Physical gas station fuel pump & EV charger head interaction (0 tick cost, event-driven)
        if (event.getAction() == Action.RIGHT_CLICK_BLOCK && event.getClickedBlock() != null) {
            if (fuelPumpManager != null && fuelPumpManager.handlePumpInteract(player, event.getClickedBlock(), vehicleManager, itemManager, economy, plugin.getConfig())) {
                event.setCancelled(true);
                return;
            }
            if (evChargerManager != null && evChargerManager.handleChargerInteract(player, event.getClickedBlock(), plugin.getConfig())) {
                event.setCancelled(true);
                return;
            }
        }

        ItemStack held = player.getInventory().getItemInMainHand();
        Action action = event.getAction();
        VehicleItemManager.ItemKind kind = itemManager.getItemKind(held);

        if (kind == null) {
            if (action == Action.RIGHT_CLICK_AIR || action == Action.RIGHT_CLICK_BLOCK
                    || action == Action.LEFT_CLICK_AIR || action == Action.LEFT_CLICK_BLOCK) {
                String legacyTplId = itemManager.resolveLegacyVehiclesPlusVoucher(held);
                if (legacyTplId != null) {
                    Optional<VehicleTemplate> tplOpt = vehicleManager.getTemplate(legacyTplId);
                    if (tplOpt.isPresent()) {
                        event.setCancelled(true);
                        VehicleTemplate tpl = tplOpt.get();
                        int remaining = held.getAmount() - 1;
                        held.setAmount(remaining);
                        if (remaining <= 0) {
                            player.getInventory().setItemInMainHand(null);
                        }
                        ItemStack unredeemedKey = itemManager.createVehicleKey(tpl, null, tpl.displayName());
                        VehicleItemManager.giveItemOrDrop(player, unredeemedKey);
                        player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.9f, 1.25f);
                        player.sendMessage(MM.deserialize(
                                "<#82f094>Converted legacy VehiclesPlus voucher into an unredeemed Smart Key for <white><name></white>.</#82f094> "
                                        + "<gray>Right-click the ground to claim and spawn it.</gray>",
                                Placeholder.unparsed("name", tpl.displayName())));
                        return;
                    }
                }
            }
            if (action == Action.RIGHT_CLICK_AIR || action == Action.RIGHT_CLICK_BLOCK) {
                VehicleItemManager.LegacyFuelSpec legacyFuel = itemManager.resolveLegacyVehiclesPlusFuel(held);
                if (legacyFuel != null) {
                    event.setCancelled(true);
                    int remaining = held.getAmount() - 1;
                    held.setAmount(remaining);
                    if (remaining <= 0) {
                        player.getInventory().setItemInMainHand(null);
                    }
                    double maxCap = Math.max(25.0, legacyFuel.liters());
                    ItemStack jerrycan = itemManager.createJerrycan(legacyFuel.fuelType(), legacyFuel.liters(), maxCap);
                    VehicleItemManager.giveItemOrDrop(player, jerrycan);
                    player.playSound(player.getLocation(), Sound.ITEM_BOTTLE_FILL, 0.9f, 1.15f);
                    player.sendMessage(MM.deserialize(String.format(java.util.Locale.ROOT,
                            "<#82f094>Converted legacy fuel can into a CityVehicles Jerrycan (%.1fL %s).</#82f094>",
                            legacyFuel.liters(), legacyFuel.fuelType())));
                    return;
                }
            }
            return;
        }

        // 0. Admin Road Wand (Phase 5 street lane authoring)
        if (kind == VehicleItemManager.ItemKind.ROAD_WAND && trafficManager != null && CityPermissions.isAdmin(player)) {
            event.setCancelled(true);
            handleRoadWandClick(player, event);
            return;
        }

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

        // 2. Unified Smart Vehicle Key (also handles legacy KEYFOB items seamlessly!)
        if (kind == VehicleItemManager.ItemKind.VEHICLE_KEY || kind == VehicleItemManager.ItemKind.KEYFOB) {
            if (action == Action.LEFT_CLICK_AIR || action == Action.LEFT_CLICK_BLOCK) {
                event.setCancelled(true);
                handleSmartKeyLeftClick(player, held);
                return;
            }
            if (action == Action.RIGHT_CLICK_AIR || action == Action.RIGHT_CLICK_BLOCK) {
                event.setCancelled(true);
                handleVehicleKeyUse(player, held, event);
                return;
            }
        }

        // 3. Legacy Vehicle Voucher -> convert to unified unredeemed Smart Key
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
            held.setAmount(held.getAmount() - 1);
            ItemStack unredeemedKey = itemManager.createVehicleKey(tpl, null, tpl.displayName());
            VehicleItemManager.giveItemOrDrop(player, unredeemedKey);
            player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.9f, 1.25f);
            player.sendMessage(MM.deserialize(
                    "<#82f094>Converted legacy voucher into an unredeemed Smart Key for <white><name></white>.</#82f094> "
                            + "<gray>Right-click the ground to claim & spawn it, or sell it in a CityCorp ChestShop.</gray>",
                    Placeholder.unparsed("name", tpl.displayName())));
            return;
        }

        // (Unified Smart Key handler moved above)
    }

    private void handleSmartKeyLeftClick(Player player, ItemStack held) {
        UUID boundUuid = itemManager.getKeyfobVehicleUuid(held);
        if (boundUuid == null) {
            player.sendMessage(MM.deserialize("<yellow>Right-Click the ground with this unredeemed key to claim & spawn your vehicle."));
            return;
        }
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(boundUuid).orElse(null);
        if (ov == null) {
            player.sendMessage(MM.deserialize("<red>The vehicle bound to this key no longer exists."));
            return;
        }
        if (itemManager.getKeyGeneration(held) != ov.getKeyGeneration()) {
            MessageService.sendOrFallback(messageService, player, "key-invalidated", Map.of(),
                    "<red>🔒 This key has been invalidated (vehicle was re-keyed or transferred).");
            return;
        }
        if (player.isSneaking()) {
            if (!player.getUniqueId().equals(ov.getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
                player.sendMessage(MM.deserialize("<red>Only the vehicle owner can manage access & sharing."));
                return;
            }
            guiManager.openSharedDriversMenu(player, ov);
            return;
        }
        // Ping / locate vehicle
        ActiveVehicle active = vehicleManager.getActiveVehicle(boundUuid).orElse(null);
        String name = ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId();
        if (active == null) {
            player.sendMessage(MM.deserialize("<aqua>🏠 <gold><name></gold> is stored in garage <white><g></white>. Right-Click to summon!",
                    Placeholder.unparsed("name", name),
                    Placeholder.unparsed("g", ov.getGarageName() != null ? ov.getGarageName() : "personal")));
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.7f, 1.1f);
            return;
        }
        Location vl = active.getLocation();
        if (vl.getWorld() == player.getWorld()) {
            String dirDist = CityCommands.formatDirectionAndDistance(player.getX(), player.getZ(), vl.getX(), vl.getZ());
            player.sendMessage(MM.deserialize("<aqua>📡 Ping: <gold><name></gold> is <yellow><dd></yellow> <gray>(%.0f, %.0f, %.0f)".formatted(vl.getX(), vl.getY(), vl.getZ()),
                    Placeholder.unparsed("name", name), Placeholder.unparsed("dd", dirDist)));
            for (double dy = 1.6; dy <= 5.6; dy += 0.8) {
                vl.getWorld().spawnParticle(Particle.END_ROD, vl.getX(), vl.getY() + dy, vl.getZ(), 2, 0.15, 0.1, 0.15, 0.01);
            }
            vl.getWorld().playSound(vl, Sound.BLOCK_NOTE_BLOCK_BELL, 1.0f, 1.8f);
        } else {
            String wName = vl.getWorld() != null ? vl.getWorld().getName() : "unknown";
            player.sendMessage(MM.deserialize("<aqua>📡 Ping: <gold><name></gold> is in world <white><w></white> (%.0f, %.0f, %.0f)".formatted(vl.getX(), vl.getY(), vl.getZ()),
                    Placeholder.unparsed("name", name), Placeholder.unparsed("w", wName)));
        }
        player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.6f, 1.8f);
    }

    private void handleVehicleKeyUse(Player player, ItemStack held, PlayerInteractEvent event) {
        UUID boundUuid = itemManager.getKeyfobVehicleUuid(held);
        if (boundUuid == null) {
            // Unredeemed key: require block click to claim & spawn cleanly
            if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null) {
                player.sendMessage(MM.deserialize("<yellow>Right-Click the ground with this key to claim & spawn your vehicle!"));
                return;
            }
            String tplId = itemManager.getVoucherTemplateId(held);
            VehicleTemplate tpl = vehicleManager.getTemplate(tplId).orElse(null);
            if (tpl == null) {
                player.sendMessage(MM.deserialize("<red>Unknown vehicle blueprint on key: <white>" + tplId));
                return;
            }
            Location spawnLoc = event.getClickedBlock().getLocation().add(0.5, 1.0, 0.5);
            if (worldGuardBridge != null && !worldGuardBridge.isVehicleAllowed(spawnLoc)) {
                player.sendMessage(MM.deserialize("<red>Vehicles are disabled in this region."));
                return;
            }
            if (!CityPermissions.canSpawnVehicle(player, tpl)) {
                player.sendMessage(MM.deserialize("<red>🔒 You lack permission (<gray>"
                        + (tpl.requiredRoleGroup() != null ? CityPermissions.roleNodeFor("spawn", tpl.requiredRoleGroup()) : CityPermissions.nodeFor("spawn", tpl.id()))
                        + "<red>) to spawn this vehicle."));
                return;
            }
            int garageLimit = CityPermissions.resolveGarageVehicleLimit(player, plugin.getConfig().getInt("limits.default-garage-vehicles", 10));
            long ownedCount = vehicleManager.countOwnedVehicles(player.getUniqueId());
            if (ownedCount >= garageLimit) {
                player.sendMessage(MM.deserialize("<red>Your garage is full (<yellow>" + ownedCount + "/" + garageLimit + "</yellow>)."));
                return;
            }
            OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), tpl.id(), player.getUniqueId());
            ov.setCustomName(tpl.displayName());
            ov.setCurrentFuel(tpl.stats().baseFuelTankLiters());
            ov.setCurrentHealth(tpl.stats().maxHealth());
            vehicleManager.registerOwnedVehicle(ov);

            spawnLoc.setYaw(player.getLocation().getYaw());
            boolean spawned = vehicleManager.spawnVehicle(ov, spawnLoc, player).isPresent();

            if (held.getAmount() > 1) {
                held.setAmount(held.getAmount() - 1);
                ItemStack boundKey = itemManager.createVehicleKey(tpl, ov.getVehicleUuid(), ov.getCustomName(), ov.getKeyGeneration());
                VehicleItemManager.giveItemOrDrop(player, boundKey);
            } else {
                itemManager.bindVehicleKey(held, tpl.id(), ov.getVehicleUuid(), ov.getCustomName(), ov.getKeyGeneration());
            }
            if (spawned) {
                player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.9f, 1.3f);
                MessageService.sendOrFallback(messageService, player, "key-claimed-and-spawned",
                        Map.of("name", tpl.displayName()),
                        "<green>🔑 Claimed & spawned <gold>%name%</gold>! Key is now bound.");
            } else {
                player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.9f, 0.8f);
                MessageService.sendOrFallback(messageService, player, "key-spawn-failed",
                        Map.of("name", tpl.displayName()),
                        "<red>🔑 Claimed <gold>%name%</gold> into your Garage, but could not spawn it right now (active limit or blocked region).");
            }
            return;
        }

        // Bound key: spawn if stored, otherwise lock/unlock within 16 blocks
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(boundUuid).orElse(null);
        if (ov == null) {
            player.sendMessage(MM.deserialize("<red>The vehicle bound to this key no longer exists."));
            return;
        }
        Garage g = vehicleManager.getGarage(ov.getGarageName()).orElse(null);
        if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.RIDE)
                && !(CityPermissions.isKeysGrantDriving() && itemManager.getKeyGeneration(held) == ov.getKeyGeneration())) {
            player.sendMessage(MM.deserialize("<red>You do not have permission to use this vehicle's key."));
            return;
        }
        if (itemManager.getKeyGeneration(held) != ov.getKeyGeneration()) {
            player.sendMessage(MM.deserialize("<red>🔒 This key has been invalidated (vehicle was rekeyed or transferred)."));
            return;
        }
        ActiveVehicle active = vehicleManager.getActiveVehicle(boundUuid).orElse(null);
        if (active == null) {
            Location spawnLoc = (event.getAction() == Action.RIGHT_CLICK_BLOCK && event.getClickedBlock() != null)
                    ? event.getClickedBlock().getLocation().add(0.5, 1.0, 0.5)
                    : player.getLocation();
            spawnLoc.setYaw(player.getLocation().getYaw());
            if (vehicleManager.spawnVehicle(ov, spawnLoc, player).isPresent()) {
                player.playSound(spawnLoc, Sound.BLOCK_NOTE_BLOCK_CHIME, 1.0f, 1.35f);
                player.sendMessage(MM.deserialize("<green>🔑 Summoned <gold><name></gold>!",
                        Placeholder.unparsed("name", ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId())));
            } else {
                player.sendMessage(MM.deserialize("<red>Could not spawn vehicle (impounded or blocked)."));
            }
            return;
        }
        if (active.getLocation().getWorld() != player.getWorld()) {
            Location vl = active.getLocation();
            String worldName = vl.getWorld() != null ? vl.getWorld().getName() : "unknown";
            player.sendMessage(MM.deserialize(String.format(
                    "<yellow>Your vehicle is in another world: <white>%s (%.0f, %.0f, %.0f)</white>.",
                    worldName, vl.getX(), vl.getY(), vl.getZ())));
            return;
        }
        if (active.getLocation().distanceSquared(player.getLocation()) > 32.0 * 32.0) {
            Location vl = active.getLocation();
            Location pl = player.getLocation();
            String dirDist = CityCommands.formatDirectionAndDistance(pl.getX(), pl.getZ(), vl.getX(), vl.getZ());
            player.sendMessage(MM.deserialize(String.format(
                    "<yellow>Move within 32 blocks to lock/unlock (<aqua>%s</aqua> at <white>%.0f, %.0f, %.0f</white>).",
                    dirDist, vl.getX(), vl.getY(), vl.getZ())));
            return;
        }
        boolean nextLocked = !ov.isLocked();
        VehicleLockStateChangeEvent lockEvent = new VehicleLockStateChangeEvent(active, player, nextLocked);
        Bukkit.getPluginManager().callEvent(lockEvent);
        if (lockEvent.isCancelled()) return;
        ov.setLocked(nextLocked);
        vehicleManager.saveOwnedVehicle(ov);
        // Subtle visual headlight chirp confirmation
        if (active.getLocation().getWorld() != null) {
            Location flashLoc = active.getLocation().clone().add(0, 1.2, 0);
            active.getLocation().getWorld().spawnParticle(
                    nextLocked ? Particle.SMOKE : Particle.HAPPY_VILLAGER, flashLoc, 6, 0.6, 0.2, 0.6, 0.02);
        }
        player.getWorld().playSound(active.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 1.0f, nextLocked ? 0.85f : 1.45f);
        String vName = ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId();
        MessageService.sendOrFallback(messageService, player, nextLocked ? "key-locked" : "key-unlocked",
                Map.of("name", vName),
                nextLocked ? "<red>🔒 Locked <gold>%name%</gold>."
                        : "<green>🔓 Unlocked <gold>%name%</gold> <gray>(passengers allowed, owner/shared drive).</gray>");
    }

    private void handleRoadWandClick(Player player, PlayerInteractEvent event) {
        Action action = event.getAction();
        RoadGraph graph = trafficManager.getRoadGraph();
        if (event.getClickedBlock() == null) return;
        Location loc = event.getClickedBlock().getLocation().add(0.5, 1.0, 0.5);
        String worldName = loc.getWorld().getName();

        if (action == Action.LEFT_CLICK_BLOCK) {
            String prevId = trafficManager.getSelectedNode(player.getUniqueId());
            String newId = graph.nextAutoId();
            RoadNode node = new RoadNode(newId, worldName, loc.getX(), loc.getY(), loc.getZ(), 38.0, false, new java.util.ArrayList<>());
            graph.putNode(node);
            if (prevId != null && graph.connect(prevId, newId)) {
                player.sendMessage(MM.deserialize("<green>🛣 Added road node <yellow>" + newId + "</yellow> (connected from <aqua>" + prevId + "</aqua>)."));
            } else {
                player.sendMessage(MM.deserialize("<green>🛣 Added road node <yellow>" + newId + "</yellow>."));
            }
            trafficManager.setSelectedNode(player.getUniqueId(), newId);
            trafficManager.save();
            player.playSound(loc, Sound.BLOCK_NOTE_BLOCK_HAT, 0.8f, 1.4f);
        } else if (action == Action.RIGHT_CLICK_BLOCK) {
            RoadNode nearest = graph.findNearestNode(worldName, loc.getX(), loc.getY(), loc.getZ(), 6.0).orElse(null);
            if (nearest == null) {
                player.sendMessage(MM.deserialize("<yellow>No road node within 6 blocks."));
                return;
            }
            if (player.isSneaking()) {
                boolean isStop = graph.toggleStop(nearest.id());
                trafficManager.save();
                player.sendMessage(MM.deserialize("<gold>🛣 Node <yellow>" + nearest.id() + "</yellow> STOP = "
                        + (isStop ? "<red>ON" : "<green>OFF")));
            } else {
                trafficManager.setSelectedNode(player.getUniqueId(), nearest.id());
                player.sendMessage(MM.deserialize("<aqua>🛣 Selected road node <yellow>" + nearest.id() + "</yellow>."));
            }
            player.playSound(loc, Sound.UI_BUTTON_CLICK, 0.8f, 1.2f);
        }
    }

    @EventHandler
    public void onInteractVehicleEntity(PlayerInteractEntityEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        Entity clicked = event.getRightClicked();
        Player player = event.getPlayer();

        // Quick Share / Unshare Driver by Shift+Right-Clicking another player while holding a bound Smart Key
        if (clicked instanceof Player targetPlayer && player.isSneaking() && !targetPlayer.getUniqueId().equals(player.getUniqueId())) {
            ItemStack mainHand = player.getInventory().getItemInMainHand();
            VehicleItemManager.ItemKind handKind = itemManager.getItemKind(mainHand);
            if (handKind == VehicleItemManager.ItemKind.VEHICLE_KEY || handKind == VehicleItemManager.ItemKind.KEYFOB) {
                UUID boundUuid = itemManager.getKeyfobVehicleUuid(mainHand);
                if (boundUuid != null) {
                    event.setCancelled(true);
                    OwnedVehicle keyOv = vehicleManager.getOwnedVehicle(boundUuid).orElse(null);
                    if (keyOv == null) {
                        player.sendMessage(MM.deserialize("<red>The vehicle bound to this key no longer exists."));
                        return;
                    }
                    if (!player.getUniqueId().equals(keyOv.getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
                        player.sendMessage(MM.deserialize("<red>Only the vehicle owner can share/unshare drivers."));
                        return;
                    }
                    if (itemManager.getKeyGeneration(mainHand) != keyOv.getKeyGeneration()) {
                        MessageService.sendOrFallback(messageService, player, "key-invalidated", Map.of(),
                                "<red>🔒 This key has been invalidated (vehicle was re-keyed or transferred).");
                        return;
                    }
                    String vName = keyOv.getCustomName() != null ? keyOv.getCustomName() : keyOv.getTemplateId();
                    boolean wasShared = keyOv.isSharedDriver(targetPlayer.getUniqueId());
                    if (wasShared) {
                        keyOv.removeSharedDriver(targetPlayer.getUniqueId());
                        vehicleManager.saveOwnedVehicle(keyOv);
                        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 0.8f);
                        MessageService.sendOrFallback(messageService, player, "key-shared-removed",
                                Map.of("name", vName, "player", targetPlayer.getName()),
                                "<yellow>✖ Removed <white>%player%</white> from shared drivers on <gold>%name%</gold>.");
                        targetPlayer.sendMessage(MM.deserialize("<yellow>Your shared access to <gold><v></gold> was removed by <white><o></white>.",
                                Placeholder.unparsed("v", vName), Placeholder.unparsed("o", player.getName())));
                    } else {
                        keyOv.addSharedDriver(targetPlayer.getUniqueId());
                        vehicleManager.saveOwnedVehicle(keyOv);
                        player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.35f);
                        MessageService.sendOrFallback(messageService, player, "key-shared-added",
                                Map.of("name", vName, "player", targetPlayer.getName()),
                                "<green>✔ Shared <gold>%name%</gold> with <white>%player%</white> via Smart Key.");
                        targetPlayer.sendMessage(MM.deserialize("<green>🔑 <white><o></white> shared their vehicle <gold><v></gold> with you!",
                                Placeholder.unparsed("o", player.getName()), Placeholder.unparsed("v", vName)));
                    }
                    return;
                }
            }
        }

        // 0. Clickable floating [FOR SALE] signboard above showroom vehicles
        if (showroomListingManager != null) {
            var signVehicleOpt = showroomListingManager.getVehicleForSignEntity(clicked.getUniqueId());
            if (signVehicleOpt.isPresent()) {
                event.setCancelled(true);
                showroomListingManager.handleListingInteract(player, signVehicleOpt.get(), plugin.getConfig());
                return;
            }
        }

        Optional<ActiveVehicle> opt = vehicleManager.getVehicleByEntity(clicked);
        if (opt.isEmpty()) return;

        event.setCancelled(true);
        ActiveVehicle vehicle = opt.get();
        OwnedVehicle owned = vehicle.getOwnedVehicle();
        VehicleTemplate tpl = vehicle.getTemplate();
        Garage garage = vehicleManager.getGarage(owned.getGarageName()).orElse(null);

        // 1. Showroom display interaction (Player For-Sale listing OR Admin Showroom stand)
        if (vehicle.isShowroomDisplay()) {
            if (showroomListingManager != null && showroomListingManager.isListed(vehicle.getVehicleUuid())) {
                showroomListingManager.handleListingInteract(player, vehicle.getVehicleUuid(), plugin.getConfig());
                return;
            }
            if (!plugin.getConfig().getBoolean("dealership.gui-buying-enabled", false)) {
                OwnedVehicle demo = new OwnedVehicle(UUID.randomUUID(), tpl.id(), player.getUniqueId());
                demo.setCustomName("Test Drive " + tpl.displayName());
                demo.setCurrentFuel(tpl.stats().baseFuelTankLiters());
                demo.setCurrentHealth(tpl.stats().maxHealth());
                ActiveVehicle spawned = vehicleManager.spawnTransientVehicle(demo, tpl, player.getLocation());
                spawned.configureTestDrive(player.getUniqueId(), 60_000L);
                spawned.setTestDriveOrigin(player.getLocation());
                vehicleManager.seatPassenger(spawned, player, 0, false);
                player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.9f, 1.25f);
                player.sendMessage(MM.deserialize("<light_purple>🏁 Started a <white>60s free test drive</white> of <gold><name></gold>!",
                        Placeholder.unparsed("name", tpl.displayName())));
                return;
            }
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

        // 1b. Autonomous Transit Shuttle — passenger boarding with CityTravel fares & low-TPS instant fallback
        if (vehicle.isAutonomousTransit()) {
            if (transitRouteManager != null) {
                transitRouteManager.boardShuttle(player, vehicle);
            } else if (vehicleManager.seatAsPassengerOnly(vehicle, player)) {
                player.sendMessage(MM.deserialize("<aqua>🚊 Boarded <gold><name></gold>. Press Shift to exit.",
                        Placeholder.unparsed("name", tpl.displayName())));
            } else {
                player.sendMessage(MM.deserialize("<yellow>This shuttle is currently full."));
            }
            return;
        }

        // 1c. Ambient NPC Traffic — non-stealable; boarding gated by traffic.allow-player-boarding (default false)
        if (vehicle.isAmbientTraffic()) {
            if (trafficManager == null || !trafficManager.isPlayerBoardingAllowed()) {
                MessageService.sendOrFallback(messageService, player, "traffic-boarding-disabled",
                        Map.of(), "<gray>Ambient city traffic vehicle.");
                return;
            }
            if (AmbientTrafficManager.isRideableAmbient(tpl)) {
                if (vehicleManager.seatAsPassengerOnly(vehicle, player)) {
                    player.sendMessage(MM.deserialize("<aqua>🚕 Riding in <gold><name></gold>. Press Shift to hop out.",
                            Placeholder.unparsed("name", tpl.displayName())));
                } else {
                    player.sendMessage(MM.deserialize("<yellow>No open passenger seats right now."));
                }
            } else {
                player.sendMessage(MM.deserialize("<gray>City traffic vehicle — taxis, limos, and buses can be boarded."));
            }
            return;
        }

        // 2. Specialized automotive tools & Minetorio Spare Parts (with ownership & permission checks FIRST)
        ItemStack held = player.getInventory().getItemInMainHand();
        String clampNexoId = plugin != null ? plugin.getConfig().getString("enforcement.wheel-clamp.nexo-item-id", "wheel_clamp") : "wheel_clamp";
        if (itemManager.isWheelClampItem(held, clampNexoId)) {
            handleWheelClampUse(player, vehicle, clampNexoId);
            return;
        }
        VehicleItemManager.ItemKind kind = itemManager.getItemKind(held);
        if (kind != null && handleToolOnVehicle(player, vehicle, garage, held, kind)) {
            return;
        }
        if (repairManager != null && itemManager.isMinetorioAdvancedSpareParts(held)) {
            repairManager.startRepair(player, vehicle, garage, com.cityvehicles.repair.RepairManager.RepairTarget.MINETORIO_ADVANCED_SPARE);
            return;
        }
        if (repairManager != null && itemManager.isMinetorioSpareParts(held)) {
            repairManager.startRepair(player, vehicle, garage, com.cityvehicles.repair.RepairManager.RepairTarget.MINETORIO_SPARE);
            return;
        }
        if (itemManager.isMinetorioGasoline(held)) {
            if (tpl.isHumanPowered()) {
                MessageService.sendOrFallback(messageService, player, "bicycle-no-fuel",
                        Map.of(), "<green>🚲 This bicycle is pedal-powered and does not take fuel!");
                return;
            }
            if (tpl.isElectric()) {
                MessageService.sendOrFallback(messageService, player, "ev-charger-use",
                        Map.of(), "<aqua>⚡ This is an Electric Vehicle — park near an <gold>EV Charging Station</gold> to recharge!");
                return;
            }
            if (owned.isLocked() && !CityPermissions.hasVehicleAccess(player, owned, garage, GaragePermission.REPAIR)) {
                player.sendMessage(MM.deserialize("<red>🔒 Unlock the vehicle first before refueling."));
                return;
            }
            if (!"GASOLINE".equalsIgnoreCase(tpl.stats().fuelTypeId()) && !CityPermissions.isAdmin(player)) {
                MessageService.sendOrFallback(messageService, player, "fuel-wrong-grade",
                        Map.of("required", tpl.stats().fuelTypeId(), "supplied", "GASOLINE"),
                        "<red>⛽ Wrong fuel grade! Vehicle requires <yellow>%required%</yellow>, this canister contains <gold>%supplied%</gold>.");
                return;
            }
            double maxTank = owned.getEffectiveFuelTankLiters(tpl);
            double needed = Math.max(0.0, maxTank - owned.getCurrentFuel());
            if (needed <= 0.05) {
                player.sendMessage(MM.deserialize("<green>⛽ Vehicle fuel tank is already 100% full!"));
                return;
            }
            double liters = Math.min(needed, itemManager.parseMinetorioGasolineLiters(held));
            itemManager.consumePartialMinetorioGasoline(player, held, liters);
            owned.setCurrentFuel(Math.min(maxTank, owned.getCurrentFuel() + liters));
            vehicleManager.saveOwnedVehicle(owned);
            player.getWorld().playSound(vehicle.getLocation(), Sound.ITEM_BUCKET_EMPTY, 1.0f, 1.1f);
            player.sendMessage(MM.deserialize(String.format(
                    "<green>⛽ Refueled <gold>%.1fL</gold> (Minetorio Gasoline) — Tank: <yellow>%.1fL / %.1fL</yellow>.",
                    liters, owned.getCurrentFuel(), maxTank)));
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
                    ? String.format("<yellow>🔧 Engine Bay — HP: <red>%.0f/%.0f</red> | Fuel: <gold>%.1f/%.1fL (%s)</gold>\n%s",
                    owned.getCurrentHealth(), tpl.stats().maxHealth(),
                    owned.getCurrentFuel(), owned.getEffectiveFuelTankLiters(tpl), tpl.stats().fuelTypeId(),
                    com.cityvehicles.repair.RepairManager.formatDiagnostics(owned))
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

        // 5. Default: Mount seat if unlocked, not loaded on a flatbed, and permitted (B10: auto-load moved to /cv loadprisoner)
        var pb = CityPermissions.getPoliceBridge();
        if (vehicle.getTowingVehicleUuid() != null) {
            player.sendMessage(MM.deserialize("<yellow>Unload this vehicle from the flatbed before getting in."));
            return;
        }
        if (pb != null && pb.isCuffed(player.getUniqueId())) {
            player.sendMessage(MM.deserialize("<red>You cannot enter a vehicle while handcuffed."));
            return;
        }
        if (!unlockedOrAuthorized) {
            player.sendMessage(MM.deserialize("<red>🔒 This vehicle is locked! Use your Keyfob or Dashboard to unlock."));
            player.playSound(vehicle.getLocation(), Sound.BLOCK_IRON_DOOR_CLOSE, 0.8f, 0.7f);
            // Car alarm on repeated unauthorized attempts (10s cooldown)
            long now = System.currentTimeMillis();
            if (now - vehicle.getLastAlarmMs() >= 10_000L && plugin.getConfig().getBoolean("security.car-alarm-enabled", true)) {
                vehicle.setLastAlarmMs(now);
                vehicle.getLocation().getWorld().playSound(vehicle.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 1.4f, 1.85f);
                if (owned.getOwnerUuid() != null) {
                    Player ownerOnline = Bukkit.getPlayer(owned.getOwnerUuid());
                    if (ownerOnline != null && !ownerOnline.getUniqueId().equals(player.getUniqueId())) {
                        ownerOnline.sendMessage(MM.deserialize("<red>🚨 Car alarm triggered on <gold>" + owned.getLicensePlate()
                                + "</gold> by <white>" + player.getName() + "</white>!"));
                    }
                }
            }
            return;
        }
        if (!vehicleManager.seatInNextAvailableSeat(vehicle, player)) {
            boolean canOwnDrive = vehicle.isTestDrive() || CityPermissions.canDriveOwnedVehicle(player, owned, garage);
            if (!canOwnDrive) {
                player.sendMessage(MM.deserialize("<red>You must be the owner or a shared driver to drive this vehicle. <gray>Ask the owner to run <yellow>/cv share " + player.getName() + "</yellow>."));
            } else if (!CityPermissions.canDriveVehicle(player, tpl)) {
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
            case VIP_FX_TOKEN -> {
                if (!CityPermissions.hasVehicleAccess(player, owned, garage, GaragePermission.TUNE)
                        && !CityPermissions.hasVehicleAccess(player, owned, garage, GaragePermission.UPGRADE)) {
                    player.sendMessage(MM.deserialize("<red>🔒 You can only apply wraps to vehicles you own or manage!"));
                    return true;
                }
                String fxId = itemManager.getVoucherTemplateId(held);
                VipFxWrap fx = VipFxWrap.fromId(fxId).orElse(null);
                if (fx == null) return true;
                if (!CityPermissions.canUseVipFx(player, fx.id())) {
                    MessageService.sendOrFallback(messageService, player, "wrap-research-required",
                            Map.of("wrap", fx.displayName(), "node", CityPermissions.wrapResearchNode(fx.id())),
                            "<red>🔒 You haven't researched <gold>%wrap%</gold> yet! <gray>(Requires <white>%node%</white>)");
                    return true;
                }
                if (!(tpl.visual() instanceof com.cityvehicles.model.VisualSpec.ItemParts ip)
                        || ip.parts().stream().noneMatch(p -> p.paintable() && p.tintableItemModel() != null)) {
                    player.sendMessage(MM.deserialize("<yellow>This vehicle uses a fixed livery and cannot equip animated wraps."));
                    return true;
                }
                vehicleManager.getRenderer().applyVipFx(vehicle, fx.id());
                vehicleManager.saveOwnedVehicle(owned);
                held.setAmount(held.getAmount() - 1);
                player.playSound(vehicle.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.9f, 1.4f);
                player.sendMessage(MM.deserialize("<green>✨ Equipped <color:" + fx.swatchHex() + ">" + fx.displayName() + "</color> animated wrap!"));
                return true;
            }
            case VEHICLE_KEY, KEYFOB -> {
                UUID boundUuid = itemManager.getKeyfobVehicleUuid(held);
                if (player.isSneaking() && boundUuid != null && boundUuid.equals(owned.getVehicleUuid())
                        && itemManager.getKeyGeneration(held) == owned.getKeyGeneration()
                        && CityPermissions.hasVehicleAccess(player, owned, garage, GaragePermission.RIDE)) {
                    if (owned.isWheelClamped() && !CityPermissions.isAdmin(player)) {
                        player.sendMessage(MM.deserialize("<red>🔒 This vehicle is wheel-clamped and cannot be recalled. Contact police or an authorized tow truck."));
                        return true;
                    }
                    vehicleManager.despawnVehicle(owned.getVehicleUuid());
                    player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.9f, 0.8f);
                    player.sendMessage(MM.deserialize("<aqua>🔑 Recalled <gold><name></gold> into your Garage.",
                            Placeholder.unparsed("name", owned.getCustomName() != null ? owned.getCustomName() : tpl.displayName())));
                    return true;
                }
                return false;
            }
            case JERRYCAN -> {
                if (tpl.isHumanPowered()) {
                    MessageService.sendOrFallback(messageService, player, "bicycle-no-fuel",
                            Map.of(), "<green>🚲 This bicycle is pedal-powered and does not take fuel!");
                    return true;
                }
                if (tpl.isElectric()) {
                    MessageService.sendOrFallback(messageService, player, "ev-charger-use",
                            Map.of(), "<aqua>⚡ This is an Electric Vehicle — park near an <gold>EV Charging Station</gold> to recharge!");
                    return true;
                }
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
                double poured = player.isSneaking() ? Math.min(canLiters, needed) : Math.min(canLiters, Math.min(10.0, needed));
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
                if (!CityPermissions.canPaintVehicle(player)) {
                    MessageService.sendOrFallback(messageService, player, "artist-required",
                            Map.of(), "<red>🎨 Only players with <gray>cityvehicles.artist</gray> can repaint vehicles.");
                    return true;
                }
                if (owned.isLocked() && !CityPermissions.hasVehicleAccess(player, owned, garage, GaragePermission.TUNE)
                        && !CityPermissions.hasVehicleAccess(player, owned, garage, GaragePermission.UPGRADE)) {
                    player.sendMessage(MM.deserialize("<red>🔒 Unlock the vehicle before repainting it."));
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
                return repairManager != null && repairManager.startRepair(player, vehicle, garage, com.cityvehicles.repair.RepairManager.RepairTarget.ALL);
            }
            case TIRE_KIT -> {
                return repairManager != null && repairManager.startRepair(player, vehicle, garage, com.cityvehicles.repair.RepairManager.RepairTarget.TIRES);
            }
            case JUMP_STARTER -> {
                return repairManager != null && repairManager.startRepair(player, vehicle, garage, com.cityvehicles.repair.RepairManager.RepairTarget.BATTERY);
            }
            case BODY_PANEL -> {
                return repairManager != null && repairManager.startRepair(player, vehicle, garage, com.cityvehicles.repair.RepairManager.RepairTarget.BODY);
            }
            case ENGINE_PART -> {
                return repairManager != null && repairManager.startRepair(player, vehicle, garage, com.cityvehicles.repair.RepairManager.RepairTarget.ENGINE);
            }
            case FIRE_EXTINGUISHER -> {
                vehicle.setEngineOnFire(false);
                player.getWorld().spawnParticle(Particle.CLOUD, vehicle.getLocation().add(0, 0.8, 0), 35, 0.6, 0.4, 0.6, 0.05);
                player.getWorld().playSound(vehicle.getLocation(), Sound.BLOCK_FIRE_EXTINGUISH, 1.0f, 1.1f);
                player.sendMessage(MM.deserialize("<aqua>🧯 Extinguished engine fire!"));
                return true;
            }
            case WHEEL_CLAMP -> {
                String clampNexoId = plugin != null ? plugin.getConfig().getString("enforcement.wheel-clamp.nexo-item-id", "wheel_clamp") : "wheel_clamp";
                handleWheelClampUse(player, vehicle, clampNexoId);
                return true;
            }
        }
        return false;
    }

    private void handleWheelClampUse(Player player, ActiveVehicle vehicle, String clampNexoId) {
        if (!CityPermissions.hasPoliceAction(player, CityPermissions.POLICE_CLAMP)) {
            player.sendMessage(MM.deserialize("<red>Only police officers can apply or remove wheel clamps."));
            return;
        }
        OwnedVehicle owned = vehicle.getOwnedVehicle();
        boolean returnOnUnclamp = plugin == null || plugin.getConfig().getBoolean("enforcement.wheel-clamp.return-item-on-unclamp", true);
        boolean requireItem = plugin == null || plugin.getConfig().getBoolean("enforcement.wheel-clamp.require-physical-item", true);
        String plate = owned.getLicensePlate() != null ? owned.getLicensePlate() : owned.getTemplateId();

        if (!owned.isWheelClamped()) {
            if (requireItem && !CityPermissions.isAdmin(player)) {
                ItemStack consumed = itemManager.findAndConsumeWheelClamp(player, clampNexoId);
                if (consumed == null) {
                    MessageService.sendOrFallback(messageService, player, "clamp-item-required",
                            Map.of("id", clampNexoId),
                            "<red>🔒 Hold a crafted <gold>Wheel Clamp</gold> (<gray>nexo:%id%</gray>) to clamp a vehicle.");
                    return;
                }
            }
            vehicleManager.setWheelClamped(owned, true);
            if (auditLog != null) auditLog.log(player, "WHEEL_CLAMP_APPLY", owned, "Applied physical wheel clamp");
            player.getWorld().playSound(vehicle.getLocation(), Sound.BLOCK_IRON_TRAPDOOR_CLOSE, 1.0f, 0.7f);
            MessageService.sendOrFallback(messageService, player, "clamp-applied",
                    Map.of("plate", plate),
                    "<gold>🚓 Applied Wheel Clamp to <white>%plate%</white>!");
            if (owned.getOwnerUuid() != null) {
                Player owner = Bukkit.getPlayer(owned.getOwnerUuid());
                if (owner != null && owner.isOnline() && !owner.equals(player)) {
                    owner.sendMessage(MM.deserialize("<red>🔒 Your vehicle (<white>" + MessageService.escape(plate) + "</white>) was wheel-clamped by Police!"));
                }
            }
        } else {
            vehicleManager.setWheelClamped(owned, false);
            if (returnOnUnclamp && !CityPermissions.isAdmin(player)) {
                VehicleItemManager.giveItemOrDrop(player, itemManager.createWheelClamp());
            }
            if (auditLog != null) auditLog.log(player, "WHEEL_CLAMP_REMOVE", owned, "Removed wheel clamp");
            player.getWorld().playSound(vehicle.getLocation(), Sound.BLOCK_IRON_TRAPDOOR_OPEN, 1.0f, 1.2f);
            MessageService.sendOrFallback(messageService, player, "clamp-removed",
                    Map.of("plate", plate),
                    "<green>🚓 Removed Wheel Clamp from <white>%plate%</white>.");
        }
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

        // 1. Enforce prisoner seat locking & CityPolice handcuffed transport rules
        var pbDismount = CityPermissions.getPoliceBridge();
        if (seatIdx >= 0 && vehicle.isSeatLocked(seatIdx)) {
            boolean allowStationRelease = pbDismount != null && pbDismount.isCuffed(player.getUniqueId())
                    && pbDismount.isInPoliceStation(player);
            if (!allowStationRelease) {
                event.setCancelled(true);
                player.sendMessage(MM.deserialize("<red>🔒 Your seat is locked from the outside!"));
                return;
            }
        }
        if (pbDismount != null && pbDismount.isCuffed(player.getUniqueId()) && !pbDismount.isInPoliceStation(player)) {
            event.setCancelled(true);
            player.sendMessage(MM.deserialize("<red>🔒 You cannot exit the vehicle while handcuffed outside a police station."));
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
        vehicle.removeEscortedPrisoner(player.getUniqueId());
        // Auto-unload & re-cuff any escorted suspects when their police officer exits the cruiser
        Set<UUID> escorted = vehicle.popEscortedPrisoners(player.getUniqueId());
        if (!escorted.isEmpty() && pbDismount != null) {
            for (UUID prisonerUuid : escorted) {
                Player suspect = Bukkit.getPlayer(prisonerUuid);
                if (suspect == null || !suspect.isOnline()) continue;
                int suspectSeat = -1;
                for (Map.Entry<Integer, UUID> entry : vehicle.getSeatedPlayers().entrySet()) {
                    if (entry.getValue().equals(prisonerUuid)) {
                        suspectSeat = entry.getKey();
                        break;
                    }
                }
                if (suspectSeat >= 0) vehicle.setSeatLocked(suspectSeat, false);
                suspect.leaveVehicle();
                vehicleManager.handlePassengerDismount(vehicle, suspect);
                final Player officerFinal = player;
                final Player suspectFinal = suspect;
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    if (officerFinal.isOnline() && suspectFinal.isOnline()) {
                        suspectFinal.teleport(officerFinal.getLocation());
                        pbDismount.recuffSuspect(officerFinal, suspectFinal);
                        officerFinal.sendMessage(MM.deserialize("<gold>🚓 Unloaded & re-cuffed suspect <white>" + MessageService.escape(suspectFinal.getName()) + "</white>."));
                    }
                }, 2L);
            }
        }
        if (vehicle.isTestDrive() && player.getUniqueId().equals(vehicle.getTestDriveOwnerUuid())) {
            player.sendMessage(MM.deserialize("<light_purple>⏱ Test drive ended — returned to dealership."));
            Location origin = vehicle.getTestDriveOrigin();
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (origin != null && player.isOnline()) {
                    player.teleport(origin);
                }
                vehicleManager.despawnVehicle(vehicle.getVehicleUuid());
            });
            return;
        }

        // 3. Safe exit placement 1 tick later (after vanilla dismountTo, which can push players under hollow roads)
        Location vehLoc = vehicle.getLocation() != null ? vehicle.getLocation().clone() : null;
        if (vehLoc != null && vehLoc.getWorld() != null) {
            double seatXOffset = 0.0;
            for (SeatSpec s : vehicle.getTemplate().seats()) {
                if (s.index() == seatIdx) {
                    seatXOffset = s.xOffset();
                    break;
                }
            }
            double hbW = Math.max(1.1, vehicle.getTemplate().stats().hitboxWidth());
            double hbL = Math.max(1.4, vehicle.getTemplate().stats().hitboxLength());
            double hbH = Math.max(1.3, vehicle.getTemplate().stats().hitboxHeight());
            double finalSeatX = seatXOffset;
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!player.isOnline() || player.isInsideVehicle()) return;
                Location safe = resolveSafeExitLocation(
                        vehLoc, finalSeatX, hbW, hbL, hbH,
                        player.getLocation().getYaw(), player.getLocation().getPitch()
                );
                player.setFallDistance(0f);
                player.teleport(safe);
            });
        }
    }

    /** Pure testable guard ensuring a dismount Y coordinate never drops below the road surface. */
    public static double clampExitY(double vehicleY, double candidateY) {
        return Math.max(Math.floor(vehicleY), candidateY);
    }

    /**
     * Resolves a safe above-road exit position beside the vehicle (preferring the exiting seat's side),
     * scanning strictly from {@code floor(vehicleY)} upward so players can never be pushed under hollow roads.
     */
    public static Location resolveSafeExitLocation(
            Location vehLoc,
            double seatXOffset,
            double hitboxWidth,
            double hitboxLength,
            double hitboxHeight,
            float playerYaw,
            float playerPitch
    ) {
        org.bukkit.World world = vehLoc.getWorld();
        double sideDist = hitboxWidth * 0.5 + 0.75;
        double frontBackDist = hitboxLength * 0.5 + 0.85;
        double prefSign = seatXOffset >= 0.0 ? 1.0 : -1.0;

        double[][] candidates = new double[][]{
                {prefSign * sideDist, 0.0},
                {-prefSign * sideDist, 0.0},
                {0.0, -frontBackDist},
                {0.0, frontBackDist}
        };

        int minY = (int) Math.floor(vehLoc.getY());
        if (world != null) {
            for (double[] off : candidates) {
                Location horiz = VehicleRenderer.computeWorldOffset(vehLoc, off[0], 0.0, off[1]);
                int bx = horiz.getBlockX();
                int bz = horiz.getBlockZ();
                for (int dy = 0; dy <= 2; dy++) {
                    int by = minY + dy;
                    org.bukkit.block.Block feet = world.getBlockAt(bx, by, bz);
                    org.bukkit.block.Block head = world.getBlockAt(bx, by + 1, bz);
                    if (feet.isPassable() && head.isPassable()) {
                        org.bukkit.block.Block below = world.getBlockAt(bx, by - 1, bz);
                        double supportY = by;
                        if (!below.isPassable()) {
                            supportY = below.getBoundingBox().getMaxY();
                        }
                        double finalY = clampExitY(vehLoc.getY(), Math.max(vehLoc.getY(), supportY));
                        return new Location(world, horiz.getX(), finalY, horiz.getZ(), playerYaw, playerPitch);
                    }
                }
            }
        }

        // Narrow tunnel fallback: step onto the roof center, never below the road
        double fallbackY = clampExitY(vehLoc.getY(), vehLoc.getY() + Math.max(1.0, hitboxHeight * 0.6));
        return new Location(world, vehLoc.getX(), fallbackY, vehLoc.getZ(), playerYaw, playerPitch);
    }

    @EventHandler
    public void onEntitiesUnload(EntitiesUnloadEvent event) {
        Set<UUID> toUnload = new HashSet<>();
        for (Entity entity : event.getEntities()) {
            vehicleManager.getVehicleByEntity(entity).ifPresent(v -> toUnload.add(v.getVehicleUuid()));
            if (showroomListingManager != null) {
                showroomListingManager.getVehicleForSignEntity(entity.getUniqueId()).ifPresent(toUnload::add);
            }
        }
        if (toUnload.isEmpty()) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            for (UUID vehicleUuid : toUnload) {
                vehicleManager.unloadVehicleOnChunkUnload(vehicleUuid);
                if (showroomListingManager != null) {
                    showroomListingManager.unloadForVehicle(vehicleUuid);
                }
            }
        });
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        Chunk chunk = event.getChunk();
        Bukkit.getScheduler().runTask(plugin, () -> {
            vehicleManager.spawnPersistentVehiclesInChunk(chunk);
            if (showroomListingManager != null) {
                showroomListingManager.spawnForChunk(chunk);
            }
        });
    }

    /** Pure testable builder for concise one-line join alerts. Returns {@code null} when nothing needs attention. */
    public static String buildJoinAlertSummary(
            int unpaidTickets,
            double unpaidTicketsTotal,
            String formattedTicketsTotal,
            int impoundedCount,
            int expiringSoonCount,
            int urgentContractsCount
    ) {
        List<String> parts = new ArrayList<>();
        if (unpaidTickets > 0) {
            String totalStr = formattedTicketsTotal != null ? formattedTicketsTotal : String.format("$%.2f", unpaidTicketsTotal);
            parts.add("<yellow>" + unpaidTickets + " unpaid ticket" + (unpaidTickets == 1 ? "" : "s") + " (" + totalStr + ")</yellow> "
                    + MessageService.clickableButton("<gold>[💳 Tickets]</gold>", "/cv tickets", "<yellow>View & pay your tickets"));
        }
        if (impoundedCount > 0) {
            parts.add("<red>" + impoundedCount + " impounded</red> "
                    + MessageService.clickableButton("<aqua>[🚗 Garage]</aqua>", "/cv garage", "<aqua>Open your garage"));
        }
        if (expiringSoonCount > 0) {
            parts.add("<gold>" + expiringSoonCount + " expiring reg/insurance (<24h)</gold>");
        }
        if (urgentContractsCount > 0) {
            parts.add("<light_purple>" + urgentContractsCount + " ending rental" + (urgentContractsCount == 1 ? "" : "s") + "</light_purple> "
                    + MessageService.clickableButton("<light_purple>[🔑 Transfers]</light_purple>", "/cv transfers", "<light_purple>View active rentals & transfers"));
        }
        if (parts.isEmpty()) {
            return null;
        }
        return "<gold>⚠ Vehicle Alerts:</gold> " + String.join(" <dark_gray>|</dark_gray> ", parts);
    }

    @EventHandler
    public void onPlayerJoin(org.bukkit.event.player.PlayerJoinEvent event) {
        Player player = event.getPlayer();
        vehicleManager.recordOwnerConnected(player.getUniqueId());
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            vehicleManager.deliverPendingItemsOnJoin(player);
            vehicleManager.getRenderer().syncBedrockVisibilityForPlayer(player, vehicleManager.getActiveVehicles());
            if (garageBayManager != null) {
                garageBayManager.hideActiveSessionsFrom(player);
            }
            if (!player.isOnline()) return;
            UUID pid = player.getUniqueId();
            int autoStored = vehicleManager.consumeAutoStoredCount(pid);
            if (autoStored > 0) {
                MessageService.sendOrFallback(messageService, player, "vehicle-auto-stored",
                        Map.of("count", autoStored),
                        "<yellow>🅿 <gold>%count%</gold> parked vehicle(s) were returned to your Garage while you were away.");
            }
            if (plugin.getConfig().getBoolean("notifications.join-alerts-enabled", true)) {
                long now = System.currentTimeMillis();
                int unpaidTickets = ticketManager != null ? ticketManager.outstandingCount(pid) : 0;
                double unpaidTotal = ticketManager != null ? ticketManager.outstandingTotal(pid) : 0.0;
                int impoundedCount = (int) vehicleManager.countImpoundedVehicles(pid);
                int expiringSoon = 0;
                int endingRentals = 0;
                if (transferManager != null) {
                    for (var tr : transferManager.getActiveForPlayer(pid)) {
                        if (tr.endsAtMs > now && tr.endsAtMs - now <= 7_200_000L) {
                            endingRentals++;
                        }
                    }
                }
                String alert = buildJoinAlertSummary(
                        unpaidTickets, unpaidTotal, economy.format(unpaidTotal),
                        impoundedCount, expiringSoon, endingRentals);
                if (alert != null) {
                    if (messageService != null && messageService.hasKey("join-alert-header")) {
                        String hdr = messageService.render("join-alert-header", Map.of()).equals(MM.deserialize(""))
                                ? "" : alert.replace("<gold>⚠ Vehicle Alerts:</gold> ", "");
                        player.sendMessage(messageService.render("join-alert-header", Map.of())
                                .append(messageService.parseRaw(hdr.isEmpty() ? alert : hdr)));
                    } else {
                        player.sendMessage(messageService != null ? messageService.parseRaw(alert) : MM.deserialize(alert));
                    }
                }
            }
        }, 10L);
    }

    @EventHandler
    public void onPlayerChangedWorld(org.bukkit.event.player.PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        if (garageBayManager != null && garageBayManager.isInBay(player.getUniqueId())) {
            garageBayManager.exitBay(player);
        }
        if (vehicleManager.getHeadlightManager() != null) {
            vehicleManager.getHeadlightManager().clearForPlayer(player.getUniqueId());
        }
        vehicleManager.getRenderer().syncBedrockVisibilityForPlayer(player, vehicleManager.getActiveVehicles());
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockPlace(org.bukkit.event.block.BlockPlaceEvent event) {
        ItemStack placedItem = event.getItemInHand();
        VehicleItemManager.ItemKind kind = itemManager.getItemKind(placedItem);
        if (kind == null) return;
        Player player = event.getPlayer();
        var block = event.getBlockPlaced();
        if (kind == VehicleItemManager.ItemKind.GAS_PUMP && fuelPumpManager != null) {
            double maxStock = plugin.getConfig().getDouble("fuel.pump.max-stock-liters", FuelPumpManager.DEFAULT_MAX_STOCK);
            double defaultPrice = plugin.getConfig().getDouble("fuel.types.GASOLINE.price-per-liter",
                    plugin.getConfig().getDouble("fuel.price-per-liter", 3.50));
            fuelPumpManager.addPlayerPump(block.getWorld().getName(), block.getX(), block.getY(), block.getZ(),
                    player.getUniqueId(), defaultPrice, maxStock);
            player.playSound(block.getLocation(), Sound.BLOCK_IRON_TRAPDOOR_OPEN, 0.8f, 1.1f);
            MessageService.sendOrFallback(messageService, player, "pump-placed",
                    Map.of(), "<green>⛽ Placed your Gas Pump! Right-click with <yellow>Minetorio Gasoline</yellow> to stock it, or use <white>/v pump</white>.");
        } else if (kind == VehicleItemManager.ItemKind.EV_CHARGER && evChargerManager != null) {
            double radius = plugin.getConfig().getDouble("ev-charger.default-radius", 5.0);
            double defaultPrice = plugin.getConfig().getDouble("ev-charger.default-price-per-unit", 0.0);
            boolean requireBattery = plugin.getConfig().getBoolean("ev-charger.require-minetorio-battery-below", true);
            evChargerManager.addPlayerCharger(block.getWorld().getName(), block.getX(), block.getY(), block.getZ(),
                    radius, player.getUniqueId(), defaultPrice, requireBattery);
            player.playSound(block.getLocation(), Sound.BLOCK_BEACON_ACTIVATE, 0.6f, 1.4f);
            boolean hasBatteryBelow = minetorioBridge != null && minetorioBridge.isAvailable()
                    && minetorioBridge.isBatteryBlock(block.getLocation().subtract(0, 1, 0));
            if (requireBattery && minetorioBridge != null && minetorioBridge.isAvailable() && !hasBatteryBelow) {
                MessageService.sendOrFallback(messageService, player, "charger-needs-battery",
                        Map.of(), "<yellow>⚡ Place this EV Charger directly on top of a <gold>Minetorio Battery</gold> so it can draw power!");
            } else {
                MessageService.sendOrFallback(messageService, player, "charger-placed",
                        Map.of(), "<aqua>⚡ Placed your EV Charging Station! Use <white>/v charger</white> to configure fee & trusted friends.");
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockBreak(org.bukkit.event.block.BlockBreakEvent event) {
        var block = event.getBlock();
        Player player = event.getPlayer();
        if (fuelPumpManager != null) {
            var pumpOpt = fuelPumpManager.getPump(block);
            if (pumpOpt.isPresent()) {
                var pump = pumpOpt.get();
                if (!CityPermissions.isAdmin(player) && !player.getUniqueId().equals(pump.ownerUuid())) {
                    event.setCancelled(true);
                    player.sendMessage(MM.deserialize("<red>Only the pump owner or an admin can break this Gas Pump."));
                    return;
                }
                fuelPumpManager.removePump(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
                if (!pump.isUnlimited()) {
                    event.setDropItems(false);
                    block.getWorld().dropItemNaturally(block.getLocation().add(0.5, 0.5, 0.5), itemManager.createGasPumpItem());
                }
                player.sendMessage(MM.deserialize("<yellow>Removed Gas Pump."));
                return;
            }
        }
        if (evChargerManager != null) {
            var chOpt = evChargerManager.getCharger(block);
            if (chOpt.isPresent()) {
                var ch = chOpt.get();
                if (!CityPermissions.isAdmin(player) && !player.getUniqueId().equals(ch.ownerUuid())) {
                    event.setCancelled(true);
                    player.sendMessage(MM.deserialize("<red>Only the charger owner or an admin can break this EV Charger."));
                    return;
                }
                evChargerManager.removeCharger(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
                if (ch.ownerUuid() != null) {
                    event.setDropItems(false);
                    block.getWorld().dropItemNaturally(block.getLocation().add(0.5, 0.5, 0.5), itemManager.createEvChargerItem());
                }
                player.sendMessage(MM.deserialize("<yellow>Removed EV Charging Station."));
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onBayPlayerDamage(org.bukkit.event.entity.EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player) {
            if (garageBayManager != null && garageBayManager.isInBay(player.getUniqueId())) {
                event.setCancelled(true);
                return;
            }
            if (repairManager != null && repairManager.isRepairing(player.getUniqueId())) {
                repairManager.cancelRepairOnDamage(player.getUniqueId());
            }
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        UUID pid = player.getUniqueId();
        vehicleManager.recordOwnerDisconnected(pid, System.currentTimeMillis());
        if (garageBayManager != null && garageBayManager.isInBay(pid)) {
            garageBayManager.exitBay(player);
        }
        if (vehicleManager.getHeadlightManager() != null) {
            vehicleManager.getHeadlightManager().clearForPlayer(pid);
        }
        vehicleManager.getVehicleForPassenger(player).ifPresent(v -> {
            Location origin = v.isTestDrive() ? v.getTestDriveOrigin() : null;
            vehicleManager.handlePassengerDismount(v, player);
            if (v.isTestDrive() && pid.equals(v.getTestDriveOwnerUuid())) {
                if (origin != null) player.teleport(origin);
                vehicleManager.despawnVehicle(v.getVehicleUuid());
            }
        });
        if (enforcementManager != null) {
            enforcementManager.cleanupPlayer(pid);
        }
        if (quitCleanupHook != null) {
            quitCleanupHook.accept(pid);
        }
    }

    @EventHandler
    public void onWorldUnload(WorldUnloadEvent event) {
        if (event.getWorld() != null) {
            vehicleManager.despawnVehiclesInWorld(event.getWorld().getName());
        }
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
