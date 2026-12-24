package com.cityvehicles.audit;

import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.storage.DatabaseManager;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.UUID;

/**
 * Append-only staff audit trail for every money / ownership / enforcement action
 * (sales, agreements, impounds, releases, tickets, plates, rekeys...).
 * Writes go through the async SQLite writer so gameplay never blocks.
 */
public class AuditLog {

    private final DatabaseManager database;

    public AuditLog(DatabaseManager database) {
        this.database = database;
    }

    public void log(String actor, String action, OwnedVehicle vehicle, String details) {
        if (database == null) return;
        UUID vid = vehicle != null ? vehicle.getVehicleUuid() : null;
        String plate = vehicle != null ? vehicle.getLicensePlate() : null;
        database.insertAuditAsync(System.currentTimeMillis(), actor != null ? actor : "SYSTEM", action, vid, plate, details);
    }

    public void log(CommandSender actor, String action, OwnedVehicle vehicle, String details) {
        log(actorName(actor), action, vehicle, details);
    }

    public List<DatabaseManager.AuditRow> query(String needle, int limit) throws java.sql.SQLException {
        return database.queryAudit(needle, limit);
    }

    public void queryAsync(String needle, int limit,
                           java.util.function.Consumer<List<DatabaseManager.AuditRow>> onResult,
                           java.util.function.Consumer<Throwable> onError) {
        database.queryAuditAsync(needle, limit, onResult, onError);
    }

    public static String actorName(CommandSender sender) {
        if (sender == null) return "SYSTEM";
        if (sender instanceof Player p) return p.getName();
        return sender.getName();
    }
}
