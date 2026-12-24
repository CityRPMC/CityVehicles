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
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

/**
 * Persistent per-plate ticket ledger (speed cameras, police citations, expired registration).
 * Unpaid tickets follow the vehicle owner and can block impound release / vanity plates.
 */
public class TicketManager {

    private final DatabaseManager database;
    private final Logger logger;
    private final Map<Long, TicketRow> tickets = new ConcurrentHashMap<>();
    private final AtomicLong nextId = new AtomicLong(0L);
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
        long maxId = 0L;
        try {
            for (TicketRow row : database.loadTickets()) {
                tickets.put(row.id(), row);
                if (row.id() > maxId) maxId = row.id();
            }
        } catch (Exception e) {
            if (logger != null) logger.warning("Failed to load tickets: " + e.getMessage());
        }
        nextId.set(maxId);
    }

    public TicketRow issue(OwnedVehicle vehicle, String issuer, double amount, String reason, boolean alreadyPaid) {
        long now = System.currentTimeMillis();
        UUID owner = vehicle != null ? vehicle.getOwnerUuid() : null;
        long id = nextId.incrementAndGet();
        double safeAmount = Math.max(0.0, amount);
        UUID vUuid = vehicle != null ? vehicle.getVehicleUuid() : null;
        String plate = vehicle != null ? vehicle.getLicensePlate() : null;
        long paidAt = alreadyPaid ? now : 0L;
        TicketRow row = new TicketRow(id, vUuid, plate, owner, issuer, safeAmount, reason, now, paidAt);
        tickets.put(id, row);
        database.insertTicketAsync(row);
        if (auditLog != null) {
            auditLog.log(issuer, alreadyPaid ? "TICKET_PAID_ON_ISSUE" : "TICKET_ISSUED", vehicle,
                    String.format("#%d $%.2f %s", id, safeAmount, reason));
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

    /** Pays a ticket from {@code payer}'s balance and routes the money to the CityTaxes treasury (with auto-refund on failure). */
    public boolean pay(OfflinePlayer payer, long id, EconomyBridge economy, CityTaxesBridge taxes) {
        TicketRow t = tickets.get(id);
        if (t == null || t.isPaid()) return false;
        com.cityvehicles.economy.Payments.TransferResult res = com.cityvehicles.economy.Payments.transferToTreasury(
                economy, taxes, payer, t.amount(), "Ticket #" + id,
                auditLog, "TICKET_PAID", null, logger);
        if (!res.success()) return false;
        markPaid(id);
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
