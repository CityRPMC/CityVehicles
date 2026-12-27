package com.cityvehicles.render;

import com.cityvehicles.integration.BridgeLogger;
import com.cityvehicles.integration.FloodgateBridge;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.BoneRole;
import com.cityvehicles.model.LicensePlateStyle;
import com.cityvehicles.model.RimDesign;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VipFxWrap;
import com.cityvehicles.model.VisualSpec;
import io.papermc.paper.entity.TeleportFlag;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.inventory.meta.components.CustomModelDataComponent;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * High-performance 3D vehicle renderer supporting both:
 * <ul>
 *   <li>Pack-backed {@link ItemDisplay} rigs (Nexo / VehiclesPlus skins, steerable & spinning 3D wheel rims,
 *       helicopter rotors, and tank turrets riding a single carrier entity).</li>
 *   <li>ModelEngine ({@code MEG}) {@code .bbmodel} skeletal blueprints via {@link ModelEngineBridge}.</li>
 * </ul>
 * All spawned entities are marked {@code setPersistent(false)} so chunk unloads never orphan ghost entities.
 */
public class VehicleRenderer {

    private final int interpolationTicks;
    private final int teleportDurationTicks;
    private final float viewRange;
    private float detailViewRange;
    private boolean sleepStationaryVehicles = true;
    private boolean enableLicensePlateDisplay = true;
    private final ModelEngineBridge modelEngine;
    private volatile Function<String, RimDesign> rimLookup = id -> null;
    private volatile Plugin plugin;
    private com.cityvehicles.ops.PerformanceMonitor performanceMonitor;

    // Defaults kept only for third-party non-native custom .hjson parts
    private static final float LEGACY_SKIN_HEIGHT = 1.6875f;
    private static final float LEGACY_SKIN_SCALE = 0.625f;
    private static final float LEGACY_SEAT_HEIGHT = 1.975f;

    public VehicleRenderer(int interpolationTicks, int teleportDurationTicks, int viewDistanceBlocks, Logger logger) {
        this(interpolationTicks, teleportDurationTicks, viewDistanceBlocks, logger, true);
    }

    public VehicleRenderer(int interpolationTicks, int teleportDurationTicks, int viewDistanceBlocks, Logger logger, boolean modelEngineEnabled) {
        this.interpolationTicks = Math.max(1, interpolationTicks);
        this.teleportDurationTicks = Math.max(1, teleportDurationTicks);
        this.viewRange = Math.max(0.5f, viewDistanceBlocks / 64.0f);
        this.detailViewRange = Math.max(0.35f, Math.min(this.viewRange, viewDistanceBlocks * 0.5f / 64.0f));
        this.modelEngine = modelEngineEnabled ? createModelEngineBridge(logger, viewDistanceBlocks) : null;
    }

    public void setPerformanceOptions(int detailViewDistanceBlocks, boolean sleepStationaryVehicles) {
        this.detailViewRange = Math.max(0.25f, Math.min(this.viewRange, detailViewDistanceBlocks / 64.0f));
        this.sleepStationaryVehicles = sleepStationaryVehicles;
    }

    public void setEnableLicensePlateDisplay(boolean enableLicensePlateDisplay) {
        this.enableLicensePlateDisplay = enableLicensePlateDisplay;
    }

    public void setPlugin(Plugin plugin) {
        this.plugin = plugin;
    }

    public void setPerformanceMonitor(com.cityvehicles.ops.PerformanceMonitor performanceMonitor) {
        this.performanceMonitor = performanceMonitor;
    }

    private static ModelEngineBridge createModelEngineBridge(Logger logger, int renderRadius) {
        if (Bukkit.getServer() == null || !Bukkit.getPluginManager().isPluginEnabled("ModelEngine")) {
            return null;
        }
        try {
            ModelEngineBridge bridge = new ModelEngineBridge(logger, renderRadius);
            logger.info("ModelEngine detected: MEG .bbmodel vehicle blueprints enabled.");
            return bridge;
        } catch (Throwable t) {
            BridgeLogger.logFailureOnce("ModelEngine", "init", t);
            return null;
        }
    }

    public boolean isModelEngineAvailable() {
        return modelEngine != null;
    }

    public void setRimLookup(Function<String, RimDesign> rimLookup) {
        this.rimLookup = rimLookup != null ? rimLookup : (id -> null);
    }

