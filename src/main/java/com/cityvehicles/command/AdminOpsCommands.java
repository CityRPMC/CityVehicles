package com.cityvehicles.command;

import com.cityvehicles.CityVehiclesPlugin;
import com.cityvehicles.transfer.TransferManager;
import com.cityvehicles.showroom.ShowroomListingManager;
import com.cityvehicles.integration.CityRealtyBridge;
import com.cityvehicles.audit.AuditLog;
import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.enforcement.EnforcementManager;
import com.cityvehicles.enforcement.TicketManager;
import com.cityvehicles.fuel.EvChargerManager;
import com.cityvehicles.fuel.FuelPumpManager;
import com.cityvehicles.importer.VehiclesPlusMigrator;
import com.cityvehicles.integration.CityCorpBridge;
import com.cityvehicles.integration.CityHealthBridge;
import com.cityvehicles.integration.CityMarriageBridge;
import com.cityvehicles.integration.CityPoliceBridge;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.integration.FloodgateBridge;
import com.cityvehicles.integration.WorldGuardBridge;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VipFxWrap;
import com.cityvehicles.ops.SystemDoctor;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.physics.PhysicsEngine;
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
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Administrative & server-ops subcommands ({@code /cvadmin}) extracted cleanly from {@link CityCommands},
 * including {@code /cvadmin doctor} and online SQLite {@code /cvadmin backup}.
 */
final class AdminOpsCommands {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final DateTimeFormatter BACKUP_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final CityCommands parent;
    private final CityVehiclesPlugin plugin;
    private final VehicleManager vehicleManager;
    private final DatabaseManager databaseManager;
    private final VehicleItemManager itemManager;
    private final PhysicsEngine physicsEngine;
    private final EconomyBridge economy;
    private final Path dataFolder;

    private TransitRouteManager transitRouteManager;
    private AmbientTrafficManager trafficManager;
    private GarageBayManager garageBayManager;
    private FuelPumpManager fuelPumpManager;
    private EvChargerManager evChargerManager;
    private EnforcementManager enforcementManager;
    private TransferManager transferManager;
    private ShowroomListingManager showroomListingManager;
    private CityRealtyBridge realtyBridge;
    private TicketManager ticketManager;
    private AuditLog auditLog;
    private CityTaxesBridge taxesBridge;
    private WorldGuardBridge worldGuardBridge;
    private CityPoliceBridge policeBridge;
    private CityCorpBridge corpBridge;
    private CityMarriageBridge marriageBridge;
    private CityHealthBridge healthBridge;
    private com.cityvehicles.integration.MinetorioBridge minetorioBridge;
    private com.cityvehicles.integration.CityTravelBridge cityTravelBridge;
    private com.cityvehicles.integration.CityRadioBridge cityRadioBridge;
    private com.cityvehicles.integration.CityArmoryBridge cityArmoryBridge;
    private com.cityvehicles.integration.WeaponMechanicsBridge weaponMechanicsBridge;
    private com.cityvehicles.ops.PerformanceMonitor performanceMonitor;
    private MessageService messageService;

    void setPerformanceMonitor(com.cityvehicles.ops.PerformanceMonitor performanceMonitor) {
        this.performanceMonitor = performanceMonitor;
    }

    void setMinetorioBridge(com.cityvehicles.integration.MinetorioBridge minetorioBridge) {
        this.minetorioBridge = minetorioBridge;
    }

    void setCityTravelBridge(com.cityvehicles.integration.CityTravelBridge cityTravelBridge) {
        this.cityTravelBridge = cityTravelBridge;
    }

    void setCityRadioBridge(com.cityvehicles.integration.CityRadioBridge cityRadioBridge) {
        this.cityRadioBridge = cityRadioBridge;
    }

    void setCombatBridges(
            com.cityvehicles.integration.CityArmoryBridge cityArmoryBridge,
            com.cityvehicles.integration.WeaponMechanicsBridge weaponMechanicsBridge
    ) {
        this.cityArmoryBridge = cityArmoryBridge;
        this.weaponMechanicsBridge = weaponMechanicsBridge;
    }

    AdminOpsCommands(
            CityCommands parent,
            CityVehiclesPlugin plugin,
            VehicleManager vehicleManager,
            DatabaseManager databaseManager,
            VehicleItemManager itemManager,
            PhysicsEngine physicsEngine,
            EconomyBridge economy,
            Path dataFolder
    ) {
        this.parent = parent;
        this.plugin = plugin;
        this.vehicleManager = vehicleManager;
        this.databaseManager = databaseManager;
        this.itemManager = itemManager;
        this.physicsEngine = physicsEngine;
        this.economy = economy;
        this.dataFolder = dataFolder;
    }

