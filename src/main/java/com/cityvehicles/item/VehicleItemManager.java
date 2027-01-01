package com.cityvehicles.item;

import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.inventory.meta.components.CustomModelDataComponent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.UUID;

/**
 * Manages all custom items for CityVehicles using PersistentDataContainer tags:
 * Keyfobs, Vehicle Vouchers, Fuel Jerrycans, Paint Spray Guns, Paint Buckets,
 * Repair Kits, Fire Extinguishers, Police Wheel Clamps, and 3D Vehicle GUI icons.
 */
public class VehicleItemManager {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    public enum ItemKind {
        KEYFOB,
        VEHICLE_KEY,
        VOUCHER,
        JERRYCAN,
        PAINT_SPRAY_GUN,
        PAINT_BUCKET,
        REPAIR_KIT,
        TIRE_KIT,
        JUMP_STARTER,
        BODY_PANEL,
        ENGINE_PART,
        FIRE_EXTINGUISHER,
        WHEEL_CLAMP,
        ROAD_WAND,
        VIP_FX_TOKEN,
        GAS_PUMP,
        EV_CHARGER
    }

    // Verified Minetorio machine head textures (live plugins/Minetorio/items.yml)
    public static final String GAS_PUMP_TEXTURE =
            "eyJ0ZXh0dXJlcyI6eyJTS0lOIjp7InVybCI6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvZTQyM2FmOWY3NTNkMjQ0NGUwODdkZDE3YzYzMjUzMWRkMmRlNzE3NzQzZmFhMzUzZmZmNjI5ZGEyNTJiZSJ9fX0=";
    public static final String EV_CHARGER_TEXTURE =
            "eyJ0ZXh0dXJlcyI6eyJTS0lOIjp7InVybCI6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvMGQ2MWFiMDEzNmM2OWQ3Y2FkZGQ1NjZkMmU5YmNiMzVmZGM1ZjllM2NhMzUxZTI3MzYyYWJmMTM3NGM0ZTU4In19fQ==";

    private static final NamespacedKey MINETORIO_SPARE_PARTS_KEY = NamespacedKey.fromString("minetorio:mt_spare_parts");
    private static final NamespacedKey MINETORIO_ADV_SPARE_PARTS_KEY = NamespacedKey.fromString("minetorio:mt_advanced_spare_parts");
    private static final NamespacedKey MINETORIO_ITEM_KEY = NamespacedKey.fromString("minetorio:mt_is_minetorio_item");
    private static final NamespacedKey NEXO_ID_KEY = NamespacedKey.fromString("nexo:id");
    private static final java.util.regex.Pattern GAS_AMOUNT_PATTERN =
            java.util.regex.Pattern.compile("(?i)amount\\s*:\\s*([0-9]+(?:\\.[0-9]+)?)\\s*l?");
    private static final java.util.regex.Pattern LEGACY_VOUCHER_NBT_PATTERN =
            java.util.regex.Pattern.compile("vehicle\\s*:\\s*\"([^\"]+)\"");
    private static final java.util.regex.Pattern LEGACY_VOUCHER_LORE_PATTERN =
            java.util.regex.Pattern.compile("(?i)vehicle\\s*:\\s*(.+)");
    private static final java.util.regex.Pattern LEGACY_FUEL_TYPE_NBT_PATTERN =
            java.util.regex.Pattern.compile("(?i)fuel_type\\s*:\\s*\"([^\"]+)\"");
    private static final java.util.regex.Pattern LEGACY_FUEL_LITERS_NBT_PATTERN =
            java.util.regex.Pattern.compile("(?i)liters\\s*:\\s*([0-9]+(?:\\.[0-9]+)?)[dDfF]?");
    private static final java.util.regex.Pattern LEGACY_FUEL_TYPE_LORE_PATTERN =
            java.util.regex.Pattern.compile("(?i)type\\s*:\\s*(\\S+)");

    public record LegacyFuelSpec(String fuelType, double liters) {}

    private static final int[] SPRAY_PRESET_COLORS = {
            0xD32F2F, // Crimson Red
            0x1976D2, // Cobalt Blue
            0x388E3C, // Racing Green
            0xFBC02D, // Canary Yellow
            0xF57C00, // Sunset Orange
            0x8E24AA, // Midnight Purple
            0x00ACC1, // Miami Cyan
            0xEC407A, // Hot Pink
            0x212121, // Matte Black
            0xECEFF1  // Pearl White
    };

    private final NamespacedKey kindKey;
    private final NamespacedKey vehicleUuidKey;
    private final NamespacedKey templateIdKey;
    private final NamespacedKey fuelLitersKey;
    private final NamespacedKey fuelMaxKey;
    private final NamespacedKey fuelTypeKey;
    private final NamespacedKey paintRgbKey;
    private final NamespacedKey keyGenKey;
    private volatile boolean useKeyIcons;

    public VehicleItemManager(Plugin plugin) {
        this.kindKey = new NamespacedKey(plugin, "item_kind");
        this.vehicleUuidKey = new NamespacedKey(plugin, "vehicle_uuid");
        this.templateIdKey = new NamespacedKey(plugin, "template_id");
        this.fuelLitersKey = new NamespacedKey(plugin, "fuel_liters");
        this.fuelMaxKey = new NamespacedKey(plugin, "fuel_max");
        this.fuelTypeKey = new NamespacedKey(plugin, "fuel_type");
        this.paintRgbKey = new NamespacedKey(plugin, "paint_rgb");
        this.keyGenKey = new NamespacedKey(plugin, "key_gen");
    }

    public void setUseKeyIcons(boolean useKeyIcons) {
        this.useKeyIcons = useKeyIcons;
    }

