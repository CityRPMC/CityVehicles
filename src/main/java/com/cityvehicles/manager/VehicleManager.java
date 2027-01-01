package com.cityvehicles.manager;

import com.cityvehicles.api.VehiclesAPI;
import com.cityvehicles.api.event.VehicleDespawnEvent;
import com.cityvehicles.api.event.VehicleEnterEvent;
import com.cityvehicles.api.event.VehiclePreSpawnEvent;
import com.cityvehicles.api.event.VehicleSpawnedEvent;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.RimDesign;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.render.VehicleRenderer;
import com.cityvehicles.storage.DatabaseManager;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Central manager implementing {@link VehiclesAPI} with O(1) entity lookups, async SQLite persistence,
 * shared & personal garage management, swappable wheel rims, persistent parked vehicles,
 * prisoner seat locking, police wheel clamps, impounding, and showroom displays.
 */
public class VehicleManager implements VehiclesAPI {

    private final DatabaseManager database;
    private final VehicleRenderer renderer;
    private com.cityvehicles.render.HeadlightManager headlightManager;
    private com.cityvehicles.render.VehicleVisibilityCuller visibilityCuller;
    private com.cityvehicles.integration.WorldGuardBridge worldGuardBridge;
    private com.cityvehicles.item.VehicleItemManager itemManager;
    private com.cityvehicles.message.MessageService messageService;
    private com.cityvehicles.prefs.PlayerPrefsManager prefsManager;
    private org.bukkit.plugin.Plugin plugin;
    private int defaultActiveVehicleLimit = 2;

    public void setPlugin(org.bukkit.plugin.Plugin plugin) {
        this.plugin = plugin;
    }

    public void setMessageService(com.cityvehicles.message.MessageService messageService) {
        this.messageService = messageService;
    }

    public void setPrefsManager(com.cityvehicles.prefs.PlayerPrefsManager prefsManager) {
        this.prefsManager = prefsManager;
    }

    public void setItemManager(com.cityvehicles.item.VehicleItemManager itemManager) {
        this.itemManager = itemManager;
    }

    public void setHeadlightManager(com.cityvehicles.render.HeadlightManager headlightManager) {
        this.headlightManager = headlightManager;
    }

    public void setVisibilityCuller(com.cityvehicles.render.VehicleVisibilityCuller visibilityCuller) {
        this.visibilityCuller = visibilityCuller;
    }

    public com.cityvehicles.render.HeadlightManager getHeadlightManager() {
        return headlightManager;
    }

    public void setWorldGuardBridge(com.cityvehicles.integration.WorldGuardBridge worldGuardBridge) {
        this.worldGuardBridge = worldGuardBridge;
    }

    public void setActiveVehicleLimit(int defaultActiveVehicleLimit) {
        this.defaultActiveVehicleLimit = Math.max(1, defaultActiveVehicleLimit);
    }

    private final Map<String, VehicleTemplate> templates = new ConcurrentHashMap<>();
    private final Map<String, RimDesign> rimDesigns = new ConcurrentHashMap<>();
    private final Map<UUID, OwnedVehicle> ownedVehicles = new ConcurrentHashMap<>();
    private final Map<String, Garage> garages = new ConcurrentHashMap<>();
    private final Map<UUID, Garage> personalGarageByOwner = new ConcurrentHashMap<>();

    // O(1) chunk index for persistent parked vehicles (avoids scanning every owned car on ChunkLoadEvent)
    private final Map<String, java.util.Set<UUID>> persistentChunkIndex = new ConcurrentHashMap<>();
    private final Map<UUID, String> persistentChunkKeyByVehicle = new ConcurrentHashMap<>();

    // Active runtime vehicle caches
    private final Map<UUID, ActiveVehicle> activeByVehicleUuid = new ConcurrentHashMap<>();
    private final Map<UUID, ActiveVehicle> activeByEntityUuid = new ConcurrentHashMap<>();
    private final Map<UUID, ActiveVehicle> activeByPlayerUuid = new ConcurrentHashMap<>();

    // v1.19: Disconnect grace-period auto-store tracking
    private final Map<UUID, Long> ownerDisconnectedAtMs = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> autoStoredCountsByOwner = new ConcurrentHashMap<>();

    public void recordOwnerDisconnected(UUID ownerUuid, long nowMs) {
        if (ownerUuid != null) {
            ownerDisconnectedAtMs.put(ownerUuid, nowMs);
        }
    }

    public void recordOwnerConnected(UUID ownerUuid) {
        if (ownerUuid != null) {
            ownerDisconnectedAtMs.remove(ownerUuid);
        }
    }

    public int consumeAutoStoredCount(UUID ownerUuid) {
        if (ownerUuid == null) return 0;
        Integer count = autoStoredCountsByOwner.remove(ownerUuid);
        return count != null ? count : 0;
    }

    public VehicleManager(DatabaseManager database, VehicleRenderer renderer) {
        this.database = database;
        this.renderer = renderer;
        this.renderer.setRimLookup(this::getRimDesignOrNull);
    }

    public void loadFromDatabase() throws SQLException {
        for (Garage g : database.loadAllGarages()) {
            garages.put(g.getName().toLowerCase(Locale.ROOT), g);
            indexPersonalGarage(g);
        }
        for (OwnedVehicle v : database.loadAllVehicles()) {
            ownedVehicles.put(v.getVehicleUuid(), v);
            updatePersistentChunkIndex(v);
            if (v.getGarageName() != null) {
                Garage g = garages.get(v.getGarageName().toLowerCase(Locale.ROOT));
                if (g != null) {
                    g.getVehicleUuids().add(v.getVehicleUuid());
                    if (v.getOwnerUuid() == null && g.getOwnerUuid() != null && g.isPersonal()) {
                        v.setOwnerUuid(g.getOwnerUuid());
                    }
                } else if (v.getOwnerUuid() != null) {
                    Garage personal = getOrCreatePersonalGarage(v.getOwnerUuid(), v.getGarageName());
                    personal.getVehicleUuids().add(v.getVehicleUuid());
                }
            }
        }
        int merged = mergeDuplicatePersonalGarages();
        if (merged > 0 && plugin != null) {
            plugin.getLogger().info("Merged " + merged + " duplicate personal garage(s) into primary owner garages.");
        }
        syncDefaultModelNamesOnce();
    }

    /**
     * One-time normalization syncing legacy migrated {@code custom_name} values to each vehicle's
     * default template display name (gated by {@code cv_schema_meta.synced_default_model_names}).
     */
    public int syncDefaultModelNamesOnce() {
        if ("1".equals(database.getMeta("synced_default_model_names"))) {
            return 0;
        }
        if (templates.isEmpty()) {
            return 0;
        }
        List<OwnedVehicle> updated = new ArrayList<>();
        for (OwnedVehicle v : ownedVehicles.values()) {
            if (v.getTemplateId() == null) continue;
            VehicleTemplate tpl = templates.get(v.getTemplateId().toLowerCase(Locale.ROOT));
            if (tpl == null || tpl.displayName() == null || tpl.displayName().isBlank()) continue;
            if (!tpl.displayName().equals(v.getCustomName())) {
                v.setCustomName(tpl.displayName());
                updated.add(v);
            }
        }
        if (!updated.isEmpty()) {
            try (java.sql.Connection conn = database.getConnection()) {
                database.saveVehicleBatch(conn, updated);
            } catch (SQLException e) {
                if (plugin != null) {
                    plugin.getLogger().warning("Failed to sync default vehicle names: " + e.getMessage());
                }
                return 0;
            }
        }
        database.setMeta("synced_default_model_names", "1");
        if (plugin != null && !updated.isEmpty()) {
            plugin.getLogger().info("Synced " + updated.size() + " vehicle name(s) to default model names.");
        }
        return updated.size();
    }