    void setTransitAndTraffic(TransitRouteManager transit, AmbientTrafficManager traffic) {
        this.transitRouteManager = transit;
        this.trafficManager = traffic;
    }

    void setExtras(GarageBayManager bays, FuelPumpManager pumps) {
        this.garageBayManager = bays;
        this.fuelPumpManager = pumps;
    }

    void setEvChargerManager(EvChargerManager evChargerManager) {
        this.evChargerManager = evChargerManager;
    }

    void setEcosystem(
            EnforcementManager enforcement,
            TransferManager transfers,
            TicketManager tickets,
            AuditLog audit,
            CityTaxesBridge taxes
    ) {
        this.enforcementManager = enforcement;
        this.transferManager = transfers;
        this.ticketManager = tickets;
        this.auditLog = audit;
        this.taxesBridge = taxes;
    }

    void setShowroomTools(ShowroomListingManager showroomListingManager, CityRealtyBridge realtyBridge) {
        this.showroomListingManager = showroomListingManager;
        this.realtyBridge = realtyBridge;
    }

    void setOpsBridges(
            WorldGuardBridge wg,
            CityPoliceBridge police,
            CityCorpBridge corp,
            CityMarriageBridge marriage,
            CityHealthBridge health
    ) {
        this.worldGuardBridge = wg;
        this.policeBridge = police;
        this.corpBridge = corp;
        this.marriageBridge = marriage;
        this.healthBridge = health;
    }

    void setMessageService(MessageService messageService) {
        this.messageService = messageService;
    }