    /**
     * Spawns all transient Display, Seat, and multi-segment Interaction hitbox entities for an {@link ActiveVehicle}.
     */
    public void spawnRenderEntities(ActiveVehicle vehicle) {
        Location baseLoc = vehicle.getLocation();
        World world = baseLoc.getWorld();
        if (world == null) return;

        VehicleTemplate template = vehicle.getTemplate();
        float hbWidth = (float) Math.max(1.1, template.stats().hitboxWidth());
        float hbHeight = (float) Math.max(1.3, template.stats().hitboxHeight());
        double hbLength = Math.max(1.4, template.stats().hitboxLength());

        // 1. Spawn primary & multi-segment Interaction hitboxes along vehicle length
        Interaction rootInteraction = world.spawn(baseLoc, Interaction.class, inter -> {
            inter.setPersistent(false);
            inter.setInteractionWidth(hbWidth);
            inter.setInteractionHeight(hbHeight);
            inter.setResponsive(true);
        });
        vehicle.setRootInteractionUuid(rootInteraction.getUniqueId());
        vehicle.setCachedRootInteraction(rootInteraction);

        int extraSegments = computeExtraBodyHitboxCount(hbLength, hbWidth);
        for (int i = 0; i < extraSegments; i++) {
            Interaction seg = world.spawn(baseLoc, Interaction.class, inter -> {
                inter.setPersistent(false);
                inter.setInteractionWidth(hbWidth * 0.92f);
                inter.setInteractionHeight(hbHeight);
                inter.setResponsive(true);
            });
            vehicle.getBodyHitboxUuids().add(seg.getUniqueId());
            vehicle.getCachedBodyHitboxes().put(seg.getUniqueId(), seg);
        }

        // 2. Spawn distinct front hood & rear trunk zone hitboxes outside main door area
        float zoneWidth = Math.min(1.15f, hbWidth * 0.65f);
        spawnZoneHitbox(vehicle, "hood", zoneWidth, 0.85f);
        if (template.hasTrunk()) {
            spawnZoneHitbox(vehicle, "trunk", zoneWidth, 0.85f);
        }

        // 3. Spawn visual model first so MEG bone locations exist if seats reference megBoneName
        boolean visualSpawned = switch (template.visual()) {
            case VisualSpec.ItemParts parts -> spawnItemParts(vehicle, parts);
            case VisualSpec.ModelEngine me -> modelEngine != null && modelEngine.spawn(vehicle, me);
            case null -> false;
        };
        if (!visualSpawned) {
            VisualSpec.ItemParts fallback = new VisualSpec.ItemParts(List.of(
                    new VisualSpec.ItemPart("fallback_0", BoneRole.CHASSIS, Material.MINECART, null, null, 0f, -1.1f, 0f, 0f)
            ));
            spawnItemParts(vehicle, fallback);
        }

        // 4. Seats are spawned lazily inside ensureSeatMount() when a player actually boards (zero entities on parked cars!)

        // 5. Optional in-world rear bumper TextDisplay license plate (road vehicles only — no floating plates on boats/aircraft)
        VehicleCategory cat = template.category();
        boolean roadVehicle = cat == VehicleCategory.CAR || cat == VehicleCategory.BIKE
                || cat == VehicleCategory.TANK || cat == VehicleCategory.DRILL || cat == VehicleCategory.FORKLIFT;
        if (enableLicensePlateDisplay && roadVehicle && !vehicle.isAmbientTraffic()) {
            String plateText = vehicle.getOwnedVehicle().getLicensePlate();
            if (plateText != null && !plateText.isBlank()) {
                LicensePlateStyle style = LicensePlateStyle.fromId(vehicle.getOwnedVehicle().getPlateStyle());
                Location plateLoc = computePlateLocation(vehicle, baseLoc);
                TextDisplay plateDisplay = world.spawn(plateLoc, TextDisplay.class, disp -> {
                    disp.setPersistent(false);
                    disp.text(style.formatPlateComponent(plateText));
                    disp.setBillboard(Display.Billboard.FIXED);
                    disp.setBackgroundColor(style.argbColor());
                    disp.setShadowed(true);
                    disp.setSeeThrough(false);
                    disp.setDisplayWidth(1.4f);
                    disp.setDisplayHeight(0.7f);
                    disp.setViewRange(Math.min(0.32f, viewRange));
                    disp.setTeleportDuration(teleportDurationTicks);
                    disp.setTransformation(new Transformation(
                            new Vector3f(0f, 0f, 0f),
                            new Quaternionf(),
                            new Vector3f(0.42f, 0.42f, 0.42f),
                            new Quaternionf()
                    ));
                    disp.setInvulnerable(true);
                    disp.setSilent(true);
                });
                vehicle.setPlateDisplayUuid(plateDisplay.getUniqueId());
                vehicle.setCachedPlateDisplay(plateDisplay);
            }
        }

        positionHitboxes(vehicle, baseLoc);
        positionAttachedDisplays(vehicle, baseLoc);
        if (vehicle.getOwnedVehicle().isWheelClamped()) {
            syncClampBadge(vehicle, true);
        }
        vehicle.snapshotRenderedState(baseLoc);
    }

    private Location computeClampBadgeLocation(ActiveVehicle vehicle, Location loc) {
        double h = Math.max(1.2, vehicle.getTemplate().stats().hitboxHeight());
        return loc.clone().add(0.0, h + 0.55, 0.0);
    }

    /** Shows or hides the floating {@code CLAMPED} indicator above a wheel-clamped vehicle. */
    public void syncClampBadge(ActiveVehicle vehicle, boolean showBadge) {
        if (vehicle == null) return;
        boolean shouldShow = showBadge && vehicle.getOwnedVehicle().isWheelClamped();
        Entity existing = resolveEntity(vehicle.getClampDisplayUuid(), vehicle.getCachedClampDisplay());
        if (!shouldShow) {
            if (existing != null) existing.remove();
            vehicle.setClampDisplayUuid(null);
            vehicle.setCachedClampDisplay(null);
            return;
        }
        Location loc = vehicle.getLocation();
        if (loc == null || loc.getWorld() == null) return;
        Location badgeLoc = computeClampBadgeLocation(vehicle, loc);
        if (existing instanceof TextDisplay td && td.isValid()) {
            vehicle.setCachedClampDisplay(td);
            teleportIfMoved(td, badgeLoc);
            return;
        }
        TextDisplay badge = loc.getWorld().spawn(badgeLoc, TextDisplay.class, disp -> {
            disp.setPersistent(false);
            disp.text(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage()
                    .deserialize("<red><bold>🔒 CLAMPED</bold></red>\n<yellow>Police Wheel Boot · Authorized Tow Only</yellow>"));
            disp.setBillboard(Display.Billboard.CENTER);
            disp.setBackgroundColor(Color.fromARGB(200, 48, 12, 12));
            disp.setShadowed(true);
            disp.setSeeThrough(false);
            disp.setDisplayWidth(2.4f);
            disp.setDisplayHeight(1.2f);
            disp.setViewRange(Math.min(0.35f, viewRange));
            disp.setTeleportDuration(teleportDurationTicks);
            disp.setTransformation(new Transformation(
                    new Vector3f(0f, 0f, 0f),
                    new Quaternionf(),
                    new Vector3f(0.55f, 0.55f, 0.55f),
                    new Quaternionf()
            ));
            disp.setInvulnerable(true);
            disp.setSilent(true);
        });
        vehicle.setClampDisplayUuid(badge.getUniqueId());
        vehicle.setCachedClampDisplay(badge);
    }

    private Location computePlateLocation(ActiveVehicle vehicle, Location loc) {
        double hbLen = Math.max(1.4, vehicle.getTemplate().stats().hitboxLength());
        Location plateLoc = computeWorldOffset(
                loc, 0.0, 0.56, -hbLen * 0.49 - 0.06,
                vehicle.getBodyPitchDeg(), vehicle.getBodyRollDeg()
        );
        plateLoc.setYaw(loc.getYaw() + 180f);
        plateLoc.setPitch(0f);
        return plateLoc;
    }

    public void updateLicensePlateText(ActiveVehicle vehicle) {
        if (vehicle == null) return;
        Entity ent = resolveEntity(vehicle.getPlateDisplayUuid(), vehicle.getCachedPlateDisplay());
        if (ent instanceof TextDisplay td) {
            vehicle.setCachedPlateDisplay(td);
            String plateText = vehicle.getOwnedVehicle().getLicensePlate();
            LicensePlateStyle style = LicensePlateStyle.fromId(vehicle.getOwnedVehicle().getPlateStyle());
            td.setBackgroundColor(style.argbColor());
            td.text(style.formatPlateComponent(plateText));
        }
    }

