package com.cityvehicles.permission;

import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Locale;

/**
 * Brand-new LuckPerms-friendly permission checks for CityVehicles ({@code cityvehicles.*}).
 *
 * <p>Per-vehicle nodes follow {@code cityvehicles.<action>.<template_id>} (always lowercase):
 * <ul>
 *   <li>{@code cityvehicles.buy.<id>} / {@code cityvehicles.buy.*}</li>
 *   <li>{@code cityvehicles.spawn.<id>} / {@code cityvehicles.spawn.*}</li>
 *   <li>{@code cityvehicles.ride.<id>} / {@code cityvehicles.ride.*}</li>
 *   <li>{@code cityvehicles.tune.<id>} / {@code cityvehicles.tune.*}</li>
 * </ul>
 * Explicit per-vehicle nodes in LuckPerms (whether {@code true} or {@code false}) always take precedence over
 * the {@code .*} wildcard, supporting both allow-list and block-list server setups.
 */
public final class CityPermissions {

    public static final String ADMIN = "cityvehicles.admin";
    public static final String POLICE = "cityvehicles.police";
    public static final String USE = "cityvehicles.use";
    public static final String DEALERSHIP = "cityvehicles.dealership";
    public static final String GARAGE = "cityvehicles.garage";
    public static final String GARAGE_SHARE = "cityvehicles.garage.share";
    public static final String FUEL = "cityvehicles.fuel";
    public static final String PAINT = "cityvehicles.paint";
    public static final String TOW = "cityvehicles.tow";

    private CityPermissions() {}

    public static boolean isAdmin(CommandSender sender) {
        return sender != null && sender.hasPermission(ADMIN);
    }

    public static boolean isPolice(CommandSender sender) {
        return sender != null && (sender.hasPermission(POLICE) || sender.hasPermission(ADMIN));
    }

    /**
     * Resolves the maximum number of active non-showroom vehicles a player may have spawned at once.
     * Admins are unlimited ({@link Integer#MAX_VALUE}); otherwise scans {@code cityvehicles.active.<n>}
     * effective permissions for the highest positive integer {@code n}, falling back to {@code defaultLimit}.
     */
    public static int resolveActiveVehicleLimit(Player player, int defaultLimit) {
        int fallback = Math.max(1, defaultLimit);
        if (player == null) return fallback;
        if (isAdmin(player)) return Integer.MAX_VALUE;
        int best = -1;
        String prefix = "cityvehicles.active.";
        var perms = player.getEffectivePermissions();
        if (perms != null) {
            for (var info : perms) {
                if (info == null || !info.getValue()) continue;
                String perm = info.getPermission();
                if (perm == null) continue;
                String lower = perm.toLowerCase(Locale.ROOT);
                if (!lower.startsWith(prefix)) continue;
                try {
                    int n = Integer.parseInt(lower.substring(prefix.length()).trim());
                    if (n > best) {
                        best = n;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return best > 0 ? best : fallback;
    }

    public static boolean canBuyVehicle(Player player, VehicleTemplate template) {
        return checkVehicleNode(player, "buy", template);
    }

    public static boolean canSpawnVehicle(Player player, VehicleTemplate template) {
        return checkVehicleNode(player, "spawn", template);
    }

    public static boolean canDriveVehicle(Player player, VehicleTemplate template) {
        return checkVehicleNode(player, "ride", template);
    }

    public static boolean canEnterSeat(Player player, VehicleTemplate template, boolean isDriverSeat) {
        if (isDriverSeat) {
            return canDriveVehicle(player, template);
        }
        if (template.sitWithoutRidePermission()) {
            return true;
        }
        return canDriveVehicle(player, template);
    }

    public static boolean canTuneModel(Player player, VehicleTemplate template) {
        return checkVehicleNode(player, "tune", template);
    }

    public static boolean canUseVipFx(Player player, String fxId) {
        if (player == null) return false;
        if (isAdmin(player)) return true;
        if (fxId == null || fxId.isBlank() || "none".equalsIgnoreCase(fxId)) return true;
        String specific = "cityvehicles.vipfx." + sanitizeId(fxId);
        if (player.isPermissionSet(specific)) {
            return player.hasPermission(specific);
        }
        return player.hasPermission("cityvehicles.vipfx.*");
    }

    public static boolean hasVehicleAccess(Player player, OwnedVehicle vehicle, Garage garage, GaragePermission perm) {
        if (player == null || vehicle == null) return false;
        if (isAdmin(player)) return true;
        if (player.getUniqueId().equals(vehicle.getOwnerUuid())) return true;
        return garage != null && garage.hasPermission(player.getUniqueId(), perm);
    }

    public static String nodeFor(String action, String templateId) {
        return "cityvehicles." + action.toLowerCase(Locale.ROOT) + "." + sanitizeId(templateId);
    }

    public static String roleNodeFor(String action, String roleGroup) {
        return "cityvehicles." + action.toLowerCase(Locale.ROOT) + "." + sanitizeId(roleGroup);
    }

    private static boolean checkVehicleNode(Player player, String action, VehicleTemplate template) {
        if (player == null || template == null) return false;
        if (isAdmin(player)) return true;
        String specific = nodeFor(action, template.id());
        if (player.isPermissionSet(specific)) {
            return player.hasPermission(specific);
        }
        String roleGroup = template.requiredRoleGroup();
        if (roleGroup != null && !roleGroup.isBlank()) {
            String roleNode = roleNodeFor(action, roleGroup);
            return player.hasPermission(roleNode);
        }
        String wildcard = "cityvehicles." + action.toLowerCase(Locale.ROOT) + ".*";
        return player.hasPermission(wildcard);
    }

    private static String sanitizeId(String id) {
        return id == null ? "unknown" : id.trim().toLowerCase(Locale.ROOT);
    }
}
