package com.cityvehicles.upgrade;

import com.cityvehicles.audit.AuditLog;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.permission.CityPermissions;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Mechanic-only resource-based vehicle upgrades and 3-tier Bulletproof Armor system.
 * Consumes vanilla blocks/items, Minetorio components, or Nexo items configured under {@code upgrades.recipes.*}.
 */
public class UpgradeManager {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    public record ResourceRequirement(String spec, int amount) {
        public String displayName() {
            return formatSpecName(spec);
        }

        public String format() {
            return amount + "x " + displayName();
        }
    }

    public enum UpgradeType {
        SPEED("speed", "Max Speed Upgrade"),
        ACCELERATION("acceleration", "Acceleration / Turbo"),
        FUEL_TANK("fuel_tank", "Fuel Tank / Battery Pack"),
        HANDLING("handling", "Steering / Handling"),
        ARMOR_TIER_1("armor_tier_1", "Tier 1 Armor (Light)"),
        ARMOR_TIER_2("armor_tier_2", "Tier 2 Armor (Medium + Run-Flat)"),
        ARMOR_TIER_3("armor_tier_3", "Tier 3 Armor (Heavy Bulletproof)");

        public final String configKey;
        public final String label;

        UpgradeType(String configKey, String label) {
            this.configKey = configKey;
            this.label = label;
        }

        public int armorTier() {
            return switch (this) {
                case ARMOR_TIER_1 -> 1;
                case ARMOR_TIER_2 -> 2;
                case ARMOR_TIER_3 -> 3;
                default -> 0;
            };
        }

        public boolean isArmor() {
            return armorTier() > 0;
        }

        public static UpgradeType forArmorTier(int tier) {
            return switch (tier) {
                case 1 -> ARMOR_TIER_1;
                case 2 -> ARMOR_TIER_2;
                case 3 -> ARMOR_TIER_3;
                default -> null;
            };
        }
    }

    private final VehicleManager vehicleManager;
    private final VehicleItemManager itemManager;
    private final AuditLog auditLog;
    private final Supplier<FileConfiguration> configSupplier;

    public UpgradeManager(
            VehicleManager vehicleManager,
            VehicleItemManager itemManager,
            AuditLog auditLog,
            Supplier<FileConfiguration> configSupplier
    ) {
        this.vehicleManager = vehicleManager;
        this.itemManager = itemManager;
        this.auditLog = auditLog;
        this.configSupplier = configSupplier;
    }

    public static Map<UpgradeType, List<ResourceRequirement>> defaultRecipes() {
        Map<UpgradeType, List<ResourceRequirement>> map = new EnumMap<>(UpgradeType.class);
        map.put(UpgradeType.SPEED, List.of(
                new ResourceRequirement("REDSTONE_BLOCK", 2),
                new ResourceRequirement("GOLD_BLOCK", 2),
                new ResourceRequirement("GUNPOWDER", 8),
                new ResourceRequirement("minetorio:mt_combustion_drivetrain", 1),
                new ResourceRequirement("minetorio:mt_processing_unit", 2)
        ));
        map.put(UpgradeType.ACCELERATION, List.of(
                new ResourceRequirement("GOLD_BLOCK", 2),
                new ResourceRequirement("LAPIS_BLOCK", 2),
                new ResourceRequirement("GUNPOWDER", 8),
                new ResourceRequirement("minetorio:mt_reinforced_turbine_blade", 2),
                new ResourceRequirement("minetorio:mt_electric_drivetrain", 1)
        ));
        map.put(UpgradeType.FUEL_TANK, List.of(
                new ResourceRequirement("IRON_BLOCK", 4),
                new ResourceRequirement("REDSTONE_BLOCK", 2),
                new ResourceRequirement("RESIN_BLOCK", 2),
                new ResourceRequirement("minetorio:mt_steel_plate", 8),
                new ResourceRequirement("minetorio:mt_vehicle_control_unit", 1)
        ));
        map.put(UpgradeType.HANDLING, List.of(
                new ResourceRequirement("RESIN_BLOCK", 3),
                new ResourceRequirement("LAPIS_BLOCK", 2),
                new ResourceRequirement("EMERALD_BLOCK", 2),
                new ResourceRequirement("minetorio:mt_vehicle_control_unit", 1),
                new ResourceRequirement("minetorio:mt_processing_unit", 2)
        ));
        map.put(UpgradeType.ARMOR_TIER_1, List.of(
                new ResourceRequirement("IRON_BLOCK", 4),
                new ResourceRequirement("RESIN_BLOCK", 2),
                new ResourceRequirement("minetorio:mt_vehicle_chassis", 1),
                new ResourceRequirement("minetorio:mt_steel_plate", 8)
        ));
        map.put(UpgradeType.ARMOR_TIER_2, List.of(
                new ResourceRequirement("IRON_BLOCK", 8),
                new ResourceRequirement("EMERALD_BLOCK", 2),
                new ResourceRequirement("RESIN_BLOCK", 4),
                new ResourceRequirement("minetorio:mt_heavy_vehicle_chassis", 1),
                new ResourceRequirement("minetorio:mt_low_density_structure", 4)
        ));
        map.put(UpgradeType.ARMOR_TIER_3, List.of(
                new ResourceRequirement("NETHERITE_BLOCK", 2),
                new ResourceRequirement("EMERALD_BLOCK", 4),
                new ResourceRequirement("GOLD_BLOCK", 4),
                new ResourceRequirement("minetorio:mt_heavy_vehicle_chassis", 2),
                new ResourceRequirement("minetorio:mt_low_density_structure", 6),
                new ResourceRequirement("minetorio:mt_processing_unit", 4),
                new ResourceRequirement("minetorio:mt_rocket_parts", 2)
        ));
        return Collections.unmodifiableMap(map);
    }

