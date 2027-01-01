package com.cityvehicles;

import com.cityvehicles.gui.GuiManager;
import com.cityvehicles.integration.WeaponMechanicsBridge;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.repair.RepairManager;
import com.cityvehicles.storage.DatabaseManager;
import com.cityvehicles.upgrade.UpgradeManager;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class WeaponMechanicsAndArmorUpgradeTest {

    private static VehicleTemplate template(String id, VehicleCategory cat, String fuelType) {
        VehicleStatSpec base = VehicleStatSpec.defaultForCategory(cat);
        VehicleStatSpec stats = new VehicleStatSpec(
                100.0, 40.0, 10.0, 1000.0,
                60.0, 30.0, 10.0, 500.0, 1.0, fuelType,
                20.0, 10.0, 2.5, 500.0,
                10.0, 4.0, 1.0, 500.0,
                base.brakeForce(), 200.0, base.liftoffSpeedKmh(),
                base.handbrakeDriftEnabled(), base.realisticGearboxEnabled(), base.realisticSteering(), base.exitWhileMoving(),
                4.0, 2.0, 1.6, base.surfaceMultipliers()
        );
        return new VehicleTemplate(id, id, cat, stats, List.of(), List.of(), 50_000.0, true, 27,
                Material.MINECART, null, null, new VisualSpec.ItemParts(List.of()));
    }

    @Test
    void testRepairUsesSamePartsAndCapsNonMechanicsAt50Percent() {
        // Identical parts cost for mechanic vs non-mechanic when measured at same ceiling
        var nonMechAt50 = RepairManager.computeRepairCost(80_000, 0, 0, 0, 0, RepairManager.RepairTarget.DYNAMIC_FULL, 50.0);
        var mechAt50 = RepairManager.computeRepairCost(80_000, 0, 0, 0, 0, RepairManager.RepairTarget.DYNAMIC_FULL, 50.0);
        assertEquals(nonMechAt50, mechAt50);

        var nonMechFrom0 = RepairManager.computeRepairCost(80_000, 0, 0, 0, 0, RepairManager.RepairTarget.DYNAMIC_FULL, false);
        var mechFrom50 = RepairManager.computeRepairCost(80_000, 50, 50, 50, 50, RepairManager.RepairTarget.DYNAMIC_FULL, true);
        assertEquals(nonMechFrom0, mechFrom50, "0%->50% non-mechanic costs the same parts as 50%->100% mechanic");

        // Non-mechanic cannot waste parts above 50%
        var nonMechAt60 = RepairManager.computeRepairCost(80_000, 60, 60, 60, 60, RepairManager.RepairTarget.DYNAMIC_FULL, false);
        assertTrue(nonMechAt60.isEmpty());

        // Capped repair stops at 50% for non-mechanic and never lowers health already above 50%
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", UUID.randomUUID());
        ov.setComponentHealthRaw(10.0, 75.0, 20.0, 0.0);
        RepairManager.applyRepairAmountCapped(ov, 200.0, RepairManager.RepairTarget.DYNAMIC_FULL, 100.0, 1.0, 50.0);
        assertEquals(50.0, ov.getEngineHealth(), 0.01);
        assertEquals(75.0, ov.getBodyHealth(), 0.01, "Must not lower health already above cap");
        assertEquals(50.0, ov.getTireHealth(), 0.01);
        assertEquals(50.0, ov.getBatteryHealth(), 0.01);

        // Mechanic repairs to 100%
        RepairManager.applyRepairAmountCapped(ov, 200.0, RepairManager.RepairTarget.DYNAMIC_FULL, 100.0, 1.0, 100.0);
        assertEquals(100.0, ov.getEngineHealth(), 0.01);
        assertEquals(100.0, ov.getBodyHealth(), 0.01);
        assertEquals(100.0, ov.getTireHealth(), 0.01);
        assertEquals(100.0, ov.getBatteryHealth(), 0.01);
    }

    @Test
    void testBulletproofArmorLimitsAndTradeoffs() {
        VehicleTemplate car = template("cv_sedan", VehicleCategory.CAR, "GASOLINE");
        VehicleTemplate plane = template("cv_prop_plane", VehicleCategory.PLANE, "GASOLINE");
        VehicleTemplate heli = template("cv_helicopter", VehicleCategory.HELICOPTER, "GASOLINE");
        VehicleTemplate bike = template("cv_sportbike", VehicleCategory.BIKE, "GASOLINE");
        VehicleTemplate boat = template("cv_speedboat", VehicleCategory.BOAT, "GASOLINE");
        VehicleTemplate bicycle = template("cv_bicycle", VehicleCategory.BIKE, "NONE");

        assertEquals(3, OwnedVehicle.getMaxArmorTier(car));
        assertEquals(1, OwnedVehicle.getMaxArmorTier(plane));
        assertEquals(1, OwnedVehicle.getMaxArmorTier(heli));
        assertEquals(0, OwnedVehicle.getMaxArmorTier(bike));
        assertEquals(0, OwnedVehicle.getMaxArmorTier(boat));
        assertEquals(0, OwnedVehicle.getMaxArmorTier(bicycle));

        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", UUID.randomUUID());
        assertEquals(100.0, ov.getEffectiveMaxSpeedKmh(car), 0.01);
        assertEquals(20.0, ov.getEffectiveAcceleration(car), 0.01);

        ov.setArmorTier(1);
        assertEquals(95.0, ov.getEffectiveMaxSpeedKmh(car), 0.01);
        assertEquals(1.0, OwnedVehicle.getArmorFuelBurnMultiplier(1), 0.001);

        ov.setArmorTier(2);
        assertEquals(88.0, ov.getEffectiveMaxSpeedKmh(car), 0.01);
        assertEquals(1.0, OwnedVehicle.getArmorFuelBurnMultiplier(2), 0.001);

        ov.setArmorTier(3);
        assertEquals(80.0, ov.getEffectiveMaxSpeedKmh(car), 0.01);
        assertEquals(16.0, ov.getEffectiveAcceleration(car), 0.01);
        assertEquals(1.15, OwnedVehicle.getArmorFuelBurnMultiplier(3), 0.001);
    }

    @Test
    void testUpgradeRecipeParsingAndDefaults() {
        var parsed = UpgradeManager.parseRequirements(List.of(
                "NETHERITE_BLOCK:2",
                "EMERALD_BLOCK:4",
                "RESIN_BLOCK:3",
                "GUNPOWDER:8",
                "minetorio:mt_steel_plate:12",
                "bad_entry"
        ));
        assertEquals(5, parsed.size());
        assertEquals("NETHERITE_BLOCK", parsed.get(0).spec());
        assertEquals(2, parsed.get(0).amount());
        assertEquals("Netherite Block", parsed.get(0).displayName());
        assertEquals("minetorio:mt_steel_plate", parsed.get(4).spec());
        assertEquals(12, parsed.get(4).amount());
        assertEquals("Steel Plate", parsed.get(4).displayName());

        var defaults = UpgradeManager.defaultRecipes();
        for (UpgradeManager.UpgradeType type : UpgradeManager.UpgradeType.values()) {
            assertFalse(defaults.get(type).isEmpty(), "Default recipe missing for " + type);
        }
    }

    @Test
    void testWeaponMechanicsBallisticsArmorAndVisualExplosion() {
        // Unarmored hull hit
        double raw = WeaponMechanicsBridge.computeBallisticDamage(5.0, 1.8, 1.0, 0.0, false, 0, 1.5, 0.85);
        assertEquals(9.0, raw, 0.01);

        // Tier 1 (35%), Tier 2 (65%), Tier 3 (85%)
        assertEquals(raw * 0.65, WeaponMechanicsBridge.computeBallisticDamage(5.0, 1.8, 1.0, 0.35, false, 1, 1.5, 0.85), 0.01);
        assertEquals(raw * 0.35, WeaponMechanicsBridge.computeBallisticDamage(5.0, 1.8, 1.0, 0.65, false, 2, 1.5, 0.85), 0.01);
        assertEquals(raw * 0.15, WeaponMechanicsBridge.computeBallisticDamage(5.0, 1.8, 1.0, 0.85, false, 3, 1.5, 0.85), 0.01);

        // Tire shots: 1.5x unarmored/T1, run-flat 85% reduction on T2+
        assertTrue(WeaponMechanicsBridge.isTireHit(64.3, 64.0, 0.65));
        assertFalse(WeaponMechanicsBridge.isTireHit(65.2, 64.0, 0.65));
        double tireRaw = WeaponMechanicsBridge.computeBallisticDamage(5.0, 1.8, 1.0, 0.0, true, 0, 1.5, 0.85);
        double tireRunFlat = WeaponMechanicsBridge.computeBallisticDamage(5.0, 1.8, 1.0, 0.65, true, 2, 1.5, 0.85);
        assertEquals(13.5, tireRaw, 0.01);
        assertEquals(13.5 * 0.15, tireRunFlat, 0.01);

        // Tier 3 bulletproof glass occupant reduction (enclosed only)
        assertEquals(1.0, WeaponMechanicsBridge.computeOccupantDamageMultiplier(2, true, 0.80), 0.001);
        assertEquals(0.20, WeaponMechanicsBridge.computeOccupantDamageMultiplier(3, true, 0.80), 0.001);
        assertEquals(1.0, WeaponMechanicsBridge.computeOccupantDamageMultiplier(3, false, 0.80), 0.001);

        // Segment-vs-AABB hit check
        assertTrue(WeaponMechanicsBridge.rayIntersectsVehicleBox(0, 65, -5, 0, 65, 5, 0, 64, 0, 1.0, 2.0, 1.8));
        assertFalse(WeaponMechanicsBridge.rayIntersectsVehicleBox(10, 65, -5, 10, 65, 5, 0, 64, 0, 1.0, 2.0, 1.8));

        // GTA visual explosion threshold & cooldown
        assertFalse(WeaponMechanicsBridge.shouldTriggerVisualExplosion(false, 5, 3, 0L, 20_000L, 12_000L));
        assertFalse(WeaponMechanicsBridge.shouldTriggerVisualExplosion(true, 2, 3, 0L, 20_000L, 12_000L));
        assertFalse(WeaponMechanicsBridge.shouldTriggerVisualExplosion(true, 3, 3, 15_000L, 20_000L, 12_000L));
        assertTrue(WeaponMechanicsBridge.shouldTriggerVisualExplosion(true, 3, 3, 5_000L, 20_000L, 12_000L));
    }

    @Test
    void testArmorTierDatabaseRoundTrip(@TempDir Path tmpDir) throws Exception {
        DatabaseManager db = new DatabaseManager(tmpDir.resolve("test_armor.db"), Logger.getAnonymousLogger());
        db.initializeSchema();

        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_suv", UUID.randomUUID());
        ov.setArmorTier(3);
        db.saveVehicle(ov);

        List<OwnedVehicle> loaded = db.loadAllVehicles();
        assertEquals(1, loaded.size());
        assertEquals(3, loaded.getFirst().getArmorTier());
    }

    @Test
    void testUpgradeAndStripArmorConfirmationPreviewsAndMenuType() {
        assertEquals(GuiManager.MenuType.UPGRADE_CONFIRM, GuiManager.MenuType.valueOf("UPGRADE_CONFIRM"));

        VehicleTemplate car = template("cv_sedan", VehicleCategory.CAR, "GASOLINE");
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", UUID.randomUUID());
        ov.setLicensePlate("CITY-01");

        List<String> spdLines = GuiManager.buildUpgradeConfirmPreviewLines(
                ov, car, UpgradeManager.UpgradeType.SPEED, List.of("<green>- 2x Redstone Block (4/2)"));
        String spdJoined = String.join("\n", spdLines);
        assertTrue(spdJoined.contains("mph"), "Speed confirm preview must use MPH");
        assertFalse(spdJoined.contains("km/h"), "Speed confirm preview must not use km/h");
        assertTrue(spdJoined.contains("->"), "Speed confirm preview must show before -> after");
        assertTrue(spdJoined.contains("Redstone Block"), "Speed confirm preview must list required materials");
        assertTrue(spdJoined.contains("consumed permanently"), "Speed confirm preview must warn materials are consumed");

        List<String> armorLines = GuiManager.buildUpgradeConfirmPreviewLines(
                ov, car, UpgradeManager.UpgradeType.ARMOR_TIER_2, List.of("<green>- 8x Iron Block (16/8)"));
        String armorJoined = String.join("\n", armorLines);
        assertTrue(armorJoined.contains("65% resist + Run-Flat"), "Armor T2 confirm preview must explain benefit");
        assertTrue(armorJoined.contains("-12%"), "Armor T2 confirm preview must explain speed/accel tradeoff");

        ov.setArmorTier(2);
        List<String> stripLines = GuiManager.buildStripArmorConfirmPreviewLines(ov, car);
        String stripJoined = String.join("\n", stripLines);
        assertTrue(stripJoined.contains(OwnedVehicle.getArmorTierLabel(2)));
        assertTrue(stripJoined.contains("not refunded"));
    }

    @Test
    void testPaymentConfirmPreviewAndCosmeticPricing() {
        assertEquals(GuiManager.MenuType.COSMETIC_PICKER, GuiManager.MenuType.valueOf("COSMETIC_PICKER"));
        assertEquals(GuiManager.MenuType.PAYMENT_CONFIRM, GuiManager.MenuType.valueOf("PAYMENT_CONFIRM"));

        List<String> affordable = GuiManager.buildPaymentConfirmPreviewLines(
                "Sedan (CITY-01)",
                "Underglow",
                "Off",
                "Neon Cyan",
                "$500.00",
                "$1,250.00",
                true,
                false,
                null
        );
        String affJoined = String.join("\n", affordable);
        assertTrue(affJoined.contains("Sedan (CITY-01)"));
        assertTrue(affJoined.contains("Off"));
        assertTrue(affJoined.contains("->"));
        assertTrue(affJoined.contains("Neon Cyan"));
        assertTrue(affJoined.contains("$500.00"));
        assertTrue(affJoined.contains("$1,250.00"));
        assertTrue(affJoined.contains("Ready to confirm"));

        List<String> broke = GuiManager.buildPaymentConfirmPreviewLines(
                "Sedan (CITY-01)",
                "Cut Replacement Smart Key",
                "Key Gen 1",
                "Key Gen 2",
                "$150.00",
                "$20.00",
                false,
                false,
                "Warning: Re-keying permanently invalidates all lost keys."
        );
        String brokeJoined = String.join("\n", broke);
        assertTrue(brokeJoined.contains("Insufficient funds"));
        assertTrue(brokeJoined.contains("invalidates all lost keys"));

        List<String> adminLines = GuiManager.buildPaymentConfirmPreviewLines(
                "Sedan",
                "Plate Style",
                "Classic Dark",
                "VIP Gold",
                "$750.00",
                "$0.00",
                true,
                true,
                null
        );
        String adminJoined = String.join("\n", adminLines);
        assertTrue(adminJoined.contains("Free (Admin)"));
        assertFalse(adminJoined.contains("Your Balance"));

        // Verify free vs paid defaults for cosmetic enums
        assertEquals(0.0, com.cityvehicles.model.UnderglowPreset.OFF.defaultPrice(), 0.001);
        assertEquals(500.0, com.cityvehicles.model.UnderglowPreset.CYAN.defaultPrice(), 0.001);
        assertEquals(1000.0, com.cityvehicles.model.UnderglowPreset.RAINBOW.defaultPrice(), 0.001);

        assertEquals(0.0, com.cityvehicles.model.HeadlightTint.WHITE.defaultPrice(), 0.001);
        assertEquals(150.0, com.cityvehicles.model.HeadlightTint.WARM.defaultPrice(), 0.001);
        assertEquals(300.0, com.cityvehicles.model.HeadlightTint.ICE.defaultPrice(), 0.001);

        assertEquals(0.0, com.cityvehicles.model.LicensePlateStyle.CLASSIC.defaultPrice(), 0.001);
        assertEquals(0.0, com.cityvehicles.model.LicensePlateStyle.POLICE.defaultPrice(), 0.001);
        assertEquals(250.0, com.cityvehicles.model.LicensePlateStyle.WHITE.defaultPrice(), 0.001);
        assertEquals(400.0, com.cityvehicles.model.LicensePlateStyle.MIDNIGHT.defaultPrice(), 0.001);
        assertEquals(750.0, com.cityvehicles.model.LicensePlateStyle.GOLD.defaultPrice(), 0.001);
    }
}
