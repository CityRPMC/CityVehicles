package com.cityvehicles;

import com.cityvehicles.api.VehiclesAPI;
import com.cityvehicles.command.CityCommands;
import com.cityvehicles.gui.GuiManager;
import com.cityvehicles.importer.InfiniteVehiclesImporter;
import com.cityvehicles.importer.VehiclesPlusMigrator;
import com.cityvehicles.interaction.RadioManager;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.listener.VehicleInteractionListener;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.physics.PhysicsEngine;
import com.cityvehicles.render.BbModelZeroPackCompiler;
import com.cityvehicles.render.ProceduralModelGenerator;
import com.cityvehicles.render.VehicleRenderer;
import com.cityvehicles.storage.DatabaseManager;
import com.cityvehicles.web.WebStudioServer;
import com.cityvehicles.workshop.WorkshopManager;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;

/**
 * Main plugin entrypoint for CityVehicles (optimized for Paper 26.3+).
 * Comes pre-bundled with all 98+ live VehiclesPlus .hjson vehicle models, the pre-migrated
 * 1,580 owned vehicles & 14,861 garages database, MWOF Carolla .bbmodel rig, and InfiniteVehicles compound models.
 */
public class CityVehiclesPlugin extends JavaPlugin {

    private static VehiclesAPI apiInstance;

    private DatabaseManager databaseManager;
    private VehicleManager vehicleManager;
    private VehicleRenderer vehicleRenderer;
    private PhysicsEngine physicsEngine;
    private RadioManager radioManager;
    private VehicleItemManager itemManager;
    private GuiManager guiManager;
    private WorkshopManager workshopManager;
    private WebStudioServer webStudioServer;

