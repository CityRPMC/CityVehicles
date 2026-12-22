package com.cityvehicles.showroom;

import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VipFxWrap;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.render.VehicleRenderer;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Input;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * 3D Interactive Turntable Garage Showroom (Forza/GTA style):
 * <ul>
 *   <li>Locks the player's camera onto an in-world garage bay while spinning their 3D vehicle.</li>
 *   <li>Displays a floating left-side {@link TextDisplay} HUD ({@code MY GARAGE}, {@code COLOURS} / {@code VIP FX},
 *       swatches, and {@code W/S/A/D/SPACE/SHIFT} controls) with live preview on the 3D model.</li>
 *   <li>Returns immediately in {@code O(1)} (zero CPU) when no players are browsing a bay.</li>
 * </ul>
 */
public class GarageBayManager {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final int[] COLOR_PRESETS = {
            -1, // Factory Original
            0xD32F2F, 0x1976D2, 0x388E3C, 0xFBC02D, 0xF57C00,
            0x8E24AA, 0x00ACC1, 0xEC407A, 0x212121, 0xECEFF1
    };
    private static final String[] COLOR_NAMES = {
            "Factory", "Crimson", "Cobalt", "Racing Green", "Yellow", "Sunset Orange",
            "Purple", "Miami Cyan", "Hot Pink", "Matte Black", "Pearl White"
    };

    public record BayLocation(
            String name,
            String worldName,
            double carX, double carY, double carZ, float carYaw,
            double camX, double camY, double camZ, float camYaw, float camPitch
    ) {}

    private static final class Session {
        final UUID playerUuid;
        final BayLocation bay;
        final Location returnLocation;
        final List<OwnedVehicle> garageVehicles;
        int vehicleIndex;
        int tab; // 0 = COLOURS, 1 = VIP FX, 2 = SWITCH VEHICLE
        int colorIndex;
        int fxIndex; // 0 = NONE, 1..10 = VipFxWrap.values()[idx-1]
        float spinYaw;
        long inputCooldownTick;
        long tickCount;
        UUID camMountUuid;
        UUID hudEntityUuid;
        ActiveVehicle previewVehicle;

        Session(UUID playerUuid, BayLocation bay, Location returnLocation, List<OwnedVehicle> garageVehicles) {
            this.playerUuid = playerUuid;
            this.bay = bay;
            this.returnLocation = returnLocation;
            this.garageVehicles = garageVehicles;
            this.spinYaw = bay.carYaw();
        }
    }

    private final VehicleManager vehicleManager;
    private final VehicleRenderer renderer;
    private final Path baysFile;
    private final Logger logger;

    private final Map<String, BayLocation> bays = new ConcurrentHashMap<>();
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();

