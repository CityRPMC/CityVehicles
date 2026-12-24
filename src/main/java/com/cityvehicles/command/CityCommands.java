package com.cityvehicles.command;

import com.cityvehicles.CityVehiclesPlugin;
import com.cityvehicles.transfer.TempTransfer;
import com.cityvehicles.transfer.TransferManager;
import com.cityvehicles.audit.AuditLog;
import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.economy.MechanicInvoiceManager;
import com.cityvehicles.enforcement.EnforcementManager;
import com.cityvehicles.enforcement.TicketManager;
import com.cityvehicles.fuel.FuelPumpManager;
import com.cityvehicles.gui.GuiManager;
import com.cityvehicles.importer.VehiclesPlusMigrator;
import com.cityvehicles.integration.CityRealtyBridge;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.HeadlightTint;
import com.cityvehicles.model.LicensePlateStyle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.RimDesign;
import com.cityvehicles.model.UnderglowPreset;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VipFxWrap;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.physics.PhysicsEngine;
import com.cityvehicles.showroom.GarageBayManager;
import com.cityvehicles.showroom.ShowroomListingManager;
import com.cityvehicles.storage.DatabaseManager;
import com.cityvehicles.traffic.AmbientTrafficManager;
import com.cityvehicles.traffic.RoadGraph;
import com.cityvehicles.traffic.RoadNode;
import com.cityvehicles.transit.TransitRoute;
import com.cityvehicles.transit.TransitRouteManager;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Command executor and tab completer for CityVehicles' command suite:
 * {@code /vehicles} ({@code /cv}, {@code /v}, {@code /vehicle}), {@code /garage}, {@code /fuel}, and {@code /cvadmin}.
 */
public class CityCommands implements CommandExecutor, TabCompleter {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    private final CityVehiclesPlugin plugin;
    private final VehicleManager vehicleManager;
    private final DatabaseManager databaseManager;
    private final VehicleItemManager itemManager;
    private final GuiManager guiManager;
    private final PhysicsEngine physicsEngine;
    private final EconomyBridge economy;
    private final Path dataFolder;
    private final AdminOpsCommands adminOps;
    private final GarageCommands garageCommands;
    private final PoliceCommands policeCommands;
    private final Map<UUID, Long> recoverCooldowns = new ConcurrentHashMap<>();
    private TransitRouteManager transitRouteManager;
    private AmbientTrafficManager trafficManager;
    private GarageBayManager garageBayManager;
    private FuelPumpManager fuelPumpManager;
    private com.cityvehicles.fuel.EvChargerManager evChargerManager;
    private com.cityvehicles.repair.RepairManager repairManager;
    private EnforcementManager enforcementManager;
    private TransferManager transferManager;
    private ShowroomListingManager showroomListingManager;
    private CityRealtyBridge realtyBridge;
    private com.cityvehicles.integration.WorldGuardBridge worldGuardBridge;
    private TicketManager ticketManager;
    private MechanicInvoiceManager mechanicInvoiceManager;
    private AuditLog auditLog;
    private CityTaxesBridge taxesBridge;
    private MessageService messageService;
    private com.cityvehicles.prefs.PlayerPrefsManager prefsManager;
    private com.cityvehicles.interaction.RadioManager radioManager;

    public void setTransitAndTraffic(TransitRouteManager transitRouteManager, AmbientTrafficManager trafficManager) {
        this.transitRouteManager = transitRouteManager;
        this.trafficManager = trafficManager;
        this.adminOps.setTransitAndTraffic(transitRouteManager, trafficManager);
    }

    public void setExtras(GarageBayManager garageBayManager, FuelPumpManager fuelPumpManager) {
        this.garageBayManager = garageBayManager;
        this.fuelPumpManager = fuelPumpManager;
        this.adminOps.setExtras(garageBayManager, fuelPumpManager);
    }

    public void setEvChargerManager(com.cityvehicles.fuel.EvChargerManager evChargerManager) {
        this.evChargerManager = evChargerManager;
        this.adminOps.setEvChargerManager(evChargerManager);
    }

    public void setRepairManager(com.cityvehicles.repair.RepairManager repairManager) {
        this.repairManager = repairManager;
    }

    public void setMinetorioBridge(com.cityvehicles.integration.MinetorioBridge minetorioBridge) {
        this.adminOps.setMinetorioBridge(minetorioBridge);
    }

    public void setEcosystem(
            EnforcementManager enforcementManager,
            TransferManager transferManager,
            TicketManager ticketManager,
            MechanicInvoiceManager mechanicInvoiceManager,
            AuditLog auditLog,
            CityTaxesBridge taxesBridge
    ) {
        this.enforcementManager = enforcementManager;
        this.transferManager = transferManager;
        this.ticketManager = ticketManager;
        this.mechanicInvoiceManager = mechanicInvoiceManager;
        this.auditLog = auditLog;
        this.taxesBridge = taxesBridge;
        this.adminOps.setEcosystem(enforcementManager, transferManager, ticketManager, auditLog, taxesBridge);
        this.policeCommands.setServices(enforcementManager, ticketManager, auditLog, transferManager, showroomListingManager, messageService);
    }

    public void setShowroomTools(ShowroomListingManager showroomListingManager, CityRealtyBridge realtyBridge) {
        this.showroomListingManager = showroomListingManager;
        this.realtyBridge = realtyBridge;
        this.adminOps.setShowroomTools(showroomListingManager, realtyBridge);
        this.policeCommands.setServices(enforcementManager, ticketManager, auditLog, transferManager, showroomListingManager, messageService);
    }

    public void setMessageService(MessageService messageService) {
        this.messageService = messageService;
        this.adminOps.setMessageService(messageService);
        this.garageCommands.setMessageService(messageService);
        this.policeCommands.setServices(enforcementManager, ticketManager, auditLog, transferManager, showroomListingManager, messageService);
    }

    public void setPrefsAndRadio(com.cityvehicles.prefs.PlayerPrefsManager prefsManager, com.cityvehicles.interaction.RadioManager radioManager) {
        this.prefsManager = prefsManager;
        this.radioManager = radioManager;
    }

    public void setOpsBridges(
            com.cityvehicles.integration.WorldGuardBridge wg,
            com.cityvehicles.integration.CityPoliceBridge police,
            com.cityvehicles.integration.CityCorpBridge corp,
            com.cityvehicles.integration.CityMarriageBridge marriage,
            com.cityvehicles.integration.CityHealthBridge health
    ) {
        this.worldGuardBridge = wg;
        this.adminOps.setOpsBridges(wg, police, corp, marriage, health);
    }

    public void cleanupPlayer(UUID playerUuid) {
        if (playerUuid == null) return;
        recoverCooldowns.remove(playerUuid);
        if (transferManager != null) transferManager.cleanupPlayer(playerUuid);
        if (enforcementManager != null) enforcementManager.cleanupPlayer(playerUuid);
    }

    public CityCommands(
            CityVehiclesPlugin plugin,
            VehicleManager vehicleManager,
            DatabaseManager databaseManager,
            VehicleItemManager itemManager,
            GuiManager guiManager,
            PhysicsEngine physicsEngine,
            EconomyBridge economy,
            Path dataFolder
    ) {
        this.plugin = plugin;
        this.vehicleManager = vehicleManager;
        this.databaseManager = databaseManager;
        this.itemManager = itemManager;
        this.guiManager = guiManager;
        this.physicsEngine = physicsEngine;
        this.economy = economy;
        this.dataFolder = dataFolder;
        this.adminOps = new AdminOpsCommands(this, plugin, vehicleManager, databaseManager, itemManager, physicsEngine, economy, dataFolder);
        this.garageCommands = new GarageCommands(vehicleManager, guiManager);
        this.policeCommands = new PoliceCommands(this, plugin, vehicleManager, itemManager, economy);
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        String cmd = command.getName().toLowerCase(Locale.ROOT);
        return switch (cmd) {
            case "garage", "garages", "cvgarage", "cvg" -> handleGarage(sender, args);
            case "fuel", "gas", "cvfuel", "cvgas" -> handleFuel(sender, args);
            case "cvadmin", "cva", "vadmin", "vehicleadmin", "vehiclesadmin" -> adminOps.handleAdmin(sender, args);
            default -> handleVehicle(sender, args);
        };
    }

    // =========================================================================
    // /vehicles (/cv, /v, /vehicle, /cityvehicles)
    // =========================================================================

