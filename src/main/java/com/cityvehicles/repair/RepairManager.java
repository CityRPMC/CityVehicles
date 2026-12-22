package com.cityvehicles.repair;

import com.cityvehicles.audit.AuditLog;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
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
 * mechanic speed/restoration bonuses, hood-open engine requirement, and Minetorio Spare Parts support.
 */
public class RepairManager {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    public enum RepairTarget {
        ALL("Full Vehicle", 100, 100.0, false),
        ENGINE("Engine", 100, 50.0, true),
        BODY("Body Panels", 80, 45.0, false),
        TIRES("Tires", 60, 100.0, false),
        BATTERY("Battery", 60, 100.0, false),
        MINETORIO_SPARE("Spare Parts", 100, 35.0, false);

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
        int elapsedTicks;

        RepairSession(UUID playerUuid, UUID vehicleUuid, RepairTarget target, int totalTicks, boolean isMechanic) {
            this.playerUuid = playerUuid;
            this.vehicleUuid = vehicleUuid;
            this.target = target;
            this.totalTicks = Math.max(10, totalTicks);
            this.isMechanic = isMechanic;
        }
    }

    private final VehicleManager vehicleManager;
    private final VehicleItemManager itemManager;
    private final AuditLog auditLog;
    private final Supplier<FileConfiguration> configSupplier;
    private final Map<UUID, RepairSession> sessions = new ConcurrentHashMap<>();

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

    public boolean isRepairing(UUID playerUuid) {
        return playerUuid != null && sessions.containsKey(playerUuid);
    }

    public boolean startRepair(Player player, ActiveVehicle vehicle, Garage garage, RepairTarget target) {
        if (player == null || vehicle == null || target == null) return false;
        OwnedVehicle owned = vehicle.getOwnedVehicle();

        if (owned.isLocked() && !CityPermissions.hasVehicleAccess(player, owned, garage, GaragePermission.REPAIR)) {
            player.sendMessage(MM.deserialize("<red>🔒 Unlock the vehicle before repairing it."));
            return true;
        }
        FileConfiguration cfg = configSupplier.get();
        if (target.requiresHoodOpen && cfg.getBoolean("repair.require-hood-open", true) && !vehicle.isHoodOpen()) {
            player.sendMessage(MM.deserialize("<yellow>🔧 Open the hood first (<white>Right-Click hood</white> or <white>/v hood</white>) to work on the engine."));
            return true;
        }
        if (!needsRepair(owned, target, vehicle.isWaterStalled(), vehicle.isEngineOnFire())) {
            player.sendMessage(MM.deserialize("<green>✔ " + target.label + " is already in 100% condition!"));
            return true;
        }
        if (sessions.containsKey(player.getUniqueId())) {
            player.sendActionBar(MM.deserialize("<yellow>Already repairing..."));
            return true;
        }

        boolean isMech = CityPermissions.isMechanic(player);
        double speedMult = isMech ? Math.max(1.0, cfg.getDouble("repair.mechanic-speed-multiplier", 2.0)) : 1.0;
        int durationTicks = Math.max(20, (int) Math.round(target.baseTicks / speedMult));
        sessions.put(player.getUniqueId(), new RepairSession(player.getUniqueId(), vehicle.getVehicleUuid(), target, durationTicks, isMech));
        player.playSound(vehicle.getLocation(), Sound.BLOCK_IRON_TRAPDOOR_OPEN, 0.7f, 1.2f);
        player.sendActionBar(MM.deserialize("<gold>🔧 Starting " + target.label + " repair" + (isMech ? " <aqua>(Mechanic Bonus)</aqua>" : "") + "..."));
        return true;
    }

