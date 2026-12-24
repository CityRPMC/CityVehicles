package com.cityvehicles.model;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * Dedicated {@link InventoryHolder} for vehicle trunk inventories, allowing O(1) lookup on
 * click/drag/close events so every mutation persists immediately to SQLite.
 */
public final class TrunkInventoryHolder implements InventoryHolder {

    private final UUID vehicleUuid;
    private Inventory inventory;

    public TrunkInventoryHolder(UUID vehicleUuid) {
        this.vehicleUuid = vehicleUuid;
    }

    public UUID vehicleUuid() {
        return vehicleUuid;
    }

    public void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public @NotNull Inventory getInventory() {
        return inventory;
    }
}
