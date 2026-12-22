package com.cityvehicles.agreement;

/**
 * Persisted player-to-player vehicle agreement (GSON-serialized into {@code cv_agreements.data_json}).
 *
 * <ul>
 *   <li>{@link Type#RENTAL}: fixed term, one upfront fee + refundable escrowed deposit. Owner keeps title;
 *       renter gets exclusive use; car returns automatically at expiry.</li>
 *   <li>{@link Type#LEASE}: like a rental but with recurring installments collected automatically.
 *       Missed payments past the grace period end the lease and forfeit the deposit to the owner.</li>
 *   <li>{@link Type#FINANCE}: title transfers to the buyer on acceptance with a lien held by the seller.
 *       The buyer cannot sell/move the car until paid off; defaulting repossesses the title to the seller.</li>
 * </ul>
 */
public class VehicleAgreement {

    public enum Type { RENTAL, LEASE, FINANCE }

    public enum Status { PENDING, ACTIVE, COMPLETED, DEFAULTED, CANCELLED, DECLINED, EXPIRED }

    public String id;
    public Type type;
    public Status status;

    public String vehicleUuid;
    public String lessorUuid;   // owner (rental/lease) or seller / lienholder (finance)
    public String lesseeUuid;   // renter / lessee / buyer
    public String plate;
    public String templateId;

    public long createdAt;
    public long offerExpiresAt;
    public long startedAt;
    public long endsAt;         // rental/lease end (0 for finance)
    public long closedAt;

    public double upfrontPrice;     // rental fee / first lease payment / finance down payment
    public double depositAmount;    // refundable security deposit (rental/lease)
    public double escrowHeld;       // deposit currently held by the plugin

    public double installmentAmount;
    public long intervalMs;
    public long nextDueAt;
    public int installmentsRemaining; // finance only
    public double remainingBalance;   // finance only
    public int missedPayments;
    public int gracePeriods;

    public boolean trunkAccess;
    public double damageRatePerHp;
    public double startHealth;
    public String fingerprint;        // vehicle snapshot at offer time (anti bait-and-switch)

    public boolean lessorCancelRequested;
    public boolean lesseeCancelRequested;
    public boolean warned5Min;
    public boolean warned1Min;
    public String closeReason;

    public boolean isActive() {
        return status == Status.ACTIVE;
    }

    public boolean isPending() {
        return status == Status.PENDING;
    }

    /** True for agreements where the lessee holds exclusive use while the lessor keeps title. */
    public boolean isUseAgreement() {
        return type == Type.RENTAL || type == Type.LEASE;
    }

    public String shortId() {
        return id != null && id.length() >= 8 ? id.substring(0, 8) : String.valueOf(id);
    }
}