    public void applyPlateStyle(ActiveVehicle vehicle) {
        updateLicensePlateText(vehicle);
        if (vehicle != null) {
            vehicle.markRenderDirty();
        }
    }

    private static int computeExtraBodyHitboxCount(double length, double width) {
        if (length <= width * 1.35) {
            return 0;
        }
        int totalSegments = Math.min(5, Math.max(2, (int) Math.ceil(length / Math.max(1.2, width * 0.9))));
        // Always use an even number of outer segments (2 or 4) symmetric around the center rootInteraction
        return (totalSegments % 2 == 0) ? totalSegments : totalSegments - 1;
    }

    private Location resolveSeatLocation(ActiveVehicle vehicle, Location baseLoc, SeatSpec seat) {
        if (modelEngine != null && (seat.megBoneName() != null || vehicle.getTemplate().visual() instanceof VisualSpec.ModelEngine)) {
            Location boneLoc = modelEngine.getSeatBoneWorldLocation(vehicle, seat);
            if (boneLoc != null) {
                boneLoc.setYaw(baseLoc.getYaw() + seat.yawOffset());
                return boneLoc;
            }
        }
        double seatY = vehicle.getTemplate().isNativeRig()
                ? seat.yOffset()
                : seat.yOffset() + LEGACY_SEAT_HEIGHT;
        Location seatLoc = computeWorldOffset(
                baseLoc,
                seat.xOffset(),
                seatY,
                seat.zOffset(),
                vehicle.getBodyPitchDeg(),
                vehicle.getBodyRollDeg()
        );
        seatLoc.setYaw(baseLoc.getYaw() + seat.yawOffset());
        return seatLoc;
    }

    private void positionHitboxes(ActiveVehicle vehicle, Location loc) {
        VehicleTemplate template = vehicle.getTemplate();
        double halfLen = Math.max(0.7, template.stats().hitboxLength() * 0.5);
        double halfWid = Math.max(0.55, template.stats().hitboxWidth() * 0.5);

        Entity root = resolveEntity(vehicle.getRootInteractionUuid(), vehicle.getCachedRootInteraction());
        if (root != null) {
            vehicle.setCachedRootInteraction(root);
            teleportIfMoved(root, loc);
        }

        List<UUID> segments = vehicle.getBodyHitboxUuids();
        if (!segments.isEmpty()) {
            double maxOffset = Math.max(0.5, halfLen - halfWid * 0.45);
            int pairs = segments.size() / 2;
            int idx = 0;
            for (int p = 1; p <= pairs; p++) {
                double frac = (double) p / pairs;
                double zOff = maxOffset * frac;
                if (idx < segments.size()) {
                    UUID segId = segments.get(idx++);
                    Entity seg = resolveEntity(segId, vehicle.getCachedBodyHitboxes().get(segId));
                    if (seg != null) {
                        vehicle.getCachedBodyHitboxes().put(segId, seg);
                        teleportIfMoved(seg, computeWorldOffset(loc, 0, 0, zOff));
                    }
                }
                if (idx < segments.size()) {
                    UUID segId = segments.get(idx++);
                    Entity seg = resolveEntity(segId, vehicle.getCachedBodyHitboxes().get(segId));
                    if (seg != null) {
                        vehicle.getCachedBodyHitboxes().put(segId, seg);
                        teleportIfMoved(seg, computeWorldOffset(loc, 0, 0, -zOff));
                    }
                }
            }
        }

        double zoneZ = halfLen + 0.15;
        UUID hoodId = vehicle.getZoneHitboxUuids().get("hood");
        if (hoodId != null) {
            Entity hood = resolveEntity(hoodId, vehicle.getCachedZoneHitboxes().get("hood"));
            if (hood != null) {
                vehicle.getCachedZoneHitboxes().put("hood", hood);
                teleportIfMoved(hood, computeWorldOffset(loc, 0, 0.35, zoneZ));
            }
        }
        UUID trunkId = vehicle.getZoneHitboxUuids().get("trunk");
        if (trunkId != null) {
            Entity trunk = resolveEntity(trunkId, vehicle.getCachedZoneHitboxes().get("trunk"));
            if (trunk != null) {
                vehicle.getCachedZoneHitboxes().put("trunk", trunk);
                teleportIfMoved(trunk, computeWorldOffset(loc, 0, 0.35, -zoneZ));
            }
        }
    }

    /** Moves attached visible displays (license plate, clamp badge) every tick so they never jump. */
    private void positionAttachedDisplays(ActiveVehicle vehicle, Location loc) {
        UUID plateId = vehicle.getPlateDisplayUuid();
        if (plateId != null) {
            Entity plate = resolveEntity(plateId, vehicle.getCachedPlateDisplay());
            if (plate != null) {
                vehicle.setCachedPlateDisplay(plate);
                teleportIfMoved(plate, computePlateLocation(vehicle, loc));
            }
        }
        UUID clampId = vehicle.getClampDisplayUuid();
        if (clampId != null) {
            Entity clamp = resolveEntity(clampId, vehicle.getCachedClampDisplay());
            if (clamp != null) {
                vehicle.setCachedClampDisplay(clamp);
                teleportIfMoved(clamp, computeClampBadgeLocation(vehicle, loc));
            }
        }
    }