    public ItemKind getItemKind(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return null;
        }
        String raw = stack.getItemMeta().getPersistentDataContainer().get(kindKey, PersistentDataType.STRING);
        if (raw == null) return null;
        try {
            return ItemKind.valueOf(raw);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Builds a 3D vehicle icon {@link ItemStack} for the Dealership and Garage GUIs, preserving
     * Nexo/pack {@code CustomModelData}, {@code item_model}, and custom RGB body paint tinting.
     */
    public ItemStack createVehicleDisplayIcon(VehicleTemplate tpl, int paintRgb, String titleMini, TagResolver titleTags, List<Component> lore) {
        Material mat = Material.MINECART;
        Integer cmd = null;
        NamespacedKey itemModel = null;

        if (tpl != null) {
            if (useKeyIcons) {
                NamespacedKey keyModel = resolveKeyItemModel(tpl.id());
                if (keyModel != null) {
                    mat = Material.TRIPWIRE_HOOK;
                    itemModel = keyModel;
                    cmd = null;
                }
            } else if (tpl.iconItemModel() != null) {
                mat = tpl.iconMaterial();
                itemModel = tpl.iconItemModel();
                cmd = tpl.iconCustomModelData();
                if (paintRgb >= 0 && tpl.visual() instanceof VisualSpec.ItemParts parts) {
                    for (VisualSpec.ItemPart p : parts.parts()) {
                        if (p.paintable() && p.tintableItemModel() != null) {
                            itemModel = p.tintableItemModel();
                            mat = p.material();
                            break;
                        }
                    }
                }
            } else if (tpl.visual() instanceof VisualSpec.ItemParts parts && !parts.parts().isEmpty()) {
                VisualSpec.ItemPart primary = parts.parts().getFirst();
                for (VisualSpec.ItemPart p : parts.parts()) {
                    if (p.paintable()) {
                        primary = p;
                        break;
                    }
                }
                mat = primary.material();
                cmd = primary.customModelData();
                itemModel = paintRgb >= 0 && primary.tintableItemModel() != null
                        ? primary.tintableItemModel()
                        : primary.itemModel();
            } else if (tpl.iconCustomModelData() != null) {
                mat = tpl.iconMaterial();
                cmd = tpl.iconCustomModelData();
            } else if (tpl.iconMaterial() != Material.LEATHER_BOOTS) {
                mat = tpl.iconMaterial();
            }
        }

        ItemStack stack = new ItemStack(mat);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            if (itemModel != null) {
                meta.setItemModel(itemModel);
            }
            if (cmd != null) {
                CustomModelDataComponent cmdComp = meta.getCustomModelDataComponent();
                cmdComp.setFloats(List.of(cmd.floatValue()));
                meta.setCustomModelDataComponent(cmdComp);
            }
            if (paintRgb >= 0 && meta instanceof LeatherArmorMeta leather) {
                leather.setColor(Color.fromRGB(paintRgb & 0xFFFFFF));
            }
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_DYE);
            meta.displayName(noItalic(titleMini, titleTags));
            meta.lore(lore);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    public ItemStack createKeyfob(UUID vehicleUuid, String vehicleName) {
        return createKeyfob(vehicleUuid, vehicleName, 0);
    }

    /** Creates a unified Smart Vehicle Key bound to the given vehicle (uses custom vehicle key icon when template is supplied). */
    public ItemStack createKeyfob(UUID vehicleUuid, String vehicleName, int keyGeneration) {
        ItemStack item = new ItemStack(Material.TRIPWIRE_HOOK);
        updateVehicleKeyMeta(item, null, vehicleName != null ? vehicleName : "Vehicle", vehicleUuid, keyGeneration);
        return item;
    }

    public ItemStack createUnifiedKey(VehicleTemplate template, com.cityvehicles.model.OwnedVehicle ov) {
        if (ov == null) return null;
        String displayName = ov.getCustomName() != null ? ov.getCustomName()
                : (template != null ? template.displayName() : ov.getTemplateId());
        if (template != null) {
            return createVehicleKey(template, ov.getVehicleUuid(), displayName, ov.getKeyGeneration());
        }
        ItemStack item = new ItemStack(Material.TRIPWIRE_HOOK);
        updateVehicleKeyMeta(item, ov.getTemplateId(), displayName, ov.getVehicleUuid(), ov.getKeyGeneration());
        return item;
    }

    public int getKeyGeneration(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) return 0;
        Integer gen = stack.getItemMeta().getPersistentDataContainer().get(keyGenKey, PersistentDataType.INTEGER);
        return gen != null ? gen : 0;
    }

    public boolean playerHoldsValidKey(org.bukkit.entity.Player player, com.cityvehicles.model.OwnedVehicle ov) {
        if (player == null || ov == null) return false;
        String target = ov.getVehicleUuid().toString();
        for (ItemStack item : player.getInventory().getContents()) {
            ItemKind k = getItemKind(item);
            if (k != ItemKind.VEHICLE_KEY && k != ItemKind.KEYFOB) continue;
            UUID vid = getKeyfobVehicleUuid(item);
            if (vid != null && target.equals(vid.toString()) && getKeyGeneration(item) == ov.getKeyGeneration()) {
                return true;
            }
        }
        return false;
    }

