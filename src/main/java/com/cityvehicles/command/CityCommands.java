package com.cityvehicles.command;

import com.cityvehicles.CityVehiclesPlugin;
import com.cityvehicles.gui.GuiManager;
import com.cityvehicles.importer.InfiniteVehiclesImporter;
import com.cityvehicles.importer.VehiclesPlusMigrator;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.render.BbModelZeroPackCompiler;
import com.cityvehicles.render.TintablePackGenerator;
import com.cityvehicles.storage.DatabaseManager;
import com.cityvehicles.web.WebStudioServer;
import com.cityvehicles.workshop.WorkshopManager;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Unified command executor and tab completer for `/vehicle`, `/garage`, `/fuel`, `/vworkshop`, `/vstudio`, and `/vadmin`.
 */
public class CityCommands implements CommandExecutor, TabCompleter {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    private final VehicleManager vehicleManager;
    private final DatabaseManager databaseManager;
    private final VehicleItemManager itemManager;
    private final GuiManager guiManager;
    private final WorkshopManager workshopManager;
    private final WebStudioServer webStudioServer;
    private final Path dataFolder;

    public CityCommands(
            VehicleManager vehicleManager,
            DatabaseManager databaseManager,
            VehicleItemManager itemManager,
            GuiManager guiManager,
            WorkshopManager workshopManager,
            WebStudioServer webStudioServer,
            Path dataFolder
    ) {
        this.vehicleManager = vehicleManager;
        this.databaseManager = databaseManager;
        this.itemManager = itemManager;
        this.guiManager = guiManager;
        this.workshopManager = workshopManager;
        this.webStudioServer = webStudioServer;
        this.dataFolder = dataFolder;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        String cmd = command.getName().toLowerCase();
        return switch (cmd) {
            case "garage" -> handleGarage(sender, args);
            case "fuel" -> handleFuel(sender, args);
            case "vworkshop" -> handleWorkshop(sender, args);
            case "vstudio" -> handleStudio(sender, args);
            case "vadmin" -> handleAdmin(sender, args);
            default -> handleVehicle(sender, args);
        };
    }

