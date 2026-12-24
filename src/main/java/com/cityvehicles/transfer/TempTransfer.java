package com.cityvehicles.transfer;

/**
 * Persisted temporary vehicle transfer (rental/loan), stored as JSON inside {@code cv_agreements.data_json}.
 * <p>While active:
 * <ul>
 *   <li>Only the lessee can drive/spawn/lock/open trunk.</li>
 *   <li>Neither party can resell, transfer, delete, rename, or upgrade the vehicle.</li>
 *   <li>The original owner can recall early, and the lessee can return early.</li>
 *   <li>Re-keys the vehicle on start and end so old keys automatically stop working.</li>
 * </ul>
 */
public class TempTransfer {

    public enum Status { ACTIVE, RETURNED, RECALLED, EXPIRED }

    public String id;
    public String vehicleUuid;
    public String ownerUuid;
    public String lesseeUuid;
    public String plate;
    public String templateId;

    public long startedAtMs;
    public long endsAtMs;
    public long closedAtMs;
    public Status status = Status.ACTIVE;
    public String closeReason;

    public boolean warned5Min;
    public boolean warned1Min;

    public boolean isActive() {
        return status == Status.ACTIVE;
    }

    public String shortId() {
        return id != null && id.length() >= 8 ? id.substring(0, 8) : String.valueOf(id);
    }
}