    public UUID getKeyfobVehicleUuid(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) return null;
        String str = stack.getItemMeta().getPersistentDataContainer().get(vehicleUuidKey, PersistentDataType.STRING);
        try {
            return str != null ? UUID.fromString(str) : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Resolves the custom Nexo/pack key item model for a fleet vehicle id (e.g. cv_patrol -> cityvehicles:cv_patrol_key). */
    public static NamespacedKey resolveKeyItemModel(String templateId) {
        if (templateId == null || templateId.isBlank()) return null;
        String id = templateId.trim().toLowerCase(java.util.Locale.ROOT);
        if (id.startsWith("cv_")) {
            return NamespacedKey.fromString("cityvehicles:" + id + "_key");
        }
        if (id.startsWith("ar_")) {
            return NamespacedKey.fromString("arkham_rides:" + id + "_key");
        }
        return null;
    }

    /** Creates an unredeemed (craftable/claimable) or bound physical vehicle key textured with the vehicle's custom key model. */
    public ItemStack createVehicleKey(VehicleTemplate template, UUID boundVehicleUuid, String customName) {
        return createVehicleKey(template, boundVehicleUuid, customName, 0);
    }

    public ItemStack createVehicleKey(VehicleTemplate template, UUID boundVehicleUuid, String customName, int keyGeneration) {
        ItemStack item = new ItemStack(Material.TRIPWIRE_HOOK);
        updateVehicleKeyMeta(item, template.id(), customName != null ? customName : template.displayName(), boundVehicleUuid, keyGeneration);
        return item;
    }

    /** Converts an unredeemed physical vehicle key into a bound key in-place after claiming into /garage. */
    public void bindVehicleKey(ItemStack stack, String templateId, UUID vehicleUuid, String customName) {
        bindVehicleKey(stack, templateId, vehicleUuid, customName, 0);
    }

    public void bindVehicleKey(ItemStack stack, String templateId, UUID vehicleUuid, String customName, int keyGeneration) {
        if (stack == null || vehicleUuid == null) return;
        updateVehicleKeyMeta(stack, templateId, customName, vehicleUuid, keyGeneration);
    }

    private void updateVehicleKeyMeta(ItemStack item, String templateId, String displayName, UUID boundVehicleUuid, int keyGeneration) {
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return;
        NamespacedKey keyModel = resolveKeyItemModel(templateId);
        if (keyModel != null) {
            meta.setItemModel(keyModel);
        }
        String safeName = displayName != null && !displayName.isBlank() ? displayName : templateId;
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(kindKey, PersistentDataType.STRING, ItemKind.VEHICLE_KEY.name());
        if (templateId != null && !templateId.isBlank()) {
            pdc.set(templateIdKey, PersistentDataType.STRING, templateId);
        }
        if (boundVehicleUuid == null) {
            // Short, clean display name so CityCorp ChestShop signs print "<Model> Key" cleanly
            meta.displayName(noItalic("<gold><name>", Placeholder.unparsed("name", formatUnredeemedKeyDisplayName(safeName))));
            meta.lore(List.of(
                    noItalic("<gray>Blueprint: <white><id>", Placeholder.unparsed("id", templateId != null ? templateId : "unknown")),
                    noItalic("<yellow>Right-Click ground <gray>to claim & spawn into your Garage!"),
                    noItalic("<dark_gray>Unredeemed · Ready for crafting & ChestShops")
            ));
            pdc.remove(vehicleUuidKey);
        } else {
            meta.displayName(noItalic("<aqua>Smart Key: <white><name>", Placeholder.unparsed("name", safeName)));
            meta.lore(List.of(
                    noItalic("<gray>Vehicle ID: <white>" + boundVehicleUuid.toString().substring(0, 8)),
                    noItalic("<yellow>Right-Click <gray>Spawn (stored) / Lock-Unlock (32m)"),
                    noItalic("<aqua>Shift+Right-Click car <gray>Recall into Garage"),
                    noItalic("<light_purple>Shift+Right-Click player <gray>Share / Unshare driver"),
                    noItalic("<green>Left-Click <gray>Ping & locate · <dark_gray>Shift+Left <gray>Access GUI"),
                    noItalic("<dark_gray>Owned key · Use /v forsale or /v transfer to sell")
            ));
            pdc.set(vehicleUuidKey, PersistentDataType.STRING, boundVehicleUuid.toString());
            pdc.set(keyGenKey, PersistentDataType.INTEGER, keyGeneration);
        }
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        item.setItemMeta(meta);
    }

    public ItemStack createRoadWand() {
        ItemStack item = new ItemStack(Material.BLAZE_ROD);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(noItalic("<gold>🛣 CityVehicles Road Wand"));
            meta.lore(List.of(
                    noItalic("<yellow>Left-Click block <gray>Add road node & auto-connect"),
                    noItalic("<aqua>Right-Click block <gray>Select nearest existing node"),
                    noItalic("<red>Shift+Right-Click <gray>Toggle intersection STOP node")
            ));
            meta.getPersistentDataContainer().set(kindKey, PersistentDataType.STRING, ItemKind.ROAD_WAND.name());
            item.setItemMeta(meta);
        }
        return item;
    }

    /** Pure testable formatter ensuring unredeemed keys render cleanly on 15-char CityCorp ChestShop signs. */
    public static String formatUnredeemedKeyDisplayName(String vehicleDisplayName) {
        String base = (vehicleDisplayName == null || vehicleDisplayName.isBlank()) ? "Vehicle" : vehicleDisplayName.trim();
        if (base.toLowerCase(java.util.Locale.ROOT).endsWith(" key")) {
            return base;
        }
        return base + " Key";
    }

    private static void setSignVisibleCmd(ItemMeta meta, float cmdValue) {
        try {
            CustomModelDataComponent cmdComp = meta.getCustomModelDataComponent();
            cmdComp.setFloats(List.of(cmdValue));
            meta.setCustomModelDataComponent(cmdComp);
        } catch (Throwable ignored) {
        }
    }