    private boolean handleVehicle(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Players only.");
            return true;
        }
        if (args.length == 0) {
            Garage g = vehicleManager.getOrCreatePersonalGarage(player.getUniqueId(), player.getUniqueId().toString());
            guiManager.openGarageMenu(player, g);
            return true;
        }
        String sub = args[0].toLowerCase();
        switch (sub) {
            case "guide", "help", "handbook", "info" -> {
                guiManager.openGuideMenu(player);
                player.sendMessage(MM.deserialize("""
                        <dark_gray>━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━</dark_gray>
                        <aqua><bold>📘 CityVehicles — Quick Reference Guide</bold></aqua>
                        <gray>• <yellow>/v</yellow>, <yellow>/vehicles</yellow>, <yellow>/cv</yellow>, <yellow>/garage</yellow> — Open Personal Garage
                        <gray>• <yellow>/v shop</yellow> — Browse 100+ 3D Zero-Pack Vehicles in Dealership
                        <gray>• <yellow>/v fuel</yellow> or <yellow>/fuel</yellow> — Jerrycans, Paint Spray Guns & Repair Kits
                        <gray>• <yellow>/v spawn <id></yellow> — Spawn any registered vehicle blueprint
                        <gray>• <yellow>/v recover</yellow> — Roadside Tow recovery if stalled in deep water
                        <gray>• <yellow>/v hitch</yellow> / <yellow>/v unhitch</yellow> — Tow nearby vehicles
                        <gray>• <yellow>/vworkshop</yellow> — In-game 3D Voxel Scanner & Wrench Bone Tagger
                        <gray>• <yellow>/vstudio [id]</yellow> — Launch Three.js 3D Web Vehicle Studio
                        <dark_gray>━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━</dark_gray>"""));
            }
            case "shop", "buy", "dealership" -> guiManager.openDealershipShop(player);
            case "garage", "list" -> {
                Garage g = vehicleManager.getOrCreatePersonalGarage(player.getUniqueId(), player.getUniqueId().toString());
                guiManager.openGarageMenu(player, g);
            }
            case "fuel", "tools" -> guiManager.openFuelAndUtilityShop(player);
            case "studio" -> handleStudio(player, args.length > 1 ? new String[]{args[1]} : new String[0]);
            case "workshop" -> handleWorkshop(player, args.length > 1 ? java.util.Arrays.copyOfRange(args, 1, args.length) : new String[0]);
            case "spawn" -> {
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /vehicle spawn <templateId>"));
                    return true;
                }
                String tplId = args[1];
                VehicleTemplate tpl = vehicleManager.getTemplate(tplId).orElse(null);
                if (tpl == null) {
                    player.sendMessage(MM.deserialize("<red>Unknown template: " + tplId));
                    return true;
                }
                OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), tpl.id(), player.getUniqueId());
                ov.setCustomName(tpl.displayName());
                ov.setCurrentFuel(tpl.stats().baseFuelTankLiters());
                ov.setCurrentHealth(tpl.stats().maxHealth());
                vehicleManager.registerOwnedVehicle(ov);
                vehicleManager.spawnVehicle(ov, player.getLocation(), player);
                player.sendMessage(MM.deserialize("<green>✔ Spawned 3D zero-pack vehicle <gold>" + tpl.displayName() + "</gold>!"));
            }
            case "recover", "tow" -> {
                // Roadside ANWB / water stall recovery
                for (ActiveVehicle av : vehicleManager.getActiveVehicles()) {
                    if (player.getUniqueId().equals(av.getOwnedVehicle().getOwnerUuid())) {
                        av.setWaterStalled(false);
                        av.setLocation(player.getLocation());
                        player.sendMessage(MM.deserialize("<green>🛟 Roadside Tow Service recovered your vehicle to your location!"));
                        return true;
                    }
                }
                player.sendMessage(MM.deserialize("<yellow>No active vehicle found to recover."));
            }
            case "hitch" -> {
                ActiveVehicle current = vehicleManager.getVehicleForPassenger(player).orElse(null);
                if (current == null) {
                    player.sendMessage(MM.deserialize("<red>Sit in the towing vehicle first, then run /vehicle hitch."));
                    return true;
                }
                for (ActiveVehicle other : vehicleManager.getActiveVehicles()) {
                    if (!other.getVehicleUuid().equals(current.getVehicleUuid())
                            && other.getLocation().distanceSquared(current.getLocation()) < 64.0) {
                        current.setTowedVehicleUuid(other.getVehicleUuid());
                        other.setTowingVehicleUuid(current.getVehicleUuid());
                        player.sendMessage(MM.deserialize("<green>🔗 Hitched <gold>" + other.getOwnedVehicle().getCustomName() + "</gold> to your tow bar!"));
                        return true;
                    }
                }
                player.sendMessage(MM.deserialize("<yellow>No nearby vehicle within 8 blocks to hitch."));
            }
            case "unhitch" -> {
                ActiveVehicle current = vehicleManager.getVehicleForPassenger(player).orElse(null);
                if (current != null && current.getTowedVehicleUuid() != null) {
                    current.setTowedVehicleUuid(null);
                    player.sendMessage(MM.deserialize("<yellow>⛓ Unhitched towed vehicle."));
                }
            }
            case "paint", "color", "tint" -> {
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /v paint <#RRGGBB|reset>"));
                    return true;
                }
                ActiveVehicle target = vehicleManager.getVehicleForPassenger(player).orElse(null);
                if (target == null) {
                    double bestDistSq = 36.0;
                    for (ActiveVehicle av : vehicleManager.getActiveVehicles()) {
                        if (av.getLocation().getWorld() == player.getWorld()) {
                            double d = av.getLocation().distanceSquared(player.getLocation());
                            if (d < bestDistSq) {
                                bestDistSq = d;
                                target = av;
                            }
                        }
                    }
                }
                if (target == null) {
                    player.sendMessage(MM.deserialize("<red>Sit in or stand within 6 blocks of a vehicle to paint it."));
                    return true;
                }
                String rawColor = args[1].trim();
                int paintRgb;
                if ("reset".equalsIgnoreCase(rawColor) || "default".equalsIgnoreCase(rawColor) || "original".equalsIgnoreCase(rawColor)) {
                    paintRgb = -1;
                } else {
                    try {
                        String hexStr = rawColor.startsWith("#") ? rawColor.substring(1) : rawColor;
                        paintRgb = Integer.parseInt(hexStr, 16) & 0xFFFFFF;
                    } catch (NumberFormatException e) {
                        player.sendMessage(MM.deserialize("<red>Invalid hex color. Example: <yellow>/v paint #FF2200</yellow> or <yellow>/v paint reset</yellow>"));
                        return true;
                    }
                }
                vehicleManager.getRenderer().applyPaintColor(target, paintRgb);
                vehicleManager.saveOwnedVehicle(target.getOwnedVehicle());
                if (paintRgb < 0) {
                    player.sendMessage(MM.deserialize("<green>🎨 Restored <gold>" + target.getOwnedVehicle().getCustomName() + "</gold> to its Factory Original finish!"));
                } else {
                    String hex = String.format("#%06X", paintRgb);
                    player.sendMessage(MM.deserialize("<green>🎨 Painted <gold>" + target.getOwnedVehicle().getCustomName() + "</gold> <color:" + hex + ">████ " + hex + "</color>!"));
                }
            }
            default -> player.sendMessage(MM.deserialize("<aqua>CityVehicles: <yellow>/vehicles <guide|garage|shop|fuel|spawn|paint|recover|hitch|unhitch|studio|workshop>"));
        }
        return true;
    }

    private boolean handleGarage(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) return true;
        Garage g = vehicleManager.getOrCreatePersonalGarage(player.getUniqueId(), player.getUniqueId().toString());
        if (args.length >= 2 && "share".equalsIgnoreCase(args[0])) {
            Player target = Bukkit.getPlayer(args[1]);
            if (target == null) {
                player.sendMessage(MM.deserialize("<red>Player not online."));
                return true;
            }
            String role = args.length >= 3 ? args[2].toLowerCase() : "member";
            g.getMemberRoles().put(target.getUniqueId(), role);
            player.sendMessage(MM.deserialize("<green>✔ Added <gold>" + target.getName() + "</gold> to your garage with role <aqua>" + role + "</aqua>."));
            return true;
        }
        guiManager.openGarageMenu(player, g);
        return true;
    }

    private boolean handleFuel(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) return true;
        if (args.length > 0 && "fill".equalsIgnoreCase(args[0])) {
            ItemStack held = player.getInventory().getItemInMainHand();
            if (itemManager.getItemKind(held) == VehicleItemManager.ItemKind.JERRYCAN) {
                double max = itemManager.getJerrycanMaxLiters(held);
                String type = itemManager.getJerrycanFuelType(held);
                itemManager.updateJerrycanMeta(held, type, max, max);
                player.playSound(player.getLocation(), Sound.ITEM_BUCKET_FILL, 1.0f, 1.1f);
                player.sendMessage(MM.deserialize("<green>⛽ Refilled Jerrycan to <gold>" + max + "L</gold>!"));
                return true;
            }
        }
        guiManager.openFuelAndUtilityShop(player);
        return true;
    }

    private boolean handleWorkshop(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) return true;
        if (args.length == 0) {
            player.getInventory().addItem(itemManager.createWorkshopWrench("SCAN_BOUNDS"));
            player.sendMessage(MM.deserialize("<aqua>🛠 Given 3D Workshop Wrench! Left-click Pos1, Right-click Pos2, then run <yellow>/vworkshop scan</yellow>."));
            return true;
        }
        String sub = args[0].toLowerCase();
        switch (sub) {
            case "pos1" -> {
                workshopManager.getOrCreateSession(player.getUniqueId()).setPos1(player.getLocation());
                player.sendMessage(MM.deserialize("<green>✔ Workshop Pos1 set to your location."));
            }
            case "pos2" -> {
                workshopManager.getOrCreateSession(player.getUniqueId()).setPos2(player.getLocation());
                player.sendMessage(MM.deserialize("<green>✔ Workshop Pos2 set to your location."));
            }
            case "scan" -> {
                int cubes = workshopManager.scanBoundingBox(player.getUniqueId());
                if (cubes < 0) {
                    player.sendMessage(MM.deserialize("<red>Please set both Pos1 and Pos2 first (max 28x28x28)."));
                } else {
                    player.sendMessage(MM.deserialize("<green>✔ Scanned structure into <gold>" + cubes + "</gold> merged 3D Display cubes! Run <yellow>/vworkshop compile <id> <name></yellow>."));
                }
            }
            case "gizmo" -> {
                float dx = args.length > 1 ? parseFloat(args[1]) : 0f;
                float dy = args.length > 2 ? parseFloat(args[2]) : 0.05f;
                float dz = args.length > 3 ? parseFloat(args[3]) : 0f;
                workshopManager.nudgeSelectedCube(player.getUniqueId(), dx, dy, dz, 0f, 0f, 0f);
                player.sendMessage(MM.deserialize("<aqua>✔ Nudged selected 3D cube via Gizmo."));
            }
            case "compile" -> {
                String id = args.length > 1 ? args[1] : "custom_" + player.getName().toLowerCase();
                String name = args.length > 2 ? args[2] : id;
                VehicleTemplate compiled = workshopManager.compileTemplate(player.getUniqueId(), id, name, 20000.0);
                vehicleManager.registerTemplate(compiled);
                player.sendMessage(MM.deserialize("<green>✔ Compiled & registered 3D blueprint <gold>" + id + "</gold> (" + compiled.cubes().size() + " cubes)!"));
            }
            case "showroom" -> {
                String id = args.length > 1 ? args[1] : "carolla";
                double price = args.length > 2 ? parseFloat(args[2]) : 25000.0;
                var spawned = vehicleManager.spawnShowroomVehicle(id, player.getLocation(), 0xD32F2F, price);
                if (spawned.isPresent()) {
                    player.sendMessage(MM.deserialize("<green>✔ Placed Dealership Showroom vehicle <gold>" + id + "</gold> ($" + price + ")!"));
                } else {
                    player.sendMessage(MM.deserialize("<red>Unknown template: " + id));
                }
            }
            default -> player.sendMessage(MM.deserialize("<aqua>Usage: <yellow>/vworkshop <pos1|pos2|scan|gizmo|compile|showroom>"));
        }
        return true;
    }

    private boolean handleStudio(CommandSender sender, String[] args) {
        if (webStudioServer == null) {
            sender.sendMessage(MM.deserialize("<red>Web Studio is disabled in config.yml."));
            return true;
        }
        String tplId = args.length > 0 ? args[0] : "carolla";
        UUID uuid = (sender instanceof Player p) ? p.getUniqueId() : UUID.randomUUID();
        String url = webStudioServer.createSessionUrl(uuid, tplId, 1800);
        sender.sendMessage(MM.deserialize("<aqua>🌐 Launch 3D Web Vehicle Studio: <underlined><click:open_url:'" + url + "'>" + url + "</click></underlined>"));
        return true;
    }

    private boolean handleAdmin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("cityvehicles.admin")) {
            sender.sendMessage(MM.deserialize("<red>No permission."));
            return true;
        }
        if (args.length == 0) {
            sender.sendMessage(MM.deserialize("<gold>CityVehicles Admin: <yellow>/vadmin <migrate|importbb|importiv|givevoucher|clamp|impound|stats>"));
            return true;
        }
        String sub = args[0].toLowerCase();
        switch (sub) {
            case "migrate" -> {
                Path vpDir = args.length > 1 ? Path.of(args[1]) : dataFolder.resolve("../VehiclesPlus");
                Path vpDb = args.length > 2 ? Path.of(args[2]) : vpDir.resolve("data.db");
                try {
                    VehiclesPlusMigrator migrator = new VehiclesPlusMigrator();
                    var report = migrator.migrateAll(vpDir, vpDb, databaseManager, vehicleManager.getTemplateRegistryMap());
                    vehicleManager.loadFromDatabase();
                    sender.sendMessage(MM.deserialize(String.format(
                            "<green>✔ VehiclesPlus Migration Complete in %dms: <gold>%d</gold> Templates, <gold>%d</gold> Owned Vehicles, <gold>%d</gold> Garages!",
                            report.durationMs(), report.templatesImported(), report.vehiclesMigrated(), report.garagesMigrated()
                    )));
                } catch (Exception e) {
                    sender.sendMessage(MM.deserialize("<red>Migration error: " + e.getMessage()));
                }
            }
            case "importbb" -> {
                if (args.length < 2) {
                    sender.sendMessage(MM.deserialize("<yellow>Usage: /vadmin importbb <file.bbmodel> [id] [CATEGORY]"));
                    return true;
                }
                Path path = dataFolder.resolve("blueprints").resolve(args[1]);
                String id = args.length > 2 ? args[2] : args[1].replace(".bbmodel", "");
                VehicleCategory cat = args.length > 3 ? VehicleCategory.fromTypeString(args[3]) : VehicleCategory.CAR;
                try {
                    VehicleTemplate tpl = new BbModelZeroPackCompiler().compileFromPath(path, id, id, cat);
                    vehicleManager.registerTemplate(tpl);
                    sender.sendMessage(MM.deserialize("<green>✔ Compiled .bbmodel <gold>" + id + "</gold> into " + tpl.cubes().size() + " zero-pack 3D cubes & " + tpl.animations().size() + " animations!"));
                } catch (Exception e) {
                    sender.sendMessage(MM.deserialize("<red>Failed to compile .bbmodel: " + e.getMessage()));
                }
            }
            case "importiv" -> {
                if (args.length < 2) {
                    sender.sendMessage(MM.deserialize("<yellow>Usage: /vadmin importiv <model.yml> [vehicle.yml]"));
                    return true;
                }
                Path modelPath = Path.of(args[1]);
                Path vehPath = args.length > 2 ? Path.of(args[2]) : null;
                VehicleTemplate tpl = new InfiniteVehiclesImporter().importFromYamlFiles(modelPath, vehPath);
                vehicleManager.registerTemplate(tpl);
                sender.sendMessage(MM.deserialize("<green>✔ Imported InfiniteVehicles compound model <gold>" + tpl.id() + "</gold> (" + tpl.cubes().size() + " cubes)!"));
            }
            case "givevoucher" -> {
                if (sender instanceof Player player && args.length >= 2) {
                    String tplId = args[1];
                    player.getInventory().addItem(itemManager.createVoucher(tplId, tplId));
                    player.sendMessage(MM.deserialize("<green>✔ Given voucher for <gold>" + tplId + "</gold>."));
                }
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
                    if ( java.nio.file.Files.isDirectory(nexoExternal.getParent())) {
                        java.nio.file.Files.copy(outZip, nexoExternal, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                    sender.sendMessage(MM.deserialize(String.format(
                            "<green>✔ Generated Tintable Pack (<gold>%d</gold> models, <gold>%d</gold> body faces, <gold>%d</gold> textures) at <yellow>%s</yellow>! Run <gold>/nexo reload pack</gold>.",
                            report.modelsProcessed(), report.tintableFacesMarked(), report.texturesGenerated(), outZip
                    )));
                } catch (Exception e) {
                    sender.sendMessage(MM.deserialize("<red>Failed to generate tintable pack: " + e.getMessage()));
                }
            }
            case "stats" -> sender.sendMessage(MM.deserialize(String.format(
                    "<aqua>📊 CityVehicles Status: <gold>%d</gold> Blueprints | <gold>%d</gold> Owned Vehicles | <gold>%d</gold> Garages | <gold>%d</gold> Active in World",
                    vehicleManager.getAllTemplates().size(),
                    vehicleManager.getAllOwnedVehicles().size(),
                    vehicleManager.getAllGarages().size(),
                    vehicleManager.getActiveVehicles().size()
            )));
            default -> sender.sendMessage(MM.deserialize("<yellow>Unknown subcommand."));
        }
        return true;
    }

    /**
     * Live-tunes how VehiclesPlus skins and seats line up, then saves the value to config.yml.
     * Usage: /vadmin calibrate <skin-height|skin-scale|skin-yaw-offset|seat-height> <value>
     */
    private void handleCalibrate(CommandSender sender, String[] args) {
        List<String> keys = List.of("skin-height", "skin-scale", "skin-yaw-offset", "seat-height");
        CityVehiclesPlugin plugin = JavaPlugin.getPlugin(CityVehiclesPlugin.class);
        if (args.length < 3 || !keys.contains(args[1].toLowerCase())) {
            sender.sendMessage(MM.deserialize("<yellow>Usage: /vadmin calibrate <" + String.join("|", keys) + "> <value>"));
            for (String key : keys) {
                sender.sendMessage(MM.deserialize("<gray>  " + key + " = <white>" + plugin.getConfig().getDouble("vehiclesplus." + key)));
            }
            return;
        }
        double value;
        try {
            value = Double.parseDouble(args[2]);
        } catch (NumberFormatException e) {
            sender.sendMessage(MM.deserialize("<red>Not a number."));
            return;
        }
        plugin.getConfig().set("vehiclesplus." + args[1].toLowerCase(), value);
        plugin.saveConfig();
        plugin.applyVehiclesPlusCalibration();
        for (ActiveVehicle av : vehicleManager.getActiveVehicles()) {
            vehicleManager.getRenderer().invalidateTransforms(av);
            vehicleManager.getRenderer().updateTransforms(av, 0.05);
        }
        sender.sendMessage(MM.deserialize("<green>Set vehiclesplus." + args[1].toLowerCase() + " = " + value + " and applied to all spawned vehicles."));
    }

    @Override
    public @Nullable List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        String cmd = command.getName().toLowerCase();
        if (args.length == 1) {
            return switch (cmd) {
                case "vehicles", "vehicle", "v", "cv" -> List.of("guide", "garage", "shop", "fuel", "spawn", "paint", "recover", "hitch", "unhitch", "studio", "workshop");
                case "garage" -> List.of("open", "share");
                case "fuel" -> List.of("shop", "fill");
                case "vworkshop" -> List.of("pos1", "pos2", "scan", "gizmo", "compile", "showroom");
                case "vadmin" -> List.of("migrate", "importbb", "importiv", "givevoucher", "calibrate", "generatepack", "stats");
                default -> new ArrayList<>(vehicleManager.getTemplateRegistryMap().keySet());
            };
        }
        if (args.length == 2 && "paint".equalsIgnoreCase(args[0])) {
            return List.of("#D32F2F", "#1976D2", "#388E3C", "#FBC02D", "#F57C00", "#8E24AA", "#ECEFF1", "#212121", "reset");
        }
        if (args.length == 2 && "calibrate".equalsIgnoreCase(args[0])) {
            return List.of("skin-height", "skin-scale", "skin-yaw-offset", "seat-height");
        }
        if (args.length == 2 && ("spawn".equalsIgnoreCase(args[0]) || "showroom".equalsIgnoreCase(args[0]) || "givevoucher".equalsIgnoreCase(args[0]))) {
            return new ArrayList<>(vehicleManager.getTemplateRegistryMap().keySet());
        }
        return List.of();
    }

    private static float parseFloat(String s) {
        try {
            return Float.parseFloat(s);
        } catch (NumberFormatException e) {
            return 0f;
        }
    }
}
