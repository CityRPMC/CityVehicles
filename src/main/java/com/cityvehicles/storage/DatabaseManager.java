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
import java.util.HashSet;
import java.util.Locale;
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
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Normalized SQLite (WAL mode) persistence layer for CityVehicles with an asynchronous dirty-write queue
 * so gameplay never blocks the Paper main thread on disk I/O.
 */
public class DatabaseManager {

    public static final int CURRENT_SCHEMA_VERSION = 2;

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Type ROLES_TYPE = new TypeToken<Map<String, List<String>>>() {}.getType();
    private static final Type MEMBERS_TYPE = new TypeToken<Map<String, String>>() {}.getType();
    private static final Type VEHICLES_LIST_TYPE = new TypeToken<List<String>>() {}.getType();

    private final Path sqliteFile;
    private final String jdbcUrl;
    private final Logger logger;
    private final ExecutorService asyncWriter;

    private final Map<UUID, OwnedVehicle> dirtyVehicles = new ConcurrentHashMap<>();
    private final Map<String, Garage> dirtyGarages = new ConcurrentHashMap<>();
    private final Set<UUID> pendingVehicleDeletes = ConcurrentHashMap.newKeySet();
    private final Set<String> pendingGarageDeletes = ConcurrentHashMap.newKeySet();