    public static VehiclesAPI getAPI() {
        return apiInstance;
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();

        try {
            Files.createDirectories(getDataFolder().toPath().resolve("blueprints"));
            installBundledTintablePack();
        } catch (Exception ignored) {
        }

        // 1. Seed pre-migrated live database (1,580 vehicles & 14,861 garages) if data.db does not exist yet
        Path dbFile = getDataFolder().toPath().resolve(getConfig().getString("storage.file", "data.db"));
        if (!Files.exists(dbFile)) {
            try (InputStream seededIn = getResource("seeded_data.db")) {
                if (seededIn != null) {
                    Files.copy(seededIn, dbFile, StandardCopyOption.REPLACE_EXISTING);
                    getLogger().info("Installed pre-bundled CityVehicles database (1,580 vehicles & 14,861 garages)!");
                }
            } catch (Exception e) {
                getLogger().warning("Could not copy seeded_data.db: " + e.getMessage());
            }
        }

        this.databaseManager = new DatabaseManager(dbFile);
        try {
            this.databaseManager.initializeSchema();
        } catch (Exception e) {
            getLogger().severe("Failed to initialize SQLite schema: " + e.getMessage());
        }

        // 2. Initialize 3D Display Entity Renderer & VehicleManager
        this.vehicleRenderer = new VehicleRenderer(
                1,
                1,
                getConfig().getInt("rendering.view-distance-blocks", 96),
                getLogger()
        );
        applyVehiclesPlusCalibration();
        this.vehicleManager = new VehicleManager(databaseManager, vehicleRenderer);
        apiInstance = this.vehicleManager;
        Bukkit.getServicesManager().register(VehiclesAPI.class, this.vehicleManager, this, ServicePriority.Normal);

        // 3. Load built-in presets, bundled .bbmodel rigs, bundled InfiniteVehicles compound rigs, and all 98+ bundled VehiclesPlus .hjson models!
        registerBuiltInCategoryTemplates();
        loadBundledBlueprints();
        loadBundledInfiniteVehiclesModels();

        VehiclesPlusMigrator migrator = new VehiclesPlusMigrator();
        int bundledVpCount = migrator.loadBundledTemplatesFromJar(getClassLoader(), vehicleManager.getTemplateRegistryMap());
        getLogger().info("Loaded " + bundledVpCount + " pre-bundled VehiclesPlus 3D templates from JAR!");
        int customCount = loadCustomVehicleFiles(migrator);
        if (customCount > 0) {
            getLogger().info("Loaded " + customCount + " custom vehicle files from plugins/CityVehicles/vehicles/.");
        }

        // 4. Also check external ../VehiclesPlus directory for any newly added .hjson files or live DB delta
        if (getConfig().getBoolean("storage.auto-migrate-vehiclesplus", true)) {
            Path vpDir = getDataFolder().toPath().resolve(getConfig().getString("storage.vehiclesplus-directory", "../VehiclesPlus")).normalize();
            if (Files.isDirectory(vpDir)) {
                try {
                    var report = migrator.migrateAll(vpDir, null, databaseManager, vehicleManager.getTemplateRegistryMap());
                    if (report.templatesImported() > 0) {
                        getLogger().info("Synchronized " + report.templatesImported() + " external VehiclesPlus templates from disk.");
                    }
                } catch (Exception e) {
                    getLogger().warning("VehiclesPlus sync note: " + e.getMessage());
                }
            }
        }

        // 5. Load all persisted garages and owned vehicles into memory
        try {
            this.vehicleManager.loadFromDatabase();
            getLogger().info("Loaded " + vehicleManager.getAllOwnedVehicles().size() + " owned vehicles and "
                    + vehicleManager.getAllGarages().size() + " garages!");
        } catch (Exception e) {
            getLogger().warning("Error loading vehicles from database: " + e.getMessage());
        }

        // 6. Initialize Custom Items, Radio, Workshop, GUIs, and 26.3+ Optimized Physics Engine
        this.itemManager = new VehicleItemManager(this);
        this.radioManager = new RadioManager();
        this.workshopManager = new WorkshopManager();
        this.guiManager = new GuiManager(vehicleManager, itemManager, radioManager);
        this.physicsEngine = new PhysicsEngine(getConfig(), vehicleRenderer);

        Bukkit.getPluginManager().registerEvents(guiManager, this);
        Bukkit.getPluginManager().registerEvents(
                new VehicleInteractionListener(vehicleManager, itemManager, guiManager, workshopManager),
                this
        );

        // 7. Start 20Hz Physics Loop (with Zero-Tick Idle Sleep & Chunk Culling) & Radio Loop
        int tickRate = Math.max(1, getConfig().getInt("physics.tick-rate", 1));
        Bukkit.getScheduler().runTaskTimer(this, () ->
                physicsEngine.tickAll(vehicleManager.getActiveVehicles(), vehicleManager.getActiveByUuidMap()), 1L, tickRate);
        Bukkit.getScheduler().runTaskTimer(this, () ->
                radioManager.tickRadio(vehicleManager.getActiveVehicles()), 10L, 1L);

        // 8. Start Embedded 3D Web Studio Server
        if (getConfig().getBoolean("web-studio.enabled", true)) {
            this.webStudioServer = new WebStudioServer(
                    vehicleManager,
                    getConfig().getString("web-studio.bind-host", "127.0.0.1"),
                    getConfig().getInt("web-studio.port", 8765),
                    getConfig().getString("web-studio.public-url", "http://localhost:8765")
            );
            try {
                this.webStudioServer.start();
                getLogger().info("3D Web Vehicle Studio listening on " + getConfig().getString("web-studio.public-url", "http://localhost:8765"));
            } catch (Exception e) {
                getLogger().warning("Could not bind Web Studio port: " + e.getMessage());
            }
        }

        // 9. Register Commands (/vehicles, /v, /cv, /garage, /fuel, /vworkshop, /vstudio, /vadmin)
        CityCommands commands = new CityCommands(
                vehicleManager, databaseManager, itemManager, guiManager,
                workshopManager, webStudioServer, getDataFolder().toPath()
        );
        for (String cmdName : List.of("vehicles", "garage", "fuel", "vworkshop", "vstudio", "vadmin")) {
            PluginCommand cmd = getCommand(cmdName);
            if (cmd != null) {
                cmd.setExecutor(commands);
                cmd.setTabCompleter(commands);
            }
        }

        getLogger().info("CityVehicles (Paper 26.3+ Ready) enabled with " + vehicleManager.getAllTemplates().size() + " 3D zero-pack vehicle blueprints!");
    }

    @Override
    public void onDisable() {
        if (webStudioServer != null) {
            webStudioServer.stop();
        }
        if (vehicleManager != null) {
            vehicleManager.despawnAllForShutdown();
        }
    }

