package com.cityvehicles;

import com.cityvehicles.command.PoliceCommands;
import com.cityvehicles.integration.CityCorpBridge;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.ops.SystemDoctor;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class Feature9PlatesTaxesCleanupTest {

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private static VehicleTemplate makeTemplate(String id, String name) {
        return new VehicleTemplate(
                id, name, VehicleCategory.CAR, VehicleStatSpec.defaultForCategory(VehicleCategory.CAR),
                List.of(new SeatSpec("driver", 0, true, 0, 0.5, 0, 0f)),
                List.of(), 25000.0, true, 0,
                Material.MINECART, null, null, new VisualSpec.ItemParts(List.of())
        );
    }

    @Test
    void testInclusiveChestShopTaxSplitMatchesCityCorpHalfUp() {
        var zero = CityCorpBridge.computeInclusiveTax(10000.0, 0.0);
        assertEquals(0.0, zero.taxAmount(), 0.001);
        assertEquals(10000.0, zero.netSellerAmount(), 0.001);

        var five = CityCorpBridge.computeInclusiveTax(10000.0, 5.0);
        assertEquals(500.0, five.taxAmount(), 0.001);
        assertEquals(9500.0, five.netSellerAmount(), 0.001);
        assertEquals(10000.0, five.taxAmount() + five.netSellerAmount(), 0.001);

        var sevenHalf = CityCorpBridge.computeInclusiveTax(333.33, 7.5);
        assertEquals(25.00, sevenHalf.taxAmount(), 0.001);
        assertEquals(308.33, sevenHalf.netSellerAmount(), 0.001);

        var twelveHalf = CityCorpBridge.computeInclusiveTax(100.0, 12.5);
        assertEquals(12.50, twelveHalf.taxAmount(), 0.001);
        assertEquals(87.50, twelveHalf.netSellerAmount(), 0.001);
    }

    @Test
    void testHoverablePlatePillContainsDetailsAndRoleSpecificClick() {
        VehicleTemplate tpl = makeTemplate("cv_sedan", "City Sedan");
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", UUID.randomUUID());
        ov.setLicensePlate("KRM-4829");
        ov.setCustomName("Daily Driver");
        ov.setOdometerKm(42.5);

        // Police view
        Component policePill = PoliceCommands.buildPlatePillComponent(
                ov, tpl, null, "Alex", null, null, null, true, false);
        assertTrue(PLAIN.serialize(policePill).contains("KRM-4829"));
        assertNotNull(policePill.hoverEvent());
        assertEquals(HoverEvent.Action.SHOW_TEXT, policePill.hoverEvent().action());
        String hoverText = PLAIN.serialize((Component) policePill.hoverEvent().value());
        assertTrue(hoverText.contains("KRM-4829"));
        assertTrue(hoverText.contains("City Sedan"));
        assertTrue(hoverText.contains("Daily Driver"));
        assertTrue(hoverText.contains("Alex"));
        assertTrue(hoverText.contains("Stored in Garage"));
        assertTrue(hoverText.contains("42.5 km"));
        assertNotNull(policePill.clickEvent());
        assertEquals(ClickEvent.Action.RUN_COMMAND, policePill.clickEvent().action());
        assertEquals("/cv plate KRM-4829", ((ClickEvent.Payload.Text) policePill.clickEvent().payload()).value());

        // Owner view on spawned vehicle
        ActiveVehicle live = new ActiveVehicle(ov, tpl, new Location(null, 0, 64, 0));
        Component ownerPill = PoliceCommands.buildPlatePillComponent(
                ov, tpl, live, "Alex", null, null, null, false, true);
        assertNotNull(ownerPill.clickEvent());
        assertEquals("/cv find KRM-4829", ((ClickEvent.Payload.Text) ownerPill.clickEvent().payload()).value());
        assertTrue(PLAIN.serialize((Component) ownerPill.hoverEvent().value()).contains("Active (Spawned)"));

        // Stranger view has hover card, no click action
        Component strangerPill = PoliceCommands.buildPlatePillComponent(
                ov, tpl, null, "Alex", null, null, null, false, false);
        assertNotNull(strangerPill.hoverEvent());
        assertNull(strangerPill.clickEvent());
    }

    @Test
    void testSystemDoctorWarnsWhenRequireVaultFalseAndRenamesAgreements() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("economy.require-vault", false);

        var report = SystemDoctor.collect(
                "1.18",
                Map.of("Vault", false, "CityTaxes", true),
                Set.of("cv_sedan"),
                List.of(),
                0, 0, 2, 1, 4096L, cfg
        );
        assertTrue(report.warnings().stream().anyMatch(w -> w.contains("currently FREE")));

        List<String> lines = SystemDoctor.formatReportLines(report);
        assertTrue(lines.stream().anyMatch(l -> l.contains("active rentals")));
        assertFalse(lines.stream().anyMatch(l -> l.contains("agreements")));
    }

    @Test
    void testConfigAndPluginYmlRemoveInsuranceAndRegistration() throws Exception {
        try (InputStream cfgIn = getClass().getClassLoader().getResourceAsStream("config.yml");
             InputStream plIn = getClass().getClassLoader().getResourceAsStream("plugin.yml")) {
            assertNotNull(cfgIn);
            assertNotNull(plIn);
            YamlConfiguration cfg = YamlConfiguration.loadConfiguration(new InputStreamReader(cfgIn, StandardCharsets.UTF_8));
            YamlConfiguration pl = YamlConfiguration.loadConfiguration(new InputStreamReader(plIn, StandardCharsets.UTF_8));

            assertFalse(cfg.contains("insurance"), "insurance section should be removed");
            assertFalse(cfg.contains("registration"), "registration section should be removed");
            assertFalse(cfg.getBoolean("integrations.citytaxes.vehicle-tax-enabled", true), "vehicle luxury tax must stay off by default");

            String usage = pl.getString("commands.cv.usage", "");
            assertTrue(usage.contains("plates"));
            assertFalse(usage.contains("insurance"));
            assertFalse(usage.contains("register"));
        }
    }
}