    /**
     * Folds any duplicate personal garages belonging to the same owner into one primary garage
     * (most vehicles; tie-break by exact UUID garage name) and deletes the empty duplicates from SQLite.
     */
    public int mergeDuplicatePersonalGarages() {
        Map<UUID, List<Garage>> byOwner = new HashMap<>();
        for (Garage g : garages.values()) {
            if (g.isPersonal() && g.getOwnerUuid() != null) {
                byOwner.computeIfAbsent(g.getOwnerUuid(), k -> new ArrayList<>()).add(g);
            }
        }
        int mergedCount = 0;
        for (Map.Entry<UUID, List<Garage>> entry : byOwner.entrySet()) {
            List<Garage> list = entry.getValue();
            if (list.size() <= 1) continue;
            UUID ownerId = entry.getKey();
            String ownerName = ownerId.toString();
            list.sort((a, b) -> {
                int cmp = Integer.compare(b.getVehicleUuids().size(), a.getVehicleUuids().size());
                if (cmp != 0) return cmp;
                boolean aExact = ownerName.equalsIgnoreCase(a.getName());
                boolean bExact = ownerName.equalsIgnoreCase(b.getName());
                return Boolean.compare(bExact, aExact);
            });
            Garage primary = list.getFirst();
            boolean primaryChanged = false;
            for (int i = 1; i < list.size(); i++) {
                Garage dup = list.get(i);
                for (UUID vUuid : new ArrayList<>(dup.getVehicleUuids())) {
                    OwnedVehicle ov = ownedVehicles.get(vUuid);
                    if (ov != null) {
                        ov.setGarageName(primary.getName());
                        database.queueSaveVehicle(ov);
                    }
                    if (primary.getVehicleUuids().add(vUuid)) {
                        primaryChanged = true;
                    }
                }
                dup.getVehicleUuids().clear();
                garages.remove(dup.getName().toLowerCase(Locale.ROOT));
                database.queueDeleteGarage(dup.getName());
                mergedCount++;
            }
            if (primaryChanged) {
                database.queueSaveGarage(primary);
            }
            personalGarageByOwner.put(ownerId, primary);
        }
        return mergedCount;
    }

    /** Queues an async flush of all active vehicle trunks and dirty records. */
    public void flushActiveStateAsync() {
        for (ActiveVehicle active : activeByVehicleUuid.values()) {
            if (!active.isShowroomDisplay()) {
                active.syncTrunkToOwnedVehicle();
                database.queueSaveVehicle(active.getOwnedVehicle());
            }
        }
        database.flushAsync();
    }

    @Override
    public Optional<ActiveVehicle> getVehicleByEntity(Entity entity) {
        if (entity == null) return Optional.empty();
        return Optional.ofNullable(activeByEntityUuid.get(entity.getUniqueId()));
    }

    public Optional<ActiveVehicle> getVehicleByEntityUuid(UUID entityUuid) {
        if (entityUuid == null) return Optional.empty();
        return Optional.ofNullable(activeByEntityUuid.get(entityUuid));
    }

    @Override
    public Optional<ActiveVehicle> getActiveVehicle(UUID vehicleUuid) {
        if (vehicleUuid == null) return Optional.empty();
        return Optional.ofNullable(activeByVehicleUuid.get(vehicleUuid));
    }

    @Override
    public Optional<ActiveVehicle> getVehicleForPassenger(Player player) {
        if (player == null) return Optional.empty();
        return Optional.ofNullable(activeByPlayerUuid.get(player.getUniqueId()));
    }

    @Override
    public Optional<OwnedVehicle> getOwnedVehicle(UUID vehicleUuid) {
        if (vehicleUuid == null) return Optional.empty();
        return Optional.ofNullable(ownedVehicles.get(vehicleUuid));
    }

    public void registerOwnedVehicle(OwnedVehicle vehicle) {
        ownedVehicles.put(vehicle.getVehicleUuid(), vehicle);
        updatePersistentChunkIndex(vehicle);
        Garage g = getOrCreatePersonalGarage(vehicle.getOwnerUuid(), vehicle.getGarageName());
        if (g != null) {
            vehicle.setGarageName(g.getName());
            g.getVehicleUuids().add(vehicle.getVehicleUuid());
            database.queueSaveGarage(g);
        }
        database.queueSaveVehicle(vehicle);
    }

    public void saveOwnedVehicle(OwnedVehicle vehicle) {
        if (vehicle == null) return;
        updatePersistentChunkIndex(vehicle);
        database.queueSaveVehicle(vehicle);
    }

    public void saveGarage(Garage garage) {
        if (garage == null) return;
        garages.put(garage.getName().toLowerCase(Locale.ROOT), garage);
        indexPersonalGarage(garage);
        database.queueSaveGarage(garage);
    }

    public boolean deleteOwnedVehicle(UUID vehicleUuid) {
        OwnedVehicle removed = ownedVehicles.remove(vehicleUuid);
        if (removed == null) return false;
        removePersistentChunkIndex(vehicleUuid);
        ActiveVehicle active = activeByVehicleUuid.get(vehicleUuid);
        if (active != null) {
            active.closeAndSyncTrunk();
        }
        // Fix B4: return trunk items safely instead of deleting them!
        if (removed.getOwnerUuid() != null && removed.getTrunkContents() != null) {
            deliverItemsOrQueue(removed.getOwnerUuid(), removed.getTrunkContents(), "Trunk returned from deleted vehicle " + removed.getLicensePlate());
        }
        despawnVehicleInternal(vehicleUuid, VehicleDespawnEvent.DespawnReason.ADMIN_REMOVED, false, true);
        for (Garage g : garages.values()) {
            if (g.getVehicleUuids().remove(vehicleUuid)) {
                database.queueSaveGarage(g);
            }
        }
        database.queueDeleteVehicle(vehicleUuid);
        return true;
    }

    public static final int MAX_FAVORITES_PER_OWNER = 3;

    public long countFavoriteVehicles(UUID ownerUuid) {
        if (ownerUuid == null) return 0L;
        return ownedVehicles.values().stream()
                .filter(v -> ownerUuid.equals(v.getOwnerUuid()) && v.isFavorite())
                .count();
    }

    public long countOwnedVehicles(UUID ownerUuid) {
        if (ownerUuid == null) return 0L;
        return ownedVehicles.values().stream()
                .filter(v -> ownerUuid.equals(v.getOwnerUuid()))
                .count();
    }

    public long countActiveOwnedVehicles(UUID ownerUuid) {
        return countActiveOwnedVehicles(ownerUuid, null);
    }

    public long countActiveOwnedVehicles(UUID ownerUuid, UUID excludeVehicleUuid) {
        if (ownerUuid == null) return 0L;
        return activeByVehicleUuid.values().stream()
                .filter(av -> !av.isShowroomDisplay() && !av.isAutonomousTransit() && !av.isAmbientTraffic() && !av.isTestDrive())
                .filter(av -> excludeVehicleUuid == null || !excludeVehicleUuid.equals(av.getVehicleUuid()))
                .filter(av -> ownerUuid.equals(av.getOwnedVehicle().getOwnerUuid()))
                .count();
    }

    public long countImpoundedVehicles(UUID ownerUuid) {
        if (ownerUuid == null) return 0L;
        return ownedVehicles.values().stream()
                .filter(v -> ownerUuid.equals(v.getOwnerUuid()) && v.isImpounded())
                .count();
    }