    boolean handleAdmin(CommandSender sender, String[] args) {
        if (!CityPermissions.isAdmin(sender)) {
            sender.sendMessage(MM.deserialize("<red>You do not have permission (" + CityPermissions.ADMIN + ")."));
            return true;
        }
        if (args.length == 0) {
            sender.sendMessage(MM.deserialize(
                    "<gold>CityVehicles Admin: <yellow>/cvadmin <spawn|showroom|removeshowroom|givekey|givefx|giveitem|givefuel|givevoucher|bay|pump|charger|route|road|impoundzone|camera|audit|ticket|migrate|reload|impound|release|perf|stats|doctor|backup>"));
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
                if (args.length >= 2 && showroomListingManager != null) {
                    String mode = args[1].toLowerCase(Locale.ROOT);
                    if ("hide".equals(mode) || "show".equals(mode) || "toggle".equals(mode)) {
                        boolean nextHide = "hide".equals(mode) || ("toggle".equals(mode) && !showroomListingManager.isHidden());
                        int affected = showroomListingManager.setShowroomsHidden(nextHide);
                        sender.sendMessage(MM.deserialize(nextHide
                                ? "<yellow>🙈 Hidden all showroom displays & signboards (" + affected + " despawned) to save ticks."
                                : "<green>👀 Restored showroom displays & signboards (" + affected + " spawned)."));
                        return true;
                    }
                }
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("Usage: /cvadmin showroom <hide|show|toggle>");
                    return true;
                }
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin showroom <templateId> [price] [#RRGGBB] | <hide|show|toggle>"));
                    return true;
                }
                VehicleTemplate tpl = vehicleManager.getTemplate(args[1]).orElse(null);
                if (tpl == null) {
                    player.sendMessage(MM.deserialize("<red>Unknown template: <id>", Placeholder.unparsed("id", args[1])));
                    return true;
                }
                double price = args.length >= 3 ? CityCommands.parseDouble(args[2], tpl.buyPrice()) : tpl.buyPrice();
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
                // Vouchers are retired into unredeemed Smart Keys (alias kept for backwards compatibility)
                VehicleItemManager.giveItemOrDrop(target, itemManager.createVehicleKey(tpl, null, tpl.displayName()));
                sender.sendMessage(MM.deserialize("<green>Given unredeemed Smart Key for <gold><name></gold> to <aqua><p></aqua> <gray>(givevoucher alias).</gray>",
                        Placeholder.unparsed("name", tpl.displayName()), Placeholder.unparsed("p", target.getName())));
            }
            case "migrate" -> {
                boolean dryRun = false;
                List<String> pos = new ArrayList<>();
                for (int i = 1; i < args.length; i++) {
                    if ("--dry-run".equalsIgnoreCase(args[i]) || "dry-run".equalsIgnoreCase(args[i])) {
                        dryRun = true;
                    } else {
                        pos.add(args[i]);
                    }
                }
                Path vpDir = !pos.isEmpty() ? Path.of(pos.get(0)) : dataFolder.resolve("../VehiclesPlus").normalize();
                Path vpDb = pos.size() > 1 ? Path.of(pos.get(1)) : vpDir.resolve("data.db");
                VehiclesPlusMigrator migrator = new VehiclesPlusMigrator();
                if (dryRun) {
                    sender.sendMessage(MM.deserialize("<gray>Running read-only VehiclesPlus migration dry-run on <#ccccff>" + vpDb.getFileName() + "</#ccccff>..."));
                    try {
                        var dry = migrator.dryRunMigration(vpDb, vehicleManager.getTemplateRegistryMap().keySet());
                        sender.sendMessage(MM.deserialize("<#ffaa00><b>VehiclesPlus Dry-Run Audit (" + dry.durationMs() + "ms)</b></#ffaa00>"));
                        sender.sendMessage(MM.deserialize("<gray>Vehicles:</gray> <#ccccff>" + dry.totalVehicles()
                                + "</#ccccff> | <gray>Garages:</gray> <#ccccff>" + dry.activeGarages()
                                + "</#ccccff> active (<gray>" + dry.emptyGaragesSkipped() + " empty skipped</gray>)"));
                        sender.sendMessage(MM.deserialize("<gray>Trunks:</gray> <#ccccff>" + dry.vehiclesWithTrunkItems()
                                + "</#ccccff> vehicles holding <#ccccff>" + dry.totalTrunkItemSlots() + "</#ccccff> occupied slot(s)"));
                        if (!dry.unmappedLegacyModels().isEmpty()) {
                            sender.sendMessage(MM.deserialize("<#ffcccc>Unmapped models:</#ffcccc> <#ccccff>" + dry.unmappedLegacyModels() + "</#ccccff>"));
                        } else {
                            sender.sendMessage(MM.deserialize("<#ccffcc>All legacy models map to registered templates.</#ccffcc>"));
                        }
                        if (!dry.duplicatePlates().isEmpty()) {
                            sender.sendMessage(MM.deserialize("<#ffaa00>Duplicate plates:</#ffaa00> <#ccccff>" + String.join(", ", dry.duplicatePlates().stream().limit(10).toList()) + "</#ccccff>"));
                        }
                        sender.sendMessage(MM.deserialize("<gray>Zero bytes written to CityVehicles data.db.</gray>"));
                    } catch (Exception e) {
                        sender.sendMessage(MM.deserialize("<#ffcccc>Dry-run failed: <err>",
                                Placeholder.unparsed("err", String.valueOf(e.getMessage()))));
                    }
                    return true;
                }
                sender.sendMessage(MM.deserialize("<gray>Starting VehiclesPlus migration..."));
                try {
                    var report = migrator.migrateAll(vpDir, vpDb, databaseManager, vehicleManager.getTemplateRegistryMap());
                    migrator.loadRims(plugin.getClass().getClassLoader(), dataFolder, vpDir, vehicleManager.getRimRegistryMap());
                    vehicleManager.loadFromDatabase();
                    sender.sendMessage(MM.deserialize(String.format(
                            "<#ccffcc>Migration complete in %dms: <#ccccff>%d</#ccccff> templates, <#ccccff>%d</#ccccff> vehicles, <#ccccff>%d</#ccccff> active garages (<gray>%d empty skipped</gray>).",
                            report.durationMs(), report.templatesImported(), report.vehiclesMigrated(),
                            report.garagesMigrated(), report.emptyGaragesSkipped()
                    )));
                } catch (Exception e) {
                    sender.sendMessage(MM.deserialize("<#ffcccc>Migration error: <err>",
                            Placeholder.unparsed("err", String.valueOf(e.getMessage()))));
                }
            }
            case "reload" -> {
                int count = plugin.reloadAllConfigurations();
                sender.sendMessage(MM.deserialize("<green>✔ Reloaded config.yml, messages.yml, rendering, rims, and <gold>" + count + "</gold> vehicle templates!"));
            }
            case "impound" -> {
                if (!(sender instanceof Player player)) return true;
                ActiveVehicle target = parent.findNearestAnyVehicle(player, 8.0);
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
            case "givefuel" -> handleGiveFuel(sender, args);
            case "bay" -> handleBayAdmin(sender, args);
            case "pump" -> handlePumpAdmin(sender, args);
            case "charger" -> handleChargerAdmin(sender, args);
            case "route" -> handleRouteAdmin(sender, args);
            case "road" -> handleRoadAdmin(sender, args);
            case "impoundzone" -> handleImpoundZoneAdmin(sender, args);
            case "camera" -> handleCameraAdmin(sender, args);
            case "audit" -> handleAuditAdmin(sender, args);
            case "ticket" -> handleTicketAdmin(sender, args);
            case "doctor" -> handleDoctor(sender);
            case "backup" -> handleBackup(sender);
            case "perf", "profiler" -> handlePerf(sender, args);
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
                    "<yellow>Unknown subcommand. Try /cvadmin <spawn|showroom|removeshowroom|givekey|givefx|giveitem|givefuel|givevoucher|bay|pump|charger|route|road|impoundzone|camera|audit|ticket|migrate|reload|impound|release|perf|stats|doctor|backup>"));
        }
        return true;
    }

    private void handlePerf(CommandSender sender, String[] args) {
        if (args.length >= 2 && "reset".equalsIgnoreCase(args[1])) {
            if (performanceMonitor != null) {
                performanceMonitor.resetPeaks();
            }
            sender.sendMessage(MM.deserialize("<gray>[<#ffaa00>CityVehicles</#ffaa00>]</gray> <#ccffcc>Reset per-subsystem peak timings.</#ccffcc>"));
            return;
        }
        double mspt = 0.0;
        double tps = 20.0;
        try {
            if (Bukkit.getServer() != null) {
                mspt = Bukkit.getAverageTickTime();
                tps = TransitRouteManager.readServerTps();
            }
        } catch (Throwable ignored) {
        }
        var tier = performanceMonitor != null
                ? performanceMonitor.getCurrentTier()
                : com.cityvehicles.ops.PerformanceMonitor.DegradeTier.NORMAL;
        String tierTag = switch (tier) {
            case NORMAL -> "<#ccffcc>NORMAL</#ccffcc>";
            case ELEVATED -> "<#ffaa00>ELEVATED</#ffaa00> <gray>(particles paused, HUD/hitboxes 2x slower)</gray>";
            case CRITICAL -> "<#ffcccc>CRITICAL</#ffcccc> <gray>(particles + beams paused, radio occupants-only"
                    + (showroomListingManager != null && showroomListingManager.isAutoHiddenForLag() ? ", showrooms hidden" : "")
                    + ")</gray>";
        };
        int signEntities = showroomListingManager != null ? showroomListingManager.getSpawnedSignEntityCount() : 0;
        var ent = com.cityvehicles.ops.PerformanceMonitor.countLiveEntities(
                vehicleManager.getActiveVehicles(), signEntities);
        int unloadedPersistent = vehicleManager.countUnloadedPersistentVehicles();

        sender.sendMessage(MM.deserialize("<gray><st>          </st> <#ffaa00><b>CityVehicles Perf</b></#ffaa00> <gray><st>          </st></gray>"));
        sender.sendMessage(MM.deserialize(String.format(
                "<gray>Server:</gray> <#ccccff>%.2f TPS</#ccccff> <gray>|</gray> <#ccccff>%.2f ms</#ccccff> MSPT <gray>| Tier:</gray> %s",
                tps, mspt, tierTag
        )));
        sender.sendMessage(MM.deserialize(String.format(
                "<gray>Vehicles:</gray> <#ccccff>%d</#ccccff> ticking, <#ccccff>%d</#ccccff> sleeping, <#ccccff>%d</#ccccff> unloaded <gray>|</gray> Shuttles: <#ccccff>%d</#ccccff> <gray>|</gray> Traffic: <#ccccff>%d</#ccccff> <gray>|</gray> Showrooms: <#ccccff>%d</#ccccff>",
                physicsEngine.getLastTickedVehicles(),
                physicsEngine.getLastSleepingVehicles(),
                unloadedPersistent,
                ent.transitVehicles(),
                ent.trafficVehicles(),
                ent.showroomVehicles()
        )));
        sender.sendMessage(MM.deserialize(String.format(
                "<gray>Entities:</gray> <#ccccff>%d</#ccccff> total <gray>(ItemDisplay:</gray> <#ccccff>%d</#ccccff><gray>, Interaction:</gray> <#ccccff>%d</#ccccff><gray>, TextDisplay:</gray> <#ccccff>%d</#ccccff><gray>, Signs:</gray> <#ccccff>%d</#ccccff><gray>)</gray>",
                ent.totalEntities(), ent.itemDisplays(), ent.interactions(), ent.textDisplays(), ent.showroomSignEntities()
        )));
        if (performanceMonitor != null) {
            StringBuilder row = new StringBuilder("<gray>Subsystems (avg/peak µs):</gray>");
            for (var s : com.cityvehicles.ops.PerformanceMonitor.Subsystem.values()) {
                var st = performanceMonitor.getStats(s);
                row.append(String.format(" <gray>%s:</gray> <#ccccff>%.0f/%.0f</#ccccff>",
                        s.label(), st.avgMicros(), st.peakMicros()));
            }
            sender.sendMessage(MM.deserialize(row.toString()));
        } else {
            sender.sendMessage(MM.deserialize(String.format(
                    "<gray>Physics avg:</gray> <#ccccff>%.1f µs</#ccccff>", physicsEngine.getAvgTickMicros())));
        }
        sender.sendMessage(MM.deserialize("<gray>Run <#ffaa00>/cvadmin perf reset</#ffaa00> to clear peak timings.</gray>"));
    }

    private void handleDoctor(CommandSender sender) {
        Map<String, Boolean> hooks = new LinkedHashMap<>();
        Map<String, SystemDoctor.HookDetail> details = new LinkedHashMap<>();
        recordHook(hooks, details, "Vault", isPluginEnabled("Vault"), economy != null && economy.isAvailable(), "Vault");
        recordHook(hooks, details, "PlaceholderAPI", isPluginEnabled("PlaceholderAPI"), isPluginEnabled("PlaceholderAPI"), "PlaceholderAPI");
        recordHook(hooks, details, "Nexo", isPluginEnabled("Nexo"), isPluginEnabled("Nexo"), "Nexo");
        recordHook(hooks, details, "WorldGuard", isPluginEnabled("WorldGuard"), worldGuardBridge != null && worldGuardBridge.isWorldGuardHooked(), "WorldGuard");
        recordHook(hooks, details, "Floodgate", isPluginEnabled("floodgate"), com.cityvehicles.integration.FloodgateBridge.isAvailable(), "Floodgate");
        recordHook(hooks, details, "ModelEngine", isPluginEnabled("ModelEngine"), isPluginEnabled("ModelEngine"), "ModelEngine");
        recordHook(hooks, details, "MarriagePaper", isPluginEnabled("MarriagePaper"), marriageBridge != null && marriageBridge.isAvailable(), "CityMarriage");
        recordHook(hooks, details, "CityPolice", isPluginEnabled("CityPolice"), policeBridge != null && policeBridge.isAvailable(), "CityPolice");
        recordHook(hooks, details, "CityTaxes", isPluginEnabled("CityTaxes"), taxesBridge != null && taxesBridge.isAvailable(), "CityTaxes");
        recordHook(hooks, details, "CityCorp", isPluginEnabled("CityCorp"), corpBridge != null && corpBridge.isAvailable(), "CityCorp");
        recordHook(hooks, details, "CityHealth", isPluginEnabled("CityHealth"), healthBridge != null && healthBridge.isAvailable(), "CityHealth");
        recordHook(hooks, details, "Minetorio", isPluginEnabled("Minetorio"), minetorioBridge != null && minetorioBridge.isAvailable(), "Minetorio");
        recordHook(hooks, details, "CityRealty", isPluginEnabled("CityRealty"), realtyBridge != null && realtyBridge.isAvailable(), "CityRealty");
        recordHook(hooks, details, "CityTravel", isPluginEnabled("CityTravel"), cityTravelBridge != null && cityTravelBridge.isAvailable(), "CityTravel");
        recordHook(hooks, details, "CityRadio", isPluginEnabled("CityRadio"), cityRadioBridge != null && cityRadioBridge.isAvailable(), "CityRadio");
        recordHook(hooks, details, "CityArmory", isPluginEnabled("CityArmory"), cityArmoryBridge != null && cityArmoryBridge.isRegistered(), "CityArmory");
        recordHook(hooks, details, "WeaponMechanics", isPluginEnabled("WeaponMechanics"), weaponMechanicsBridge != null && weaponMechanicsBridge.isRegistered(), "WeaponMechanics");
        recordHook(hooks, details, "Pl3xMap", isPluginEnabled("Pl3xMap"), isPluginEnabled("Pl3xMap"), "Pl3xMap");

        int openTickets = 0;
        if (ticketManager != null) {
            for (OwnedVehicle ov : vehicleManager.getAllOwnedVehicles()) {
                if (ov.getLicensePlate() == null) continue;
                for (var t : ticketManager.forPlate(ov.getLicensePlate())) {
                    if (!t.isPaid()) openTickets++;
                }
            }
        }
        var report = SystemDoctor.collect(
                plugin != null ? plugin.getPluginMeta().getVersion() : "1.19",
                hooks,
                details,
                vehicleManager.getTemplateRegistryMap().keySet(),
                vehicleManager.getAllOwnedVehicles(),
                vehicleManager.getActiveVehicles().size(),
                vehicleManager.getAllGarages().size(),
                transferManager != null ? transferManager.getActiveTransfers().size() : 0,
                openTickets,
                databaseManager != null ? databaseManager.getDatabaseFileSizeBytes() : 0L,
                databaseManager != null ? databaseManager.getSchemaVersion() : 0,
                databaseManager != null ? databaseManager.getPendingWriteCount() : 0,
                plugin != null ? plugin.getConfig() : null
        );
        for (String line : SystemDoctor.formatReportLines(report)) {
            sender.sendMessage(MM.deserialize(line));
        }
    }

    private static void recordHook(
            Map<String, Boolean> hooks,
            Map<String, SystemDoctor.HookDetail> details,
            String displayName,
            boolean pluginInstalled,
            boolean hooked,
            String loggerKey
    ) {
        hooks.put(displayName, hooked);
        if (hooked) {
            details.put(displayName, SystemDoctor.HookDetail.HOOKED);
        } else if (pluginInstalled) {
            String err = com.cityvehicles.integration.BridgeLogger.getLastFailure(loggerKey);
            details.put(displayName, SystemDoctor.HookDetail.failed(err != null ? err : "plugin enabled but hook returned false"));
        } else {
            details.put(displayName, SystemDoctor.HookDetail.NOT_INSTALLED);
        }
    }

    private static boolean isPluginEnabled(String name) {
        try {
            return Bukkit.getServer() != null && Bukkit.getPluginManager().isPluginEnabled(name);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void handleBackup(CommandSender sender) {
        if (databaseManager == null) {
            sender.sendMessage(MM.deserialize("<red>Database manager unavailable."));
            return;
        }
        String fileName = "data-" + LocalDateTime.now().format(BACKUP_TS) + ".db";
        Path target = dataFolder.resolve("backups").resolve(fileName);
        MessageService.sendOrFallback(messageService, sender, "backup-started",
                Map.of(), "<aqua>💾 Starting online SQLite backup...");
        databaseManager.backupAsync(
                target,
                saved -> {
                    long size = 0L;
                    try { size = Files.size(saved); } catch (Exception ignored) {}
                    String sizeStr = SystemDoctor.formatBytes(size);
                    Runnable notify = () -> MessageService.sendOrFallback(messageService, sender, "backup-complete",
                            Map.of("path", "backups/" + fileName, "size", sizeStr),
                            "<green>✔ Database backup saved to <white>%path%</white> (<gold>%size%</gold>).");
                    if (plugin != null && Bukkit.getServer() != null) {
                        Bukkit.getScheduler().runTask(plugin, notify);
                    } else {
                        notify.run();
                    }
                },
                err -> {
                    String msg = err != null && err.getMessage() != null ? err.getMessage() : "unknown error";
                    Runnable notify = () -> MessageService.sendOrFallback(messageService, sender, "backup-failed",
                            Map.of("error", msg), "<red>✖ Database backup failed: <white>%error%</white>");
                    if (plugin != null && Bukkit.getServer() != null) {
                        Bukkit.getScheduler().runTask(plugin, notify);
                    } else {
                        notify.run();
                    }
                }
        );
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
        VehicleItemManager.giveItemOrDrop(target, stack);
        sender.sendMessage(MM.deserialize("<green>✔ Gave <gold>" + args[2] + "</gold> to <white>" + target.getName() + "</white> (ready for Minetorio recipes)."));
    }

    private void handleGiveFuel(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin givefuel <player> <gasoline|diesel|jet> [liters]"));
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage(MM.deserialize("<red>Player not found: " + args[1]));
            return;
        }
        String rawType = args[2].trim().toLowerCase(Locale.ROOT);
        String fuelType = switch (rawType) {
            case "gas", "gasoline", "petrol", "unleaded" -> "GASOLINE";
            case "diesel" -> "DIESEL";
            case "jet", "aviation", "aviation_jet", "kerosene" -> "AVIATION_JET";
            default -> null;
        };
        if (fuelType == null) {
            sender.sendMessage(MM.deserialize("<red>Unknown fuel type: " + args[2] + " (use gasoline, diesel, or jet)"));
            return;
        }
        double liters = 25.0;
        if (args.length >= 4) {
            liters = CityCommands.parseDouble(args[3], 25.0);
        }
        liters = Math.max(1.0, Math.min(100.0, liters));
        double maxLiters = Math.max(25.0, liters);
        ItemStack can = itemManager.createJerrycan(fuelType, liters, maxLiters);
        VehicleItemManager.giveItemOrDrop(target, can);
        sender.sendMessage(MM.deserialize(String.format(Locale.ROOT,
                "<green>Gave <gold>%.1fL %s</gold> jerrycan to <white>%s</white>.",
                liters, fuelType, target.getName())));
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

    private void handleChargerAdmin(CommandSender sender, String[] args) {
        if (evChargerManager == null || args.length < 2) {
            sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin charger <add [radius]|remove|list>"));
            return;
        }
        String sub = args[1].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "add" -> {
                if (!(sender instanceof Player p)) return;
                var target = p.getTargetBlockExact(6);
                if (target == null) {
                    p.sendMessage(MM.deserialize("<red>Look at a block within 6 blocks to register as an EV Charging Station."));
                    return;
                }
                double defaultRadius = plugin != null ? plugin.getConfig().getDouble("ev-charger.default-radius", 5.0) : 5.0;
                double radius = args.length >= 3 ? Math.max(1.5, CityCommands.parseDouble(args[2], defaultRadius)) : defaultRadius;
                evChargerManager.addCharger(target.getWorld().getName(), target.getX(), target.getY(), target.getZ(), radius);
                p.sendMessage(MM.deserialize(String.format("<aqua>⚡ Registered EV Charging Station (radius <gold>%.1fm</gold>)!", radius)));
            }
            case "remove" -> {
                if (!(sender instanceof Player p)) return;
                var target = p.getTargetBlockExact(6);
                if (target == null) return;
                boolean ok = evChargerManager.removeCharger(target.getWorld().getName(), target.getX(), target.getY(), target.getZ());
                p.sendMessage(MM.deserialize(ok ? "<yellow>Removed EV Charging Station." : "<red>Target block is not an EV Charging Station."));
            }
            case "list" -> {
                var all = evChargerManager.getAllChargers();
                sender.sendMessage(MM.deserialize("<aqua>⚡ Active EV Charging Stations (<gold>" + all.size() + "</gold>):"));
                for (var c : all) {
                    sender.sendMessage(MM.deserialize(String.format(
                            " <gray>• <white>%s %d, %d, %d</white> <aqua>(r=%.1fm)</aqua>",
                            c.worldName(), c.x(), c.y(), c.z(), c.radius())));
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
                double speed = args.length >= 4 ? CityCommands.parseDouble(args[3], 36.0) : 36.0;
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
                int dwell = args.length >= 5 ? (int) CityCommands.parseDouble(args[4], 6) : 6;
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
            case "synccitytravel" -> {
                if (cityTravelBridge == null || !cityTravelBridge.isAvailable()) {
                    sender.sendMessage(MM.deserialize("<red>CityTravel is not installed/hooked."));
                    return;
                }
                String netName = args.length >= 3 ? String.join(" ", Arrays.copyOfRange(args, 2, args.length)) : null;
                RoadGraph rg = trafficManager != null ? trafficManager.getRoadGraph() : null;
                int count = transitRouteManager.syncFromCityTravel(cityTravelBridge, rg, netName, plugin.getConfig());
                sender.sendMessage(MM.deserialize(count > 0
                        ? "<green>✔ Synced <gold>" + count + "</gold> CityTravel bus network(s) into routes.yml! <gray>(Train/Metro networks stay instant.)"
                        : "<yellow>No non-train CityTravel bus networks with >=2 stops matched."));
            }
            case "importpl3xmap" -> {
                String worldName = args.length >= 3 ? args[2] : (sender instanceof Player p ? p.getWorld().getName() : "world");
                Path jsonPath = dataFolder.getParent().resolve("Pl3xMap").resolve("markers").resolve(worldName).resolve("transit.json");
                try {
                    RoadGraph rg = trafficManager != null ? trafficManager.getRoadGraph() : null;
                    int stops = transitRouteManager.importFromPl3xMap(jsonPath, worldName, rg);
                    sender.sendMessage(MM.deserialize(stops > 0
                            ? "<green>✔ Imported <gold>" + stops + "</gold> Pl3xMap bus stops into route <aqua>pl3x_" + worldName.toLowerCase(Locale.ROOT) + "</aqua>!"
                            : "<yellow>No busmenu stops found at <white>" + jsonPath + "</white>."));
                } catch (Exception e) {
                    sender.sendMessage(MM.deserialize("<red>Failed to import Pl3xMap markers: " + MessageService.escape(e.getMessage())));
                }
            }
            case "autospawn" -> {
                if (args.length < 4) {
                    sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin route autospawn <routeId> <templateId|none> [count]"));
                    return;
                }
                int count = args.length >= 5 ? (int) CityCommands.parseDouble(args[4], 1) : 1;
                boolean ok = transitRouteManager.setAutoSpawn(args[2], args[3], count);
                sender.sendMessage(MM.deserialize(ok
                        ? "<green>✔ Set auto-spawn for <gold>" + args[2] + "</gold> → <white>" + args[3] + "</white> (x" + Math.max(1, count) + ")."
                        : "<red>Route not found."));
            }
            case "tpsstatus" -> {
                double tps = TransitRouteManager.readServerTps();
                boolean instant = transitRouteManager.isLowTpsInstantMode();
                sender.sendMessage(MM.deserialize(String.format(
                        "<aqua>🚌 Transit TPS:</aqua> <white>%.2f</white> <dark_gray>|</dark_gray> <gray>Trigger:</gray> <gold>%.1f</gold> <dark_gray>|</dark_gray> <gray>Mode:</gray> %s",
                        tps, transitRouteManager.getLowTpsTrigger(),
                        instant ? "<red>INSTANT FALLBACK</red>" : "<green>LIVE BUSES</green>")));
            }
            default -> sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin route <create|addpoint|addstation|list|spawn|stop|delete|save|synccitytravel|importpl3xmap|autospawn|tpsstatus>"));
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
                double speed = args.length >= 4 ? CityCommands.parseDouble(args[3], 38.0) : 38.0;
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
                boolean ok = graph.setSpeed(args[2], CityCommands.parseDouble(args[3], 38.0));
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
            case "scan" -> {
                if (!(sender instanceof Player p)) {
                    sender.sendMessage(MM.deserialize("<red>Run /cvadmin road scan in-game."));
                    return;
                }
                int radius = args.length >= 3 ? (int) CityCommands.parseDouble(args[2], 64) : 64;
                int spacing = args.length >= 4 ? (int) CityCommands.parseDouble(args[3], trafficManager.getRoadScanSpacing()) : trafficManager.getRoadScanSpacing();
                int added = graph.scanWorldRoadBlocks(p.getWorld(), p.getLocation(), radius, spacing, trafficManager.getRoadScanMaterials(), 38.0);
                trafficManager.save();
                sender.sendMessage(MM.deserialize("<green>🛣 Auto-scanned <gold>" + added + "</gold> road node(s) within <white>" + radius
                        + "m</white> (spacing=" + spacing + "m)! Total nodes: <aqua>" + graph.size() + "</aqua>."));
            }
            case "exportpl3xmap" -> {
                String worldName = args.length >= 3 ? args[2] : (sender instanceof Player p ? p.getWorld().getName() : "world");
                String json = com.cityvehicles.transit.Pl3xMapTransitImporter.exportRoadGraphToPl3xMapJson(
                        worldName, graph.getNodes(), transitRouteManager != null ? transitRouteManager.getRoutes() : List.of());
                Path outPath = dataFolder.resolve("pl3xmap_roads_" + worldName + ".json");
                try {
                    Files.createDirectories(dataFolder);
                    Files.writeString(outPath, json);
                    sender.sendMessage(MM.deserialize("<green>✔ Exported Pl3xMap road/bus overlay to <white>" + outPath.getFileName() + "</white>!"));
                } catch (Exception e) {
                    sender.sendMessage(MM.deserialize("<red>Failed to export Pl3xMap JSON: " + MessageService.escape(e.getMessage())));
                }
            }
            default -> sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin road <wand|node|connect|stop|speed|list|clear|toggle|status|scan|exportpl3xmap>"));
        }
    }

    private void handleAuditAdmin(CommandSender sender, String[] args) {
        if (auditLog == null || args.length < 2) {
            sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin audit <plate|player|uuid>"));
            return;
        }
        String needle = args[1];
        String safeNeedle = MessageService.escape(needle);
        auditLog.queryAsync(needle, 15, rows -> {
            Runnable send = () -> {
                if (rows.isEmpty()) {
                    sender.sendMessage(MM.deserialize("<gray>No audit entries found for '" + safeNeedle + "'."));
                    return;
                }
                sender.sendMessage(MM.deserialize("<aqua>═══ Audit Log (" + safeNeedle + ") ═══"));
                for (var r : rows) {
                    sender.sendMessage(MM.deserialize("<gray>[" + MessageService.escape(r.action()) + "] <gold>"
                            + MessageService.escape(r.plate()) + "</gold> <white>"
                            + MessageService.escape(r.actor()) + " <gray>"
                            + MessageService.escape(r.details())));
                }
            };
            if (Bukkit.getServer() != null) {
                Bukkit.getScheduler().runTask(plugin, send);
            } else {
                send.run();
            }
        }, err -> {
            Runnable send = () -> sender.sendMessage(MM.deserialize("<red>Audit query failed: " + MessageService.escape(err.getMessage())));
            if (Bukkit.getServer() != null) {
                Bukkit.getScheduler().runTask(plugin, send);
            } else {
                send.run();
            }
        });
    }

    private void handleTicketAdmin(CommandSender sender, String[] args) {
        if (ticketManager == null || args.length < 3 || !"waive".equalsIgnoreCase(args[1])) {
            sender.sendMessage(MM.deserialize("<yellow>Usage: /cvadmin ticket waive <id>"));
            return;
        }
        long id = (long) CityCommands.parseDouble(args[2], -1);
        if (ticketManager.markPaid(id)) {
            MessageService.sendOrFallback(messageService, sender, "ticket-waived",
                    Map.of("id", id), "<green>✔ Waived ticket <gold>#%id%</gold>.");
        } else {
            sender.sendMessage(MM.deserialize("<red>Ticket #" + id + " not found or already paid."));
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
            double r = args.length >= 4 ? Math.max(2.0, CityCommands.parseDouble(args[3], 12.0)) : 12.0;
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
            double limit = Math.max(10.0, CityCommands.parseDouble(args[3], 80.0));
            double fine = Math.max(0.0, CityCommands.parseDouble(args[4], 250.0));
            double r = args.length >= 6 ? Math.max(2.0, CityCommands.parseDouble(args[5], 12.0)) : 12.0;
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
}