    public static List<ResourceRequirement> parseRequirements(List<String> rawList) {
        if (rawList == null || rawList.isEmpty()) return List.of();
        List<ResourceRequirement> out = new ArrayList<>();
        for (String entry : rawList) {
            ResourceRequirement req = parseRequirement(entry);
            if (req != null) out.add(req);
        }
        return out;
    }

    /** Parses specs such as {@code IRON_BLOCK:4} or {@code minetorio:mt_steel_plate:12}. */
    public static ResourceRequirement parseRequirement(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String trimmed = raw.trim();
        int lastColon = trimmed.lastIndexOf(':');
        if (lastColon <= 0 || lastColon >= trimmed.length() - 1) return null;
        String spec = trimmed.substring(0, lastColon).trim();
        String qtyStr = trimmed.substring(lastColon + 1).trim();
        try {
            int qty = Integer.parseInt(qtyStr);
            if (spec.isEmpty() || qty <= 0) return null;
            return new ResourceRequirement(spec, qty);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    public List<ResourceRequirement> getRecipe(UpgradeType type) {
        FileConfiguration cfg = configSupplier.get();
        if (cfg != null) {
            List<String> raw = cfg.getStringList("upgrades.recipes." + type.configKey);
            if (!raw.isEmpty()) {
                List<ResourceRequirement> parsed = parseRequirements(raw);
                if (!parsed.isEmpty()) return parsed;
            }
        }
        return defaultRecipes().getOrDefault(type, List.of());
    }

    public boolean hasAllResources(Player player, UpgradeType type) {
        for (ResourceRequirement req : getRecipe(type)) {
            if (itemManager.countItemSpec(player, req.spec()) < req.amount()) {
                return false;
            }
        }
        return true;
    }

    public List<String> formatRecipeLore(Player player, UpgradeType type) {
        List<String> lines = new ArrayList<>();
        for (ResourceRequirement req : getRecipe(type)) {
            int have = itemManager.countItemSpec(player, req.spec());
            String color = have >= req.amount() ? "<green>" : "<red>";
            lines.add(color + "- " + req.amount() + "x " + req.displayName() + " <dark_gray>(" + have + "/" + req.amount() + ")");
        }
        return lines;
    }

    public boolean installUpgrade(Player mechanic, ActiveVehicle target, UpgradeType type) {
        if (mechanic == null || target == null || type == null) return false;
        if (!CityPermissions.isMechanic(mechanic)) {
            mechanic.sendMessage(MM.deserialize("<red>Only Mechanics can install vehicle upgrades."));
            return false;
        }
        OwnedVehicle ov = target.getOwnedVehicle();
        VehicleTemplate tpl = target.getTemplate();
        VehicleStatSpec s = tpl.stats();
        Garage garage = vehicleManager.getGarage(ov.getGarageName()).orElse(null);

        if (ov.isLocked() && !CityPermissions.hasVehicleAccess(mechanic, ov, garage, GaragePermission.UPGRADE)) {
            mechanic.sendMessage(MM.deserialize("<red>Unlock the vehicle before installing upgrades."));
            return false;
        }
        if (Math.abs(target.getCurrentSpeedKmh()) > 2.0) {
            mechanic.sendMessage(MM.deserialize("<red>Bring the vehicle to a complete stop before upgrading it."));
            return false;
        }

        // Validate upgrade eligibility / cap
        if (type.isArmor()) {
            int maxTier = OwnedVehicle.getMaxArmorTier(tpl);
            if (maxTier <= 0) {
                mechanic.sendMessage(MM.deserialize("<red>Bulletproof armor cannot be installed on this vehicle type."));
                return false;
            }
            int nextTier = type.armorTier();
            if (nextTier > maxTier) {
                mechanic.sendMessage(MM.deserialize("<red>This vehicle can only accept up to " + OwnedVehicle.getArmorTierLabel(maxTier) + "."));
                return false;
            }
            if (ov.getArmorTier() != nextTier - 1) {
                mechanic.sendMessage(MM.deserialize("<yellow>Install armor tiers in order (current: " + OwnedVehicle.getArmorTierLabel(ov.getArmorTier()) + ")."));
                return false;
            }
        } else {
            switch (type) {
                case SPEED -> {
                    if (ov.getSpeedBonus() >= s.maxSpeedUpgradeBonusKmh() - 0.001) {
                        mechanic.sendMessage(MM.deserialize("<yellow>Max Speed is already maxed out."));
                        return false;
                    }
                }
                case ACCELERATION -> {
                    if (ov.getAccelerationBonus() >= s.maxAccelerationBonus() - 0.001) {
                        mechanic.sendMessage(MM.deserialize("<yellow>Acceleration is already maxed out."));
                        return false;
                    }
                }
                case FUEL_TANK -> {
                    if (tpl.isHumanPowered()) {
                        mechanic.sendMessage(MM.deserialize("<red>Bicycles do not have a fuel tank or battery."));
                        return false;
                    }
                    if (ov.getFuelTankBonus() >= s.maxFuelTankBonusLiters() - 0.001) {
                        mechanic.sendMessage(MM.deserialize("<yellow>Fuel / Battery Tank is already maxed out."));
                        return false;
                    }
                }
                case HANDLING -> {
                    if (ov.getTurningBonus() >= s.maxTurningRadiusBonus() - 0.001) {
                        mechanic.sendMessage(MM.deserialize("<yellow>Handling is already maxed out."));
                        return false;
                    }
                }
                default -> {
                    return false;
                }
            }
        }

        List<ResourceRequirement> recipe = getRecipe(type);
        List<String> missing = new ArrayList<>();
        for (ResourceRequirement req : recipe) {
            int have = itemManager.countItemSpec(mechanic, req.spec());
            if (have < req.amount()) {
                missing.add((req.amount() - have) + "x " + req.displayName());
            }
        }
        if (!missing.isEmpty()) {
            mechanic.sendMessage(MM.deserialize("<red>Missing upgrade materials: <gold>" + String.join(", ", missing)));
            return false;
        }

        // Consume materials
        for (ResourceRequirement req : recipe) {
            itemManager.consumeItemSpec(mechanic, req.spec(), req.amount());
        }

        // Apply upgrade
        switch (type) {
            case SPEED -> ov.setSpeedBonus(Math.min(s.maxSpeedUpgradeBonusKmh(), ov.getSpeedBonus() + s.maxSpeedUpgradeStepKmh()));
            case ACCELERATION -> ov.setAccelerationBonus(Math.min(s.maxAccelerationBonus(), ov.getAccelerationBonus() + s.accelerationUpgradeStep()));
            case FUEL_TANK -> ov.setFuelTankBonus(Math.min(s.maxFuelTankBonusLiters(), ov.getFuelTankBonus() + s.fuelTankUpgradeStepLiters()));
            case HANDLING -> ov.setTurningBonus(Math.min(s.maxTurningRadiusBonus(), ov.getTurningBonus() + s.turningUpgradeStep()));
            case ARMOR_TIER_1, ARMOR_TIER_2, ARMOR_TIER_3 -> ov.setArmorTier(type.armorTier());
        }

        vehicleManager.saveOwnedVehicle(ov);
        if (auditLog != null) {
            auditLog.log(mechanic, "UPGRADE_" + type.name(), ov,
                    "armor=" + ov.getArmorTier() + " spdBonus=" + ov.getSpeedBonus());
        }
        mechanic.playSound(target.getLocation(), Sound.BLOCK_SMITHING_TABLE_USE, 0.9f, 1.15f);
        mechanic.sendMessage(MM.deserialize("<green>Installed <white>" + type.label + "</white> on <gold>" + ov.getLicensePlate() + "</gold>."));
        notifyOwnerIfDifferent(mechanic, ov, "<aqua>Mechanic <white>" + mechanic.getName() + "</white> installed <white>" + type.label + "</white> on your vehicle <gold>" + ov.getLicensePlate() + "</gold>.");
        return true;
    }

    /** Strips bulletproof armor back to stock (Tier 0) with no resource refund. */
    public boolean stripArmor(Player mechanic, ActiveVehicle target) {
        if (mechanic == null || target == null) return false;
        if (!CityPermissions.isMechanic(mechanic)) {
            mechanic.sendMessage(MM.deserialize("<red>Only Mechanics can strip bulletproof armor."));
            return false;
        }
        OwnedVehicle ov = target.getOwnedVehicle();
        Garage garage = vehicleManager.getGarage(ov.getGarageName()).orElse(null);
        if (ov.isLocked() && !CityPermissions.hasVehicleAccess(mechanic, ov, garage, GaragePermission.UPGRADE)) {
            mechanic.sendMessage(MM.deserialize("<red>Unlock the vehicle before modifying its armor."));
            return false;
        }
        if (ov.getArmorTier() <= 0) {
            mechanic.sendMessage(MM.deserialize("<yellow>This vehicle has no bulletproof armor installed."));
            return false;
        }
        int prevTier = ov.getArmorTier();
        ov.setArmorTier(0);
        vehicleManager.saveOwnedVehicle(ov);
        if (auditLog != null) {
            auditLog.log(mechanic, "STRIP_ARMOR", ov, "fromTier=" + prevTier);
        }
        mechanic.playSound(target.getLocation(), Sound.BLOCK_GRINDSTONE_USE, 0.9f, 0.95f);
        mechanic.sendMessage(MM.deserialize("<yellow>Stripped <white>" + OwnedVehicle.getArmorTierLabel(prevTier) + "</white> from <gold>" + ov.getLicensePlate() + "</gold> (no refund)."));
        notifyOwnerIfDifferent(mechanic, ov, "<yellow>Mechanic <white>" + mechanic.getName() + "</white> stripped the armor off your vehicle <gold>" + ov.getLicensePlate() + "</gold>.");
        return true;
    }

    private void notifyOwnerIfDifferent(Player mechanic, OwnedVehicle ov, String miniMsg) {
        if (ov.getOwnerUuid() == null || ov.getOwnerUuid().equals(mechanic.getUniqueId())) return;
        Player owner = Bukkit.getServer() != null ? Bukkit.getPlayer(ov.getOwnerUuid()) : null;
        if (owner != null && owner.isOnline()) {
            owner.sendMessage(MM.deserialize(miniMsg));
        }
    }

    public static String formatSpecName(String spec) {
        if (spec == null || spec.isBlank()) return "Unknown";
        String clean = spec.trim();
        boolean isMt = clean.toLowerCase(Locale.ROOT).startsWith("minetorio:");
        boolean isNexo = clean.toLowerCase(Locale.ROOT).startsWith("nexo:");
        if (isMt) {
            clean = clean.substring("minetorio:".length());
            if (clean.toLowerCase(Locale.ROOT).startsWith("mt_")) {
                clean = clean.substring(3);
            }
        } else if (isNexo) {
            clean = clean.substring("nexo:".length());
        }
        String[] parts = clean.toLowerCase(Locale.ROOT).split("[_\\s]+");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1));
        }
        return sb.toString();
    }
}
