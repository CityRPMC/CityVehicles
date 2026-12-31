package com.cityvehicles.repair;

import com.cityvehicles.audit.AuditLog;
import com.cityvehicles.integration.CitySwagBridge;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.permission.CityPermissions;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Timed component repair channeling system with ActionBar progress bars, sound/particle feedback,
 * mechanic speed/material savings bonuses, hood-open engine requirement, and dynamic Minetorio
 * {@code Spare Parts} / {@code Advanced Spare Parts} repair costs.
 */
public class RepairManager {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    public record RepairPartsCost(int basicParts, int advancedParts) {
        public boolean isEmpty() {
            return basicParts <= 0 && advancedParts <= 0;
        }

        public String format() {
            if (basicParts <= 0 && advancedParts <= 0) return "None";
            if (basicParts > 0 && advancedParts > 0) {
                return basicParts + "x Spare Parts + " + advancedParts + "x Advanced Spare Parts";
            }
            return basicParts > 0 ? basicParts + "x Spare Parts" : advancedParts + "x Advanced Spare Parts";
        }
    }

    public enum RepairTarget {
        ALL("Full Vehicle", 100, 100.0, false),
        ENGINE("Engine", 100, 50.0, true),
        BODY("Body Panels", 80, 45.0, false),
        TIRES("Tires", 60, 100.0, false),
        BATTERY("Battery", 60, 100.0, false),
        MINETORIO_SPARE("Spare Parts", 100, 35.0, false),
        MINETORIO_ADVANCED_SPARE("Advanced Spare Parts", 100, 65.0, false),
        DYNAMIC_FULL("Dynamic Full Repair", 120, 100.0, false);

        public final String label;
        public final int baseTicks;
        public final double baseRestorePct;
        public final boolean requiresHoodOpen;

        RepairTarget(String label, int baseTicks, double baseRestorePct, boolean requiresHoodOpen) {
            this.label = label;
            this.baseTicks = baseTicks;
            this.baseRestorePct = baseRestorePct;
            this.requiresHoodOpen = requiresHoodOpen;
        }
    }

    private static final class RepairSession {
        final UUID playerUuid;
        final UUID vehicleUuid;
        final RepairTarget target;
        final int totalTicks;
        final boolean isMechanic;
        final boolean consumeDynamicParts;
        final RepairPartsCost partsCost;
        int elapsedTicks;

        RepairSession(UUID playerUuid, UUID vehicleUuid, RepairTarget target, int totalTicks,
                      boolean isMechanic, boolean consumeDynamicParts, RepairPartsCost partsCost) {
            this.playerUuid = playerUuid;
            this.vehicleUuid = vehicleUuid;
            this.target = target;
            this.totalTicks = Math.max(10, totalTicks);
            this.isMechanic = isMechanic;
            this.consumeDynamicParts = consumeDynamicParts;
            this.partsCost = partsCost;
        }
    }

    private final VehicleManager vehicleManager;
    private final VehicleItemManager itemManager;
    private final AuditLog auditLog;
    private final Supplier<FileConfiguration> configSupplier;
    private final Map<UUID, RepairSession> sessions = new ConcurrentHashMap<>();
    private MessageService messageService;