    /**
     * Spawns one invisible carrier display at the vehicle origin and one {@link ItemDisplay} per pack part riding it.
     */
    private boolean spawnItemParts(ActiveVehicle vehicle, VisualSpec.ItemParts spec) {
        if (spec.parts().isEmpty()) return false;
        Location baseLoc = vehicle.getLocation();
        World world = baseLoc.getWorld();
        if (world == null) return false;

        Location origin = baseLoc.clone();
        origin.setYaw(0f);
        origin.setPitch(0f);
        double hbWidth = Math.max(1.1, vehicle.getTemplate().stats().hitboxWidth());
        double hbLength = Math.max(1.4, vehicle.getTemplate().stats().hitboxLength());
        double hbHeight = Math.max(1.3, vehicle.getTemplate().stats().hitboxHeight());
        float[] bodyBounds = computePartDisplayBounds(BoneRole.CHASSIS, hbWidth, hbLength, hbHeight);

        ItemDisplay carrier = world.spawn(origin, ItemDisplay.class, disp -> {
            disp.setPersistent(false);
            disp.setTeleportDuration(teleportDurationTicks);
            disp.setDisplayWidth(bodyBounds[0]);
            disp.setDisplayHeight(bodyBounds[1]);
            disp.setViewRange(viewRange);
            disp.setShadowRadius(0f);
            disp.setShadowStrength(0f);
        });
        vehicle.setModelCarrierUuid(carrier.getUniqueId());
        vehicle.setCachedModelCarrier(carrier);

        Quaternionf orientation = vehicleOrientation(vehicle, baseLoc);
        RimDesign activeRim = rimLookup.apply(vehicle.getOwnedVehicle().getRimDesignId());
        int paintRgb = vehicle.getOwnedVehicle().getPaintRgb();
        String vipFxId = vehicle.getOwnedVehicle().getVipFxId();
        boolean emissiveFx = VipFxWrap.fromId(vipFxId).map(VipFxWrap::emissive).orElse(false);

        for (VisualSpec.ItemPart part : spec.parts()) {
            ItemStack stack = createPartItem(part, paintRgb, vipFxId, activeRim);
            Transformation initial = computePartTransformation(vehicle, part, orientation);
            ItemDisplay.ItemDisplayTransform displayTransform = part.nativeTransform()
                    ? ItemDisplay.ItemDisplayTransform.NONE
                    : ItemDisplay.ItemDisplayTransform.HEAD;
            float partViewRange = isDetailSubPart(part.role()) ? detailViewRange : viewRange;
            float[] partBounds = computePartDisplayBounds(part.role(), hbWidth, hbLength, hbHeight);
            boolean glowPart = emissiveFx && part.paintable();
            ItemDisplay display = world.spawn(origin, ItemDisplay.class, disp -> {
                disp.setPersistent(false);
                disp.setItemStack(stack);
                disp.setItemDisplayTransform(displayTransform);
                disp.setDisplayWidth(partBounds[0]);
                disp.setDisplayHeight(partBounds[1]);
                disp.setViewRange(partViewRange);
                disp.setShadowRadius(0f);
                disp.setShadowStrength(0f);
                if (glowPart) {
                    disp.setBrightness(new Display.Brightness(15, 15));
                }
                disp.setInterpolationDuration(0);
                disp.setTransformation(initial);
            });
            carrier.addPassenger(display);
            vehicle.getPartDisplayUuids().put(part.id(), display.getUniqueId());
            vehicle.getCachedPartDisplays().put(part.id(), display);
            vehicle.getLastPartTransformations().put(part.id(), initial);
        }

        // Single Bedrock-safe fallback ItemDisplay — only spawn when Floodgate is installed (saves 1 entity/car on Java-only servers)
        if (FloodgateBridge.isAvailable()) {
            Material fallbackMat = vehicle.getTemplate().category() == VehicleCategory.BOAT
                    ? Material.OAK_BOAT
                    : Material.MINECART;
            Transformation fallbackTx = new Transformation(
                    new Vector3f(0f, 0.55f, 0f),
                    new Quaternionf(orientation),
                    new Vector3f(1.65f, 1.65f, 1.65f),
                    new Quaternionf()
            );
            ItemDisplay bedrockFallback = world.spawn(origin, ItemDisplay.class, disp -> {
                disp.setPersistent(false);
                disp.setItemStack(new ItemStack(fallbackMat));
                disp.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
                disp.setDisplayWidth(2.6f);
                disp.setDisplayHeight(2.2f);
                disp.setViewRange(viewRange);
                disp.setShadowRadius(0f);
                disp.setShadowStrength(0f);
                disp.setInterpolationDuration(0);
                disp.setTransformation(fallbackTx);
            });
            carrier.addPassenger(bedrockFallback);
            vehicle.setBedrockFallbackUuid(bedrockFallback.getUniqueId());
            vehicle.setCachedBedrockFallback(bedrockFallback);
            vehicle.setLastBedrockFallbackTransform(fallbackTx);
            syncBedrockVisibility(vehicle);
        }
        return true;
    }

    /** Hides Bedrock fallback from Java clients and swaps multi-part displays to fallback for Floodgate clients. */
    public void syncBedrockVisibility(ActiveVehicle vehicle) {
        if (plugin == null || vehicle == null || Bukkit.getServer() == null) return;
        for (Player online : Bukkit.getOnlinePlayers()) {
            applyBedrockVisibility(online, vehicle);
        }
    }

    public void syncBedrockVisibilityForPlayer(Player player, Collection<ActiveVehicle> activeVehicles) {
        if (plugin == null || player == null || activeVehicles == null) return;
        for (ActiveVehicle vehicle : activeVehicles) {
            applyBedrockVisibility(player, vehicle);
        }
    }

    private void applyBedrockVisibility(Player player, ActiveVehicle vehicle) {
        Entity fallback = resolveEntity(vehicle.getBedrockFallbackUuid(), vehicle.getCachedBedrockFallback());
        if (fallback == null) return;
        vehicle.setCachedBedrockFallback(fallback);
        boolean isBedrock = FloodgateBridge.isBedrockPlayer(player.getUniqueId());
        if (isBedrock) {
            player.showEntity(plugin, fallback);
            for (var entry : vehicle.getPartDisplayUuids().entrySet()) {
                Entity part = resolveEntity(entry.getValue(), vehicle.getCachedPartDisplays().get(entry.getKey()));
                if (part != null) {
                    vehicle.getCachedPartDisplays().put(entry.getKey(), part);
                    player.hideEntity(plugin, part);
                }
            }
        } else {
            player.hideEntity(plugin, fallback);
        }
    }

    /**
     * Computes positive, non-zero Minecraft {@code Display} frustum culling bounds {@code [width, height]}
     * so clients skip rendering off-screen vehicles completely.
     */
    public static float[] computePartDisplayBounds(BoneRole role, double hbWidth, double hbLength, double hbHeight) {
        if (role != null && isDetailSubPart(role)) {
            return new float[]{1.6f, 1.6f};
        }
        float width = (float) Math.max(1.5, Math.max(hbWidth, hbLength) + 0.8);
        float height = (float) Math.max(1.5, hbHeight + 0.6);
        return new float[]{width, height};
    }

