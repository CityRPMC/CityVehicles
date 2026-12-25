package com.cityvehicles.command;

import com.cityvehicles.message.MessageService;
import com.cityvehicles.permission.CityPermissions;
import org.bukkit.command.CommandSender;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Single source of truth for all {@code /cv} ({@code /v}) subcommands, aliases, permission visibility,
 * tab completion, and CityRP-styled paginated {@code /v help [page]} output.
 */
public final class CitySubcommandRegistry {

    public static final int HELP_PAGE_SIZE = 8;

    public record SubcommandEntry(
            String name,
            List<String> aliases,
            String usage,
            String description,
            Predicate<CommandSender> visible
    ) {}

    private static final Predicate<CommandSender> ALWAYS = s -> true;
    private static final Predicate<CommandSender> ADMIN_ONLY = CityPermissions::isAdmin;
    private static final Predicate<CommandSender> ARTIST = CityPermissions::canPaintVehicle;
    private static final Predicate<CommandSender> BAY = CityPermissions::canUseBay;
    private static final Predicate<CommandSender> TRANSFER = CityPermissions::canTransfer;
    private static final Predicate<CommandSender> SHOWROOM = CityPermissions::canListShowroom;
    private static final Predicate<CommandSender> TOW = s ->
            CityPermissions.isTowAuthorized(s, CityPermissions.TOW)
                    || CityPermissions.isTowAuthorized(s, CityPermissions.TOW_FLATBED);
    private static final Predicate<CommandSender> MECHANIC = CityPermissions::isMechanic;
    private static final Predicate<CommandSender> POLICE = CityPermissions::isPolice;
    private static final Predicate<CommandSender> PLATE_LOOKUP = CityPermissions::canLookupPlate;

