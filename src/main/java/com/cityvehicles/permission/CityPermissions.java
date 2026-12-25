package com.cityvehicles.permission;

import com.cityvehicles.integration.CityCorpBridge;
import com.cityvehicles.integration.CityMarriageBridge;
import com.cityvehicles.integration.CityPoliceBridge;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleTemplate;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Locale;

/**
 * LuckPerms-friendly permission checks for CityVehicles ({@code cityvehicles.*}) with optional
 * soft-hook integration to {@code CityPolice}, {@code CityCorp} (corporate fleet garages prefixed
 * {@code corp:<name>}), and {@code MarriagePaper}.
 *
 * <p>Runtime bridges and policy flags live in one immutable {@link PermissionContext} snapshot so
 * concurrent updates are atomic and tests can isolate state cleanly via {@link #resetDefaults()}.
 *
 * <p>Per-vehicle precedence (highest to lowest):
 * <ol>
 *   <li>{@code cityvehicles.admin}</li>
 *   <li>Explicit {@code cityvehicles.<action>.<template_id>} (true or false)</li>
 *   <li>Role group {@code cityvehicles.<action>.<roleGroup>} (or {@link #isPolice} for {@code police})</li>
 *   <li>Explicit category node (e.g. {@code cityvehicles.ride.aircraft}, {@code cityvehicles.ride.boat})</li>
 *   <li>Wildcard {@code cityvehicles.<action>.*}</li>
 * </ol>
 */
public final class CityPermissions {

    public static final String ADMIN = "cityvehicles.admin";
    public static final String POLICE = "cityvehicles.police";
    public static final String POLICE_IMPOUND = "cityvehicles.police.impound";
    public static final String POLICE_RELEASE = "cityvehicles.police.release";
    public static final String POLICE_CLAMP = "cityvehicles.police.clamp";
    public static final String POLICE_PLATE = "cityvehicles.police.plate";
    public static final String POLICE_TICKET = "cityvehicles.police.ticket";
    public static final String POLICE_RADAR = "cityvehicles.police.radar";

    public static final String USE = "cityvehicles.use";
    public static final String DEALERSHIP = "cityvehicles.dealership";
    public static final String GARAGE = "cityvehicles.garage";
    public static final String GARAGE_SHARE = "cityvehicles.garage.share";
    public static final String PAINT = "cityvehicles.paint";
    public static final String ARTIST = "cityvehicles.artist";
    public static final String TRANSFER = "cityvehicles.transfer";
    public static final String SHOWROOM = "cityvehicles.showroom";
    public static final String PUMP_MANAGE = "cityvehicles.pump.manage";
    public static final String CHARGER_MANAGE = "cityvehicles.charger.manage";
    public static final String BAY = "cityvehicles.bay";
    public static final String PLATE_LOOKUP = "cityvehicles.plate.lookup";
    public static final String PLATE_CUSTOM = "cityvehicles.plate.custom";

    public static final String TOW = "cityvehicles.tow";
    public static final String TOW_FLATBED = "cityvehicles.tow.flatbed";
    public static final String TOW_IMPOUND_DROPOFF = "cityvehicles.tow.impound_dropoff";

    public static final String MECHANIC = "cityvehicles.mechanic";

    /** Immutable snapshot of all external bridge hooks and ownership policy toggles. */
    public record PermissionContext(
            CityPoliceBridge policeBridge,
            CityCorpBridge corpBridge,
            CityMarriageBridge marriageBridge,
            boolean requirePoliceOnDuty,
            boolean shareWithSpouse,
            VehicleAccessPolicy accessPolicy,
            boolean keysGrantDriving
    ) {
        public static final PermissionContext EMPTY =
                new PermissionContext(null, null, null, false, false, null, false);
    }

    private static volatile PermissionContext context = PermissionContext.EMPTY;

    private CityPermissions() {}

    public static PermissionContext getContext() {
        return context;
    }

    public static synchronized void setContext(PermissionContext newContext) {
        context = newContext != null ? newContext : PermissionContext.EMPTY;
    }

    public static synchronized void resetDefaults() {
        context = PermissionContext.EMPTY;
    }