    public DatabaseManager(Path sqliteFile, Logger logger) {
        this.sqliteFile = sqliteFile.toAbsolutePath();
        this.jdbcUrl = "jdbc:sqlite:" + this.sqliteFile;
        this.logger = logger;
        this.asyncWriter = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "CityVehicles-SQLite-Writer");
            t.setDaemon(true);
            return t;
        });
    }

    public Path getSqliteFile() {
        return sqliteFile;
    }

    public long getDatabaseFileSizeBytes() {
        try {
            return java.nio.file.Files.exists(sqliteFile) ? java.nio.file.Files.size(sqliteFile) : 0L;
        } catch (Exception ignored) {
            return 0L;
        }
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
                    persistent_yaw REAL DEFAULT 0.0,
                    odometer_km REAL NOT NULL DEFAULT 0.0,
                    favorite INTEGER NOT NULL DEFAULT 0,
                    underglow_color VARCHAR(16),
                    underglow_enabled INTEGER NOT NULL DEFAULT 0,
                    plate_style VARCHAR(24) NOT NULL DEFAULT 'classic',
                    headlight_color VARCHAR(24) NOT NULL DEFAULT 'white',
                    armor_tier INTEGER NOT NULL DEFAULT 0
                );
            """);

            stmt.execute("CREATE INDEX IF NOT EXISTS idx_cv_vehicles_owner ON cv_vehicles(owner_uuid);");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_cv_vehicles_garage ON cv_vehicles(garage_name);");

            // Safe forward migration for existing databases using PRAGMA table_info instead of swallowing SQL errors
            Set<String> existingCols = new HashSet<>();
            try (ResultSet cols = stmt.executeQuery("PRAGMA table_info(cv_vehicles)")) {
                while (cols.next()) {
                    existingCols.add(cols.getString("name").toLowerCase(Locale.ROOT));
                }
            }
            String[][] migrations = {
                    {"vip_fx_id", "ALTER TABLE cv_vehicles ADD COLUMN vip_fx_id VARCHAR(32);"},
                    {"shared_drivers_json", "ALTER TABLE cv_vehicles ADD COLUMN shared_drivers_json TEXT;"},
                    {"key_generation", "ALTER TABLE cv_vehicles ADD COLUMN key_generation INTEGER NOT NULL DEFAULT 0;"},
                    {"impounded_at", "ALTER TABLE cv_vehicles ADD COLUMN impounded_at INTEGER NOT NULL DEFAULT 0;"},
                    {"impound_hold_until", "ALTER TABLE cv_vehicles ADD COLUMN impound_hold_until INTEGER NOT NULL DEFAULT 0;"},
                    {"impound_zone_id", "ALTER TABLE cv_vehicles ADD COLUMN impound_zone_id VARCHAR(64);"},
                    {"registration_expires", "ALTER TABLE cv_vehicles ADD COLUMN registration_expires INTEGER NOT NULL DEFAULT 0;"},
                    {"insured_until", "ALTER TABLE cv_vehicles ADD COLUMN insured_until INTEGER NOT NULL DEFAULT 0;"},
                    {"insurance_claim_used", "ALTER TABLE cv_vehicles ADD COLUMN insurance_claim_used INTEGER NOT NULL DEFAULT 0;"},
                    {"engine_health", "ALTER TABLE cv_vehicles ADD COLUMN engine_health REAL NOT NULL DEFAULT 100.0;"},
                    {"body_health", "ALTER TABLE cv_vehicles ADD COLUMN body_health REAL NOT NULL DEFAULT 100.0;"},
                    {"tire_health", "ALTER TABLE cv_vehicles ADD COLUMN tire_health REAL NOT NULL DEFAULT 100.0;"},
                    {"battery_health", "ALTER TABLE cv_vehicles ADD COLUMN battery_health REAL NOT NULL DEFAULT 100.0;"},
                    {"odometer_km", "ALTER TABLE cv_vehicles ADD COLUMN odometer_km REAL NOT NULL DEFAULT 0.0;"},
                    {"favorite", "ALTER TABLE cv_vehicles ADD COLUMN favorite INTEGER NOT NULL DEFAULT 0;"},
                    {"underglow_color", "ALTER TABLE cv_vehicles ADD COLUMN underglow_color VARCHAR(16);"},
                    {"underglow_enabled", "ALTER TABLE cv_vehicles ADD COLUMN underglow_enabled INTEGER NOT NULL DEFAULT 0;"},
                    {"plate_style", "ALTER TABLE cv_vehicles ADD COLUMN plate_style VARCHAR(24) NOT NULL DEFAULT 'classic';"},
                    {"headlight_color", "ALTER TABLE cv_vehicles ADD COLUMN headlight_color VARCHAR(24) NOT NULL DEFAULT 'white';"},
                    {"armor_tier", "ALTER TABLE cv_vehicles ADD COLUMN armor_tier INTEGER NOT NULL DEFAULT 0;"}
            };
            for (String[] m : migrations) {
                if (!existingCols.contains(m[0])) {
                    stmt.execute(m[1]);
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

            // v1.16: P2P agreements, ticket ledger, audit log, pending item deliveries
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS cv_agreements (
                    id VARCHAR(36) PRIMARY KEY,
                    vehicle_uuid VARCHAR(36) NOT NULL,
                    status VARCHAR(16) NOT NULL,
                    data_json TEXT NOT NULL
                );
            """);
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_cv_agreements_vehicle ON cv_agreements(vehicle_uuid);");
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS cv_tickets (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    vehicle_uuid VARCHAR(36),
                    plate VARCHAR(16),
                    owner_uuid VARCHAR(36),
                    issuer VARCHAR(64),
                    amount REAL NOT NULL,
                    reason TEXT,
                    issued_at INTEGER NOT NULL,
                    paid_at INTEGER NOT NULL DEFAULT 0
                );
            """);
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_cv_tickets_owner ON cv_tickets(owner_uuid);");
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS cv_audit (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    ts INTEGER NOT NULL,
                    actor VARCHAR(64),
                    action VARCHAR(48) NOT NULL,
                    vehicle_uuid VARCHAR(36),
                    plate VARCHAR(16),
                    details TEXT
                );
            """);
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_cv_audit_plate ON cv_audit(plate);");
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS cv_pending_items (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    owner_uuid VARCHAR(36) NOT NULL,
                    items_base64 TEXT NOT NULL,
                    reason TEXT
                );
            """);

            // v1.19+: Per-player driver preferences
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS cv_player_prefs (
                    player_uuid VARCHAR(36) PRIMARY KEY,
                    speed_unit VARCHAR(8) NOT NULL DEFAULT 'MPH',
                    hud_mode VARCHAR(12) NOT NULL DEFAULT 'FULL',
                    radio_muted INTEGER NOT NULL DEFAULT 0,
                    engine_muted INTEGER NOT NULL DEFAULT 0,
                    show_control_hints INTEGER NOT NULL DEFAULT 1,
                    low_fuel_warnings INTEGER NOT NULL DEFAULT 1,
                    low_fps_mode INTEGER NOT NULL DEFAULT 0
                );
            """);
            Set<String> prefCols = new HashSet<>();
            try (ResultSet cols = stmt.executeQuery("PRAGMA table_info(cv_player_prefs)")) {
                while (cols.next()) {
                    prefCols.add(cols.getString("name").toLowerCase(Locale.ROOT));
                }
            }
            if (!prefCols.contains("engine_muted")) {
                stmt.execute("ALTER TABLE cv_player_prefs ADD COLUMN engine_muted INTEGER NOT NULL DEFAULT 0;");
            }
            if (!prefCols.contains("show_control_hints")) {
                stmt.execute("ALTER TABLE cv_player_prefs ADD COLUMN show_control_hints INTEGER NOT NULL DEFAULT 1;");
            }
            if (!prefCols.contains("low_fuel_warnings")) {
                stmt.execute("ALTER TABLE cv_player_prefs ADD COLUMN low_fuel_warnings INTEGER NOT NULL DEFAULT 1;");
            }
            if (!prefCols.contains("low_fps_mode")) {
                stmt.execute("ALTER TABLE cv_player_prefs ADD COLUMN low_fps_mode INTEGER NOT NULL DEFAULT 0;");
            }

            // Schema version metadata for safe forward upgrades & /cvadmin doctor reporting
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS cv_schema_meta (
                    meta_key VARCHAR(64) PRIMARY KEY,
                    meta_value TEXT NOT NULL
                );
            """);
            int previousVersion = 0;
            try (ResultSet rs = stmt.executeQuery("SELECT meta_value FROM cv_schema_meta WHERE meta_key = 'schema_version'")) {
                if (rs.next()) {
                    previousVersion = Integer.parseInt(rs.getString("meta_value"));
                }
            } catch (NumberFormatException ignored) {
                previousVersion = 0;
            }
            if (previousVersion > 0 && previousVersion < CURRENT_SCHEMA_VERSION) {
                logger.info("Upgraded CityVehicles SQLite schema from v" + previousVersion + " to v" + CURRENT_SCHEMA_VERSION + ".");
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT OR REPLACE INTO cv_schema_meta (meta_key, meta_value) VALUES (?, ?)")) {
                ps.setString(1, "schema_version");
                ps.setString(2, String.valueOf(CURRENT_SCHEMA_VERSION));
                ps.executeUpdate();
                ps.setString(1, "updated_at_ms");
                ps.setString(2, String.valueOf(System.currentTimeMillis()));
                ps.executeUpdate();
            }
        }
    }

    /** Returns the recorded SQLite schema version from {@code cv_schema_meta}, or {@code 0} if absent. */
    public int getSchemaVersion() {
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT meta_value FROM cv_schema_meta WHERE meta_key = 'schema_version'");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                return Integer.parseInt(rs.getString("meta_value"));
            }
        } catch (Exception ignored) {
        }
        return 0;
    }

    /** Reads a string metadata value from {@code cv_schema_meta}, or {@code null} if absent. */
    public String getMeta(String key) {
        if (key == null || key.isBlank()) return null;
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT meta_value FROM cv_schema_meta WHERE meta_key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getString("meta_value");
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Writes or replaces a string metadata value in {@code cv_schema_meta}. */
    public void setMeta(String key, String value) {
        if (key == null || key.isBlank()) return;
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "INSERT OR REPLACE INTO cv_schema_meta (meta_key, meta_value) VALUES (?, ?)")) {
            ps.setString(1, key);
            ps.setString(2, value != null ? value : "");
            ps.executeUpdate();
        } catch (SQLException e) {
            logger.warning("Failed to write cv_schema_meta key '" + key + "': " + e.getMessage());
        }
    }

    /** Returns the number of queued dirty writes awaiting background SQLite flush. */
    public int getPendingWriteCount() {
        return dirtyVehicles.size() + dirtyGarages.size() + pendingVehicleDeletes.size() + pendingGarageDeletes.size();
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
                shared_drivers_json, key_generation, impounded_at, impound_hold_until, impound_zone_id,
                registration_expires, insured_until, insurance_claim_used,
                engine_health, body_health, tire_health, battery_health, odometer_km, favorite,
                underglow_color, underglow_enabled, plate_style, headlight_color, armor_tier
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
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
                ps.setInt(33, v.getKeyGeneration());
                ps.setLong(34, v.getImpoundedAtMs());
                ps.setLong(35, v.getImpoundHoldUntilMs());
                ps.setString(36, v.getImpoundZoneId());
                ps.setLong(37, v.getRegistrationExpiresMs());
                ps.setLong(38, v.getInsuredUntilMs());
                ps.setInt(39, v.isInsuranceClaimUsed() ? 1 : 0);
                ps.setDouble(40, v.getEngineHealth());
                ps.setDouble(41, v.getBodyHealth());
                ps.setDouble(42, v.getTireHealth());
                ps.setDouble(43, v.getBatteryHealth());
                ps.setDouble(44, v.getOdometerKm());
                ps.setInt(45, v.isFavorite() ? 1 : 0);
                ps.setString(46, v.getUnderglowColor());
                ps.setInt(47, v.isUnderglowEnabled() ? 1 : 0);
                ps.setString(48, v.getPlateStyle());
                ps.setString(49, v.getHeadlightColor());
                ps.setInt(50, v.getArmorTier());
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
                    v.setKeyGeneration(rs.getInt("key_generation"));
                    v.setImpoundedAtMs(rs.getLong("impounded_at"));
                    v.setImpoundHoldUntilMs(rs.getLong("impound_hold_until"));
                    v.setImpoundZoneId(rs.getString("impound_zone_id"));
                    v.setRegistrationExpiresMs(rs.getLong("registration_expires"));
                    v.setInsuredUntilMs(rs.getLong("insured_until"));
                    v.setInsuranceClaimUsed(rs.getInt("insurance_claim_used") != 0);
                    v.setComponentHealthRaw(
                            rs.getDouble("engine_health"),
                            rs.getDouble("body_health"),
                            rs.getDouble("tire_health"),
                            rs.getDouble("battery_health")
                    );
                    v.setOdometerKm(rs.getDouble("odometer_km"));
                    v.setFavorite(rs.getInt("favorite") != 0);
                    v.setUnderglowColor(rs.getString("underglow_color"));
                    v.setUnderglowEnabled(rs.getInt("underglow_enabled") != 0);
                    v.setPlateStyle(rs.getString("plate_style"));
                    v.setHeadlightColor(rs.getString("headlight_color"));
                    v.setArmorTier(rs.getInt("armor_tier"));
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

    // =========================================================================
    // v1.16 auxiliary tables (agreements, tickets, audit, pending item returns)
    // =========================================================================

    public void runAsync(Runnable task) {
        asyncWriter.execute(task);
    }

    public void upsertAgreementAsync(String id, UUID vehicleUuid, String status, String json) {
        asyncWriter.execute(() -> {
            try (Connection c = getConnection();
                 PreparedStatement ps = c.prepareStatement("INSERT OR REPLACE INTO cv_agreements (id, vehicle_uuid, status, data_json) VALUES (?, ?, ?, ?)")) {
                ps.setString(1, id);
                ps.setString(2, vehicleUuid.toString());
                ps.setString(3, status);
                ps.setString(4, json);
                ps.executeUpdate();
            } catch (SQLException e) {
                logger.warning("Failed to save agreement " + id + ": " + e.getMessage());
            }
        });
    }

    public List<String> loadAgreementJson() throws SQLException {
        List<String> out = new ArrayList<>();
        try (Connection c = getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT data_json FROM cv_agreements");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) out.add(rs.getString(1));
        }
        return out;
    }

    public record TicketRow(long id, UUID vehicleUuid, String plate, UUID ownerUuid, String issuer,
                            double amount, String reason, long issuedAt, long paidAt) {
        public boolean isPaid() {
            return paidAt > 0L;
        }
    }

    /** Synchronously inserts a ticket and returns its generated id (cheap single-row insert). */
    public long insertTicket(UUID vehicleUuid, String plate, UUID ownerUuid, String issuer, double amount, String reason, long issuedAt, long paidAt) {
        try (Connection c = getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO cv_tickets (vehicle_uuid, plate, owner_uuid, issuer, amount, reason, issued_at, paid_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                     Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, vehicleUuid != null ? vehicleUuid.toString() : null);
            ps.setString(2, plate);
            ps.setString(3, ownerUuid != null ? ownerUuid.toString() : null);
            ps.setString(4, issuer);
            ps.setDouble(5, amount);
            ps.setString(6, reason);
            ps.setLong(7, issuedAt);
            ps.setLong(8, paidAt);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                return keys.next() ? keys.getLong(1) : -1L;
            }
        } catch (SQLException e) {
            logger.warning("Failed to insert ticket: " + e.getMessage());
            return -1L;
        }
    }

    /** Inserts a ticket asynchronously using a pre-allocated ID so the main thread never stalls. */
    public void insertTicketAsync(TicketRow row) {
        if (row == null) return;
        asyncWriter.execute(() -> {
            String sql = "INSERT OR REPLACE INTO cv_tickets (id, vehicle_uuid, plate, owner_uuid, issuer, amount, reason, issued_at, paid_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
            try (Connection c = getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setLong(1, row.id());
                ps.setString(2, row.vehicleUuid() != null ? row.vehicleUuid().toString() : null);
                ps.setString(3, row.plate());
                ps.setString(4, row.ownerUuid() != null ? row.ownerUuid().toString() : null);
                ps.setString(5, row.issuer());
                ps.setDouble(6, row.amount());
                ps.setString(7, row.reason());
                ps.setLong(8, row.issuedAt());
                ps.setLong(9, row.paidAt());
                ps.executeUpdate();
            } catch (SQLException e) {
                logger.warning("Failed to insert ticket #" + row.id() + ": " + e.getMessage());
            }
        });
    }

    public void markTicketPaidAsync(long id, long paidAt) {
        asyncWriter.execute(() -> {
            try (Connection c = getConnection();
                 PreparedStatement ps = c.prepareStatement("UPDATE cv_tickets SET paid_at = ? WHERE id = ?")) {
                ps.setLong(1, paidAt);
                ps.setLong(2, id);
                ps.executeUpdate();
            } catch (SQLException e) {
                logger.warning("Failed to update ticket " + id + ": " + e.getMessage());
            }
        });
    }

    public List<TicketRow> loadTickets() throws SQLException {
        List<TicketRow> out = new ArrayList<>();
        try (Connection c = getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT * FROM cv_tickets");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String v = rs.getString("vehicle_uuid");
                String o = rs.getString("owner_uuid");
                out.add(new TicketRow(
                        rs.getLong("id"),
                        v != null ? UUID.fromString(v) : null,
                        rs.getString("plate"),
                        o != null ? UUID.fromString(o) : null,
                        rs.getString("issuer"),
                        rs.getDouble("amount"),
                        rs.getString("reason"),
                        rs.getLong("issued_at"),
                        rs.getLong("paid_at")
                ));
            }
        }
        return out;
    }

    public record AuditRow(long ts, String actor, String action, String vehicleUuid, String plate, String details) {}

    public void insertAuditAsync(long ts, String actor, String action, UUID vehicleUuid, String plate, String details) {
        asyncWriter.execute(() -> {
            try (Connection c = getConnection();
                 PreparedStatement ps = c.prepareStatement("INSERT INTO cv_audit (ts, actor, action, vehicle_uuid, plate, details) VALUES (?, ?, ?, ?, ?, ?)")) {
                ps.setLong(1, ts);
                ps.setString(2, actor);
                ps.setString(3, action);
                ps.setString(4, vehicleUuid != null ? vehicleUuid.toString() : null);
                ps.setString(5, plate);
                ps.setString(6, details);
                ps.executeUpdate();
            } catch (SQLException e) {
                logger.warning("Failed to write audit log: " + e.getMessage());
            }
        });
    }

    /** Queries the audit log by plate, vehicle uuid, or actor (case-insensitive). */
    public List<AuditRow> queryAudit(String needle, int limit) throws SQLException {
        List<AuditRow> out = new ArrayList<>();
        try (Connection c = getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT * FROM cv_audit WHERE plate = ? COLLATE NOCASE OR vehicle_uuid = ? OR actor = ? COLLATE NOCASE OR details LIKE ? ORDER BY id DESC LIMIT ?")) {
            ps.setString(1, needle);
            ps.setString(2, needle);
            ps.setString(3, needle);
            ps.setString(4, "%" + needle + "%");
            ps.setInt(5, Math.max(1, Math.min(100, limit)));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new AuditRow(rs.getLong("ts"), rs.getString("actor"), rs.getString("action"),
                            rs.getString("vehicle_uuid"), rs.getString("plate"), rs.getString("details")));
                }
            }
        }
        return out;
    }

    /** Runs {@link #queryAudit(String, int)} on the background writer thread so admin lookups never stall a tick. */
    public void queryAuditAsync(String needle, int limit, Consumer<List<AuditRow>> onResult, Consumer<Throwable> onError) {
        asyncWriter.execute(() -> {
            try {
                List<AuditRow> rows = queryAudit(needle, limit);
                if (onResult != null) onResult.accept(rows);
            } catch (Throwable t) {
                if (onError != null) onError.accept(t);
            }
        });
    }

    public void addPendingItemsAsync(UUID owner, ItemStack[] items, String reason) {
        String b64 = serializeItemsBase64(items, logger);
        if (owner == null || b64 == null || b64.isBlank()) return;
        asyncWriter.execute(() -> {
            try (Connection c = getConnection();
                 PreparedStatement ps = c.prepareStatement("INSERT INTO cv_pending_items (owner_uuid, items_base64, reason) VALUES (?, ?, ?)")) {
                ps.setString(1, owner.toString());
                ps.setString(2, b64);
                ps.setString(3, reason);
                ps.executeUpdate();
            } catch (SQLException e) {
                logger.warning("Failed to store pending items: " + e.getMessage());
            }
        });
    }

    /** Atomically loads and deletes all pending item deliveries for a player. */
    public List<ItemStack[]> takePendingItems(UUID owner) throws SQLException {
        List<ItemStack[]> out = new ArrayList<>();
        try (Connection c = getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement sel = c.prepareStatement("SELECT id, items_base64 FROM cv_pending_items WHERE owner_uuid = ?");
                 PreparedStatement del = c.prepareStatement("DELETE FROM cv_pending_items WHERE id = ?")) {
                sel.setString(1, owner.toString());
                try (ResultSet rs = sel.executeQuery()) {
                    while (rs.next()) {
                        out.add(deserializeItemsBase64(rs.getString(2), logger));
                        del.setLong(1, rs.getLong(1));
                        del.addBatch();
                    }
                }
                del.executeBatch();
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            }
        }
        return out;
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

    /** Runs {@link #takePendingItems(UUID)} on the background writer thread so player joins never stall a tick. */
    public void takePendingItemsAsync(UUID owner, Consumer<List<ItemStack[]>> onLoaded, Consumer<Throwable> onError) {
        if (owner == null) {
            if (onLoaded != null) onLoaded.accept(List.of());
            return;
        }
        asyncWriter.execute(() -> {
            try {
                List<ItemStack[]> items = takePendingItems(owner);
                if (onLoaded != null) onLoaded.accept(items);
            } catch (Throwable t) {
                if (onError != null) onError.accept(t);
            }
        });
    }

    // =========================================================================
    // v1.19: Player preferences & online hot SQLite backup
    // =========================================================================

    public record PlayerPrefsRow(
            UUID playerUuid,
            String speedUnit,
            String hudMode,
            boolean radioMuted,
            boolean engineMuted,
            boolean showControlHints,
            boolean lowFuelWarnings,
            boolean lowFpsMode
    ) {
        public PlayerPrefsRow(UUID playerUuid, String speedUnit, String hudMode, boolean radioMuted) {
            this(playerUuid, speedUnit, hudMode, radioMuted, false, true, true, false);
        }

        public PlayerPrefsRow(UUID playerUuid, String speedUnit, String hudMode, boolean radioMuted, boolean engineMuted) {
            this(playerUuid, speedUnit, hudMode, radioMuted, engineMuted, true, true, false);
        }

        public PlayerPrefsRow(UUID playerUuid, String speedUnit, String hudMode, boolean radioMuted,
                              boolean engineMuted, boolean showControlHints, boolean lowFuelWarnings) {
            this(playerUuid, speedUnit, hudMode, radioMuted, engineMuted, showControlHints, lowFuelWarnings, false);
        }
    }

    public List<PlayerPrefsRow> loadAllPlayerPrefs() throws SQLException {
        List<PlayerPrefsRow> rows = new ArrayList<>();
        String sql = "SELECT player_uuid, speed_unit, hud_mode, radio_muted, engine_muted, show_control_hints, low_fuel_warnings, low_fps_mode FROM cv_player_prefs";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                try {
                    UUID uid = UUID.fromString(rs.getString("player_uuid"));
                    rows.add(new PlayerPrefsRow(
                            uid,
                            rs.getString("speed_unit"),
                            rs.getString("hud_mode"),
                            rs.getInt("radio_muted") != 0,
                            rs.getInt("engine_muted") != 0,
                            rs.getInt("show_control_hints") != 0,
                            rs.getInt("low_fuel_warnings") != 0,
                            rs.getInt("low_fps_mode") != 0
                    ));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        return rows;
    }

    public void upsertPlayerPrefsAsync(PlayerPrefsRow row) {
        if (row == null || row.playerUuid() == null) return;
        asyncWriter.execute(() -> {
            String sql = """
                INSERT OR REPLACE INTO cv_player_prefs (player_uuid, speed_unit, hud_mode, radio_muted, engine_muted, show_control_hints, low_fuel_warnings, low_fps_mode)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """;
            try (Connection conn = getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, row.playerUuid().toString());
                ps.setString(2, row.speedUnit() != null ? row.speedUnit() : "MPH");
                ps.setString(3, row.hudMode() != null ? row.hudMode() : "FULL");
                ps.setInt(4, row.radioMuted() ? 1 : 0);
                ps.setInt(5, row.engineMuted() ? 1 : 0);
                ps.setInt(6, row.showControlHints() ? 1 : 0);
                ps.setInt(7, row.lowFuelWarnings() ? 1 : 0);
                ps.setInt(8, row.lowFpsMode() ? 1 : 0);
                ps.executeUpdate();
            } catch (SQLException e) {
                logger.warning("Failed to save player preferences: " + e.getMessage());
            }
        });
    }

    /** Creates an online consistent SQLite snapshot using {@code VACUUM INTO}. */
    public Path backupTo(Path targetFile) throws SQLException {
        flushDirtyBatchInternal();
        Path absTarget = targetFile.toAbsolutePath();
        try {
            if (absTarget.getParent() != null) {
                java.nio.file.Files.createDirectories(absTarget.getParent());
            }
            java.nio.file.Files.deleteIfExists(absTarget);
        } catch (java.io.IOException e) {
            throw new SQLException("Could not prepare backup destination " + absTarget + ": " + e.getMessage(), e);
        }
        String escaped = absTarget.toString().replace("'", "''");
        try (Connection conn = getConnection(); Statement st = conn.createStatement()) {
            st.execute("VACUUM INTO '" + escaped + "'");
        }
        return absTarget;
    }

    /** Runs {@link #backupTo(Path)} on the background writer thread. */
    public void backupAsync(Path targetFile, Consumer<Path> onSuccess, Consumer<Throwable> onError) {
        asyncWriter.execute(() -> {
            try {
                Path saved = backupTo(targetFile);
                if (onSuccess != null) onSuccess.accept(saved);
            } catch (Throwable t) {
                if (onError != null) onError.accept(t);
            }
        });
    }
}