    private static final List<SubcommandEntry> ENTRIES = List.of(
            // Core & Navigation
            new SubcommandEntry("help", List.of(), "help [page]", "Show commands you can use", ALWAYS),
            new SubcommandEntry("guide", List.of("handbook", "info"), "guide", "Open the vehicle handbook GUI", ALWAYS),
            new SubcommandEntry("garage", List.of("list"), "garage", "Open your garage", ALWAYS),
            new SubcommandEntry("shop", List.of("buy", "dealership"), "shop [search]", "Browse catalog and test-drive models", ALWAYS),
            new SubcommandEntry("bay", List.of("showroom"), "bay [name]", "Open the 3D Garage Bay preview", BAY),
            new SubcommandEntry("spawn", List.of(), "spawn [plate|name]", "Quick-spawn a stored vehicle", ALWAYS),
            new SubcommandEntry("find", List.of(), "find [plate|name]", "Locate your active vehicles", ALWAYS),
            new SubcommandEntry("key", List.of("replacekey"), "key [plate|name]", "Cut a replacement smart key", ALWAYS),
            new SubcommandEntry("rekey", List.of(), "rekey", "Invalidate all old keys for a vehicle", ALWAYS),

            // Driving & Controls
            new SubcommandEntry("cruise", List.of("limiter"), "cruise [mph|off]", "Set cruise control / speed limiter", ALWAYS),
            new SubcommandEntry("prefs", List.of("preferences", "settings"), "prefs [hud|radio|engine|hints|lowfuel|lowfps]", "HUD, hints, fuel alerts, low-FPS & audio", ALWAYS),
            new SubcommandEntry("radio", List.of(), "radio [station|skip|off|mute]", "Control the vehicle radio", ALWAYS),
            new SubcommandEntry("horn", List.of(), "horn", "Honk the horn", ALWAYS),
            new SubcommandEntry("lock", List.of(), "lock", "Lock or unlock vehicle doors and trunk", ALWAYS),
            new SubcommandEntry("lights", List.of(), "lights", "Toggle headlights", ALWAYS),
            new SubcommandEntry("engine", List.of(), "engine", "Toggle ignition on or off", ALWAYS),
            new SubcommandEntry("doors", List.of("door"), "doors", "Open or close vehicle doors", ALWAYS),
            new SubcommandEntry("signal", List.of("blinker", "blinkers"), "signal <left|right|hazard|off>", "Set turn signals or hazards", ALWAYS),
            new SubcommandEntry("siren", List.of("sirens"), "siren [mode]", "Cycle emergency lights and sirens", ALWAYS),
            new SubcommandEntry("hood", List.of(), "hood", "Open or close the engine hood", ALWAYS),
            new SubcommandEntry("dump", List.of("tip"), "dump", "Raise or lower a dump bed", ALWAYS),

            // Customization, Maintenance & Infrastructure
            new SubcommandEntry("paint", List.of("color", "tint"), "paint <#RRGGBB|reset>", "Repaint a vehicle (Artist)", ARTIST),
            new SubcommandEntry("fx", List.of("wrap"), "fx [wrap|none]", "Apply an animated wrap", ALWAYS),
            new SubcommandEntry("rims", List.of("rim", "wheels"), "rims [style]", "Change wheel rim style", ALWAYS),
            new SubcommandEntry("underglow", List.of("neon"), "underglow [preset|toggle]", "Set underglow lighting", ALWAYS),
            new SubcommandEntry("rename", List.of(), "rename <name>", "Rename your vehicle", ALWAYS),
            new SubcommandEntry("repair", List.of(), "repair [full|engine|body|tires|battery]", "Repair with Minetorio spare parts", ALWAYS),
            new SubcommandEntry("diagnose", List.of("diag"), "diagnose", "Check 4-part health and odometer", ALWAYS),
            new SubcommandEntry("pump", List.of(), "pump <info|price|corp|trust|free>", "Inspect or configure a gas pump", ALWAYS),
            new SubcommandEntry("charger", List.of(), "charger <info|price|corp|trust|free>", "Inspect or configure an EV charger", ALWAYS),
            new SubcommandEntry("fuel", List.of("tools"), "fuel", "Open the admin fuel & tool shop", ADMIN_ONLY),

            // Sharing, Transfers, Showrooms & Tickets
            new SubcommandEntry("share", List.of("shared"), "share [player|gui]", "Manage shared drivers", ALWAYS),
            new SubcommandEntry("unshare", List.of(), "unshare <player>", "Remove a shared driver", ALWAYS),
            new SubcommandEntry("transfer", List.of(), "transfer <player>", "Offer permanent ownership transfer", TRANSFER),
            new SubcommandEntry("temptransfer", List.of("lend", "rentout"), "temptransfer <player> <duration>", "Lend a vehicle for a set time", TRANSFER),
            new SubcommandEntry("recall", List.of(), "recall <plate|id>", "Recall a lended vehicle early", ALWAYS),
            new SubcommandEntry("return", List.of(), "return <plate|id>", "Return a borrowed vehicle early", ALWAYS),
            new SubcommandEntry("transfers", List.of(), "transfers", "Open active rentals & pending offers", ALWAYS),
            new SubcommandEntry("forsale", List.of(), "forsale <price [corp:<name>]|cancel>", "List vehicle as a showroom display", SHOWROOM),
            new SubcommandEntry("accept", List.of(), "accept", "Accept a pending offer or tow request", ALWAYS),
            new SubcommandEntry("decline", List.of(), "decline", "Decline a pending offer or tow request", ALWAYS),
            new SubcommandEntry("tickets", List.of(), "tickets [gui|list|pay]", "View and pay unpaid tickets", ALWAYS),
            new SubcommandEntry("plates", List.of(), "plates [player]", "View hoverable license plate directory", ALWAYS),
            new SubcommandEntry("plate", List.of(), "plate <set|style|list|PLATE>", "Customize or look up a plate", PLATE_LOOKUP),
            new SubcommandEntry("recover", List.of("tow"), "recover", "Request roadside tow recovery", ALWAYS),

            // Role-Gated Commands
            new SubcommandEntry("hitch", List.of("load"), "hitch", "Hitch or winch-load the nearest vehicle", TOW),
            new SubcommandEntry("unhitch", List.of("unload"), "unhitch", "Unhitch or unload the towed vehicle", TOW),
            new SubcommandEntry("mechanic", List.of(), "mechanic", "Open the Mechanic Workshop GUI", MECHANIC),
            new SubcommandEntry("clamp", List.of(), "clamp", "Apply or remove a wheel clamp", POLICE),
            new SubcommandEntry("ticket", List.of(), "ticket <plate|nearby> <amount> <reason>", "Issue a manual citation", POLICE),
            new SubcommandEntry("cite", List.of(), "cite <plate|nearby> <amount> <reason>", "Issue a manual citation", POLICE),
            new SubcommandEntry("radar", List.of(), "radar", "Toggle cruiser speed radar", POLICE),
            new SubcommandEntry("impound", List.of(), "impound [duration] [reason]", "Impound a nearby vehicle", POLICE),
            new SubcommandEntry("impoundreward", List.of(), "impoundreward <amount>", "Set tow impound dropoff reward", POLICE),
            new SubcommandEntry("release", List.of(), "release <plate>", "Release an impounded vehicle", POLICE),
            new SubcommandEntry("loadprisoner", List.of(), "loadprisoner", "Load cuffed suspect into back seat", POLICE),
            new SubcommandEntry("unloadprisoner", List.of(), "unloadprisoner", "Unload cuffed suspect from vehicle", POLICE)
    );

