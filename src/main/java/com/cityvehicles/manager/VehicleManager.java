package com.cityvehicles.manager;

import com.cityvehicles.api.VehiclesAPI;
import com.cityvehicles.api.event.VehicleDespawnEvent;
import com.cityvehicles.api.event.VehicleEnterEvent;
import com.cityvehicles.api.event.VehiclePreSpawnEvent;
import com.cityvehicles.api.event.VehicleSpawnedEvent;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.render.VehicleRenderer;
import com.cityvehicles.storage.DatabaseManager;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.sql.SQLException;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Central manager implementing {@link VehiclesAPI} with O(1) entity lookups, garage management,
 * vehicle lifecycle, prisoner seat locking, police wheel clamps, impounding, and showroom displays.
 */
public class VehicleManager implements VehiclesAPI {

    private final DatabaseManager database;
    private final VehicleRenderer renderer;

    private final Map<String, VehicleTemplate> templates = new ConcurrentHashMap<>();
    private final Map<UUID, OwnedVehicle> ownedVehicles = new ConcurrentHashMap<>();
    private final Map<String, Garage> garages = new ConcurrentHashMap<>();
    /** Personal garage per owner, so migrated garages named after players are found by UUID. */
    private final Map<UUID, Garage> personalGarageByOwner = new ConcurrentHashMap<>();

    // Active runtime vehicle caches
    private final Map<UUID, ActiveVehicle> activeByVehicleUuid = new ConcurrentHashMap<>();
    private final Map<UUID, ActiveVehicle> activeByEntityUuid = new ConcurrentHashMap<>();
    private final Map<UUID, ActiveVehicle> activeByPlayerUuid = new ConcurrentHashMap<>();

    public VehicleManager(DatabaseManager database, VehicleRenderer renderer) {
        this.database = database;
        this.renderer = renderer;
    }

    public void loadFromDatabase() throws SQLException {
        for (Garage g : database.loadAllGarages()) {
            garages.put(g.getName().toLowerCase(), g);
            indexPersonalGarage(g);
        }
        for (OwnedVehicle v : database.loadAllVehicles()) {
            ownedVehicles.put(v.getVehicleUuid(), v);
            if (v.getGarageName() != null) {
                Garage g = garages.get(v.getGarageName().toLowerCase());
                if (g != null) {
                    g.getVehicleUuids().add(v.getVehicleUuid());
                    // VehiclesPlus garages are named after players, so migrated vehicles inherit the garage owner
                    if (v.getOwnerUuid() == null && g.getOwnerUuid() != null && g.isPersonal()) {
                        v.setOwnerUuid(g.getOwnerUuid());
                    }
                }
            }
        }
    }

    public void saveAllToDatabase() {
        for (ActiveVehicle active : activeByVehicleUuid.values()) {
            active.syncTrunkToOwnedVehicle();
        }
        try (var conn = database.getConnection()) {
            database.saveGarageBatch(conn, garages.values());
            database.saveVehicleBatch(conn, ownedVehicles.values());
        } catch (SQLException ignored) {
        }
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
        return Optional.ofNullable(activeByVehicleUuid.get(vehicleUuid));
    }

    @Override
    public Optional<ActiveVehicle> getVehicleForPassenger(Player player) {
        if (player == null) return Optional.empty();
        return Optional.ofNullable(activeByPlayerUuid.get(player.getUniqueId()));
    }

    @Override
    public Optional<OwnedVehicle> getOwnedVehicle(UUID vehicleUuid) {
        return Optional.ofNullable(ownedVehicles.get(vehicleUuid));
    }

    public void registerOwnedVehicle(OwnedVehicle vehicle) {
        ownedVehicles.put(vehicle.getVehicleUuid(), vehicle);
        Garage g = getOrCreatePersonalGarage(vehicle.getOwnerUuid(), vehicle.getGarageName());
        if (g != null) {
            g.getVehicleUuids().add(vehicle.getVehicleUuid());
        }
        try {
            database.saveVehicle(vehicle);
            if (g != null) database.saveGarage(g);
        } catch (SQLException ignored) {
        }
    }

    public void saveOwnedVehicle(OwnedVehicle vehicle) {
        if (vehicle == null) return;
        try {
            database.saveVehicle(vehicle);
        } catch (SQLException ignored) {
        }
    }

    private void indexPersonalGarage(Garage g) {
        if (!g.isPersonal() || g.getOwnerUuid() == null) return;
        // Prefer the garage that actually holds vehicles when an owner has several personal garages
        personalGarageByOwner.merge(g.getOwnerUuid(), g,
                (existing, candidate) -> candidate.getVehicleUuids().size() > existing.getVehicleUuids().size() ? candidate : existing);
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
                ? fallbackName.toLowerCase()
                : (ownerUuid != null ? ownerUuid.toString().toLowerCase() : "server");
        return garages.computeIfAbsent(key, k -> new Garage(
                fallbackName != null ? fallbackName : (ownerUuid != null ? ownerUuid.toString() : "server"),
                "Personal Garage",
                ownerUuid,
                true
        ));
    }

    @Override
    public Optional<VehicleTemplate> getTemplate(String templateId) {
        if (templateId == null) return Optional.empty();
        return Optional.ofNullable(templates.get(templateId.toLowerCase()));
    }