    public static synchronized void configureBridges(CityPoliceBridge police, CityCorpBridge corp, boolean requireOnDuty) {
        PermissionContext c = context;
        context = new PermissionContext(
                police, corp, c.marriageBridge(), requireOnDuty, c.shareWithSpouse(), c.accessPolicy(), c.keysGrantDriving());
    }

    public static synchronized void configureMarriageBridge(CityMarriageBridge bridge, boolean enabled) {
        PermissionContext c = context;
        context = new PermissionContext(
                c.policeBridge(), c.corpBridge(), bridge, c.requirePoliceOnDuty(), enabled, c.accessPolicy(), c.keysGrantDriving());
    }

    public static boolean isShareWithSpouse() {
        return context.shareWithSpouse();
    }

    public static boolean isSpouseOfOwner(Player player, OwnedVehicle vehicle) {
        PermissionContext c = context;
        if (!c.shareWithSpouse() || c.marriageBridge() == null || player == null || vehicle == null || vehicle.getOwnerUuid() == null) {
            return false;
        }
        return c.marriageBridge().areSpouses(player.getUniqueId(), vehicle.getOwnerUuid());
    }

    public static synchronized void setAccessPolicy(VehicleAccessPolicy policy) {
        PermissionContext c = context;
        context = new PermissionContext(
                c.policeBridge(), c.corpBridge(), c.marriageBridge(), c.requirePoliceOnDuty(), c.shareWithSpouse(), policy, c.keysGrantDriving());
    }

    public static VehicleAccessPolicy getAccessPolicy() {
        return context.accessPolicy();
    }

    public static synchronized void setKeysGrantDriving(boolean enabled) {
        PermissionContext c = context;
        context = new PermissionContext(
                c.policeBridge(), c.corpBridge(), c.marriageBridge(), c.requirePoliceOnDuty(), c.shareWithSpouse(), c.accessPolicy(), enabled);
    }

    public static boolean isKeysGrantDriving() {
        return context.keysGrantDriving();
    }

    public static boolean isTitleLocked(OwnedVehicle vehicle) {
        VehicleAccessPolicy p = context.accessPolicy();
        return p != null && p.isTitleLocked(vehicle);
    }

    public static String describeTitleLock(OwnedVehicle vehicle) {
        VehicleAccessPolicy p = context.accessPolicy();
        return p != null ? p.describeLock(vehicle) : "Vehicle is locked by a rental.";
    }

    public static CityPoliceBridge getPoliceBridge() {
        return context.policeBridge();
    }

    public static CityCorpBridge getCorpBridge() {
        return context.corpBridge();
    }

    public static boolean isAdmin(CommandSender sender) {
        return sender != null && sender.hasPermission(ADMIN);
    }

    public static boolean canTransfer(CommandSender sender) {
        return sender != null && (sender.hasPermission(ADMIN) || sender.hasPermission(TRANSFER));
    }

    public static boolean canListShowroom(CommandSender sender) {
        return sender != null && (sender.hasPermission(ADMIN) || sender.hasPermission(SHOWROOM));
    }

    public static boolean canManagePump(CommandSender sender) {
        return sender != null && (sender.hasPermission(ADMIN) || sender.hasPermission(PUMP_MANAGE));
    }

    public static boolean canManageCharger(CommandSender sender) {
        return sender != null && (sender.hasPermission(ADMIN) || sender.hasPermission(CHARGER_MANAGE));
    }

    public static boolean canUseBay(CommandSender sender) {
        return sender != null && (sender.hasPermission(ADMIN) || sender.hasPermission(BAY));
    }

    public static boolean canLookupPlate(CommandSender sender) {
        return sender != null && (hasPoliceAction(sender, POLICE_PLATE) || sender.hasPermission(PLATE_LOOKUP));
    }

    public static boolean isPolice(CommandSender sender) {
        if (sender == null) return false;
        if (sender.hasPermission(ADMIN)) return true;
        PermissionContext c = context;
        if (sender.hasPermission(POLICE)) {
            if (c.requirePoliceOnDuty() && sender instanceof Player p && c.policeBridge() != null
                    && c.policeBridge().isAvailable() && c.policeBridge().isPolice(p)) {
                return c.policeBridge().isOnDuty(p.getUniqueId());
            }
            return true;
        }
        if (sender instanceof Player p && c.policeBridge() != null) {
            return c.policeBridge().isAuthorizedOfficer(p, c.requirePoliceOnDuty());
        }
        return false;
    }

