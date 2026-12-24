package com.cityvehicles.command;

import com.cityvehicles.gui.GuiManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.permission.CityPermissions;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Modular handler for {@code /cvgarage} ({@code /garage}, {@code /cvg}, {@code /garages}),
 * split cleanly out of {@link CityCommands}.
 */
public final class GarageCommands {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    private final VehicleManager vehicleManager;
    private final GuiManager guiManager;
    private MessageService messageService;

    public GarageCommands(VehicleManager vehicleManager, GuiManager guiManager) {
        this.vehicleManager = vehicleManager;
        this.guiManager = guiManager;
    }

    public void setMessageService(MessageService messageService) {
        this.messageService = messageService;
    }

    public boolean handle(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Players only.");
            return true;
        }
        if (!player.hasPermission(CityPermissions.GARAGE) && !CityPermissions.isAdmin(player)) {
            player.sendMessage(MM.deserialize("<red>You do not have permission to use garages."));
            return true;
        }
        Garage personal = vehicleManager.getOrCreatePersonalGarage(player.getUniqueId());
        if (args.length == 0) {
            guiManager.openGarageMenu(player, personal);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "open" -> {
                if (args.length < 2) {
                    guiManager.openGarageMenu(player, personal);
                    return true;
                }
                Garage target = vehicleManager.getGarage(args[1]).orElse(null);
                if (target == null) {
                    player.sendMessage(MM.deserialize("<red>Garage '<name>' not found.", Placeholder.unparsed("name", args[1])));
                    return true;
                }
                if (!CityPermissions.isAdmin(player)
                        && !player.getUniqueId().equals(target.getOwnerUuid())
                        && !target.getMemberRoles().containsKey(player.getUniqueId())) {
                    player.sendMessage(MM.deserialize("<red>You are not a member of that garage."));
                    return true;
                }
                guiManager.openGarageMenu(player, target);
            }
            case "create" -> {
                if (!player.hasPermission(CityPermissions.GARAGE_SHARE) && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>You lack permission (<gray>" + CityPermissions.GARAGE_SHARE + "<red>) to create shared garages."));
                    return true;
                }
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /garage create <id> [displayName]"));
                    return true;
                }
                String rawId = args[1].replaceAll("[^a-zA-Z0-9_-]", "");
                if (rawId.length() < 2 || rawId.length() > 24) {
                    player.sendMessage(MM.deserialize("<red>Garage ID must be 2-24 alphanumeric characters."));
                    return true;
                }
                String disp = args.length > 2 ? String.join(" ", Arrays.copyOfRange(args, 2, args.length)) : rawId;
                var created = vehicleManager.createSharedGarage(rawId, disp, player.getUniqueId());
                if (created.isEmpty()) {
                    player.sendMessage(MM.deserialize("<red>A garage with ID '<id>' already exists.", Placeholder.unparsed("id", rawId)));
                    return true;
                }
                player.sendMessage(MM.deserialize("<green>✔ Created shared garage <gold><disp></gold> (<aqua><id></aqua>)!",
                        Placeholder.unparsed("disp", disp), Placeholder.unparsed("id", rawId)));
            }
            case "delete" -> {
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /garage delete <sharedGarageId>"));
                    return true;
                }
                Garage g = vehicleManager.getGarage(args[1]).orElse(null);
                if (g == null || g.isPersonal()) {
                    player.sendMessage(MM.deserialize("<red>Shared garage not found (personal garages cannot be deleted)."));
                    return true;
                }
                if (!player.getUniqueId().equals(g.getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>Only the garage owner can delete this garage."));
                    return true;
                }
                vehicleManager.deleteSharedGarage(g.getName());
                player.sendMessage(MM.deserialize("<yellow>Deleted shared garage <gold><name></gold>. Vehicles were returned to their owners.",
                        Placeholder.unparsed("name", g.getDisplayName())));
            }
            case "share", "invite" -> {
                if (!player.hasPermission(CityPermissions.GARAGE_SHARE) && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>You lack permission to share garages."));
                    return true;
                }
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /garage share <player> [member|manager] [garageId]"));
                    return true;
                }
                Player target = Bukkit.getPlayerExact(args[1]);
                if (target == null) {
                    player.sendMessage(MM.deserialize("<red>Player '<p>' is not online.", Placeholder.unparsed("p", args[1])));
                    return true;
                }
                String role = args.length >= 3 ? args[2].toLowerCase(Locale.ROOT) : "member";
                if (!"member".equals(role) && !"manager".equals(role) && !"default".equals(role)) {
                    player.sendMessage(MM.deserialize("<red>Valid roles: <yellow>default, member, manager</yellow>."));
                    return true;
                }
                Garage g = args.length >= 4 ? vehicleManager.getGarage(args[3]).orElse(null) : personal;
                if (g == null || (!g.hasPermission(player.getUniqueId(), GaragePermission.MANAGE_MEMBERS) && !CityPermissions.isAdmin(player))) {
                    player.sendMessage(MM.deserialize("<red>You do not have permission to manage members in that garage."));
                    return true;
                }
                g.getMemberRoles().put(target.getUniqueId(), role);
                vehicleManager.saveGarage(g);
                player.sendMessage(MM.deserialize("<green>✔ Added <gold><p></gold> to <aqua><g></aqua> with role <yellow><r></yellow>.",
                        Placeholder.unparsed("p", target.getName()),
                        Placeholder.unparsed("g", g.getDisplayName()),
                        Placeholder.unparsed("r", role)));
            }
            case "unshare", "kick", "remove" -> {
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /garage unshare <player> [garageId]"));
                    return true;
                }
                Garage g = args.length >= 3 ? vehicleManager.getGarage(args[2]).orElse(null) : personal;
                if (g == null || (!g.hasPermission(player.getUniqueId(), GaragePermission.MANAGE_MEMBERS) && !CityPermissions.isAdmin(player))) {
                    player.sendMessage(MM.deserialize("<red>You do not have permission to manage members in that garage."));
                    return true;
                }
                OfflinePlayer target = Bukkit.getOfflinePlayerIfCached(args[1]);
                if (target == null || target.getUniqueId().equals(g.getOwnerUuid())) {
                    player.sendMessage(MM.deserialize("<red>Cannot remove that player."));
                    return true;
                }
                g.getMemberRoles().remove(target.getUniqueId());
                vehicleManager.saveGarage(g);
                player.sendMessage(MM.deserialize("<yellow>Removed <gold><p></gold> from garage <aqua><g></aqua>.",
                        Placeholder.unparsed("p", args[1]), Placeholder.unparsed("g", g.getDisplayName())));
            }
            case "members" -> {
                Garage g = args.length >= 2 ? vehicleManager.getGarage(args[1]).orElse(null) : personal;
                if (g == null) {
                    player.sendMessage(MM.deserialize("<red>Garage not found."));
                    return true;
                }
                player.sendMessage(MM.deserialize("<aqua>👥 Members of <gold><g></gold>:", Placeholder.unparsed("g", g.getDisplayName())));
                for (Map.Entry<UUID, String> entry : g.getMemberRoles().entrySet()) {
                    OfflinePlayer op = Bukkit.getOfflinePlayer(entry.getKey());
                    String pName = op.getName() != null ? op.getName() : entry.getKey().toString().substring(0, 8);
                    player.sendMessage(MM.deserialize(" <gray>• <white><p></white> — <yellow><r></yellow>",
                            Placeholder.unparsed("p", pName), Placeholder.unparsed("r", entry.getValue())));
                }
            }
            case "rename" -> {
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /garage rename <newDisplayName>"));
                    return true;
                }
                String newDisp = String.join(" ", Arrays.copyOfRange(args, 1, args.length)).trim();
                personal.setDisplayName(newDisp);
                vehicleManager.saveGarage(personal);
                player.sendMessage(MM.deserialize("<green>✔ Renamed garage to <gold><g></gold>!", Placeholder.unparsed("g", newDisp)));
            }
            case "transfer" -> {
                if (args.length < 3) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /garage transfer <sharedGarageId> <onlinePlayer>"));
                    return true;
                }
                Garage g = vehicleManager.getGarage(args[1]).orElse(null);
                if (g == null || g.isPersonal()) {
                    player.sendMessage(MM.deserialize("<red>Only shared garages can be transferred."));
                    return true;
                }
                if (!player.getUniqueId().equals(g.getOwnerUuid()) && !CityPermissions.isAdmin(player)) {
                    player.sendMessage(MM.deserialize("<red>Only the garage owner can transfer ownership."));
                    return true;
                }
                Player newOwner = Bukkit.getPlayerExact(args[2]);
                if (newOwner == null) {
                    player.sendMessage(MM.deserialize("<red>Target player must be online."));
                    return true;
                }
                g.setOwnerUuid(newOwner.getUniqueId());
                g.getMemberRoles().put(newOwner.getUniqueId(), "owner");
                g.getMemberRoles().put(player.getUniqueId(), "manager");
                vehicleManager.saveGarage(g);
                player.sendMessage(MM.deserialize("<green>✔ Transferred garage <gold><g></gold> to <aqua><p></aqua>.",
                        Placeholder.unparsed("g", g.getDisplayName()), Placeholder.unparsed("p", newOwner.getName())));
            }
            case "addcar" -> {
                if (args.length < 2) {
                    player.sendMessage(MM.deserialize("<yellow>Usage: /garage addcar <garageId> (while sitting in your vehicle)"));
                    return true;
                }
                ActiveVehicle current = vehicleManager.getVehicleForPassenger(player).orElse(null);
                if (current == null || !player.getUniqueId().equals(current.getOwnedVehicle().getOwnerUuid())) {
                    player.sendMessage(MM.deserialize("<red>Sit inside a vehicle you own to assign it to a garage."));
                    return true;
                }
                Garage dest = vehicleManager.getGarage(args[1]).orElse(null);
                if (dest == null || (!dest.hasPermission(player.getUniqueId(), GaragePermission.SPAWN) && !CityPermissions.isAdmin(player))) {
                    player.sendMessage(MM.deserialize("<red>Target garage not found or you lack access."));
                    return true;
                }
                OwnedVehicle ov = current.getOwnedVehicle();
                if (CityPermissions.isTitleLocked(ov)) {
                    player.sendMessage(MM.deserialize("<red>" + MessageService.escape(CityPermissions.describeTitleLock(ov))));
                    return true;
                }
                vehicleManager.getGarage(ov.getGarageName()).ifPresent(old -> {
                    old.getVehicleUuids().remove(ov.getVehicleUuid());
                    vehicleManager.saveGarage(old);
                });
                ov.setGarageName(dest.getName());
                dest.getVehicleUuids().add(ov.getVehicleUuid());
                vehicleManager.saveGarage(dest);
                vehicleManager.saveOwnedVehicle(ov);
                String vName = ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId();
                MessageService.sendOrFallback(messageService, player, "garage-moved",
                        Map.of("name", vName, "garage", dest.getDisplayName()),
                        "<green>✔ Moved <gold>%name%</gold> to garage <aqua>%garage%</aqua>.");
            }
            default -> player.sendMessage(MM.deserialize(
                    "<aqua>Garage Commands: <yellow>/garage [open|create|delete|share|unshare|members|rename|transfer|addcar]"));
        }
        return true;
    }
}