    /** Adds items directly to an online player's inventory (dropping overflow), or persists them for offline delivery. */
    public void deliverItemsOrQueue(UUID ownerUuid, org.bukkit.inventory.ItemStack[] rawItems, String reason) {
        if (ownerUuid == null || rawItems == null) return;
        java.util.List<org.bukkit.inventory.ItemStack> nonEmpty = new ArrayList<>();
        for (org.bukkit.inventory.ItemStack it : rawItems) {
            if (it != null && !it.getType().isAir()) {
                nonEmpty.add(it.clone());
            }
        }
        if (nonEmpty.isEmpty()) return;
        Player online = Bukkit.getPlayer(ownerUuid);
        if (online != null && online.isOnline()) {
            for (org.bukkit.inventory.ItemStack it : nonEmpty) {
                online.getInventory().addItem(it).values().forEach(left ->
                        online.getWorld().dropItemNaturally(online.getLocation(), left));
            }
            online.sendMessage(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage()
                    .deserialize("<green>📦 Returned <gold>" + nonEmpty.size() + "</gold> item stack(s): <gray>" + reason));
        } else {
            database.addPendingItemsAsync(ownerUuid, nonEmpty.toArray(new org.bukkit.inventory.ItemStack[0]), reason);
        }
    }

    public void deliverPendingItemsOnJoin(Player player) {
        if (player == null) return;
        UUID playerUuid = player.getUniqueId();
        database.takePendingItemsAsync(playerUuid, batches -> {
            if (batches == null || batches.isEmpty()) return;
            Runnable deliver = () -> {
                Player online = Bukkit.getServer() != null ? Bukkit.getPlayer(playerUuid) : player;
                if (online == null || !online.isOnline()) {
                    // Player logged out before async read finished — re-queue safely
                    for (org.bukkit.inventory.ItemStack[] batch : batches) {
                        if (batch != null && batch.length > 0) {
                            database.addPendingItemsAsync(playerUuid, batch, "Re-queued trunk return");
                        }
                    }
                    return;
                }
                int stacks = 0;
                for (org.bukkit.inventory.ItemStack[] batch : batches) {
                    if (batch == null) continue;
                    for (org.bukkit.inventory.ItemStack it : batch) {
                        if (it == null || it.getType().isAir()) continue;
                        stacks++;
                        online.getInventory().addItem(it).values().forEach(left ->
                                online.getWorld().dropItemNaturally(online.getLocation(), left));
                    }
                }
                if (stacks > 0) {
                    online.sendMessage(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage()
                            .deserialize("<green>📦 Delivered <gold>" + stacks + "</gold> returned trunk item stack(s) from your vehicles."));
                }
            };
            if (plugin != null && Bukkit.getServer() != null && !Bukkit.isPrimaryThread()) {
                Bukkit.getScheduler().runTask(plugin, deliver);
            } else {
                deliver.run();
            }
        }, err -> {
            if (plugin != null) {
                plugin.getLogger().warning("Failed to deliver pending trunk items for " + playerUuid + ": " + err.getMessage());
            }
        });
    }

    public Optional<Garage> createSharedGarage(String rawName, String displayName, UUID ownerUuid) {
        if (rawName == null || rawName.isBlank()) return Optional.empty();
        String key = rawName.trim().toLowerCase(Locale.ROOT);
        if (garages.containsKey(key)) return Optional.empty();
        Garage garage = new Garage(rawName.trim(), displayName != null ? displayName : rawName.trim(), ownerUuid, false);
        garages.put(key, garage);
        database.queueSaveGarage(garage);
        return Optional.of(garage);
    }

    public boolean deleteSharedGarage(String garageName) {
        if (garageName == null) return false;
        String key = garageName.toLowerCase(Locale.ROOT);
        Garage g = garages.get(key);
        if (g == null || g.isPersonal()) return false;

        for (UUID vUuid : new ArrayList<>(g.getVehicleUuids())) {
            OwnedVehicle ov = ownedVehicles.get(vUuid);
            if (ov == null) continue;
            Garage target = ov.getOwnerUuid() != null
                    ? getOrCreatePersonalGarage(ov.getOwnerUuid())
                    : getOrCreateGarageByName(null, "server");
            ov.setGarageName(target.getName());
            target.getVehicleUuids().add(vUuid);
            database.queueSaveVehicle(ov);
            database.queueSaveGarage(target);
        }
        garages.remove(key);
        database.queueDeleteGarage(g.getName());
        return true;
    }

    public List<Garage> getAccessibleGarages(UUID playerUuid) {
        List<Garage> list = new ArrayList<>();
        for (Garage g : garages.values()) {
            if (playerUuid.equals(g.getOwnerUuid()) || g.getMemberRoles().containsKey(playerUuid)) {
                list.add(g);
            }
        }
        return list;
    }

    private void indexPersonalGarage(Garage g) {
        if (!g.isPersonal() || g.getOwnerUuid() == null) return;
        personalGarageByOwner.merge(g.getOwnerUuid(), g,
                (existing, candidate) -> candidate.getVehicleUuids().size() > existing.getVehicleUuids().size() ? candidate : existing);
    }

    public Garage getOrCreatePersonalGarage(UUID ownerUuid) {
        if (ownerUuid == null) {
            return getOrCreateGarageByName(null, "server");
        }
        return getOrCreatePersonalGarage(ownerUuid, ownerUuid.toString());
    }

    public Garage getOrCreatePersonalGarage(UUID ownerUuid, String fallbackName) {
        if (ownerUuid != null) {
            Garage existing = personalGarageByOwner.get(ownerUuid);
            if (existing != null) {
                return existing;
            }
        }
        Garage created = getOrCreateGarageByName(ownerUuid, fallbackName);
        indexPersonalGarage(created);
        return created;
    }

    private Garage getOrCreateGarageByName(UUID ownerUuid, String fallbackName) {
        String key = (fallbackName != null && !fallbackName.isBlank())
                ? fallbackName.toLowerCase(Locale.ROOT)
                : (ownerUuid != null ? ownerUuid.toString().toLowerCase(Locale.ROOT) : "server");
        return garages.computeIfAbsent(key, k -> {
            Garage g = new Garage(
                    fallbackName != null ? fallbackName : (ownerUuid != null ? ownerUuid.toString() : "server"),
                    "Personal Garage",
                    ownerUuid,
                    true
            );
            database.queueSaveGarage(g);
            return g;
        });
    }

    // --- Rim Design Registry ---

    public void registerRimDesign(RimDesign rim) {
        if (rim != null) {
            rimDesigns.put(rim.id().toLowerCase(Locale.ROOT), rim);
        }
    }

    public Optional<RimDesign> getRimDesign(String id) {
        if (id == null) return Optional.empty();
        return Optional.ofNullable(rimDesigns.get(id.toLowerCase(Locale.ROOT)));
    }

    private RimDesign getRimDesignOrNull(String id) {
        if (id == null) return rimDesigns.get("default");
        RimDesign found = rimDesigns.get(id.toLowerCase(Locale.ROOT));
        return found != null ? found : rimDesigns.get("default");
    }

    public Collection<RimDesign> getAllRimDesigns() {
        return Collections.unmodifiableCollection(rimDesigns.values());
    }

    public Map<String, RimDesign> getRimRegistryMap() {
        return rimDesigns;
    }

    // --- Templates ---

    @Override
    public Optional<VehicleTemplate> getTemplate(String templateId) {
        if (templateId == null) return Optional.empty();
        return Optional.ofNullable(templates.get(templateId.toLowerCase(Locale.ROOT)));
    }

    @Override
    public void registerTemplate(VehicleTemplate template) {
        templates.put(template.id().toLowerCase(Locale.ROOT), template);
    }

    @Override
    public Collection<VehicleTemplate> getAllTemplates() {
        return Collections.unmodifiableCollection(templates.values());
    }

    public Map<String, VehicleTemplate> getTemplateRegistryMap() {
        return templates;
    }