    @Override
    public void registerTemplate(VehicleTemplate template) {
        templates.put(template.id().toLowerCase(), template);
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

    @Override
    public Optional<ActiveVehicle> spawnVehicle(OwnedVehicle ownedVehicle, Location location, Player spawner) {
        if (ownedVehicle.isImpounded()) {
            return Optional.empty();
        }
        // Despawn if already active
        if (activeByVehicleUuid.containsKey(ownedVehicle.getVehicleUuid())) {
            despawnVehicle(ownedVehicle.getVehicleUuid());
        }

        VehicleTemplate template = getTemplate(ownedVehicle.getTemplateId())
                .orElseGet(() -> templates.values().stream().findFirst().orElse(null));
        if (template == null) {
            return Optional.empty();
        }

        VehiclePreSpawnEvent preEvent = new VehiclePreSpawnEvent(ownedVehicle, template, spawner, location);
        Bukkit.getPluginManager().callEvent(preEvent);
        if (preEvent.isCancelled()) {
            return Optional.empty();
        }

        ActiveVehicle active = new ActiveVehicle(ownedVehicle, template, preEvent.getSpawnLocation());
        renderer.spawnRenderEntities(active);

        activeByVehicleUuid.put(active.getVehicleUuid(), active);
        for (UUID entityUuid : active.getAllSpawnedEntityUuids()) {
            activeByEntityUuid.put(entityUuid, active);
        }

        Bukkit.getPluginManager().callEvent(new VehicleSpawnedEvent(active, spawner));
        return Optional.of(active);
    }

    @Override
    public boolean despawnVehicle(UUID vehicleUuid) {
        ActiveVehicle active = activeByVehicleUuid.get(vehicleUuid);
        if (active == null) return false;

        VehicleDespawnEvent event = new VehicleDespawnEvent(active, VehicleDespawnEvent.DespawnReason.RETURNED_TO_GARAGE);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) return false;

        active.syncTrunkToOwnedVehicle();
        for (UUID playerUuid : active.getSeatedPlayers().values()) {
            activeByPlayerUuid.remove(playerUuid);
        }
        for (UUID entityUuid : active.getAllSpawnedEntityUuids()) {
            activeByEntityUuid.remove(entityUuid);
        }
        renderer.destroy(active);
        active.removeAllEntities();
        activeByVehicleUuid.remove(vehicleUuid);

        try {
            database.saveVehicle(active.getOwnedVehicle());
        } catch (SQLException ignored) {
        }
        return true;
    }

    public void despawnAllForShutdown() {
        for (UUID uuid : activeByVehicleUuid.keySet().stream().toList()) {
            ActiveVehicle active = activeByVehicleUuid.remove(uuid);
            if (active != null) {
                active.syncTrunkToOwnedVehicle();
                renderer.destroy(active);
                active.removeAllEntities();
            }
        }
        activeByEntityUuid.clear();
        activeByPlayerUuid.clear();
        saveAllToDatabase();
    }

    @Override
    public boolean seatPassenger(ActiveVehicle vehicle, Player passenger, int seatIndex, boolean lockSeat) {
        if (vehicle.isShowroomDisplay()) return false;
        if (vehicle.getSeatedPlayers().containsKey(seatIndex)) return false;

        VehicleEnterEvent enterEvent = new VehicleEnterEvent(vehicle, passenger, seatIndex);
        Bukkit.getPluginManager().callEvent(enterEvent);
        if (enterEvent.isCancelled()) return false;

        UUID mountUuid = vehicle.getSeatMountUuids().get(seatIndex);
        if (mountUuid == null) return false;
        Entity mount = Bukkit.getEntity(mountUuid);
        if (mount == null) return false;

        renderer.playDoorAnimation(vehicle, true);
        if (passenger.getWorld() != null) {
            passenger.getWorld().playSound(vehicle.getLocation(), Sound.BLOCK_IRON_DOOR_OPEN, 0.7f, 1.2f);
        }

        mount.addPassenger(passenger);
        vehicle.getSeatedPlayers().put(seatIndex, passenger.getUniqueId());
        vehicle.setSeatLocked(seatIndex, lockSeat);
        activeByPlayerUuid.put(passenger.getUniqueId(), vehicle);
        return true;
    }

    public boolean seatInNextAvailableSeat(ActiveVehicle vehicle, Player passenger) {
        // Prefer driver seat (0) if empty, otherwise first open passenger seat
        for (SeatSpec seat : vehicle.getTemplate().seats()) {
            if (!vehicle.getSeatedPlayers().containsKey(seat.index())) {
                return seatPassenger(vehicle, passenger, seat.index(), false);
            }
        }
        return false;
    }

    public void handlePassengerDismount(ActiveVehicle vehicle, Player passenger) {
        activeByPlayerUuid.remove(passenger.getUniqueId());
        vehicle.getSeatedPlayers().entrySet().removeIf(e -> e.getValue().equals(passenger.getUniqueId()));
        renderer.playDoorAnimation(vehicle, false);
    }

    @Override
    public void setSeatLocked(ActiveVehicle vehicle, int seatIndex, boolean locked) {
        vehicle.setSeatLocked(seatIndex, locked);
    }

    @Override
    public void setWheelClamped(OwnedVehicle vehicle, boolean clamped) {
        vehicle.setWheelClamped(clamped);
        try {
            database.saveVehicle(vehicle);
        } catch (SQLException ignored) {
        }
    }

    @Override
    public void impoundVehicle(OwnedVehicle vehicle, String reason) {
        despawnVehicle(vehicle.getVehicleUuid());
        vehicle.setImpounded(true);
        vehicle.setImpoundReason(reason != null ? reason : "Impounded by Police");
        try {
            database.saveVehicle(vehicle);
        } catch (SQLException ignored) {
        }
    }

    @Override
    public void releaseFromImpound(OwnedVehicle vehicle) {
        vehicle.setImpounded(false);
        vehicle.setImpoundReason(null);
        vehicle.setWheelClamped(false);
        try {
            database.saveVehicle(vehicle);
        } catch (SQLException ignored) {
        }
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
        return Optional.ofNullable(garages.get(garageName.toLowerCase()));
    }

    public VehicleRenderer getRenderer() {
        return renderer;
    }
}
