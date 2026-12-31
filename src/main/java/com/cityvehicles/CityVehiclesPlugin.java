package com.cityvehicles;

import com.cityvehicles.api.VehiclesAPI;
import com.cityvehicles.api.crafting.VehicleCraftingApi;
import com.cityvehicles.api.crafting.VehicleCraftingService;
import com.cityvehicles.api.transit.TransitRouteApi;
import com.cityvehicles.command.CityCommands;
import com.cityvehicles.transfer.TransferManager;
import com.cityvehicles.showroom.ShowroomListingManager;
import com.cityvehicles.integration.CityRealtyBridge;
import com.cityvehicles.audit.AuditLog;
import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.economy.MechanicInvoiceManager;
import com.cityvehicles.enforcement.EnforcementManager;
import com.cityvehicles.enforcement.TicketManager;
import com.cityvehicles.fuel.FuelPumpManager;
import com.cityvehicles.gui.GuiManager;
import com.cityvehicles.importer.VehiclesPlusMigrator;
import com.cityvehicles.integration.CityCorpBridge;
import com.cityvehicles.integration.CityHealthBridge;
import com.cityvehicles.integration.CityMarriageBridge;
import com.cityvehicles.integration.CityPoliceBridge;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.integration.CityVehiclesExpansion;
import com.cityvehicles.integration.WorldGuardBridge;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.ops.VehicleTaxService;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.prefs.PlayerPrefsManager;
import com.cityvehicles.interaction.RadioManager;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.listener.VehicleInteractionListener;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.physics.PhysicsEngine;
import com.cityvehicles.render.HeadlightManager;
import com.cityvehicles.render.VehicleRenderer;
import com.cityvehicles.showroom.GarageBayManager;
import com.cityvehicles.storage.DatabaseManager;
import com.cityvehicles.traffic.AmbientTrafficManager;
import com.cityvehicles.transit.TransitRouteManager;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/**
 * Main plugin entrypoint for CityVehicles (Paper 26.3+, Java 25).
 * Combines 1:1 VehiclesPlus physics & config compatibility with dual Nexo ({@code ItemDisplay})
 * and ModelEngine ({@code MEG}) rendering, live RGB body tinting, Vault economy, and LuckPerms permissions.
 */
public class CityVehiclesPlugin extends JavaPlugin {

    private static VehiclesAPI apiInstance;

    private DatabaseManager databaseManager;
    private EconomyBridge economyBridge;
    private VehicleRenderer vehicleRenderer;
    private VehicleManager vehicleManager;
    private PhysicsEngine physicsEngine;
    private RadioManager radioManager;
    private VehicleItemManager itemManager;
    private GuiManager guiManager;
    private TransitRouteManager transitRouteManager;
    private AmbientTrafficManager trafficManager;
    private GarageBayManager garageBayManager;
    private HeadlightManager headlightManager;
    private FuelPumpManager fuelPumpManager;
    private com.cityvehicles.fuel.EvChargerManager evChargerManager;
    private EnforcementManager enforcementManager;
    private AuditLog auditLog;
    private TicketManager ticketManager;
    private TransferManager transferManager;
    private ShowroomListingManager showroomListingManager;
    private MechanicInvoiceManager mechanicInvoiceManager;
    private com.cityvehicles.repair.RepairManager repairManager;
    private com.cityvehicles.upgrade.UpgradeManager upgradeManager;
    private com.cityvehicles.integration.WeaponMechanicsBridge weaponMechanicsBridge;
    private com.cityvehicles.integration.CityArmoryBridge cityArmoryBridge;
    private MessageService messageService;
    private PlayerPrefsManager prefsManager;
    private VehicleTaxService vehicleTaxService;
    private com.cityvehicles.ops.PerformanceMonitor performanceMonitor;
    private com.cityvehicles.render.VehicleVisibilityCuller visibilityCuller;
    private long lastTaxRunMs = 0L;
    private final WorldGuardBridge worldGuardBridge = new WorldGuardBridge();
    private final CityPoliceBridge policeBridge = new CityPoliceBridge();
    private final CityCorpBridge corpBridge = new CityCorpBridge();
    private final CityMarriageBridge marriageBridge = new CityMarriageBridge();
    private final CityTaxesBridge taxesBridge = new CityTaxesBridge();
    private final CityHealthBridge healthBridge = new CityHealthBridge();
    private final com.cityvehicles.integration.MinetorioBridge minetorioBridge = new com.cityvehicles.integration.MinetorioBridge();
    private final CityRealtyBridge realtyBridge = new CityRealtyBridge();
    private final com.cityvehicles.integration.CityTravelBridge cityTravelBridge = new com.cityvehicles.integration.CityTravelBridge();
    private final com.cityvehicles.integration.CityRadioBridge cityRadioBridge = new com.cityvehicles.integration.CityRadioBridge();