    public RepairManager(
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

    public void setMessageService(MessageService messageService) {
        this.messageService = messageService;
    }

    public boolean isRepairing(UUID playerUuid) {
        return playerUuid != null && sessions.containsKey(playerUuid);
    }

    /** Cancels an active repair channel when the player takes damage. */
    public void cancelRepairOnDamage(UUID playerUuid) {
        if (playerUuid == null) return;
        RepairSession removed = sessions.remove(playerUuid);
        if (removed != null) {
            Player player = Bukkit.getServer() != null ? Bukkit.getPlayer(playerUuid) : null;
            if (player != null && player.isOnline()) {
                MessageService.sendOrFallback(messageService, player, "repair-cancelled-damage",
                        Map.of(), "<red>Repair cancelled (took damage).");
            }
        }
    }

    /**
     * Computes dynamic Minetorio {@code Spare Parts} / {@code Advanced Spare Parts} requirements
     * scaled by vehicle price tier and missing subsystem health up to the repair cap (50% for
     * non-mechanics, 100% for mechanics). Mechanics use the same parts rate as non-mechanics.
     */
    public static double getRepairCapPct(boolean isMechanic, double nonMechanicCapPct) {
        return isMechanic ? 100.0 : Math.max(1.0, Math.min(100.0, nonMechanicCapPct));
    }

    public static RepairPartsCost computeRepairCost(OwnedVehicle ov, VehicleTemplate tpl, RepairTarget target, boolean isMechanic) {
        return computeRepairCost(ov, tpl, target, isMechanic, 50.0);
    }

    public static RepairPartsCost computeRepairCost(OwnedVehicle ov, VehicleTemplate tpl, RepairTarget target, boolean isMechanic, double nonMechanicCapPct) {
        double price = tpl != null ? tpl.buyPrice() : 25_000.0;
        double capPct = getRepairCapPct(isMechanic, nonMechanicCapPct);
        return computeRepairCost(price, ov.getEngineHealth(), ov.getBodyHealth(), ov.getTireHealth(), ov.getBatteryHealth(), target, capPct);
    }

    /** Pure testable overload for dynamic parts calculation (mechanics & non-mechanics pay identical parts). */
    public static RepairPartsCost computeRepairCost(
            double buyPrice,
            double engineHealth,
            double bodyHealth,
            double tireHealth,
            double batteryHealth,
            RepairTarget target,
            boolean isMechanic
    ) {
        return computeRepairCost(buyPrice, engineHealth, bodyHealth, tireHealth, batteryHealth, target, getRepairCapPct(isMechanic, 50.0));
    }

    public static RepairPartsCost computeRepairCost(
            double buyPrice,
            double engineHealth,
            double bodyHealth,
            double tireHealth,
            double batteryHealth,
            RepairTarget target,
            double capPct
    ) {
        double clampedCap = Math.max(1.0, Math.min(100.0, capPct));
        double missingEng = Math.max(0.0, clampedCap - engineHealth) / 100.0;
        double missingBody = Math.max(0.0, clampedCap - bodyHealth) / 100.0;
        double missingTires = Math.max(0.0, clampedCap - tireHealth) / 100.0;
        double missingBat = Math.max(0.0, clampedCap - batteryHealth) / 100.0;

        double severity = switch (target) {
            case ENGINE -> missingEng;
            case BODY -> missingBody;
            case TIRES -> missingTires;
            case BATTERY -> missingBat;
            case ALL, DYNAMIC_FULL -> (missingEng * 0.40 + missingBody * 0.30 + missingTires * 0.20 + missingBat * 0.10);
            case MINETORIO_SPARE -> Math.max(missingEng, missingBody) > 0.01 ? 0.20 : 0.0;
            case MINETORIO_ADVANCED_SPARE -> Math.max(missingEng, missingBody) > 0.01 ? 0.20 : 0.0;
        };
        if (severity <= 0.001) {
            return new RepairPartsCost(0, 0);
        }
        int baseBasic;
        int baseAdv;
        if (buyPrice < 30_000.0) {
            baseBasic = (int) Math.ceil(severity * 6.0);
            baseAdv = 0;
        } else if (buyPrice <= 120_000.0) {
            baseBasic = (int) Math.ceil(severity * 5.0);
            baseAdv = (int) Math.ceil(severity * 3.0);
        } else {
            baseBasic = (int) Math.ceil(severity * 4.0);
            baseAdv = (int) Math.ceil(severity * 6.0);
        }
        if (baseBasic == 0 && baseAdv == 0) {
            baseBasic = 1;
        }
        return new RepairPartsCost(baseBasic, baseAdv);
    }

    public boolean startRepair(Player player, ActiveVehicle vehicle, Garage garage, RepairTarget target) {
        return startRepairInternal(player, vehicle, garage, target, false);
    }

    /** Starts a dynamic Minetorio parts-consuming repair channel (used by {@code /v repair} and Mechanic Workshop). */
    public boolean startDynamicRepair(Player player, ActiveVehicle vehicle, Garage garage, RepairTarget target) {
        return startRepairInternal(player, vehicle, garage, target, true);
    }

    private boolean startRepairInternal(Player player, ActiveVehicle vehicle, Garage garage, RepairTarget target, boolean useDynamicParts) {
        if (player == null || vehicle == null || target == null) return false;
        OwnedVehicle owned = vehicle.getOwnedVehicle();

        if (owned.isLocked() && !CityPermissions.hasVehicleAccess(player, owned, garage, GaragePermission.REPAIR)) {
            player.sendMessage(MM.deserialize("<red>🔒 Unlock the vehicle before repairing it."));
            return true;
        }
        FileConfiguration cfg = configSupplier.get();
        if (target.requiresHoodOpen && cfg.getBoolean("repair.require-hood-open", true) && !vehicle.isHoodOpen()) {
            MessageService.sendOrFallback(messageService, player, "repair-hood-required",
                    Map.of(), "<yellow>🔧 Open the hood first (<white>Right-Click hood</white> or <white>/v hood</white>) to work on the engine.");
            return true;
        }
        boolean isMech = CityPermissions.isMechanic(player);
        double nonMechCap = cfg.getDouble("repair.non-mechanic-max-health-pct", 50.0);
        double capPct = getRepairCapPct(isMech, nonMechCap);
        if (!needsRepair(owned, target, vehicle.isWaterStalled(), vehicle.isEngineOnFire(), capPct)) {
            if (!isMech && needsRepair(owned, target, vehicle.isWaterStalled(), vehicle.isEngineOnFire(), 100.0)) {
                player.sendMessage(MM.deserialize(String.format(
                        "<yellow>Non-mechanics can only repair up to %.0f%%. Visit a Mechanic to repair to 100%%.", capPct)));
            } else {
                MessageService.sendOrFallback(messageService, player, "repair-already-full",
                        Map.of("part", target.label), "<green>✔ %part% is already in 100% condition!");
            }
            return true;
        }
        if (Math.abs(vehicle.getCurrentSpeedKmh()) > 2.0) {
            MessageService.sendOrFallback(messageService, player, "repair-cancelled-moving",
                    Map.of(), "<red>Bring the vehicle to a complete stop before repairing it.");
            return true;
        }
        if (sessions.containsKey(player.getUniqueId())) {
            player.sendActionBar(MM.deserialize("<yellow>Already repairing..."));
            return true;
        }

        RepairPartsCost cost = useDynamicParts
                ? computeRepairCost(owned, vehicle.getTemplate(), target, isMech, nonMechCap)
                : new RepairPartsCost(0, 0);
        if (useDynamicParts) {
            int haveBasic = VehicleItemManager.countMatchingItems(player, itemManager::isMinetorioSpareParts);
            int haveAdv = VehicleItemManager.countMatchingItems(player, itemManager::isMinetorioAdvancedSpareParts);
            if (haveBasic < cost.basicParts() || haveAdv < cost.advancedParts()) {
                MessageService.sendOrFallback(messageService, player, "repair-missing-parts",
                        Map.of("required", cost.format()),
                        "<red>🔧 Missing parts! Required: <gold>%required%</gold> <gray>(Craft via Minetorio)</gray>");
                return true;
            }
        }

        double speedMult = isMech ? Math.max(1.0, cfg.getDouble("repair.mechanic-speed-multiplier", 2.0)) : 1.0;
        double swagRepairBonus = CitySwagBridge.getVehicleRepairBonus(player.getUniqueId());
        if (swagRepairBonus > 0.0) {
            speedMult *= (1.0 + swagRepairBonus);
        }
        int durationTicks = Math.max(15, (int) Math.round(target.baseTicks / speedMult));
        sessions.put(player.getUniqueId(), new RepairSession(
                player.getUniqueId(), vehicle.getVehicleUuid(), target, durationTicks, isMech, useDynamicParts, cost));
        player.playSound(vehicle.getLocation(), Sound.BLOCK_IRON_TRAPDOOR_OPEN, 0.7f, 1.2f);
        MessageService.sendOrFallback(messageService, player, "repair-started",
                Map.of("part", target.label, "bonus", isMech ? " <aqua>(Mechanic Bonus)</aqua>" : ""),
                "<gold>🔧 Starting %part% repair%bonus%...");
        return true;
    }

    /** Ticked every 5 server ticks (0.25s). */
    public void tick5() {
        if (sessions.isEmpty()) return;
        FileConfiguration cfg = configSupplier.get();
        boolean requireHood = cfg.getBoolean("repair.require-hood-open", true);
        for (RepairSession s : new ArrayList<>(sessions.values())) {
            Player player = Bukkit.getPlayer(s.playerUuid);
            ActiveVehicle vehicle = vehicleManager.getActiveVehicle(s.vehicleUuid).orElse(null);
            if (player == null || !player.isOnline() || vehicle == null || vehicle.getLocation().getWorld() != player.getWorld()
                    || player.getLocation().distanceSquared(vehicle.getLocation()) > 20.25) {
                sessions.remove(s.playerUuid);
                if (player != null && player.isOnline()) {
                    MessageService.sendOrFallback(messageService, player, "repair-cancelled-distance",
                            Map.of(), "<red>Repair cancelled (moved away).");
                }
                continue;
            }
            if (Math.abs(vehicle.getCurrentSpeedKmh()) > 2.0) {
                sessions.remove(s.playerUuid);
                MessageService.sendOrFallback(messageService, player, "repair-cancelled-moving",
                        Map.of(), "<red>Repair cancelled (vehicle started moving).");
                continue;
            }
            if (s.target.requiresHoodOpen && requireHood && !vehicle.isHoodOpen()) {
                sessions.remove(s.playerUuid);
                MessageService.sendOrFallback(messageService, player, "repair-cancelled-hood",
                        Map.of(), "<red>Repair cancelled (hood was closed).");
                continue;
            }
            ItemStack held = player.getInventory().getItemInMainHand();
            if (s.consumeDynamicParts) {
                int haveBasic = VehicleItemManager.countMatchingItems(player, itemManager::isMinetorioSpareParts);
                int haveAdv = VehicleItemManager.countMatchingItems(player, itemManager::isMinetorioAdvancedSpareParts);
                if (haveBasic < s.partsCost.basicParts() || haveAdv < s.partsCost.advancedParts()) {
                    sessions.remove(s.playerUuid);
                    MessageService.sendOrFallback(messageService, player, "repair-missing-parts",
                            Map.of("required", s.partsCost.format()),
                            "<red>Repair cancelled — missing required parts (<gold>%required%</gold>).");
                    continue;
                }
            } else if (!matchesTargetItem(held, s.target)) {
                sessions.remove(s.playerUuid);
                MessageService.sendOrFallback(messageService, player, "repair-cancelled-item",
                        Map.of(), "<red>Repair cancelled (item unequipped).");
                continue;
            }

            s.elapsedTicks += 5;
            double ratio = Math.min(1.0, (double) s.elapsedTicks / s.totalTicks);
            player.sendActionBar(MM.deserialize("<gold>🔧 Repairing " + s.target.label + " " + buildBar(ratio) + " <white>" + (int) Math.round(ratio * 100) + "%"));
            if (s.elapsedTicks % 10 == 0) {
                vehicle.getLocation().getWorld().playSound(vehicle.getLocation(),
                        s.target == RepairTarget.BODY ? Sound.BLOCK_ANVIL_USE : Sound.BLOCK_PISTON_CONTRACT, 0.45f, 1.25f);
                vehicle.getLocation().getWorld().spawnParticle(
                        s.target == RepairTarget.BATTERY ? Particle.ELECTRIC_SPARK : Particle.CRIT,
                        vehicle.getLocation().add(0, 0.9, 0), 6, 0.45, 0.25, 0.45, 0.04);
            }

            if (s.elapsedTicks >= s.totalTicks) {
                sessions.remove(s.playerUuid);
                completeRepair(player, vehicle, held, s);
            }
        }
    }

    private void completeRepair(Player player, ActiveVehicle vehicle, ItemStack held, RepairSession s) {
        OwnedVehicle owned = vehicle.getOwnedVehicle();
        double maxHp = vehicle.getTemplate().stats().maxHealth();
        double nonMechCap = configSupplier.get().getDouble("repair.non-mechanic-max-health-pct", 50.0);
        double capPct = getRepairCapPct(s.isMechanic, nonMechCap);
        double bonusMult = s.isMechanic ? Math.max(1.0, configSupplier.get().getDouble("repair.mechanic-bonus-multiplier", 1.25)) : 1.0;

        if (s.consumeDynamicParts) {
            if (s.partsCost.basicParts() > 0) {
                VehicleItemManager.consumeMatchingItems(player, itemManager::isMinetorioSpareParts, s.partsCost.basicParts());
            }
            if (s.partsCost.advancedParts() > 0) {
                VehicleItemManager.consumeMatchingItems(player, itemManager::isMinetorioAdvancedSpareParts, s.partsCost.advancedParts());
            }
            applyRepairAmountCapped(owned, maxHp, s.target, 100.0, 1.0, capPct);
        } else {
            applyRepairAmountCapped(owned, maxHp, s.target, s.target.baseRestorePct, bonusMult, capPct);
            held.setAmount(held.getAmount() - 1);
        }

        if (s.target == RepairTarget.ALL || s.target == RepairTarget.DYNAMIC_FULL
                || s.target == RepairTarget.ENGINE || s.target == RepairTarget.MINETORIO_SPARE
                || s.target == RepairTarget.MINETORIO_ADVANCED_SPARE) {
            vehicle.setWaterStalled(false);
            vehicle.setEngineOnFire(false);
        }
        vehicleManager.saveOwnedVehicle(owned);
        if (auditLog != null) {
            auditLog.log(player, "REPAIR_" + s.target.name(), owned,
                    String.format("eng=%.0f body=%.0f tires=%.0f bat=%.0f parts=%s",
                            owned.getEngineHealth(), owned.getBodyHealth(), owned.getTireHealth(), owned.getBatteryHealth(),
                            s.consumeDynamicParts ? s.partsCost.format() : "kit"));
        }
        player.playSound(vehicle.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.85f, 1.35f);
        MessageService.sendOrFallback(messageService, player, "repair-complete",
                Map.of("part", s.target.label, "diag", formatDiagnostics(owned)),
                "<green>✔ %part% repair complete! <gray>%diag%");
    }

    /** Pure testable repair application helper (uncapped / 100% ceiling). */
    public static void applyRepairAmount(OwnedVehicle ov, double maxHealth, RepairTarget target, double baseRestorePct, double bonusMultiplier) {
        applyRepairAmountCapped(ov, maxHealth, target, baseRestorePct, bonusMultiplier, 100.0);
    }

    /** Pure testable repair application helper honoring a ceiling (e.g. 50% for non-mechanics, 100% for mechanics). */
    public static void applyRepairAmountCapped(
            OwnedVehicle ov,
            double maxHealth,
            RepairTarget target,
            double baseRestorePct,
            double bonusMultiplier,
            double capPct
    ) {
        double clampedCap = Math.max(1.0, Math.min(100.0, capPct));
        double gain = baseRestorePct * Math.max(1.0, bonusMultiplier);
        switch (target) {
            case ALL, DYNAMIC_FULL -> {
                if (clampedCap >= 99.9) {
                    ov.restoreAllComponents(maxHealth);
                } else {
                    ov.setEngineHealth(cappedAdd(ov.getEngineHealth(), gain, clampedCap));
                    ov.setBodyHealth(cappedAdd(ov.getBodyHealth(), gain, clampedCap));
                    ov.setTireHealth(cappedAdd(ov.getTireHealth(), gain, clampedCap));
                    ov.setBatteryHealth(cappedAdd(ov.getBatteryHealth(), gain, clampedCap));
                    ov.syncOverallHealth(maxHealth);
                }
            }
            case ENGINE -> {
                ov.setEngineHealth(cappedAdd(ov.getEngineHealth(), gain, clampedCap));
                ov.syncOverallHealth(maxHealth);
            }
            case BODY -> {
                ov.setBodyHealth(cappedAdd(ov.getBodyHealth(), gain, clampedCap));
                ov.syncOverallHealth(maxHealth);
            }
            case TIRES -> {
                ov.setTireHealth(cappedAdd(ov.getTireHealth(), gain, clampedCap));
                ov.syncOverallHealth(maxHealth);
            }
            case BATTERY -> {
                ov.setBatteryHealth(cappedAdd(ov.getBatteryHealth(), gain, clampedCap));
                ov.syncOverallHealth(maxHealth);
            }
            case MINETORIO_SPARE, MINETORIO_ADVANCED_SPARE -> {
                ov.setEngineHealth(cappedAdd(ov.getEngineHealth(), gain, clampedCap));
                ov.setBodyHealth(cappedAdd(ov.getBodyHealth(), gain * 0.7, clampedCap));
                ov.syncOverallHealth(maxHealth);
            }
        }
    }

    private static double cappedAdd(double current, double gain, double capPct) {
        double ceiling = Math.max(current, capPct);
        return Math.min(ceiling, Math.min(100.0, current + gain));
    }

    private boolean matchesTargetItem(ItemStack held, RepairTarget target) {
        if (held == null || held.getType().isAir()) return false;
        if (target == RepairTarget.MINETORIO_SPARE) {
            return itemManager.isMinetorioSpareParts(held);
        }
        if (target == RepairTarget.MINETORIO_ADVANCED_SPARE) {
            return itemManager.isMinetorioAdvancedSpareParts(held);
        }
        var kind = itemManager.getItemKind(held);
        return switch (target) {
            case ALL -> kind == VehicleItemManager.ItemKind.REPAIR_KIT;
            case ENGINE -> kind == VehicleItemManager.ItemKind.ENGINE_PART;
            case BODY -> kind == VehicleItemManager.ItemKind.BODY_PANEL;
            case TIRES -> kind == VehicleItemManager.ItemKind.TIRE_KIT;
            case BATTERY -> kind == VehicleItemManager.ItemKind.JUMP_STARTER;
            default -> false;
        };
    }

    private static boolean needsRepair(OwnedVehicle ov, RepairTarget target, boolean stalled, boolean onFire, double capPct) {
        if (stalled || onFire) return true;
        double threshold = Math.max(1.0, Math.min(100.0, capPct)) - 0.1;
        return switch (target) {
            case ALL, DYNAMIC_FULL -> ov.getEngineHealth() < threshold || ov.getBodyHealth() < threshold || ov.getTireHealth() < threshold || ov.getBatteryHealth() < threshold;
            case ENGINE -> ov.getEngineHealth() < threshold;
            case BODY -> ov.getBodyHealth() < threshold;
            case TIRES -> ov.getTireHealth() < threshold;
            case BATTERY -> ov.getBatteryHealth() < threshold;
            case MINETORIO_SPARE, MINETORIO_ADVANCED_SPARE -> ov.getEngineHealth() < threshold || ov.getBodyHealth() < threshold;
        };
    }

    public static String formatDiagnostics(OwnedVehicle ov) {
        String base = String.format("%sEngine %.0f%%</%s> | %sBody %.0f%%</%s> | %sTires %.0f%%</%s> | %sBattery %.0f%%</%s>",
                cTag(ov.getEngineHealth()), ov.getEngineHealth(), cName(ov.getEngineHealth()),
                cTag(ov.getBodyHealth()), ov.getBodyHealth(), cName(ov.getBodyHealth()),
                cTag(ov.getTireHealth()), ov.getTireHealth(), cName(ov.getTireHealth()),
                cTag(ov.getBatteryHealth()), ov.getBatteryHealth(), cName(ov.getBatteryHealth()));
        return ov.getArmorTier() > 0 ? base + " | <aqua>Armor " + OwnedVehicle.getArmorTierLabel(ov.getArmorTier()) + "</aqua>" : base;
    }

    private static String cName(double pct) {
        return pct >= 70.0 ? "green" : (pct >= 35.0 ? "yellow" : "red");
    }

    private static String cTag(double pct) {
        return "<" + cName(pct) + ">";
    }

    private static String buildBar(double ratio) {
        int filled = (int) Math.round(Math.max(0.0, Math.min(1.0, ratio)) * 10);
        return "<green>" + "█".repeat(filled) + "</green><dark_gray>" + "░".repeat(10 - filled) + "</dark_gray>";
    }
}
