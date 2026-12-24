package com.cityvehicles.api.crafting;

import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.VipFxWrap;
import org.bukkit.inventory.ItemStack;

import java.util.Collection;
import java.util.Collections;
import java.util.Optional;

public class VehicleCraftingService implements VehicleCraftingApi {

    private final VehicleManager vehicleManager;
    private final VehicleItemManager itemManager;

    public VehicleCraftingService(VehicleManager vehicleManager, VehicleItemManager itemManager) {
        this.vehicleManager = vehicleManager;
        this.itemManager = itemManager;
    }

    @Override
    public Optional<ItemStack> createCraftedVehicleKey(String templateId) {
        return vehicleManager.getTemplate(templateId)
                .map(tpl -> itemManager.createVehicleKey(tpl, null, tpl.displayName()));
    }

    @Override
    public Optional<ItemStack> createVipFxToken(String fxId) {
        return VipFxWrap.fromId(fxId).map(itemManager::createVipFxToken);
    }

    @Override
    public Optional<ItemStack> createUtilityItem(String itemId) {
        return Optional.ofNullable(itemManager.createItemById(itemId));
    }

    @Override
    public boolean isValidTemplateId(String templateId) {
        return vehicleManager.getTemplate(templateId).isPresent();
    }

    @Override
    public Collection<String> getAllTemplateIds() {
        return Collections.unmodifiableCollection(vehicleManager.getTemplateRegistryMap().keySet());
    }

    @Override
    public Collection<String> getAllVipFxIds() {
        return VipFxWrap.allIds();
    }
}
