package com.cityvehicles.storage;

import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import org.bukkit.inventory.ItemStack;

import java.lang.reflect.Type;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * Normalized SQLite (WAL mode) persistence layer for CityVehicles with an asynchronous dirty-write queue
 * so gameplay never blocks the Paper main thread on disk I/O.
 */
public class DatabaseManager {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Type ROLES_TYPE = new TypeToken<Map<String, List<String>>>() {}.getType();
    private static final Type MEMBERS_TYPE = new TypeToken<Map<String, String>>() {}.getType();
    private static final Type VEHICLES_LIST_TYPE = new TypeToken<List<String>>() {}.getType();

    private final String jdbcUrl;
    private final Logger logger;
    private final ExecutorService asyncWriter;

    private final Map<UUID, OwnedVehicle> dirtyVehicles = new ConcurrentHashMap<>();
    private final Map<String, Garage> dirtyGarages = new ConcurrentHashMap<>();
    private final Set<UUID> pendingVehicleDeletes = ConcurrentHashMap.newKeySet();
    private final Set<String> pendingGarageDeletes = ConcurrentHashMap.newKeySet();

    public DatabaseManager(Path sqliteFile, Logger logger) {
        this.jdbcUrl = "jdbc:sqlite:" + sqliteFile.toAbsolutePath();
        this.logger = logger;
        this.asyncWriter = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "CityVehicles-SQLite-Writer");
            t.setDaemon(true);
            return t;
        });
    }

    public DatabaseManager(Path sqliteFile) {
        this(sqliteFile, Logger.getLogger("CityVehicles"));
    }

    public Connection getConnection() throws SQLException {
        Connection conn = DriverManager.getConnection(jdbcUrl);
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA busy_timeout = 5000;");
        }
        return conn;
    }

    public void initializeSchema() throws SQLException {
        try (Connection conn = getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA journal_mode=WAL;");
            stmt.execute("PRAGMA synchronous=NORMAL;");

            stmt.execute("""
                CREATE TABLE IF NOT EXISTS cv_vehicles (
                    vehicle_uuid VARCHAR(36) PRIMARY KEY,
                    template_id VARCHAR(64) NOT NULL,
                    owner_uuid VARCHAR(36),
                    garage_name VARCHAR(64),
                    custom_name VARCHAR(128),
                    paint_rgb INTEGER NOT NULL DEFAULT -1,
                    vip_fx_id VARCHAR(32),
                    rim_design_id VARCHAR(64) DEFAULT 'default',
                    license_plate VARCHAR(16),
                    current_fuel REAL NOT NULL DEFAULT 65.0,
                    current_health REAL NOT NULL DEFAULT 200.0,
                    speed_bonus REAL NOT NULL DEFAULT 0.0,
                    fuel_tank_bonus REAL NOT NULL DEFAULT 0.0,
                    acceleration_bonus REAL NOT NULL DEFAULT 0.0,
                    turning_bonus REAL NOT NULL DEFAULT 0.0,
                    locked INTEGER NOT NULL DEFAULT 1,
                    wheel_clamped INTEGER NOT NULL DEFAULT 0,
                    impounded INTEGER NOT NULL DEFAULT 0,
                    impound_reason TEXT,
                    broken INTEGER NOT NULL DEFAULT 0,
                    drifted INTEGER NOT NULL DEFAULT 1,
                    sirens_enabled INTEGER NOT NULL DEFAULT 0,
                    lights_enabled INTEGER NOT NULL DEFAULT 1,
                    active_radio_station VARCHAR(64),
                    trunk_base64 TEXT,
                    persistent_spawn INTEGER NOT NULL DEFAULT 0,
                    persistent_world VARCHAR(64),
                    persistent_x REAL DEFAULT 0.0,
                    persistent_y REAL DEFAULT 0.0,
                    persistent_z REAL DEFAULT 0.0,
                    persistent_yaw REAL DEFAULT 0.0
                );
            """);

            stmt.execute("CREATE INDEX IF NOT EXISTS idx_cv_vehicles_owner ON cv_vehicles(owner_uuid);");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_cv_vehicles_garage ON cv_vehicles(garage_name);");

            // Safe forward migration for existing databases missing newer columns
            String[] migrations = {
                    "ALTER TABLE cv_vehicles ADD COLUMN vip_fx_id VARCHAR(32);",
                    "ALTER TABLE cv_vehicles ADD COLUMN shared_drivers_json TEXT;",
                    "ALTER TABLE cv_vehicles ADD COLUMN rental_expires_at INTEGER NOT NULL DEFAULT 0;",
                    "ALTER TABLE cv_vehicles ADD COLUMN rental_corp_name VARCHAR(64);",
                    "ALTER TABLE cv_vehicles ADD COLUMN leased INTEGER NOT NULL DEFAULT 0;",
                    "ALTER TABLE cv_vehicles ADD COLUMN lease_remaining REAL NOT NULL DEFAULT 0.0;",
                    "ALTER TABLE cv_vehicles ADD COLUMN lease_installment REAL NOT NULL DEFAULT 0.0;",
                    "ALTER TABLE cv_vehicles ADD COLUMN lease_next_due INTEGER NOT NULL DEFAULT 0;",
                    "ALTER TABLE cv_vehicles ADD COLUMN lease_missed INTEGER NOT NULL DEFAULT 0;",
                    "ALTER TABLE cv_vehicles ADD COLUMN repo_flagged INTEGER NOT NULL DEFAULT 0;",
                    "ALTER TABLE cv_vehicles ADD COLUMN lease_corp_name VARCHAR(64);"
            };
            for (String ddl : migrations) {
                try {
                    stmt.execute(ddl);
                } catch (SQLException ignored) {
                    // Column already exists
                }
            }

            stmt.execute("""
                CREATE TABLE IF NOT EXISTS cv_garages (
                    name VARCHAR(64) PRIMARY KEY,
                    display_name VARCHAR(128) NOT NULL,
                    owner_uuid VARCHAR(36),
                    personal INTEGER NOT NULL DEFAULT 1,
                    roles_json TEXT NOT NULL,
                    members_json TEXT NOT NULL,
                    vehicles_json TEXT NOT NULL
                );
            """);

            stmt.execute("CREATE INDEX IF NOT EXISTS idx_cv_garages_owner ON cv_garages(owner_uuid);");
        }
    }

    /** Queues a vehicle for non-blocking background persistence. */
    public void queueSaveVehicle(OwnedVehicle v) {
        if (v == null) return;
        pendingVehicleDeletes.remove(v.getVehicleUuid());
        dirtyVehicles.put(v.getVehicleUuid(), v);
        asyncWriter.execute(this::flushDirtyBatchInternal);
    }

    /** Queues a garage for non-blocking background persistence. */
    public void queueSaveGarage(Garage g) {
        if (g == null) return;
        String key = g.getName().toLowerCase();
        pendingGarageDeletes.remove(key);
        dirtyGarages.put(key, g);
        asyncWriter.execute(this::flushDirtyBatchInternal);
    }

    /** Queues deletion of a vehicle on the background writer thread. */
    public void queueDeleteVehicle(UUID vehicleUuid) {
        if (vehicleUuid == null) return;
        dirtyVehicles.remove(vehicleUuid);
        pendingVehicleDeletes.add(vehicleUuid);
        asyncWriter.execute(this::flushDirtyBatchInternal);
    }

    /** Queues deletion of a garage on the background writer thread. */
    public void queueDeleteGarage(String garageName) {
        if (garageName == null) return;
        dirtyGarages.remove(garageName.toLowerCase());
        pendingGarageDeletes.add(garageName);
        asyncWriter.execute(this::flushDirtyBatchInternal);
    }

    /** Triggers an async flush of all queued dirty records (called periodically by autosave). */
    public void flushAsync() {
        if (dirtyVehicles.isEmpty() && dirtyGarages.isEmpty()
                && pendingVehicleDeletes.isEmpty() && pendingGarageDeletes.isEmpty()) {
            return;
        }
        asyncWriter.execute(this::flushDirtyBatchInternal);
    }

    /** Drains the async writer and flushes any remaining records synchronously during plugin shutdown. */
    public void shutdownAndFlush(Collection<OwnedVehicle> finalVehicles, Collection<Garage> finalGarages) {
        if (finalVehicles != null) {
            for (OwnedVehicle v : finalVehicles) {
                dirtyVehicles.put(v.getVehicleUuid(), v);
            }
        }
        if (finalGarages != null) {
            for (Garage g : finalGarages) {
                dirtyGarages.put(g.getName().toLowerCase(), g);
            }
        }
        asyncWriter.execute(this::flushDirtyBatchInternal);
        asyncWriter.shutdown();
        try {
            if (!asyncWriter.awaitTermination(10, TimeUnit.SECONDS)) {
                flushDirtyBatchInternal();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            flushDirtyBatchInternal();
        }
    }

    private synchronized void flushDirtyBatchInternal() {
        if (dirtyVehicles.isEmpty() && dirtyGarages.isEmpty()
                && pendingVehicleDeletes.isEmpty() && pendingGarageDeletes.isEmpty()) {
            return;
        }
        List<OwnedVehicle> vBatch = new ArrayList<>();
        for (UUID id : new ArrayList<>(dirtyVehicles.keySet())) {
            OwnedVehicle v = dirtyVehicles.remove(id);
            if (v != null) vBatch.add(v);
        }
        List<Garage> gBatch = new ArrayList<>();
        for (String key : new ArrayList<>(dirtyGarages.keySet())) {
            Garage g = dirtyGarages.remove(key);
            if (g != null) gBatch.add(g);
        }
        List<UUID> vDeletes = new ArrayList<>(pendingVehicleDeletes);
        pendingVehicleDeletes.removeAll(vDeletes);
        List<String> gDeletes = new ArrayList<>(pendingGarageDeletes);
        pendingGarageDeletes.removeAll(gDeletes);

        try (Connection conn = getConnection()) {
            if (!vDeletes.isEmpty()) {
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM cv_vehicles WHERE vehicle_uuid = ?")) {
                    for (UUID id : vDeletes) {
                        ps.setString(1, id.toString());
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
            }
            if (!gDeletes.isEmpty()) {
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM cv_garages WHERE LOWER(name) = LOWER(?)")) {
                    for (String gName : gDeletes) {
                        ps.setString(1, gName);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
            }
            if (!gBatch.isEmpty()) {
                saveGarageBatch(conn, gBatch);
            }
            if (!vBatch.isEmpty()) {
                saveVehicleBatch(conn, vBatch);
            }
        } catch (SQLException e) {
            logger.warning("SQLite batch write error: " + e.getMessage());
        }
    }

    public void saveVehicle(OwnedVehicle v) throws SQLException {
        try (Connection conn = getConnection()) {
            saveVehicleBatch(conn, List.of(v));
        }
    }

    public void saveVehicleBatch(Connection conn, Collection<OwnedVehicle> vehicles) throws SQLException {
        String sql = """
            INSERT OR REPLACE INTO cv_vehicles (
                vehicle_uuid, template_id, owner_uuid, garage_name, custom_name,
                paint_rgb, rim_design_id, license_plate, current_fuel, current_health,
                speed_bonus, fuel_tank_bonus, acceleration_bonus, turning_bonus,
                locked, wheel_clamped, impounded, impound_reason, broken, drifted,
                sirens_enabled, lights_enabled, active_radio_station, trunk_base64,
                persistent_spawn, persistent_world, persistent_x, persistent_y, persistent_z, persistent_yaw, vip_fx_id,
                shared_drivers_json, rental_expires_at, rental_corp_name,
                leased, lease_remaining, lease_installment, lease_next_due, lease_missed, repo_flagged, lease_corp_name
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """;
        boolean oldAutoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (OwnedVehicle v : vehicles) {
                ps.setString(1, v.getVehicleUuid().toString());
                ps.setString(2, v.getTemplateId());
                ps.setString(3, v.getOwnerUuid() != null ? v.getOwnerUuid().toString() : null);
                ps.setString(4, v.getGarageName());
                ps.setString(5, v.getCustomName());
                ps.setInt(6, v.getPaintRgb());
                ps.setString(7, v.getRimDesignId());
                ps.setString(8, v.getLicensePlate());
                ps.setDouble(9, v.getCurrentFuel());
                ps.setDouble(10, v.getCurrentHealth());
                ps.setDouble(11, v.getSpeedBonus());
                ps.setDouble(12, v.getFuelTankBonus());
                ps.setDouble(13, v.getAccelerationBonus());
                ps.setDouble(14, v.getTurningBonus());
                ps.setInt(15, v.isLocked() ? 1 : 0);
                ps.setInt(16, v.isWheelClamped() ? 1 : 0);
                ps.setInt(17, v.isImpounded() ? 1 : 0);
                ps.setString(18, v.getImpoundReason());
                ps.setInt(19, v.isBroken() ? 1 : 0);
                ps.setInt(20, v.isDrifted() ? 1 : 0);
                ps.setInt(21, v.isSirensEnabled() ? 1 : 0);
                ps.setInt(22, v.isLightsEnabled() ? 1 : 0);
                ps.setString(23, v.getActiveRadioStation());
                ps.setString(24, serializeItemsBase64(v.getTrunkContents(), logger));
                ps.setInt(25, v.isPersistentSpawn() ? 1 : 0);
                ps.setString(26, v.getPersistentWorld());
                ps.setDouble(27, v.getPersistentX());
                ps.setDouble(28, v.getPersistentY());
                ps.setDouble(29, v.getPersistentZ());
                ps.setFloat(30, v.getPersistentYaw());
                ps.setString(31, v.getVipFxId());
                List<String> sharedList = v.getSharedDrivers().stream().map(UUID::toString).toList();
                ps.setString(32, GSON.toJson(sharedList));
                ps.setLong(33, v.getRentalExpiresAtMs());
                ps.setString(34, v.getRentalCorpName());
                ps.setInt(35, v.isLeased() ? 1 : 0);
                ps.setDouble(36, v.getLeaseRemainingBalance());
                ps.setDouble(37, v.getLeaseInstallmentAmount());
                ps.setLong(38, v.getLeaseNextDueMs());
                ps.setInt(39, v.getLeaseMissedPayments());
                ps.setInt(40, v.isRepoFlagged() ? 1 : 0);
                ps.setString(41, v.getLeaseCorpName());
                ps.addBatch();
            }
            ps.executeBatch();
            conn.commit();
        } finally {
            conn.setAutoCommit(oldAutoCommit);
        }
    }

    public List<OwnedVehicle> loadAllVehicles() throws SQLException {
        List<OwnedVehicle> result = new ArrayList<>();
        String sql = "SELECT * FROM cv_vehicles";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                UUID uuid = UUID.fromString(rs.getString("vehicle_uuid"));
                String templateId = rs.getString("template_id");
                String ownerStr = rs.getString("owner_uuid");
                UUID ownerUuid = (ownerStr != null && !ownerStr.isBlank()) ? UUID.fromString(ownerStr) : null;

                OwnedVehicle v = new OwnedVehicle(uuid, templateId, ownerUuid);
                v.setGarageName(rs.getString("garage_name"));
                v.setCustomName(rs.getString("custom_name"));
                v.setPaintRgb(rs.getInt("paint_rgb"));
                try {
                    v.setVipFxId(rs.getString("vip_fx_id"));
                } catch (SQLException ignored) {
                }
                v.setRimDesignId(rs.getString("rim_design_id"));
                v.setLicensePlate(rs.getString("license_plate"));
                v.setCurrentFuel(rs.getDouble("current_fuel"));
                v.setCurrentHealth(rs.getDouble("current_health"));
                v.setSpeedBonus(rs.getDouble("speed_bonus"));
                v.setFuelTankBonus(rs.getDouble("fuel_tank_bonus"));
                v.setAccelerationBonus(rs.getDouble("acceleration_bonus"));
                v.setTurningBonus(rs.getDouble("turning_bonus"));
                v.setLocked(rs.getInt("locked") != 0);
                v.setWheelClamped(rs.getInt("wheel_clamped") != 0);
                v.setImpounded(rs.getInt("impounded") != 0);
                v.setImpoundReason(rs.getString("impound_reason"));
                v.setBroken(rs.getInt("broken") != 0);
                v.setDrifted(rs.getInt("drifted") != 0);
                v.setSirensEnabled(rs.getInt("sirens_enabled") != 0);
                v.setLightsEnabled(rs.getInt("lights_enabled") != 0);
                v.setActiveRadioStation(rs.getString("active_radio_station"));
                v.setTrunkContents(deserializeItemsBase64(rs.getString("trunk_base64"), logger));
                v.setPersistentSpawn(rs.getInt("persistent_spawn") != 0);
                v.setPersistentWorld(rs.getString("persistent_world"));
                v.setPersistentX(rs.getDouble("persistent_x"));
                v.setPersistentY(rs.getDouble("persistent_y"));
                v.setPersistentZ(rs.getDouble("persistent_z"));
                v.setPersistentYaw(rs.getFloat("persistent_yaw"));
                try {
                    String sharedJson = rs.getString("shared_drivers_json");
                    if (sharedJson != null && !sharedJson.isBlank()) {
                        List<String> ids = GSON.fromJson(sharedJson, new TypeToken<List<String>>() {}.getType());
                        if (ids != null) {
                            for (String s : ids) {
                                try {
                                    v.addSharedDriver(UUID.fromString(s));
                                } catch (IllegalArgumentException ignored) {
                                }
                            }
                        }
                    }
                    v.setRentalExpiresAtMs(rs.getLong("rental_expires_at"));
                    v.setRentalCorpName(rs.getString("rental_corp_name"));
                    v.setLeased(rs.getInt("leased") != 0);
                    v.setLeaseRemainingBalance(rs.getDouble("lease_remaining"));
                    v.setLeaseInstallmentAmount(rs.getDouble("lease_installment"));
                    v.setLeaseNextDueMs(rs.getLong("lease_next_due"));
                    v.setLeaseMissedPayments(rs.getInt("lease_missed"));
                    v.setRepoFlagged(rs.getInt("repo_flagged") != 0);
                    v.setLeaseCorpName(rs.getString("lease_corp_name"));
                } catch (SQLException ignored) {
                }
                result.add(v);
            }
        }
        return result;
    }

    public void saveGarage(Garage garage) throws SQLException {
        try (Connection conn = getConnection()) {
            saveGarageBatch(conn, List.of(garage));
        }
    }

    public void saveGarageBatch(Connection conn, Collection<Garage> garages) throws SQLException {
        String sql = """
            INSERT OR REPLACE INTO cv_garages (
                name, display_name, owner_uuid, personal, roles_json, members_json, vehicles_json
            ) VALUES (?, ?, ?, ?, ?, ?, ?)
        """;
        boolean oldAutoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (Garage g : garages) {
                Map<String, List<String>> serializedRoles = new LinkedHashMap<>();
                for (Map.Entry<String, EnumSet<GaragePermission>> e : g.getRoles().entrySet()) {
                    serializedRoles.put(e.getKey(), e.getValue().stream().map(GaragePermission::getJsonKey).toList());
                }
                Map<String, String> serializedMembers = new LinkedHashMap<>();
                for (Map.Entry<UUID, String> e : g.getMemberRoles().entrySet()) {
                    serializedMembers.put(e.getKey().toString(), e.getValue());
                }
                List<String> serializedVehicles = g.getVehicleUuids().stream().map(UUID::toString).toList();

                ps.setString(1, g.getName());
                ps.setString(2, g.getDisplayName());
                ps.setString(3, g.getOwnerUuid() != null ? g.getOwnerUuid().toString() : null);
                ps.setInt(4, g.isPersonal() ? 1 : 0);
                ps.setString(5, GSON.toJson(serializedRoles));
                ps.setString(6, GSON.toJson(serializedMembers));
                ps.setString(7, GSON.toJson(serializedVehicles));
                ps.addBatch();
            }
            ps.executeBatch();
            conn.commit();
        } finally {
            conn.setAutoCommit(oldAutoCommit);
        }
    }

    public List<Garage> loadAllGarages() throws SQLException {
        List<Garage> result = new ArrayList<>();
        String sql = "SELECT * FROM cv_garages";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String name = rs.getString("name");
                String displayName = rs.getString("display_name");
                String ownerStr = rs.getString("owner_uuid");
                UUID ownerUuid = (ownerStr != null && !ownerStr.isBlank()) ? UUID.fromString(ownerStr) : null;
                boolean personal = rs.getInt("personal") != 0;

                Garage g = new Garage(name, displayName, ownerUuid, personal);
                String rolesJson = rs.getString("roles_json");
                if (rolesJson != null && !rolesJson.isBlank()) {
                    Map<String, List<String>> roleMap = GSON.fromJson(rolesJson, ROLES_TYPE);
                    if (roleMap != null) {
                        g.getRoles().clear();
                        for (Map.Entry<String, List<String>> e : roleMap.entrySet()) {
                            EnumSet<GaragePermission> perms = EnumSet.noneOf(GaragePermission.class);
                            for (String key : e.getValue()) {
                                GaragePermission p = GaragePermission.fromJsonKey(key);
                                if (p != null) perms.add(p);
                            }
                            g.getRoles().put(e.getKey(), perms);
                        }
                    }
                }

                String membersJson = rs.getString("members_json");
                if (membersJson != null && !membersJson.isBlank()) {
                    Map<String, String> memberMap = GSON.fromJson(membersJson, MEMBERS_TYPE);
                    if (memberMap != null) {
                        for (Map.Entry<String, String> e : memberMap.entrySet()) {
                            try {
                                g.getMemberRoles().put(UUID.fromString(e.getKey()), e.getValue());
                            } catch (IllegalArgumentException ignored) {
                            }
                        }
                    }
                }

                String vehiclesJson = rs.getString("vehicles_json");
                if (vehiclesJson != null && !vehiclesJson.isBlank()) {
                    List<String> vList = GSON.fromJson(vehiclesJson, VEHICLES_LIST_TYPE);
                    if (vList != null) {
                        Set<UUID> set = g.getVehicleUuids();
                        for (String vStr : vList) {
                            try {
                                set.add(UUID.fromString(vStr));
                            } catch (IllegalArgumentException ignored) {
                            }
                        }
                    }
                }
                result.add(g);
            }
        }
        return result;
    }

    public static String serializeItemsBase64(ItemStack[] items, Logger logger) {
        if (items == null || items.length == 0) {
            return null;
        }
        boolean hasAny = false;
        for (ItemStack item : items) {
            if (item != null && !item.getType().isAir()) {
                hasAny = true;
                break;
            }
        }
        if (!hasAny) {
            return null;
        }
        try {
            byte[] bytes = ItemStack.serializeItemsAsBytes(items);
            return Base64.getEncoder().encodeToString(bytes);
        } catch (Throwable t) {
            if (logger != null) {
                logger.warning("Could not serialize trunk items: " + t.getMessage());
            }
            return null;
        }
    }

    public static ItemStack[] deserializeItemsBase64(String base64, Logger logger) {
        if (base64 == null || base64.isBlank()) {
            return new ItemStack[27];
        }
        try {
            byte[] bytes = Base64.getDecoder().decode(base64);
            return ItemStack.deserializeItemsFromBytes(bytes);
        } catch (Throwable t) {
            if (logger != null) {
                logger.warning("Could not deserialize trunk items: " + t.getMessage());
            }
            return new ItemStack[27];
        }
    }
}