    private boolean handleVehicle(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("This command can only be used by players. Use /cvadmin for console commands.");
            return true;
        }
        if (!player.hasPermission(CityPermissions.USE) && !CityPermissions.isAdmin(player)) {
            player.sendMessage(MM.deserialize("<red>You do not have permission to use CityVehicles."));
            return true;
        }
        if (args.length == 0) {
            Garage g = vehicleManager.getOrCreatePersonalGarage(player.getUniqueId());
            guiManager.openGarageMenu(player, g);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "guide", "help", "handbook", "info" -> {
                guiManager.openGuideMenu(player);
                player.sendMessage(MM.deserialize("""
                        <dark_gray>━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━</dark_gray>
                        <aqua><bold>📘 CityVehicles — Quick Reference (v1.18)</bold></aqua>
                        <gray>• <yellow>/vehicles</yellow> (<yellow>/cv</yellow>, <yellow>/v</yellow>, <yellow>/garage</yellow>) — Open Garage (Filter/Sort/Tickets/Transfers/Prefs)
                        <gray>• <yellow>/v shop [search]</yellow> — Catalog, search & free 60s test drives
                        <gray>• <yellow>/v fuel</yellow> or <yellow>/fuel</yellow> — Admin Fuel & Utility Shop
                        <gray>• <yellow>/v paint <#RRGGBB|reset></yellow> | <yellow>/v fx [wrap|none]</yellow> — Paint & 11 Animated FX
                        <gray>• <yellow>/v cruise [speed|off]</yellow> | <yellow>/v prefs</yellow> | <yellow>/v radio [station|off|mute]</yellow>
                        <gray>• <yellow>/v horn</yellow>, <yellow>/v lock</yellow>, <yellow>/v lights</yellow>, <yellow>/v doors</yellow>, <yellow>/v signal <left|right|hazard|off></yellow>
                        <gray>• <yellow>/v hood</yellow>, <yellow>/v diagnose</yellow>, <yellow>/v engine</yellow>, <yellow>/v dump</yellow>, <yellow>/v camera</yellow>
                        <gray>• <yellow>/v rename <name></yellow> | <yellow>/v find [plate]</yellow> | <yellow>/v recover</yellow>
                        <gray>• <yellow>/v load</yellow> / <yellow>/v unload</yellow> (<yellow>hitch</yellow>/<yellow>unhitch</yellow>) — Flatbed winch & towing
                        <gray>• <yellow>/v share</yellow> / <yellow>/v unshare</yellow> | <yellow>/v shared gui</yellow> | <yellow>/v transfers</yellow>
                        <gray>• <yellow>/v transfer <player></yellow> | <yellow>/v temptransfer <player> <dur></yellow> | <yellow>/v recall</yellow> | <yellow>/v return</yellow>
                        <gray>• <yellow>/v forsale <price [corp:<name>]|cancel></yellow> | <yellow>/v accept</yellow> | <yellow>/v decline</yellow>
                        <gray>• <yellow>/v tickets</yellow> | <yellow>/v insurance</yellow> | <yellow>/v register</yellow> | <yellow>/v rekey</yellow>
                        <dark_gray>━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━</dark_gray>"""));
            }
            case "shop", "buy", "dealership" -> {
                if (args.length >= 2) {
                    String query = String.join(" ", Arrays.copyOfRange(args, 1, args.length)).trim();
                    guiManager.openDealershipShop(player, "ALL", "NAME", query, 0);
                } else {
                    guiManager.openDealershipShop(player);
                }
            }
            case "garage", "list" -> {
                Garage g = vehicleManager.getOrCreatePersonalGarage(player.getUniqueId());
                guiManager.openGarageMenu(player, g);
            }
            case "spawn" -> handleQuickSpawnCommand(player, args);
            case "key", "replacekey" -> handleReplaceKeyCommand(player, args);
            case "fuel", "tools" -> {
                if (!CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>The Fuel & Utility Shop is admin-only. Buy fuel from <yellow>Gas Pumps</yellow> or craft <yellow>Minetorio Gasoline</yellow>!"));
                    return true;
                }
                guiManager.openFuelAndUtilityShop(player);
            }
            case "pump" -> handlePlayerPumpCommand(player, args);
            case "charger" -> handlePlayerChargerCommand(player, args);
            case "cruise", "limiter" -> handleCruiseCommand(player, args);
            case "decline" -> handleDeclineCommand(player);
            case "prefs", "preferences", "settings" -> handlePrefsCommand(player, args);
            case "radio" -> handleRadioCommand(player, args);
            case "horn" -> {
                ActiveVehicle active = vehicleManager.getVehicleForPassenger(player).orElse(null);
                if (active == null || !player.getUniqueId().equals(active.getDriverUuid())) {
                    player.sendMessage(MM.deserialize("<red>You must be in the driver's seat to honk the horn."));
                    return true;
                }
                if (!physicsEngine.triggerHorn(active)) {
                    player.sendMessage(MM.deserialize("<gray>Horn is on cooldown or unavailable on this vehicle."));
                }
            }
            case "lock" -> {
                ActiveVehicle target = findTargetVehicle(player, 8.0);
                if (target == null) {
                    player.sendMessage(MM.deserialize("<red>Sit in or stand within 8 blocks of your vehicle to toggle locks."));
                    return true;
                }
                OwnedVehicle ov = target.getOwnedVehicle();
                Garage g = vehicleManager.getGarage(ov.getGarageName()).orElse(null);
                if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.LOCK)) {
                    player.sendMessage(MM.deserialize("<red>You do not have permission to lock/unlock this vehicle."));
                    return true;
                }
                ov.setLocked(!ov.isLocked());
                vehicleManager.saveOwnedVehicle(ov);
                player.getWorld().playSound(target.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 1.0f, ov.isLocked() ? 0.85f : 1.45f);
                player.sendMessage(MM.deserialize(ov.isLocked() ? "<red>🔒 Vehicle LOCKED." : "<green>🔓 Vehicle UNLOCKED."));
            }
            case "lights" -> {
                ActiveVehicle active = vehicleManager.getVehicleForPassenger(player).orElse(null);
                if (active == null || !player.getUniqueId().equals(active.getDriverUuid())) {
                    player.sendMessage(MM.deserialize("<red>Sit in the driver's seat to control headlights."));
                    return true;
                }
                OwnedVehicle ov = active.getOwnedVehicle();
                if (args.length >= 2) {
                    String arg = args[1].toLowerCase(Locale.ROOT);
                    if ("color".equals(arg) || "tint".equals(arg)) {
                        if (args.length < 3) {
                            player.sendMessage(MM.deserialize("<yellow>Usage: /cv lights color <" + String.join("|", HeadlightTint.allIds()) + ">"));
                            return true;
                        }
                        HeadlightTint tint = HeadlightTint.fromId(args[2]);
                        double cost = tint.id().equalsIgnoreCase(ov.getHeadlightColor()) ? 0.0 : tint.defaultPrice();
                        if (cost > 0.0 && !CityPermissions.isAdmin(player) && !economy.withdraw(player, cost)) {
                            player.sendMessage(MM.deserialize("<red>Headlight tint costs <gold>" + economy.format(cost) + "</gold>."));
                            return true;
                        }
                        ov.setHeadlightColor(tint.id());
                        ov.setLightsEnabled(true);
                        active.markRenderDirty();
                        vehicleManager.saveOwnedVehicle(ov);
                        MessageService.sendOrFallback(messageService, player, "headlight-tint-applied",
                                Map.of("tint", tint.displayName()),
                                "<aqua>💡 Headlight tint set to <gold>%tint%</gold>.");
                        return true;
                    }
                    if ("on".equals(arg)) ov.setLightsEnabled(true);
                    else if ("off".equals(arg)) ov.setLightsEnabled(false);
                    else ov.setLightsEnabled(!ov.isLightsEnabled());
                } else {
                    ov.setLightsEnabled(!ov.isLightsEnabled());
                }
                active.markRenderDirty();
                vehicleManager.saveOwnedVehicle(ov);
                vehicleManager.getRenderer().updateTransforms(active, 0.05);
                player.sendMessage(MM.deserialize(ov.isLightsEnabled() ? "<aqua>💡 Headlights ON." : "<gray>💡 Headlights OFF."));
            }
            case "rims", "rim", "wheels" -> handleRimsCommand(player, args);
            case "underglow", "neon" -> handleUnderglowCommand(player, args);
            case "siren", "sirens" -> {
                ActiveVehicle active = vehicleManager.getVehicleForPassenger(player).orElse(null);
                if (active == null || !player.getUniqueId().equals(active.getDriverUuid())) {
                    player.sendMessage(MM.deserialize("<red>Sit in the driver's seat to toggle sirens."));
                    return true;
                }
                if (!active.getTemplate().isEmergencyVehicle()) {
                    MessageService.sendOrFallback(messageService, player, "siren-not-emergency",
                            Map.of(), "<red>🚨 Only emergency vehicles (Police, Fire, EMS) have sirens.");
                    return true;
                }
                com.cityvehicles.model.SirenMode nextMode = args.length >= 2
                        ? com.cityvehicles.model.SirenMode.fromId(args[1])
                        : (active.getSirenMode() == com.cityvehicles.model.SirenMode.OFF
                                ? com.cityvehicles.model.SirenMode.WAIL
                                : com.cityvehicles.model.SirenMode.OFF);
                active.setSirenMode(nextMode);
                vehicleManager.saveOwnedVehicle(active.getOwnedVehicle());
                vehicleManager.getRenderer().updateTransforms(active, 0.05);
                MessageService.sendOrFallback(messageService, player, "siren-mode-set",
                        Map.of("mode", nextMode.displayName()),
                        "<aqua>🚨 Siren mode set to <gold>%mode%</gold>.");
            }
            case "doors", "door" -> {
                ActiveVehicle active = findTargetVehicle(player, 8.0);
                if (active == null) {
                    player.sendMessage(MM.deserialize("<red>Sit in or stand within 8 blocks of a vehicle to toggle doors."));
                    return true;
                }
                boolean nextOpen = !active.isDoorsOpen();
                active.setDoorsOpen(nextOpen);
                vehicleManager.getRenderer().playDoorAnimation(active, nextOpen);
                player.getWorld().playSound(active.getLocation(), Sound.BLOCK_IRON_DOOR_OPEN, 0.7f, nextOpen ? 1.15f : 0.85f);
                player.sendMessage(MM.deserialize(nextOpen ? "<green>🚪 Doors OPEN." : "<gray>🚪 Doors CLOSED."));
            }
            case "camera", "cam" -> {
                MessageService.sendOrFallback(messageService, player, "camera-assist-disabled", Map.of(),
                        "<gray>🎥 Turn-assist camera has been disabled. Steer directly with <white>A / D</white>.");
            }
            case "bay", "showroom" -> {
                if (garageBayManager == null) return true;
                String bayName = args.length >= 2 ? args[1] : null;
                garageBayManager.enterBay(player, bayName);
            }
            case "fx", "wrap" -> {
                ActiveVehicle target = findTargetVehicle(player, 8.0);
                if (args.length < 2) {
                    if (target != null) {
                        OwnedVehicle ov = target.getOwnedVehicle();
                        Garage g = vehicleManager.getGarage(ov.getGarageName()).orElse(null);
                        if (CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.TUNE)
                                || CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.UPGRADE)) {
                            guiManager.openVipFxMenu(player, ov);
                            return true;
                        }
                    }
                    player.sendMessage(MM.deserialize("<yellow>Usage: /cv fx <" + String.join("|", VipFxWrap.allIds()) + "|none>"));
                    return true;
                }
                if (target == null) {
                    player.sendMessage(MM.deserialize("<red>Sit in or stand within 8 blocks of your vehicle."));
                    return true;
                }
                OwnedVehicle ov = target.getOwnedVehicle();
                Garage g = vehicleManager.getGarage(ov.getGarageName()).orElse(null);
                if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.TUNE)
                        && !CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.UPGRADE)) {
                    player.sendMessage(MM.deserialize("<red>You do not have permission to customize this vehicle."));
                    return true;
                }
                String fxArg = args[1].toLowerCase(Locale.ROOT);
                if ("none".equals(fxArg) || "clear".equals(fxArg) || "reset".equals(fxArg)) {
                    vehicleManager.getRenderer().applyVipFx(target, null);
                    vehicleManager.saveOwnedVehicle(ov);
                    player.sendMessage(MM.deserialize("<gray>Cleared animated FX wrap."));
                    return true;
                }
                VipFxWrap fx = VipFxWrap.fromId(fxArg).orElse(null);
                if (fx == null) {
                    player.sendMessage(MM.deserialize("<red>Unknown FX wrap. Available: <white>" + String.join(", ", VipFxWrap.allIds())));
                    return true;
                }
                if (!CityPermissions.canUseVipFx(player, fx.id())) {
                    MessageService.sendOrFallback(messageService, player, "wrap-research-required",
                            Map.of("wrap", fx.displayName(), "node", CityPermissions.wrapResearchNode(fx.id())),
                            "<red>🔒 You haven't researched <gold>%wrap%</gold> yet! <gray>(Requires <white>%node%</white>)");
                    return true;
                }
                if (!(target.getTemplate().visual() instanceof VisualSpec.ItemParts ip)
                        || ip.parts().stream().noneMatch(p -> p.paintable() && p.tintableItemModel() != null)) {
                    player.sendMessage(MM.deserialize("<yellow>This vehicle has a fixed livery and does not support animated FX wraps."));
                    return true;
                }
                boolean requireToken = plugin.getConfig().getBoolean("wraps.require-consumable-item", true);
                if (requireToken && !CityPermissions.isAdmin(player) && !itemManager.consumeWrapToken(player, fx.id())) {
                    MessageService.sendOrFallback(messageService, player, "wrap-token-required",
                            Map.of("wrap", fx.displayName()),
                            "<red>✨ Wraps are one-time use! Hold a crafted <gold>%wrap%</gold> Wrap Token <gray>(Minetorio)</gray>.");
                    return true;
                }
                vehicleManager.getRenderer().applyVipFx(target, fx.id());
                vehicleManager.saveOwnedVehicle(ov);
                player.playSound(target.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.4f);
                player.sendMessage(MM.deserialize("<green>✨ Equipped <color:" + fx.swatchHex() + ">" + fx.displayName() + "</color> animated wrap!"));
            }
            case "repair" -> {
                if (repairManager == null) {
                    player.sendMessage(MM.deserialize("<red>Repair system is unavailable."));
                    return true;
                }
                ActiveVehicle target = findTargetVehicle(player, 8.0);
                if (target == null) {
                    player.sendMessage(MM.deserialize("<yellow>Stand within 8 blocks of a vehicle to repair it."));
                    return true;
                }
                String partArg = args.length >= 2 ? args[1].trim().toLowerCase(Locale.ROOT) : "full";
                com.cityvehicles.repair.RepairManager.RepairTarget repairTarget = switch (partArg) {
                    case "engine", "eng" -> com.cityvehicles.repair.RepairManager.RepairTarget.ENGINE;
                    case "body", "panels" -> com.cityvehicles.repair.RepairManager.RepairTarget.BODY;
                    case "tires", "tire", "wheels" -> com.cityvehicles.repair.RepairManager.RepairTarget.TIRES;
                    case "battery", "bat" -> com.cityvehicles.repair.RepairManager.RepairTarget.BATTERY;
                    default -> com.cityvehicles.repair.RepairManager.RepairTarget.DYNAMIC_FULL;
                };
                Garage g = vehicleManager.getGarage(target.getOwnedVehicle().getGarageName()).orElse(null);
                repairManager.startDynamicRepair(player, target, g, repairTarget);
            }
            case "rename" -> {
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /cv rename <newName>"));
                    return true;
                }
                ActiveVehicle target = findTargetVehicle(player, 6.0);
                if (target == null) {
                    player.sendMessage(MM.deserialize("<red>Sit in or stand near your vehicle to rename it."));
                    return true;
                }
                OwnedVehicle ov = target.getOwnedVehicle();
                Garage g = vehicleManager.getGarage(ov.getGarageName()).orElse(null);
                if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.VEHICLE_RENAME)) {
                    player.sendMessage(MM.deserialize("<red>You do not have permission to rename this vehicle."));
                    return true;
                }
                String newName = String.join(" ", Arrays.copyOfRange(args, 1, args.length)).trim();
                if (newName.length() > 36) {
                    newName = newName.substring(0, 36);
                }
                ov.setCustomName(newName);
                vehicleManager.saveOwnedVehicle(ov);
                player.sendMessage(MM.deserialize("<green>✔ Renamed vehicle to <gold><name></gold>!",
                        Placeholder.unparsed("name", newName)));
            }
            case "recover", "tow" -> {
                long now = System.currentTimeMillis();
                long readyAt = recoverCooldowns.getOrDefault(player.getUniqueId(), 0L);
                if (now < readyAt && !CityPermissions.isAdmin(player)) {
                    long secs = (readyAt - now + 999L) / 1000L;
                    player.sendMessage(MM.deserialize("<red>Roadside Tow is on cooldown (" + secs + "s remaining)."));
                    return true;
                }

                ActiveVehicle target = null;
                for (ActiveVehicle av : vehicleManager.getActiveVehicles()) {
                    if (player.getUniqueId().equals(av.getOwnedVehicle().getOwnerUuid())
                            && av.getLocation().getWorld() == player.getWorld()) {
                        target = av;
                        break;
                    }
                }
                if (target == null) {
                    player.sendMessage(MM.deserialize("<yellow>No active owned vehicle found in this world to recover."));
                    return true;
                }
                if (target.getOwnedVehicle().isWheelClamped() && !CityPermissions.isAdmin(player)) {
                    MessageService.sendOrFallback(messageService, player, "clamp-blocked-action", Map.of(),
                            "<red>🔒 This vehicle is wheel-clamped and cannot be stored or recovered. Contact police or an authorized tow truck.");
                    return true;
                }
                double towCost = plugin.getConfig().getDouble("physics.water.roadside-tow-cost", 250.0);
                if (towCost > 0.0 && !economy.withdraw(player, towCost)) {
                    player.sendMessage(MM.deserialize("<red>Roadside Tow costs <gold>" + economy.format(towCost) + "</gold>."));
                    return true;
                }
                recoverCooldowns.put(player.getUniqueId(), now + 60_000L);
                long delaySec = Math.max(0L, plugin.getConfig().getLong("physics.water.roadside-tow-delay-seconds", 10L));
                final ActiveVehicle towTarget = target;
                final org.bukkit.Location dest = player.getLocation().clone();
                Runnable completeTow = () -> {
                    towTarget.setWaterStalled(false);
                    towTarget.setCurrentSpeedKmh(0.0);
                    towTarget.setLocation(dest);
                    vehicleManager.getRenderer().updateTransforms(towTarget, 0.05);
                    if (player.isOnline()) {
                        player.sendMessage(MM.deserialize("<green>🛟 Roadside Tow Service delivered your vehicle (" + economy.format(towCost) + ")!"));
                    }
                };
                if (delaySec > 0L && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<yellow>🛟 Roadside Tow dispatched! Arriving in <white>" + delaySec + "s</white>..."));
                    Bukkit.getScheduler().runTaskLater(plugin, completeTow, delaySec * 20L);
                } else {
                    completeTow.run();
                }
            }
            case "hitch", "load" -> {
                if (!player.hasPermission(CityPermissions.TOW) && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>You do not have permission (<gray>" + CityPermissions.TOW + "<red>) to hitch vehicles."));
                    return true;
                }
                ActiveVehicle current = vehicleManager.getVehicleForPassenger(player).orElse(null);
                if (current == null || !player.getUniqueId().equals(current.getDriverUuid())) {
                    player.sendMessage(MM.deserialize("<red>Sit in the driver's seat of the towing vehicle first."));
                    return true;
                }
                if (current.getTowedVehicleUuid() != null) {
                    player.sendMessage(MM.deserialize("<yellow>Already towing a vehicle. Run <white>/cv unload</white> first."));
                    return true;
                }
                boolean isFlatbed = current.getTemplate().isFlatbedCarrier();
                double maxDistSq = isFlatbed ? 144.0 : 64.0;
                for (ActiveVehicle other : vehicleManager.getActiveVehicles()) {
                    if (other.getVehicleUuid().equals(current.getVehicleUuid()) || other.isShowroomDisplay() || other.isTestDrive()) continue;
                    if (other.getLocation().getWorld() != current.getLocation().getWorld()) continue;
                    if (other.getLocation().distanceSquared(current.getLocation()) < maxDistSq) {
                        if (isFlatbed && other.getTemplate().stats().hitboxLength() > current.getTemplate().flatbed().maxVehicleLength()) {
                            player.sendMessage(MM.deserialize("<red>That vehicle is too long for this flatbed deck (max <white>"
                                    + String.format("%.1f", current.getTemplate().flatbed().maxVehicleLength()) + " blocks</white>)."));
                            return true;
                        }
                        OwnedVehicle otherOv = other.getOwnedVehicle();
                        Garage otherG = vehicleManager.getGarage(otherOv.getGarageName()).orElse(null);
                        boolean isPoliceOrAdmin = CityPermissions.isPolice(player) || CityPermissions.isAdmin(player);
                        boolean hasOwnAccess = CityPermissions.hasVehicleAccess(player, otherOv, otherG, GaragePermission.RIDE);
                        if (otherOv.isWheelClamped()) {
                            if (!isPoliceOrAdmin && !CityPermissions.isTowAuthorized(player, CityPermissions.TOW_IMPOUND_DROPOFF)) {
                                player.sendMessage(MM.deserialize("<red>Only police or authorized tow trucks can tow a wheel-clamped vehicle."));
                                return true;
                            }
                            if (player.getUniqueId().equals(otherOv.getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
                                player.sendMessage(MM.deserialize("<red>You cannot tow your own wheel-clamped vehicle."));
                                return true;
                            }
                        } else if (!hasOwnAccess && !isPoliceOrAdmin) {
                            Player ownerOnline = otherOv.getOwnerUuid() != null ? Bukkit.getPlayer(otherOv.getOwnerUuid()) : null;
                            if (ownerOnline != null && ownerOnline.isOnline() && enforcementManager != null) {
                                enforcementManager.createTowRequest(player, ownerOnline, other, current);
                            } else {
                                player.sendMessage(MM.deserialize("<red>🔒 This vehicle is not wheel-clamped and its owner is offline. Police must clamp it before it can be towed."));
                            }
                            return true;
                        }
                        vehicleManager.clearTowLinks(current);
                        vehicleManager.clearTowLinks(other);
                        current.setTowedVehicleUuid(other.getVehicleUuid());
                        other.setTowingVehicleUuid(current.getVehicleUuid());
                        if (isFlatbed) {
                            current.setTowLoadProgress(0f);
                            current.setTowUnloading(false);
                            player.playSound(current.getLocation(), org.bukkit.Sound.BLOCK_CHAIN_PLACE, 0.8f, 1.0f);
                            player.sendMessage(MM.deserialize("<green>🪝 Winching <gold><name></gold> up onto the flatbed deck!",
                                    Placeholder.unparsed("name", otherOv.getCustomName() != null ? otherOv.getCustomName() : otherOv.getTemplateId())));
                        } else {
                            player.sendMessage(MM.deserialize("<green>🔗 Hitched <gold><name></gold> to your tow bar!",
                                    Placeholder.unparsed("name", otherOv.getCustomName() != null ? otherOv.getCustomName() : otherOv.getTemplateId())));
                        }
                        return true;
                    }
                }
                player.sendMessage(MM.deserialize("<yellow>No eligible vehicle within " + (isFlatbed ? "12" : "8") + " blocks to load."));
            }
            case "unhitch", "unload" -> {
                ActiveVehicle current = vehicleManager.getVehicleForPassenger(player).orElse(null);
                if (current != null && current.getTowedVehicleUuid() != null) {
                    ActiveVehicle towed = vehicleManager.getActiveVehicle(current.getTowedVehicleUuid()).orElse(null);
                    boolean inImpoundZone = enforcementManager != null
                            && enforcementManager.isInAnyImpoundRegion(current.getLocation(), worldGuardBridge, plugin.getConfig());
                    if (inImpoundZone && towed != null && CityPermissions.isTowAuthorized(player, CityPermissions.TOW_IMPOUND_DROPOFF)) {
                        OwnedVehicle towedOv = towed.getOwnedVehicle();
                        boolean clamped = towedOv.isWheelClamped();
                        boolean isPoliceOrAdmin = CityPermissions.isPolice(player) || CityPermissions.isAdmin(player);
                        if (!clamped && !isPoliceOrAdmin) {
                            vehicleManager.clearTowLinks(current);
                            player.sendMessage(MM.deserialize("<yellow>Unloaded <white>" + towedOv.getLicensePlate()
                                    + "</white> (not wheel-clamped by police — no impound or tow reward issued)."));
                        } else {
                            var zone = enforcementManager.findImpoundZone(current.getLocation()).orElse(null);
                            vehicleManager.clearTowLinks(current);
                            boolean isSelf = player.getUniqueId().equals(towedOv.getOwnerUuid());
                            double payout = isSelf ? 0.0 : enforcementManager.getTowDropoffReward(plugin.getConfig());
                            vehicleManager.impoundVehicle(towedOv, "Towed to Impound Lot by " + player.getName(), 0L, zone != null ? zone.id() : null);
                            if (payout > 0.0) economy.deposit(player, payout);
                            if (auditLog != null) auditLog.log(player, "TOW_IMPOUND_DROPOFF", towedOv, String.format("payout=%.2f self=%s", payout, isSelf));
                            player.sendMessage(MM.deserialize("<gold>🪝 Impounded <white>" + towedOv.getLicensePlate()
                                    + "</white> at the Impound Lot!"
                                    + (payout > 0.0 ? " Tow payout: <green>" + economy.format(payout) + "</green>." : " <gray>(No payout for own vehicle)")));
                            player.playSound(current.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.85f, 1.1f);
                        }
                    } else if (current.getTemplate().isFlatbedCarrier()) {
                        current.setTowUnloading(true);
                        player.playSound(current.getLocation(), org.bukkit.Sound.BLOCK_PISTON_CONTRACT, 0.75f, 0.8f);
                        player.sendMessage(MM.deserialize("<yellow>🪝 Winching vehicle down the flatbed ramp..."));
                    } else {
                        vehicleManager.clearTowLinks(current);
                        towed = null;
                        player.sendMessage(MM.deserialize("<yellow>⛓ Unhitched towed vehicle."));
                    }
                } else {
                    player.sendMessage(MM.deserialize("<gray>No vehicle is currently hitched or loaded."));
                }
            }
            case "signal", "blinker", "blinkers" -> {
                ActiveVehicle current = vehicleManager.getVehicleForPassenger(player).orElse(null);
                if (current == null || !player.getUniqueId().equals(current.getDriverUuid())) {
                    player.sendMessage(MM.deserialize("<red>Sit in the driver's seat to use turn signals."));
                    return true;
                }
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /cv signal <left|right|hazard|off>"));
                    return true;
                }
                String mode = args[1].toLowerCase(Locale.ROOT);
                int sig = switch (mode) {
                    case "left", "l" -> -1;
                    case "right", "r" -> 1;
                    case "hazard", "hazards", "both" -> 2;
                    case "off", "clear", "none" -> 0;
                    default -> -99;
                };
                if (sig == -99) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /cv signal <left|right|hazard|off>"));
                    return true;
                }
                current.setTurnSignal(sig);
                String labelTxt = switch (sig) {
                    case -1 -> "<yellow>◀ Left turn signal ON</yellow>";
                    case 1 -> "<yellow>▶ Right turn signal ON</yellow>";
                    case 2 -> "<gold>⚠ Hazard lights ON</gold>";
                    default -> "<gray>Turn signals OFF</gray>";
                };
                player.sendMessage(MM.deserialize(labelTxt));
            }
            case "dump", "tip" -> {
                ActiveVehicle current = findTargetVehicle(player, 6.0);
                if (current == null) {
                    player.sendMessage(MM.deserialize("<red>Sit in or stand near a dump truck."));
                    return true;
                }
                boolean hasDumpBed = current.getTemplate().visual() instanceof com.cityvehicles.model.VisualSpec.ItemParts ip
                        && ip.parts().stream().anyMatch(p -> p.role() == com.cityvehicles.model.BoneRole.DUMP_BED);
                if (!hasDumpBed) {
                    player.sendMessage(MM.deserialize("<red>This vehicle does not have a tilting dump bed."));
                    return true;
                }
                OwnedVehicle ov = current.getOwnedVehicle();
                Garage g = vehicleManager.getGarage(ov.getGarageName()).orElse(null);
                if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.RIDE) && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>You do not have permission to operate this dump bed."));
                    return true;
                }
                boolean next = !current.isDumpBedRaised();
                current.setDumpBedRaised(next);
                player.playSound(current.getLocation(),
                        next ? org.bukkit.Sound.BLOCK_PISTON_EXTEND : org.bukkit.Sound.BLOCK_PISTON_CONTRACT,
                        0.85f, 0.7f);
                player.sendMessage(MM.deserialize(next ? "<gold>▲ Raising dump bed..." : "<gray>▼ Lowering dump bed..."));
            }
            case "transfer" -> {
                if (transferManager == null) {
                    player.sendMessage(MM.deserialize("<red>Transfers are currently disabled."));
                    return true;
                }
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /v transfer <onlinePlayer>"));
                    return true;
                }
                Player recipient = Bukkit.getPlayerExact(args[1]);
                if (recipient == null) {
                    player.sendMessage(MM.deserialize("<red>Specify an online player to transfer this vehicle to."));
                    return true;
                }
                ActiveVehicle target = findTargetVehicle(player, 8.0);
                if (target == null) {
                    player.sendMessage(MM.deserialize("<red>Sit in or stand within 8 blocks of the vehicle you want to transfer."));
                    return true;
                }
                if (target.isTestDrive() || target.isShowroomDisplay() || target.isAmbientTraffic() || target.isAutonomousTransit()) {
                    player.sendMessage(MM.deserialize("<red>Cannot transfer a demo, showroom, or transit vehicle."));
                    return true;
                }
                transferManager.offerTransfer(player, recipient, target.getOwnedVehicle());
            }
            case "temptransfer", "lend", "rentout" -> {
                if (transferManager == null) {
                    player.sendMessage(MM.deserialize("<red>Temporary transfers are currently disabled."));
                    return true;
                }
                if (args.length < 3) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /v temptransfer <onlinePlayer> <duration: e.g. 30m, 12h, 7d, 2w, 1mo>"));
                    return true;
                }
                Player recipient = Bukkit.getPlayerExact(args[1]);
                if (recipient == null) {
                    player.sendMessage(MM.deserialize("<red>Specify an online player to lend this vehicle to."));
                    return true;
                }
                long durationMs = TransferManager.parseDurationMs(args[2]);
                if (durationMs <= 0L) {
                    player.sendMessage(MM.deserialize("<red>Invalid duration. Use examples like <yellow>30m</yellow>, <yellow>12h</yellow>, <yellow>7d</yellow>, <yellow>2w</yellow>, or <yellow>1mo</yellow>."));
                    return true;
                }
                ActiveVehicle target = findTargetVehicle(player, 8.0);
                if (target == null) {
                    player.sendMessage(MM.deserialize("<red>Sit in or stand within 8 blocks of the vehicle you want to lend."));
                    return true;
                }
                if (target.isTestDrive() || target.isShowroomDisplay() || target.isAmbientTraffic() || target.isAutonomousTransit()) {
                    player.sendMessage(MM.deserialize("<red>Cannot lend a demo, showroom, or transit vehicle."));
                    return true;
                }
                transferManager.offerTempTransfer(player, recipient, target.getOwnedVehicle(), durationMs);
            }
            case "recall" -> {
                if (transferManager == null) {
                    player.sendMessage(MM.deserialize("<red>Temporary transfers are currently disabled."));
                    return true;
                }
                String query = args.length >= 2 ? args[1].trim() : null;
                if (query == null) {
                    ActiveVehicle target = findTargetVehicle(player, 8.0);
                    if (target != null) query = target.getOwnedVehicle().getLicensePlate();
                }
                if (query == null || query.isBlank()) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /v recall <plate|id> <gray>(or stand near the vehicle)"));
                    return true;
                }
                transferManager.recallVehicle(player, query);
            }
            case "return" -> {
                if (transferManager == null) {
                    player.sendMessage(MM.deserialize("<red>Temporary transfers are currently disabled."));
                    return true;
                }
                String query = args.length >= 2 ? args[1].trim() : null;
                if (query == null) {
                    ActiveVehicle target = findTargetVehicle(player, 8.0);
                    if (target != null) query = target.getOwnedVehicle().getLicensePlate();
                }
                if (query == null || query.isBlank()) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /v return <plate|id> <gray>(or stand near the vehicle)"));
                    return true;
                }
                transferManager.returnVehicle(player, query);
            }
            case "transfers" -> {
                if (guiManager != null) {
                    guiManager.openTransfersMenu(player);
                }
            }
            case "forsale" -> {
                if (showroomListingManager == null) {
                    player.sendMessage(MM.deserialize("<red>Showroom listings are currently disabled."));
                    return true;
                }
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /v forsale <price [corp:<name>] | cancel>"));
                    return true;
                }
                if ("cancel".equalsIgnoreCase(args[1]) || "off".equalsIgnoreCase(args[1]) || "remove".equalsIgnoreCase(args[1])) {
                    ActiveVehicle target = findTargetVehicle(player, 8.0);
                    if (target == null) {
                        player.sendMessage(MM.deserialize("<red>Sit in or stand within 8 blocks of your listed vehicle to cancel its listing."));
                        return true;
                    }
                    showroomListingManager.cancelListing(player, target.getOwnedVehicle().getVehicleUuid());
                    return true;
                }
                double price;
                try {
                    price = Double.parseDouble(args[1]);
                } catch (NumberFormatException e) {
                    player.sendMessage(MM.deserialize("<red>Invalid price. Usage: <yellow>/v forsale <price> [corp:<name>]"));
                    return true;
                }
                String corpName = null;
                if (args.length >= 3 && args[2].toLowerCase(Locale.ROOT).startsWith("corp:")) {
                    corpName = args[2].substring(5).trim();
                }
                ActiveVehicle target = findTargetVehicle(player, 8.0);
                if (target == null) {
                    player.sendMessage(MM.deserialize("<red>Sit in or stand within 8 blocks of the vehicle you want to put for sale."));
                    return true;
                }
                showroomListingManager.listForSale(player, target, price, corpName, plugin.getConfig());
            }
            case "accept" -> {
                if (enforcementManager != null && enforcementManager.hasPendingTowRequest(player.getUniqueId())) {
                    var reqOpt = enforcementManager.consumePendingTowRequest(player.getUniqueId());
                    if (reqOpt.isPresent()) {
                        var req = reqOpt.get();
                        ActiveVehicle target = vehicleManager.getActiveVehicle(req.vehicleUuid()).orElse(null);
                        ActiveVehicle towTruck = vehicleManager.getActiveVehicle(req.towVehicleUuid()).orElse(null);
                        Player towDriver = Bukkit.getPlayer(req.towDriverUuid());
                        if (target == null || towTruck == null || target.getLocation().getWorld() != towTruck.getLocation().getWorld()
                                || target.getLocation().distanceSquared(towTruck.getLocation()) > 256.0) {
                            player.sendMessage(MM.deserialize("<red>Tow request expired — vehicles moved too far apart."));
                            return true;
                        }
                        vehicleManager.clearTowLinks(towTruck);
                        vehicleManager.clearTowLinks(target);
                        towTruck.setTowedVehicleUuid(target.getVehicleUuid());
                        target.setTowingVehicleUuid(towTruck.getVehicleUuid());
                        if (towTruck.getTemplate().isFlatbedCarrier()) {
                            towTruck.setTowLoadProgress(0f);
                            towTruck.setTowUnloading(false);
                        }
                        MessageService.sendOrFallback(messageService, player, "tow-consent-accepted",
                                Map.of("plate", req.plate()),
                                "<green>✔ Tow permission granted for <gold>%plate%</gold>!");
                        if (towDriver != null && towDriver.isOnline()) {
                            towDriver.sendMessage(MM.deserialize("<green>✔ <white>" + MessageService.escape(player.getName())
                                    + "</white> approved towing <gold>" + MessageService.escape(req.plate()) + "</gold>!"));
                        }
                    }
                    return true;
                }
                if (transferManager != null && transferManager.hasPendingOffer(player.getUniqueId())) {
                    transferManager.acceptPendingOffer(player);
                    return true;
                }
                if (mechanicInvoiceManager != null && mechanicInvoiceManager.acceptInvoice(player)) {
                    return true;
                }
                player.sendMessage(MM.deserialize("<gray>No active transfer offer, tow request, or invoice to accept."));
            }
            case "paint", "color", "tint" -> {
                if (!CityPermissions.canPaintVehicle(player)) {
                    MessageService.sendOrFallback(messageService, player, "artist-required",
                            Map.of(), "<red>🎨 Only players with <gray>cityvehicles.artist</gray> can repaint vehicles.");
                    return true;
                }
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /cv paint <#RRGGBB|reset>"));
                    return true;
                }
                ActiveVehicle target = findTargetVehicle(player, 6.0);
                if (target == null) {
                    player.sendMessage(MM.deserialize("<red>Sit in or stand within 6 blocks of your vehicle to paint it."));
                    return true;
                }
                OwnedVehicle ov = target.getOwnedVehicle();
                Garage g = vehicleManager.getGarage(ov.getGarageName()).orElse(null);
                if (ov.isLocked() && !CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.TUNE)
                        && !CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.UPGRADE)) {
                    player.sendMessage(MM.deserialize("<red>🔒 Unlock the vehicle before repainting it."));
                    return true;
                }

                String rawColor = args[1].trim();
                int paintRgb;
                if ("reset".equalsIgnoreCase(rawColor) || "default".equalsIgnoreCase(rawColor) || "original".equalsIgnoreCase(rawColor)) {
                    paintRgb = -1;
                } else {
                    try {
                        String hexStr = rawColor.startsWith("#") ? rawColor.substring(1) : rawColor;
                        if (hexStr.length() != 6) throw new NumberFormatException();
                        paintRgb = Integer.parseInt(hexStr, 16) & 0xFFFFFF;
                    } catch (NumberFormatException e) {
                        player.sendMessage(MM.deserialize("<red>Invalid 6-digit hex color. Example: <yellow>/cv paint #FF2200</yellow> or <yellow>/cv paint reset</yellow>"));
                        return true;
                    }
                }
                double paintCost = paintRgb >= 0 ? plugin.getConfig().getDouble("economy.paint-cost", 250.0) : 0.0;
                if (paintCost > 0.0 && !economy.withdraw(player, paintCost)) {
                    player.sendMessage(MM.deserialize("<red>Repainting costs <gold>" + economy.format(paintCost) + "</gold>."));
                    return true;
                }
                vehicleManager.getRenderer().applyPaintColor(target, paintRgb);
                vehicleManager.saveOwnedVehicle(ov);
                String safeName = ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId();
                if (paintRgb < 0) {
                    player.sendMessage(MM.deserialize("<green>🎨 Restored <gold><name></gold> to Factory Original finish!",
                            Placeholder.unparsed("name", safeName)));
                } else {
                    String hex = String.format("#%06X", paintRgb);
                    player.sendMessage(MM.deserialize("<green>🎨 Painted <gold><name></gold> <color:" + hex + ">████ " + hex + "</color>!",
                            Placeholder.unparsed("name", safeName)));
                }
            }
            case "clamp" -> policeCommands.handleClamp(player);
            case "impound" -> policeCommands.handleImpound(player, args);
            case "impoundreward" -> policeCommands.handleImpoundReward(player, args, 1);
            case "radar" -> policeCommands.handleRadar(player);
            case "loadprisoner" -> policeCommands.handleLoadPrisoner(player);
            case "unloadprisoner" -> policeCommands.handleUnloadPrisoner(player);
            case "release" -> policeCommands.handleRelease(player, args);
            case "cite" -> policeCommands.handleCite(player, args, 1);
            case "share", "shared" -> handleShareCommand(player, args);
            case "unshare" -> handleUnshareCommand(player, args);
            case "plate" -> handlePlateCommand(player, args);
            case "mechanic" -> {
                if (!CityPermissions.isMechanic(player)) {
                    player.sendMessage(MM.deserialize("<red>You do not have permission (<gray>" + CityPermissions.MECHANIC + "<red>) to open the Mechanic Workshop."));
                    return true;
                }
                ActiveVehicle nearby = findNearestAnyVehicle(player, 6.0);
                guiManager.openMechanicWorkshop(player, nearby);
            }
            case "tickets", "ticket" -> handleTicketsCommand(player, args);
            case "insurance" -> handleInsuranceCommand(player, args);
            case "register" -> handleRegisterCommand(player);
            case "engine" -> handleEngineCommand(player);
            case "rekey" -> handleRekeyCommand(player);
            case "find" -> handleFindCommand(player, args);
            case "hood" -> handleHoodCommand(player);
            case "diagnose", "diag" -> handleDiagnoseCommand(player);
            default -> player.sendMessage(MM.deserialize(
                    "<aqua>CityVehicles: <yellow>/v <guide|garage|bay|shop|fuel|paint|fx|cruise|horn|lock|lights|siren|doors|signal|dump|camera|hood|diagnose|rename|recover|hitch|unhitch|load|unload|share|unshare|plate|transfer|temptransfer|recall|return|transfers|forsale|accept|decline|tickets|insurance|register|engine|rekey|find|mechanic|clamp|impound|release|loadprisoner>"));
        }
        return true;
    }

    // =========================================================================
    // /garage (delegated to GarageCommands)
    // =========================================================================

    private boolean handleGarage(CommandSender sender, String[] args) {
        return garageCommands.handle(sender, args);
    }

    // =========================================================================
    // /fuel
    // =========================================================================

    private void handlePlayerPumpCommand(Player player, String[] args) {
        if (fuelPumpManager == null) return;
        var pumpOpt = fuelPumpManager.findNearestPump(player.getWorld().getName(), player.getX(), player.getY(), player.getZ(), 6.0);
        if (pumpOpt.isEmpty()) {
            player.sendMessage(MM.deserialize("<yellow>Stand within 6 blocks of a Gas Pump to view or configure it."));
            return;
        }
        var pump = pumpOpt.get();
        if (args.length < 2 || "info".equalsIgnoreCase(args[1])) {
            fuelPumpManager.sendPumpInfo(player, pump, economy, plugin.getConfig());
            return;
        }
        if (!com.cityvehicles.fuel.FuelPumpManager.canManagePump(player, pump)) {
            player.sendMessage(MM.deserialize("<red>Only the pump owner, a trusted player, or an admin can configure this pump."));
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        switch (action) {
            case "price" -> {
                if (args.length < 3) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /v pump price <amountPerLiter>"));
                    return;
                }
                double price = Math.max(0.0, parseDouble(args[2], -1.0));
                fuelPumpManager.updatePumpConfig(pump, price, null, null, null, null);
                player.sendMessage(MM.deserialize("<green>⛽ Set pump price to <gold>" + economy.format(price) + "/L</gold>."));
            }
            case "corp" -> {
                if (args.length < 3) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /v pump corp <corpName|none>"));
                    return;
                }
                fuelPumpManager.updatePumpConfig(pump, null, args[2], null, null, null);
                player.sendMessage(MM.deserialize("<green>⛽ Updated pump corporation payout to <gold>" + args[2] + "</gold>."));
            }
            case "free" -> {
                boolean next = args.length >= 3 ? "on".equalsIgnoreCase(args[2]) || "true".equalsIgnoreCase(args[2]) : !pump.freeForTrusted();
                fuelPumpManager.updatePumpConfig(pump, null, null, next, null, null);
                player.sendMessage(MM.deserialize("<green>⛽ Free fuel for trusted players: " + (next ? "<green>ON" : "<red>OFF")));
            }
            case "trust" -> {
                if (args.length < 4) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /v pump trust <add|remove> <player>"));
                    return;
                }
                OfflinePlayer target = Bukkit.getOfflinePlayer(args[3]);
                if (target.getUniqueId() == null) return;
                if ("add".equalsIgnoreCase(args[2])) {
                    fuelPumpManager.updatePumpConfig(pump, null, null, null, target.getUniqueId(), null);
                    player.sendMessage(MM.deserialize("<green>✔ Added <white>" + args[3] + "</white> as a trusted pump operator."));
                } else if ("remove".equalsIgnoreCase(args[2])) {
                    fuelPumpManager.updatePumpConfig(pump, null, null, null, null, target.getUniqueId());
                    player.sendMessage(MM.deserialize("<yellow>✖ Removed <white>" + args[3] + "</white> from trusted pump operators."));
                }
            }
            default -> player.sendMessage(MM.deserialize("<yellow>Usage: /v pump <info|price <amt>|corp <name|none>|trust <add|remove> <player>|free <on|off>>"));
        }
    }

    private void handlePlayerChargerCommand(Player player, String[] args) {
        if (evChargerManager == null) return;
        var chOpt = evChargerManager.findNearestCharger(player.getWorld().getName(), player.getX(), player.getY(), player.getZ(), 6.0);
        if (chOpt.isEmpty()) {
            player.sendMessage(MM.deserialize("<yellow>Stand within 6 blocks of an EV Charging Station to view or configure it."));
            return;
        }
        var ch = chOpt.get();
        if (args.length < 2 || "info".equalsIgnoreCase(args[1])) {
            evChargerManager.sendChargerInfo(player, ch);
            return;
        }
        if (!com.cityvehicles.fuel.EvChargerManager.canManageCharger(player, ch)) {
            player.sendMessage(MM.deserialize("<red>Only the charger owner, a trusted friend, or an admin can configure this charger."));
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        switch (action) {
            case "price" -> {
                if (args.length < 3) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /v charger price <amountPerUnit>"));
                    return;
                }
                double price = Math.max(0.0, parseDouble(args[2], 0.0));
                evChargerManager.updateChargerConfig(ch, price, null, null, null, null);
                player.sendMessage(MM.deserialize("<aqua>⚡ Set EV charger fee to <gold>" + economy.format(price) + "/unit</gold>."));
            }
            case "corp" -> {
                if (args.length < 3) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /v charger corp <corpName|none>"));
                    return;
                }
                evChargerManager.updateChargerConfig(ch, null, args[2], null, null, null);
                player.sendMessage(MM.deserialize("<aqua>⚡ Updated EV charger corporation payout to <gold>" + args[2] + "</gold>."));
            }
            case "free" -> {
                boolean next = args.length >= 3 ? "on".equalsIgnoreCase(args[2]) || "true".equalsIgnoreCase(args[2]) : !ch.freeForNetwork();
                evChargerManager.updateChargerConfig(ch, null, null, next, null, null);
                player.sendMessage(MM.deserialize("<aqua>⚡ Free charging for network/friends: " + (next ? "<green>ON" : "<red>OFF")));
            }
            case "trust" -> {
                if (args.length < 4) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /v charger trust <add|remove> <player>"));
                    return;
                }
                OfflinePlayer target = Bukkit.getOfflinePlayer(args[3]);
                if (target.getUniqueId() == null) return;
                if ("add".equalsIgnoreCase(args[2])) {
                    evChargerManager.updateChargerConfig(ch, null, null, null, target.getUniqueId(), null);
                    player.sendMessage(MM.deserialize("<green>✔ Added <white>" + args[3] + "</white> for free/trusted EV charging."));
                } else if ("remove".equalsIgnoreCase(args[2])) {
                    evChargerManager.updateChargerConfig(ch, null, null, null, null, target.getUniqueId());
                    player.sendMessage(MM.deserialize("<yellow>✖ Removed <white>" + args[3] + "</white> from trusted EV charger friends."));
                }
            }
            default -> player.sendMessage(MM.deserialize("<yellow>Usage: /v charger <info|price <amt>|corp <name|none>|trust <add|remove> <player>|free <on|off>>"));
        }
    }

    private boolean handleFuel(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) return true;
        if (!CityPermissions.isAdmin(player)) {
            player.sendMessage(MM.deserialize("<red>The Fuel & Utility Shop is admin-only. Buy fuel from <yellow>Gas Pumps</yellow> or craft <yellow>Minetorio Gasoline</yellow>!"));
            return true;
        }
        if (args.length > 0 && "fill".equalsIgnoreCase(args[0])) {
            ItemStack held = player.getInventory().getItemInMainHand();
            if (itemManager.getItemKind(held) != VehicleItemManager.ItemKind.JERRYCAN) {
                player.sendMessage(MM.deserialize("<red>Hold a Fuel Jerrycan in your main hand to refill it."));
                return true;
            }
            double cur = itemManager.getJerrycanLiters(held);
            double max = itemManager.getJerrycanMaxLiters(held);
            double needed = Math.max(0.0, max - cur);
            if (needed <= 0.05) {
                player.sendMessage(MM.deserialize("<green>Your Jerrycan is already full!"));
                return true;
            }
            String type = itemManager.getJerrycanFuelType(held);
            double pricePerLiter = plugin.getConfig().getDouble("fuel.types." + type + ".price-per-liter",
                    plugin.getConfig().getDouble("fuel.price-per-liter", 3.50));
            double totalCost = needed * pricePerLiter;
            if (totalCost > 0.0 && !economy.withdraw(player, totalCost)) {
                player.sendMessage(MM.deserialize("<red>Refilling " + String.format("%.1fL", needed)
                        + " costs <gold>" + economy.format(totalCost) + "</gold>."));
                return true;
            }
            itemManager.updateJerrycanMeta(held, type, max, max);
            player.playSound(player.getLocation(), Sound.ITEM_BUCKET_FILL, 1.0f, 1.1f);
            player.sendMessage(MM.deserialize("<green>⛽ Refilled Jerrycan (<gold>" + String.format("%.1fL", max)
                    + "</gold>) for <green>" + economy.format(totalCost) + "</green>!"));
            return true;
        }
        guiManager.openFuelAndUtilityShop(player);
        return true;
    }

    // =========================================================================
    // /cvadmin (/vadmin, /cva, /vehicleadmin)
    // =========================================================================

    private ActiveVehicle findTargetVehicle(Player player, double maxRadius) {
        ActiveVehicle seated = vehicleManager.getVehicleForPassenger(player).orElse(null);
        if (seated != null) return seated;
        return findNearestAnyVehicle(player, maxRadius);
    }

    ActiveVehicle findNearestAnyVehicle(Player player, double maxRadius) {
        ActiveVehicle best = null;
        double bestDistSq = maxRadius * maxRadius;
        for (ActiveVehicle av : vehicleManager.getActiveVehicles()) {
            // Fix B5: never let police/mechanics target showroom, test-drive, NPC traffic, or transit vehicles
            if (av.isShowroomDisplay() || av.isTestDrive() || av.isAmbientTraffic() || av.isAutonomousTransit()) continue;
            if (av.getLocation().getWorld() != player.getWorld()) continue;
            double d = av.getLocation().distanceSquared(player.getLocation());
            if (d < bestDistSq) {
                bestDistSq = d;
                best = av;
            }
        }
        return best;
    }

    @Override
    public @Nullable List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        String cmd = command.getName().toLowerCase(Locale.ROOT);
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);

        if (args.length == 1) {
            List<String> base = switch (cmd) {
                case "garage", "garages", "cvgarage", "cvg" -> List.of("open", "create", "delete", "share", "unshare", "members", "rename", "transfer", "addcar");
                case "fuel", "gas", "cvfuel", "cvgas" -> List.of("shop", "fill");
                case "cvadmin", "cva", "vadmin", "vehicleadmin", "vehiclesadmin" -> List.of("spawn", "showroom", "removeshowroom", "givekey", "givefx", "giveitem", "givevoucher", "bay", "pump", "charger", "route", "road", "impoundzone", "camera", "audit", "ticket", "migrate", "reload", "impound", "release", "perf", "stats", "doctor", "backup");
                default -> {
                    List<String> vSubs = new ArrayList<>(List.of("guide", "garage", "bay", "shop", "fuel", "pump", "charger", "spawn", "key", "paint", "fx", "repair", "rims", "underglow", "cruise", "prefs", "radio", "horn", "lock", "lights", "siren", "doors", "signal", "dump", "hood", "diagnose", "rename", "recover", "hitch", "unhitch", "load", "unload", "share", "unshare", "shared", "plate", "transfer", "temptransfer", "recall", "return", "transfers", "forsale", "tickets", "insurance", "register", "engine", "rekey", "find", "accept", "decline"));
                    if (CityPermissions.isMechanic(sender)) {
                        vSubs.add("mechanic");
                    }
                    if (CityPermissions.isPolice(sender)) {
                        vSubs.add("clamp");
                        vSubs.add("ticket");
                        vSubs.add("cite");
                        vSubs.add("radar");
                        vSubs.add("impound");
                        vSubs.add("impoundreward");
                        vSubs.add("release");
                        vSubs.add("loadprisoner");
                        vSubs.add("unloadprisoner");
                    }
                    yield vSubs;
                }
            };
            return filterPrefix(base, prefix);
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2) {
            if ("paint".equals(sub) || "color".equals(sub) || "tint".equals(sub)) {
                return filterPrefix(List.of("#D32F2F", "#1976D2", "#388E3C", "#FBC02D", "#F57C00", "#8E24AA", "#ECEFF1", "#212121", "reset"), prefix);
            }
            if ("rims".equals(sub) || "rim".equals(sub) || "wheels".equals(sub)) {
                return filterPrefix(vehicleManager.getAllRimDesigns().stream().map(RimDesign::id).sorted().toList(), prefix);
            }
            if ("underglow".equals(sub) || "neon".equals(sub)) {
                List<String> opts = new ArrayList<>(UnderglowPreset.allIds());
                opts.add("toggle");
                return filterPrefix(opts, prefix);
            }
            if ("lights".equals(sub)) {
                return filterPrefix(List.of("on", "off", "color"), prefix);
            }
            if ("spawn".equals(sub)) {
                return filterPrefix(vehicleManager.getTemplateRegistryMap().keySet(), prefix);
            }
            if ("showroom".equals(sub)) {
                List<String> opts = new ArrayList<>(vehicleManager.getTemplateRegistryMap().keySet());
                opts.addAll(List.of("hide", "show", "toggle"));
                return filterPrefix(opts, prefix);
            }
            if ("fx".equals(sub) || "wrap".equals(sub)) {
                List<String> opts = new ArrayList<>(VipFxWrap.allIds());
                opts.add("none");
                return filterPrefix(opts, prefix);
            }
            if ("cruise".equals(sub) || "limiter".equals(sub)) {
                return filterPrefix(List.of("off", "30", "50", "60", "80", "100"), prefix);
            }
            if ("prefs".equals(sub) || "preferences".equals(sub) || "settings".equals(sub)) {
                return filterPrefix(List.of("unit", "hud", "radio", "engine"), prefix);
            }
            if ("siren".equals(sub) || "sirens".equals(sub)) {
                return filterPrefix(com.cityvehicles.model.SirenMode.allIds(), prefix);
            }
            if ("radio".equals(sub)) {
                List<String> opts = new ArrayList<>();
                if (radioManager != null) {
                    for (var st : radioManager.getStations()) opts.add(st.id());
                } else {
                    opts.addAll(List.of("ovo_hiphop", "city_pop", "arcade_nbs", "minecraft_fm", "chill_lofi"));
                }
                opts.add("skip");
                opts.add("off");
                opts.add("mute");
                return filterPrefix(opts, prefix);
            }
            if ("shared".equals(sub)) {
                return filterPrefix(List.of("gui"), prefix);
            }
            if ("bay".equals(sub)) {
                if (isAdminCmd(cmd)) {
                    return filterPrefix(List.of("set", "remove", "list"), prefix);
                }
                if (garageBayManager != null) {
                    return filterPrefix(garageBayManager.getBays().stream().map(GarageBayManager.BayLocation::name).toList(), prefix);
                }
            }
            if ("pump".equals(sub) || "charger".equals(sub)) {
                return filterPrefix(isAdminCmd(cmd)
                        ? List.of("add", "remove", "list")
                        : List.of("info", "price", "corp", "trust", "free"), prefix);
            }
            if ("repair".equals(sub)) {
                return filterPrefix(List.of("full", "engine", "body", "tires", "battery"), prefix);
            }
            if ("signal".equals(sub) || "blinker".equals(sub) || "blinkers".equals(sub)) {
                return filterPrefix(List.of("left", "right", "hazard", "off"), prefix);
            }
            if ("transfer".equals(sub) || "temptransfer".equals(sub) || "givevoucher".equals(sub) || "givekey".equals(sub) || "givefx".equals(sub) || "share".equals(sub)) {
                return null; // Bukkit player name completion
            }
            if ("forsale".equals(sub)) {
                return filterPrefix(List.of("cancel"), prefix);
            }
            if (("recall".equals(sub) || "return".equals(sub)) && transferManager != null && sender instanceof Player p) {
                List<String> ids = new ArrayList<>();
                for (TempTransfer t : transferManager.getActiveForPlayer(p.getUniqueId())) {
                    if (t.plate != null) ids.add(t.plate);
                    ids.add(t.shortId());
                }
                return filterPrefix(ids, prefix);
            }
            if ("giveitem".equals(sub) && isAdminCmd(cmd)) {
                return null; // Bukkit player name completion
            }
            if ("impoundzone".equals(sub) && isAdminCmd(cmd)) {
                return filterPrefix(List.of("create", "remove", "list"), prefix);
            }
            if ("camera".equals(sub) && isAdminCmd(cmd)) {
                return filterPrefix(List.of("create", "remove", "list"), prefix);
            }
            if ("tickets".equals(sub) || "ticket".equals(sub)) {
                if (isAdminCmd(cmd)) {
                    return filterPrefix(List.of("waive"), prefix);
                }
                if ("ticket".equals(sub) && CityPermissions.hasPoliceAction(sender, CityPermissions.POLICE_TICKET)) {
                    List<String> opts = new ArrayList<>();
                    opts.add("nearby");
                    for (OwnedVehicle ov : vehicleManager.getAllOwnedVehicles()) {
                        if (ov.getLicensePlate() != null) opts.add(ov.getLicensePlate());
                    }
                    return filterPrefix(opts, prefix);
                }
                return filterPrefix(List.of("gui", "list", "pay"), prefix);
            }
            if ("impound".equals(sub) && !isAdminCmd(cmd) && CityPermissions.hasPoliceAction(sender, CityPermissions.POLICE_IMPOUND)) {
                return filterPrefix(List.of("reward", "1h", "6h", "24h", "7d"), prefix);
            }
            if ("insurance".equals(sub)) {
                return filterPrefix(List.of("buy", "claim"), prefix);
            }
            if ("plate".equals(sub)) {
                return filterPrefix(List.of("set", "style"), prefix);
            }
            if ("route".equals(sub)) {
                return filterPrefix(List.of("create", "addpoint", "addstation", "list", "spawn", "stop", "delete", "save"), prefix);
            }
            if ("road".equals(sub)) {
                return filterPrefix(List.of("wand", "node", "connect", "stop", "speed", "list", "clear", "toggle", "status"), prefix);
            }
            if ("open".equals(sub) || "delete".equals(sub) || "members".equals(sub) || "addcar".equals(sub)) {
                if (sender instanceof Player p) {
                    return filterPrefix(vehicleManager.getAccessibleGarages(p.getUniqueId()).stream().map(Garage::getName).toList(), prefix);
                }
            }
        }
        if (args.length == 3) {
            String arg1 = args[1].toLowerCase(Locale.ROOT);
            if ("prefs".equals(sub) || "preferences".equals(sub) || "settings".equals(sub)) {
                if ("unit".equals(arg1)) return filterPrefix(List.of("kmh", "mph"), prefix);
                if ("hud".equals(arg1)) return filterPrefix(List.of("full", "compact", "minimal"), prefix);
                if ("radio".equals(arg1)) return filterPrefix(List.of("on", "off"), prefix);
                if ("engine".equals(arg1)) return filterPrefix(List.of("on", "off"), prefix);
            }
            if ("givefx".equals(sub)) {
                return filterPrefix(VipFxWrap.allIds(), prefix);
            }
            if ("lights".equals(sub) && ("color".equals(arg1) || "tint".equals(arg1))) {
                return filterPrefix(HeadlightTint.allIds(), prefix);
            }
            if ("plate".equals(sub) && "style".equals(arg1)) {
                return filterPrefix(LicensePlateStyle.allIds(), prefix);
            }
            if ("giveitem".equals(sub) && isAdminCmd(cmd)) {
                return filterPrefix(VehicleItemManager.allToolItemIds(), prefix);
            }
            if ("pump".equals(sub) && "add".equals(arg1)) {
                return filterPrefix(List.of("GASOLINE", "DIESEL", "AVIATION_JET"), prefix);
            }
            if ("givevoucher".equals(sub) || "givekey".equals(sub)) {
                return filterPrefix(vehicleManager.getTemplateRegistryMap().keySet(), prefix);
            }
            if ("share".equals(sub)) {
                return (!cmd.contains("garage") && !"cvg".equals(cmd)) ? null : filterPrefix(List.of("member", "manager", "default"), prefix);
            }
            if ("spawn".equals(sub) && isAdminCmd(cmd)) {
                return null;
            }
            if ("temptransfer".equals(sub)) {
                return filterPrefix(List.of("30m", "1h", "12h", "1d", "3d", "7d", "2w", "1mo"), prefix);
            }
            if (("tickets".equals(sub) || "ticket".equals(sub)) && !isAdminCmd(cmd) && "pay".equals(arg1)
                    && ticketManager != null && sender instanceof Player p) {
                List<String> ids = new ArrayList<>();
                ids.add("all");
                for (var t : ticketManager.outstandingForOwner(p.getUniqueId())) {
                    ids.add(String.valueOf(t.id()));
                }
                return filterPrefix(ids, prefix);
            }
            if ("impoundzone".equals(sub) && isAdminCmd(cmd) && "remove".equals(arg1) && enforcementManager != null) {
                return filterPrefix(enforcementManager.getImpoundZones().stream().map(EnforcementManager.ImpoundZone::id).toList(), prefix);
            }
            if ("camera".equals(sub) && isAdminCmd(cmd) && "remove".equals(arg1) && enforcementManager != null) {
                return filterPrefix(enforcementManager.getSpeedCameras().stream().map(EnforcementManager.SpeedCamera::id).toList(), prefix);
            }
            if ("bay".equals(sub) && isAdminCmd(cmd) && "remove".equals(arg1) && garageBayManager != null) {
                return filterPrefix(garageBayManager.getBays().stream().map(GarageBayManager.BayLocation::name).toList(), prefix);
            }
            if ("route".equals(sub) && isAdminCmd(cmd) && transitRouteManager != null
                    && ("addpoint".equals(arg1) || "addstation".equals(arg1) || "spawn".equals(arg1) || "delete".equals(arg1))) {
                return filterPrefix(transitRouteManager.getRoutes().stream().map(TransitRoute::id).toList(), prefix);
            }
        }
        if (args.length == 4) {
            String arg1 = args[1].toLowerCase(Locale.ROOT);
            if ("ticket".equals(sub) || "cite".equals(sub)) {
                return filterPrefix(PoliceCommands.PRESET_REASONS, prefix);
            }
            if ("pump".equals(sub) && "add".equals(arg1)) {
                return filterPrefix(List.of("corp:"), prefix);
            }
            if ("route".equals(sub) && isAdminCmd(cmd) && "spawn".equals(arg1)) {
                return filterPrefix(vehicleManager.getTemplateRegistryMap().keySet(), prefix);
            }
        }
        return List.of();
    }

    private void handleHoodCommand(Player player) {
        ActiveVehicle target = findNearestAnyVehicle(player, 6.0);
        if (target == null) {
            player.sendMessage(MM.deserialize("<yellow>Stand within 6 blocks of a vehicle to open its hood."));
            return;
        }
        if (!target.getTemplate().hasEngine()) {
            player.sendMessage(MM.deserialize("<yellow>🚲 This vehicle does not have an engine hood."));
            return;
        }
        OwnedVehicle ov = target.getOwnedVehicle();
        Garage g = vehicleManager.getGarage(ov.getGarageName()).orElse(null);
        if (ov.isLocked() && !CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.REPAIR)) {
            player.sendMessage(MM.deserialize("<red>🔒 Unlock the vehicle first."));
            return;
        }
        boolean next = !target.isHoodOpen();
        target.setHoodOpen(next);
        player.getWorld().playSound(target.getLocation(), Sound.BLOCK_IRON_TRAPDOOR_OPEN, 0.8f, next ? 0.9f : 1.2f);
        player.sendMessage(MM.deserialize(next
                ? "<yellow>🔧 Opened Hood (" + ov.getLicensePlate() + "):\n" + com.cityvehicles.repair.RepairManager.formatDiagnostics(ov)
                : "<gray>🔧 Closed Engine Hood."));
    }

    private void handleDiagnoseCommand(Player player) {
        ActiveVehicle target = vehicleManager.getVehicleForPassenger(player).orElseGet(() -> findNearestAnyVehicle(player, 6.0));
        if (target == null) {
            player.sendMessage(MM.deserialize("<yellow>Sit in or stand within 6 blocks of a vehicle."));
            return;
        }
        OwnedVehicle ov = target.getOwnedVehicle();
        var prefs = prefsManager != null
                ? prefsManager.get(player.getUniqueId())
                : com.cityvehicles.prefs.PlayerPrefsManager.PlayerPrefs.DEFAULT;
        player.sendMessage(MM.deserialize("<aqua>═══ Diagnostics: <gold>" + ov.getLicensePlate() + "</gold> ═══\n"
                + com.cityvehicles.repair.RepairManager.formatDiagnostics(ov)
                + String.format("\n<gray>HP: <white>%.0f/%.0f</white> | Fuel: <gold>%.1f/%.1fL (%s)</gold> | Odo: <aqua>%s</aqua>",
                ov.getCurrentHealth(), target.getTemplate().stats().maxHealth(),
                ov.getCurrentFuel(), ov.getEffectiveFuelTankLiters(target.getTemplate()), target.getTemplate().stats().fuelTypeId(),
                com.cityvehicles.prefs.PlayerPrefsManager.formatDistance(ov.getOdometerKm(), prefs.speedUnit()))));
    }

    private ActiveVehicle findTargetOwnedOrSeatedVehicle(Player player) {
        ActiveVehicle seated = vehicleManager.getVehicleForPassenger(player).orElse(null);
        if (seated != null && (player.getUniqueId().equals(seated.getOwnedVehicle().getOwnerUuid()) || CityPermissions.isAdmin(player))) {
            return seated;
        }
        ActiveVehicle nearest = findNearestAnyVehicle(player, 6.0);
        if (nearest != null && (player.getUniqueId().equals(nearest.getOwnedVehicle().getOwnerUuid()) || CityPermissions.isAdmin(player))) {
            return nearest;
        }
        return null;
    }

    private void handleShareCommand(Player player, String[] args) {
        ActiveVehicle target = findTargetOwnedOrSeatedVehicle(player);
        if (target == null) {
            player.sendMessage(MM.deserialize("<yellow>Sit in or stand within 6 blocks of a vehicle you own to manage shared drivers."));
            return;
        }
        OwnedVehicle ov = target.getOwnedVehicle();
        if (args.length < 2 || "shared".equalsIgnoreCase(args[0]) || "gui".equalsIgnoreCase(args[1])) {
            guiManager.openSharedDriversMenu(player, ov);
            return;
        }
        Player invited = Bukkit.getPlayerExact(args[1]);
        UUID targetUuid = invited != null ? invited.getUniqueId() : Bukkit.getOfflinePlayer(args[1]).getUniqueId();
        if (targetUuid.equals(ov.getOwnerUuid())) {
            player.sendMessage(MM.deserialize("<yellow>You already own this vehicle."));
            return;
        }
        if (ov.addSharedDriver(targetUuid)) {
            vehicleManager.saveOwnedVehicle(ov);
            player.sendMessage(MM.deserialize("<green>✔ Added <gold>" + args[1] + "</gold> as a shared driver on <white>" + ov.getLicensePlate() + "</white>!"));
            if (invited != null) {
                invited.sendMessage(MM.deserialize("<green>🔑 <gold>" + player.getName() + "</gold> shared their vehicle (<white>" + ov.getLicensePlate() + "</white>) with you!"));
            }
        } else {
            player.sendMessage(MM.deserialize("<yellow>" + args[1] + " is already a shared driver on this vehicle."));
        }
    }

    private void handleUnshareCommand(Player player, String[] args) {
        if (args.length < 2) {
            player.sendMessage(MM.deserialize("<yellow>Usage: /cv unshare <player>"));
            return;
        }
        ActiveVehicle target = findTargetOwnedOrSeatedVehicle(player);
        if (target == null) {
            player.sendMessage(MM.deserialize("<yellow>Sit in or stand within 6 blocks of a vehicle you own to remove shared drivers."));
            return;
        }
        OwnedVehicle ov = target.getOwnedVehicle();
        Player removedOnline = Bukkit.getPlayerExact(args[1]);
        UUID targetUuid = removedOnline != null ? removedOnline.getUniqueId() : Bukkit.getOfflinePlayer(args[1]).getUniqueId();
        if (ov.removeSharedDriver(targetUuid)) {
            vehicleManager.saveOwnedVehicle(ov);
            player.sendMessage(MM.deserialize("<yellow>Removed <white>" + args[1] + "</white> from shared drivers on <white>" + ov.getLicensePlate() + "</white>."));
        } else {
            player.sendMessage(MM.deserialize("<gray>" + args[1] + " was not shared on this vehicle."));
        }
    }

    private void handlePlateCommand(Player player, String[] args) {
        if (args.length >= 2 && "set".equalsIgnoreCase(args[0 + 1])) {
            if (!player.hasPermission(CityPermissions.PLATE_CUSTOM) && !CityPermissions.isAdmin(player)) {
                player.sendMessage(MM.deserialize("<red>You do not have permission (<gray>" + CityPermissions.PLATE_CUSTOM + "<red>) for vanity license plates."));
                return;
            }
            if (args.length < 3) {
                player.sendMessage(MM.deserialize("<yellow>Usage: /cv plate set <PLATE>"));
                return;
            }
            ActiveVehicle target = findTargetOwnedOrSeatedVehicle(player);
            if (target == null) {
                player.sendMessage(MM.deserialize("<yellow>Sit in or stand within 6 blocks of a vehicle you own."));
                return;
            }
            if (CityPermissions.isTitleLocked(target.getOwnedVehicle())) {
                player.sendMessage(MM.deserialize("<red>" + CityPermissions.describeTitleLock(target.getOwnedVehicle())));
                return;
            }
            if (ticketManager != null && ticketManager.outstandingCount(player.getUniqueId()) > 0 && !CityPermissions.isAdmin(player)) {
                player.sendMessage(MM.deserialize("<red>Pay your unpaid tickets (<yellow>/cv tickets</yellow>) before changing plates."));
                return;
            }
            String newPlate = args[2].trim().toUpperCase(Locale.ROOT);
            if (!newPlate.matches("^[A-Z0-9-]{3,10}$")) {
                player.sendMessage(MM.deserialize("<red>Plate must be 3–10 characters (A-Z, 0-9, or -)."));
                return;
            }
            if (vehicleManager.findVehicleByPlate(newPlate).isPresent()) {
                player.sendMessage(MM.deserialize("<red>License plate <white>" + newPlate + "</white> is already registered!"));
                return;
            }
            double fee = plugin.getConfig().getDouble("plates.vanity-fee", 1000.0);
            if (fee > 0.0 && !economy.withdraw(player, fee)) {
                player.sendMessage(MM.deserialize("<red>Vanity plates cost <gold>" + economy.format(fee) + "</gold>."));
                return;
            }
            if (fee > 0.0 && taxesBridge != null) {
                taxesBridge.depositToTreasury(player, fee, "Vanity plate: " + newPlate);
            }
            target.getOwnedVehicle().setLicensePlate(newPlate);
            vehicleManager.saveOwnedVehicle(target.getOwnedVehicle());
            vehicleManager.getRenderer().updateLicensePlateText(target);
            player.sendMessage(MM.deserialize("<green>✔ Updated license plate to <gold>" + newPlate + "</gold>!"));
            return;
        }
        if (args.length >= 2 && "style".equalsIgnoreCase(args[1])) {
            if (args.length < 3) {
                player.sendMessage(MM.deserialize("<yellow>Usage: /cv plate style <" + String.join("|", LicensePlateStyle.allIds()) + ">"));
                return;
            }
            ActiveVehicle target = findTargetOwnedOrSeatedVehicle(player);
            if (target == null) {
                player.sendMessage(MM.deserialize("<yellow>Sit in or stand within 6 blocks of a vehicle you own."));
                return;
            }
            if (CityPermissions.isTitleLocked(target.getOwnedVehicle())) {
                player.sendMessage(MM.deserialize("<red>" + CityPermissions.describeTitleLock(target.getOwnedVehicle())));
                return;
            }
            LicensePlateStyle style = LicensePlateStyle.fromId(args[2]);
            double fee = style.id().equalsIgnoreCase(target.getOwnedVehicle().getPlateStyle()) ? 0.0 : style.defaultPrice();
            if (fee > 0.0 && !CityPermissions.isAdmin(player) && !economy.withdraw(player, fee)) {
                player.sendMessage(MM.deserialize("<red>Plate style costs <gold>" + economy.format(fee) + "</gold>."));
                return;
            }
            target.getOwnedVehicle().setPlateStyle(style.id());
            vehicleManager.saveOwnedVehicle(target.getOwnedVehicle());
            vehicleManager.getRenderer().applyPlateStyle(target);
            MessageService.sendOrFallback(messageService, player, "plate-style-applied",
                    Map.of("style", style.displayName()),
                    "<green>🪪 License plate style set to <gold>%style%</gold>.");
            return;
        }
        if (args.length < 2) {
            player.sendMessage(MM.deserialize("<yellow>Usage: /cv plate <ABC-1234>  |  /cv plate set <NEWPLATE>"));
            return;
        }
        policeCommands.handlePlateLookup(player, args[1].trim());
    }

    private void handleRimsCommand(Player player, String[] args) {
        List<RimDesign> rims = vehicleManager.getAllRimDesigns().stream()
                .sorted(java.util.Comparator.comparing(RimDesign::id))
                .toList();
        if (args.length < 2) {
            String names = String.join("<gray>, </gray><white>", rims.stream().map(RimDesign::id).toList());
            MessageService.sendOrFallback(messageService, player, "rim-list",
                    Map.of("rims", names),
                    "<aqua>⚙ Available Rims: <white>" + names + "\n<gray>Usage: /cv rims <style>");
            return;
        }
        ActiveVehicle target = findTargetOwnedOrSeatedVehicle(player);
        if (target == null) {
            player.sendMessage(MM.deserialize("<yellow>Sit in or stand within 6 blocks of a vehicle you own."));
            return;
        }
        OwnedVehicle ov = target.getOwnedVehicle();
        if (CityPermissions.isTitleLocked(ov)) {
            player.sendMessage(MM.deserialize("<red>" + CityPermissions.describeTitleLock(ov)));
            return;
        }
        RimDesign rim = vehicleManager.getRimDesign(args[1].toLowerCase(Locale.ROOT)).orElse(null);
        if (rim == null) {
            player.sendMessage(MM.deserialize("<red>Unknown rim style: <white>" + MessageService.escape(args[1]) + "</white>."));
            return;
        }
        double cost = rim.id().equalsIgnoreCase(ov.getRimDesignId()) ? 0.0 : rim.price();
        if (cost > 0.0 && !CityPermissions.isAdmin(player) && !economy.withdraw(player, cost)) {
            player.sendMessage(MM.deserialize("<red>Insufficient funds! Need <gold>" + economy.format(cost) + "</gold>."));
            return;
        }
        ov.setRimDesignId(rim.id());
        vehicleManager.saveOwnedVehicle(ov);
        vehicleManager.getRenderer().applyRimDesign(target, rim.id());
        player.playSound(player.getLocation(), Sound.BLOCK_SMITHING_TABLE_USE, 0.9f, 1.3f);
        MessageService.sendOrFallback(messageService, player, "rim-applied",
                Map.of("rim", rim.displayName()),
                "<green>⚙ Installed <gold>%rim%</gold> rims!");
    }

    private void handleUnderglowCommand(Player player, String[] args) {
        ActiveVehicle target = findTargetOwnedOrSeatedVehicle(player);
        if (target == null) {
            player.sendMessage(MM.deserialize("<yellow>Sit in or stand within 6 blocks of a vehicle you own."));
            return;
        }
        OwnedVehicle ov = target.getOwnedVehicle();
        if (CityPermissions.isTitleLocked(ov)) {
            player.sendMessage(MM.deserialize("<red>" + CityPermissions.describeTitleLock(ov)));
            return;
        }
        if (args.length < 2 || "toggle".equalsIgnoreCase(args[1])) {
            if (ov.getUnderglowColor() == null) {
                player.sendMessage(MM.deserialize("<yellow>Usage: /cv underglow <" + String.join("|", UnderglowPreset.allIds()) + "|#RRGGBB>"));
                return;
            }
            ov.setUnderglowEnabled(!ov.isUnderglowEnabled());
            vehicleManager.saveOwnedVehicle(ov);
            MessageService.sendOrFallback(messageService, player, "underglow-toggled",
                    Map.of("state", ov.isUnderglowEnabled() ? "ON" : "OFF"),
                    "<aqua>🌈 Underglow turned <gold>%state%</gold>.");
            return;
        }
        String parsed;
        try {
            parsed = UnderglowPreset.parseColorSpec(args[1]);
        } catch (IllegalArgumentException e) {
            player.sendMessage(MM.deserialize("<red>Invalid underglow! Try: <white>" + String.join(", ", UnderglowPreset.allIds()) + "</white> or <white>#RRGGBB</white>."));
            return;
        }
        double baseCost = plugin.getConfig().getDouble("economy.underglow-cost", 500.0);
        boolean same = (parsed == null && ov.getUnderglowColor() == null)
                || (parsed != null && parsed.equalsIgnoreCase(ov.getUnderglowColor()));
        double cost = (parsed == null || same) ? 0.0 : UnderglowPreset.priceFor(parsed, baseCost);
        if (cost > 0.0 && !CityPermissions.isAdmin(player) && !economy.withdraw(player, cost)) {
            player.sendMessage(MM.deserialize("<red>Underglow costs <gold>" + economy.format(cost) + "</gold>."));
            return;
        }
        ov.setUnderglowColor(parsed);
        ov.setUnderglowEnabled(parsed != null);
        vehicleManager.saveOwnedVehicle(ov);
        String displayName = UnderglowPreset.displayNameFor(parsed);
        MessageService.sendOrFallback(messageService, player, "underglow-applied",
                Map.of("color", displayName),
                "<green>🌈 Underglow set to <gold>%color%</gold>!");
    }

    private void handleTicketsCommand(Player player, String[] args) {
        if ("ticket".equalsIgnoreCase(args[0]) && args.length >= 4 && !("pay".equalsIgnoreCase(args[1]) || "list".equalsIgnoreCase(args[1]) || "gui".equalsIgnoreCase(args[1]))) {
            policeCommands.handleCite(player, args, 1);
            return;
        }
        if (args.length >= 2 && "issue".equalsIgnoreCase(args[1])) {
            policeCommands.handleCite(player, args, 2);
            return;
        }
        if (ticketManager == null) return;
        if ((args.length < 2 || "gui".equalsIgnoreCase(args[1])) && guiManager != null) {
            guiManager.openTicketsMenu(player);
            return;
        }
        if (args.length >= 3 && "pay".equalsIgnoreCase(args[1])) {
            if ("all".equalsIgnoreCase(args[2])) {
                int paidCount = 0;
                double totalPaid = 0.0;
                for (var t : ticketManager.outstandingForOwner(player.getUniqueId())) {
                    if (ticketManager.pay(player, t.id(), economy, taxesBridge)) {
                        paidCount++;
                        totalPaid += t.amount();
                    }
                }
                MessageService.sendOrFallback(messageService, player, "tickets-paid-all",
                        Map.of("count", paidCount, "amount", economy.format(totalPaid)),
                        "<green>✔ Paid <gold>%count%</gold> ticket(s) totaling <yellow>%amount%</yellow>.");
                return;
            }
            long id = (long) parseDouble(args[2], -1);
            var tOpt = ticketManager.get(id);
            if (ticketManager.pay(player, id, economy, taxesBridge)) {
                MessageService.sendOrFallback(messageService, player, "ticket-paid",
                        Map.of("id", id, "amount", tOpt.map(r -> economy.format(r.amount())).orElse("$0.00")),
                        "<green>✔ Paid ticket <gold>#%id%</gold> (<yellow>%amount%</yellow>).");
            } else {
                player.sendMessage(MM.deserialize("<red>Could not pay ticket #" + id + " (invalid, already paid, or insufficient funds)."));
            }
            return;
        }
        var open = ticketManager.outstandingForOwner(player.getUniqueId());
        if (open.isEmpty()) {
            player.sendMessage(MM.deserialize("<green>✔ You have no unpaid tickets!"));
            return;
        }
        double total = ticketManager.outstandingTotal(player.getUniqueId());
        player.sendMessage(MM.deserialize("<gold>═══ Unpaid Tickets (" + open.size() + " — " + economy.format(total) + ") ═══"));
        for (var t : open) {
            String payBtn = MessageService.clickableButton(
                    "<green>[💳 Pay]</green>", "/cv tickets pay " + t.id(),
                    "<green>Pay ticket #" + t.id() + " (" + economy.format(t.amount()) + ")");
            player.sendMessage(MM.deserialize("<yellow>#" + t.id() + "</yellow> <white>" + t.plate()
                    + " <red>" + economy.format(t.amount()) + "</red> <gray>(" + t.reason() + ") " + payBtn));
        }
        String payAllBtn = MessageService.clickableButton(
                "<gold><bold>[💳 Pay All — " + economy.format(total) + "]</bold></gold>",
                "/cv tickets pay all", "<green>Pay all unpaid tickets at once");
        player.sendMessage(MM.deserialize("<gray>Pay individually or " + payAllBtn + "\n<dark_gray>Note: Unpaid tickets stay with whoever owned the vehicle when issued."));
    }

    private void handleInsuranceCommand(Player player, String[] args) {
        ActiveVehicle target = findTargetOwnedOrSeatedVehicle(player);
        if (target == null) { player.sendMessage(MM.deserialize("<yellow>Sit in or stand near your vehicle.")); return; }
        OwnedVehicle ov = target.getOwnedVehicle();
        long now = System.currentTimeMillis();
        if (args.length >= 2 && "buy".equalsIgnoreCase(args[1])) {
            double cost = plugin.getConfig().getDouble("insurance.policy-cost", 750.0);
            long durMs = Math.max(1L, plugin.getConfig().getLong("insurance.duration-days", 7L)) * 86_400_000L;
            if (!economy.withdraw(player, cost)) {
                player.sendMessage(MM.deserialize("<red>Insurance policy costs <gold>" + economy.format(cost) + "</gold>."));
                return;
            }
            if (taxesBridge != null) taxesBridge.depositToTreasury(player, cost, "Insurance: " + ov.getLicensePlate());
            ov.setInsuredUntilMs(Math.max(ov.getInsuredUntilMs(), now) + durMs);
            ov.setInsuranceClaimUsed(false);
            vehicleManager.saveOwnedVehicle(ov);
            if (auditLog != null) auditLog.log(player, "INSURANCE_BUY", ov, String.format("cost=%.2f", cost));
            player.sendMessage(MM.deserialize("<green>🛡 Insured <white>" + ov.getLicensePlate() + "</white> for " + (durMs / 86_400_000L) + " days!"));
            return;
        }
        if (args.length >= 2 && "claim".equalsIgnoreCase(args[1])) {
            if (!ov.isInsured(now) || ov.isInsuranceClaimUsed()) {
                player.sendMessage(MM.deserialize("<red>No active unused insurance claim on this vehicle."));
                return;
            }
            if (!ov.isBroken() && ov.getCurrentHealth() > target.getTemplate().stats().maxHealth() * 0.5) {
                player.sendMessage(MM.deserialize("<yellow>Insurance claims only cover broken or heavily damaged vehicles (<50% HP)."));
                return;
            }
            ov.restoreAllComponents(target.getTemplate().stats().maxHealth());
            ov.setInsuranceClaimUsed(true);
            target.setWaterStalled(false);
            target.setEngineOnFire(false);
            vehicleManager.saveOwnedVehicle(ov);
            if (auditLog != null) auditLog.log(player, "INSURANCE_CLAIM", ov, "Restored all 4 components to 100%");
            player.sendMessage(MM.deserialize("<green>🛡 Insurance claim approved! <white>" + ov.getLicensePlate() + "</white> restored (Engine, Body, Tires & Battery at 100%)."));
            return;
        }
        player.sendMessage(MM.deserialize(ov.isInsured(now)
                ? "<green>🛡 Insured for " + TransferManager.formatTimeRemaining(ov.getInsuredUntilMs(), now) + (ov.isInsuranceClaimUsed() ? " <gray>(claim used)" : " <aqua>(claim ready)")
                : "<yellow>Not insured. Run <white>/cv insurance buy</white>."));
    }

    private void handleRegisterCommand(Player player) {
        ActiveVehicle target = findTargetOwnedOrSeatedVehicle(player);
        if (target == null) { player.sendMessage(MM.deserialize("<yellow>Sit in or stand near your vehicle.")); return; }
        OwnedVehicle ov = target.getOwnedVehicle();
        double fee = plugin.getConfig().getDouble("registration.fee", 250.0);
        long durMs = Math.max(1L, plugin.getConfig().getLong("registration.duration-days", 30L)) * 86_400_000L;
        if (!economy.withdraw(player, fee)) {
            player.sendMessage(MM.deserialize("<red>Registration costs <gold>" + economy.format(fee) + "</gold>."));
            return;
        }
        if (taxesBridge != null) taxesBridge.depositToTreasury(player, fee, "Registration: " + ov.getLicensePlate());
        ov.setRegistrationExpiresMs(Math.max(ov.getRegistrationExpiresMs(), System.currentTimeMillis()) + durMs);
        vehicleManager.saveOwnedVehicle(ov);
        player.sendMessage(MM.deserialize("<green>✔ Registered <white>" + ov.getLicensePlate() + "</white> for " + (durMs / 86_400_000L) + " days!"));
    }

    private void handleEngineCommand(Player player) {
        ActiveVehicle current = vehicleManager.getVehicleForPassenger(player).orElse(null);
        if (current == null || !player.getUniqueId().equals(current.getDriverUuid())) {
            player.sendMessage(MM.deserialize("<red>Sit in the driver's seat to toggle the engine."));
            return;
        }
        if (!current.getTemplate().hasEngine()) {
            player.sendMessage(MM.deserialize("<yellow>🚲 This bicycle is pedal-powered and has no engine."));
            return;
        }
        boolean next = !current.isEngineOn();
        current.setEngineOn(next);
        player.playSound(current.getLocation(), next ? Sound.BLOCK_IRON_TRAPDOOR_OPEN : Sound.BLOCK_IRON_TRAPDOOR_CLOSE, 0.8f, next ? 1.2f : 0.7f);
        player.sendMessage(MM.deserialize(next ? "<green>🔑 Engine started." : "<gray>🔑 Engine turned off."));
    }

    private void handleCruiseCommand(Player player, String[] args) {
        ActiveVehicle current = vehicleManager.getVehicleForPassenger(player).orElse(null);
        if (current == null || !player.getUniqueId().equals(current.getDriverUuid())) {
            player.sendMessage(MM.deserialize("<red>Sit in the driver's seat to use cruise control."));
            return;
        }
        var prefs = prefsManager != null
                ? prefsManager.get(player.getUniqueId())
                : com.cityvehicles.prefs.PlayerPrefsManager.PlayerPrefs.DEFAULT;
        var unit = prefs.speedUnit();
        String unitLbl = com.cityvehicles.prefs.PlayerPrefsManager.unitLabel(unit);

        if (args.length < 2) {
            if (current.isCruiseActive()) {
                current.clearCruiseControl();
                player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 0.85f);
                MessageService.sendOrFallback(messageService, player, "cruise-disabled", Map.of(),
                        "<yellow>⏱ Cruise control turned OFF.");
            } else if (Math.abs(current.getCurrentSpeedKmh()) >= 10.0) {
                double maxAllowed = current.getOwnedVehicle().getEffectiveMaxSpeedKmh(current.getTemplate());
                double target = Math.max(10.0, Math.min(maxAllowed, Math.abs(current.getCurrentSpeedKmh())));
                current.setCruiseSpeedKmh(target);
                player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.8f, 1.35f);
                MessageService.sendOrFallback(messageService, player, "cruise-enabled",
                        Map.of("speed", com.cityvehicles.prefs.PlayerPrefsManager.formatSpeed(target, unit)),
                        "<aqua>⏱ Cruise control / limiter set to <gold>%speed%</gold>. <gray>(Brake, Space, or /v cruise off to cancel)");
            } else {
                player.sendMessage(MM.deserialize("<yellow>Usage: /v cruise <" + unitLbl + "|off> <gray>(or drive faster and run /v cruise)"));
            }
            return;
        }
        String raw = args[1].trim().toLowerCase(Locale.ROOT);
        if ("off".equals(raw) || "clear".equals(raw) || "none".equals(raw) || "0".equals(raw)) {
            current.clearCruiseControl();
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 0.85f);
            MessageService.sendOrFallback(messageService, player, "cruise-disabled", Map.of(),
                    "<yellow>⏱ Cruise control turned OFF.");
            return;
        }
        double requested = parseDouble(raw, -1.0);
        if (!Double.isFinite(requested) || requested <= 0.0) {
            player.sendMessage(MM.deserialize("<red>Invalid speed. Example: <yellow>/v cruise 50</yellow> or <yellow>/v cruise off</yellow>."));
            return;
        }
        double requestedKmh = com.cityvehicles.prefs.PlayerPrefsManager.convertUserSpeedToKmh(requested, unit);
        double maxAllowed = Math.max(10.0, current.getOwnedVehicle().getEffectiveMaxSpeedKmh(current.getTemplate()));
        double clamped = Math.max(10.0, Math.min(maxAllowed, requestedKmh));
        current.setCruiseSpeedKmh(clamped);
        player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.8f, 1.35f);
        MessageService.sendOrFallback(messageService, player, "cruise-enabled",
                Map.of("speed", com.cityvehicles.prefs.PlayerPrefsManager.formatSpeed(clamped, unit)),
                "<aqua>⏱ Cruise control / limiter set to <gold>%speed%</gold>. <gray>(Brake, Space, or /v cruise off to cancel)");
    }

    private void handlePrefsCommand(Player player, String[] args) {
        if (args.length < 2) {
            if (guiManager != null) {
                guiManager.openPrefsMenu(player);
            }
            return;
        }
        if (prefsManager == null) {
            player.sendMessage(MM.deserialize("<red>Preferences are currently unavailable."));
            return;
        }
        String key = args[1].toLowerCase(Locale.ROOT);
        if ("unit".equals(key) && args.length >= 3) {
            var next = com.cityvehicles.prefs.PlayerPrefsManager.SpeedUnit.fromString(args[2]);
            prefsManager.setSpeedUnit(player.getUniqueId(), next);
            MessageService.sendOrFallback(messageService, player, "prefs-updated",
                    Map.of("summary", "Speed units → " + com.cityvehicles.prefs.PlayerPrefsManager.unitLabel(next)),
                    "<green>✔ Preferences updated: <aqua>%summary%</aqua>");
        } else if ("hud".equals(key) && args.length >= 3) {
            var next = com.cityvehicles.prefs.PlayerPrefsManager.HudMode.fromString(args[2]);
            prefsManager.setHudMode(player.getUniqueId(), next);
            MessageService.sendOrFallback(messageService, player, "prefs-updated",
                    Map.of("summary", "HUD mode → " + next.name()),
                    "<green>✔ Preferences updated: <aqua>%summary%</aqua>");
        } else if ("radio".equals(key) && args.length >= 3) {
            boolean mute = "off".equalsIgnoreCase(args[2]) || "mute".equalsIgnoreCase(args[2]) || "muted".equalsIgnoreCase(args[2]);
            prefsManager.setRadioMuted(player.getUniqueId(), mute);
            MessageService.sendOrFallback(messageService, player, mute ? "radio-muted" : "radio-unmuted", Map.of(),
                    mute ? "<yellow>🔇 Personal car radio audio MUTED." : "<green>🔊 Personal car radio audio UNMUTED.");
        } else if ("engine".equals(key) && args.length >= 3) {
            boolean mute = "off".equalsIgnoreCase(args[2]) || "mute".equalsIgnoreCase(args[2]) || "muted".equalsIgnoreCase(args[2]);
            prefsManager.setEngineMuted(player.getUniqueId(), mute);
            MessageService.sendOrFallback(messageService, player, "prefs-engine-toggled",
                    Map.of("state", mute ? "MUTED" : "ON"),
                    "<aqua>🔊 Engine sounds turned <gold>%state%</gold>.");
        } else {
            player.sendMessage(MM.deserialize("<yellow>Usage: /v prefs [unit <kmh|mph> | hud <full|compact|minimal> | radio <on|off> | engine <on|off>]"));
        }
    }

    private void handleRadioCommand(Player player, String[] args) {
        if (!plugin.getConfig().getBoolean("radio.enabled", true)) {
            player.sendMessage(MM.deserialize("<gray>Car radio is currently disabled by server configuration."));
            return;
        }
        if (args.length >= 2 && "mute".equalsIgnoreCase(args[1])) {
            if (prefsManager == null) return;
            boolean muted = prefsManager.toggleRadioMuted(player.getUniqueId());
            MessageService.sendOrFallback(messageService, player, muted ? "radio-muted" : "radio-unmuted", Map.of(),
                    muted ? "<yellow>🔇 Personal car radio audio MUTED." : "<green>🔊 Personal car radio audio UNMUTED.");
            return;
        }
        ActiveVehicle active = vehicleManager.getVehicleForPassenger(player).orElseGet(() -> findTargetOwnedOrSeatedVehicle(player));
        if (active == null) {
            player.sendMessage(MM.deserialize("<yellow>Sit in or stand near your vehicle (or run <white>/v radio mute</white>)."));
            return;
        }
        if (!active.getTemplate().hasRadio()) {
            MessageService.sendOrFallback(messageService, player, "radio-not-available", Map.of(),
                    "<yellow>🚲 This vehicle does not have a built-in radio.");
            return;
        }
        if (args.length < 2) {
            if (guiManager != null) {
                guiManager.openRadioPickerMenu(player, active);
            }
            return;
        }
        if (radioManager == null) return;
        String stationArg = args[1].toLowerCase(Locale.ROOT);
        if ("skip".equals(stationArg) || "next".equals(stationArg)) {
            String curSt = active.getOwnedVehicle().getActiveRadioStation();
            if (curSt == null) {
                player.sendMessage(MM.deserialize("<yellow>Turn the radio on first with <white>/v radio</white>."));
                return;
            }
            String nextTrack = radioManager.skipTrack(curSt);
            MessageService.sendOrFallback(messageService, player, "radio-skipped",
                    Map.of("track", nextTrack != null ? nextTrack : "Next"),
                    "<light_purple>⏭ Now Playing: <gold>%track%</gold>");
            return;
        }
        if ("off".equals(stationArg) || "none".equals(stationArg)) {
            radioManager.setStation(active, null);
            vehicleManager.saveOwnedVehicle(active.getOwnedVehicle());
            MessageService.sendOrFallback(messageService, player, "radio-turned-off", Map.of(), "<gray>♪ Radio turned OFF.");
        } else if (radioManager.setStation(active, stationArg)) {
            vehicleManager.saveOwnedVehicle(active.getOwnedVehicle());
            var st = radioManager.getStation(stationArg);
            String nowPlaying = radioManager.getNowPlaying(stationArg);
            MessageService.sendOrFallback(messageService, player, "radio-station-set",
                    Map.of("station", (st != null ? st.displayName() : stationArg) + " — " + nowPlaying),
                    "<light_purple>♪ Radio tuned to <gold>%station%</gold>.");
        } else {
            String names = String.join(", ", radioManager.getStations().stream().map(com.cityvehicles.interaction.RadioManager.RadioStation::id).toList());
            player.sendMessage(MM.deserialize("<red>Unknown station. Options: <yellow>" + names + ", skip, off, mute</yellow>"));
        }
    }

    private void handleDeclineCommand(Player player) {
        if (enforcementManager != null && enforcementManager.declinePendingTowRequest(player)) {
            return;
        }
        if (transferManager != null && transferManager.hasPendingOffer(player.getUniqueId())) {
            transferManager.declinePendingOffer(player);
            return;
        }
        if (mechanicInvoiceManager != null && mechanicInvoiceManager.declineInvoice(player)) {
            return;
        }
        player.sendMessage(MM.deserialize("<gray>No pending offer or invoice to decline."));
    }

    private void handleQuickSpawnCommand(Player player, String[] args) {
        String query = args.length >= 2 ? String.join(" ", Arrays.copyOfRange(args, 1, args.length)).trim().toLowerCase(Locale.ROOT) : "";
        UUID pid = player.getUniqueId();
        List<OwnedVehicle> candidates = new ArrayList<>();
        for (OwnedVehicle ov : vehicleManager.getAllOwnedVehicles()) {
            if (!pid.equals(ov.getOwnerUuid()) || ov.isImpounded()) continue;
            if (vehicleManager.getActiveVehicle(ov.getVehicleUuid()).isPresent()) continue;
            candidates.add(ov);
        }
        if (candidates.isEmpty()) {
            player.sendMessage(MM.deserialize("<yellow>No stored vehicles available to spawn (check <white>/garage</white>)."));
            return;
        }
        OwnedVehicle pick = null;
        if (query.isEmpty()) {
            pick = candidates.stream().filter(OwnedVehicle::isFavorite).findFirst().orElse(candidates.getFirst());
        } else {
            for (OwnedVehicle ov : candidates) {
                String plate = ov.getLicensePlate() != null ? ov.getLicensePlate().toLowerCase(Locale.ROOT) : "";
                String name = ov.getCustomName() != null ? ov.getCustomName().toLowerCase(Locale.ROOT) : "";
                String tpl = ov.getTemplateId() != null ? ov.getTemplateId().toLowerCase(Locale.ROOT) : "";
                if (plate.equals(query) || name.equals(query) || tpl.equals(query)
                        || plate.contains(query) || name.contains(query) || tpl.contains(query)) {
                    pick = ov;
                    break;
                }
            }
        }
        if (pick == null) {
            player.sendMessage(MM.deserialize("<red>No stored vehicle matched '<white><q></white>'.", Placeholder.unparsed("q", query)));
            return;
        }
        VehicleTemplate tpl = vehicleManager.getTemplate(pick.getTemplateId()).orElse(null);
        if (tpl != null && !CityPermissions.canSpawnVehicle(player, tpl)) {
            player.sendMessage(MM.deserialize("<red>You lack permission to spawn this vehicle."));
            return;
        }
        org.bukkit.Location spawnLoc = player.getLocation().clone().add(player.getLocation().getDirection().setY(0).normalize().multiply(2.2));
        spawnLoc.setY(player.getLocation().getY());
        spawnLoc.setYaw(player.getLocation().getYaw());
        if (vehicleManager.spawnVehicle(pick, spawnLoc, player).isPresent()) {
            String vName = pick.getCustomName() != null ? pick.getCustomName() : pick.getTemplateId();
            player.playSound(spawnLoc, org.bukkit.Sound.ENTITY_ARMOR_STAND_PLACE, 1.0f, 1.1f);
            player.sendMessage(MM.deserialize("<green>✔ Spawned <gold><v></gold>!", Placeholder.unparsed("v", vName)));
        }
    }

    private void handleReplaceKeyCommand(Player player, String[] args) {
        OwnedVehicle ov = null;
        if (args.length >= 2) {
            String q = String.join(" ", Arrays.copyOfRange(args, 1, args.length)).trim().toLowerCase(Locale.ROOT);
            for (OwnedVehicle c : vehicleManager.getAllOwnedVehicles()) {
                if (!player.getUniqueId().equals(c.getOwnerUuid()) && !CityPermissions.isAdmin(player)) continue;
                String plate = c.getLicensePlate() != null ? c.getLicensePlate().toLowerCase(Locale.ROOT) : "";
                String name = c.getCustomName() != null ? c.getCustomName().toLowerCase(Locale.ROOT) : "";
                if (plate.equals(q) || name.equals(q) || c.getTemplateId().equalsIgnoreCase(q)) {
                    ov = c;
                    break;
                }
            }
        } else {
            ActiveVehicle target = findTargetOwnedOrSeatedVehicle(player);
            if (target != null) ov = target.getOwnedVehicle();
        }
        if (ov == null) {
            player.sendMessage(MM.deserialize("<yellow>Usage: /v key [plate|name] (or sit in/stand near your vehicle)."));
            return;
        }
        if (!player.getUniqueId().equals(ov.getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
            player.sendMessage(MM.deserialize("<red>Only the vehicle owner can replace a lost key."));
            return;
        }
        if (CityPermissions.isTitleLocked(ov) && !CityPermissions.isAdmin(player)) {
            player.sendMessage(MM.deserialize("<red>" + MessageService.escape(CityPermissions.describeTitleLock(ov))));
            return;
        }
        double fee = plugin.getConfig().getDouble("keys.replacement-cost", 150.0);
        if (!CityPermissions.isAdmin(player) && fee > 0.0 && !economy.withdraw(player, fee)) {
            player.sendMessage(MM.deserialize("<red>Insufficient funds! Key replacement costs <gold>" + economy.format(fee) + "</gold>."));
            return;
        }
        int newGen = ov.rekey();
        vehicleManager.saveOwnedVehicle(ov);
        if (auditLog != null) auditLog.log(player, "KEY_REPLACED", ov, String.format("gen=%d fee=%.2f", newGen, fee));
        VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);
        VehicleItemManager.giveItemOrDrop(player, itemManager.createUnifiedKey(tpl, ov));
        player.playSound(player.getLocation(), org.bukkit.Sound.BLOCK_ANVIL_USE, 0.7f, 1.4f);
        MessageService.sendOrFallback(messageService, player, "key-replaced",
                Map.of("plate", ov.getLicensePlate() != null ? ov.getLicensePlate() : ov.getTemplateId(),
                        "cost", CityPermissions.isAdmin(player) || fee <= 0 ? "Free" : economy.format(fee)),
                "<green>🔑 Replaced key for <white>%plate%</white> (%cost%)! Your lost key is now permanently invalidated.");
    }

    private void handleRekeyCommand(Player player) {
        ActiveVehicle target = findTargetOwnedOrSeatedVehicle(player);
        if (target == null) { player.sendMessage(MM.deserialize("<yellow>Sit in or stand near your vehicle.")); return; }
        OwnedVehicle ov = target.getOwnedVehicle();
        if (CityPermissions.isTitleLocked(ov)) {
            player.sendMessage(MM.deserialize("<red>" + MessageService.escape(CityPermissions.describeTitleLock(ov))));
            return;
        }
        int newGen = ov.rekey();
        vehicleManager.saveOwnedVehicle(ov);
        if (auditLog != null) auditLog.log(player, "REKEY", ov, "gen=" + newGen);
        VehicleItemManager.giveItemOrDrop(player, itemManager.createUnifiedKey(target.getTemplate(), ov));
        MessageService.sendOrFallback(messageService, player, "vehicle-rekeyed",
                Map.of("plate", ov.getLicensePlate() != null ? ov.getLicensePlate() : ov.getTemplateId()),
                "<green>🔑 Re-keyed <white>%plate%</white>! All previous keys/keyfobs are now invalid.");
    }

    /** Pure testable distance + 8-point compass direction formatter (Minecraft: -Z=N, +X=E, +Z=S, -X=W). */
    public static String formatDirectionAndDistance(double fromX, double fromZ, double toX, double toZ) {
        double dx = toX - fromX;
        double dz = toZ - fromZ;
        double dist = Math.hypot(dx, dz);
        if (dist < 1.0) {
            return "0m here";
        }
        double angleDeg = Math.toDegrees(Math.atan2(dx, -dz));
        if (angleDeg < 0.0) {
            angleDeg += 360.0;
        }
        String[] dirs = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
        int idx = (int) Math.floor((angleDeg + 22.5) / 45.0) % 8;
        return Math.round(dist) + "m " + dirs[idx];
    }

    private void handleFindCommand(Player player, String[] args) {
        String query = args.length >= 2 ? args[1].trim().toLowerCase(Locale.ROOT) : null;
        UUID pid = player.getUniqueId();
        List<ActiveVehicle> matches = new ArrayList<>();
        for (ActiveVehicle av : vehicleManager.getActiveVehicles()) {
            if (av.isShowroomDisplay() || av.isAmbientTraffic() || av.isAutonomousTransit() || av.isTestDrive()) continue;
            OwnedVehicle ov = av.getOwnedVehicle();
            if (!pid.equals(ov.getOwnerUuid()) && !ov.isSharedDriver(pid)) continue;
            if (query != null) {
                boolean plateMatch = ov.getLicensePlate() != null && ov.getLicensePlate().toLowerCase(Locale.ROOT).contains(query);
                boolean nameMatch = ov.getCustomName() != null && ov.getCustomName().toLowerCase(Locale.ROOT).contains(query);
                if (!plateMatch && !nameMatch) continue;
            }
            if (av.getLocation().getWorld() != null) {
                matches.add(av);
            }
        }
        if (!matches.isEmpty()) {
            player.sendMessage(MM.deserialize("<aqua>═══ Active Vehicles (" + matches.size() + ") ═══"));
            for (ActiveVehicle av : matches) {
                OwnedVehicle ov = av.getOwnedVehicle();
                var loc = av.getLocation();
                String extra = "";
                if (loc.getWorld() == player.getWorld()) {
                    extra = " <gray>(" + formatDirectionAndDistance(player.getLocation().getX(), player.getLocation().getZ(), loc.getX(), loc.getZ()) + ")";
                }
                player.sendMessage(MM.deserialize(String.format(
                        "<gray>• <gold>%s</gold> (<white>%s</white>) — <white>%s %.0f, %.0f, %.0f</white>%s",
                        ov.getLicensePlate(), ov.getCustomName(), loc.getWorld().getName(), loc.getX(), loc.getY(), loc.getZ(), extra)));
            }
            return;
        }
        int stored = 0;
        int impounded = 0;
        for (OwnedVehicle ov : vehicleManager.getAllOwnedVehicles()) {
            if (!pid.equals(ov.getOwnerUuid())) continue;
            if (query != null) {
                boolean plateMatch = ov.getLicensePlate() != null && ov.getLicensePlate().toLowerCase(Locale.ROOT).contains(query);
                boolean nameMatch = ov.getCustomName() != null && ov.getCustomName().toLowerCase(Locale.ROOT).contains(query);
                if (!plateMatch && !nameMatch) continue;
            }
            if (ov.isImpounded()) impounded++;
            else stored++;
        }
        if (stored > 0 || impounded > 0) {
            player.sendMessage(MM.deserialize("<gray>No active spawned match — <white>" + stored + "</white> stored in garage, <red>" + impounded + "</red> impounded."));
        } else {
            player.sendMessage(MM.deserialize("<gray>No active spawned vehicle found matching your search."));
        }
    }

    static long parseDurationMs(String token) {
        if (token == null || token.isBlank()) return 0L;
        String s = token.trim().toLowerCase(Locale.ROOT);
        try {
            if (s.endsWith("d")) return Math.max(0L, Long.parseLong(s.substring(0, s.length() - 1))) * 86_400_000L;
            if (s.endsWith("h")) return Math.max(0L, Long.parseLong(s.substring(0, s.length() - 1))) * 3_600_000L;
            if (s.endsWith("m")) return Math.max(0L, Long.parseLong(s.substring(0, s.length() - 1))) * 60_000L;
            if (s.endsWith("s")) return Math.max(0L, Long.parseLong(s.substring(0, s.length() - 1))) * 1_000L;
            return Math.max(0L, Long.parseLong(s)) * 60_000L;
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static boolean isAdminCmd(String cmd) {
        return "cvadmin".equals(cmd) || "cva".equals(cmd) || "vadmin".equals(cmd)
                || "vehicleadmin".equals(cmd) || "vehiclesadmin".equals(cmd);
    }

    private static List<String> filterPrefix(Iterable<String> candidates, String lowerPrefix) {
        List<String> out = new ArrayList<>();
        for (String c : candidates) {
            if (c.toLowerCase(Locale.ROOT).startsWith(lowerPrefix)) {
                out.add(c);
            }
        }
        return out;
    }

    static double parseDouble(String s, double fallback) {
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
