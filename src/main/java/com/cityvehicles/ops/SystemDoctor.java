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

    public enum HookState {
        HOOKED,
        NOT_INSTALLED,
        FAILED
    }

    public record HookDetail(HookState state, String reason) {
        public static final HookDetail HOOKED = new HookDetail(HookState.HOOKED, null);
        public static final HookDetail NOT_INSTALLED = new HookDetail(HookState.NOT_INSTALLED, null);

        public static HookDetail failed(String reason) {
            return new HookDetail(HookState.FAILED, reason != null && !reason.isBlank() ? reason : "hook failed");
        }
    }

    public record DoctorReport(
            String pluginVersion,
            Map<String, Boolean> integrations,
            Map<String, HookDetail> hookDetails,
            int templatesCount,
            int ownedCount,
            int activeCount,
            int impoundedCount,
            int garagesCount,
            int agreementsCount,
            int openTicketsCount,
            long dbBytes,
            int schemaVersion,
            int pendingWrites,
            List<String> orphanedVehiclePlatesOrIds,
            List<String> warnings
    ) {
        public DoctorReport(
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
        ) {
            this(pluginVersion, integrations, Map.of(), templatesCount, ownedCount, activeCount,
                    impoundedCount, garagesCount, agreementsCount, openTicketsCount, dbBytes, 0, 0,
                    orphanedVehiclePlatesOrIds, warnings);
        }
    }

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
        return collect(pluginVersion, integrations, Map.of(), registeredTemplateIds, ownedVehicles,
                activeCount, garagesCount, agreementsCount, openTicketsCount, dbBytes, 0, 0, config);
    }

    public static DoctorReport collect(
            String pluginVersion,
            Map<String, Boolean> integrations,
            Map<String, HookDetail> hookDetails,
            Set<String> registeredTemplateIds,
            Collection<OwnedVehicle> ownedVehicles,
            int activeCount,
            int garagesCount,
            int agreementsCount,
            int openTicketsCount,
            long dbBytes,
            int schemaVersion,
            int pendingWrites,
            FileConfiguration config
    ) {
        Map<String, Boolean> safeIntegrations = new LinkedHashMap<>();
        if (integrations != null) {
            safeIntegrations.putAll(integrations);
        }
        Map<String, HookDetail> safeDetails = new LinkedHashMap<>();
        if (hookDetails != null) {
            safeDetails.putAll(hookDetails);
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
        for (Map.Entry<String, HookDetail> e : safeDetails.entrySet()) {
            if (e.getValue() != null && e.getValue().state() == HookState.FAILED) {
                warnings.add("Hook '" + e.getKey() + "' failed: " + e.getValue().reason());
            }
        }
        if (!orphaned.isEmpty()) {
            warnings.add(orphaned.size() + " owned vehicle(s) reference an unregistered template ID.");
        }

        return new DoctorReport(
                pluginVersion != null ? pluginVersion : "unknown",
                safeIntegrations,
                safeDetails,
                registeredTemplateIds != null ? registeredTemplateIds.size() : 0,
                ownedCount,
                Math.max(0, activeCount),
                impoundedCount,
                Math.max(0, garagesCount),
                Math.max(0, agreementsCount),
                Math.max(0, openTicketsCount),
                Math.max(0L, dbBytes),
                Math.max(0, schemaVersion),
                Math.max(0, pendingWrites),
                List.copyOf(orphaned),
                List.copyOf(warnings)
        );
    }

    public static List<String> formatReportLines(DoctorReport report) {
        List<String> lines = new ArrayList<>();
        lines.add("<#ffaa00><b>CityVehicles Doctor v" + report.pluginVersion() + "</b></#ffaa00>");
        lines.add(String.format(Locale.US,
                "<gray>Fleet:</gray> <#ccccff>%d</#ccccff> templates | <#ccccff>%d</#ccccff> owned (<#ccffcc>%d</#ccffcc> active, <#ffcccc>%d</#ffcccc> impounded) | <#ccccff>%d</#ccccff> garages",
                report.templatesCount(), report.ownedCount(), report.activeCount(), report.impoundedCount(), report.garagesCount()));
        String schemaSuffix = report.schemaVersion() > 0 ? " (schema v" + report.schemaVersion() + ")" : "";
        String queueSuffix = report.pendingWrites() > 0 ? " | queued: " + report.pendingWrites() : "";
        lines.add(String.format(Locale.US,
                "<gray>Economy & DB:</gray> <#ccccff>%d</#ccccff> active rentals | <#ccccff>%d</#ccccff> open tickets | SQLite <#ccccff>%s</#ccccff>%s%s",
                report.agreementsCount(), report.openTicketsCount(), formatBytes(report.dbBytes()), schemaSuffix, queueSuffix));

        StringBuilder hooked = new StringBuilder();
        if (!report.hookDetails().isEmpty()) {
            for (Map.Entry<String, HookDetail> e : report.hookDetails().entrySet()) {
                if (!hooked.isEmpty()) hooked.append(" <dark_gray>|</dark_gray> ");
                HookDetail d = e.getValue() != null ? e.getValue() : HookDetail.NOT_INSTALLED;
                hooked.append(switch (d.state()) {
                    case HOOKED -> "<#ccffcc>✔ " + e.getKey() + "</#ccffcc>";
                    case FAILED -> "<#ffcccc>✖ " + e.getKey() + " (FAILED)</#ffcccc>";
                    case NOT_INSTALLED -> "<dark_gray>○ " + e.getKey() + "</dark_gray>";
                });
            }
        } else {
            for (Map.Entry<String, Boolean> e : report.integrations().entrySet()) {
                if (!hooked.isEmpty()) hooked.append(" <dark_gray>|</dark_gray> ");
                hooked.append(Boolean.TRUE.equals(e.getValue())
                        ? "<#ccffcc>✔ " + e.getKey() + "</#ccffcc>"
                        : "<dark_gray>✖ " + e.getKey() + "</dark_gray>");
            }
        }
        lines.add("<gray>Hooks:</gray> " + hooked);

        if (!report.orphanedVehiclePlatesOrIds().isEmpty()) {
            String sample = String.join(", ", report.orphanedVehiclePlatesOrIds().stream().limit(5).toList());
            lines.add("<#ffaa00>Orphaned templates:</#ffaa00> <#ccccff>" + sample
                    + (report.orphanedVehiclePlatesOrIds().size() > 5 ? " ..." : "") + "</#ccccff>");
        }
        if (report.warnings().isEmpty()) {
            lines.add("<#ccffcc>All checks healthy.</#ccffcc>");
        } else {
            for (String w : report.warnings()) {
                lines.add("<#ffcccc>⚠ " + w + "</#ffcccc>");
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