    private static final Map<String, String> ALIAS_TO_CANONICAL;

    static {
        Map<String, String> map = new LinkedHashMap<>();
        for (SubcommandEntry e : ENTRIES) {
            map.put(e.name().toLowerCase(Locale.ROOT), e.name());
            for (String alias : e.aliases()) {
                map.put(alias.toLowerCase(Locale.ROOT), e.name());
            }
        }
        ALIAS_TO_CANONICAL = Collections.unmodifiableMap(map);
    }

    private CitySubcommandRegistry() {}

    public static List<SubcommandEntry> entries() {
        return ENTRIES;
    }

    /** Resolves a raw subcommand or alias to its canonical name (or lowercase input if unknown). */
    public static String canonicalName(String raw) {
        if (raw == null) return "";
        String lower = raw.toLowerCase(Locale.ROOT);
        return ALIAS_TO_CANONICAL.getOrDefault(lower, lower);
    }

    /** Returns canonical subcommand names visible to {@code sender} for tab completion. */
    public static List<String> visibleNames(CommandSender sender) {
        List<String> out = new ArrayList<>();
        for (SubcommandEntry e : ENTRIES) {
            if (e.visible().test(sender)) {
                out.add(e.name());
            }
        }
        return out;
    }

    /** Returns full entries visible to {@code sender} for {@code /v help [page]}. */
    public static List<SubcommandEntry> visibleEntries(CommandSender sender) {
        List<SubcommandEntry> out = new ArrayList<>();
        for (SubcommandEntry e : ENTRIES) {
            if (e.visible().test(sender)) {
                out.add(e);
            }
        }
        return out;
    }

    /**
     * Pure testable builder for CityRP-styled paginated {@code /v help [page]} lines
     * matching {@code CityCorp Help} / {@code CityRealty Help} strikethrough header and clickable footer.
     */
    public static List<String> buildHelpLines(CommandSender sender, String label, int requestedPage) {
        String safeLabel = (label == null || label.isBlank()) ? "v" : label;
        List<SubcommandEntry> visible = visibleEntries(sender);
        int totalPages = Math.max(1, (int) Math.ceil((double) visible.size() / HELP_PAGE_SIZE));
        int page = Math.max(1, Math.min(requestedPage, totalPages));
        int from = (page - 1) * HELP_PAGE_SIZE;
        int to = Math.min(visible.size(), from + HELP_PAGE_SIZE);
        int prev = page > 1 ? page - 1 : totalPages;
        int next = page < totalPages ? page + 1 : 1;

        List<String> lines = new ArrayList<>();
        lines.add("<gray><strikethrough>-------------</strikethrough> <#ffaa00><b>CityVehicles Help</b></#ffaa00> <strikethrough>-------------</strikethrough>");
        for (SubcommandEntry e : visible.subList(from, to)) {
            lines.add("<#ffaa00>/" + MessageService.escape(safeLabel) + " " + MessageService.escape(e.usage())
                    + "</#ffaa00> <gray>- " + MessageService.escape(e.description()) + "</gray>");
        }
        lines.add("<gray><strikethrough>-----------</strikethrough> <b><yellow><hover:show_text:'<#ffaa00>Previous Page</#ffaa00>'><click:run_command:'/"
                + MessageService.escape(safeLabel) + " help " + prev + "'><<<</click></hover></yellow></b> "
                + "<#ffaa00>Page " + page + "/" + totalPages + "</#ffaa00> "
                + "<b><yellow><hover:show_text:'<#ffaa00>Next Page</#ffaa00>'><click:run_command:'/"
                + MessageService.escape(safeLabel) + " help " + next + "'>>>></click></hover></yellow></b> <strikethrough>-----------</strikethrough>");
        return lines;
    }
}