    public ItemStack createVipFxToken(com.cityvehicles.model.VipFxWrap fx) {
        ItemStack item = new ItemStack(Material.NETHER_STAR);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(noItalic("<color:" + fx.swatchHex() + ">" + fx.displayName() + " Wrap"));
            meta.lore(List.of(
                    noItalic("<gray>Wrap ID: <white>" + fx.id()),
                    noItalic("<yellow>Right-Click a tintable vehicle <gray>to apply this animated FX wrap!"),
                    noItalic("<dark_gray>One-time use · GPU-animated · Zero TPS impact")
            ));
            setSignVisibleCmd(meta, 9101f);
            meta.getPersistentDataContainer().set(kindKey, PersistentDataType.STRING, ItemKind.VIP_FX_TOKEN.name());
            meta.getPersistentDataContainer().set(templateIdKey, PersistentDataType.STRING, fx.id());
            item.setItemMeta(meta);
        }
        return item;
    }

    public ItemStack createVoucher(String templateId, String displayName) {
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        String cleanName = displayName != null && !displayName.isBlank() ? displayName.trim() : templateId;
        meta.displayName(noItalic("<gold><name> Voucher", Placeholder.unparsed("name", cleanName)));
        meta.lore(List.of(
                noItalic("<gray>Blueprint: <white><id>", Placeholder.unparsed("id", templateId)),
                noItalic("<yellow>Right-Click <gray>to claim into your Garage!")
        ));
        setSignVisibleCmd(meta, 9104f);
        meta.getPersistentDataContainer().set(kindKey, PersistentDataType.STRING, ItemKind.VOUCHER.name());
        meta.getPersistentDataContainer().set(templateIdKey, PersistentDataType.STRING, templateId);
        item.setItemMeta(meta);
        return item;
    }

    public String getVoucherTemplateId(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) return null;
        return stack.getItemMeta().getPersistentDataContainer().get(templateIdKey, PersistentDataType.STRING);
    }

    public ItemStack createJerrycan(String fuelType, double currentLiters, double maxLiters) {
        ItemStack item = new ItemStack(Material.BLAZE_POWDER);
        updateJerrycanMeta(item, fuelType, currentLiters, maxLiters);
        return item;
    }

    public void updateJerrycanMeta(ItemStack item, String fuelType, double currentLiters, double maxLiters) {
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return;
        double clamped = Math.max(0.0, Math.min(maxLiters, currentLiters));
        meta.displayName(noItalic(String.format("<gold>⛽ Fuel Jerrycan <yellow>(%.1fL / %.1fL)", clamped, maxLiters)));
        meta.lore(List.of(
                noItalic("<gray>Fuel Grade: <white><grade>", Placeholder.unparsed("grade", fuelType != null ? fuelType : "GASOLINE")),
                noItalic("<yellow>Right-Click Vehicle <gray>to refuel tank"),
                noItalic("<aqua>Shift + Right-Click <gray>to fill tank"),
                noItalic("<yellow>Use /fuel fill <gray>to refill can")
        ));
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(kindKey, PersistentDataType.STRING, ItemKind.JERRYCAN.name());
        pdc.set(fuelTypeKey, PersistentDataType.STRING, fuelType != null ? fuelType : "GASOLINE");
        pdc.set(fuelLitersKey, PersistentDataType.DOUBLE, clamped);
        pdc.set(fuelMaxKey, PersistentDataType.DOUBLE, maxLiters);
        item.setItemMeta(meta);
    }

    public double getJerrycanLiters(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) return 0.0;
        Double val = stack.getItemMeta().getPersistentDataContainer().get(fuelLitersKey, PersistentDataType.DOUBLE);
        return val != null ? val : 0.0;
    }

    public double getJerrycanMaxLiters(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) return 25.0;
        Double val = stack.getItemMeta().getPersistentDataContainer().get(fuelMaxKey, PersistentDataType.DOUBLE);
        return val != null ? val : 25.0;
    }

    public String getJerrycanFuelType(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) return "GASOLINE";
        String val = stack.getItemMeta().getPersistentDataContainer().get(fuelTypeKey, PersistentDataType.STRING);
        return val != null ? val : "GASOLINE";
    }

    public boolean isMinetorioSpareParts(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta() || MINETORIO_SPARE_PARTS_KEY == null) {
            return false;
        }
        return stack.getItemMeta().getPersistentDataContainer().has(MINETORIO_SPARE_PARTS_KEY, PersistentDataType.STRING);
    }

    public boolean isMinetorioAdvancedSpareParts(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta() || MINETORIO_ADV_SPARE_PARTS_KEY == null) {
            return false;
        }
        return stack.getItemMeta().getPersistentDataContainer().has(MINETORIO_ADV_SPARE_PARTS_KEY, PersistentDataType.STRING);
    }

    /** Creates a Minetorio-PDC-compatible Spare Parts or Advanced Spare Parts item for testing or recipes. */
    public ItemStack createMinetorioCompatibleSpareParts(boolean advanced) {
        ItemStack item = new ItemStack(advanced ? Material.NETHERITE_SCRAP : Material.IRON_NUGGET);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(noItalic(advanced ? "<gold>⚙ Advanced Spare Parts" : "<gray>🔧 Spare Parts"));
            meta.lore(List.of(
                    noItalic(advanced ? "<gray>High-grade automotive assembly part" : "<gray>Standard automotive replacement part"),
                    noItalic("<dark_gray>Minetorio Compatible")
            ));
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            if (MINETORIO_ITEM_KEY != null) {
                pdc.set(MINETORIO_ITEM_KEY, PersistentDataType.STRING, "MT_IS_MINETORIO_ITEM");
            }
            if (advanced && MINETORIO_ADV_SPARE_PARTS_KEY != null) {
                pdc.set(MINETORIO_ADV_SPARE_PARTS_KEY, PersistentDataType.STRING, "MT_Advanced_Spare_Parts");
            } else if (!advanced && MINETORIO_SPARE_PARTS_KEY != null) {
                pdc.set(MINETORIO_SPARE_PARTS_KEY, PersistentDataType.STRING, "MT_Spare_Parts");
            }
            item.setItemMeta(meta);
        }
        return item;
    }

    /**
     * Detects live Minetorio gasoline canisters ({@code custom_gasoline Fuel_1.yml}):
     * {@code LEATHER_HELMET} with {@code "gasoline"} in display name or lore.
     */
    public boolean isMinetorioGasoline(ItemStack stack) {
        if (stack == null || stack.getType() != Material.LEATHER_HELMET || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta.hasDisplayName() && meta.displayName() != null) {
            String plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(meta.displayName());
            if (plain.toLowerCase(java.util.Locale.ROOT).contains("gasoline")) {
                return true;
            }
        }
        if (meta.hasLore() && meta.lore() != null) {
            for (Component line : meta.lore()) {
                String plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(line);
                String lower = plain.toLowerCase(java.util.Locale.ROOT);
                if (lower.contains("type: gasoline") || lower.contains("gasoline")) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Parses the liter capacity from a Minetorio Gasoline item's lore (defaults to {@code 50.0L}). */
    public double parseMinetorioGasolineLiters(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta() || stack.getItemMeta().lore() == null) {
            return 50.0;
        }
        List<String> lines = new java.util.ArrayList<>();
        for (Component c : stack.getItemMeta().lore()) {
            lines.add(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(c));
        }
        return parseGasolineLitersFromLore(lines);
    }

    /** Pure testable lore parser for Minetorio Gasoline canisters ({@code Amount: 50.0L}). */
    public static double parseGasolineLitersFromLore(List<String> loreLines) {
        if (loreLines != null) {
            for (String raw : loreLines) {
                if (raw == null) continue;
                var m = GAS_AMOUNT_PATTERN.matcher(raw);
                if (m.find()) {
                    try {
                        double val = Double.parseDouble(m.group(1));
                        if (val > 0.0 && Double.isFinite(val)) return val;
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        return 50.0;
    }

    /** Pure testable lore updater replacing {@code Amount: <N>L} cleanly while preserving all other lines. */
    public static List<String> replaceGasolineLitersInLore(List<String> loreLines, double remainingLiters) {
        String formatted = String.format(java.util.Locale.ROOT, "Amount: %.1fL", Math.max(0.0, remainingLiters));
        List<String> out = new java.util.ArrayList<>();
        boolean replaced = false;
        if (loreLines != null) {
            for (String raw : loreLines) {
                if (!replaced && raw != null && GAS_AMOUNT_PATTERN.matcher(raw).find()) {
                    out.add(formatted);
                    replaced = true;
                } else {
                    out.add(raw);
                }
            }
        }
        if (!replaced) {
            out.add(formatted);
        }
        return out;
    }

    /** Updates a Minetorio Gasoline canister's {@code Amount: <N>L} lore line in-place without stripping dye/CMD/PDC. */
    public void updateMinetorioGasolineLiters(ItemStack stack, double remainingLiters) {
        if (stack == null || !stack.hasItemMeta()) return;
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) return;
        List<String> existing = new java.util.ArrayList<>();
        if (meta.lore() != null) {
            for (Component c : meta.lore()) {
                existing.add(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(c));
            }
        }
        List<String> updated = replaceGasolineLitersInLore(existing, remainingLiters);
        List<Component> newLore = new java.util.ArrayList<>(updated.size());
        for (String line : updated) {
            if (line != null && GAS_AMOUNT_PATTERN.matcher(line).find()) {
                newLore.add(noItalic("<gray>" + line));
            } else {
                newLore.add(noItalic("<gray>" + (line != null ? line : "")));
            }
        }
        meta.lore(newLore);
        stack.setItemMeta(meta);
    }

    /**
     * Partially consumes {@code usedLiters} from a Minetorio Gasoline canister stack.
     * Leftover fuel stays on the canister (splits off a 1-count partial canister when stack size &gt; 1).
     */
    public void consumePartialMinetorioGasoline(Player player, ItemStack held, double usedLiters) {
        if (held == null || held.getType().isAir()) return;
        double current = parseMinetorioGasolineLiters(held);
        double remaining = Math.max(0.0, current - Math.max(0.0, usedLiters));
        if (remaining <= 0.05) {
            held.setAmount(held.getAmount() - 1);
            return;
        }
        if (held.getAmount() > 1) {
            ItemStack partial = held.clone();
            partial.setAmount(1);
            updateMinetorioGasolineLiters(partial, remaining);
            held.setAmount(held.getAmount() - 1);
            giveItemOrDrop(player, partial);
        } else {
            updateMinetorioGasolineLiters(held, remaining);
        }
    }

    public ItemStack createGasPumpItem() {
        return createTexturedHead(
                GAS_PUMP_TEXTURE,
                "<gold>Gas Pump",
                List.of(
                        "<gray>Place to deploy a stocked fuel station",
                        "<gray>Restock with <yellow>Minetorio Gasoline</yellow> canisters",
                        "<gray>Configure price, corp & trust with <white>/v pump</white>"
                ),
                ItemKind.GAS_PUMP,
                9102f
        );
    }

    public ItemStack createEvChargerItem() {
        return createTexturedHead(
                EV_CHARGER_TEXTURE,
                "<aqua>EV Charger",
                List.of(
                        "<gray>Place directly on top of a <yellow>Minetorio Battery</yellow>",
                        "<gray>Draws real power from the battery / grid below",
                        "<gray>Configure fee & free friends with <white>/v charger</white>"
                ),
                ItemKind.EV_CHARGER,
                9103f
        );
    }

    private ItemStack createTexturedHead(String base64, String displayMini, List<String> loreMini, ItemKind kind, float cmdValue) {
        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        ItemMeta meta = head.getItemMeta();
        if (meta != null) {
            if (meta instanceof org.bukkit.inventory.meta.SkullMeta skull && org.bukkit.Bukkit.getServer() != null) {
                try {
                    UUID stable = UUID.nameUUIDFromBytes(("cityvehicles:" + kind.name()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    com.destroystokyo.paper.profile.PlayerProfile profile = org.bukkit.Bukkit.createProfile(stable);
                    profile.setProperty(new com.destroystokyo.paper.profile.ProfileProperty("textures", base64));
                    skull.setPlayerProfile(profile);
                } catch (Throwable ignored) {
                }
            }
            setSignVisibleCmd(meta, cmdValue);
            meta.displayName(noItalic(displayMini));
            meta.lore(loreMini.stream().map(VehicleItemManager::noItalic).toList());
            meta.getPersistentDataContainer().set(kindKey, PersistentDataType.STRING, kind.name());
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            head.setItemMeta(meta);
        }
        return head;
    }

    public static int countMatchingItems(Player player, java.util.function.Predicate<ItemStack> predicate) {
        if (player == null || predicate == null) return 0;
        int total = 0;
        for (ItemStack item : player.getInventory().getContents()) {
            if (item != null && !item.getType().isAir() && predicate.test(item)) {
                total += item.getAmount();
            }
        }
        return total;
    }

    public static int consumeMatchingItems(Player player, java.util.function.Predicate<ItemStack> predicate, int needed) {
        if (player == null || predicate == null || needed <= 0) return 0;
        int remaining = needed;
        ItemStack[] contents = player.getInventory().getContents();
        for (int i = 0; i < contents.length && remaining > 0; i++) {
            ItemStack item = contents[i];
            if (item == null || item.getType().isAir() || !predicate.test(item)) continue;
            int take = Math.min(remaining, item.getAmount());
            if (take >= item.getAmount()) {
                player.getInventory().setItem(i, null);
            } else {
                item.setAmount(item.getAmount() - take);
            }
            remaining -= take;
        }
        return needed - remaining;
    }

    /**
     * Matches an inventory item against a resource spec string:
     * <ul>
     *   <li>{@code minetorio:<key>} (e.g. {@code minetorio:mt_steel_plate}, {@code minetorio:mt_spare_parts})</li>
     *   <li>{@code nexo:<id>} (matches {@code nexo:id} PDC string)</li>
     *   <li>Vanilla {@link Material} name (e.g. {@code IRON_BLOCK}, {@code NETHERITE_BLOCK}, {@code RESIN_BLOCK}) —
     *       skips custom Minetorio/Nexo/CityVehicles PDC items to avoid accidental consumption</li>
     * </ul>
     */
    public boolean matchesItemSpec(ItemStack stack, String spec) {
        if (stack == null || stack.getType().isAir() || spec == null || spec.isBlank()) {
            return false;
        }
        String norm = spec.trim().toLowerCase(java.util.Locale.ROOT);
        if (norm.startsWith("minetorio:")) {
            if (!stack.hasItemMeta()) return false;
            String keyPart = norm.substring("minetorio:".length()).trim();
            if (keyPart.isEmpty()) return false;
            PersistentDataContainer pdc = stack.getItemMeta().getPersistentDataContainer();
            NamespacedKey nk = NamespacedKey.fromString("minetorio:" + keyPart);
            if (nk != null && pdc.getKeys().contains(nk)) {
                return true;
            }
            // Fallback for Minetorio items that only stamp mt_is_minetorio_item + display name
            if (MINETORIO_ITEM_KEY != null && pdc.getKeys().contains(MINETORIO_ITEM_KEY) && stack.getItemMeta().hasDisplayName()) {
                String plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                        .serialize(stack.getItemMeta().displayName())
                        .toLowerCase(java.util.Locale.ROOT)
                        .replaceAll("[^a-z0-9]+", "_")
                        .replaceAll("^_|_$", "");
                String wanted = keyPart.startsWith("mt_") ? keyPart.substring(3) : keyPart;
                return plain.equals(wanted) || plain.contains(wanted);
            }
            return false;
        }
        if (norm.startsWith("nexo:")) {
            if (!stack.hasItemMeta() || NEXO_ID_KEY == null) return false;
            String wanted = norm.substring("nexo:".length()).trim();
            String id = stack.getItemMeta().getPersistentDataContainer().get(NEXO_ID_KEY, PersistentDataType.STRING);
            return id != null && id.trim().equalsIgnoreCase(wanted);
        }
        // Vanilla material match — exclude tagged custom items
        Material mat = Material.matchMaterial(norm.toUpperCase(java.util.Locale.ROOT));
        if (mat == null || stack.getType() != mat) {
            return false;
        }
        if (stack.hasItemMeta()) {
            PersistentDataContainer pdc = stack.getItemMeta().getPersistentDataContainer();
            if (pdc.has(kindKey, PersistentDataType.STRING)) return false;
            if (NEXO_ID_KEY != null && pdc.has(NEXO_ID_KEY, PersistentDataType.STRING)) return false;
            if (MINETORIO_ITEM_KEY != null && pdc.getKeys().contains(MINETORIO_ITEM_KEY)) return false;
            for (NamespacedKey k : pdc.getKeys()) {
                if ("minetorio".equalsIgnoreCase(k.getNamespace())) return false;
            }
        }
        return true;
    }

    public int countItemSpec(Player player, String spec) {
        return countMatchingItems(player, item -> matchesItemSpec(item, spec));
    }

    public int consumeItemSpec(Player player, String spec, int needed) {
        return consumeMatchingItems(player, item -> matchesItemSpec(item, spec), needed);
    }

    public boolean consumeWrapToken(Player player, String fxId) {
        if (player == null || fxId == null || fxId.isBlank()) return false;
        String target = fxId.trim().toLowerCase(java.util.Locale.ROOT);
        int consumed = consumeMatchingItems(player, item -> {
            if (getItemKind(item) != ItemKind.VIP_FX_TOKEN) return false;
            String id = getVoucherTemplateId(item);
            return id != null && id.trim().equalsIgnoreCase(target);
        }, 1);
        return consumed >= 1;
    }

    public ItemStack createTireKit() {
        return createSimpleTool(Material.BLACK_CONCRETE, ItemKind.TIRE_KIT,
                "<dark_gray>🛞 <white>Spare Tire & Patch Kit",
                List.of("<gray>Restores vehicle <green>Tires</green> to 100%", "<yellow>Right-Click Vehicle <gray>to install (3s)", "<dark_gray>Craftable in Minetorio"));
    }

    public ItemStack createJumpStarter() {
        return createSimpleTool(Material.COPPER_INGOT, ItemKind.JUMP_STARTER,
                "<gold>⚡ Jump-Starter Battery Pack",
                List.of("<gray>Recharges vehicle <yellow>Battery</yellow> to 100%", "<yellow>Right-Click Vehicle <gray>to jump-start (3s)", "<dark_gray>Craftable in Minetorio"));
    }

    public ItemStack createBodyPanelKit() {
        return createSimpleTool(Material.IRON_INGOT, ItemKind.BODY_PANEL,
                "<gray>🔩 <white>Body Weld & Panel Kit",
                List.of("<gray>Repairs <aqua>+45% Body</aqua> damage", "<yellow>Right-Click Vehicle <gray>to weld panels (4s)", "<dark_gray>Craftable in Minetorio"));
    }

    public ItemStack createEnginePartKit() {
        return createSimpleTool(Material.PISTON, ItemKind.ENGINE_PART,
                "<gold>⚙ Engine Rebuild Kit",
                List.of("<gray>Repairs <green>+50% Engine</green> & clears stalls", "<yellow>Open Hood first · Right-Click Vehicle (5s)", "<dark_gray>Craftable in Minetorio"));
    }

    public ItemStack createItemById(String id) {
        if (id == null) return null;
        String clean = id.trim().toLowerCase(java.util.Locale.ROOT);
        if (clean.startsWith("wrap:")) {
            return com.cityvehicles.model.VipFxWrap.fromId(clean.substring(5))
                    .map(this::createVipFxToken)
                    .orElse(null);
        }
        return switch (clean) {
            case "repair_kit" -> createRepairKit();
            case "tire_kit" -> createTireKit();
            case "jump_starter" -> createJumpStarter();
            case "body_panel" -> createBodyPanelKit();
            case "engine_part" -> createEnginePartKit();
            case "spare_parts" -> createMinetorioCompatibleSpareParts(false);
            case "advanced_spare_parts" -> createMinetorioCompatibleSpareParts(true);
            case "gas_pump" -> createGasPumpItem();
            case "ev_charger" -> createEvChargerItem();
            case "extinguisher" -> createFireExtinguisher();
            case "spray_gun" -> createPaintSprayGun(0xD32F2F);
            case "paint_bucket" -> createPaintBucket(0x1976D2);
            case "jerrycan_gas" -> createJerrycan("GASOLINE", 25.0, 25.0);
            case "jerrycan_diesel" -> createJerrycan("DIESEL", 25.0, 25.0);
            case "jerrycan_jet" -> createJerrycan("AVIATION_JET", 25.0, 25.0);
            default -> null;
        };
    }

    public static java.util.List<String> allToolItemIds() {
        return List.of("repair_kit", "tire_kit", "jump_starter", "body_panel", "engine_part",
                "spare_parts", "advanced_spare_parts", "gas_pump", "ev_charger",
                "extinguisher", "spray_gun", "paint_bucket", "jerrycan_gas", "jerrycan_diesel", "jerrycan_jet");
    }

    private ItemStack createSimpleTool(Material mat, ItemKind kind, String nameMini, List<String> loreMini) {
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(noItalic(nameMini));
            meta.lore(loreMini.stream().map(VehicleItemManager::noItalic).toList());
            meta.getPersistentDataContainer().set(kindKey, PersistentDataType.STRING, kind.name());
            item.setItemMeta(meta);
        }
        return item;
    }

    public ItemStack createPaintSprayGun(int rgb) {
        ItemStack item = new ItemStack(Material.LEATHER_HORSE_ARMOR);
        updatePaintSprayMeta(item, rgb, ItemKind.PAINT_SPRAY_GUN);
        return item;
    }

    public ItemStack createPaintBucket(int rgb) {
        ItemStack item = new ItemStack(Material.LEATHER_CHESTPLATE);
        updatePaintSprayMeta(item, rgb, ItemKind.PAINT_BUCKET);
        return item;
    }

    public void updatePaintSprayMeta(ItemStack item, int rgb, ItemKind kind) {
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return;
        int cleanRgb = rgb & 0xFFFFFF;
        String hex = String.format("#%06X", cleanRgb);
        String label = kind == ItemKind.PAINT_SPRAY_GUN ? "🎨 Automotive Paint Spray Gun" : "🪣 Automotive Paint Bucket";
        meta.displayName(noItalic("<color:" + hex + ">" + label + " (" + hex + ")"));
        meta.lore(List.of(
                noItalic("<gray>Color Swatch: <color:" + hex + ">████████ " + hex),
                noItalic("<yellow>Right-Click Vehicle <gray>to repaint bodywork"),
                noItalic("<yellow>Left-Click Air <gray>to cycle preset automotive colors")
        ));
        if (meta instanceof LeatherArmorMeta leatherMeta) {
            leatherMeta.setColor(Color.fromRGB(cleanRgb));
        }
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_DYE);
        meta.getPersistentDataContainer().set(kindKey, PersistentDataType.STRING, kind.name());
        meta.getPersistentDataContainer().set(paintRgbKey, PersistentDataType.INTEGER, cleanRgb);
        item.setItemMeta(meta);
    }

    public int cycleSprayColor(ItemStack item) {
        int current = getPaintRgb(item);
        int nextIdx = 0;
        for (int i = 0; i < SPRAY_PRESET_COLORS.length; i++) {
            if (SPRAY_PRESET_COLORS[i] == current) {
                nextIdx = (i + 1) % SPRAY_PRESET_COLORS.length;
                break;
            }
        }
        int nextColor = SPRAY_PRESET_COLORS[nextIdx];
        ItemKind kind = getItemKind(item);
        updatePaintSprayMeta(item, nextColor, kind != null ? kind : ItemKind.PAINT_SPRAY_GUN);
        return nextColor;
    }

    public int getPaintRgb(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) return 0xD32F2F;
        Integer val = stack.getItemMeta().getPersistentDataContainer().get(paintRgbKey, PersistentDataType.INTEGER);
        return val != null ? val : 0xD32F2F;
    }

    public ItemStack createRepairKit() {
        ItemStack item = new ItemStack(Material.IRON_INGOT);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(noItalic("<green>🔧 Mechanic's Engine Repair Kit"));
        meta.lore(List.of(
                noItalic("<gray>Restores vehicle HP & fixes water-stalled engines"),
                noItalic("<yellow>Right-Click Vehicle <gray>to repair")
        ));
        meta.getPersistentDataContainer().set(kindKey, PersistentDataType.STRING, ItemKind.REPAIR_KIT.name());
        item.setItemMeta(meta);
        return item;
    }

    public ItemStack createFireExtinguisher() {
        ItemStack item = new ItemStack(Material.RED_CANDLE);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(noItalic("<red>🧯 CO2 Fire Extinguisher"));
        meta.lore(List.of(
                noItalic("<gray>Extinguishes critical engine fires immediately"),
                noItalic("<yellow>Right-Click Burning Vehicle <gray>to spray foam")
        ));
        meta.getPersistentDataContainer().set(kindKey, PersistentDataType.STRING, ItemKind.FIRE_EXTINGUISHER.name());
        item.setItemMeta(meta);
        return item;
    }

    /** Reads {@code nexo:id} from an item's PersistentDataContainer (zero-dependency, same key used by CityPolice). */
    public static String getNexoId(ItemStack item) {
        if (item == null || item.getType() == Material.AIR || NEXO_ID_KEY == null) return null;
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return null;
        String id = meta.getPersistentDataContainer().get(NEXO_ID_KEY, PersistentDataType.STRING);
        return (id == null || id.isBlank()) ? null : id;
    }

    /** True when {@code item} is a CityVehicles Wheel Clamp or matches the configured Nexo clamp item ID. */
    public boolean isWheelClampItem(ItemStack item, String configuredNexoId) {
        if (item == null || item.getType() == Material.AIR) return false;
        if (getItemKind(item) == ItemKind.WHEEL_CLAMP) return true;
        if (configuredNexoId != null && !configuredNexoId.isBlank()) {
            String nexoId = getNexoId(item);
            return nexoId != null && configuredNexoId.trim().equalsIgnoreCase(nexoId.trim());
        }
        return false;
    }

    /** Consumes 1 physical Wheel Clamp from main hand (preferred) or offhand, returning a 1-item copy or {@code null}. */
    public ItemStack findAndConsumeWheelClamp(Player player, String configuredNexoId) {
        if (player == null) return null;
        ItemStack main = player.getInventory().getItemInMainHand();
        if (isWheelClampItem(main, configuredNexoId)) {
            ItemStack copy = main.clone();
            copy.setAmount(1);
            main.setAmount(main.getAmount() - 1);
            player.getInventory().setItemInMainHand(main.getAmount() <= 0 ? null : main);
            return copy;
        }
        ItemStack off = player.getInventory().getItemInOffHand();
        if (isWheelClampItem(off, configuredNexoId)) {
            ItemStack copy = off.clone();
            copy.setAmount(1);
            off.setAmount(off.getAmount() - 1);
            player.getInventory().setItemInOffHand(off.getAmount() <= 0 ? null : off);
            return copy;
        }
        return null;
    }

    public ItemStack createWheelClamp() {
        ItemStack item = new ItemStack(Material.HEAVY_WEIGHTED_PRESSURE_PLATE);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(noItalic("<gold>Police Wheel Clamp (Boot)"));
        meta.lore(List.of(
                noItalic("<gray>Physical police enforcement boot"),
                noItalic("<gray>Immobilizes target vehicle until removed"),
                noItalic("<gray>or towed to an impound lot."),
                noItalic("<yellow>Right-Click Vehicle <gray>or <white>/v clamp")
        ));
        CustomModelDataComponent cmd = meta.getCustomModelDataComponent();
        cmd.setFloats(List.of(9105f));
        meta.setCustomModelDataComponent(cmd);
        meta.getPersistentDataContainer().set(kindKey, PersistentDataType.STRING, ItemKind.WHEEL_CLAMP.name());
        item.setItemMeta(meta);
        return item;
    }

    /**
     * Resolves a legacy VehiclesPlus voucher (either a Nexo stick voucher carrying {@code nexo:id}
     * or a native VehiclesPlus paper voucher carrying {@code custom_data.vehicle} / voucher lore)
     * into its consolidated CityVehicles template ID, or {@code null} if unrelated.
     */
    public String resolveLegacyVehiclesPlusVoucher(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || getItemKind(stack) != null) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) return null;

        // Case A: Legacy Nexo stick voucher (or any item with a matching legacy vehicle nexo:id)
        String nexoId = getNexoId(stack);
        if (nexoId != null) {
            String mapped = com.cityvehicles.importer.VehiclesPlusMigrator.resolveLegacyVoucherTemplateId(nexoId);
            if (mapped != null) return mapped;
        }

        // Case B: Legacy VehiclesPlus native PAPER voucher
        if (stack.getType() == Material.PAPER) {
            String compStr = null;
            try {
                compStr = meta.getAsComponentString();
            } catch (Throwable ignored) {
            }
            String displayPlain = meta.displayName() != null
                    ? net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(meta.displayName())
                    : null;
            List<String> lorePlain = new java.util.ArrayList<>();
            if (meta.lore() != null) {
                for (Component c : meta.lore()) {
                    lorePlain.add(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(c));
                }
            }
            return parseLegacyVoucherFromDataAndText(compStr, displayPlain, lorePlain);
        }
        return null;
    }

    /** Pure testable parser for legacy VehiclesPlus paper vouchers ({@code custom_data.vehicle} or lore fallback). */
    public static String parseLegacyVoucherFromDataAndText(String componentString, String displayPlain, List<String> loreLines) {
        if (componentString != null && !componentString.isBlank()) {
            var m = LEGACY_VOUCHER_NBT_PATTERN.matcher(componentString);
            if (m.find()) {
                String mapped = com.cityvehicles.importer.VehiclesPlusMigrator.resolveLegacyVoucherTemplateId(m.group(1));
                if (mapped != null) return mapped;
            }
        }
        if (displayPlain != null && displayPlain.toLowerCase(java.util.Locale.ROOT).contains("vehicle voucher") && loreLines != null) {
            for (String line : loreLines) {
                if (line == null) continue;
                var m = LEGACY_VOUCHER_LORE_PATTERN.matcher(line.trim());
                if (m.find()) {
                    String mapped = com.cityvehicles.importer.VehiclesPlusMigrator.resolveLegacyVoucherTemplateId(m.group(1));
                    if (mapped != null) return mapped;
                }
            }
        }
        return null;
    }

    /**
     * Resolves a legacy VehiclesPlus fuel canister ({@code LEATHER_HELMET} with {@code FUEL_TYPE}/{@code liters}
     * custom data or matching {@code Fuel} display name + lore) into a CityVehicles {@link LegacyFuelSpec}.
     */
    public LegacyFuelSpec resolveLegacyVehiclesPlusFuel(ItemStack stack) {
        if (stack == null || stack.getType() != Material.LEATHER_HELMET || getItemKind(stack) != null) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) return null;
        String compStr = null;
        try {
            compStr = meta.getAsComponentString();
        } catch (Throwable ignored) {
        }
        String displayPlain = meta.displayName() != null
                ? net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(meta.displayName())
                : null;
        List<String> lorePlain = new java.util.ArrayList<>();
        if (meta.lore() != null) {
            for (Component c : meta.lore()) {
                lorePlain.add(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(c));
            }
        }
        return parseLegacyFuelFromDataAndText(compStr, displayPlain, lorePlain);
    }

    /** Pure testable parser for legacy VehiclesPlus fuel cans. */
    public static LegacyFuelSpec parseLegacyFuelFromDataAndText(String componentString, String displayPlain, List<String> loreLines) {
        String rawType = null;
        Double liters = null;

        if (componentString != null && !componentString.isBlank()) {
            var tm = LEGACY_FUEL_TYPE_NBT_PATTERN.matcher(componentString);
            if (tm.find()) rawType = tm.group(1);
            var lm = LEGACY_FUEL_LITERS_NBT_PATTERN.matcher(componentString);
            if (lm.find()) {
                try {
                    liters = Double.parseDouble(lm.group(1));
                } catch (NumberFormatException ignored) {
                }
            }
        }

        if (rawType == null && displayPlain != null && displayPlain.trim().toLowerCase(java.util.Locale.ROOT).endsWith("fuel") && loreLines != null) {
            for (String line : loreLines) {
                if (line == null) continue;
                var tm = LEGACY_FUEL_TYPE_LORE_PATTERN.matcher(line.trim());
                if (tm.find() && rawType == null) {
                    rawType = tm.group(1);
                }
                var lm = GAS_AMOUNT_PATTERN.matcher(line.trim());
                if (lm.find() && liters == null) {
                    try {
                        liters = Double.parseDouble(lm.group(1));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }

        if (rawType == null) return null;
        String mappedType = switch (rawType.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "gasoline", "petrol", "unleaded", "gas" -> "GASOLINE";
            case "diesel" -> "DIESEL";
            case "jet", "aviation", "aviation_jet", "kerosene" -> "AVIATION_JET";
            default -> null;
        };
        if (mappedType == null) return null;
        double finalLiters = (liters != null && Double.isFinite(liters)) ? liters : 50.0;
        finalLiters = Math.max(1.0, Math.min(100.0, finalLiters));
        return new LegacyFuelSpec(mappedType, finalLiters);
    }

    /** Adds an item to the player's inventory and drops any overflow at their feet. */
    public static void giveItemOrDrop(Player player, ItemStack item) {
        if (player == null || item == null || item.getType().isAir()) return;
        var overflow = player.getInventory().addItem(item);
        if (!overflow.isEmpty() && player.getWorld() != null) {
            overflow.values().forEach(left -> player.getWorld().dropItemNaturally(player.getLocation(), left));
        }
    }

    private static Component noItalic(String miniMessage) {
        return MM.deserialize(miniMessage).decoration(TextDecoration.ITALIC, false);
    }

    private static Component noItalic(String miniMessage, TagResolver resolver) {
        if (resolver == null) {
            return noItalic(miniMessage);
        }
        return MM.deserialize(miniMessage, resolver).decoration(TextDecoration.ITALIC, false);
    }
}