    /** Lazily spawns an invisible {@link TextDisplay} seat mount only when a player boards that seat. */
    public Entity ensureSeatMount(ActiveVehicle vehicle, SeatSpec seat) {
        if (vehicle == null || seat == null) return null;
        UUID existingId = vehicle.getSeatMountUuids().get(seat.index());
        Entity existing = resolveEntity(existingId, vehicle.getCachedSeatMounts().get(seat.index()));
        if (existing != null && existing.isValid()) {
            vehicle.getCachedSeatMounts().put(seat.index(), existing);
            return existing;
        }
        Location baseLoc = vehicle.getLocation();
        World world = baseLoc != null ? baseLoc.getWorld() : null;
        if (world == null) return null;
        Location seatLoc = resolveSeatLocation(vehicle, baseLoc, seat);
        TextDisplay seatMount = world.spawn(seatLoc, TextDisplay.class, disp -> {
            disp.setPersistent(false);
            disp.text(Component.empty());
            disp.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
            disp.setDisplayWidth(0.5f);
            disp.setDisplayHeight(0.5f);
            disp.setViewRange(0.25f);
            disp.setTeleportDuration(teleportDurationTicks);
            disp.setInvulnerable(true);
            disp.setSilent(true);
        });
        vehicle.getSeatMountUuids().put(seat.index(), seatMount.getUniqueId());
        vehicle.getCachedSeatMounts().put(seat.index(), seatMount);
        return seatMount;
    }

    /** Removes a lazily-spawned seat mount when its passenger exits, returning its removed UUID if any. */
    public UUID removeSeatMount(ActiveVehicle vehicle, int seatIndex) {
        if (vehicle == null) return null;
        UUID removedId = vehicle.getSeatMountUuids().remove(seatIndex);
        Entity cached = vehicle.getCachedSeatMounts().remove(seatIndex);
        if (cached != null && cached.isValid()) {
            cached.remove();
        } else if (removedId != null && Bukkit.getServer() != null) {
            Entity ent = Bukkit.getEntity(removedId);
            if (ent != null) ent.remove();
        }
        return removedId;
    }

    public static boolean isDetailSubPart(BoneRole role) {
        return switch (role) {
            case STEERING_WHEEL, FRONT_WHEEL, REAR_WHEEL, SIREN_RED, SIREN_BLUE, SIREN_LIGHT,
                 THROTTLE_LEVER, ROOF_SIGN, HEADLIGHT, BRAKELIGHT -> true;
            default -> false;
        };
    }