    public GarageBayManager(VehicleManager vehicleManager, VehicleRenderer renderer, Path dataFolder, Logger logger) {
        this.vehicleManager = vehicleManager;
        this.renderer = renderer;
        this.baysFile = dataFolder.resolve("bays.yml");
        this.logger = logger;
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

    public boolean enterBay(Player player, String optionalBayName) {
        BayLocation bay = getBay(optionalBayName).orElse(null);
        if (bay == null) {
            player.sendMessage(MM.deserialize("<yellow>No 3D garage bay configured yet. Admins can create one with <white>/cvadmin bay set <name></white>."));
            return false;
        }
        World world = Bukkit.getWorld(bay.worldName());
        if (world == null) return false;

        List<OwnedVehicle> ownedList = new ArrayList<>();
        for (OwnedVehicle ov : vehicleManager.getAllOwnedVehicles()) {
            if (player.getUniqueId().equals(ov.getOwnerUuid())) {
                ownedList.add(ov);
            }
        }
        if (ownedList.isEmpty()) {
            player.sendMessage(MM.deserialize("<yellow>You don't own any vehicles yet! Visit <gold>/cv shop</gold> first."));
            return false;
        }

        if (isInBay(player.getUniqueId())) exitBay(player);

        Session s = new Session(player.getUniqueId(), bay, player.getLocation().clone(), ownedList);
        syncCursorFromVehicle(s, ownedList.getFirst());

        Location camLoc = new Location(world, bay.camX(), bay.camY(), bay.camZ(), bay.camYaw(), bay.camPitch());
        TextDisplay camMount = world.spawn(camLoc, TextDisplay.class, td -> {
            td.setPersistent(false);
            td.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
            td.setInvulnerable(true);
            td.setSilent(true);
        });
        s.camMountUuid = camMount.getUniqueId();
        player.teleport(camLoc);
        camMount.addPassenger(player);

        spawnPreviewVehicle(s, world);
        spawnHudDisplay(s, world);
        sessions.put(player.getUniqueId(), s);
        player.playSound(camLoc, Sound.BLOCK_IRON_DOOR_OPEN, 0.7f, 1.15f);
        return true;
    }

    public void exitBay(Player player) {
        Session s = sessions.remove(player.getUniqueId());
        if (s == null) return;
        cleanupSessionEntities(s);
        player.leaveVehicle();
        if (s.returnLocation != null && s.returnLocation.getWorld() != null) {
            player.teleport(s.returnLocation);
        }
    }

    public void closeAllSessions() {
        for (UUID uid : new ArrayList<>(sessions.keySet())) {
            Player p = Bukkit.getPlayer(uid);
            if (p != null) {
                exitBay(p);
            } else {
                Session s = sessions.remove(uid);
                if (s != null) cleanupSessionEntities(s);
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
                cleanupSessionEntities(s);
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
            }

            // Debounced W/S/A/D/SPACE navigation
            if (in != null && s.tickCount >= s.inputCooldownTick) {
                boolean acted = false;
                if (in.isForward()) {
                    s.tab = (s.tab + 2) % 3;
                    acted = true;
                } else if (in.isBackward()) {
                    s.tab = (s.tab + 1) % 3;
                    acted = true;
                } else if (in.isLeft() || in.isRight()) {
                    int delta = in.isRight() ? 1 : -1;
                    if (s.tab == 0) {
                        s.colorIndex = Math.floorMod(s.colorIndex + delta, COLOR_PRESETS.length);
                        s.fxIndex = 0;
                        if (s.previewVehicle != null) {
                            renderer.applyPaintColor(s.previewVehicle, COLOR_PRESETS[s.colorIndex]);
                        }
                    } else if (s.tab == 1) {
                        VipFxWrap[] allFx = VipFxWrap.values();
                        s.fxIndex = Math.floorMod(s.fxIndex + delta, allFx.length + 1);
                        String fxId = s.fxIndex == 0 ? null : allFx[s.fxIndex - 1].id();
                        if (s.previewVehicle != null) {
                            renderer.applyVipFx(s.previewVehicle, fxId);
                        }
                    } else {
                        s.vehicleIndex = Math.floorMod(s.vehicleIndex + delta, s.garageVehicles.size());
                        despawnPreviewVehicle(s);
                        syncCursorFromVehicle(s, s.garageVehicles.get(s.vehicleIndex));
                        World w = Bukkit.getWorld(s.bay.worldName());
                        if (w != null) spawnPreviewVehicle(s, w);
                    }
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

    private void applySelectionToOwnedVehicle(Player player, Session s) {
        OwnedVehicle real = s.garageVehicles.get(s.vehicleIndex);
        if (s.tab == 1 && s.fxIndex > 0) {
            VipFxWrap fx = VipFxWrap.values()[s.fxIndex - 1];
            if (!CityPermissions.canUseVipFx(player, fx.id())) {
                player.sendMessage(MM.deserialize("<red>🔒 Requires <gray>cityvehicles.vipfx." + fx.id() + "</gray> to equip <gold>" + fx.displayName() + "</gold>."));
                player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.8f, 1.0f);
                return;
            }
            real.setVipFxId(fx.id());
            vehicleManager.saveOwnedVehicle(real);
            vehicleManager.getActiveVehicle(real.getVehicleUuid()).ifPresent(av -> renderer.applyVipFx(av, fx.id()));
            player.sendMessage(MM.deserialize("<green>✨ Equipped <gold>" + fx.displayName() + "</gold> wrap on your vehicle!"));
        } else {
            int rgb = COLOR_PRESETS[s.colorIndex];
            real.setPaintRgb(rgb);
            real.setVipFxId(null);
            vehicleManager.saveOwnedVehicle(real);
            vehicleManager.getActiveVehicle(real.getVehicleUuid()).ifPresent(av -> renderer.applyPaintColor(av, rgb));
            player.sendMessage(MM.deserialize("<green>🎨 Applied <gold>" + COLOR_NAMES[s.colorIndex] + "</gold> paint to your vehicle!"));
        }
        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.4f);
    }

    private void spawnPreviewVehicle(Session s, World world) {
        OwnedVehicle real = s.garageVehicles.get(s.vehicleIndex);
        VehicleTemplate tpl = vehicleManager.getTemplate(real.getTemplateId()).orElse(null);
        if (tpl == null) return;
        OwnedVehicle copy = new OwnedVehicle(UUID.randomUUID(), tpl.id(), null);
        copy.setPaintRgb(real.getPaintRgb());
        copy.setVipFxId(real.getVipFxId());
        copy.setRimDesignId(real.getRimDesignId());
        Location loc = new Location(world, s.bay.carX(), s.bay.carY(), s.bay.carZ(), s.spinYaw, 0f);
        ActiveVehicle preview = vehicleManager.spawnTransientVehicle(copy, tpl, loc);
        preview.setShowroomDisplay(true);
        s.previewVehicle = preview;
    }

    private void despawnPreviewVehicle(Session s) {
        if (s.previewVehicle != null) {
            vehicleManager.removeTransientVehicle(s.previewVehicle.getVehicleUuid());
            s.previewVehicle = null;
        }
    }

    private void spawnHudDisplay(Session s, World world) {
        Location camLoc = new Location(world, s.bay.camX(), s.bay.camY(), s.bay.camZ(), s.bay.camYaw(), s.bay.camPitch());
        Vector3f forward = new Vector3f(camLoc.getDirection().toVector3f()).normalize();
        Vector3f right = new Vector3f(forward).cross(0, 1, 0).normalize();
        Location hudLoc = camLoc.clone().add(forward.x * 2.6 - right.x * 1.15, forward.y * 2.6 + 0.12, forward.z * 2.6 - right.z * 1.15);
        TextDisplay hud = world.spawn(hudLoc, TextDisplay.class, td -> {
            td.setPersistent(false);
            td.setBillboard(Display.Billboard.CENTER);
            td.setBackgroundColor(Color.fromARGB(185, 14, 16, 26));
            td.setAlignment(TextDisplay.TextAlignment.LEFT);
            td.setLineWidth(200);
            td.setTransformation(new Transformation(new Vector3f(), new Quaternionf(), new Vector3f(0.55f), new Quaternionf()));
        });
        s.hudEntityUuid = hud.getUniqueId();
        Player p = Bukkit.getPlayer(s.playerUuid);
        if (p != null) updateHudText(s, p);
    }

    private void updateHudText(Session s, Player player) {
        Entity e = s.hudEntityUuid != null ? Bukkit.getEntity(s.hudEntityUuid) : null;
        if (!(e instanceof TextDisplay td)) return;
        OwnedVehicle ov = s.garageVehicles.get(s.vehicleIndex);
        String name = ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId();
        VipFxWrap[] allFx = VipFxWrap.values();

        String tabColors = s.tab == 0 ? "<gold><bold>[COLOURS]</bold></gold>" : "<gray>COLOURS</gray>";
        String tabFx = s.tab == 1 ? "<gold><bold>[VIP FX]</bold></gold>" : "<gray>VIP FX</gray>";
        String tabCar = s.tab == 2 ? "<gold><bold>[CAR]</bold></gold>" : "<gray>CAR</gray>";

        String detail;
        if (s.tab == 0) {
            int rgb = COLOR_PRESETS[s.colorIndex];
            String sw = rgb < 0 ? "<white>■" : "<color:" + String.format("#%06X", rgb) + ">███";
            detail = "<white>" + COLOR_NAMES[s.colorIndex] + " " + sw + "</white>\n<gray>(" + (s.colorIndex + 1) + "/" + COLOR_PRESETS.length + ")";
        } else if (s.tab == 1) {
            if (s.fxIndex == 0) {
                detail = "<white>None (Factory/Paint)\n<gray>(0/" + allFx.length + ")";
            } else {
                VipFxWrap fx = allFx[s.fxIndex - 1];
                boolean unlocked = CityPermissions.canUseVipFx(player, fx.id());
                detail = "<color:" + fx.swatchHex() + ">✦ " + fx.displayName() + "</color> "
                        + (unlocked ? "<green>✔" : "<red>🔒")
                        + "\n<gray>(" + s.fxIndex + "/" + allFx.length + ")"
                        + (unlocked ? "" : "\n<red>VIP Wrap Locked");
            }
        } else {
            detail = "<aqua>" + name + "</aqua>\n<gray>Vehicle " + (s.vehicleIndex + 1) + "/" + s.garageVehicles.size();
        }

        String text = "<aqua>MY GARAGE</aqua>\n"
                + "<gold><bold>" + name.toUpperCase(Locale.ROOT) + "</bold></gold>\n"
                + tabColors + "  " + tabFx + "  " + tabCar + "\n"
                + detail + "\n\n"
                + "<gray><white>[W/S]</white> Tab  <white>[A/D]</white> Cycle\n"
                + "<white>[SPACE]</white> Apply  <white>[SHIFT]</white> Exit";
        td.text(MM.deserialize(text));
    }

    private static void syncCursorFromVehicle(Session s, OwnedVehicle ov) {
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
    }

    private void cleanupSessionEntities(Session s) {
        despawnPreviewVehicle(s);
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
