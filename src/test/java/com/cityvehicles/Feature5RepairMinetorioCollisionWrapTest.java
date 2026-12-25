package com.cityvehicles;

import com.cityvehicles.fuel.EvChargerManager;
import com.cityvehicles.interaction.RadioManager;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VipFxWrap;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.repair.RepairManager;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class Feature5RepairMinetorioCollisionWrapTest {

    @TempDir
    Path tempDir;

    private static Player fakePlayer(Set<String> grantedPerms) {
        UUID uid = UUID.randomUUID();
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uid;
                    case "hasPermission" -> {
                        String node = String.valueOf(args[0]);
                        yield grantedPerms.contains(node);
                    }
                    case "isPermissionSet" -> grantedPerms.contains(String.valueOf(args[0]));
                    case "equals" -> args[0] == proxy;
                    case "hashCode" -> uid.hashCode();
                    default -> null;
                }
        );
    }

    private static World fakeWorld(String name) {
        return (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[]{World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "equals" -> args[0] == proxy;
                    case "hashCode" -> name.hashCode();
                    default -> null;
                }
        );
    }

    @Test
    void testDynamicRepairPartsCostTiersAndMechanicSavings() {
        // 100% healthy -> 0 parts
        var none = RepairManager.computeRepairCost(250_000, 100, 100, 100, 100, RepairManager.RepairTarget.DYNAMIC_FULL, false);
        assertTrue(none.isEmpty());

        // Non-mechanic already at 50% cap -> 0 parts
        var t1AtCap = RepairManager.computeRepairCost(15_000, 50, 50, 50, 50, RepairManager.RepairTarget.DYNAMIC_FULL, false);
        assertTrue(t1AtCap.isEmpty());

        // Tier 1 (<30k) below 50% -> basic spare parts only
        var t1 = RepairManager.computeRepairCost(15_000, 20, 20, 20, 20, RepairManager.RepairTarget.DYNAMIC_FULL, false);
        assertTrue(t1.basicParts() > 0);
        assertEquals(0, t1.advancedParts());

        // Tier 2 (30k-120k) -> mix of basic + advanced
        var t2 = RepairManager.computeRepairCost(60_000, 10, 15, 25, 30, RepairManager.RepairTarget.DYNAMIC_FULL, false);
        assertTrue(t2.basicParts() > 0);
        assertTrue(t2.advancedParts() > 0);

        // Tier 3 (>120k) -> heavier advanced spare parts; mechanics pay the same parts rate (speed 2x, cap 100%)
        var t3 = RepairManager.computeRepairCost(350_000, 0, 0, 0, 0, RepairManager.RepairTarget.DYNAMIC_FULL, true);
        var t3Same = RepairManager.computeRepairCost(350_000, 0, 0, 0, 0, RepairManager.RepairTarget.DYNAMIC_FULL, 100.0);
        assertTrue(t3.advancedParts() >= t2.advancedParts());
        assertEquals(t3, t3Same);
    }

    @Test
    void testPersistentSpawnDefaultAndZeroPercentSubsystems() {
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", UUID.randomUUID());
        assertTrue(ov.isPersistentSpawn(), "Vehicles must stay spawned on logout by default for tow/impound RP");

        ov.setComponentHealthRaw(0.05, 80.0, 100.0, 100.0);
        ov.syncOverallHealth(200.0);
        assertTrue(ov.isBroken(), "Dead engine (<=0.1%) must mark vehicle broken");

        ov.setComponentHealthRaw(100.0, 0.05, 100.0, 100.0);
        ov.syncOverallHealth(200.0);
        assertTrue(ov.isBroken(), "Totaled body (<=0.1%) must mark vehicle broken");

        ov.setComponentHealthRaw(100.0, 100.0, 100.0, 0.0);
        ov.syncOverallHealth(200.0, 0.50, 0.25, 0.15, 0.10);
        assertEquals(180.0, ov.getCurrentHealth(), 0.01);

        // Dead battery disables radio on cars
        World w = fakeWorld("city");
        VehicleTemplate carTpl = new VehicleTemplate("cv_sedan", "Sedan", VehicleCategory.CAR,
                VehicleStatSpec.defaultForCategory(VehicleCategory.CAR),
                List.of(new SeatSpec("driver", 0, true, 0, 0.5, 0, 0f)),
                List.of(), 20_000.0, true, 27, Material.MINECART, null, null, new VisualSpec.ItemParts(List.of()));
        ov.setActiveRadioStation("custom_nbs");
        ActiveVehicle activeCar = new ActiveVehicle(ov, carTpl, new Location(w, 0, 64, 0));
        activeCar.getSeatedPlayers().put(0, UUID.randomUUID());
        assertFalse(RadioManager.shouldPlayVehicleRadio(activeCar), "Dead battery must kill car radio");
        ov.setBatteryHealth(50.0);
        assertTrue(RadioManager.shouldPlayVehicleRadio(activeCar));
    }

    @Test
    void testMinetorioGasolineLoreParsing() {
        assertEquals(50.0, VehicleItemManager.parseGasolineLitersFromLore(List.of("Type: gasoline", "Amount: 50.0L")), 1e-6);
        assertEquals(25.5, VehicleItemManager.parseGasolineLitersFromLore(List.of("amount: 25.5l")), 1e-6);
        assertEquals(50.0, VehicleItemManager.parseGasolineLitersFromLore(List.of("No liter label")), 1e-6);
    }

    @Test
    void testEvChargerPersistenceAndProximity() {
        EvChargerManager mgr = new EvChargerManager(tempDir, null);
        mgr.addCharger("city", 10, 64, 20, 5.0);

        assertTrue(mgr.findChargerInRange("city", 12.0, 64.5, 21.0).isPresent());
        assertFalse(mgr.findChargerInRange("city", 25.0, 64.5, 21.0).isPresent());
        assertFalse(mgr.findChargerInRange("other", 10.5, 64.5, 20.5).isPresent());

        EvChargerManager reloaded = new EvChargerManager(tempDir, null);
        reloaded.load();
        assertEquals(1, reloaded.getAllChargers().size());
        assertTrue(reloaded.findChargerInRange("city", 10.5, 64.5, 20.5).isPresent());
    }

    @Test
    void testArtistPermissionAndIndividualWrapResearchNodes() {
        Player regular = fakePlayer(Set.of());
        Player artist = fakePlayer(Set.of(CityPermissions.ARTIST));
        Player legacyPaint = fakePlayer(Set.of(CityPermissions.PAINT));
        Player admin = fakePlayer(Set.of(CityPermissions.ADMIN));

        assertFalse(CityPermissions.canPaintVehicle(regular));
        assertTrue(CityPermissions.canPaintVehicle(artist));
        assertTrue(CityPermissions.canPaintVehicle(legacyPaint));
        assertTrue(CityPermissions.canPaintVehicle(admin));

        assertFalse(CityPermissions.canUseVipFx(regular, "kitty"));
        Player kittyResearched = fakePlayer(Set.of(CityPermissions.wrapResearchNode("kitty")));
        assertTrue(CityPermissions.canUseVipFx(kittyResearched, "kitty"));
        assertFalse(CityPermissions.canUseVipFx(kittyResearched, "galaxy"));
    }

    @Test
    void testConfigPluginYmlAndMinetorioTechYml() throws Exception {
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(Path.of("src/main/resources/config.yml").toFile());
        assertEquals(0, cfg.getInt("limits.idle-despawn-minutes", -1));
        assertEquals(0, cfg.getInt("limits.store-on-quit-minutes", -1));
        assertTrue(cfg.getBoolean("physics.collisions.car-vs-car-enabled", false));
        assertTrue(cfg.getBoolean("physics.collisions.pedestrian-trample-damage", false));
        assertTrue(cfg.getBoolean("physics.collisions.pedestrian-knockback", false));
        assertTrue(cfg.getBoolean("physics.collisions.pedestrian-players-only", false));
        assertFalse(cfg.getBoolean("repair.allow-gui-instant-service", true));
        assertTrue(cfg.getBoolean("fuel.require-minetorio-gasoline", false));
        assertTrue(cfg.getBoolean("wraps.require-consumable-item", false));

        YamlConfiguration pluginYml = YamlConfiguration.loadConfiguration(Path.of("src/main/resources/plugin.yml").toFile());
        assertTrue(pluginYml.getStringList("softdepend").contains("Minetorio"));
        String pluginYmlRaw = java.nio.file.Files.readString(Path.of("src/main/resources/plugin.yml"));
        assertTrue(pluginYmlRaw.contains("cityvehicles.artist:\n    description: Authorized automotive artist allowed to repaint any unlocked vehicle\n    default: op"));
        assertTrue(pluginYmlRaw.contains("cityvehicles.paint:\n    description: Repaint vehicles via /cv paint, Garage swatches, or Paint Spray Gun (legacy alias for artist)\n    default: op"));
        for (String id : VipFxWrap.allIds()) {
            assertTrue(pluginYmlRaw.contains("cityvehicles.wrap.research." + id + ":"), "Missing wrap research node in plugin.yml: " + id);
        }

        YamlConfiguration techYml = YamlConfiguration.loadConfiguration(Path.of("docs/minetorio_cityvehicles_tech.yml").toFile());
        for (String id : VipFxWrap.allIds()) {
            String entryKey = "cv_wrap_" + id;
            assertNotNull(techYml.getConfigurationSection(entryKey), "Missing Minetorio tech entry: " + entryKey);
            assertTrue(techYml.getStringList(entryKey + ".Permission Rewards").contains("cityvehicles.wrap.research." + id));
        }
    }
}