    public Collection<ActiveVehicle> getActiveVehicles() {
        return Collections.unmodifiableCollection(activeByVehicleUuid.values());
    }

    public Map<UUID, ActiveVehicle> getActiveByUuidMap() {
        return activeByVehicleUuid;
    }

    public Collection<OwnedVehicle> getAllOwnedVehicles() {
        return Collections.unmodifiableCollection(ownedVehicles.values());
    }

    public Collection<Garage> getAllGarages() {
        return Collections.unmodifiableCollection(garages.values());
    }

    public Optional<OwnedVehicle> findVehicleByPlate(String plate) {
        if (plate == null || plate.isBlank()) return Optional.empty();
        String needle = plate.trim();
        for (OwnedVehicle ov : ownedVehicles.values()) {
            if (ov.getLicensePlate() != null && ov.getLicensePlate().equalsIgnoreCase(needle)) {
                return Optional.of(ov);
            }
        }
        return Optional.empty();
    }

    @Override
    public Optional<ActiveVehicle> spawnVehicle(OwnedVehicle ownedVehicle, Location location, Player spawner) {
        if (ownedVehicle.isImpounded()) {
            return Optional.empty();
        }
        if (spawner != null) {
            var pb = CityPermissions.getPoliceBridge();
            if (pb != null && pb.isCuffed(spawner.getUniqueId())) {
                spawner.sendMessage(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage()
                        .deserialize("<red>You cannot spawn vehicles while handcuffed."));
                return Optional.empty();
            }
        }
        if (worldGuardBridge != null && spawner != null
                && !CityPermissions.isAdmin(spawner)
                && !worldGuardBridge.isSpawnAllowed(location)) {
            spawner.sendMessage(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage()
                    .deserialize("<red>Vehicle spawning is disabled in this region."));
            return Optional.empty();
        }
        if (spawner != null && !CityPermissions.isAdmin(spawner)) {
            UUID limitOwner = ownedVehicle.getOwnerUuid() != null ? ownedVehicle.getOwnerUuid() : spawner.getUniqueId();
            Player ownerPlayer = Bukkit.getServer() != null ? Bukkit.getPlayer(limitOwner) : null;
            int limit = CityPermissions.resolveActiveVehicleLimit(
                    ownerPlayer != null ? ownerPlayer : spawner,
                    defaultActiveVehicleLimit);
            if (limit < Integer.MAX_VALUE) {
                long activeOwned = countActiveOwnedVehicles(limitOwner, ownedVehicle.getVehicleUuid());
                if (activeOwned >= limit) {
                    boolean self = limitOwner.equals(spawner.getUniqueId());
                    spawner.sendMessage(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage()
                            .deserialize(self
                                    ? "<red>You already have <yellow>" + activeOwned + "/" + limit + "</yellow> active vehicles spawned. Return one to your garage first."
                                    : "<red>The owner already has <yellow>" + activeOwned + "/" + limit + "</yellow> active vehicles spawned."));
                    return Optional.empty();
                }
            }
        }
        if (activeByVehicleUuid.containsKey(ownedVehicle.getVehicleUuid())) {
            despawnVehicleInternal(ownedVehicle.getVehicleUuid(), VehicleDespawnEvent.DespawnReason.RETURNED_TO_GARAGE, false, true);
        }

        VehicleTemplate template = getTemplate(ownedVehicle.getTemplateId()).orElse(null);
        if (template == null) {
            String missingId = ownedVehicle.getTemplateId() != null ? ownedVehicle.getTemplateId() : "null";
            if (plugin != null) {
                plugin.getLogger().warning("Refused to spawn orphaned vehicle " + ownedVehicle.getVehicleUuid()
                        + " (missing template '" + missingId + "'). Run /cvadmin doctor.");
            }
            if (spawner != null) {
                spawner.sendMessage(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage()
                        .deserialize("<red>Cannot spawn vehicle: model template <yellow>"
                                + com.cityvehicles.message.MessageService.escape(missingId)
                                + "</yellow> is missing. Please contact staff (/cvadmin doctor)."));
            }
            return Optional.empty();
        }

        VehiclePreSpawnEvent preEvent = new VehiclePreSpawnEvent(ownedVehicle, template, spawner, location);
        Bukkit.getPluginManager().callEvent(preEvent);
        if (preEvent.isCancelled()) {
            return Optional.empty();
        }

        Location targetLoc = preEvent.getSpawnLocation();
        if (targetLoc.getWorld() != null) {
            Location clearLoc = findClearSpawnLocation(targetLoc, template);
            if (clearLoc == null) {
                if (spawner != null) {
                    spawner.sendMessage(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage()
                            .deserialize("<red>⚠ Not enough clear space to spawn <gold>"
                                    + com.cityvehicles.message.MessageService.escape(template.displayName())
                                    + "</gold> here (blocked by walls or ceiling)."));
                }
                return Optional.empty();
            }
            targetLoc = clearLoc;
        }
        if (ownedVehicle.isPersistentSpawn()) {
            ownedVehicle.rememberParkedAt(targetLoc);
        }
        updatePersistentChunkIndex(ownedVehicle);

        ActiveVehicle active = new ActiveVehicle(ownedVehicle, template, targetLoc);
        renderer.spawnRenderEntities(active);

        activeByVehicleUuid.put(active.getVehicleUuid(), active);
        for (UUID entityUuid : active.getAllSpawnedEntityUuids()) {
            activeByEntityUuid.put(entityUuid, active);
        }

        Bukkit.getPluginManager().callEvent(new VehicleSpawnedEvent(active, spawner));
        return Optional.of(active);
    }