    /**
     * Loads every {@code .hjson} file under {@code plugins/CityVehicles/vehicles/}. Files use the VehiclesPlus format
     * and may add a {@code modelEngine} block to render a ModelEngine (MEG) model instead of a skin item.
     */
    private int loadCustomVehicleFiles(VehiclesPlusMigrator migrator) {
        Path dir = getDataFolder().toPath().resolve("vehicles");
        try {
            Files.createDirectories(dir);
            if (getResource("vehicles/example-modelengine-car.hjson.example") != null
                    && !Files.exists(dir.resolve("example-modelengine-car.hjson.example"))) {
                saveResource("vehicles/example-modelengine-car.hjson.example", false);
            }
        } catch (Exception e) {
            getLogger().warning("Could not create vehicles folder: " + e.getMessage());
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
                    getLogger().warning("Failed to load vehicle file " + dir.relativize(file) + ": " + e.getMessage());
                }
            }
        } catch (Exception e) {
            getLogger().warning("Could not read vehicles folder: " + e.getMessage());
        }
        return loaded;
    }

    /** Reads the VehiclesPlus armor-stand calibration from config and pushes it to the renderer. */
    public void applyVehiclesPlusCalibration() {
        vehicleRenderer.setVehiclesPlusCalibration(
                (float) getConfig().getDouble("vehiclesplus.skin-height", 1.6875),
                (float) getConfig().getDouble("vehiclesplus.skin-scale", 0.625),
                (float) getConfig().getDouble("vehiclesplus.skin-yaw-offset", 0.0),
                (float) getConfig().getDouble("vehiclesplus.seat-height", 1.975)
        );
    }

    /**
     * Extracts the pre-generated tintable Nexo external pack into {@code plugins/CityVehicles/pack/}
     * and auto-installs it into {@code plugins/Nexo/pack/external_packs/} if Nexo is present on the server.
     */
    private void installBundledTintablePack() {
        try (InputStream packIn = getResource("pack/CityVehicles-TintablePack.zip")) {
            if (packIn == null) return;
            Path localPack = getDataFolder().toPath().resolve("pack/CityVehicles-TintablePack.zip");
            Files.createDirectories(localPack.getParent());
            Files.copy(packIn, localPack, StandardCopyOption.REPLACE_EXISTING);

            Path nexoDir = getDataFolder().toPath().resolve("../Nexo").normalize();
            if (Files.isDirectory(nexoDir)) {
                Path externalPacksDir = nexoDir.resolve("pack/external_packs");
                Files.createDirectories(externalPacksDir);
                Path target = externalPacksDir.resolve("CityVehicles-TintablePack.zip");
                Files.copy(localPack, target, StandardCopyOption.REPLACE_EXISTING);
                getLogger().info("Installed CityVehicles-TintablePack.zip into plugins/Nexo/pack/external_packs/ (run '/nexo reload pack' to apply).");
            }
        } catch (Exception e) {
            getLogger().warning("Could not install CityVehicles-TintablePack.zip: " + e.getMessage());
        }
    }

    private void loadBundledBlueprints() {
        BbModelZeroPackCompiler compiler = new BbModelZeroPackCompiler();
        try (InputStream in = getResource("blueprints/carolla.bbmodel")) {
            if (in != null) {
                VehicleTemplate carolla = compiler.compileFromStream(in, "carolla", "MWOF Carolla 2.0 (Zero-Pack 3D)", VehicleCategory.CAR);
                vehicleManager.registerTemplate(carolla);
            }
        } catch (Exception e) {
            getLogger().warning("Failed to compile bundled carolla.bbmodel: " + e.getMessage());
        }
    }

    private void loadBundledInfiniteVehiclesModels() {
        InfiniteVehiclesImporter importer = new InfiniteVehiclesImporter();
        List<String> modelFiles = List.of(
                "Car_.yml", "Choppa_.yml", "Cybertruck_.yml", "Desert_.yml", "F1-car-model.yml",
                "Fire_.yml", "Forklift-model.yml", "Formula_.yml", "Helicopter_.yml", "Lorry.yml",
                "Motor2.yml", "Motor_.yml", "Oldcar_.yml", "Pinkcar_.yml", "Plane_.yml",
                "Policecar_.yml", "Quad.yml", "Quadbike1.yml", "Quadbike2.yml", "SUV.yml",
                "Tank_.yml", "Truck_.yml", "Ups_.yml", "ambulance.yml", "big-car.yml",
                "f1-car.yml", "fancy-car.yml", "fishing-boat.yml", "fising-boat-2.yml", "gwagon.yml",
                "jetski.yml", "monster-truck.yml", "motocross-bike.yml", "motorcycle.yml", "pirate-boat.yml",
                "raptor.yml", "simple-civil-car-2.yml", "simple-civil-car.yml", "submarine.yml", "tractor.yml",
                "ufo.yml", "viking-ship.yml", "wood-airplane.yml", "wood-helicopter.yml", "yacht.yml"
        );
        for (String modelFile : modelFiles) {
            try (InputStream modelIn = getResource("infinitevehicles/model/" + modelFile)) {
                if (modelIn == null) continue;
                YamlConfiguration modelCfg = YamlConfiguration.loadConfiguration(new InputStreamReader(modelIn, StandardCharsets.UTF_8));
                String baseId = modelFile.replace("-model.yml", "").replace("_.yml", "").replace(".yml", "").toLowerCase();
                YamlConfiguration vehCfg = new YamlConfiguration();
                try (InputStream vehIn = getResource("infinitevehicles/vehicle/" + baseId + ".yml")) {
                    if (vehIn != null) {
                        vehCfg = YamlConfiguration.loadConfiguration(new InputStreamReader(vehIn, StandardCharsets.UTF_8));
                    }
                }
                VehicleTemplate tpl = importer.parseConfigurations(modelCfg, vehCfg, "iv_" + baseId);
                vehicleManager.registerTemplate(tpl);
            } catch (Exception ignored) {
            }
        }
    }

    private void registerBuiltInCategoryTemplates() {
        record Preset(String id, String name, VehicleCategory category, int rgb, double price) {}
        List<Preset> presets = List.of(
                new Preset("gt_supercar", "Apex GT Supercar", VehicleCategory.CAR, 0xD32F2F, 45000.0),
                new Preset("police_cruiser", "Interceptor Police Cruiser", VehicleCategory.CAR, 0x1976D2, 32000.0),
                new Preset("street_bike", "Shadow 1000RR Sportbike", VehicleCategory.BIKE, 0x212121, 16000.0),
                new Preset("speed_boat", "Vortex Offshore Speedboat", VehicleCategory.BOAT, 0x0288D1, 28000.0),
                new Preset("sky_hawk_plane", "SkyHawk Twin-Prop Aircraft", VehicleCategory.PLANE, 0xECEFF1, 75000.0),
                new Preset("rescue_chopper", "Valkyrie VTOL Helicopter", VehicleCategory.HELICOPTER, 0xF57C00, 85000.0),
                new Preset("amphib_hover", "Tempest Amphibious Hovercraft", VehicleCategory.HOVERCRAFT, 0x00897B, 38000.0),
                new Preset("deep_sub", "Nautilus Deep-Sea Submarine", VehicleCategory.SUBMARINE, 0xFBC02D, 65000.0),
                new Preset("ironclad_tank", "Aegis Main Battle Tank", VehicleCategory.TANK, 0x4C532A, 120000.0),
                new Preset("bore_drill", "Mole Heavy Tunnel Drill", VehicleCategory.DRILL, 0xFBC02D, 55000.0),
                new Preset("heavy_forklift", "Titan Warehouse Forklift & Tow", VehicleCategory.FORKLIFT, 0xF57C00, 22000.0)
        );
        for (Preset p : presets) {
            var rig = ProceduralModelGenerator.generateCompoundRig(p.id(), p.category(), p.rgb(), List.of());
            VehicleTemplate tpl = new VehicleTemplate(
                    p.id(), p.name(), p.category(),
                    VehicleTemplate.SourceFormat.WORKSHOP_VOXEL_BLUEPRINT,
                    VehicleStatSpec.defaultForCategory(p.category()),
                    rig.bones(), rig.cubes(),
                    List.of(
                            new SeatSpec("p_driver", 0, true, -0.35, 0.35, 0.1, 0f, "paintjob"),
                            new SeatSpec("p_seat1", 1, false, 0.35, 0.35, 0.1, 0f, "paintjob")
                    ),
                    Map.of(),
                    List.of(p.rgb(), 0xD32F2F, 0x1976D2, 0x388E3C, 0xFBC02D, 0x212121, 0xECEFF1),
                    p.price(),
                    "cityvehicles.buy." + p.id(),
                    "cityvehicles.drive." + p.id(),
                    3, null, null
            );
            vehicleManager.registerTemplate(tpl);
        }
    }
}