    public MessageService getMessageService() {
        return messageService;
    }

    public static VehiclesAPI getAPI() {
        return apiInstance;
    }

    @Override
    public void onLoad() {
        worldGuardBridge.registerFlagIfPresent(getLogger());
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        this.messageService = new MessageService(this);

        Path dataDir = getDataFolder().toPath();
        boolean freshDatabase;
        try {
            Files.createDirectories(dataDir.resolve("vehicles"));
            Files.createDirectories(dataDir.resolve("rims"));
            installBundledTintablePack();
        } catch (Exception ignored) {
        }

        // 1. Initialize Normalized SQLite WAL Database (with async dirty-write queue)
        Path dbFile = dataDir.resolve(getConfig().getString("storage.file", "data.db"));
        freshDatabase = !Files.exists(dbFile);
        this.databaseManager = new DatabaseManager(dbFile, getLogger());
        try {
            this.databaseManager.initializeSchema();
        } catch (Exception e) {
            getLogger().severe("Failed to initialize SQLite schema: " + e.getMessage());
        }

        // 2. Hook Vault Economy
        this.economyBridge = new EconomyBridge(
                getLogger(),
                getConfig().getBoolean("economy.require-vault", true)
        );

        // 3. Initialize 3D Renderer & VehicleManager
        this.vehicleRenderer = new VehicleRenderer(
                getConfig().getInt("rendering.interpolation-duration-ticks", 1),
                getConfig().getInt("rendering.teleport-duration-ticks", 1),
                getConfig().getInt("rendering.view-distance-blocks", 72),
                getLogger(),
                getConfig().getBoolean("rendering.modelengine-enabled", true)
        );
        this.vehicleRenderer.setPerformanceOptions(
                getConfig().getInt("rendering.detail-view-distance-blocks", 32),
                getConfig().getBoolean("performance.sleep-stationary-vehicles", true)
        );
        this.vehicleRenderer.setPlugin(this);
        this.vehicleRenderer.setEnableLicensePlateDisplay(getConfig().getBoolean("rendering.enable-license-plate-display", true));
        CityPermissions.configureBridges(policeBridge, corpBridge, getConfig().getBoolean("integrations.citypolice.require-on-duty", false));
        CityPermissions.configureMarriageBridge(marriageBridge, getConfig().getBoolean("ownership.share-with-spouse", false));
        CityPermissions.setKeysGrantDriving(getConfig().getBoolean("ownership.keys-grant-driving", false));
        applyRenderingOptions();
        this.vehicleManager = new VehicleManager(databaseManager, vehicleRenderer);
        this.vehicleManager.setPlugin(this);
        this.vehicleManager.setMessageService(messageService);
        this.vehicleManager.setWorldGuardBridge(worldGuardBridge);
        this.vehicleManager.setActiveVehicleLimit(getConfig().getInt("limits.default-active-vehicles", 2));
        apiInstance = this.vehicleManager;
        Bukkit.getServicesManager().register(VehiclesAPI.class, this.vehicleManager, this, ServicePriority.Normal);

        // 4. Load Bundled & Custom .hjson Vehicle Templates, Rims, and Optional First-Run VehiclesPlus DB Migration
        VehiclesPlusMigrator migrator = new VehiclesPlusMigrator();
        loadTemplatesAndRims(migrator, freshDatabase);

        // 5. Load Persisted Garages & Owned Vehicles into Memory
        try {
            this.vehicleManager.loadFromDatabase();
            getLogger().info("Loaded " + vehicleManager.getAllOwnedVehicles().size() + " owned vehicles and "
                    + vehicleManager.getAllGarages().size() + " active garages.");
        } catch (Exception e) {
            getLogger().warning("Error loading vehicles from database: " + e.getMessage());
        }

        // 6. Initialize Items, Radio, GUIs, Listeners, Transit, Ambient Traffic, and Physics Engine
        this.itemManager = new VehicleItemManager(this);
        this.itemManager.setUseKeyIcons(getConfig().getBoolean("gui.use-key-icons", false));
        this.vehicleManager.setItemManager(this.itemManager);
        this.prefsManager = new PlayerPrefsManager(databaseManager, getLogger());
        this.prefsManager.load();
        this.vehicleManager.setPrefsManager(this.prefsManager);

        this.performanceMonitor = new com.cityvehicles.ops.PerformanceMonitor(getConfig());
        this.vehicleRenderer.setPerformanceMonitor(this.performanceMonitor);
        this.radioManager = new RadioManager();
        this.radioManager.setHearingRadius(getConfig().getDouble("radio.hearing-radius", 28.0));
        this.radioManager.setPrefsManager(prefsManager);
        this.radioManager.setPerformanceMonitor(this.performanceMonitor);
        this.radioManager.setCityRadioBridge(this.cityRadioBridge);
        this.radioManager.loadLibraryAndStations(getClassLoader(), dataDir, getConfig(), getLogger());
        this.radioManager.startAsyncClock();
        this.guiManager = new GuiManager(vehicleManager, itemManager, radioManager, economyBridge, this::getConfig);
        this.guiManager.setMessageService(messageService);
        this.guiManager.setPrefsManager(prefsManager);
        this.guiManager.setMarriageBridge(marriageBridge);
        this.physicsEngine = new PhysicsEngine(getConfig(), vehicleRenderer);
        this.physicsEngine.setPerformanceMonitor(this.performanceMonitor);
        this.physicsEngine.setPrefsManager(prefsManager);
        this.physicsEngine.setMessageService(messageService);
        this.headlightManager = new HeadlightManager(getConfig());
        this.headlightManager.setPerformanceMonitor(this.performanceMonitor);
        this.headlightManager.setPrefsManager(this.prefsManager);
        this.visibilityCuller = new com.cityvehicles.render.VehicleVisibilityCuller(this, this.prefsManager, getConfig());
        this.vehicleManager.setVisibilityCuller(this.visibilityCuller);
        this.guiManager.setVisibilityCuller(this.visibilityCuller);
        this.vehicleManager.setHeadlightManager(headlightManager);
        this.worldGuardBridge.loadSpeedZones(getConfig());
        this.physicsEngine.setHeadlightAndWorldGuard(headlightManager, worldGuardBridge);
        this.physicsEngine.setTestDriveExpireHandler(expired -> {
            Player driver = expired.getDriver();
            var origin = expired.getTestDriveOrigin();
            if (driver != null) {
                if (origin != null && driver.isOnline()) {
                    driver.teleport(origin);
                }
                driver.sendMessage(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage()
                        .deserialize("<light_purple>⏱ Test drive finished — returned to dealership! Open <yellow>/cv shop</yellow> to buy it."));
            }
            vehicleManager.despawnVehicle(expired.getVehicleUuid());
        });

        this.transitRouteManager = new TransitRouteManager(vehicleManager, vehicleRenderer, dataDir, getLogger());
        this.transitRouteManager.reloadConfig(getConfig());
        this.transitRouteManager.setPerformanceMonitor(this.performanceMonitor);
        this.transitRouteManager.setIntegrations(cityTravelBridge, economyBridge, taxesBridge, messageService);
        this.transitRouteManager.load();
        Bukkit.getServicesManager().register(TransitRouteApi.class, this.transitRouteManager, this, ServicePriority.Normal);

        this.trafficManager = new AmbientTrafficManager(vehicleManager, vehicleRenderer, getConfig(), dataDir, getLogger());
        this.trafficManager.setPerformanceMonitor(this.performanceMonitor);
        this.trafficManager.load();

        this.garageBayManager = new GarageBayManager(vehicleManager, vehicleRenderer, dataDir, getLogger());
        this.garageBayManager.setExtras(this, economyBridge, headlightManager, this::getConfig, messageService);
        this.garageBayManager.setItemManager(this.itemManager);
        this.garageBayManager.load();
        this.guiManager.setGarageBayManager(this.garageBayManager);

        this.fuelPumpManager = new FuelPumpManager(dataDir, getLogger());
        this.fuelPumpManager.setEconomyBridges(taxesBridge, corpBridge);
        this.fuelPumpManager.setMessageService(messageService);
        this.fuelPumpManager.load();

        this.evChargerManager = new com.cityvehicles.fuel.EvChargerManager(dataDir, getLogger());
        this.evChargerManager.setPerformanceMonitor(this.performanceMonitor);
        this.evChargerManager.setMessageService(messageService);
        this.evChargerManager.setMinetorioBridge(minetorioBridge);
        this.evChargerManager.setEconomyBridges(economyBridge, corpBridge, taxesBridge);
        this.evChargerManager.load();

        this.auditLog = new AuditLog(databaseManager);
        this.ticketManager = new TicketManager(databaseManager, getLogger());
        this.ticketManager.setAuditLog(auditLog);
        this.ticketManager.load();

        this.enforcementManager = new EnforcementManager(dataDir, getLogger());
        this.enforcementManager.setTicketManager(ticketManager);
        this.enforcementManager.load();

        this.transferManager = new TransferManager(
                vehicleManager, itemManager, databaseManager, auditLog, this::getConfig, getLogger());
        this.transferManager.setMessageService(messageService);
        this.transferManager.load();
        CityPermissions.setAccessPolicy(transferManager);

        this.showroomListingManager = new ShowroomListingManager(
                dataDir, getLogger(), vehicleManager, itemManager, economyBridge,
                corpBridge, realtyBridge, transferManager, auditLog);
        this.showroomListingManager.setMessageService(messageService);
        this.showroomListingManager.load();
        this.transferManager.setForSaleCheck(showroomListingManager::isListed);
        this.corpBridge.registerBoundKeyShopGuard(this, itemManager);

        this.mechanicInvoiceManager = new MechanicInvoiceManager(
                vehicleManager, economyBridge, corpBridge, auditLog, this::getConfig);
        this.mechanicInvoiceManager.setMessageService(messageService);

        this.vehicleTaxService = new VehicleTaxService(
                vehicleManager, economyBridge, taxesBridge, auditLog, this::getConfig);
        this.vehicleTaxService.setMessageService(messageService);

        this.repairManager = new com.cityvehicles.repair.RepairManager(
                vehicleManager, itemManager, auditLog, this::getConfig);
        this.repairManager.setMessageService(messageService);

        this.upgradeManager = new com.cityvehicles.upgrade.UpgradeManager(
                vehicleManager, itemManager, auditLog, this::getConfig);

        this.guiManager.setRepairManager(this.repairManager);
        this.guiManager.setUpgradeManager(this.upgradeManager);
        this.showroomListingManager.setTaxesBridge(this.taxesBridge);
        this.guiManager.setShowroomListingManager(this.showroomListingManager);
        this.guiManager.setWorldGuardBridge(this.worldGuardBridge);
        this.guiManager.setIntegrations(taxesBridge, transferManager, ticketManager, mechanicInvoiceManager, auditLog, enforcementManager);
        this.physicsEngine.setTransferManager(transferManager);
        this.physicsEngine.setEcosystemBridges(enforcementManager, economyBridge, taxesBridge, policeBridge, healthBridge);

        this.weaponMechanicsBridge = new com.cityvehicles.integration.WeaponMechanicsBridge(
                vehicleManager, worldGuardBridge, showroomListingManager, this::getConfig);
        this.weaponMechanicsBridge.registerIfPresent(this);
        this.cityArmoryBridge = new com.cityvehicles.integration.CityArmoryBridge(
                vehicleManager, weaponMechanicsBridge, this::getConfig);
        this.cityArmoryBridge.registerIfPresent(this);

        VehicleCraftingService craftingService = new VehicleCraftingService(vehicleManager, itemManager);
        Bukkit.getServicesManager().register(VehicleCraftingApi.class, craftingService, this, ServicePriority.Normal);

        VehicleInteractionListener interactionListener = new VehicleInteractionListener(
                this, vehicleManager, itemManager, guiManager, economyBridge);
        interactionListener.setTransitAndTraffic(transitRouteManager, trafficManager);
        interactionListener.setExtras(garageBayManager, fuelPumpManager, worldGuardBridge);
        interactionListener.setFuelInfrastructure(evChargerManager, minetorioBridge);
        interactionListener.setRepairManager(repairManager);
        interactionListener.setEcosystem(ticketManager, transferManager);
        interactionListener.setEnforcement(enforcementManager, auditLog);
        interactionListener.setShowroomListingManager(showroomListingManager);
        interactionListener.setMessageService(messageService);

        Bukkit.getPluginManager().registerEvents(guiManager, this);
        Bukkit.getPluginManager().registerEvents(interactionListener, this);

        // 7. Start 20Hz Physics Loop, 20Hz Autonomous Transit, 10Hz Ambient Traffic, 10Hz 3D Garage Bay, Radio Loop, & Autosave
        int tickRate = Math.max(1, getConfig().getInt("physics.tick-rate", 1));
        Bukkit.getScheduler().runTaskTimer(this, () ->
                physicsEngine.tickAll(vehicleManager.getActiveVehicles(), vehicleManager.getActiveByUuidMap()), 1L, tickRate);
        this.transitRouteManager.start(this);
        this.trafficManager.start(this, stack -> itemManager.getItemKind(stack) == VehicleItemManager.ItemKind.ROAD_WAND);
        Bukkit.getScheduler().runTaskTimer(this, () -> garageBayManager.tickBays(), 4L, 2L);
        // 5Hz main-thread listener snapshot refresh; async 100Hz wall-clock drives NBS/synth tempo
        Bukkit.getScheduler().runTaskTimer(this, () ->
                radioManager.tickRadio(vehicleManager.getActiveVehicles()), 10L, 4L);
        Bukkit.getScheduler().runTaskTimer(this, () ->
                performanceMonitor.tickTpsCheck(showroomListingManager), 20L, 20L);
        Bukkit.getScheduler().runTaskTimer(this, () ->
                visibilityCuller.tickAll(vehicleManager.getActiveVehicles(), showroomListingManager), 10L, 10L);
        Bukkit.getScheduler().runTaskTimer(this, () ->
                transferManager.tick(System.currentTimeMillis()), 40L, 20L);
        Bukkit.getScheduler().runTaskTimer(this, () -> repairManager.tick5(), 10L, 5L);
        Bukkit.getScheduler().runTaskTimer(this, () -> evChargerManager.tickChargers(vehicleManager, getConfig()), 40L, 20L);

        long autosaveTicks = Math.max(200L, getConfig().getLong("storage.autosave-interval-seconds", 60L) * 20L);
        Bukkit.getScheduler().runTaskTimer(this, () -> vehicleManager.flushActiveStateAsync(), autosaveTicks, autosaveTicks);

        long idleMinutes = getConfig().getLong("limits.idle-despawn-minutes", 0L);
        if (idleMinutes > 0L) {
            long idleTimeoutMs = idleMinutes * 60_000L;
            Bukkit.getScheduler().runTaskTimer(this, () -> vehicleManager.cleanupIdleVehicles(idleTimeoutMs), 1200L, 1200L);
        }

        // Disconnect grace-period auto-store & periodic luxury tax checks (live-config gated every 60s)
        this.lastTaxRunMs = System.currentTimeMillis();
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            long quitMins = getConfig().getLong("limits.store-on-quit-minutes", 0L);
            if (quitMins > 0L) {
                vehicleManager.cleanupDisconnectedOwnerVehicles(quitMins * 60_000L);
            }
            if (getConfig().getBoolean("integrations.citytaxes.vehicle-tax-enabled", false)) {
                long intervalMs = Math.max(1L, getConfig().getLong("integrations.citytaxes.vehicle-tax-interval-minutes", 60L)) * 60_000L;
                long now = System.currentTimeMillis();
                if (now - lastTaxRunMs >= intervalMs) {
                    lastTaxRunMs = now;
                    vehicleTaxService.collectTaxesForOnlinePlayers();
                }
            }
        }, 1200L, 1200L);

        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (!economyBridge.isAvailable()) {
                economyBridge.hookVault();
            }
            int parked = vehicleManager.spawnPersistentVehiclesInLoadedChunks();
            if (parked > 0) {
                getLogger().info("Respawned " + parked + " persistent parked vehicles in loaded chunks.");
            }
            if (showroomListingManager != null && !showroomListingManager.isHidden()) {
                int listings = showroomListingManager.spawnAllLoaded();
                if (listings > 0) {
                    getLogger().info("Restored " + listings + " For-Sale showroom display(s) in loaded chunks.");
                }
            }
            if (transitRouteManager != null) {
                int shuttles = transitRouteManager.spawnConfiguredShuttles();
                if (shuttles > 0) {
                    getLogger().info("Auto-spawned " + shuttles + " autonomous transit shuttle(s).");
                }
            }
        }, 20L);

        // 8. Register Commands (/cv, /cvgarage, /cvfuel, /cvadmin — zero conflict with VehiclesPlus)
        CityCommands commands = new CityCommands(
                this, vehicleManager, databaseManager, itemManager, guiManager,
                physicsEngine, economyBridge, dataDir
        );
        commands.setTransitAndTraffic(transitRouteManager, trafficManager);
        commands.setExtras(garageBayManager, fuelPumpManager);
        commands.setEvChargerManager(evChargerManager);
        commands.setRepairManager(repairManager);
        commands.setEcosystem(enforcementManager, transferManager, ticketManager, mechanicInvoiceManager, auditLog, taxesBridge);
        commands.setShowroomTools(showroomListingManager, realtyBridge);
        commands.setMessageService(messageService);
        commands.setPrefsAndRadio(prefsManager, radioManager);
        commands.setOpsBridges(worldGuardBridge, policeBridge, corpBridge, marriageBridge, healthBridge);
        commands.setMinetorioBridge(minetorioBridge);
        commands.setCityTravelBridge(cityTravelBridge);
        commands.setCityRadioBridge(cityRadioBridge);
        commands.setCombatBridges(cityArmoryBridge, weaponMechanicsBridge);
        commands.setPerformanceMonitor(performanceMonitor);
        commands.setVisibilityCuller(visibilityCuller);
        interactionListener.setQuitCleanupHook(uid -> {
            commands.cleanupPlayer(uid);
            guiManager.cleanupPlayer(uid);
            mechanicInvoiceManager.cleanupPlayer(uid);
            visibilityCuller.clearPlayer(uid);
            Player leaving = Bukkit.getPlayer(uid);
            if (leaving != null) radioManager.stopDiscForPlayer(leaving);
        });
        for (String cmdName : List.of("cv", "cvgarage", "cvfuel", "cvadmin")) {
            PluginCommand cmd = getCommand(cmdName);
            if (cmd != null) {
                cmd.setExecutor(commands);
                cmd.setTabCompleter(commands);
            }
        }

        // 9. Register Optional PlaceholderAPI Expansion (%cityvehicles_*%)
        registerPlaceholderApiIfPresent();

        getLogger().info("CityVehicles enabled with " + vehicleManager.getAllTemplates().size()
                + " vehicle templates and " + vehicleManager.getAllRimDesigns().size() + " rim designs!");
    }

    @Override
    public void onDisable() {
        if (radioManager != null) {
            radioManager.stopAsyncClock();
            radioManager.stopAllDiscs();
        }
        if (showroomListingManager != null) {
            showroomListingManager.cleanupEntities();
            showroomListingManager.save();
        }
        if (garageBayManager != null) {
            garageBayManager.closeAllSessions();
            garageBayManager.save();
        }
        if (headlightManager != null) {
            headlightManager.clearAll();
        }
        if (fuelPumpManager != null) {
            fuelPumpManager.save();
        }
        if (evChargerManager != null) {
            evChargerManager.save();
        }
        if (trafficManager != null) {
            trafficManager.despawnAll();
            trafficManager.save();
        }
        if (transitRouteManager != null) {
            transitRouteManager.stop();
            transitRouteManager.despawnAll();
            transitRouteManager.save();
        }
        if (trafficManager != null) {
            trafficManager.stop();
        }
        if (vehicleManager != null) {
            vehicleManager.despawnAllForShutdown();
        }
        apiInstance = null;
    }

    private void loadTemplatesAndRims(VehiclesPlusMigrator migrator, boolean allowInitialDbImport) {
        Path dataDir = getDataFolder().toPath();
        Path vpDir = dataDir.resolve(getConfig().getString("storage.vehiclesplus-directory", "../VehiclesPlus")).normalize();

        int bundledCount = migrator.loadBundledTemplatesFromJar(getClassLoader(), vehicleManager.getTemplateRegistryMap(), getLogger());
        getLogger().info("Loaded " + bundledCount + " bundled .hjson vehicle templates.");

        migrator.loadRims(getClassLoader(), dataDir, Files.isDirectory(vpDir) ? vpDir : null, vehicleManager.getRimRegistryMap());

        if (getConfig().getBoolean("storage.auto-migrate-vehiclesplus", true)) {
            Path vpDb = dataDir.resolve(getConfig().getString("storage.vehiclesplus-db-path", "../VehiclesPlus/data.db")).normalize();
            Path dbToMigrate = (allowInitialDbImport && Files.isRegularFile(vpDb)) ? vpDb : null;
            if (Files.isDirectory(vpDir) || dbToMigrate != null) {
                try {
                    var report = migrator.migrateAll(
                            Files.isDirectory(vpDir) ? vpDir : null,
                            dbToMigrate,
                            databaseManager,
                            vehicleManager.getTemplateRegistryMap()
                    );
                    if (report.templatesImported() > 0 || report.vehiclesMigrated() > 0) {
                        getLogger().info(String.format(
                                "VehiclesPlus sync complete: %d external templates, %d vehicles migrated, %d active garages (%d empty skipped).",
                                report.templatesImported(), report.vehiclesMigrated(),
                                report.garagesMigrated(), report.emptyGaragesSkipped()
                        ));
                    }
                } catch (Exception e) {
                    getLogger().warning("VehiclesPlus sync note: " + e.getMessage());
                }
            }
        }

        int customCount = loadCustomVehicleFiles(migrator);
        if (customCount > 0) {
            getLogger().info("Loaded " + customCount + " custom vehicle templates from plugins/CityVehicles/vehicles/.");
        }
    }

    /** Hot-reloads config.yml, rendering options, rims, and all .hjson templates without restarting the server. */
    public int reloadAllConfigurations() {
        reloadConfig();
        if (messageService != null) {
            messageService.reload();
        }
        applyRenderingOptions();
        if (itemManager != null) {
            itemManager.setUseKeyIcons(getConfig().getBoolean("gui.use-key-icons", false));
        }
        economyBridge.hookVault();
        if (transitRouteManager != null) {
            transitRouteManager.reloadConfig(getConfig());
            transitRouteManager.load();
            transitRouteManager.start(this);
        }
        if (trafficManager != null) {
            trafficManager.reloadConfig(getConfig());
            trafficManager.load();
            trafficManager.start(this, stack -> itemManager.getItemKind(stack) == VehicleItemManager.ItemKind.ROAD_WAND);
        }
        if (radioManager != null) {
            radioManager.stopAllDiscs();
        }
        if (showroomListingManager != null) {
            showroomListingManager.cleanupEntities();
            showroomListingManager.save();
        }
        if (garageBayManager != null) {
            garageBayManager.load();
        }
        if (fuelPumpManager != null) {
            fuelPumpManager.load();
        }
        if (evChargerManager != null) {
            evChargerManager.load();
        }
        if (enforcementManager != null) {
            enforcementManager.load();
        }
        if (physicsEngine != null) {
            physicsEngine.reloadConfig(getConfig());
        }
        if (performanceMonitor != null) {
            performanceMonitor.reloadConfig(getConfig());
        }
        if (headlightManager != null) {
            headlightManager.reloadConfig(getConfig());
        }
        if (visibilityCuller != null) {
            visibilityCuller.reloadConfig(getConfig());
        }
        if (radioManager != null) {
            radioManager.setHearingRadius(getConfig().getDouble("radio.hearing-radius", 28.0));
            radioManager.setCityRadioBridge(this.cityRadioBridge);
            radioManager.loadLibraryAndStations(getClassLoader(), getDataFolder().toPath(), getConfig(), getLogger());
            radioManager.startAsyncClock();
        }
        if (vehicleRenderer != null) {
            vehicleRenderer.setEnableLicensePlateDisplay(getConfig().getBoolean("rendering.enable-license-plate-display", true));
        }
        if (vehicleManager != null) {
            vehicleManager.setActiveVehicleLimit(getConfig().getInt("limits.default-active-vehicles", 2));
        }
        CityPermissions.configureBridges(policeBridge, corpBridge, getConfig().getBoolean("integrations.citypolice.require-on-duty", false));
        CityPermissions.configureMarriageBridge(marriageBridge, getConfig().getBoolean("ownership.share-with-spouse", false));
        CityPermissions.setKeysGrantDriving(getConfig().getBoolean("ownership.keys-grant-driving", false));
        worldGuardBridge.loadSpeedZones(getConfig());

        VehiclesPlusMigrator migrator = new VehiclesPlusMigrator();
        loadTemplatesAndRims(migrator, false);

        for (ActiveVehicle active : vehicleManager.getActiveVehicles()) {
            vehicleManager.getTemplate(active.getOwnedVehicle().getTemplateId()).ifPresent(active::setTemplate);
            vehicleRenderer.invalidateTransforms(active);
            vehicleRenderer.updateTransforms(active, 0.05);
        }
        return vehicleManager.getAllTemplates().size();
    }

    private int loadCustomVehicleFiles(VehiclesPlusMigrator migrator) {
        Path dir = getDataFolder().toPath().resolve("vehicles");
        try {
            Files.createDirectories(dir);
            for (String example : List.of("example-native-car.hjson.example", "example-modelengine-car.hjson.example")) {
                if (getResource("vehicles/" + example) != null
                        && !Files.exists(dir.resolve(example))) {
                    saveResource("vehicles/" + example, false);
                }
            }
        } catch (Exception e) {
            getLogger().warning("Could not initialize vehicles folder: " + e.getMessage());
            return 0;
        }
        int loaded = 0;
        try (var files = Files.walk(dir)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".hjson")).toList()) {
                try {
                    VehicleTemplate tpl = migrator.parseHjsonTemplate(file);
                    vehicleManager.registerTemplate(tpl);
                    loaded++;
                } catch (Exception e) {
                    getLogger().warning("Failed to parse " + dir.relativize(file) + ": " + e.getMessage());
                }
            }
        } catch (Exception e) {
            getLogger().warning("Could not scan vehicles folder: " + e.getMessage());
        }
        return loaded;
    }

    public void applyRenderingOptions() {
        vehicleRenderer.setPerformanceOptions(
                getConfig().getInt("rendering.detail-view-distance-blocks", 32),
                getConfig().getBoolean("performance.sleep-stationary-vehicles", true)
        );
    }

    private void installBundledTintablePack() {
        try (InputStream packIn = getResource("pack/CityVehicles-Pack.zip")) {
            if (packIn == null) return;
            Path localPack = getDataFolder().toPath().resolve("pack/CityVehicles-Pack.zip");
            Files.createDirectories(localPack.getParent());
            Files.copy(packIn, localPack, StandardCopyOption.REPLACE_EXISTING);

            Path nexoDir = getDataFolder().toPath().resolve("../Nexo").normalize();
            if (Files.isDirectory(nexoDir)) {
                Path externalPacksDir = nexoDir.resolve("pack/external_packs");
                Files.createDirectories(externalPacksDir);
                Path target = externalPacksDir.resolve("CityVehicles-Pack.zip");
                Files.copy(localPack, target, StandardCopyOption.REPLACE_EXISTING);
                getLogger().info("Installed unified CityVehicles-Pack.zip into plugins/Nexo/pack/external_packs/ (run '/nexo reload pack' to apply).");
            }
        } catch (Exception e) {
            getLogger().warning("Could not install CityVehicles-Pack.zip: " + e.getMessage());
        }
    }

    private void registerPlaceholderApiIfPresent() {
        if (!Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            return;
        }
        try {
            CityVehiclesExpansion exp = new CityVehiclesExpansion(vehicleManager, getPluginMeta().getVersion());
            exp.setManagers(ticketManager, transferManager);
            exp.setPrefsManager(prefsManager);
            exp.setDefaultGarageLimit(getConfig().getInt("limits.default-garage-vehicles", 10));
            exp.register();
            getLogger().info("Registered PlaceholderAPI expansion (%cityvehicles_*%).");
        } catch (Throwable t) {
            getLogger().warning("PlaceholderAPI found but expansion registration failed: " + t.getMessage());
        }
    }
}