    /**
     * Pure testable AABB clearance check over a vehicle's footprint at low, mid, and roof heights.
     */
    public static boolean isBoxClear(
            java.util.function.Predicate<int[]> isSolidBlock,
            double centerX,
            double baseY,
            double centerZ,
            double halfWidth,
            double halfLength,
            double bodyHeight
    ) {
        if (isSolidBlock == null) return true;
        double hw = Math.max(0.3, halfWidth * 0.85);
        double hl = Math.max(0.4, halfLength * 0.85);
        double h = Math.max(1.2, bodyHeight);
        double[] ys = {baseY + 0.35, baseY + h * 0.55, baseY + h - 0.15};
        double[] xs = {centerX - hw, centerX, centerX + hw};
        double[] zs = {centerZ - hl, centerZ, centerZ + hl};
        for (double y : ys) {
            int by = (int) Math.floor(y);
            for (double x : xs) {
                int bx = (int) Math.floor(x);
                for (double z : zs) {
                    int bz = (int) Math.floor(z);
                    if (isSolidBlock.test(new int[]{bx, by, bz})) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** Tries the requested location and small horizontal nudges before refusing a spawn inside walls/ceilings. */
    public Location findClearSpawnLocation(Location requested, VehicleTemplate template) {
        if (requested == null || requested.getWorld() == null || template == null) {
            return requested;
        }
        org.bukkit.World world = requested.getWorld();
        double hw = template.stats().hitboxWidth() * 0.5;
        double hl = template.stats().hitboxLength() * 0.5;
        double h = template.stats().hitboxHeight();
        java.util.function.Predicate<int[]> solidCheck = coords -> {
            org.bukkit.block.Block b = world.getBlockAt(coords[0], coords[1], coords[2]);
            return !b.isPassable() && b.getType().isSolid();
        };
        double yawRad = Math.toRadians(-requested.getYaw());
        double fx = Math.sin(yawRad);
        double fz = Math.cos(yawRad);
        double rx = Math.cos(yawRad);
        double rz = -Math.sin(yawRad);
        double[][] nudges = {
                {0, 0}, {1.2, 0}, {-1.2, 0}, {0, 1.2}, {0, -1.2},
                {2.0, 0}, {0, 2.0}, {0, -2.0}
        };
        for (double[] n : nudges) {
            double cx = requested.getX() + fx * n[0] + rx * n[1];
            double cz = requested.getZ() + fz * n[0] + rz * n[1];
            if (isBoxClear(solidCheck, cx, requested.getY(), cz, hw, hl, h)) {
                return new Location(world, cx, requested.getY(), cz, requested.getYaw(), requested.getPitch());
            }
        }
        return null;
    }

    /** Spawns a non-persistent transient vehicle (autonomous transit shuttle or ambient NPC traffic) with zero DB writes. */
    public ActiveVehicle spawnTransientVehicle(OwnedVehicle ownedVehicle, VehicleTemplate template, Location spawnLoc) {
        ActiveVehicle active = new ActiveVehicle(ownedVehicle, template, spawnLoc);
        renderer.spawnRenderEntities(active);
        activeByVehicleUuid.put(active.getVehicleUuid(), active);
        for (UUID entityUuid : active.getAllSpawnedEntityUuids()) {
            activeByEntityUuid.put(entityUuid, active);
        }
        return active;
    }

    /** Removes a transient vehicle spawned via {@link #spawnTransientVehicle} cleanly. */
    public void removeTransientVehicle(UUID vehicleUuid) {
        ActiveVehicle active = activeByVehicleUuid.remove(vehicleUuid);
        if (active == null) return;
        for (UUID playerUuid : new ArrayList<>(active.getSeatedPlayers().values())) {
            activeByPlayerUuid.remove(playerUuid);
            Player p = Bukkit.getPlayer(playerUuid);
            if (p != null) {
                p.leaveVehicle();
            }
        }
        for (UUID entityUuid : active.getAllSpawnedEntityUuids()) {
            activeByEntityUuid.remove(entityUuid);
        }
        if (headlightManager != null) {
            headlightManager.clearHeadlights(vehicleUuid);
        }
        if (visibilityCuller != null) {
            visibilityCuller.clearVehicle(vehicleUuid);
        }
        renderer.destroy(active);
        active.removeAllEntities();
    }

    /**
     * Explicitly stores a vehicle back into its garage, clearing {@code persistentSpawn}.
     */
    @Override
    public boolean despawnVehicle(UUID vehicleUuid) {
        return despawnVehicleInternal(vehicleUuid, VehicleDespawnEvent.DespawnReason.RETURNED_TO_GARAGE, true, false);
    }

    /**
     * Non-cancellable internal despawn used by world unload, chunk unload, impound, P2P sales, and contract termination.
     */
    public boolean forceDespawnVehicle(UUID vehicleUuid, VehicleDespawnEvent.DespawnReason reason, boolean clearPersistentFlag) {
        return despawnVehicleInternal(vehicleUuid, reason, clearPersistentFlag, true);
    }

    /**
     * Unloads a vehicle's transient entities when its chunk unloads, preserving {@code persistentSpawn}
     * so it respawns automatically when the chunk loads again.
     */
    public void unloadVehicleOnChunkUnload(UUID vehicleUuid) {
        despawnVehicleInternal(vehicleUuid, VehicleDespawnEvent.DespawnReason.CHUNK_UNLOADED, false, true);
    }

    private boolean despawnVehicleInternal(UUID vehicleUuid, VehicleDespawnEvent.DespawnReason reason, boolean clearPersistentFlag, boolean force) {
        ActiveVehicle active = activeByVehicleUuid.get(vehicleUuid);
        if (active == null) return false;

        VehicleDespawnEvent event = new VehicleDespawnEvent(active, reason);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled() && !force && reason != VehicleDespawnEvent.DespawnReason.CHUNK_UNLOADED) {
            return false;
        }

        // Cleanly unhitch any towing links
        clearTowLinks(active);

        active.closeAndSyncTrunk();
        OwnedVehicle ov = active.getOwnedVehicle();
        if (clearPersistentFlag && !active.isShowroomDisplay()) {
            ov.setPersistentSpawn(false);
        } else if (ov.isPersistentSpawn()) {
            ov.rememberParkedAt(active.getLocation());
        }
        updatePersistentChunkIndex(ov);

        // Safely unload & re-cuff any escorted prisoners before removing vehicle seat entities
        var prisonerGroups = active.popAllEscortedPrisoners();
        var policeBridge = CityPermissions.getPoliceBridge();
        if (!prisonerGroups.isEmpty() && policeBridge != null) {
            for (var entry : prisonerGroups.entrySet()) {
                Player officer = Bukkit.getPlayer(entry.getKey());
                for (UUID prisonerUuid : entry.getValue()) {
                    Player prisoner = Bukkit.getPlayer(prisonerUuid);
                    if (prisoner != null && prisoner.isOnline()) {
                        prisoner.leaveVehicle();
                        if (officer != null && officer.isOnline()) {
                            prisoner.teleport(officer.getLocation());
                            policeBridge.recuffSuspect(officer, prisoner);
                        }
                    }
                }
            }
        }

        for (UUID playerUuid : active.getSeatedPlayers().values()) {
            activeByPlayerUuid.remove(playerUuid);
        }
        for (UUID entityUuid : active.getAllSpawnedEntityUuids()) {
            activeByEntityUuid.remove(entityUuid);
        }
        if (visibilityCuller != null) {
            visibilityCuller.clearVehicle(vehicleUuid);
        }
        renderer.destroy(active);
        active.removeAllEntities();
        activeByVehicleUuid.remove(vehicleUuid);

        if (!active.isShowroomDisplay() && !active.isTestDrive() && !active.isAmbientTraffic() && !active.isAutonomousTransit()) {
            database.queueSaveVehicle(ov);
        }
        return true;
    }

    public void clearTowLinks(ActiveVehicle vehicle) {
        if (vehicle.getTowedVehicleUuid() != null) {
            ActiveVehicle towed = activeByVehicleUuid.get(vehicle.getTowedVehicleUuid());
            if (towed != null) {
                towed.setTowingVehicleUuid(null);
                towed.setBodyPitchDeg(0f);
                towed.setBodyRollDeg(0f);
                towed.markRenderDirty();
            }
            vehicle.setTowedVehicleUuid(null);
            vehicle.setTowLoadProgress(0f);
            vehicle.setTowUnloading(false);
        }
        if (vehicle.getTowingVehicleUuid() != null) {
            ActiveVehicle tower = activeByVehicleUuid.get(vehicle.getTowingVehicleUuid());
            if (tower != null) {
                tower.setTowedVehicleUuid(null);
                tower.setTowLoadProgress(0f);
                tower.setTowUnloading(false);
            }
            vehicle.setTowingVehicleUuid(null);
            vehicle.setBodyPitchDeg(0f);
            vehicle.setBodyRollDeg(0f);
            vehicle.markRenderDirty();
        }
    }

    private static String chunkKey(String worldName, int cx, int cz) {
        return worldName + ":" + cx + ":" + cz;
    }

    /** Keeps the O(1) persistent parked-vehicle chunk index synchronized with {@code ov}'s parked coordinates. */
    public void updatePersistentChunkIndex(OwnedVehicle ov) {
        if (ov == null) return;
        UUID vid = ov.getVehicleUuid();
        String newKey = null;
        if (ov.isPersistentSpawn() && !ov.isImpounded() && ov.getPersistentWorld() != null) {
            int cx = Location.locToBlock(ov.getPersistentX()) >> 4;
            int cz = Location.locToBlock(ov.getPersistentZ()) >> 4;
            newKey = chunkKey(ov.getPersistentWorld(), cx, cz);
        }
        String oldKey = persistentChunkKeyByVehicle.get(vid);
        if (java.util.Objects.equals(oldKey, newKey)) {
            return;
        }
        if (oldKey != null) {
            java.util.Set<UUID> oldSet = persistentChunkIndex.get(oldKey);
            if (oldSet != null) {
                oldSet.remove(vid);
                if (oldSet.isEmpty()) {
                    persistentChunkIndex.remove(oldKey, oldSet);
                }
            }
        }
        if (newKey != null) {
            persistentChunkKeyByVehicle.put(vid, newKey);
            persistentChunkIndex.computeIfAbsent(newKey, k -> ConcurrentHashMap.newKeySet()).add(vid);
        } else {
            persistentChunkKeyByVehicle.remove(vid);
        }
    }

    public void removePersistentChunkIndex(UUID vehicleUuid) {
        if (vehicleUuid == null) return;
        String oldKey = persistentChunkKeyByVehicle.remove(vehicleUuid);
        if (oldKey != null) {
            java.util.Set<UUID> oldSet = persistentChunkIndex.get(oldKey);
            if (oldSet != null) {
                oldSet.remove(vehicleUuid);
                if (oldSet.isEmpty()) {
                    persistentChunkIndex.remove(oldKey, oldSet);
                }
            }
        }
    }

    /** Counts persistent parked vehicles currently sleeping on disk/memory in unloaded chunks. */
    public int countUnloadedPersistentVehicles() {
        int count = 0;
        for (UUID vid : persistentChunkKeyByVehicle.keySet()) {
            if (!activeByVehicleUuid.containsKey(vid)) {
                count++;
            }
        }
        return count;
    }

    /** Returns indexed persistent vehicle UUIDs for a chunk (O(1) lookup, useful for tests & diagnostics). */
    public java.util.Set<UUID> getIndexedPersistentVehiclesInChunk(String worldName, int cx, int cz) {
        java.util.Set<UUID> set = persistentChunkIndex.get(chunkKey(worldName, cx, cz));
        return set == null ? java.util.Set.of() : java.util.Collections.unmodifiableSet(set);
    }

    /** Respawns any persistent-parked vehicles belonging to the newly loaded chunk in O(1) time. */
    public void spawnPersistentVehiclesInChunk(Chunk chunk) {
        if (chunk == null) return;
        java.util.Set<UUID> ids = persistentChunkIndex.get(chunkKey(chunk.getWorld().getName(), chunk.getX(), chunk.getZ()));
        if (ids == null || ids.isEmpty()) return;

        for (UUID vid : new ArrayList<>(ids)) {
            if (activeByVehicleUuid.containsKey(vid)) continue;
            OwnedVehicle ov = ownedVehicles.get(vid);
            if (ov == null || !ov.isPersistentSpawn() || ov.isImpounded() || ov.getPersistentWorld() == null) {
                removePersistentChunkIndex(vid);
                continue;
            }
            Location loc = new Location(chunk.getWorld(), ov.getPersistentX(), ov.getPersistentY(), ov.getPersistentZ(), ov.getPersistentYaw(), 0f);
            spawnVehicle(ov, loc, null);
        }
    }

    /** Spawns persistent-parked vehicles situated in chunks that are already loaded on server startup. */
    public int spawnPersistentVehiclesInLoadedChunks() {
        int count = 0;
        for (OwnedVehicle ov : ownedVehicles.values()) {
            if (!ov.isPersistentSpawn() || ov.isImpounded() || ov.getPersistentWorld() == null) continue;
            if (activeByVehicleUuid.containsKey(ov.getVehicleUuid())) continue;
            World world = Bukkit.getWorld(ov.getPersistentWorld());
            if (world == null) continue;
            int cx = Location.locToBlock(ov.getPersistentX()) >> 4;
            int cz = Location.locToBlock(ov.getPersistentZ()) >> 4;
            if (world.isChunkLoaded(cx, cz)) {
                Location loc = new Location(world, ov.getPersistentX(), ov.getPersistentY(), ov.getPersistentZ(), ov.getPersistentYaw(), 0f);
                if (spawnVehicle(ov, loc, null).isPresent()) {
                    count++;
                }
            }
        }
        return count;
    }

    public void despawnAllForShutdown() {
        for (UUID uuid : activeByVehicleUuid.keySet().stream().toList()) {
            ActiveVehicle active = activeByVehicleUuid.remove(uuid);
            if (active != null) {
                active.closeAndSyncTrunk();
                OwnedVehicle ov = active.getOwnedVehicle();
                if (ov.isPersistentSpawn()) {
                    ov.rememberParkedAt(active.getLocation());
                }
                renderer.destroy(active);
                active.removeAllEntities();
            }
        }
        activeByEntityUuid.clear();
        activeByPlayerUuid.clear();
        database.shutdownAndFlush(ownedVehicles.values(), garages.values());
    }

    @Override
    public boolean seatPassenger(ActiveVehicle vehicle, Player passenger, int seatIndex, boolean lockSeat) {
        if (vehicle.isShowroomDisplay()) return false;
        if (vehicle.getSeatedPlayers().containsKey(seatIndex)) return false;

        SeatSpec targetSeat = null;
        for (SeatSpec s : vehicle.getTemplate().seats()) {
            if (s.index() == seatIndex) {
                targetSeat = s;
                break;
            }
        }
        if (!lockSeat) {
            var pb = CityPermissions.getPoliceBridge();
            if (pb != null && pb.isCuffed(passenger.getUniqueId())) {
                return false;
            }
        }
        if (!lockSeat && targetSeat != null && !CityPermissions.canEnterSeat(passenger, vehicle.getTemplate(), targetSeat.driver())) {
            return false;
        }
        if (!lockSeat && targetSeat != null && targetSeat.driver() && !vehicle.isTestDrive()) {
            Garage garage = getGarage(vehicle.getOwnedVehicle().getGarageName()).orElse(null);
            boolean allowed = CityPermissions.canDriveOwnedVehicle(passenger, vehicle.getOwnedVehicle(), garage);
            if (!allowed && CityPermissions.isKeysGrantDriving() && itemManager != null
                    && itemManager.playerHoldsValidKey(passenger, vehicle.getOwnedVehicle())) {
                var policy = CityPermissions.getAccessPolicy();
                Boolean override = policy != null ? policy.overrideDrive(passenger, vehicle.getOwnedVehicle()) : null;
                allowed = override == null || override;
            }
            if (!allowed) {
                return false;
            }
        }

        VehicleEnterEvent enterEvent = new VehicleEnterEvent(vehicle, passenger, seatIndex);
        Bukkit.getPluginManager().callEvent(enterEvent);
        if (enterEvent.isCancelled()) return false;

        Entity mount = targetSeat != null ? renderer.ensureSeatMount(vehicle, targetSeat) : null;
        if (mount == null) return false;
        activeByEntityUuid.put(mount.getUniqueId(), vehicle);

        renderer.playDoorAnimation(vehicle, true);
        passenger.getWorld().playSound(vehicle.getLocation(), Sound.BLOCK_IRON_DOOR_OPEN, 0.7f, 1.2f);

        mount.addPassenger(passenger);
        vehicle.getSeatedPlayers().put(seatIndex, passenger.getUniqueId());
        vehicle.touchOccupied();
        vehicle.setSeatLocked(seatIndex, lockSeat);
        activeByPlayerUuid.put(passenger.getUniqueId(), vehicle);
        if (targetSeat != null && targetSeat.driver()) {
            sendDriverControlHint(passenger, vehicle.getTemplate().category());
        }
        // Auto-load any cuffed suspect escorted by this police officer into an open locked rear seat
        if (!lockSeat && CityPermissions.isPolice(passenger)) {
            var pb = CityPermissions.getPoliceBridge();
            if (pb != null && pb.isAvailable()) {
                pb.getEscortedSuspect(passenger).ifPresent(suspect -> {
                    if (!suspect.equals(passenger) && !activeByPlayerUuid.containsKey(suspect.getUniqueId())) {
                        pb.detachCuffedForVehicle(suspect);
                        if (seatPrisonerInRear(vehicle, suspect)) {
                            vehicle.trackEscortedPrisoner(passenger.getUniqueId(), suspect.getUniqueId());
                            passenger.sendMessage(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage().deserialize("<gold>🚓 Auto-loaded handcuffed suspect <white>" + suspect.getName() + "</white> into the locked rear seat."));
                            suspect.sendMessage(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage().deserialize("<red>🔒 You were placed in the locked back seat of the police vehicle."));
                        } else {
                            pb.recuffSuspect(passenger, suspect);
                            passenger.sendMessage(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage().deserialize("<yellow>No open rear seat for handcuffed suspect <white>" + suspect.getName() + "</white>."));
                        }
                    }
                });
            }
        }
        return true;
    }

    private void sendDriverControlHint(Player driver, com.cityvehicles.model.VehicleCategory category) {
        if (driver == null || category == null) return;
        if (prefsManager != null && !prefsManager.isShowControlHints(driver.getUniqueId())) {
            return;
        }
        String key = switch (category) {
            case CAR -> "hint-car";
            case BIKE -> "hint-bike";
            case HELICOPTER -> "hint-helicopter";
            case PLANE -> "hint-plane";
            case BOAT, HOVERCRAFT -> "hint-boat";
            case FORKLIFT -> "hint-forklift";
            case SUBMARINE -> "hint-submarine";
            case TANK -> "hint-tank";
            default -> null;
        };
        if (key == null) return;
        String fallback = switch (category) {
            case CAR -> "<aqua>🚗 Driving Controls: <white>[W/S]</white> Drive/Brake · <white>[A/D]</white> Steer · <white>[Space]</white> Drift · <white>[Shift]</white> Exit";
            case BIKE -> "<aqua>🏍 Bike Controls: <white>[W/S]</white> Throttle/Brake · <white>[A/D]</white> Lean & Steer · <white>[Shift]</white> Exit";
            case HELICOPTER -> "<aqua>🚁 Helicopter Controls: <white>[W]</white> Fly · <white>[Space]</white> Climb · <white>[S]</white> Brake/Descend · <white>[Shift]</white> Exit";
            case PLANE -> "<aqua>✈ Plane Controls: <white>[W]</white> Throttle · <white>[Space]</white> Climb (above liftoff) · <white>[S]</white> Brake/Descend · <white>[Shift]</white> Exit";
            case BOAT, HOVERCRAFT -> "<aqua>🚤 Marine Controls: <white>[W/S]</white> Throttle/Brake · <white>[A/D]</white> Steer · <white>[Shift]</white> Exit";
            case FORKLIFT -> "<aqua>🚜 Forklift Controls: <white>[W/S]</white> Drive · <white>[Space/Ctrl]</white> Raise/Lower Forks · <white>[Shift]</white> Exit";
            case SUBMARINE -> "<aqua>🤿 Submarine Controls: <white>[W/S]</white> Drive · <white>[Space/Ctrl]</white> Surface/Dive · <white>[Shift]</white> Exit";
            case TANK -> "<aqua>🛡 Tank Controls: <white>[W/S]</white> Drive · <white>[A/D]</white> Pivot · <white>[Shift]</white> Exit";
            default -> "";
        };
        com.cityvehicles.message.MessageService.sendOrFallback(messageService, driver, key, Map.of(), fallback);
    }

    public boolean seatInNextAvailableSeat(ActiveVehicle vehicle, Player passenger) {
        var pb = CityPermissions.getPoliceBridge();
        if (pb != null && pb.isCuffed(passenger.getUniqueId())) {
            return false;
        }
        Garage garage = getGarage(vehicle.getOwnedVehicle().getGarageName()).orElse(null);
        boolean canOwnDrive = vehicle.isTestDrive() || CityPermissions.canDriveOwnedVehicle(passenger, vehicle.getOwnedVehicle(), garage);
        if (!canOwnDrive && CityPermissions.isKeysGrantDriving() && itemManager != null
                && itemManager.playerHoldsValidKey(passenger, vehicle.getOwnedVehicle())) {
            var policy = CityPermissions.getAccessPolicy();
            Boolean override = policy != null ? policy.overrideDrive(passenger, vehicle.getOwnedVehicle()) : null;
            canOwnDrive = override == null || override;
        }
        for (SeatSpec seat : vehicle.getTemplate().seats()) {
            if (vehicle.getSeatedPlayers().containsKey(seat.index())) continue;
            if (seat.driver() && !canOwnDrive) continue;
            if (CityPermissions.canEnterSeat(passenger, vehicle.getTemplate(), seat.driver())) {
                return seatPassenger(vehicle, passenger, seat.index(), false);
            }
        }
        return false;
    }

    /** Seats a cuffed suspect into an open locked non-driver seat of a vehicle. */
    public boolean seatPrisonerInRear(ActiveVehicle vehicle, Player suspect) {
        if (vehicle == null || suspect == null) return false;
        for (SeatSpec seat : vehicle.getTemplate().seats()) {
            if (!seat.driver() && !vehicle.getSeatedPlayers().containsKey(seat.index())) {
                return seatPassenger(vehicle, suspect, seat.index(), true);
            }
        }
        return false;
    }

    /** Seats a player in the next open non-driver seat (used for rideable ambient taxis/buses and autonomous shuttles). */
    public boolean seatAsPassengerOnly(ActiveVehicle vehicle, Player passenger) {
        for (SeatSpec seat : vehicle.getTemplate().seats()) {
            if (!seat.driver() && !vehicle.getSeatedPlayers().containsKey(seat.index())) {
                return seatPassenger(vehicle, passenger, seat.index(), false);
            }
        }
        return false;
    }

    public void handlePassengerDismount(ActiveVehicle vehicle, Player passenger) {
        activeByPlayerUuid.remove(passenger.getUniqueId());
        List<Integer> vacatedSeats = new ArrayList<>();
        vehicle.getSeatedPlayers().entrySet().removeIf(e -> {
            if (e.getValue().equals(passenger.getUniqueId())) {
                vacatedSeats.add(e.getKey());
                return true;
            }
            return false;
        });
        for (int seatIndex : vacatedSeats) {
            UUID removedMountId = renderer.removeSeatMount(vehicle, seatIndex);
            if (removedMountId != null) {
                activeByEntityUuid.remove(removedMountId);
            }
        }
        vehicle.touchOccupied();
        if (vehicle.getDriverUuid() == null) {
            vehicle.setBraking(false);
            vehicle.clearCruiseControl();
        }
        if (vehicle.getSeatedPlayers().isEmpty()) {
            vehicle.getOwnedVehicle().setActiveRadioStation(null);
        }
        renderer.playDoorAnimation(vehicle, false);
    }

    /**
     * Returns abandoned empty player vehicles to their garage after {@code idleTimeoutMs}.
     * Skips showroom displays, transit/traffic vehicles, occupied cars, and vehicles loaded on a flatbed.
     */
    public int cleanupIdleVehicles(long idleTimeoutMs) {
        if (idleTimeoutMs <= 0L) return 0;
        long now = System.currentTimeMillis();
        List<UUID> toDespawn = new ArrayList<>();
        for (ActiveVehicle av : activeByVehicleUuid.values()) {
            if (av.isShowroomDisplay() || av.isAutonomousTransit() || av.isAmbientTraffic()) continue;
            if (av.getTowingVehicleUuid() != null || !av.getSeatedPlayers().isEmpty()) continue;
            if (now - av.getLastOccupiedAtMs() >= idleTimeoutMs) {
                toDespawn.add(av.getVehicleUuid());
            }
        }
        for (UUID id : toDespawn) {
            despawnVehicleInternal(id, VehicleDespawnEvent.DespawnReason.RETURNED_TO_GARAGE, true, false);
        }
        return toDespawn.size();
    }

    /** Pure testable selector for parked player vehicles whose owner stayed offline past {@code graceMs}. */
    public static List<UUID> findDisconnectExpiredVehicleUuids(
            Collection<ActiveVehicle> active,
            Map<UUID, Long> disconnectedAt,
            long graceMs,
            long nowMs
    ) {
        if (active == null || active.isEmpty() || disconnectedAt == null || disconnectedAt.isEmpty() || graceMs <= 0L) {
            return List.of();
        }
        List<UUID> expired = new ArrayList<>();
        for (ActiveVehicle av : active) {
            if (av == null || av.isShowroomDisplay() || av.isAutonomousTransit() || av.isAmbientTraffic() || av.isTestDrive()) {
                continue;
            }
            if (av.getTowingVehicleUuid() != null || !av.getSeatedPlayers().isEmpty()) {
                continue;
            }
            UUID ownerId = av.getOwnedVehicle().getOwnerUuid();
            if (ownerId == null) continue;
            Long offAt = disconnectedAt.get(ownerId);
            if (offAt != null && (nowMs - offAt) >= graceMs) {
                expired.add(av.getVehicleUuid());
            }
        }
        return expired;
    }

    /** Stores empty personal vehicles belonging to owners who have been offline past {@code graceMs}. */
    public int cleanupDisconnectedOwnerVehicles(long graceMs) {
        if (graceMs <= 0L || ownerDisconnectedAtMs.isEmpty()) return 0;
        long now = System.currentTimeMillis();
        List<UUID> expired = findDisconnectExpiredVehicleUuids(activeByVehicleUuid.values(), ownerDisconnectedAtMs, graceMs, now);
        for (UUID id : expired) {
            ActiveVehicle av = activeByVehicleUuid.get(id);
            UUID ownerId = av != null ? av.getOwnedVehicle().getOwnerUuid() : null;
            if (despawnVehicleInternal(id, VehicleDespawnEvent.DespawnReason.RETURNED_TO_GARAGE, true, false) && ownerId != null) {
                autoStoredCountsByOwner.merge(ownerId, 1, Integer::sum);
                if (countActiveOwnedVehicles(ownerId) == 0) {
                    ownerDisconnectedAtMs.remove(ownerId);
                }
            }
        }
        // Prune owners who have no remaining active vehicles
        ownerDisconnectedAtMs.keySet().removeIf(ownerId -> countActiveOwnedVehicles(ownerId) == 0);
        return expired.size();
    }

    /** Pure testable selector for active vehicles residing in {@code worldName}. */
    public static List<UUID> findVehicleUuidsInWorld(Collection<ActiveVehicle> active, String worldName) {
        if (active == null || active.isEmpty() || worldName == null || worldName.isBlank()) {
            return List.of();
        }
        List<UUID> out = new ArrayList<>();
        for (ActiveVehicle av : active) {
            if (av == null || av.getLocation() == null || av.getLocation().getWorld() == null) continue;
            if (worldName.equalsIgnoreCase(av.getLocation().getWorld().getName())) {
                out.add(av.getVehicleUuid());
            }
        }
        return out;
    }

    /** Cleanly despawns all active vehicles in an unloading world while preserving persistent parked flags. */
    public int despawnVehiclesInWorld(String worldName) {
        List<UUID> ids = findVehicleUuidsInWorld(activeByVehicleUuid.values(), worldName);
        for (UUID id : ids) {
            despawnVehicleInternal(id, VehicleDespawnEvent.DespawnReason.CHUNK_UNLOADED, false, true);
        }
        return ids.size();
    }

    @Override
    public void setSeatLocked(ActiveVehicle vehicle, int seatIndex, boolean locked) {
        vehicle.setSeatLocked(seatIndex, locked);
    }

    @Override
    public void setWheelClamped(OwnedVehicle vehicle, boolean clamped) {
        vehicle.setWheelClamped(clamped);
        database.queueSaveVehicle(vehicle);
        if (renderer != null) {
            getActiveVehicle(vehicle.getVehicleUuid()).ifPresent(av -> renderer.syncClampBadge(av, true));
        }
    }

    @Override
    public void impoundVehicle(OwnedVehicle vehicle, String reason) {
        impoundVehicle(vehicle, reason, 0L, null);
    }

    public void impoundVehicle(OwnedVehicle vehicle, String reason, long holdUntilMs, String zoneId) {
        forceDespawnVehicle(vehicle.getVehicleUuid(), VehicleDespawnEvent.DespawnReason.IMPOUNDED, true);
        vehicle.setImpounded(true);
        vehicle.setImpoundReason(reason != null ? reason : "Impounded by Police");
        vehicle.setImpoundedAtMs(System.currentTimeMillis());
        vehicle.setImpoundHoldUntilMs(holdUntilMs);
        vehicle.setImpoundZoneId(zoneId);
        removePersistentChunkIndex(vehicle.getVehicleUuid());
        database.queueSaveVehicle(vehicle);
    }

    @Override
    public void releaseFromImpound(OwnedVehicle vehicle) {
        vehicle.setImpounded(false);
        vehicle.setImpoundReason(null);
        vehicle.setImpoundedAtMs(0L);
        vehicle.setImpoundHoldUntilMs(0L);
        vehicle.setImpoundZoneId(null);
        vehicle.setWheelClamped(false);
        database.queueSaveVehicle(vehicle);
    }

    /** Computes impound release fee: baseFee + floor(daysHeld) * dailyFee. */
    public static double computeImpoundReleaseFee(OwnedVehicle ov, double baseFee, double dailyFee, long nowMs) {
        double base = Math.max(0.0, baseFee);
        if (ov == null || ov.getImpoundedAtMs() <= 0L || dailyFee <= 0.0) {
            return base;
        }
        long elapsedMs = Math.max(0L, nowMs - ov.getImpoundedAtMs());
        long days = elapsedMs / 86_400_000L;
        return Math.round((base + days * dailyFee) * 100.0) / 100.0;
    }

    @Override
    public void setSirensEnabled(ActiveVehicle vehicle, boolean enabled) {
        vehicle.getOwnedVehicle().setSirensEnabled(enabled);
    }

    @Override
    public Optional<ActiveVehicle> spawnShowroomVehicle(String templateId, Location location, int paintRgb, double price) {
        Optional<VehicleTemplate> tplOpt = getTemplate(templateId);
        if (tplOpt.isEmpty()) return Optional.empty();

        OwnedVehicle dummy = new OwnedVehicle(UUID.randomUUID(), tplOpt.get().id(), null);
        dummy.setPaintRgb(paintRgb);
        dummy.setCustomName("Showroom: " + tplOpt.get().displayName());

        ActiveVehicle active = new ActiveVehicle(dummy, tplOpt.get(), location);
        active.setShowroomDisplay(true);
        active.setShowroomPrice(price);
        renderer.spawnRenderEntities(active);

        activeByVehicleUuid.put(active.getVehicleUuid(), active);
        for (UUID entityUuid : active.getAllSpawnedEntityUuids()) {
            activeByEntityUuid.put(entityUuid, active);
        }
        return Optional.of(active);
    }

    @Override
    public Optional<Garage> getGarage(String garageName) {
        if (garageName == null) return Optional.empty();
        return Optional.ofNullable(garages.get(garageName.toLowerCase(Locale.ROOT)));
    }

    public VehicleRenderer getRenderer() {
        return renderer;
    }
}