    /** Ticked every 5 server ticks (0.25s). */
    public void tick5() {
        if (sessions.isEmpty()) return;
        for (RepairSession s : new ArrayList<>(sessions.values())) {
            Player player = Bukkit.getPlayer(s.playerUuid);
            ActiveVehicle vehicle = vehicleManager.getActiveVehicle(s.vehicleUuid).orElse(null);
            if (player == null || !player.isOnline() || vehicle == null || vehicle.getLocation().getWorld() != player.getWorld()
                    || player.getLocation().distanceSquared(vehicle.getLocation()) > 20.25) {
                sessions.remove(s.playerUuid);
                if (player != null && player.isOnline()) {
                    player.sendActionBar(MM.deserialize("<red>Repair cancelled (moved away)."));
                }
                continue;
            }
            ItemStack held = player.getInventory().getItemInMainHand();
            if (!matchesTargetItem(held, s.target)) {
                sessions.remove(s.playerUuid);
                player.sendActionBar(MM.deserialize("<red>Repair cancelled (item unequipped)."));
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
        double bonusMult = s.isMechanic ? Math.max(1.0, configSupplier.get().getDouble("repair.mechanic-bonus-multiplier", 1.25)) : 1.0;

        applyRepairAmount(owned, maxHp, s.target, s.target.baseRestorePct, bonusMult);
        if (s.target == RepairTarget.ALL || s.target == RepairTarget.ENGINE || s.target == RepairTarget.MINETORIO_SPARE) {
            vehicle.setWaterStalled(false);
            vehicle.setEngineOnFire(false);
        }
        held.setAmount(held.getAmount() - 1);
        vehicleManager.saveOwnedVehicle(owned);
        if (auditLog != null) {
            auditLog.log(player, "REPAIR_" + s.target.name(), owned,
                    String.format("eng=%.0f body=%.0f tires=%.0f bat=%.0f",
                            owned.getEngineHealth(), owned.getBodyHealth(), owned.getTireHealth(), owned.getBatteryHealth()));
        }
        player.playSound(vehicle.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.85f, 1.35f);
        player.sendMessage(MM.deserialize("<green>✔ " + s.target.label + " repair complete! <gray>" + formatDiagnostics(owned)));
    }

    /** Pure testable repair application helper. */
    public static void applyRepairAmount(OwnedVehicle ov, double maxHealth, RepairTarget target, double baseRestorePct, double bonusMultiplier) {
        double gain = baseRestorePct * Math.max(1.0, bonusMultiplier);
        switch (target) {
            case ALL -> ov.restoreAllComponents(maxHealth);
            case ENGINE -> {
                ov.setEngineHealth(ov.getEngineHealth() + gain);
                ov.syncOverallHealth(maxHealth);
            }
            case BODY -> {
                ov.setBodyHealth(ov.getBodyHealth() + gain);
                ov.syncOverallHealth(maxHealth);
            }
            case TIRES -> {
                ov.setTireHealth(ov.getTireHealth() + gain);
                ov.syncOverallHealth(maxHealth);
            }
            case BATTERY -> {
                ov.setBatteryHealth(ov.getBatteryHealth() + gain);
                ov.syncOverallHealth(maxHealth);
            }
            case MINETORIO_SPARE -> {
                ov.setEngineHealth(ov.getEngineHealth() + gain);
                ov.setBodyHealth(ov.getBodyHealth() + gain * 0.7);
                ov.syncOverallHealth(maxHealth);
            }
        }
    }

    private boolean matchesTargetItem(ItemStack held, RepairTarget target) {
        if (held == null || held.getType().isAir()) return false;
        if (target == RepairTarget.MINETORIO_SPARE) {
            return itemManager.isMinetorioSpareParts(held);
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

    private static boolean needsRepair(OwnedVehicle ov, RepairTarget target, boolean stalled, boolean onFire) {
        if (stalled || onFire) return true;
        return switch (target) {
            case ALL -> ov.getEngineHealth() < 99.9 || ov.getBodyHealth() < 99.9 || ov.getTireHealth() < 99.9 || ov.getBatteryHealth() < 99.9;
            case ENGINE -> ov.getEngineHealth() < 99.9;
            case BODY -> ov.getBodyHealth() < 99.9;
            case TIRES -> ov.getTireHealth() < 99.9;
            case BATTERY -> ov.getBatteryHealth() < 99.9;
            case MINETORIO_SPARE -> ov.getEngineHealth() < 99.9 || ov.getBodyHealth() < 99.9;
        };
    }

    public static String formatDiagnostics(OwnedVehicle ov) {
        return String.format("%sEngine %.0f%%</%s> | %sBody %.0f%%</%s> | %sTires %.0f%%</%s> | %sBattery %.0f%%</%s>",
                cTag(ov.getEngineHealth()), ov.getEngineHealth(), cName(ov.getEngineHealth()),
                cTag(ov.getBodyHealth()), ov.getBodyHealth(), cName(ov.getBodyHealth()),
                cTag(ov.getTireHealth()), ov.getTireHealth(), cName(ov.getTireHealth()),
                cTag(ov.getBatteryHealth()), ov.getBatteryHealth(), cName(ov.getBatteryHealth()));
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
