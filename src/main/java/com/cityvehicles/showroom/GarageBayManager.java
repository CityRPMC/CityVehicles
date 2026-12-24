package com.cityvehicles.showroom;

import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.HeadlightTint;
import com.cityvehicles.model.LicensePlateStyle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.RimDesign;
import com.cityvehicles.model.UnderglowPreset;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VipFxWrap;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.render.HeadlightManager;
import com.cityvehicles.render.VehicleRenderer;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Input;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Interactive 3D Turntable Garage Showroom (Forza/GTA style):
 * <ul>
 *   <li>Supports both <b>zero-setup Virtual 3D Studios</b> (client-side sky showroom visible only to the player)
 *       and optional saved physical bays from {@code bays.yml}.</li>
 *   <li>Displays a floating left-side {@link TextDisplay} HUD with 7 live-preview tabs:
 *       {@code COLOURS}, {@code VIP FX}, {@code RIMS}, {@code UNDERGLOW}, {@code PLATE}, {@code LIGHTS}, and {@code CAR}.</li>
 *   <li>Returns immediately in {@code O(1)} (zero CPU) when no players are browsing a bay.</li>
 * </ul>
 */
public class GarageBayManager {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final AtomicInteger VIRTUAL_SLOT_COUNTER = new AtomicInteger(0);

    private static final int[] COLOR_PRESETS = {
            -1, // Factory Original
            0xD32F2F, 0x1976D2, 0x388E3C, 0xFBC02D, 0xF57C00,
            0x8E24AA, 0x00ACC1, 0xEC407A, 0x212121, 0xECEFF1
    };
    private static final String[] COLOR_NAMES = {
            "Factory", "Crimson", "Cobalt", "Racing Green", "Yellow", "Sunset Orange",
            "Purple", "Miami Cyan", "Hot Pink", "Matte Black", "Pearl White"
    };

    private static final String[] TAB_NAMES = {"COLOURS", "VIP FX", "RIMS", "UNDERGLOW", "PLATE", "LIGHTS", "CAR"};
    private static final int TAB_COUNT = TAB_NAMES.length;

    public record BayLocation(
            String name,
            String worldName,
            double carX, double carY, double carZ, float carYaw,
            double camX, double camY, double camZ, float camYaw, float camPitch
    ) {}

    public record VirtualStudioAnchor(
            double carX, double carY, double carZ, float carYaw,
            double camX, double camY, double camZ, float camYaw, float camPitch
    ) {}

    private static final class Session {
        final UUID playerUuid;
        final BayLocation bay;
        final boolean virtualStudio;
        final Location returnLocation;
        final List<OwnedVehicle> garageVehicles;
        final Map<Location, BlockData> virtualBlocks = new LinkedHashMap<>();

        int vehicleIndex;
        int tab; // 0=COLOURS, 1=VIP FX, 2=RIMS, 3=UNDERGLOW, 4=PLATE, 5=LIGHTS, 6=CAR
        int colorIndex;
        int fxIndex; // 0=NONE, 1..N=VipFxWrap
        int rimIndex;
        int underglowIndex;
        int plateStyleIndex;
        int headlightIndex;
        float spinYaw;
        long inputCooldownTick;
        long tickCount;
        UUID camMountUuid;
        UUID hudEntityUuid;
        ActiveVehicle previewVehicle;

        Session(UUID playerUuid, BayLocation bay, boolean virtualStudio, Location returnLocation, List<OwnedVehicle> garageVehicles) {
            this.playerUuid = playerUuid;
            this.bay = bay;
            this.virtualStudio = virtualStudio;
            this.returnLocation = returnLocation;
            this.garageVehicles = garageVehicles;
            this.spinYaw = bay.carYaw();
        }
    }

    private final VehicleManager vehicleManager;
    private final VehicleRenderer renderer;
    private final Path baysFile;
    private final Logger logger;

    private Plugin plugin;
    private EconomyBridge economyBridge;
    private HeadlightManager headlightManager;
    private com.cityvehicles.item.VehicleItemManager itemManager;
    private Supplier<FileConfiguration> configSupplier;
    private MessageService messageService;

    public void setItemManager(com.cityvehicles.item.VehicleItemManager itemManager) {
        this.itemManager = itemManager;
    }

    private final Map<String, BayLocation> bays = new ConcurrentHashMap<>();
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();

    public GarageBayManager(VehicleManager vehicleManager, VehicleRenderer renderer, Path dataFolder, Logger logger) {
        this.vehicleManager = vehicleManager;
        this.renderer = renderer;
        this.baysFile = dataFolder.resolve("bays.yml");
        this.logger = logger;
    }

    public void setExtras(
            Plugin plugin,
            EconomyBridge economyBridge,
            HeadlightManager headlightManager,
            Supplier<FileConfiguration> configSupplier,
            MessageService messageService
    ) {
        this.plugin = plugin;
        this.economyBridge = economyBridge;
        this.headlightManager = headlightManager;
        this.configSupplier = configSupplier;
        this.messageService = messageService;
    }

