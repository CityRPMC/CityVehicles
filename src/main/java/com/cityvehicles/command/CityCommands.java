package com.cityvehicles.command;

import com.cityvehicles.CityVehiclesPlugin;
import com.cityvehicles.agreement.AgreementManager;
import com.cityvehicles.agreement.VehicleAgreement;
import com.cityvehicles.audit.AuditLog;
import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.economy.MechanicInvoiceManager;
import com.cityvehicles.enforcement.EnforcementManager;
import com.cityvehicles.enforcement.TicketManager;
import com.cityvehicles.fuel.FuelPumpManager;
import com.cityvehicles.gui.GuiManager;
import com.cityvehicles.importer.VehiclesPlusMigrator;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VipFxWrap;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.physics.PhysicsEngine;
import com.cityvehicles.render.TintablePackGenerator;
import com.cityvehicles.showroom.GarageBayManager;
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
    private record PendingSale(UUID sellerUuid, UUID buyerUuid, UUID vehicleUuid, double price, long expiresAtMs) {}

    private final Map<UUID, Long> recoverCooldowns = new ConcurrentHashMap<>();
    private final Map<UUID, PendingSale> pendingSales = new ConcurrentHashMap<>();
    private TransitRouteManager transitRouteManager;
    private AmbientTrafficManager trafficManager;
    private GarageBayManager garageBayManager;
    private FuelPumpManager fuelPumpManager;
    private EnforcementManager enforcementManager;
    private AgreementManager agreementManager;
    private TicketManager ticketManager;
    private MechanicInvoiceManager mechanicInvoiceManager;
    private AuditLog auditLog;
    private CityTaxesBridge taxesBridge;

    public void setTransitAndTraffic(TransitRouteManager transitRouteManager, AmbientTrafficManager trafficManager) {
        this.transitRouteManager = transitRouteManager;
        this.trafficManager = trafficManager;
    }

    public void setExtras(GarageBayManager garageBayManager, FuelPumpManager fuelPumpManager) {
        this.garageBayManager = garageBayManager;
        this.fuelPumpManager = fuelPumpManager;
    }

    public void setEcosystem(
            EnforcementManager enforcementManager,
            AgreementManager agreementManager,
            TicketManager ticketManager,
            MechanicInvoiceManager mechanicInvoiceManager,
            AuditLog auditLog,
            CityTaxesBridge taxesBridge
    ) {
        this.enforcementManager = enforcementManager;
        this.agreementManager = agreementManager;
        this.ticketManager = ticketManager;
        this.mechanicInvoiceManager = mechanicInvoiceManager;
        this.auditLog = auditLog;
        this.taxesBridge = taxesBridge;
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
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        String cmd = command.getName().toLowerCase(Locale.ROOT);
        return switch (cmd) {
            case "garage", "garages", "cvgarage", "cvg" -> handleGarage(sender, args);
            case "fuel", "gas", "cvfuel", "cvgas" -> handleFuel(sender, args);
            case "cvadmin", "cva", "vadmin", "vehicleadmin", "vehiclesadmin" -> handleAdmin(sender, args);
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
            Garage g = vehicleManager.getOrCreatePersonalGarage(player.getUniqueId(), player.getUniqueId().toString());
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
                        <gray>• <yellow>/vehicles</yellow> (<yellow>/cv</yellow>, <yellow>/v</yellow>, <yellow>/garage</yellow>) — Open Garage (Filter/Sort/Store All)
                        <gray>• <yellow>/v shop [search]</yellow> — Catalog, search & free 60s test drives
                        <gray>• <yellow>/v fuel</yellow> or <yellow>/fuel</yellow> — Jerrycans, Spray Guns & Repair Kits
                        <gray>• <yellow>/v paint <#RRGGBB|reset></yellow> | <yellow>/v fx [wrap|none]</yellow> — Paint & 11 Animated FX
                        <gray>• <yellow>/v cruise [kmh|off]</yellow> — Cruise control / speed camera limiter
                        <gray>• <yellow>/v horn</yellow>, <yellow>/v lock</yellow>, <yellow>/v lights</yellow>, <yellow>/v doors</yellow>, <yellow>/v signal <left|right|hazard|off></yellow>
                        <gray>• <yellow>/v hood</yellow>, <yellow>/v diagnose</yellow>, <yellow>/v engine</yellow>, <yellow>/v dump</yellow>, <yellow>/v camera</yellow>
                        <gray>• <yellow>/v rename <name></yellow> | <yellow>/v find [plate]</yellow> | <yellow>/v recover</yellow>
                        <gray>• <yellow>/v load</yellow> / <yellow>/v unload</yellow> (<yellow>hitch</yellow>/<yellow>unhitch</yellow>) — Flatbed winch & towing
                        <gray>• <yellow>/v share</yellow> / <yellow>/v unshare</yellow> | <yellow>/v contract <rent|lease|finance|list></yellow>
                        <gray>• <yellow>/v sell <player> <price></yellow> | <yellow>/v accept</yellow> | <yellow>/v decline</yellow>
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
                Garage g = vehicleManager.getOrCreatePersonalGarage(player.getUniqueId(), player.getUniqueId().toString());
                guiManager.openGarageMenu(player, g);
            }
            case "fuel", "tools" -> guiManager.openFuelAndUtilityShop(player);
            case "cruise", "limiter" -> handleCruiseCommand(player, args);
            case "decline" -> handleDeclineCommand(player);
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
                    player.sendMessage(MM.deserialize("<red>Sit in the driver's seat to toggle headlights."));
                    return true;
                }
                OwnedVehicle ov = active.getOwnedVehicle();
                ov.setLightsEnabled(!ov.isLightsEnabled());
                active.markRenderDirty();
                vehicleManager.saveOwnedVehicle(ov);
                vehicleManager.getRenderer().updateTransforms(active, 0.05);
                player.sendMessage(MM.deserialize(ov.isLightsEnabled() ? "<aqua>💡 Headlights ON." : "<gray>💡 Headlights OFF."));
            }
            case "siren", "sirens" -> {
                ActiveVehicle active = vehicleManager.getVehicleForPassenger(player).orElse(null);
                if (active == null || !player.getUniqueId().equals(active.getDriverUuid())) {
                    player.sendMessage(MM.deserialize("<red>Sit in the driver's seat to toggle sirens."));
                    return true;
                }
                String role = active.getTemplate().requiredRoleGroup();
                boolean isEmergency = "police".equals(role) || "fire".equals(role) || "hospital".equals(role);
                if (!isEmergency && !CityPermissions.isPolice(player)) {
                    player.sendMessage(MM.deserialize("<red>Only emergency vehicles have sirens."));
                    return true;
                }
                OwnedVehicle ov = active.getOwnedVehicle();
                ov.setSirensEnabled(!ov.isSirensEnabled());
                active.markRenderDirty();
                vehicleManager.saveOwnedVehicle(ov);
                vehicleManager.getRenderer().updateTransforms(active, 0.05);
                player.sendMessage(MM.deserialize(ov.isSirensEnabled() ? "<aqua>🚨 Sirens ON." : "<gray>🚨 Sirens OFF."));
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
                boolean enabled = physicsEngine.toggleTurnAssist(player.getUniqueId());
                player.sendMessage(MM.deserialize(enabled
                        ? "<green>🎥 Turn-Assist Camera <bold>ON</bold> <gray>(auto-yields when you move your mouse)."
                        : "<yellow>🎥 Turn-Assist Camera <bold>OFF</bold> <gray>(free-look camera)."));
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
                    player.sendMessage(MM.deserialize("<red>🔒 Requires permission <gray>cityvehicles.vipfx." + fx.id() + "</gray>."));
                    return true;
                }
                if (!(target.getTemplate().visual() instanceof VisualSpec.ItemParts ip)
                        || ip.parts().stream().noneMatch(p -> p.paintable() && p.tintableItemModel() != null)) {
                    player.sendMessage(MM.deserialize("<yellow>This vehicle has a fixed livery and does not support animated FX wraps."));
                    return true;
                }
                vehicleManager.getRenderer().applyVipFx(target, fx.id());
                vehicleManager.saveOwnedVehicle(ov);
                player.playSound(target.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.4f);
                player.sendMessage(MM.deserialize("<green>✨ Equipped <color:" + fx.swatchHex() + ">" + fx.displayName() + "</color> animated wrap!"));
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
                        if (otherOv.isLocked()
                                && !CityPermissions.hasVehicleAccess(player, otherOv, otherG, GaragePermission.RIDE)
                                && !CityPermissions.isPolice(player)) {
                            player.sendMessage(MM.deserialize("<red>Cannot hitch a locked vehicle you do not own."));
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
                    boolean inImpoundZone = enforcementManager != null && enforcementManager.findImpoundZone(current.getLocation()).isPresent();
                    if (inImpoundZone && towed != null && CityPermissions.isTowAuthorized(player, CityPermissions.TOW_IMPOUND_DROPOFF)) {
                        OwnedVehicle towedOv = towed.getOwnedVehicle();
                        var zone = enforcementManager.findImpoundZone(current.getLocation()).orElse(null);
                        vehicleManager.clearTowLinks(current);
                        double payout = plugin.getConfig().getDouble("impound.tow-dropoff-payout", 250.0);
                        vehicleManager.impoundVehicle(towedOv, "Towed to Impound Lot by " + player.getName(), 0L, zone != null ? zone.id() : null);
                        if (payout > 0.0) economy.deposit(player, payout);
                        if (auditLog != null) auditLog.log(player, "TOW_IMPOUND_DROPOFF", towedOv, String.format("payout=%.2f", payout));
                        player.sendMessage(MM.deserialize("<gold>🪝 Impounded <white>" + towedOv.getLicensePlate()
                                + "</white> at the Impound Lot! Tow payout: <green>" + economy.format(payout) + "</green>."));
                        player.playSound(current.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.85f, 1.1f);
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
            case "sell" -> {
                if (args.length < 3) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /cv sell <onlinePlayer> <price>"));
                    return true;
                }
                Player buyer = Bukkit.getPlayerExact(args[1]);
                if (buyer == null || buyer.getUniqueId().equals(player.getUniqueId())) {
                    player.sendMessage(MM.deserialize("<red>Specify another online player to sell to."));
                    return true;
                }
                double price;
                try {
                    price = Double.parseDouble(args[2]);
                } catch (NumberFormatException e) {
                    player.sendMessage(MM.deserialize("<red>Invalid price."));
                    return true;
                }
                if (price < 0.0 || !Double.isFinite(price)) {
                    player.sendMessage(MM.deserialize("<red>Price must be 0 or greater."));
                    return true;
                }
                ActiveVehicle target = findTargetVehicle(player, 8.0);
                if (target == null) {
                    player.sendMessage(MM.deserialize("<red>Sit in or stand within 8 blocks of the vehicle you want to sell."));
                    return true;
                }
                if (target.isTestDrive() || target.isShowroomDisplay() || target.isAmbientTraffic() || target.isAutonomousTransit()) {
                    player.sendMessage(MM.deserialize("<red>Cannot sell a demo, showroom, or transit vehicle."));
                    return true;
                }
                OwnedVehicle ov = target.getOwnedVehicle();
                if (!player.getUniqueId().equals(ov.getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>Only the vehicle owner can sell its title."));
                    return true;
                }
                // Fix B1: block selling vehicles locked by an active P2P contract/lien
                if (CityPermissions.isTitleLocked(ov)) {
                    player.sendMessage(MM.deserialize("<red>" + CityPermissions.describeTitleLock(ov)));
                    return true;
                }
                pendingSales.put(buyer.getUniqueId(), new PendingSale(
                        player.getUniqueId(), buyer.getUniqueId(), ov.getVehicleUuid(), price,
                        System.currentTimeMillis() + 30_000L));
                String vName = ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId();
                player.sendMessage(MM.deserialize("<green>📄 Sent title offer for <gold><v></gold> to <white><b></white> for <green>" + economy.format(price) + "</green> (expires in 30s).",
                        Placeholder.unparsed("v", vName), Placeholder.unparsed("b", buyer.getName())));
                buyer.sendMessage(MM.deserialize("<aqua>📄 <white><s></white> offered to sell you <gold><v></gold> for <green>" + economy.format(price) + "</green>! "
                        + MessageService.acceptDeclineButtons("/cv accept", "/cv decline",
                        "<green>Accept purchase for " + economy.format(price), "<red>Decline sale offer")
                        + " <gray>(30s)",
                        Placeholder.unparsed("s", player.getName()), Placeholder.unparsed("v", vName)));
            }
            case "accept" -> {
                if (agreementManager != null && agreementManager.hasPendingOffer(player.getUniqueId())) {
                    agreementManager.acceptPendingOffer(player);
                    return true;
                }
                if (mechanicInvoiceManager != null && mechanicInvoiceManager.acceptInvoice(player)) {
                    return true;
                }
                PendingSale offer = pendingSales.remove(player.getUniqueId());
                if (offer == null || System.currentTimeMillis() > offer.expiresAtMs()) {
                    player.sendMessage(MM.deserialize("<gray>No active offer or invoice to accept."));
                    return true;
                }
                OwnedVehicle ov = vehicleManager.getOwnedVehicle(offer.vehicleUuid()).orElse(null);
                if (ov == null) {
                    player.sendMessage(MM.deserialize("<red>That vehicle is no longer available."));
                    return true;
                }
                if (CityPermissions.isTitleLocked(ov)) {
                    player.sendMessage(MM.deserialize("<red>" + CityPermissions.describeTitleLock(ov)));
                    return true;
                }
                int limit = CityPermissions.resolveGarageVehicleLimit(player, plugin.getConfig().getInt("limits.default-garage-vehicles", 10));
                long ownedCount = vehicleManager.countOwnedVehicles(player.getUniqueId());
                if (ownedCount >= limit) {
                    player.sendMessage(MM.deserialize("<red>Your garage is full (<yellow>" + ownedCount + "/" + limit + "</yellow>)."));
                    return true;
                }
                if (offer.price() > 0.0 && !economy.withdraw(player, offer.price())) {
                    player.sendMessage(MM.deserialize("<red>You need <gold>" + economy.format(offer.price()) + "</gold> to buy this vehicle."));
                    return true;
                }
                if (offer.price() > 0.0) {
                    economy.deposit(Bukkit.getOfflinePlayer(offer.sellerUuid()), offer.price());
                }
                Garage oldGarage = vehicleManager.getGarage(ov.getGarageName()).orElse(null);
                if (oldGarage != null) {
                    oldGarage.getVehicleUuids().remove(ov.getVehicleUuid());
                    databaseManager.queueSaveGarage(oldGarage);
                }
                Garage buyerGarage = vehicleManager.getOrCreatePersonalGarage(player.getUniqueId(), player.getUniqueId().toString());
                ov.resetForNewOwner(player.getUniqueId());
                ov.setGarageName(buyerGarage.getName());
                buyerGarage.getVehicleUuids().add(ov.getVehicleUuid());
                databaseManager.queueSaveGarage(buyerGarage);
                vehicleManager.saveOwnedVehicle(ov);
                if (auditLog != null) auditLog.log(player, "P2P_SALE", ov, String.format("seller=%s price=%.2f", offer.sellerUuid(), offer.price()));
                String vName = ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId();
                player.playSound(player.getLocation(), org.bukkit.Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.2f);
                player.sendMessage(MM.deserialize("<green>✔ Purchased title to <gold><v></gold> for <green>" + economy.format(offer.price()) + "</green>!",
                        Placeholder.unparsed("v", vName)));
                Player seller = Bukkit.getPlayer(offer.sellerUuid());
                if (seller != null) {
                    seller.sendMessage(MM.deserialize("<green>✔ Sold <gold><v></gold> to <white><b></white> for <green>" + economy.format(offer.price()) + "</green>!",
                            Placeholder.unparsed("v", vName), Placeholder.unparsed("b", player.getName())));
                }
            }
            case "paint", "color", "tint" -> {
                if (!player.hasPermission(CityPermissions.PAINT) && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>You do not have permission (<gray>" + CityPermissions.PAINT + "<red>) to paint vehicles."));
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
                if (!CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.TUNE)
                        && !CityPermissions.hasVehicleAccess(player, ov, g, GaragePermission.UPGRADE)) {
                    player.sendMessage(MM.deserialize("<red>You can only paint vehicles you own or manage."));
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
            case "clamp" -> {
                if (!CityPermissions.isPolice(player)) {
                    player.sendMessage(MM.deserialize("<red>Only police officers can use /cv clamp."));
                    return true;
                }
                ActiveVehicle target = findNearestAnyVehicle(player, 6.0);
                if (target == null) {
                    player.sendMessage(MM.deserialize("<yellow>Stand within 6 blocks of a vehicle to toggle its wheel clamp."));
                    return true;
                }
                boolean next = !target.getOwnedVehicle().isWheelClamped();
                vehicleManager.setWheelClamped(target.getOwnedVehicle(), next);
                player.sendMessage(MM.deserialize(next ? "<gold>🚓 Wheel clamp APPLIED." : "<green>🚓 Wheel clamp REMOVED."));
            }
            case "impound" -> {
                if (!CityPermissions.hasPoliceAction(player, CityPermissions.POLICE_IMPOUND)) {
                    player.sendMessage(MM.deserialize("<red>Only police officers can use /cv impound."));
                    return true;
                }
                ActiveVehicle target = findNearestAnyVehicle(player, 6.0);
                if (target == null) {
                    player.sendMessage(MM.deserialize("<yellow>Stand within 6 blocks of a vehicle to impound it."));
                    return true;
                }
                long holdUntil = 0L;
                int reasonIdx = 1;
                if (args.length > 1) {
                    long parsed = parseDurationMs(args[1]);
                    if (parsed > 0L) {
                        holdUntil = System.currentTimeMillis() + parsed;
                        reasonIdx = 2;
                    }
                }
                String reason = args.length > reasonIdx ? String.join(" ", Arrays.copyOfRange(args, reasonIdx, args.length)) : "Impounded by Police";
                vehicleManager.impoundVehicle(target.getOwnedVehicle(), reason, holdUntil, null);
                if (auditLog != null) auditLog.log(player, "IMPOUND", target.getOwnedVehicle(), reason);
                player.sendMessage(MM.deserialize("<gold>🚓 Impounded vehicle (<reason>)"
                        + (holdUntil > 0L ? " <gray>(hold: " + args[1] + ")" : "") + ".", Placeholder.unparsed("reason", reason)));
            }
            case "loadprisoner" -> {
                if (!CityPermissions.isPolice(player)) {
                    player.sendMessage(MM.deserialize("<red>Only police officers can load prisoners."));
                    return true;
                }
                ActiveVehicle cruiser = findNearestAnyVehicle(player, 6.0);
                if (cruiser == null || !"police".equalsIgnoreCase(cruiser.getTemplate().requiredRoleGroup())) {
                    player.sendMessage(MM.deserialize("<yellow>Stand within 6 blocks of a police vehicle."));
                    return true;
                }
                var pb = CityPermissions.getPoliceBridge();
                if (pb == null) {
                    player.sendMessage(MM.deserialize("<red>CityPolice is not hooked."));
                    return true;
                }
                for (Player nearby : player.getWorld().getPlayers()) {
                    if (nearby.equals(player)) continue;
                    if (nearby.getLocation().distanceSquared(player.getLocation()) <= 25.0
                            && pb.isCuffed(nearby.getUniqueId())
                            && vehicleManager.getVehicleForPassenger(nearby).isEmpty()) {
                        if (vehicleManager.seatPrisonerInRear(cruiser, nearby)) {
                            player.sendMessage(MM.deserialize("<gold>🚓 Loaded handcuffed suspect <white>" + nearby.getName() + "</white> into the rear seat."));
                            nearby.sendMessage(MM.deserialize("<red>🔒 You were placed in the locked back seat of a police vehicle."));
                            return true;
                        }
                    }
                }
                player.sendMessage(MM.deserialize("<yellow>No handcuffed suspect within 5 blocks."));
            }
            case "release" -> {
                if (!CityPermissions.hasPoliceAction(player, CityPermissions.POLICE_RELEASE)) {
                    player.sendMessage(MM.deserialize("<red>Only police officers can use /cv release."));
                    return true;
                }
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /cv release <licensePlate|vehicleUuid>"));
                    return true;
                }
                String query = args[1].trim();
                for (OwnedVehicle ov : vehicleManager.getAllOwnedVehicles()) {
                    if (ov.isImpounded() && (query.equalsIgnoreCase(ov.getLicensePlate())
                            || ov.getVehicleUuid().toString().equalsIgnoreCase(query))) {
                        vehicleManager.releaseFromImpound(ov);
                        player.sendMessage(MM.deserialize("<green>✔ Released <gold><name></gold> (<plate>) from impound!",
                                Placeholder.unparsed("name", ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId()),
                                Placeholder.unparsed("plate", String.valueOf(ov.getLicensePlate()))));
                        return true;
                    }
                }
                player.sendMessage(MM.deserialize("<red>No impounded vehicle matching '<q>' found.", Placeholder.unparsed("q", query)));
            }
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
            case "contract", "contracts" -> handleContractCommand(player, args);
            case "tickets", "ticket" -> handleTicketsCommand(player, args);
            case "insurance" -> handleInsuranceCommand(player, args);
            case "register" -> handleRegisterCommand(player);
            case "engine" -> handleEngineCommand(player);
            case "rekey" -> handleRekeyCommand(player);
            case "find" -> handleFindCommand(player, args);
            case "hood" -> handleHoodCommand(player);
            case "diagnose", "diag" -> handleDiagnoseCommand(player);
            default -> player.sendMessage(MM.deserialize(
                    "<aqua>CityVehicles: <yellow>/v <guide|garage|bay|shop|fuel|paint|fx|cruise|horn|lock|lights|siren|doors|signal|dump|camera|hood|diagnose|rename|recover|hitch|unhitch|load|unload|share|unshare|plate|contract|tickets|insurance|register|engine|rekey|find|sell|accept|decline|mechanic|clamp|impound|release|loadprisoner>"));
        }
        return true;
    }

    // =========================================================================
    // /garage (Personal & Shared Garages + 16 Role Permissions)
    // =========================================================================

    private boolean handleGarage(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Players only.");
            return true;
        }
        if (!player.hasPermission(CityPermissions.GARAGE) && !CityPermissions.isAdmin(player)) {
            player.sendMessage(MM.deserialize("<red>You do not have permission to use garages."));
            return true;
        }
        Garage personal = vehicleManager.getOrCreatePersonalGarage(player.getUniqueId(), player.getUniqueId().toString());
        if (args.length == 0) {
            guiManager.openGarageMenu(player, personal);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "open" -> {
                if (args.length < 2) {
                    guiManager.openGarageMenu(player, personal);
                    return true;
                }
                Garage target = vehicleManager.getGarage(args[1]).orElse(null);
                if (target == null) {
                    player.sendMessage(MM.deserialize("<red>Garage '<name>' not found.", Placeholder.unparsed("name", args[1])));
                    return true;
                }
                if (!CityPermissions.isAdmin(player)
                        && !player.getUniqueId().equals(target.getOwnerUuid())
                        && !target.getMemberRoles().containsKey(player.getUniqueId())) {
                    player.sendMessage(MM.deserialize("<red>You are not a member of that garage."));
                    return true;
                }
                guiManager.openGarageMenu(player, target);
            }
            case "create" -> {
                if (!player.hasPermission(CityPermissions.GARAGE_SHARE) && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>You lack permission (<gray>" + CityPermissions.GARAGE_SHARE + "<red>) to create shared garages."));
                    return true;
                }
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /garage create <id> [displayName]"));
                    return true;
                }
                String rawId = args[1].replaceAll("[^a-zA-Z0-9_-]", "");
                if (rawId.length() < 2 || rawId.length() > 24) {
                    player.sendMessage(MM.deserialize("<red>Garage ID must be 2-24 alphanumeric characters."));
                    return true;
                }
                String disp = args.length > 2 ? String.join(" ", Arrays.copyOfRange(args, 2, args.length)) : rawId;
                var created = vehicleManager.createSharedGarage(rawId, disp, player.getUniqueId());
                if (created.isEmpty()) {
                    player.sendMessage(MM.deserialize("<red>A garage with ID '<id>' already exists.", Placeholder.unparsed("id", rawId)));
                    return true;
                }
                player.sendMessage(MM.deserialize("<green>✔ Created shared garage <gold><disp></gold> (<aqua><id></aqua>)!",
                        Placeholder.unparsed("disp", disp), Placeholder.unparsed("id", rawId)));
            }
            case "delete" -> {
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /garage delete <sharedGarageId>"));
                    return true;
                }
                Garage g = vehicleManager.getGarage(args[1]).orElse(null);
                if (g == null || g.isPersonal()) {
                    player.sendMessage(MM.deserialize("<red>Shared garage not found (personal garages cannot be deleted)."));
                    return true;
                }
                if (!player.getUniqueId().equals(g.getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>Only the garage owner can delete this garage."));
                    return true;
                }
                vehicleManager.deleteSharedGarage(g.getName());
                player.sendMessage(MM.deserialize("<yellow>Deleted shared garage <gold><name></gold>. Vehicles were returned to their owners.",
                        Placeholder.unparsed("name", g.getDisplayName())));
            }
            case "share", "invite" -> {
                if (!player.hasPermission(CityPermissions.GARAGE_SHARE) && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>You lack permission to share garages."));
                    return true;
                }
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /garage share <player> [member|manager] [garageId]"));
                    return true;
                }
                Player target = Bukkit.getPlayerExact(args[1]);
                if (target == null) {
                    player.sendMessage(MM.deserialize("<red>Player '<p>' is not online.", Placeholder.unparsed("p", args[1])));
                    return true;
                }
                String role = args.length >= 3 ? args[2].toLowerCase(Locale.ROOT) : "member";
                if (!"member".equals(role) && !"manager".equals(role) && !"default".equals(role)) {
                    player.sendMessage(MM.deserialize("<red>Valid roles: <yellow>default, member, manager</yellow>."));
                    return true;
                }
                Garage g = args.length >= 4 ? vehicleManager.getGarage(args[3]).orElse(null) : personal;
                if (g == null || (!g.hasPermission(player.getUniqueId(), GaragePermission.MANAGE_MEMBERS) && !CityPermissions.isAdmin(player))) {
                    player.sendMessage(MM.deserialize("<red>You do not have permission to manage members in that garage."));
                    return true;
                }
                g.getMemberRoles().put(target.getUniqueId(), role);
                vehicleManager.saveGarage(g);
                player.sendMessage(MM.deserialize("<green>✔ Added <gold><p></gold> to <aqua><g></aqua> with role <yellow><r></yellow>.",
                        Placeholder.unparsed("p", target.getName()),
                        Placeholder.unparsed("g", g.getDisplayName()),
                        Placeholder.unparsed("r", role)));
            }
            case "unshare", "kick", "remove" -> {
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /garage unshare <player> [garageId]"));
                    return true;
                }
                Garage g = args.length >= 3 ? vehicleManager.getGarage(args[2]).orElse(null) : personal;
                if (g == null || (!g.hasPermission(player.getUniqueId(), GaragePermission.MANAGE_MEMBERS) && !CityPermissions.isAdmin(player))) {
                    player.sendMessage(MM.deserialize("<red>You do not have permission to manage members in that garage."));
                    return true;
                }
                OfflinePlayer target = Bukkit.getOfflinePlayerIfCached(args[1]);
                if (target == null || target.getUniqueId().equals(g.getOwnerUuid())) {
                    player.sendMessage(MM.deserialize("<red>Cannot remove that player."));
                    return true;
                }
                g.getMemberRoles().remove(target.getUniqueId());
                vehicleManager.saveGarage(g);
                player.sendMessage(MM.deserialize("<yellow>Removed <gold><p></gold> from garage <aqua><g></aqua>.",
                        Placeholder.unparsed("p", args[1]), Placeholder.unparsed("g", g.getDisplayName())));
            }
            case "members" -> {
                Garage g = args.length >= 2 ? vehicleManager.getGarage(args[1]).orElse(null) : personal;
                if (g == null) {
                    player.sendMessage(MM.deserialize("<red>Garage not found."));
                    return true;
                }
                player.sendMessage(MM.deserialize("<aqua>👥 Members of <gold><g></gold>:", Placeholder.unparsed("g", g.getDisplayName())));
                for (Map.Entry<UUID, String> entry : g.getMemberRoles().entrySet()) {
                    OfflinePlayer op = Bukkit.getOfflinePlayer(entry.getKey());
                    String pName = op.getName() != null ? op.getName() : entry.getKey().toString().substring(0, 8);
                    player.sendMessage(MM.deserialize(" <gray>• <white><p></white> — <yellow><r></yellow>",
                            Placeholder.unparsed("p", pName), Placeholder.unparsed("r", entry.getValue())));
                }
            }
            case "rename" -> {
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /garage rename <newDisplayName>"));
                    return true;
                }
                String newDisp = String.join(" ", Arrays.copyOfRange(args, 1, args.length)).trim();
                personal.setDisplayName(newDisp);
                vehicleManager.saveGarage(personal);
                player.sendMessage(MM.deserialize("<green>✔ Renamed garage to <gold><g></gold>!", Placeholder.unparsed("g", newDisp)));
            }
            case "transfer" -> {
                if (args.length < 3) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /garage transfer <sharedGarageId> <onlinePlayer>"));
                    return true;
                }
                Garage g = vehicleManager.getGarage(args[1]).orElse(null);
                if (g == null || g.isPersonal()) {
                    player.sendMessage(MM.deserialize("<red>Only shared garages can be transferred."));
                    return true;
                }
                if (!player.getUniqueId().equals(g.getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>Only the garage owner can transfer ownership."));
                    return true;
                }
                Player newOwner = Bukkit.getPlayerExact(args[2]);
                if (newOwner == null) {
                    player.sendMessage(MM.deserialize("<red>Target player must be online."));
                    return true;
                }
                g.setOwnerUuid(newOwner.getUniqueId());
                g.getMemberRoles().put(newOwner.getUniqueId(), "owner");
                g.getMemberRoles().put(player.getUniqueId(), "manager");
                vehicleManager.saveGarage(g);
                player.sendMessage(MM.deserialize("<green>✔ Transferred garage <gold><g></gold> to <aqua><p></aqua>.",
                        Placeholder.unparsed("g", g.getDisplayName()), Placeholder.unparsed("p", newOwner.getName())));
            }
            case "addcar" -> {
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /garage addcar <garageId> (while sitting in your vehicle)"));
                    return true;
                }
                ActiveVehicle current = vehicleManager.getVehicleForPassenger(player).orElse(null);
                if (current == null || !player.getUniqueId().equals(current.getOwnedVehicle().getOwnerUuid())) {
                    player.sendMessage(MM.deserialize("<red>Sit inside a vehicle you own to assign it to a garage."));
                    return true;
                }
                Garage dest = vehicleManager.getGarage(args[1]).orElse(null);
                if (dest == null || (!dest.hasPermission(player.getUniqueId(), GaragePermission.SPAWN) && !CityPermissions.isAdmin(player))) {
                    player.sendMessage(MM.deserialize("<red>Target garage not found or you lack access."));
                    return true;
                }
                OwnedVehicle ov = current.getOwnedVehicle();
                if (CityPermissions.isTitleLocked(ov)) {
                    player.sendMessage(MM.deserialize("<red>" + CityPermissions.describeTitleLock(ov)));
                    return true;
                }
                vehicleManager.getGarage(ov.getGarageName()).ifPresent(old -> {
                    old.getVehicleUuids().remove(ov.getVehicleUuid());
                    vehicleManager.saveGarage(old);
                });
                ov.setGarageName(dest.getName());
                dest.getVehicleUuids().add(ov.getVehicleUuid());
                vehicleManager.saveGarage(dest);
                vehicleManager.saveOwnedVehicle(ov);
                player.sendMessage(MM.deserialize("<green>✔ Moved vehicle into garage <gold><g></gold>!",
                        Placeholder.unparsed("g", dest.getDisplayName())));
            }
            default -> player.sendMessage(MM.deserialize(
                    "<aqua>Garage Commands: <yellow>/garage [open|create|delete|share|unshare|members|rename|transfer|addcar]"));
        }
        return true;
    }

    // =========================================================================
    // /fuel
    // =========================================================================

    private boolean handleFuel(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) return true;
        if (!player.hasPermission(CityPermissions.FUEL) && !CityPermissions.isAdmin(player)) {
            player.sendMessage(MM.deserialize("<red>You do not have permission to use /fuel."));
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

    private boolean handleAdmin(CommandSender sender, String[] args) {
        if (!CityPermissions.isAdmin(sender)) {
            sender.sendMessage(MM.deserialize("<red>You do not have permission (" + CityPermissions.ADMIN + ")."));
            return true;
        }
        if (args.length == 0) {
            sender.sendMessage(MM.deserialize(
                    "<gold>CityVehicles Admin: <yellow>/cvadmin <spawn|showroom|removeshowroom|givekey|givefx|giveitem|givevoucher|bay|pump|route|road|impoundzone|camera|audit|ticket|migrate|reload|calibrate|generatepack|impound|release|perf|stats>"));
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "spawn" -> {
                if (args.length < 2) {
                    sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin spawn <templateId> [player]"));
                    return true;
                }
                VehicleTemplate tpl = vehicleManager.getTemplate(args[1]).orElse(null);
                if (tpl == null) {
                    sender.sendMessage(MM.deserialize("<red>Unknown template: <id>", Placeholder.unparsed("id", args[1])));
                    return true;
                }
                Player target = args.length >= 3 ? Bukkit.getPlayerExact(args[2]) : (sender instanceof Player p ? p : null);
                if (target == null) {
                    sender.sendMessage(MM.deserialize("<red>Specify an online target player."));
                    return true;
                }
                OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), tpl.id(), target.getUniqueId());
                ov.setCustomName(tpl.displayName());
                ov.setCurrentFuel(tpl.stats().baseFuelTankLiters());
                ov.setCurrentHealth(tpl.stats().maxHealth());
                vehicleManager.registerOwnedVehicle(ov);
                vehicleManager.spawnVehicle(ov, target.getLocation(), target);
                sender.sendMessage(MM.deserialize("<green>✔ Spawned <gold><name></gold> for <aqua><p></aqua>!",
                        Placeholder.unparsed("name", tpl.displayName()), Placeholder.unparsed("p", target.getName())));
            }
            case "showroom" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("In-game only.");
                    return true;
                }
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin showroom <templateId> [price] [#RRGGBB]"));
                    return true;
                }
                VehicleTemplate tpl = vehicleManager.getTemplate(args[1]).orElse(null);
                if (tpl == null) {
                    player.sendMessage(MM.deserialize("<red>Unknown template: <id>", Placeholder.unparsed("id", args[1])));
                    return true;
                }
                double price = args.length >= 3 ? parseDouble(args[2], tpl.buyPrice()) : tpl.buyPrice();
                int paintRgb = -1;
                if (args.length >= 4) {
                    try {
                        String hex = args[3].startsWith("#") ? args[3].substring(1) : args[3];
                        paintRgb = Integer.parseInt(hex, 16) & 0xFFFFFF;
                    } catch (NumberFormatException ignored) {
                    }
                }
                var spawned = vehicleManager.spawnShowroomVehicle(tpl.id(), player.getLocation(), paintRgb, price);
                if (spawned.isPresent()) {
                    player.sendMessage(MM.deserialize("<green>✔ Placed Showroom <gold><name></gold> (" + economy.format(price) + ")!",
                            Placeholder.unparsed("name", tpl.displayName())));
                }
            }
            case "removeshowroom" -> {
                if (!(sender instanceof Player player)) return true;
                ActiveVehicle nearest = null;
                double bestSq = 36.0;
                for (ActiveVehicle av : vehicleManager.getActiveVehicles()) {
                    if (av.isShowroomDisplay() && av.getLocation().getWorld() == player.getWorld()) {
                        double d = av.getLocation().distanceSquared(player.getLocation());
                        if (d < bestSq) {
                            bestSq = d;
                            nearest = av;
                        }
                    }
                }
                if (nearest == null) {
                    player.sendMessage(MM.deserialize("<yellow>No showroom vehicle within 6 blocks."));
                    return true;
                }
                vehicleManager.despawnVehicle(nearest.getVehicleUuid());
                player.sendMessage(MM.deserialize("<green>✔ Removed showroom display vehicle."));
            }
            case "givevoucher" -> {
                if (args.length < 3) {
                    sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin givevoucher <player> <templateId>"));
                    return true;
                }
                Player target = Bukkit.getPlayerExact(args[1]);
                VehicleTemplate tpl = vehicleManager.getTemplate(args[2]).orElse(null);
                if (target == null || tpl == null) {
                    sender.sendMessage(MM.deserialize("<red>Invalid online player or unknown templateId."));
                    return true;
                }
                VehicleItemManager.giveItemOrDrop(target, itemManager.createVoucher(tpl.id(), tpl.displayName()));
                sender.sendMessage(MM.deserialize("<green>✔ Given voucher for <gold><name></gold> to <aqua><p></aqua>.",
                        Placeholder.unparsed("name", tpl.displayName()), Placeholder.unparsed("p", target.getName())));
            }
            case "migrate" -> {
                Path vpDir = args.length > 1 ? Path.of(args[1]) : dataFolder.resolve("../VehiclesPlus").normalize();
                Path vpDb = args.length > 2 ? Path.of(args[2]) : vpDir.resolve("data.db");
                sender.sendMessage(MM.deserialize("<gray>Starting VehiclesPlus migration..."));
                try {
                    VehiclesPlusMigrator migrator = new VehiclesPlusMigrator();
                    var report = migrator.migrateAll(vpDir, vpDb, databaseManager, vehicleManager.getTemplateRegistryMap());
                    migrator.loadRims(plugin.getClass().getClassLoader(), dataFolder, vpDir, vehicleManager.getRimRegistryMap());
                    vehicleManager.loadFromDatabase();
                    sender.sendMessage(MM.deserialize(String.format(
                            "<green>✔ Migration Complete in %dms: <gold>%d</gold> Templates, <gold>%d</gold> Owned Vehicles, <gold>%d</gold> Active Garages (<gray>%d empty skipped</gray>)!",
                            report.durationMs(), report.templatesImported(), report.vehiclesMigrated(),
                            report.garagesMigrated(), report.emptyGaragesSkipped()
                    )));
                } catch (Exception e) {
                    sender.sendMessage(MM.deserialize("<red>Migration error: <err>",
                            Placeholder.unparsed("err", String.valueOf(e.getMessage()))));
                }
            }
            case "reload" -> {
                int count = plugin.reloadAllConfigurations();
                sender.sendMessage(MM.deserialize("<green>✔ Reloaded config.yml, calibration, rims, and <gold>" + count + "</gold> vehicle templates!"));
            }
            case "calibrate" -> handleCalibrate(sender, args);
            case "generatepack" -> {
                Path nexoPack = args.length > 1
                        ? Path.of(args[1])
                        : dataFolder.resolve("../Nexo/pack/pack.zip").normalize();
                Path outZip = dataFolder.resolve("pack/CityVehicles-TintablePack.zip");
                try {
                    var report = new TintablePackGenerator().generateFromNexoPack(nexoPack, outZip, null);
                    Path nexoExternal = dataFolder.resolve("../Nexo/pack/external_packs/CityVehicles-TintablePack.zip").normalize();
                    if (Files.isDirectory(nexoExternal.getParent())) {
                        Files.copy(outZip, nexoExternal, StandardCopyOption.REPLACE_EXISTING);
                    }
                    sender.sendMessage(MM.deserialize(String.format(
                            "<green>✔ Generated Tintable Pack (<gold>%d</gold> models, <gold>%d</gold> body faces, <gold>%d</gold> textures)! Run <gold>/nexo reload pack</gold>.",
                            report.modelsProcessed(), report.tintableFacesMarked(), report.texturesGenerated()
                    )));
                } catch (Exception e) {
                    sender.sendMessage(MM.deserialize("<red>Failed to generate tintable pack: <err>",
                            Placeholder.unparsed("err", String.valueOf(e.getMessage()))));
                }
            }
            case "impound" -> {
                if (!(sender instanceof Player player)) return true;
                ActiveVehicle target = findNearestAnyVehicle(player, 8.0);
                if (target == null) {
                    player.sendMessage(MM.deserialize("<yellow>Stand within 8 blocks of a vehicle to impound it."));
                    return true;
                }
                String reason = args.length > 1 ? String.join(" ", Arrays.copyOfRange(args, 1, args.length)) : "Admin Impound";
                vehicleManager.impoundVehicle(target.getOwnedVehicle(), reason);
                player.sendMessage(MM.deserialize("<green>✔ Impounded vehicle (<plate>).",
                        Placeholder.unparsed("plate", String.valueOf(target.getOwnedVehicle().getLicensePlate()))));
            }
            case "release" -> {
                if (args.length < 2) {
                    sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin release <licensePlate|vehicleUuid>"));
                    return true;
                }
                String query = args[1].trim();
                for (OwnedVehicle ov : vehicleManager.getAllOwnedVehicles()) {
                    if (ov.isImpounded() && (query.equalsIgnoreCase(ov.getLicensePlate())
                            || ov.getVehicleUuid().toString().equalsIgnoreCase(query))) {
                        vehicleManager.releaseFromImpound(ov);
                        sender.sendMessage(MM.deserialize("<green>✔ Released <gold><name></gold> (<plate>) from impound!",
                                Placeholder.unparsed("name", ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId()),
                                Placeholder.unparsed("plate", String.valueOf(ov.getLicensePlate()))));
                        return true;
                    }
                }
                sender.sendMessage(MM.deserialize("<red>No impounded vehicle matching '<q>' found.", Placeholder.unparsed("q", query)));
            }
            case "givekey" -> handleGiveKey(sender, args);
            case "givefx" -> handleGiveFx(sender, args);
            case "giveitem" -> handleGiveItem(sender, args);
            case "bay" -> handleBayAdmin(sender, args);
            case "pump" -> handlePumpAdmin(sender, args);
            case "route" -> handleRouteAdmin(sender, args);
            case "road" -> handleRoadAdmin(sender, args);
            case "impoundzone" -> handleImpoundZoneAdmin(sender, args);
            case "camera" -> handleCameraAdmin(sender, args);
            case "audit" -> handleAuditAdmin(sender, args);
            case "ticket" -> handleTicketAdmin(sender, args);
            case "perf", "profiler" -> {
                double mspt = 0.0;
                try {
                    mspt = Bukkit.getAverageTickTime();
                } catch (Throwable ignored) {
                }
                sender.sendMessage(MM.deserialize(String.format(
                        "<aqua>⚡ CityVehicles Perf: <gold>%.1f µs</gold> avg physics/tick | Ticking: <green>%d</green> | Sleeping: <gray>%d</gray> | Shuttles: <aqua>%d</aqua> | Traffic: <yellow>%d</yellow> | Server MSPT: <white>%.2f ms</white>",
                        physicsEngine.getAvgTickMicros(),
                        physicsEngine.getLastTickedVehicles(),
                        physicsEngine.getLastSleepingVehicles(),
                        transitRouteManager != null ? transitRouteManager.getActiveShuttles().size() : 0,
                        trafficManager != null ? trafficManager.getActiveCount() : 0,
                        mspt
                )));
            }
            case "stats" -> sender.sendMessage(MM.deserialize(String.format(
                    "<aqua>📊 CityVehicles Status: <gold>%d</gold> Templates | <gold>%d</gold> Rims | <gold>%d</gold> Owned | <gold>%d</gold> Active | <gold>%d</gold> Shuttles | <gold>%d</gold> Traffic | <gold>%d</gold> RoadNodes | Vault: <white>%s</white>",
                    vehicleManager.getAllTemplates().size(),
                    vehicleManager.getAllRimDesigns().size(),
                    vehicleManager.getAllOwnedVehicles().size(),
                    vehicleManager.getActiveVehicles().size(),
                    transitRouteManager != null ? transitRouteManager.getActiveShuttles().size() : 0,
                    trafficManager != null ? trafficManager.getActiveCount() : 0,
                    trafficManager != null ? trafficManager.getRoadGraph().size() : 0,
                    economy.isAvailable() ? "Hooked" : "Missing"
            )));
            default -> sender.sendMessage(MM.deserialize(
                    "<yellow>Unknown subcommand. Try /cvadmin <spawn|showroom|removeshowroom|givekey|givefx|giveitem|givevoucher|bay|pump|route|road|impoundzone|camera|audit|ticket|migrate|reload|calibrate|generatepack|impound|release|perf|stats>"));
        }
        return true;
    }

    private void handleGiveKey(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin givekey <player> <templateId>"));
            return;
        }
        Player target = Bukkit.getPlayer(args[1]);
        if (target == null) {
            sender.sendMessage(MM.deserialize("<red>Player not online: " + args[1]));
            return;
        }
        VehicleTemplate tpl = vehicleManager.getTemplate(args[2]).orElse(null);
        if (tpl == null) {
            sender.sendMessage(MM.deserialize("<red>Unknown vehicle template: " + args[2]));
            return;
        }
        ItemStack key = itemManager.createVehicleKey(tpl, null, tpl.displayName());
        VehicleItemManager.giveItemOrDrop(target, key);
        sender.sendMessage(MM.deserialize("<green>🔑 Gave unredeemed <gold><name></gold> key to <white>" + target.getName() + "</white>.",
                Placeholder.unparsed("name", tpl.displayName())));
    }

    private void handleGiveFx(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin givefx <player> <" + String.join("|", VipFxWrap.allIds()) + ">"));
            return;
        }
        Player target = Bukkit.getPlayer(args[1]);
        if (target == null) {
            sender.sendMessage(MM.deserialize("<red>Player not online: " + args[1]));
            return;
        }
        VipFxWrap fx = VipFxWrap.fromId(args[2]).orElse(null);
        if (fx == null) {
            sender.sendMessage(MM.deserialize("<red>Unknown VIP FX wrap: " + args[2]));
            return;
        }
        VehicleItemManager.giveItemOrDrop(target, itemManager.createVipFxToken(fx));
        sender.sendMessage(MM.deserialize("<green>✨ Gave <color:" + fx.swatchHex() + ">" + fx.displayName() + "</color> FX token to <white>" + target.getName() + "</white>."));
    }

    private void handleBayAdmin(CommandSender sender, String[] args) {
        if (garageBayManager == null || args.length < 2) {
            sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin bay <set|remove|list> [name]"));
            return;
        }
        String sub = args[1].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "set" -> {
                if (!(sender instanceof Player p)) return;
                String name = args.length >= 3 ? args[2] : "main";
                var camLoc = p.getLocation();
                var dir = camLoc.getDirection().normalize();
                var carLoc = camLoc.clone().add(dir.getX() * 6.0, 0.0, dir.getZ() * 6.0);
                carLoc.setY(camLoc.getY());
                carLoc.setYaw(camLoc.getYaw() + 145f);
                garageBayManager.setBay(name, carLoc, camLoc);
                p.sendMessage(MM.deserialize("<green>✔ Saved 3D garage bay <gold>" + name + "</gold>! Players can enter with <yellow>/cv bay " + name + "</yellow>."));
            }
            case "remove" -> {
                if (args.length < 3) return;
                sender.sendMessage(MM.deserialize(garageBayManager.removeBay(args[2]) ? "<green>Removed bay " + args[2] : "<red>Bay not found."));
            }
            case "list" -> sender.sendMessage(MM.deserialize("<aqua>Bays: <white>" +
                    (garageBayManager.getBays().isEmpty() ? "none" : String.join(", ", garageBayManager.getBays().stream().map(GarageBayManager.BayLocation::name).toList()))));
        }
    }

    private void handlePumpAdmin(CommandSender sender, String[] args) {
        if (fuelPumpManager == null || args.length < 2) {
            sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin pump <add|remove|list> [GASOLINE|DIESEL|AVIATION_JET] [corp:<name>]"));
            return;
        }
        String sub = args[1].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "add" -> {
                if (!(sender instanceof Player p)) return;
                var target = p.getTargetBlockExact(6);
                if (target == null) {
                    p.sendMessage(MM.deserialize("<red>Look at a block within 6 blocks to tag as a Fuel Pump."));
                    return;
                }
                String grade = args.length >= 3 ? args[2].toUpperCase(Locale.ROOT) : "GASOLINE";
                String corpName = null;
                if (args.length >= 4) {
                    String rawCorp = args[3].trim();
                    corpName = rawCorp.toLowerCase(Locale.ROOT).startsWith("corp:") ? rawCorp.substring(5).trim() : rawCorp;
                    if (corpName.isEmpty()) corpName = null;
                }
                fuelPumpManager.addPump(target.getWorld().getName(), target.getX(), target.getY(), target.getZ(), grade, corpName);
                String corpNote = corpName != null ? " <aqua>(corp: " + corpName + ")</aqua>" : "";
                p.sendMessage(MM.deserialize("<green>⛽ Tagged block as <gold>" + grade + "</gold> Fuel Pump" + corpNote + "!"));
            }
            case "remove" -> {
                if (!(sender instanceof Player p)) return;
                var target = p.getTargetBlockExact(6);
                if (target == null) return;
                boolean ok = fuelPumpManager.removePump(target.getWorld().getName(), target.getX(), target.getY(), target.getZ());
                p.sendMessage(MM.deserialize(ok ? "<yellow>Removed Fuel Pump." : "<red>Target block is not a Fuel Pump."));
            }
            case "list" -> {
                var all = fuelPumpManager.getAllPumps();
                sender.sendMessage(MM.deserialize("<aqua>⛽ Active Fuel Pumps (<gold>" + all.size() + "</gold>):"));
                for (var fp : all) {
                    String owner = fp.corpName() != null ? " <light_purple>[corp:" + fp.corpName() + "]</light_purple>" : "";
                    sender.sendMessage(MM.deserialize(String.format(
                            " <gray>• <gold>%s</gold> — <white>%s %d, %d, %d</white>%s",
                            fp.fuelType(), fp.worldName(), fp.x(), fp.y(), fp.z(), owner)));
                }
            }
        }
    }

    private void handleRouteAdmin(CommandSender sender, String[] args) {
        if (transitRouteManager == null) {
            sender.sendMessage(MM.deserialize("<red>Transit route manager not initialized."));
            return;
        }
        if (args.length < 2) {
            sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin route <create|addpoint|addstation|list|spawn|stop|delete|save>"));
            return;
        }
        String sub = args[1].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "create" -> {
                if (!(sender instanceof Player p) || args.length < 3) {
                    sender.sendMessage(MM.deserialize("<yellow>Usage (in-game): /cvadmin route create <id> [speedKmh] [loop:true|false]"));
                    return;
                }
                double speed = args.length >= 4 ? parseDouble(args[3], 36.0) : 36.0;
                boolean loop = args.length < 5 || Boolean.parseBoolean(args[4]);
                TransitRoute r = transitRouteManager.createRoute(args[2], p.getWorld().getName(), loop, speed);
                sender.sendMessage(MM.deserialize("<green>🚊 Created transit route <gold>" + r.id() + "</gold> (speed=" + speed + ", loop=" + loop + ")."));
            }
            case "addpoint" -> {
                if (!(sender instanceof Player p) || args.length < 3) {
                    sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin route addpoint <routeId>"));
                    return;
                }
                var l = p.getLocation();
                boolean ok = transitRouteManager.addWaypoint(args[2], new TransitRoute.Waypoint(l.getX(), l.getY(), l.getZ(), null, null, 0));
                sender.sendMessage(MM.deserialize(ok ? "<green>✔ Added waypoint to <gold>" + args[2] : "<red>Route not found."));
            }
            case "addstation" -> {
                if (!(sender instanceof Player p) || args.length < 4) {
                    sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin route addstation <routeId> <stationId> [dwellSeconds] [displayName...]"));
                    return;
                }
                int dwell = args.length >= 5 ? (int) parseDouble(args[4], 6) : 6;
                String sname = args.length >= 6 ? String.join(" ", Arrays.copyOfRange(args, 5, args.length)) : args[3];
                var l = p.getLocation();
                boolean ok = transitRouteManager.addWaypoint(args[2], new TransitRoute.Waypoint(l.getX(), l.getY(), l.getZ(), args[3], sname, dwell));
                sender.sendMessage(MM.deserialize(ok ? "<green>🚉 Added station <gold>" + sname + "</gold> (dwell=" + dwell + "s)." : "<red>Route not found."));
            }
            case "list" -> {
                for (TransitRoute r : transitRouteManager.getRoutes()) {
                    sender.sendMessage(MM.deserialize("<aqua>" + r.id() + "</aqua> <gray>(" + r.worldName() + ", " + r.waypoints().size() + " pts, " + r.extractStations().size() + " stations, loop=" + r.loop() + ")"));
                }
                if (transitRouteManager.getRoutes().isEmpty()) {
                    sender.sendMessage(MM.deserialize("<gray>No transit routes configured yet."));
                }
            }
            case "spawn" -> {
                if (args.length < 4) {
                    sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin route spawn <routeId> <templateId>"));
                    return;
                }
                var shuttle = transitRouteManager.spawnAutonomousShuttle(args[2], args[3]);
                sender.sendMessage(MM.deserialize(shuttle.isPresent()
                        ? "<green>🚊 Spawned autonomous shuttle on route <gold>" + args[2] + "</gold>."
                        : "<red>Failed (check route has >=2 points and valid template)."));
            }
            case "stop" -> {
                transitRouteManager.despawnAll();
                sender.sendMessage(MM.deserialize("<yellow>Stopped all active autonomous transit shuttles."));
            }
            case "delete" -> {
                if (args.length < 3) return;
                sender.sendMessage(MM.deserialize(transitRouteManager.deleteRoute(args[2])
                        ? "<green>Deleted route " + args[2] : "<red>Route not found."));
            }
            case "save" -> {
                transitRouteManager.save();
                sender.sendMessage(MM.deserialize("<green>Saved routes.yml."));
            }
            default -> sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin route <create|addpoint|addstation|list|spawn|stop|delete|save>"));
        }
    }

    private void handleRoadAdmin(CommandSender sender, String[] args) {
        if (trafficManager == null) {
            sender.sendMessage(MM.deserialize("<red>Traffic manager not initialized."));
            return;
        }
        RoadGraph graph = trafficManager.getRoadGraph();
        if (args.length < 2) {
            sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin road <wand|node|connect|stop|speed|list|clear|toggle|status>"));
            return;
        }
        String sub = args[1].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "wand" -> {
                if (!(sender instanceof Player p)) return;
                VehicleItemManager.giveItemOrDrop(p, itemManager.createRoadWand());
                p.sendMessage(MM.deserialize("<gold>🛣 Given Road Wand! Left-Click to add & auto-connect nodes, Right-Click to select, Shift+Right-Click to toggle STOP."));
            }
            case "node" -> {
                if (!(sender instanceof Player p)) return;
                var l = p.getLocation();
                String id = args.length >= 3 ? args[2] : graph.nextAutoId();
                double speed = args.length >= 4 ? parseDouble(args[3], 38.0) : 38.0;
                graph.putNode(new RoadNode(id, l.getWorld().getName(), l.getX(), l.getY(), l.getZ(), speed, false, new ArrayList<>()));
                trafficManager.save();
                p.sendMessage(MM.deserialize("<green>Added road node <yellow>" + id + "</yellow> (speed=" + speed + ")."));
            }
            case "connect" -> {
                if (args.length < 4) {
                    sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin road connect <fromId> <toId>"));
                    return;
                }
                boolean ok = graph.connect(args[2], args[3]);
                trafficManager.save();
                sender.sendMessage(MM.deserialize(ok ? "<green>Connected " + args[2] + " -> " + args[3] : "<red>Invalid node IDs."));
            }
            case "stop" -> {
                if (args.length < 3) return;
                boolean isStop = graph.toggleStop(args[2]);
                trafficManager.save();
                sender.sendMessage(MM.deserialize("<gold>Node " + args[2] + " STOP = " + (isStop ? "<red>ON" : "<green>OFF")));
            }
            case "speed" -> {
                if (args.length < 4) return;
                boolean ok = graph.setSpeed(args[2], parseDouble(args[3], 38.0));
                trafficManager.save();
                sender.sendMessage(MM.deserialize(ok ? "<green>Updated speed limit on " + args[2] : "<red>Node not found."));
            }
            case "list", "status" -> sender.sendMessage(MM.deserialize(String.format(
                    "<aqua>🛣 Traffic: <white>%s</white> | Active cars: <gold>%d</gold> | Road nodes: <gold>%d</gold>",
                    trafficManager.isEnabled() ? "ON" : "OFF", trafficManager.getActiveCount(), graph.size()
            )));
            case "toggle" -> {
                boolean next = !trafficManager.isEnabled();
                trafficManager.setEnabled(next);
                sender.sendMessage(MM.deserialize("<gold>🛣 Ambient NPC Traffic: " + (next ? "<green>ENABLED" : "<red>DISABLED")));
            }
            case "clear" -> {
                trafficManager.despawnAll();
                graph.clear();
                trafficManager.save();
                sender.sendMessage(MM.deserialize("<yellow>Cleared all road nodes and despawned ambient traffic."));
            }
            default -> sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin road <wand|node|connect|stop|speed|list|clear|toggle|status>"));
        }
    }

    private void handleCalibrate(CommandSender sender, String[] args) {
        List<String> keys = List.of("skin-height", "skin-scale", "skin-yaw-offset", "seat-height");
        if (args.length < 3 || !keys.contains(args[1].toLowerCase(Locale.ROOT))) {
            sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin calibrate <" + String.join("|", keys) + "> <value>"));
            for (String key : keys) {
                sender.sendMessage(MM.deserialize("<gray>  " + key + " = <white>" + plugin.getConfig().getDouble("vehiclesplus." + key)));
            }
            return;
        }
        double value;
        try {
            value = Double.parseDouble(args[2]);
        } catch (NumberFormatException e) {
            sender.sendMessage(MM.deserialize("<red>Not a valid number."));
            return;
        }
        String key = args[1].toLowerCase(Locale.ROOT);
        plugin.getConfig().set("vehiclesplus." + key, value);
        plugin.saveConfig();
        plugin.applyVehiclesPlusCalibration();
        for (ActiveVehicle av : vehicleManager.getActiveVehicles()) {
            vehicleManager.getRenderer().invalidateTransforms(av);
            vehicleManager.getRenderer().updateTransforms(av, 0.05);
        }
        sender.sendMessage(MM.deserialize("<green>✔ Set vehiclesplus." + key + " = " + value + " and applied live."));
    }

    private ActiveVehicle findTargetVehicle(Player player, double maxRadius) {
        ActiveVehicle seated = vehicleManager.getVehicleForPassenger(player).orElse(null);
        if (seated != null) return seated;
        return findNearestAnyVehicle(player, maxRadius);
    }

    private ActiveVehicle findNearestAnyVehicle(Player player, double maxRadius) {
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
                case "cvadmin", "cva", "vadmin", "vehicleadmin", "vehiclesadmin" -> List.of("spawn", "showroom", "removeshowroom", "givekey", "givefx", "giveitem", "givevoucher", "bay", "pump", "route", "road", "impoundzone", "camera", "audit", "ticket", "migrate", "reload", "calibrate", "generatepack", "impound", "release", "perf", "stats");
                default -> {
                    List<String> vSubs = new ArrayList<>(List.of("guide", "garage", "bay", "shop", "fuel", "paint", "fx", "cruise", "horn", "lock", "lights", "siren", "doors", "signal", "dump", "camera", "hood", "diagnose", "rename", "recover", "hitch", "unhitch", "load", "unload", "share", "unshare", "shared", "plate", "contract", "tickets", "insurance", "register", "engine", "rekey", "find", "sell", "accept", "decline"));
                    if (CityPermissions.isMechanic(sender)) {
                        vSubs.add("mechanic");
                    }
                    if (CityPermissions.isPolice(sender)) {
                        vSubs.add("clamp");
                        vSubs.add("impound");
                        vSubs.add("release");
                        vSubs.add("loadprisoner");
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
            if ("calibrate".equals(sub)) {
                return filterPrefix(List.of("skin-height", "skin-scale", "skin-yaw-offset", "seat-height"), prefix);
            }
            if ("spawn".equals(sub) || "showroom".equals(sub)) {
                return filterPrefix(vehicleManager.getTemplateRegistryMap().keySet(), prefix);
            }
            if ("fx".equals(sub) || "wrap".equals(sub)) {
                List<String> opts = new ArrayList<>(VipFxWrap.allIds());
                opts.add("none");
                return filterPrefix(opts, prefix);
            }
            if ("cruise".equals(sub) || "limiter".equals(sub)) {
                return filterPrefix(List.of("off", "30", "50", "60", "80", "100"), prefix);
            }
            if ("bay".equals(sub)) {
                if (isAdminCmd(cmd)) {
                    return filterPrefix(List.of("set", "remove", "list"), prefix);
                }
                if (garageBayManager != null) {
                    return filterPrefix(garageBayManager.getBays().stream().map(GarageBayManager.BayLocation::name).toList(), prefix);
                }
            }
            if ("pump".equals(sub)) {
                return filterPrefix(List.of("add", "remove", "list"), prefix);
            }
            if ("signal".equals(sub) || "blinker".equals(sub) || "blinkers".equals(sub)) {
                return filterPrefix(List.of("left", "right", "hazard", "off"), prefix);
            }
            if ("sell".equals(sub) || "givevoucher".equals(sub) || "givekey".equals(sub) || "givefx".equals(sub) || "share".equals(sub)) {
                return null; // Bukkit player name completion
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
            if ("contract".equals(sub) || "contracts".equals(sub)) {
                return filterPrefix(List.of("rent", "lease", "finance", "accept", "decline", "return", "cancel", "pay", "list"), prefix);
            }
            if ("tickets".equals(sub) || "ticket".equals(sub)) {
                return filterPrefix(isAdminCmd(cmd) ? List.of("waive") : List.of("pay"), prefix);
            }
            if ("insurance".equals(sub)) {
                return filterPrefix(List.of("buy", "claim"), prefix);
            }
            if ("plate".equals(sub)) {
                return filterPrefix(List.of("set"), prefix);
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
            if ("givefx".equals(sub)) {
                return filterPrefix(VipFxWrap.allIds(), prefix);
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
            if (("contract".equals(sub) || "contracts".equals(sub))) {
                if ("rent".equals(arg1) || "lease".equals(arg1) || "finance".equals(arg1)) {
                    return null;
                }
                if (("return".equals(arg1) || "cancel".equals(arg1) || "pay".equals(arg1))
                        && agreementManager != null && sender instanceof Player p) {
                    List<String> ids = new ArrayList<>();
                    for (var ag : agreementManager.getAgreementsForPlayer(p.getUniqueId())) {
                        if (ag.plate != null) ids.add(ag.plate);
                        ids.add(ag.shortId());
                    }
                    return filterPrefix(ids, prefix);
                }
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
        player.sendMessage(MM.deserialize("<aqua>═══ Diagnostics: <gold>" + ov.getLicensePlate() + "</gold> ═══\n"
                + com.cityvehicles.repair.RepairManager.formatDiagnostics(ov)
                + String.format("\n<gray>HP: <white>%.0f/%.0f</white> | Fuel: <gold>%.1f/%.1fL (%s)</gold>",
                ov.getCurrentHealth(), target.getTemplate().stats().maxHealth(),
                ov.getCurrentFuel(), ov.getEffectiveFuelTankLiters(target.getTemplate()), target.getTemplate().stats().fuelTypeId())));
    }

    private void handleGiveItem(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(MM.deserialize("<yellow>Usage: /vadmin giveitem <player> <" + String.join("|", VehicleItemManager.allToolItemIds()) + ">"));
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage(MM.deserialize("<red>Player not found: " + args[1]));
            return;
        }
        ItemStack stack = itemManager.createItemById(args[2]);
        if (stack == null) {
            sender.sendMessage(MM.deserialize("<red>Unknown item id: " + args[2]));
            return;
        }
        target.getInventory().addItem(stack).values().forEach(left ->
                target.getWorld().dropItemNaturally(target.getLocation(), left));
        sender.sendMessage(MM.deserialize("<green>✔ Gave <gold>" + args[2] + "</gold> to <white>" + target.getName() + "</white> (ready for Minetorio recipes)."));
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
        if (args.length < 2 || "shared".equalsIgnoreCase(args[0])) {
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
        if (!CityPermissions.hasPoliceAction(player, CityPermissions.POLICE_PLATE)) {
            player.sendMessage(MM.deserialize("<red>Only police officers can run plate lookups."));
            return;
        }
        if (args.length < 2) {
            player.sendMessage(MM.deserialize("<yellow>Usage: /cv plate <ABC-123>  |  /cv plate set <NEWPLATE>"));
            return;
        }
        String query = args[1].trim();
        OwnedVehicle ov = vehicleManager.findVehicleByPlate(query).orElse(null);
        if (ov == null) {
            player.sendMessage(MM.deserialize("<red>No registered vehicle found with plate <white>" + query + "</white>."));
            return;
        }
        String ownerName = ov.getOwnerUuid() != null ? String.valueOf(Bukkit.getOfflinePlayer(ov.getOwnerUuid()).getName()) : "Server/City";
        ActiveVehicle live = vehicleManager.getActiveVehicle(ov.getVehicleUuid()).orElse(null);
        String locStr = live != null && live.getLocation().getWorld() != null
                ? String.format("%s (%.0f, %.0f, %.0f)", live.getLocation().getWorld().getName(), live.getLocation().getX(), live.getLocation().getY(), live.getLocation().getZ())
                : "Stored in garage";
        player.sendMessage(MM.deserialize(
                "<aqua>═══ DMV Plate Lookup: <gold>" + ov.getLicensePlate() + "</gold> ═══\n"
                        + "<gray>Model: <white>" + ov.getTemplateId() + " <dark_gray>| <gray>Owner: <white>" + ownerName + "\n"
                        + "<gray>Status: " + (ov.isImpounded() ? "<red>IMPOUNDED" : (CityPermissions.isTitleLocked(ov) ? "<aqua>UNDER CONTRACT" : "<green>ACTIVE"))
                        + " <dark_gray>| <gray>Lock: " + (ov.isLocked() ? "<red>LOCKED" : "<green>OPEN")
                        + " <dark_gray>| <gray>Tickets: <yellow>" + (ticketManager != null ? ticketManager.forPlate(ov.getLicensePlate()).stream().filter(t -> !t.isPaid()).count() : 0) + "\n"
                        + "<gray>Location: <white>" + locStr
        ));
    }

    private void handleContractCommand(Player player, String[] args) {
        if (agreementManager == null) {
            player.sendMessage(MM.deserialize("<red>Contracts are currently disabled."));
            return;
        }
        if (args.length < 2 || "list".equalsIgnoreCase(args[1])) {
            var list = agreementManager.getAgreementsForPlayer(player.getUniqueId());
            if (list.isEmpty()) {
                player.sendMessage(MM.deserialize("<gray>No active contracts. Usage: <yellow>/cv contract <rent|lease|finance|accept|decline|return|cancel|pay|list>"));
                return;
            }
            long now = System.currentTimeMillis();
            player.sendMessage(MM.deserialize("<aqua>═══ Active Contracts ═══"));
            for (var a : list) {
                String role = player.getUniqueId().toString().equals(a.lessorUuid) ? "OWNER" : "LESSEE";
                String info = a.type == VehicleAgreement.Type.FINANCE
                        ? "bal " + economy.format(a.remainingBalance)
                        : "ends in " + AgreementManager.formatTimeRemaining(a.endsAt, now);
                player.sendMessage(MM.deserialize("<gold>#" + a.shortId() + "</gold> <white>" + a.type.name() + " (" + a.plate + ") <gray>[" + role + "] " + info));
            }
            return;
        }
        String sub = args[1].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "accept" -> agreementManager.acceptPendingOffer(player);
            case "decline" -> agreementManager.declinePendingOffer(player);
            case "return" -> {
                if (args.length < 3) { player.sendMessage(MM.deserialize("<yellow>Usage: /cv contract return <plate|id>")); return; }
                agreementManager.returnEarly(player, args[2]);
            }
            case "cancel" -> {
                if (args.length < 3) { player.sendMessage(MM.deserialize("<yellow>Usage: /cv contract cancel <plate|id>")); return; }
                agreementManager.requestMutualCancel(player, args[2]);
            }
            case "pay" -> {
                if (args.length < 3) { player.sendMessage(MM.deserialize("<yellow>Usage: /cv contract pay <plate|id> [all]")); return; }
                agreementManager.payFinance(player, args[2], args.length >= 4 && "all".equalsIgnoreCase(args[3]));
            }
            case "rent" -> {
                if (args.length < 6) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /cv contract rent <player> <fee> <deposit> <duration e.g. 1h|24h> [trunk:true|false]"));
                    return;
                }
                Player target = Bukkit.getPlayerExact(args[2]);
                ActiveVehicle car = findTargetOwnedOrSeatedVehicle(player);
                if (target == null || car == null) { player.sendMessage(MM.deserialize("<red>Specify an online player while in/near your vehicle.")); return; }
                double fee = parseDouble(args[3], -1), dep = parseDouble(args[4], -1);
                long dur = parseDurationMs(args[5]);
                boolean trunk = args.length >= 7 && args[6].equalsIgnoreCase("trunk:true");
                if (fee < 0 || dep < 0 || dur <= 0) { player.sendMessage(MM.deserialize("<red>Invalid fee, deposit, or duration.")); return; }
                agreementManager.createOffer(player, target, car.getOwnedVehicle(), VehicleAgreement.Type.RENTAL, fee, dep, 0, 86_400_000L, 0, dur, trunk)
                        .ifPresent(a -> {
                            player.sendMessage(MM.deserialize("<green>📄 Sent RENTAL offer <gold>#" + a.shortId() + "</gold> to <white>" + target.getName() + "</white>."));
                            target.sendMessage(MM.deserialize("<aqua>📄 <white>" + player.getName() + "</white> offered to RENT <gold>" + a.plate + "</gold> for <white>" + args[5] + "</white>: fee <green>" + economy.format(fee) + "</green> + escrowed deposit <gold>" + economy.format(dep) + "</gold>. "
                                    + MessageService.acceptDeclineButtons("/cv contract accept", "/cv contract decline",
                                    "<green>Accept rental contract #" + a.shortId(), "<red>Decline rental offer")));
                        });
            }
            case "lease" -> {
                if (args.length < 7) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /cv contract lease <player> <installment> <deposit> <interval e.g. 24h> <duration e.g. 7d>"));
                    return;
                }
                Player target = Bukkit.getPlayerExact(args[2]);
                ActiveVehicle car = findTargetOwnedOrSeatedVehicle(player);
                if (target == null || car == null) { player.sendMessage(MM.deserialize("<red>Specify an online player while in/near your vehicle.")); return; }
                double inst = parseDouble(args[3], -1), dep = parseDouble(args[4], -1);
                long interval = parseDurationMs(args[5]), dur = parseDurationMs(args[6]);
                if (inst < 0 || dep < 0 || interval <= 0 || dur <= 0) { player.sendMessage(MM.deserialize("<red>Invalid amounts or durations.")); return; }
                agreementManager.createOffer(player, target, car.getOwnedVehicle(), VehicleAgreement.Type.LEASE, inst, dep, inst, interval, 0, dur, false)
                        .ifPresent(a -> {
                            player.sendMessage(MM.deserialize("<green>📄 Sent LEASE offer <gold>#" + a.shortId() + "</gold> to <white>" + target.getName() + "</white>."));
                            target.sendMessage(MM.deserialize("<aqua>📄 <white>" + player.getName() + "</white> offered to LEASE <gold>" + a.plate + "</gold>: <green>" + economy.format(inst) + "</green>/" + args[5] + " + deposit <gold>" + economy.format(dep) + "</gold> for " + args[6] + ". "
                                    + MessageService.acceptDeclineButtons("/cv contract accept", "/cv contract decline",
                                    "<green>Accept lease contract #" + a.shortId(), "<red>Decline lease offer")));
                        });
            }
            case "finance" -> {
                if (args.length < 7) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /cv contract finance <player> <downPayment> <installment> <terms> <interval e.g. 24h>"));
                    return;
                }
                Player target = Bukkit.getPlayerExact(args[2]);
                ActiveVehicle car = findTargetOwnedOrSeatedVehicle(player);
                if (target == null || car == null) { player.sendMessage(MM.deserialize("<red>Specify an online player while in/near your vehicle.")); return; }
                double down = parseDouble(args[3], -1), inst = parseDouble(args[4], -1);
                int terms = (int) parseDouble(args[5], 0);
                long interval = parseDurationMs(args[6]);
                if (down < 0 || inst <= 0 || terms < 1 || interval <= 0) { player.sendMessage(MM.deserialize("<red>Invalid amounts, terms, or interval.")); return; }
                agreementManager.createOffer(player, target, car.getOwnedVehicle(), VehicleAgreement.Type.FINANCE, down, 0, inst, interval, terms, 0, true)
                        .ifPresent(a -> {
                            player.sendMessage(MM.deserialize("<green>📄 Sent FINANCE offer <gold>#" + a.shortId() + "</gold> to <white>" + target.getName() + "</white>."));
                            target.sendMessage(MM.deserialize("<aqua>📄 <white>" + player.getName() + "</white> offered to FINANCE <gold>" + a.plate + "</gold>: down <green>" + economy.format(down) + "</green> + <yellow>" + terms + "x " + economy.format(inst) + "</yellow>/" + args[6] + ". "
                                    + MessageService.acceptDeclineButtons("/cv contract accept", "/cv contract decline",
                                    "<green>Accept finance contract #" + a.shortId(), "<red>Decline finance offer")));
                        });
            }
            default -> player.sendMessage(MM.deserialize("<yellow>Usage: /cv contract <rent|lease|finance|accept|decline|return|cancel|pay|list>"));
        }
    }

    private void handleTicketsCommand(Player player, String[] args) {
        if (ticketManager == null) return;
        if (args.length >= 3 && "pay".equalsIgnoreCase(args[1])) {
            if ("all".equalsIgnoreCase(args[2])) {
                int paidCount = 0;
                for (var t : ticketManager.outstandingForOwner(player.getUniqueId())) {
                    if (ticketManager.pay(player, t.id(), economy, taxesBridge)) paidCount++;
                }
                player.sendMessage(MM.deserialize("<green>✔ Paid <gold>" + paidCount + "</gold> ticket(s)."));
                return;
            }
            long id = (long) parseDouble(args[2], -1);
            if (ticketManager.pay(player, id, economy, taxesBridge)) {
                player.sendMessage(MM.deserialize("<green>✔ Paid ticket #" + id + "."));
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
        player.sendMessage(MM.deserialize("<gray>Pay individually or " + payAllBtn));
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
                ? "<green>🛡 Insured for " + AgreementManager.formatTimeRemaining(ov.getInsuredUntilMs(), now) + (ov.isInsuranceClaimUsed() ? " <gray>(claim used)" : " <aqua>(claim ready)")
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
        if (args.length < 2) {
            if (current.isCruiseActive()) {
                current.clearCruiseControl();
                player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 0.85f);
                player.sendMessage(MM.deserialize("<yellow>⏱ Cruise control turned OFF."));
            } else if (Math.abs(current.getCurrentSpeedKmh()) >= 10.0) {
                double maxAllowed = current.getOwnedVehicle().getEffectiveMaxSpeedKmh(current.getTemplate());
                double target = Math.max(10.0, Math.min(maxAllowed, Math.abs(current.getCurrentSpeedKmh())));
                current.setCruiseSpeedKmh(target);
                player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.8f, 1.35f);
                player.sendMessage(MM.deserialize(String.format(
                        "<aqua>⏱ Cruise control / limiter set to <gold>%.0f km/h</gold>. <gray>(Brake, Space, or /v cruise off to cancel)", target)));
            } else {
                player.sendMessage(MM.deserialize("<yellow>Usage: /v cruise <kmh|off> <gray>(or drive >= 10 km/h and run /v cruise)"));
            }
            return;
        }
        String raw = args[1].trim().toLowerCase(Locale.ROOT);
        if ("off".equals(raw) || "clear".equals(raw) || "none".equals(raw) || "0".equals(raw)) {
            current.clearCruiseControl();
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 0.85f);
            player.sendMessage(MM.deserialize("<yellow>⏱ Cruise control turned OFF."));
            return;
        }
        double requested = parseDouble(raw, -1.0);
        if (!Double.isFinite(requested) || requested <= 0.0) {
            player.sendMessage(MM.deserialize("<red>Invalid speed. Example: <yellow>/v cruise 50</yellow> or <yellow>/v cruise off</yellow>."));
            return;
        }
        double maxAllowed = Math.max(10.0, current.getOwnedVehicle().getEffectiveMaxSpeedKmh(current.getTemplate()));
        double clamped = Math.max(10.0, Math.min(maxAllowed, requested));
        current.setCruiseSpeedKmh(clamped);
        player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.8f, 1.35f);
        player.sendMessage(MM.deserialize(String.format(
                "<aqua>⏱ Cruise control / limiter set to <gold>%.0f km/h</gold>. <gray>(Brake, Space, or /v cruise off to cancel)", clamped)));
    }

    private void handleDeclineCommand(Player player) {
        if (agreementManager != null && agreementManager.hasPendingOffer(player.getUniqueId())) {
            agreementManager.declinePendingOffer(player);
            return;
        }
        if (mechanicInvoiceManager != null && mechanicInvoiceManager.declineInvoice(player)) {
            return;
        }
        PendingSale sale = pendingSales.remove(player.getUniqueId());
        if (sale != null && System.currentTimeMillis() <= sale.expiresAtMs()) {
            player.sendMessage(MM.deserialize("<yellow>✖ Declined vehicle sale offer."));
            Player seller = Bukkit.getPlayer(sale.sellerUuid());
            if (seller != null) {
                seller.sendMessage(MM.deserialize("<yellow>" + player.getName() + " declined your vehicle sale offer."));
            }
            return;
        }
        player.sendMessage(MM.deserialize("<gray>No pending offer or invoice to decline."));
    }

    private void handleRekeyCommand(Player player) {
        ActiveVehicle target = findTargetOwnedOrSeatedVehicle(player);
        if (target == null) { player.sendMessage(MM.deserialize("<yellow>Sit in or stand near your vehicle.")); return; }
        OwnedVehicle ov = target.getOwnedVehicle();
        if (CityPermissions.isTitleLocked(ov)) {
            player.sendMessage(MM.deserialize("<red>" + CityPermissions.describeTitleLock(ov)));
            return;
        }
        int newGen = ov.rekey();
        vehicleManager.saveOwnedVehicle(ov);
        if (auditLog != null) auditLog.log(player, "REKEY", ov, "gen=" + newGen);
        VehicleItemManager.giveItemOrDrop(player, itemManager.createKeyfob(ov.getVehicleUuid(), ov.getCustomName(), newGen));
        player.sendMessage(MM.deserialize("<green>🔑 Rekeyed <white>" + ov.getLicensePlate() + "</white>! All old keys invalidated; fresh keyfob added."));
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

    private void handleAuditAdmin(CommandSender sender, String[] args) {
        if (auditLog == null || args.length < 2) {
            sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin audit <plate|player|uuid>"));
            return;
        }
        try {
            var rows = auditLog.query(args[1], 15);
            if (rows.isEmpty()) {
                sender.sendMessage(MM.deserialize("<gray>No audit entries found for '" + args[1] + "'."));
                return;
            }
            sender.sendMessage(MM.deserialize("<aqua>═══ Audit Log (" + args[1] + ") ═══"));
            for (var r : rows) {
                sender.sendMessage(MM.deserialize("<gray>[" + r.action() + "] <gold>" + r.plate() + "</gold> <white>" + r.actor() + " <gray>" + r.details()));
            }
        } catch (Exception e) {
            sender.sendMessage(MM.deserialize("<red>Audit query failed: " + e.getMessage()));
        }
    }

    private void handleTicketAdmin(CommandSender sender, String[] args) {
        if (ticketManager == null || args.length < 3 || !"waive".equalsIgnoreCase(args[1])) {
            sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin ticket waive <id>"));
            return;
        }
        long id = (long) parseDouble(args[2], -1);
        sender.sendMessage(MM.deserialize(ticketManager.markPaid(id)
                ? "<green>✔ Waived ticket #" + id + "."
                : "<red>Ticket #" + id + " not found or already paid."));
    }

    private static long parseDurationMs(String token) {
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

    private void handleImpoundZoneAdmin(CommandSender sender, String[] args) {
        if (enforcementManager == null) return;
        if (args.length < 2 || "list".equalsIgnoreCase(args[1])) {
            sender.sendMessage(MM.deserialize("<aqua>Impound Dropoff Zones (" + enforcementManager.getImpoundZones().size() + "):"));
            for (var z : enforcementManager.getImpoundZones()) {
                sender.sendMessage(MM.deserialize(String.format("<gray>• <gold>%s</gold> (%s %.0f, %.0f, %.0f r=%.0f)", z.id(), z.world(), z.x(), z.y(), z.z(), z.radius())));
            }
            return;
        }
        if ("create".equalsIgnoreCase(args[1]) && sender instanceof Player p && args.length >= 3) {
            double r = args.length >= 4 ? Math.max(2.0, parseDouble(args[3], 12.0)) : 12.0;
            var loc = p.getLocation();
            enforcementManager.addImpoundZone(new EnforcementManager.ImpoundZone(args[2], loc.getWorld().getName(), loc.getX(), loc.getY(), loc.getZ(), r));
            sender.sendMessage(MM.deserialize("<green>✔ Created impound dropoff zone <gold>" + args[2] + "</gold> (radius " + r + ")."));
            return;
        }
        if ("remove".equalsIgnoreCase(args[1]) && args.length >= 3) {
            boolean ok = enforcementManager.removeImpoundZone(args[2]);
            sender.sendMessage(MM.deserialize(ok ? "<green>✔ Removed impound zone." : "<red>Zone not found."));
            return;
        }
        sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin impoundzone <create <id> [radius]|remove <id>|list>"));
    }

    private void handleCameraAdmin(CommandSender sender, String[] args) {
        if (enforcementManager == null) return;
        if (args.length < 2 || "list".equalsIgnoreCase(args[1])) {
            sender.sendMessage(MM.deserialize("<aqua>Speed Cameras (" + enforcementManager.getSpeedCameras().size() + "):"));
            for (var c : enforcementManager.getSpeedCameras()) {
                sender.sendMessage(MM.deserialize(String.format("<gray>• <gold>%s</gold> limit=%.0f km/h fine=%.0f r=%.0f", c.id(), c.limitKmh(), c.fineAmount(), c.radius())));
            }
            return;
        }
        if ("create".equalsIgnoreCase(args[1]) && sender instanceof Player p && args.length >= 5) {
            double limit = Math.max(10.0, parseDouble(args[3], 80.0));
            double fine = Math.max(0.0, parseDouble(args[4], 250.0));
            double r = args.length >= 6 ? Math.max(2.0, parseDouble(args[5], 12.0)) : 12.0;
            var loc = p.getLocation();
            enforcementManager.addSpeedCamera(new EnforcementManager.SpeedCamera(args[2], loc.getWorld().getName(), loc.getX(), loc.getY(), loc.getZ(), r, limit, fine));
            sender.sendMessage(MM.deserialize("<green>✔ Placed speed camera <gold>" + args[2] + "</gold> (limit " + limit + " km/h, fine " + economy.format(fine) + ")."));
            return;
        }
        if ("remove".equalsIgnoreCase(args[1]) && args.length >= 3) {
            boolean ok = enforcementManager.removeSpeedCamera(args[2]);
            sender.sendMessage(MM.deserialize(ok ? "<green>✔ Removed speed camera." : "<red>Camera not found."));
            return;
        }
        sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin camera <create <id> <limitKmh> <fine> [radius]|remove <id>|list>"));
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

    private static double parseDouble(String s, double fallback) {
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
