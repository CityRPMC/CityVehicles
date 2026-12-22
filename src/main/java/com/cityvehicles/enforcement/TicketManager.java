package com.cityvehicles.enforcement;

import com.cityvehicles.audit.AuditLog;
import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.storage.DatabaseManager;
import com.cityvehicles.storage.DatabaseManager.TicketRow;
import org.bukkit.OfflinePlayer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Persistent per-plate ticket ledger (speed cameras, police citations, expired registration).
 * Unpaid tickets follow the vehicle owner and can block impound release / vanity plates.
 */
public class TicketManager {

    private final DatabaseManager database;
    private final Logger logger;
    private final Map<Long, TicketRow> tickets = new ConcurrentHashMap<>();
    private AuditLog auditLog;

    public TicketManager(DatabaseManager database, Logger logger) {
        this.database = database;
        this.logger = logger;
    }

    public void setAuditLog(AuditLog auditLog) {
        this.auditLog = auditLog;
    }

    public void load() {
        tickets.clear();
        try {
            for (TicketRow row : database.loadTickets()) {
                tickets.put(row.id(), row);
            }
        } catch (Exception e) {
            if (logger != null) logger.warning("Failed to load tickets: " + e.getMessage());
        }
    }

    public TicketRow issue(OwnedVehicle vehicle, String issuer, double amount, String reason, boolean alreadyPaid) {
        long now = System.currentTimeMillis();
        UUID owner = vehicle != null ? vehicle.getOwnerUuid() : null;
        long id = database.insertTicket(
                vehicle != null ? vehicle.getVehicleUuid() : null,
                vehicle != null ? vehicle.getLicensePlate() : null,
                owner, issuer, Math.max(0.0, amount), reason, now, alreadyPaid ? now : 0L);
        TicketRow row = new TicketRow(id, vehicle != null ? vehicle.getVehicleUuid() : null,
                vehicle != null ? vehicle.getLicensePlate() : null, owner, issuer, Math.max(0.0, amount), reason, now, alreadyPaid ? now : 0L);
        if (id > 0) tickets.put(id, row);
        if (auditLog != null) {
            auditLog.log(issuer, alreadyPaid ? "TICKET_PAID_ON_ISSUE" : "TICKET_ISSUED", vehicle,
                    String.format("#%d $%.2f %s", id, amount, reason));
        }
        return row;
    }

    public List<TicketRow> outstandingForOwner(UUID owner) {
        List<TicketRow> out = new ArrayList<>();
        if (owner == null) return out;
        for (TicketRow t : tickets.values()) {
            if (!t.isPaid() && owner.equals(t.ownerUuid())) out.add(t);
        }
        out.sort(Comparator.comparingLong(TicketRow::issuedAt));
        return out;
    }

    public List<TicketRow> forPlate(String plate) {
        List<TicketRow> out = new ArrayList<>();
        if (plate == null) return out;
        for (TicketRow t : tickets.values()) {
            if (plate.equalsIgnoreCase(t.plate())) out.add(t);
        }
        out.sort(Comparator.comparingLong(TicketRow::issuedAt).reversed());
        return out;
    }

    public double outstandingTotal(UUID owner) {
        return outstandingForOwner(owner).stream().mapToDouble(TicketRow::amount).sum();
    }

    public int outstandingCount(UUID owner) {
        return outstandingForOwner(owner).size();
    }

    public Optional<TicketRow> get(long id) {
        return Optional.ofNullable(tickets.get(id));
    }

    /** Pays a ticket from {@code payer}'s balance and routes the money to the CityTaxes treasury. */
    public boolean pay(OfflinePlayer payer, long id, EconomyBridge economy, CityTaxesBridge taxes) {
        TicketRow t = tickets.get(id);
        if (t == null || t.isPaid()) return false;
        if (t.amount() > 0.0 && !economy.withdraw(payer, t.amount())) return false;
        if (t.amount() > 0.0 && taxes != null) {
            taxes.depositToTreasury(payer, t.amount(), "Ticket #" + id);
        }
        markPaid(id);
        if (auditLog != null) {
            auditLog.log(payer != null ? payer.getName() : "SYSTEM", "TICKET_PAID", null,
                    String.format("#%d $%.2f plate=%s", id, t.amount(), t.plate()));
        }
        return true;
    }

    /** Marks a ticket paid without charging anyone (admin waive). */
    public boolean markPaid(long id) {
        TicketRow t = tickets.get(id);
        if (t == null || t.isPaid()) return false;
        long now = System.currentTimeMillis();
        tickets.put(id, new TicketRow(t.id(), t.vehicleUuid(), t.plate(), t.ownerUuid(), t.issuer(), t.amount(), t.reason(), t.issuedAt(), now));
        database.markTicketPaidAsync(id, now);
        return true;
    }

    /** Re-points unpaid tickets to a new owner on title transfer is intentionally NOT done: tickets stay with whoever owned the car when issued. */
    public int size() {
        return tickets.size();
    }
}
