package com.cityvehicles.api.crafting;

import org.bukkit.inventory.ItemStack;

import java.util.Collection;
import java.util.Optional;

/**
 * Public service interface registered on {@code Bukkit.getServicesManager()} for **Minetorio**
 * and custom crafting plugins to output craftable unredeemed vehicle keys and animated VIP FX tokens.
 */
public interface VehicleCraftingApi {

    Optional<ItemStack> createCraftedVehicleKey(String templateId);

    Optional<ItemStack> createVipFxToken(String fxId);

    Optional<ItemStack> createUtilityItem(String itemId);

    boolean isValidTemplateId(String templateId);

    Collection<String> getAllTemplateIds();

    Collection<String> getAllVipFxIds();
}