    public static ItemStack createPartItem(VisualSpec.ItemPart part, int paintRgb, String vipFxId, RimDesign activeRim) {
        boolean isWheel = part.role() == BoneRole.FRONT_WHEEL || part.role() == BoneRole.REAR_WHEEL;
        Material mat = part.material();
        Integer cmd = part.customModelData();
        NamespacedKey itemModel = part.itemModel();
        int effectiveRgb = part.paintable() ? paintRgb : -1;

        if (isWheel && activeRim != null && !"default".equalsIgnoreCase(activeRim.id())) {
            if (part.nativeTransform()) {
                if (activeRim.itemModel() != null) {
                    itemModel = activeRim.itemModel();
                    effectiveRgb = activeRim.defaultRgb();
                } else if (part.tintableItemModel() != null && activeRim.defaultRgb() >= 0) {
                    itemModel = part.tintableItemModel();
                    effectiveRgb = activeRim.defaultRgb();
                }
            } else {
                mat = activeRim.material();
                cmd = activeRim.customModelData();
                itemModel = activeRim.itemModel();
                effectiveRgb = activeRim.defaultRgb();
            }
        }

        NamespacedKey fxModel = (part.paintable() && vipFxId != null && part.tintableItemModel() != null)
                ? VipFxWrap.resolveItemModel(part.tintableItemModel(), vipFxId)
                : null;

        ItemStack stack = new ItemStack(mat);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            if (fxModel != null) {
                meta.setItemModel(fxModel);
            } else if (effectiveRgb >= 0 && part.tintableItemModel() != null) {
                meta.setItemModel(part.tintableItemModel());
            } else if (itemModel != null) {
                meta.setItemModel(itemModel);
            }
            if (cmd != null) {
                CustomModelDataComponent cmdComp = meta.getCustomModelDataComponent();
                cmdComp.setFloats(List.of(cmd.floatValue()));
                meta.setCustomModelDataComponent(cmdComp);
            }
            if (fxModel == null && effectiveRgb >= 0 && meta instanceof LeatherArmorMeta leather) {
                leather.setColor(Color.fromRGB(effectiveRgb & 0xFFFFFF));
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private Quaternionf vehicleOrientation(ActiveVehicle vehicle, Location loc) {
        return new Quaternionf()
                .rotateY((float) Math.toRadians(-loc.getYaw() + vehicle.getSlipAngleDeg()))
                .rotateX((float) Math.toRadians(vehicle.getBodyPitchDeg()))
                .rotateZ((float) Math.toRadians(vehicle.getBodyRollDeg()));
    }

    private Transformation computePartTransformation(ActiveVehicle vehicle, VisualSpec.ItemPart part, Quaternionf vehicleOrientation) {
        float yawOffset = part.yawOffsetDeg();
        float baseY = part.nativeTransform() ? part.offsetY() : (part.offsetY() + LEGACY_SKIN_HEIGHT);
        float partScale = part.scale() > 0f ? part.scale() : LEGACY_SKIN_SCALE;
        float localX = part.offsetX();
        float localZ = part.offsetZ();

        // Role 7: Sliding transit doors slide smoothly along local Z with a slight outward step
        if (part.role() == BoneRole.FRONT_DOOR || part.role() == BoneRole.REAR_DOOR) {
            float open = vehicle.getDoorOpenProgress();
            localZ -= open * 0.72f;
            localX += (part.offsetX() >= 0f ? 0.06f : -0.06f) * open;
        }

        Vector3f translation = new Vector3f(localX, baseY, localZ).rotate(vehicleOrientation);

        Quaternionf rotation = new Quaternionf(vehicleOrientation);
        switch (part.role()) {
            case FRONT_WHEEL -> {
                if (part.nativeTransform()) {
                    rotation.rotateY((float) Math.toRadians(-vehicle.getSteeringAngleDeg() - yawOffset));
                    rotation.rotateX((float) Math.toRadians(vehicle.getWheelSpinAngleDeg()));
                } else {
                    boolean rightSide = part.offsetX() > 0f;
                    float sideFlip = rightSide ? 180f : 0f;
                    rotation.rotateY((float) Math.toRadians(-vehicle.getSteeringAngleDeg() - yawOffset + sideFlip));
                    float spinSign = rightSide ? -1f : 1f;
                    rotation.rotateX((float) Math.toRadians(vehicle.getWheelSpinAngleDeg() * spinSign));
                }
            }
            case REAR_WHEEL -> {
                if (part.nativeTransform()) {
                    rotation.rotateY((float) Math.toRadians(-yawOffset));
                    rotation.rotateX((float) Math.toRadians(vehicle.getWheelSpinAngleDeg()));
                } else {
                    boolean rightSide = part.offsetX() > 0f;
                    float sideFlip = rightSide ? 180f : 0f;
                    rotation.rotateY((float) Math.toRadians(-yawOffset + sideFlip));
                    float spinSign = rightSide ? -1f : 1f;
                    rotation.rotateX((float) Math.toRadians(vehicle.getWheelSpinAngleDeg() * spinSign));
                }
            }
            // Role 2: Steering wheel / handlebars rotate smoothly with steering input
            case STEERING_WHEEL -> {
                rotation.rotateY((float) Math.toRadians(-yawOffset));
                float steerSign = part.nativeTransform() ? 1f : -1f;
                rotation.rotateZ((float) Math.toRadians(steerSign * vehicle.getSteeringAngleDeg() * 2.2f));
            }
            // Role 3: Transit throttle lever pitches smoothly with speed ratio
            case THROTTLE_LEVER -> {
                double maxSpd = Math.max(10.0, vehicle.getOwnedVehicle().getEffectiveMaxSpeedKmh(vehicle.getTemplate()));
                float ratio = (float) Math.max(-1.0, Math.min(1.0, vehicle.getCurrentSpeedKmh() / maxSpd));
                rotation.rotateY((float) Math.toRadians(-yawOffset));
                rotation.rotateX((float) Math.toRadians(ratio * 28.0f));
            }
            // Role 5: Main & tail helicopter rotors
            case ROTOR_MAIN -> rotation.rotateY((float) Math.toRadians(-vehicle.getRotorSpinDeg() - yawOffset));
            case ROTOR_TAIL -> {
                rotation.rotateY((float) Math.toRadians(-yawOffset));
                rotation.rotateX((float) Math.toRadians(vehicle.getRotorSpinDeg() * 1.6f));
            }
            // Role 6: Boat & plane propellers
            case PROPELLER -> {
                rotation.rotateY((float) Math.toRadians(-yawOffset));
                rotation.rotateZ((float) Math.toRadians(vehicle.getRotorSpinDeg() * 1.4f));
            }
            // Role 9: Articulated rear-hinged dump truck bed tilts up to 38 deg
            case DUMP_BED -> {
                rotation.rotateY((float) Math.toRadians(-yawOffset));
                rotation.rotateX((float) Math.toRadians(vehicle.getDumpBedProgress() * 38.0f));
            }
            case TURRET_YAW -> rotation.rotateY((float) Math.toRadians(-vehicle.getTurretYawDeg() - yawOffset));
            default -> rotation.rotateY((float) Math.toRadians(-yawOffset));
        }

        return new Transformation(translation, rotation, new Vector3f(partScale), new Quaternionf());
    }

    private void updateItemParts(ActiveVehicle vehicle, Location loc) {
        UUID carrierId = vehicle.getModelCarrierUuid();
        Entity carrier = resolveEntity(carrierId, vehicle.getCachedModelCarrier());
        if (carrier == null) return;
        vehicle.setCachedModelCarrier(carrier);
        Location origin = loc.clone();
        origin.setYaw(0f);
        origin.setPitch(0f);
        teleportIfMoved(carrier, origin);

        List<VisualSpec.ItemPart> parts;
        if (vehicle.getTemplate().visual() instanceof VisualSpec.ItemParts spec) {
            parts = spec.parts();
        } else {
            parts = List.of(new VisualSpec.ItemPart("fallback_0", BoneRole.CHASSIS, Material.MINECART, null, null, 0f, -1.1f, 0f, 0f));
        }

        Quaternionf orientation = vehicleOrientation(vehicle, loc);
        boolean sirensOn = vehicle.getOwnedVehicle().isSirensEnabled();
        boolean sirenPhase = ((vehicle.getTickCounter() / 6L) % 2L) == 0L;
        boolean sirenChanged = sirensOn != vehicle.isLastSirensLit()
                || (sirensOn && sirenPhase != vehicle.isLastSirenFlashPhase());
        boolean roofSignLit = vehicle.getOwnedVehicle().isLightsEnabled() || vehicle.getDriverUuid() != null;
        boolean roofSignChanged = roofSignLit != vehicle.isLastRoofSignLit();
        boolean headlightsLit = vehicle.getOwnedVehicle().isLightsEnabled();
        boolean headlightsChanged = headlightsLit != vehicle.isLastHeadlightsLit();
        boolean brakelightsLit = vehicle.isBraking() || vehicle.getCurrentSpeedKmh() < -0.5;
        boolean brakelightsChanged = brakelightsLit != vehicle.isLastBrakelightsLit();

        for (VisualSpec.ItemPart part : parts) {
            UUID id = vehicle.getPartDisplayUuids().get(part.id());
            Entity ent = resolveEntity(id, vehicle.getCachedPartDisplays().get(part.id()));
            if (!(ent instanceof Display display)) continue;
            vehicle.getCachedPartDisplays().put(part.id(), ent);

            // Role 4: Fullbright alternating red/blue emergency lightbars (dirty-checked!)
            if (sirenChanged && (part.role() == BoneRole.SIREN_RED || part.role() == BoneRole.SIREN_BLUE || part.role() == BoneRole.SIREN_LIGHT)) {
                boolean lit = sirensOn && switch (part.role()) {
                    case SIREN_RED -> sirenPhase;
                    case SIREN_BLUE -> !sirenPhase;
                    default -> true;
                };
                display.setBrightness(lit ? new Display.Brightness(15, 15) : null);
            }
            // Role 8: Illuminated taxi roof sign (dirty-checked!)
            if (roofSignChanged && part.role() == BoneRole.ROOF_SIGN) {
                display.setBrightness(roofSignLit ? new Display.Brightness(15, 15) : null);
            }
            // Fullbright headlight & brakelight sub-parts (dirty-checked!)
            if (headlightsChanged && part.role() == BoneRole.HEADLIGHT) {
                display.setBrightness(headlightsLit ? new Display.Brightness(15, 15) : null);
            }
            if (brakelightsChanged && part.role() == BoneRole.BRAKELIGHT) {
                display.setBrightness(brakelightsLit ? new Display.Brightness(15, 15) : null);
            }

            Transformation next = computePartTransformation(vehicle, part, orientation);
            Transformation prev = vehicle.getLastPartTransformations().get(part.id());
            if (transformationApproximatelyEqual(prev, next)) continue;
            display.setInterpolationDuration(interpolationTicks);
            display.setInterpolationDelay(0);
            display.setTransformation(next);
            vehicle.getLastPartTransformations().put(part.id(), next);
        }

        // Rotate Bedrock fallback display so Geyser/Floodgate players see vehicles turn cleanly
        if (vehicle.getBedrockFallbackUuid() != null) {
            Entity fbEnt = resolveEntity(vehicle.getBedrockFallbackUuid(), vehicle.getCachedBedrockFallback());
            if (fbEnt instanceof Display fbDisp) {
                vehicle.setCachedBedrockFallback(fbDisp);
                Transformation nextFb = new Transformation(
                        new Vector3f(0f, 0.55f, 0f),
                        new Quaternionf(orientation),
                        new Vector3f(1.65f, 1.65f, 1.65f),
                        new Quaternionf()
                );
                if (!transformationApproximatelyEqual(vehicle.getLastBedrockFallbackTransform(), nextFb)) {
                    fbDisp.setInterpolationDuration(interpolationTicks);
                    fbDisp.setInterpolationDelay(0);
                    fbDisp.setTransformation(nextFb);
                    vehicle.setLastBedrockFallbackTransform(nextFb);
                }
            }
        }

        vehicle.setLastSirensLit(sirensOn);
        vehicle.setLastSirenFlashPhase(sirenPhase);
        vehicle.setLastRoofSignLit(roofSignLit);
        vehicle.setLastHeadlightsLit(headlightsLit);
        vehicle.setLastBrakelightsLit(brakelightsLit);
    }

    /** Forces every pack part to be re-sent on the next tick (used after live calibration). */
    public void invalidateTransforms(ActiveVehicle vehicle) {
        vehicle.getLastPartTransformations().clear();
        vehicle.markRenderDirty();
    }

    /** Plays a door open/close animation on ModelEngine vehicles that configure one. */
    public void playDoorAnimation(ActiveVehicle vehicle, boolean open) {
        if (modelEngine != null) {
            modelEngine.playDoorAnimation(vehicle, open);
        }
    }

    /** Releases renderer-owned resources that are not regular Bukkit entities (e.g. ModelEngine models). */
    public void destroy(ActiveVehicle vehicle) {
        if (modelEngine != null) {
            modelEngine.destroy(vehicle);
        }
    }

    private void spawnZoneHitbox(ActiveVehicle vehicle, String zoneName, float width, float height) {
        World world = vehicle.getLocation().getWorld();
        if (world == null) return;
        Interaction hitbox = world.spawn(vehicle.getLocation(), Interaction.class, inter -> {
            inter.setPersistent(false);
            inter.setInteractionWidth(width);
            inter.setInteractionHeight(height);
            inter.setResponsive(true);
        });
        vehicle.getZoneHitboxUuids().put(zoneName, hitbox.getUniqueId());
        vehicle.getCachedZoneHitboxes().put(zoneName, hitbox);
    }

    /**
     * Re-colors all paintable body parts in real time. Pass {@code newPaintRgb = -1} to restore factory original colors.
     */
    public void applyPaintColor(ActiveVehicle vehicle, int newPaintRgb) {
        vehicle.getOwnedVehicle().setPaintRgb(newPaintRgb);
        vehicle.getOwnedVehicle().setVipFxId(null);

        if (vehicle.getTemplate().visual() instanceof VisualSpec.ItemParts spec) {
            RimDesign activeRim = rimLookup.apply(vehicle.getOwnedVehicle().getRimDesignId());
            for (VisualSpec.ItemPart part : spec.parts()) {
                if (!part.paintable()) continue;
                UUID entityId = vehicle.getPartDisplayUuids().get(part.id());
                Entity ent = resolveEntity(entityId, vehicle.getCachedPartDisplays().get(part.id()));
                if (ent instanceof ItemDisplay id) {
                    vehicle.getCachedPartDisplays().put(part.id(), ent);
                    id.setItemStack(createPartItem(part, newPaintRgb, null, activeRim));
                    id.setBrightness(null);
                }
            }
            vehicle.markRenderDirty();
            return;
        }

        if (vehicle.getTemplate().visual() instanceof VisualSpec.ModelEngine && modelEngine != null) {
            modelEngine.applyPaint(vehicle, newPaintRgb);
        }
    }

    /** Applies or clears a GPU-animated VIP FX wrap on all paintable body parts in 1 packet per part. */
    public void applyVipFx(ActiveVehicle vehicle, String vipFxId) {
        String normalized = (vipFxId == null || vipFxId.isBlank() || "none".equalsIgnoreCase(vipFxId)) ? null : vipFxId.toLowerCase();
        vehicle.getOwnedVehicle().setVipFxId(normalized);
        boolean emissive = VipFxWrap.fromId(normalized).map(VipFxWrap::emissive).orElse(false);

        if (vehicle.getTemplate().visual() instanceof VisualSpec.ItemParts spec) {
            RimDesign activeRim = rimLookup.apply(vehicle.getOwnedVehicle().getRimDesignId());
            int paintRgb = vehicle.getOwnedVehicle().getPaintRgb();
            for (VisualSpec.ItemPart part : spec.parts()) {
                if (!part.paintable()) continue;
                UUID entityId = vehicle.getPartDisplayUuids().get(part.id());
                Entity ent = resolveEntity(entityId, vehicle.getCachedPartDisplays().get(part.id()));
                if (ent instanceof ItemDisplay id) {
                    vehicle.getCachedPartDisplays().put(part.id(), ent);
                    id.setItemStack(createPartItem(part, paintRgb, normalized, activeRim));
                    id.setBrightness(emissive ? new Display.Brightness(15, 15) : null);
                }
            }
            vehicle.markRenderDirty();
        }
    }

    /**
     * Swaps the 3D wheel rim design on all wheel parts of an active vehicle in real time.
     */
    public void applyRimDesign(ActiveVehicle vehicle, String rimDesignId) {
        vehicle.getOwnedVehicle().setRimDesignId(rimDesignId);
        if (!(vehicle.getTemplate().visual() instanceof VisualSpec.ItemParts spec)) {
            return;
        }
        RimDesign activeRim = rimLookup.apply(rimDesignId);
        int paintRgb = vehicle.getOwnedVehicle().getPaintRgb();
        String vipFxId = vehicle.getOwnedVehicle().getVipFxId();
        for (VisualSpec.ItemPart part : spec.parts()) {
            if (part.role() != BoneRole.FRONT_WHEEL && part.role() != BoneRole.REAR_WHEEL) continue;
            UUID entityId = vehicle.getPartDisplayUuids().get(part.id());
            Entity ent = resolveEntity(entityId, vehicle.getCachedPartDisplays().get(part.id()));
            if (ent instanceof ItemDisplay id) {
                vehicle.getCachedPartDisplays().put(part.id(), id);
                id.setItemStack(createPartItem(part, paintRgb, vipFxId, activeRim));
            }
        }
        vehicle.markRenderDirty();
    }

    /**
     * Updates all constituent Display, ModelEngine, Seat, and Interaction entities for a single 20Hz physics tick.
     */
    public void updateTransforms(ActiveVehicle vehicle, double deltaSeconds) {
        Location loc = vehicle.getLocation();
        World world = loc.getWorld();
        if (world == null) return;

        // O(1) stationary sleep culling: zero Bukkit lookups, zero packets for parked idle vehicles
        if (sleepStationaryVehicles && vehicle.canSleepRender(loc)) {
            return;
        }

        VehicleTemplate template = vehicle.getTemplate();

        // Update ModelEngine or ItemDisplay parts first so MEG bone coordinates are fresh for seats
        if (template.visual() instanceof VisualSpec.ModelEngine && vehicle.getExternalModelHandle() != null && modelEngine != null) {
            modelEngine.update(vehicle, vehicle.getDriverUuid() != null);
        } else if (vehicle.getModelCarrierUuid() != null) {
            updateItemParts(vehicle, loc);
        }

        // Move actively occupied / lazily-spawned seat mounts immediately after carrier so packets stay grouped
        if (!vehicle.getSeatMountUuids().isEmpty()) {
            for (var entry : vehicle.getSeatMountUuids().entrySet()) {
                int seatIndex = entry.getKey();
                UUID seatEntityId = entry.getValue();
                Entity seatEnt = resolveEntity(seatEntityId, vehicle.getCachedSeatMounts().get(seatIndex));
                if (seatEnt == null) continue;
                SeatSpec seat = null;
                for (SeatSpec s : template.seats()) {
                    if (s.index() == seatIndex) {
                        seat = s;
                        break;
                    }
                }
                if (seat == null) continue;
                vehicle.getCachedSeatMounts().put(seatIndex, seatEnt);
                Location seatWorldLoc = resolveSeatLocation(vehicle, loc, seat);
                teleportIfMoved(seatEnt, seatWorldLoc);
            }
        }

        // Keep attached visible displays (plate, clamp badge) synced every tick
        positionAttachedDisplays(vehicle, loc);

        // Throttle invisible Interaction hitboxes while moving fast (every 5 ticks, or 10 ticks under lag mitigation)
        long hitboxInterval = (performanceMonitor != null && performanceMonitor.shouldThrottleHitboxesAndHud()) ? 10L : 5L;
        if (Math.abs(vehicle.getCurrentSpeedKmh()) <= 15.0 || vehicle.getTickCounter() % hitboxInterval == 0L) {
            positionHitboxes(vehicle, loc);
        }
        vehicle.snapshotRenderedState(loc);
    }

    private static boolean transformationApproximatelyEqual(Transformation a, Transformation b) {
        if (a == null || b == null) return false;
        return a.getTranslation().equals(b.getTranslation(), 1e-4f)
                && a.getLeftRotation().equals(b.getLeftRotation(), 1e-4f)
                && a.getScale().equals(b.getScale(), 1e-4f)
                && a.getRightRotation().equals(b.getRightRotation(), 1e-4f);
    }

    public static Location computeWorldOffset(Location center, double localX, double localY, double localZ) {
        return computeWorldOffset(center, localX, localY, localZ, 0f, 0f);
    }

    public static Location computeWorldOffset(Location center, double localX, double localY, double localZ, float pitchDeg, float rollDeg) {
        if (pitchDeg == 0f && rollDeg == 0f) {
            double rad = Math.toRadians(-center.getYaw());
            double sin = Math.sin(rad);
            double cos = Math.cos(rad);
            double rx = localX * cos + localZ * sin;
            double rz = -localX * sin + localZ * cos;
            return new Location(center.getWorld(), center.getX() + rx, center.getY() + localY, center.getZ() + rz, center.getYaw(), center.getPitch());
        }
        Vector3f v = new Vector3f((float) localX, (float) localY, (float) localZ);
        Quaternionf q = new Quaternionf()
                .rotateY((float) Math.toRadians(-center.getYaw()))
                .rotateX((float) Math.toRadians(pitchDeg))
                .rotateZ((float) Math.toRadians(rollDeg));
        v.rotate(q);
        return center.clone().add(v.x, v.y, v.z);
    }

    private static Entity resolveEntity(UUID uuid, Entity cached) {
        if (cached != null && cached.isValid()) {
            return cached;
        }
        return uuid != null ? Bukkit.getEntity(uuid) : null;
    }

    @SuppressWarnings("removal")
    private static void teleportIfMoved(Entity entity, Location target) {
        if (entity == null || target == null) return;
        Location cur = entity.getLocation();
        if (cur.getWorld() != target.getWorld()
                || cur.distanceSquared(target) > 1e-6
                || Math.abs(cur.getYaw() - target.getYaw()) > 0.05f) {
            entity.teleport(target, TeleportFlag.EntityState.RETAIN_PASSENGERS);
        }
    }

    /** Returns all active entity UUIDs belonging to the vehicle so VehicleManager can index them. */
    public static List<UUID> collectEntityUuids(ActiveVehicle vehicle) {
        return new ArrayList<>(vehicle.getAllSpawnedEntityUuids());
    }
}
