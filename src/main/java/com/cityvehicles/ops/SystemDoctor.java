package com.cityvehicles.ops;

import com.cityvehicles.model.OwnedVehicle;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure, testable diagnostics report builder for {@code /cvadmin doctor}.
 */
public final class SystemDoctor {

    public record DoctorReport(
            String pluginVersion,
            Map<String, Boolean> integrations,
            int templatesCount,
            int ownedCount,
            int activeCount,
            int impoundedCount,
            int garagesCount,
            int agreementsCount,
            int openTicketsCount,
            long dbBytes,
            List<String> orphanedVehiclePlatesOrIds,
            List<String> warnings
    ) {}

    private SystemDoctor() {}

    public static DoctorReport collect(
            String pluginVersion,
            Map<String, Boolean> integrations,
            Set<String> registeredTemplateIds,
            Collection<OwnedVehicle> ownedVehicles,
            int activeCount,
            int garagesCount,
            int agreementsCount,
            int openTicketsCount,
            long dbBytes,
            FileConfiguration config
    ) {
        Map<String, Boolean> safeIntegrations = new LinkedHashMap<>();
        if (integrations != null) {
            safeIntegrations.putAll(integrations);
        }
        int ownedCount = 0;
        int impoundedCount = 0;
        List<String> orphaned = new ArrayList<>();
        if (ownedVehicles != null) {
            ownedCount = ownedVehicles.size();
            for (OwnedVehicle ov : ownedVehicles) {
                if (ov == null) continue;
                if (ov.isImpounded()) impoundedCount++;
                String tplId = ov.getTemplateId();
                if (tplId == null || registeredTemplateIds == null || !registeredTemplateIds.contains(tplId)) {
                    String label = ov.getLicensePlate() != null ? ov.getLicensePlate() : ov.getVehicleUuid().toString().substring(0, 8);
                    orphaned.add(label + " (" + (tplId != null ? tplId : "null") + ")");
                }
            }
        }

        List<String> warnings = new ArrayList<>();
        if (config != null) {
            if (config.getBoolean("economy.require-vault", true) && !Boolean.TRUE.equals(safeIntegrations.get("Vault"))) {
                warnings.add("economy.require-vault is true, but Vault economy provider is not hooked.");
            }
            if (!config.getBoolean("economy.require-vault", true) && !Boolean.TRUE.equals(safeIntegrations.get("Vault"))) {
                warnings.add("economy.require-vault is false and Vault is not hooked — all paid vehicle actions are currently FREE.");
            }
            if (config.getBoolean("ownership.share-with-spouse", false) && !Boolean.TRUE.equals(safeIntegrations.get("MarriagePaper"))) {
                warnings.add("ownership.share-with-spouse is true, but MarriagePaper is not installed.");
            }
            if (config.getBoolean("integrations.citytaxes.vehicle-tax-enabled", false) && !Boolean.TRUE.equals(safeIntegrations.get("CityTaxes"))) {
                warnings.add("integrations.citytaxes.vehicle-tax-enabled is true, but CityTaxes is not hooked.");
            }
            if (config.getBoolean("integrations.citypolice.require-on-duty", false) && !Boolean.TRUE.equals(safeIntegrations.get("CityPolice"))) {
                warnings.add("integrations.citypolice.require-on-duty is true, but CityPolice is not hooked.");
            }
        }
        if (!orphaned.isEmpty()) {
            warnings.add(orphaned.size() + " owned vehicle(s) reference an unregistered template ID.");
        }

        return new DoctorReport(
                pluginVersion != null ? pluginVersion : "unknown",
                safeIntegrations,
                registeredTemplateIds != null ? registeredTemplateIds.size() : 0,
                ownedCount,
                Math.max(0, activeCount),
                impoundedCount,
                Math.max(0, garagesCount),
                Math.max(0, agreementsCount),
                Math.max(0, openTicketsCount),
                Math.max(0L, dbBytes),
                List.copyOf(orphaned),
                List.copyOf(warnings)
        );
    }

    public static List<String> formatReportLines(DoctorReport report) {
        List<String> lines = new ArrayList<>();
        lines.add("<aqua>═══ CityVehicles Doctor v" + report.pluginVersion() + " ═══</aqua>");
        lines.add(String.format(Locale.US,
                "<gray>Fleet:</gray> <gold>%d</gold> templates | <white>%d</white> owned (<aqua>%d</aqua> active, <red>%d</red> impounded) | <white>%d</white> garages",
                report.templatesCount(), report.ownedCount(), report.activeCount(), report.impoundedCount(), report.garagesCount()));
        lines.add(String.format(Locale.US,
                "<gray>Economy & DB:</gray> <white>%d</white> active rentals | <yellow>%d</yellow> open tickets | SQLite <gold>%s</gold>",
                report.agreementsCount(), report.openTicketsCount(), formatBytes(report.dbBytes())));

        StringBuilder hooked = new StringBuilder();
        for (Map.Entry<String, Boolean> e : report.integrations().entrySet()) {
            if (!hooked.isEmpty()) hooked.append(" <dark_gray>|</dark_gray> ");
            hooked.append(Boolean.TRUE.equals(e.getValue())
                    ? "<green>✔ " + e.getKey() + "</green>"
                    : "<dark_gray>✖ " + e.getKey() + "</dark_gray>");
        }
        lines.add("<gray>Hooks:</gray> " + hooked);

        if (!report.orphanedVehiclePlatesOrIds().isEmpty()) {
            String sample = String.join(", ", report.orphanedVehiclePlatesOrIds().stream().limit(5).toList());
            lines.add("<yellow>Orphaned templates:</yellow> <white>" + sample
                    + (report.orphanedVehiclePlatesOrIds().size() > 5 ? " ..." : "") + "</white>");
        }
        if (report.warnings().isEmpty()) {
            lines.add("<green>✔ All checks healthy — zero warnings.</green>");
        } else {
            for (String w : report.warnings()) {
                lines.add("<red>⚠ " + w + "</red>");
            }
        }
        return lines;
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
    }
}