    public static boolean hasPoliceAction(CommandSender sender, String subNode) {
        if (sender == null) return false;
        if (sender.hasPermission(ADMIN)) return true;
        PermissionContext c = context;
        if (subNode != null && sender.isPermissionSet(subNode)) {
            if (!sender.hasPermission(subNode)) return false;
            if (c.requirePoliceOnDuty() && sender instanceof Player p && c.policeBridge() != null
                    && c.policeBridge().isAvailable() && c.policeBridge().isPolice(p)) {
                return c.policeBridge().isOnDuty(p.getUniqueId());
            }
            return true;
        }
        return isPolice(sender);
    }

    public static boolean isMechanic(CommandSender sender) {
        return sender != null && (sender.hasPermission(ADMIN) || sender.hasPermission(MECHANIC));
    }

    public static boolean isTowAuthorized(CommandSender sender, String subNode) {
        if (sender == null) return false;
        if (sender.hasPermission(ADMIN)) return true;
        if (subNode != null && sender.isPermissionSet(subNode)) {
            return sender.hasPermission(subNode);
        }
        return sender.hasPermission(TOW);
    }

    /**
     * Resolves the highest positive integer suffix for a numeric permission prefix (e.g. {@code cityvehicles.active.}).
     */
    public static int resolveNumericLimit(Player player, String prefix, int defaultLimit) {
        int fallback = Math.max(1, defaultLimit);
        if (player == null) return fallback;
        if (isAdmin(player)) return Integer.MAX_VALUE;
        int best = -1;
        String lowerPrefix = prefix.toLowerCase(Locale.ROOT);
        var perms = player.getEffectivePermissions();
        if (perms != null) {
            for (var info : perms) {
                if (info == null || !info.getValue()) continue;
                String perm = info.getPermission();
                if (perm == null) continue;
                String lower = perm.toLowerCase(Locale.ROOT);
                if (!lower.startsWith(lowerPrefix)) continue;
                try {
                    int n = Integer.parseInt(lower.substring(lowerPrefix.length()).trim());
                    if (n > best) {
                        best = n;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return best > 0 ? best : fallback;
    }

    public static int resolveActiveVehicleLimit(Player player, int defaultLimit) {
        return resolveNumericLimit(player, "cityvehicles.active.", defaultLimit);
    }

    public static int resolveGarageVehicleLimit(Player player, int defaultLimit) {
        return resolveNumericLimit(player, "cityvehicles.garage.limit.", defaultLimit);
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

    /**
     * Strict per-vehicle ownership check: only the owner, explicitly shared drivers, spouses
     * (when enabled), garage members with {@link GaragePermission#RIDE}, members of a
     * {@code corp:<name>} corporate fleet garage, active rental overrides, or admins may drive.
     */
    public static boolean canDriveOwnedVehicle(Player player, OwnedVehicle vehicle, Garage garage) {
        if (player == null || vehicle == null) return false;
        if (isAdmin(player)) return true;
        VehicleAccessPolicy policy = context.accessPolicy();
        if (policy != null) {
            Boolean override = policy.overrideDrive(player, vehicle);
            if (override != null) return override;
        }
        if (player.getUniqueId().equals(vehicle.getOwnerUuid())) return true;
        if (vehicle.isSharedDriver(player.getUniqueId())) return true;
        if (isSpouseOfOwner(player, vehicle)) return true;
        if (garage != null && garage.hasPermission(player.getUniqueId(), GaragePermission.RIDE)) return true;
        return isCorporateGarageMember(player, vehicle.getGarageName());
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

    /** Only players with {@code cityvehicles.artist}, {@code cityvehicles.paint}, or {@code cityvehicles.admin} can repaint vehicles. */
    public static boolean canPaintVehicle(CommandSender sender) {
        return sender != null && (sender.hasPermission(ADMIN) || sender.hasPermission(ARTIST) || sender.hasPermission(PAINT));
    }

    /** Returns the individual Minetorio wrap research permission node for a wrap ID. */
    public static String wrapResearchNode(String fxId) {
        return "cityvehicles.wrap.research." + sanitizeId(fxId);
    }

    public static boolean canUseVipFx(Player player, String fxId) {
        if (player == null) return false;
        if (isAdmin(player)) return true;
        if (fxId == null || fxId.isBlank() || "none".equalsIgnoreCase(fxId)) return true;
        String clean = sanitizeId(fxId);
        String research = wrapResearchNode(clean);
        if (player.isPermissionSet(research)) {
            return player.hasPermission(research);
        }
        String specific = "cityvehicles.vipfx." + clean;
        if (player.isPermissionSet(specific)) {
            return player.hasPermission(specific);
        }
        return player.hasPermission("cityvehicles.vipfx.*");
    }

    public static boolean hasVehicleAccess(Player player, OwnedVehicle vehicle, Garage garage, GaragePermission perm) {
        if (player == null || vehicle == null) return false;
        if (isAdmin(player)) return true;
        VehicleAccessPolicy policy = context.accessPolicy();
        if (policy != null) {
            Boolean override = policy.overrideAccess(player, vehicle, perm);
            if (override != null) return override;
        }
        if (player.getUniqueId().equals(vehicle.getOwnerUuid())) return true;
        if ((vehicle.isSharedDriver(player.getUniqueId()) || isSpouseOfOwner(player, vehicle))
                && (perm == GaragePermission.RIDE || perm == GaragePermission.LOCK || perm == GaragePermission.SPAWN)) {
            return true;
        }
        if (garage != null && garage.hasPermission(player.getUniqueId(), perm)) return true;
        if ((perm == GaragePermission.RIDE || perm == GaragePermission.LOCK || perm == GaragePermission.SPAWN)
                && isCorporateGarageMember(player, vehicle.getGarageName())) {
            return true;
        }
        return false;
    }

    public static boolean isCorporateGarageMember(Player player, String garageName) {
        if (player == null || garageName == null) return false;
        String trimmed = garageName.trim();
        if (!trimmed.toLowerCase(Locale.ROOT).startsWith("corp:")) return false;
        String corpName = trimmed.substring(5).trim();
        CityCorpBridge bridge = context.corpBridge();
        if (corpName.isEmpty() || bridge == null) return false;
        return bridge.isCorpMember(player.getUniqueId(), corpName);
    }

    public static String nodeFor(String action, String templateId) {
        return "cityvehicles." + action.toLowerCase(Locale.ROOT) + "." + sanitizeId(templateId);
    }

    public static String roleNodeFor(String action, String roleGroup) {
        return "cityvehicles." + action.toLowerCase(Locale.ROOT) + "." + sanitizeId(roleGroup);
    }

    public static String categoryGroupNodeFor(String action, VehicleCategory category) {
        if (category == null) return null;
        String group = switch (category) {
            case PLANE, HELICOPTER -> "aircraft";
            case BOAT, SUBMARINE, HOVERCRAFT -> "boat";
            case BIKE -> "bike";
            case CAR -> "car";
            default -> category.name().toLowerCase(Locale.ROOT);
        };
        return "cityvehicles." + action.toLowerCase(Locale.ROOT) + "." + group;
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
            if ("police".equalsIgnoreCase(roleGroup) && isPolice(player)) {
                return true;
            }
            String roleNode = roleNodeFor(action, roleGroup);
            return player.hasPermission(roleNode);
        }
        String exactCategory = "cityvehicles." + action.toLowerCase(Locale.ROOT) + "." + template.category().name().toLowerCase(Locale.ROOT);
        if (player.isPermissionSet(exactCategory)) {
            return player.hasPermission(exactCategory);
        }
        String groupCategory = categoryGroupNodeFor(action, template.category());
        if (groupCategory != null && !groupCategory.equals(exactCategory) && player.isPermissionSet(groupCategory)) {
            return player.hasPermission(groupCategory);
        }
        String wildcard = "cityvehicles." + action.toLowerCase(Locale.ROOT) + ".*";
        return player.hasPermission(wildcard);
    }

    private static String sanitizeId(String id) {
        return id == null ? "unknown" : id.trim().toLowerCase(Locale.ROOT);
    }
}