    /**
     * Computes an isolated high-altitude virtual showroom anchor relative to the player's current position.
     * Safe for headless unit tests (does not touch Bukkit world state).
     */
    public static VirtualStudioAnchor computeVirtualStudioAnchor(
            double originX, double originY, double originZ, int worldMaxHeight, int slotIndex
    ) {
        int slotOffsetX = (Math.floorMod(slotIndex, 8) - 0) * 16;
        double carX = Math.floor(originX) + 0.5 + slotOffsetX;
        double carZ = Math.floor(originZ) + 0.5;
        double maxSafeY = Math.max(80.0, worldMaxHeight - 14.0);
        double carY = Math.min(maxSafeY, Math.max(originY + 48.0, 200.0));
        double camX = carX;
        double camY = carY + 1.65;
        double camZ = carZ + 4.6;
        // Facing straight toward -Z (yaw = 180) looking slightly down at the spinning vehicle
        return new VirtualStudioAnchor(carX, carY, carZ, 35.0f, camX, camY, camZ, 180.0f, 14.0f);
    }

    public void load() {
        bays.clear();
        if (!Files.isRegularFile(baysFile)) return;
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(baysFile.toFile());
            ConfigurationSection root = yaml.getConfigurationSection("bays");
            if (root == null) return;
            for (String key : root.getKeys(false)) {
                ConfigurationSection s = root.getConfigurationSection(key);
                if (s == null) continue;
                bays.put(key.toLowerCase(Locale.ROOT), new BayLocation(
                        key.toLowerCase(Locale.ROOT),
                        s.getString("world", "world"),
                        s.getDouble("car.x"), s.getDouble("car.y"), s.getDouble("car.z"), (float) s.getDouble("car.yaw"),
                        s.getDouble("cam.x"), s.getDouble("cam.y"), s.getDouble("cam.z"),
                        (float) s.getDouble("cam.yaw"), (float) s.getDouble("cam.pitch")
                ));
            }
            if (logger != null && !bays.isEmpty()) {
                logger.info("Loaded " + bays.size() + " 3D garage showroom bays from bays.yml.");
            }
        } catch (Exception e) {
            if (logger != null) logger.warning("Failed to load bays.yml: " + e.getMessage());
        }
    }

    public void save() {
        try {
            Files.createDirectories(baysFile.getParent());
            YamlConfiguration yaml = new YamlConfiguration();
            for (BayLocation b : bays.values()) {
                String base = "bays." + b.name();
                yaml.set(base + ".world", b.worldName());
                yaml.set(base + ".car.x", b.carX());
                yaml.set(base + ".car.y", b.carY());
                yaml.set(base + ".car.z", b.carZ());
                yaml.set(base + ".car.yaw", b.carYaw());
                yaml.set(base + ".cam.x", b.camX());
                yaml.set(base + ".cam.y", b.camY());
                yaml.set(base + ".cam.z", b.camZ());
                yaml.set(base + ".cam.yaw", b.camYaw());
                yaml.set(base + ".cam.pitch", b.camPitch());
            }
            yaml.save(baysFile.toFile());
        } catch (Exception e) {
            if (logger != null) logger.warning("Failed to save bays.yml: " + e.getMessage());
        }
    }

    public BayLocation setBay(String rawName, Location turntableLoc, Location camLoc) {
        String key = rawName.trim().toLowerCase(Locale.ROOT);
        BayLocation bay = new BayLocation(
                key, turntableLoc.getWorld().getName(),
                turntableLoc.getX(), turntableLoc.getY(), turntableLoc.getZ(), turntableLoc.getYaw(),
                camLoc.getX(), camLoc.getY(), camLoc.getZ(), camLoc.getYaw(), camLoc.getPitch()
        );
        bays.put(key, bay);
        save();
        return bay;
    }

    public boolean removeBay(String rawName) {
        boolean removed = bays.remove(rawName.trim().toLowerCase(Locale.ROOT)) != null;
        if (removed) save();
        return removed;
    }

    public Collection<BayLocation> getBays() {
        return Collections.unmodifiableCollection(bays.values());
    }

    public Optional<BayLocation> getBay(String name) {
        if (name == null || name.isBlank()) {
            return bays.values().stream().findFirst();
        }
        return Optional.ofNullable(bays.get(name.trim().toLowerCase(Locale.ROOT)));
    }

    public boolean isInBay(UUID playerUuid) {
        return playerUuid != null && sessions.containsKey(playerUuid);
    }

    /** Enters a named physical bay if provided and found, otherwise launches a zero-setup Virtual 3D Studio. */
    public boolean enterBay(Player player, String optionalBayName) {
        if (isInBay(player.getUniqueId())) {
            exitBay(player);
            return true;
        }
        BayLocation named = (optionalBayName != null && !optionalBayName.isBlank())
                ? bays.get(optionalBayName.trim().toLowerCase(Locale.ROOT))
                : null;
        if (optionalBayName != null && !optionalBayName.isBlank() && named == null) {
            player.sendMessage(MM.deserialize("<yellow>Bay '<white>" + MessageService.escape(optionalBayName) + "</white>' not found — opening Virtual 3D Studio instead."));
        }
        return openSession(player, named, null);
    }

    /** Launches the Virtual 3D Studio focused directly on the specified vehicle UUID. */
    public boolean enterBayForVehicle(Player player, UUID targetVehicleUuid) {
        if (isInBay(player.getUniqueId())) {
            exitBay(player);
        }
        return openSession(player, null, targetVehicleUuid);
    }

    private boolean openSession(Player player, BayLocation physicalBay, UUID focusVehicleUuid) {
        List<OwnedVehicle> ownedList = new ArrayList<>();
        for (OwnedVehicle ov : vehicleManager.getAllOwnedVehicles()) {
            if (player.getUniqueId().equals(ov.getOwnerUuid()) || (focusVehicleUuid != null && focusVehicleUuid.equals(ov.getVehicleUuid()))) {
                ownedList.add(ov);
            }
        }
        if (ownedList.isEmpty()) {
            player.sendMessage(MM.deserialize("<yellow>You don't own any vehicles yet! Visit <gold>/cv shop</gold> first."));
            return false;
        }

        World world;
        BayLocation bay;
        boolean virtualStudio;
        if (physicalBay != null && Bukkit.getWorld(physicalBay.worldName()) != null) {
            world = Bukkit.getWorld(physicalBay.worldName());
            bay = physicalBay;
            virtualStudio = false;
        } else {
            world = player.getWorld();
            if (world == null) return false;
            int slot = sessions.isEmpty() ? 0 : VIRTUAL_SLOT_COUNTER.incrementAndGet();
            Location origin = player.getLocation();
            VirtualStudioAnchor anchor = computeVirtualStudioAnchor(
                    origin.getX(), origin.getY(), origin.getZ(), world.getMaxHeight(), slot);
            bay = new BayLocation(
                    "virtual_" + player.getUniqueId().toString().substring(0, 6),
                    world.getName(),
                    anchor.carX(), anchor.carY(), anchor.carZ(), anchor.carYaw(),
                    anchor.camX(), anchor.camY(), anchor.camZ(), anchor.camYaw(), anchor.camPitch()
            );
            virtualStudio = true;
        }

        Session s = new Session(player.getUniqueId(), bay, virtualStudio, player.getLocation().clone(), ownedList);
        if (focusVehicleUuid != null) {
            for (int i = 0; i < ownedList.size(); i++) {
                if (focusVehicleUuid.equals(ownedList.get(i).getVehicleUuid())) {
                    s.vehicleIndex = i;
                    break;
                }
            }
        }
        syncCursorFromVehicle(s, ownedList.get(s.vehicleIndex));

        if (virtualStudio) {
            buildVirtualPlatform(s, player, world);
        }

        Location camLoc = new Location(world, bay.camX(), bay.camY(), bay.camZ(), bay.camYaw(), bay.camPitch());
        TextDisplay camMount = world.spawn(camLoc, TextDisplay.class, td -> {
            td.setPersistent(false);
            td.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
            td.setInvulnerable(true);
            td.setSilent(true);
        });
        s.camMountUuid = camMount.getUniqueId();
        hideEntityFromOthers(camMount, player);

        player.setFallDistance(0f);
        player.teleport(camLoc);
        camMount.addPassenger(player);

        spawnPreviewVehicle(s, world, player);
        spawnHudDisplay(s, world, player);
        sessions.put(player.getUniqueId(), s);

        player.playSound(camLoc, Sound.BLOCK_IRON_DOOR_OPEN, 0.7f, 1.15f);
        MessageService.sendOrFallback(messageService, player, "bay-entered", Map.of(),
                "<aqua>🎥 Entered Virtual 3D Garage Bay! <gray>[W/S] Tab · [A/D] Cycle · [SPACE] Apply · [SHIFT] Exit");
        return true;
    }

    public void exitBay(Player player) {
        Session s = sessions.remove(player.getUniqueId());
        if (s == null) return;
        cleanupSessionEntities(s, player);
        player.leaveVehicle();
        player.setFallDistance(0f);
        if (s.returnLocation != null && s.returnLocation.getWorld() != null) {
            player.teleport(s.returnLocation);
        }
        MessageService.sendOrFallback(messageService, player, "bay-exited", Map.of(),
                "<gray>Exited 3D Garage Bay.");
    }

    public void closeAllSessions() {
        for (UUID uid : new ArrayList<>(sessions.keySet())) {
            Player p = Bukkit.getPlayer(uid);
            if (p != null) {
                exitBay(p);
            } else {
                Session s = sessions.remove(uid);
                if (s != null) cleanupSessionEntities(s, null);
            }
        }
    }

    /** Hides all active virtual garage bay entities from a newly joining player. */
    public void hideActiveSessionsFrom(Player joiningPlayer) {
        if (plugin == null || joiningPlayer == null || sessions.isEmpty()) return;
        for (Session s : sessions.values()) {
            if (!s.virtualStudio || s.playerUuid.equals(joiningPlayer.getUniqueId())) continue;
            if (s.camMountUuid != null) {
                Entity cam = Bukkit.getEntity(s.camMountUuid);
                if (cam != null) joiningPlayer.hideEntity(plugin, cam);
            }
            if (s.hudEntityUuid != null) {
                Entity hud = Bukkit.getEntity(s.hudEntityUuid);
                if (hud != null) joiningPlayer.hideEntity(plugin, hud);
            }
            if (s.previewVehicle != null) {
                for (UUID eid : s.previewVehicle.getAllSpawnedEntityUuids()) {
                    Entity ent = Bukkit.getEntity(eid);
                    if (ent != null) joiningPlayer.hideEntity(plugin, ent);
                }
            }
        }
    }

    /** 10Hz turntable & input loop — returns instantly in O(1) when nobody is inside a bay. */
    public void tickBays() {
        if (sessions.isEmpty()) return;
        for (Session s : new ArrayList<>(sessions.values())) {
            Player p = Bukkit.getPlayer(s.playerUuid);
            if (p == null || !p.isOnline()) {
                sessions.remove(s.playerUuid);
                cleanupSessionEntities(s, null);
                continue;
            }
            s.tickCount++;
            Input in = p.getCurrentInput();
            if (in != null && in.isSneak()) {
                exitBay(p);
                continue;
            }

            // Smooth turntable spin
            s.spinYaw = (s.spinYaw + 2.8f) % 360f;
            if (s.previewVehicle != null) {
                Location pl = s.previewVehicle.getLocation();
                pl.setYaw(s.spinYaw);
                s.previewVehicle.setLocation(pl);
                renderer.updateTransforms(s.previewVehicle, 0.1);

                // Live per-player underglow particle preview
                if (headlightManager != null && s.tickCount % 2L == 0L) {
                    String previewSpec = UnderglowPreset.values()[s.underglowIndex].spec();
                    if (previewSpec != null) {
                        headlightManager.renderUnderglowForPlayer(s.previewVehicle, p, previewSpec, s.tickCount * 2L);
                    }
                }
            }

            // Debounced W/S/A/D/SPACE navigation
            if (in != null && s.tickCount >= s.inputCooldownTick) {
                boolean acted = false;
                if (in.isForward()) {
                    s.tab = Math.floorMod(s.tab - 1, TAB_COUNT);
                    acted = true;
                } else if (in.isBackward()) {
                    s.tab = Math.floorMod(s.tab + 1, TAB_COUNT);
                    acted = true;
                } else if (in.isLeft() || in.isRight()) {
                    int delta = in.isRight() ? 1 : -1;
                    handleCycle(s, p, delta);
                    acted = true;
                } else if (in.isJump()) {
                    applySelectionToOwnedVehicle(p, s);
                    acted = true;
                }
                if (acted) {
                    s.inputCooldownTick = s.tickCount + 3L;
                    p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.35f);
                    updateHudText(s, p);
                }
            }
        }
    }

    private void handleCycle(Session s, Player p, int delta) {
        switch (s.tab) {
            case 0 -> { // COLOURS
                s.colorIndex = Math.floorMod(s.colorIndex + delta, COLOR_PRESETS.length);
                s.fxIndex = 0;
                if (s.previewVehicle != null) {
                    renderer.applyPaintColor(s.previewVehicle, COLOR_PRESETS[s.colorIndex]);
                }
            }
            case 1 -> { // VIP FX
                VipFxWrap[] allFx = VipFxWrap.values();
                s.fxIndex = Math.floorMod(s.fxIndex + delta, allFx.length + 1);
                String fxId = s.fxIndex == 0 ? null : allFx[s.fxIndex - 1].id();
                if (s.previewVehicle != null) {
                    renderer.applyVipFx(s.previewVehicle, fxId);
                }
            }
            case 2 -> { // RIMS
                List<RimDesign> rims = getSortedRims();
                if (!rims.isEmpty()) {
                    s.rimIndex = Math.floorMod(s.rimIndex + delta, rims.size());
                    if (s.previewVehicle != null) {
                        renderer.applyRimDesign(s.previewVehicle, rims.get(s.rimIndex).id());
                    }
                }
            }
            case 3 -> { // UNDERGLOW
                UnderglowPreset[] presets = UnderglowPreset.values();
                s.underglowIndex = Math.floorMod(s.underglowIndex + delta, presets.length);
                String spec = presets[s.underglowIndex].spec();
                if (s.previewVehicle != null) {
                    s.previewVehicle.getOwnedVehicle().setUnderglowColor(spec);
                    s.previewVehicle.getOwnedVehicle().setUnderglowEnabled(spec != null);
                }
            }
            case 4 -> { // PLATE STYLE
                LicensePlateStyle[] styles = LicensePlateStyle.values();
                s.plateStyleIndex = Math.floorMod(s.plateStyleIndex + delta, styles.length);
                if (s.previewVehicle != null) {
                    s.previewVehicle.getOwnedVehicle().setPlateStyle(styles[s.plateStyleIndex].id());
                    renderer.applyPlateStyle(s.previewVehicle);
                }
            }
            case 5 -> { // HEADLIGHT TINT
                HeadlightTint[] tints = HeadlightTint.values();
                s.headlightIndex = Math.floorMod(s.headlightIndex + delta, tints.length);
                if (s.previewVehicle != null) {
                    s.previewVehicle.getOwnedVehicle().setHeadlightColor(tints[s.headlightIndex].id());
                    s.previewVehicle.getOwnedVehicle().setLightsEnabled(true);
                    s.previewVehicle.markRenderDirty();
                }
            }
            case 6 -> { // CAR
                s.vehicleIndex = Math.floorMod(s.vehicleIndex + delta, s.garageVehicles.size());
                despawnPreviewVehicle(s);
                syncCursorFromVehicle(s, s.garageVehicles.get(s.vehicleIndex));
                World w = Bukkit.getWorld(s.bay.worldName());
                if (w != null) spawnPreviewVehicle(s, w, p);
            }
            default -> {
            }
        }
    }

    private void applySelectionToOwnedVehicle(Player player, Session s) {
        OwnedVehicle real = s.garageVehicles.get(s.vehicleIndex);
        if (CityPermissions.isTitleLocked(real) && !CityPermissions.isAdmin(player)) {
            player.sendMessage(MM.deserialize("<red>" + CityPermissions.describeTitleLock(real)));
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.8f, 1.0f);
            return;
        }
        FileConfiguration cfg = configSupplier != null ? configSupplier.get() : null;
        switch (s.tab) {
            case 0 -> { // COLOURS
                if (!CityPermissions.canPaintVehicle(player)) {
                    MessageService.sendOrFallback(messageService, player, "artist-required",
                            Map.of(), "<red>🎨 Only players with <gray>cityvehicles.artist</gray> can repaint vehicles.");
                    player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.8f, 1.0f);
                    return;
                }
                int rgb = COLOR_PRESETS[s.colorIndex];
                double cost = (rgb >= 0 && rgb != real.getPaintRgb())
                        ? (cfg != null ? cfg.getDouble("economy.paint-cost", 250.0) : 0.0) : 0.0;
                if (!charge(player, cost, "garage_bay_paint")) return;
                real.setPaintRgb(rgb);
                real.setVipFxId(null);
                vehicleManager.saveOwnedVehicle(real);
                vehicleManager.getActiveVehicle(real.getVehicleUuid()).ifPresent(av -> renderer.applyPaintColor(av, rgb));
                player.sendMessage(MM.deserialize("<green>🎨 Applied <gold>" + COLOR_NAMES[s.colorIndex] + "</gold> paint!"));
            }
            case 1 -> { // VIP FX
                if (s.fxIndex == 0) {
                    real.setVipFxId(null);
                    vehicleManager.saveOwnedVehicle(real);
                    vehicleManager.getActiveVehicle(real.getVehicleUuid()).ifPresent(av -> renderer.applyVipFx(av, null));
                    player.sendMessage(MM.deserialize("<gray>Removed VIP FX wrap."));
                } else {
                    VipFxWrap fx = VipFxWrap.values()[s.fxIndex - 1];
                    if (!CityPermissions.canUseVipFx(player, fx.id())) {
                        MessageService.sendOrFallback(messageService, player, "wrap-research-required",
                                Map.of("wrap", fx.displayName(), "node", CityPermissions.wrapResearchNode(fx.id())),
                                "<red>🔒 You haven't researched <gold>%wrap%</gold> yet! <gray>(Requires <white>%node%</white>)");
                        player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.8f, 1.0f);
                        return;
                    }
                    boolean requireToken = cfg == null || cfg.getBoolean("wraps.require-consumable-item", true);
                    if (requireToken && !CityPermissions.isAdmin(player)
                            && (itemManager == null || !itemManager.consumeWrapToken(player, fx.id()))) {
                        MessageService.sendOrFallback(messageService, player, "wrap-token-required",
                                Map.of("wrap", fx.displayName()),
                                "<red>✨ Wraps are one-time use! Hold a crafted <gold>%wrap%</gold> Wrap Token <gray>(Minetorio)</gray>.");
                        player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.8f, 1.0f);
                        return;
                    }
                    real.setVipFxId(fx.id());
                    vehicleManager.saveOwnedVehicle(real);
                    vehicleManager.getActiveVehicle(real.getVehicleUuid()).ifPresent(av -> renderer.applyVipFx(av, fx.id()));
                    player.sendMessage(MM.deserialize("<green>✨ Equipped <gold>" + fx.displayName() + "</gold> wrap!"));
                }
            }
            case 2 -> { // RIMS
                List<RimDesign> rims = getSortedRims();
                if (rims.isEmpty()) return;
                RimDesign rim = rims.get(Math.floorMod(s.rimIndex, rims.size()));
                double cost = rim.id().equalsIgnoreCase(real.getRimDesignId()) ? 0.0 : rim.price();
                if (!charge(player, cost, "garage_bay_rims")) return;
                real.setRimDesignId(rim.id());
                vehicleManager.saveOwnedVehicle(real);
                vehicleManager.getActiveVehicle(real.getVehicleUuid()).ifPresent(av -> renderer.applyRimDesign(av, rim.id()));
                player.sendMessage(MM.deserialize("<green>⚙ Installed <gold>" + rim.displayName() + "</gold> rims!"));
            }
            case 3 -> { // UNDERGLOW
                UnderglowPreset preset = UnderglowPreset.values()[s.underglowIndex];
                double baseCost = cfg != null ? cfg.getDouble("economy.underglow-cost", 500.0) : 500.0;
                boolean same = (preset.spec() == null && real.getUnderglowColor() == null)
                        || (preset.spec() != null && preset.spec().equalsIgnoreCase(real.getUnderglowColor()));
                double cost = (preset == UnderglowPreset.OFF || same) ? 0.0 : UnderglowPreset.priceFor(preset.spec(), baseCost);
                if (!charge(player, cost, "garage_bay_underglow")) return;
                real.setUnderglowColor(preset.spec());
                real.setUnderglowEnabled(preset.spec() != null);
                vehicleManager.saveOwnedVehicle(real);
                player.sendMessage(MM.deserialize("<green>🌈 Underglow set to <gold>" + preset.displayName() + "</gold>!"));
            }
            case 4 -> { // PLATE STYLE
                LicensePlateStyle style = LicensePlateStyle.values()[s.plateStyleIndex];
                double cost = style.id().equalsIgnoreCase(real.getPlateStyle()) ? 0.0 : style.defaultPrice();
                if (!charge(player, cost, "garage_bay_plate_style")) return;
                real.setPlateStyle(style.id());
                vehicleManager.saveOwnedVehicle(real);
                vehicleManager.getActiveVehicle(real.getVehicleUuid()).ifPresent(renderer::applyPlateStyle);
                player.sendMessage(MM.deserialize("<green>🪪 Plate style set to <gold>" + style.displayName() + "</gold>!"));
            }
            case 5 -> { // HEADLIGHT TINT
                HeadlightTint tint = HeadlightTint.values()[s.headlightIndex];
                double cost = tint.id().equalsIgnoreCase(real.getHeadlightColor()) ? 0.0 : tint.defaultPrice();
                if (!charge(player, cost, "garage_bay_headlight_tint")) return;
                real.setHeadlightColor(tint.id());
                vehicleManager.saveOwnedVehicle(real);
                player.sendMessage(MM.deserialize("<green>💡 Headlight tint set to <gold>" + tint.displayName() + "</gold>!"));
            }
            default -> {
                return;
            }
        }
        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.4f);
    }

    private boolean charge(Player player, double amount, String reason) {
        if (amount <= 0.0 || economyBridge == null || CityPermissions.isAdmin(player)) return true;
        if (!economyBridge.withdraw(player, amount)) {
            player.sendMessage(MM.deserialize("<red>Insufficient funds! Need <gold>" + economyBridge.format(amount) + "</gold>."));
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.8f, 1.0f);
            return false;
        }
        return true;
    }

    private void buildVirtualPlatform(Session s, Player viewer, World world) {
        int cx = (int) Math.floor(s.bay.carX());
        int cy = (int) Math.floor(s.bay.carY()) - 1;
        int cz = (int) Math.floor(s.bay.carZ());
        BlockData center = Material.POLISHED_DEEPSLATE.createBlockData();
        BlockData ring = Material.GRAY_CONCRETE.createBlockData();
        BlockData trim = Material.SMOOTH_QUARTZ.createBlockData();
        BlockData glow = Material.LIGHT.createBlockData();
        if (glow instanceof Levelled lvl) lvl.setLevel(15);

        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                double distSq = dx * dx + dz * dz;
                if (distSq > 18.0) continue;
                Location loc = new Location(world, cx + dx, cy, cz + dz);
                if (!world.isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4)) continue;
                s.virtualBlocks.put(loc, loc.getBlock().getBlockData());
                BlockData visual = distSq <= 9.0 ? center : (distSq <= 13.5 ? trim : ring);
                viewer.sendBlockChange(loc, visual);
            }
        }
        // Overhead virtual studio lighting (never modifies real world)
        for (int[] off : new int[][]{{-2, 3, -2}, {2, 3, -2}, {-2, 3, 2}, {2, 3, 2}}) {
            Location l = new Location(world, cx + off[0], cy + off[1], cz + off[2]);
            if (world.isChunkLoaded(l.getBlockX() >> 4, l.getBlockZ() >> 4)) {
                s.virtualBlocks.put(l, l.getBlock().getBlockData());
                viewer.sendBlockChange(l, glow);
            }
        }
        // Invisible safety barrier directly beneath camera seat
        Location camFloor = new Location(world, (int) Math.floor(s.bay.camX()), (int) Math.floor(s.bay.camY()) - 1, (int) Math.floor(s.bay.camZ()));
        if (world.isChunkLoaded(camFloor.getBlockX() >> 4, camFloor.getBlockZ() >> 4)) {
            s.virtualBlocks.putIfAbsent(camFloor, camFloor.getBlock().getBlockData());
            viewer.sendBlockChange(camFloor, Material.BARRIER.createBlockData());
        }
    }

    private void spawnPreviewVehicle(Session s, World world, Player viewer) {
        OwnedVehicle real = s.garageVehicles.get(s.vehicleIndex);
        VehicleTemplate tpl = vehicleManager.getTemplate(real.getTemplateId()).orElse(null);
        if (tpl == null) return;
        OwnedVehicle copy = new OwnedVehicle(UUID.randomUUID(), tpl.id(), null);
        copy.setPaintRgb(real.getPaintRgb());
        copy.setVipFxId(real.getVipFxId());
        copy.setRimDesignId(real.getRimDesignId());
        copy.setLicensePlate(real.getLicensePlate());
        copy.setPlateStyle(real.getPlateStyle());
        copy.setHeadlightColor(real.getHeadlightColor());
        copy.setUnderglowColor(real.getUnderglowColor());
        copy.setUnderglowEnabled(real.isUnderglowEnabled());
        copy.setLightsEnabled(true);
        Location loc = new Location(world, s.bay.carX(), s.bay.carY(), s.bay.carZ(), s.spinYaw, 0f);
        ActiveVehicle preview = vehicleManager.spawnTransientVehicle(copy, tpl, loc);
        preview.setShowroomDisplay(true);
        s.previewVehicle = preview;
        if (s.virtualStudio && plugin != null) {
            for (UUID eid : preview.getAllSpawnedEntityUuids()) {
                Entity ent = Bukkit.getEntity(eid);
                if (ent != null) hideEntityFromOthers(ent, viewer);
            }
        }
    }

    private void despawnPreviewVehicle(Session s) {
        if (s.previewVehicle != null) {
            vehicleManager.removeTransientVehicle(s.previewVehicle.getVehicleUuid());
            s.previewVehicle = null;
        }
    }

    private void spawnHudDisplay(Session s, World world, Player viewer) {
        Location camLoc = new Location(world, s.bay.camX(), s.bay.camY(), s.bay.camZ(), s.bay.camYaw(), s.bay.camPitch());
        Vector3f forward = new Vector3f(camLoc.getDirection().toVector3f()).normalize();
        Vector3f right = new Vector3f(forward).cross(0, 1, 0).normalize();
        Location hudLoc = camLoc.clone().add(forward.x * 2.6 - right.x * 1.25, forward.y * 2.6 + 0.12, forward.z * 2.6 - right.z * 1.25);
        TextDisplay hud = world.spawn(hudLoc, TextDisplay.class, td -> {
            td.setPersistent(false);
            td.setBillboard(Display.Billboard.CENTER);
            td.setBackgroundColor(Color.fromARGB(190, 14, 16, 26));
            td.setAlignment(TextDisplay.TextAlignment.LEFT);
            td.setLineWidth(220);
            td.setTransformation(new Transformation(new Vector3f(), new Quaternionf(), new Vector3f(0.52f), new Quaternionf()));
        });
        s.hudEntityUuid = hud.getUniqueId();
        hideEntityFromOthers(hud, viewer);
        updateHudText(s, viewer);
    }

    private void hideEntityFromOthers(Entity entity, Player owner) {
        if (plugin == null || entity == null || Bukkit.getServer() == null) return;
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (!other.getUniqueId().equals(owner.getUniqueId())) {
                other.hideEntity(plugin, entity);
            }
        }
    }

    private void updateHudText(Session s, Player player) {
        Entity e = s.hudEntityUuid != null ? Bukkit.getEntity(s.hudEntityUuid) : null;
        if (!(e instanceof TextDisplay td)) return;
        OwnedVehicle ov = s.garageVehicles.get(s.vehicleIndex);
        String name = ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId();

        StringBuilder tabLine = new StringBuilder();
        for (int i = 0; i < TAB_NAMES.length; i++) {
            if (i > 0) tabLine.append(" ");
            if (i == s.tab) tabLine.append("<gold><bold>[").append(TAB_NAMES[i]).append("]</bold></gold>");
            else tabLine.append("<dark_gray>").append(TAB_NAMES[i]).append("</dark_gray>");
        }

        String detail = switch (s.tab) {
            case 0 -> {
                int rgb = COLOR_PRESETS[s.colorIndex];
                String sw = rgb < 0 ? "<white>■" : "<color:" + String.format("#%06X", rgb) + ">███";
                yield "<white>" + COLOR_NAMES[s.colorIndex] + " " + sw + "</white>\n<gray>(" + (s.colorIndex + 1) + "/" + COLOR_PRESETS.length + ")";
            }
            case 1 -> {
                VipFxWrap[] allFx = VipFxWrap.values();
                if (s.fxIndex == 0) {
                    yield "<white>None (Factory/Paint)\n<gray>(0/" + allFx.length + ")";
                }
                VipFxWrap fx = allFx[s.fxIndex - 1];
                boolean unlocked = CityPermissions.canUseVipFx(player, fx.id());
                yield "<color:" + fx.swatchHex() + ">✦ " + fx.displayName() + "</color> "
                        + (unlocked ? "<green>✔" : "<red>🔒")
                        + "\n<gray>(" + s.fxIndex + "/" + allFx.length + ")" + (unlocked ? "" : "\n<red>VIP Wrap Locked");
            }
            case 2 -> {
                List<RimDesign> rims = getSortedRims();
                if (rims.isEmpty()) yield "<gray>No rims available";
                RimDesign rim = rims.get(Math.floorMod(s.rimIndex, rims.size()));
                String priceTag = rim.price() > 0 ? " <gold>$" + (int) rim.price() : " <green>Free";
                yield "<aqua>⚙ " + rim.displayName() + "</aqua>" + priceTag + "\n<gray>(" + (s.rimIndex + 1) + "/" + rims.size() + ")";
            }
            case 3 -> {
                UnderglowPreset preset = UnderglowPreset.values()[s.underglowIndex];
                String priceTag = preset == UnderglowPreset.OFF ? " <green>Free"
                        : " <gold>$" + (int) UnderglowPreset.priceFor(preset.spec(), configSupplier != null ? configSupplier.get().getDouble("economy.underglow-cost", 500.0) : 500.0);
                yield "<light_purple>🌈 " + preset.displayName() + "</light_purple>" + priceTag
                        + "\n<gray>(" + (s.underglowIndex + 1) + "/" + UnderglowPreset.values().length + ")";
            }
            case 4 -> {
                LicensePlateStyle style = LicensePlateStyle.values()[s.plateStyleIndex];
                String priceTag = style.defaultPrice() > 0 ? " <gold>$" + (int) style.defaultPrice() : " <green>Free";
                yield "<yellow>🪪 " + style.displayName() + "</yellow>" + priceTag
                        + "\n<gray>(" + (s.plateStyleIndex + 1) + "/" + LicensePlateStyle.values().length + ")";
            }
            case 5 -> {
                HeadlightTint tint = HeadlightTint.values()[s.headlightIndex];
                String priceTag = tint.defaultPrice() > 0 ? " <gold>$" + (int) tint.defaultPrice() : " <green>Free";
                yield "<color:" + tint.hex() + ">💡 " + tint.displayName() + "</color>" + priceTag
                        + "\n<gray>(" + (s.headlightIndex + 1) + "/" + HeadlightTint.values().length + ")";
            }
            default -> "<aqua>" + name + "</aqua>\n<gray>Vehicle " + (s.vehicleIndex + 1) + "/" + s.garageVehicles.size();
        };

        String title = s.virtualStudio ? "<aqua>VIRTUAL 3D STUDIO</aqua>" : "<aqua>MY GARAGE BAY</aqua>";
        String text = title + "\n"
                + "<gold><bold>" + name.toUpperCase(Locale.ROOT) + "</bold></gold>\n"
                + tabLine + "\n"
                + detail + "\n\n"
                + "<gray><white>[W/S]</white> Tab  <white>[A/D]</white> Cycle\n"
                + "<white>[SPACE]</white> Apply  <white>[SHIFT]</white> Exit";
        td.text(MM.deserialize(text));
    }

    private List<RimDesign> getSortedRims() {
        if (vehicleManager == null) return List.of();
        return vehicleManager.getAllRimDesigns().stream()
                .sorted(Comparator.comparing(RimDesign::id))
                .toList();
    }

    private void syncCursorFromVehicle(Session s, OwnedVehicle ov) {
        s.colorIndex = 0;
        for (int i = 0; i < COLOR_PRESETS.length; i++) {
            if (COLOR_PRESETS[i] == ov.getPaintRgb()) {
                s.colorIndex = i;
                break;
            }
        }
        s.fxIndex = 0;
        if (ov.getVipFxId() != null) {
            VipFxWrap[] allFx = VipFxWrap.values();
            for (int i = 0; i < allFx.length; i++) {
                if (allFx[i].id().equalsIgnoreCase(ov.getVipFxId())) {
                    s.fxIndex = i + 1;
                    break;
                }
            }
        }
        List<RimDesign> rims = getSortedRims();
        s.rimIndex = 0;
        for (int i = 0; i < rims.size(); i++) {
            if (rims.get(i).id().equalsIgnoreCase(ov.getRimDesignId())) {
                s.rimIndex = i;
                break;
            }
        }
        s.underglowIndex = 0;
        if (ov.isUnderglowEnabled() && ov.getUnderglowColor() != null) {
            UnderglowPreset[] presets = UnderglowPreset.values();
            for (int i = 0; i < presets.length; i++) {
                if (presets[i].spec() != null && presets[i].spec().equalsIgnoreCase(ov.getUnderglowColor())) {
                    s.underglowIndex = i;
                    break;
                }
            }
        }
        s.plateStyleIndex = LicensePlateStyle.fromId(ov.getPlateStyle()).ordinal();
        s.headlightIndex = HeadlightTint.fromId(ov.getHeadlightColor()).ordinal();
    }

    private void cleanupSessionEntities(Session s, Player viewer) {
        despawnPreviewVehicle(s);
        if (viewer != null && !s.virtualBlocks.isEmpty()) {
            for (Map.Entry<Location, BlockData> entry : s.virtualBlocks.entrySet()) {
                viewer.sendBlockChange(entry.getKey(), entry.getValue());
            }
        }
        s.virtualBlocks.clear();
        if (s.camMountUuid != null) {
            Entity cam = Bukkit.getEntity(s.camMountUuid);
            if (cam != null) cam.remove();
        }
        if (s.hudEntityUuid != null) {
            Entity hud = Bukkit.getEntity(s.hudEntityUuid);
            if (hud != null) hud.remove();
        }
    }
}
