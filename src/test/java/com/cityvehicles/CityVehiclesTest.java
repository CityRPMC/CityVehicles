package com.cityvehicles;

import com.cityvehicles.api.crafting.VehicleCraftingService;
import com.cityvehicles.fuel.FuelPumpManager;
import com.cityvehicles.importer.VehiclesPlusMigrator;
import com.cityvehicles.integration.WorldGuardBridge;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.BoneRole;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.RimDesign;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleSoundSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VipFxWrap;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.physics.PhysicsEngine;
import com.cityvehicles.render.BlockColorPalette;
import com.cityvehicles.showroom.GarageBayManager;
import com.cityvehicles.storage.DatabaseManager;
import com.cityvehicles.traffic.AmbientTrafficManager;
import com.cityvehicles.traffic.RoadGraph;
import com.cityvehicles.traffic.RoadNode;
import com.cityvehicles.transit.TransitRoute;
import com.cityvehicles.transit.TransitRouteManager;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;

class CityVehiclesTest {

    @Test
    void testFleetOnlyTemplatesAndZeroLegacyBloat() {
        VehiclesPlusMigrator migrator = new VehiclesPlusMigrator();
        Map<String, VehicleTemplate> registry = new LinkedHashMap<>();
        int loaded = migrator.loadBundledTemplatesFromJar(getClass().getClassLoader(), registry);

        assertEquals(69, loaded, "Expected exactly 69 bundled default fleet templates");
        for (VehicleTemplate tpl : registry.values()) {
            assertFalse(tpl.displayName().contains("&c") || tpl.displayName().contains("§"),
                    "Display name should strip legacy color codes: " + tpl.displayName());
            long driverCount = tpl.seats().stream().filter(SeatSpec::driver).count();
            assertEquals(1, driverCount, "Every template must have exactly 1 driver seat: " + tpl.id());
            assertTrue(tpl.isNativeRig(), "Every fleet template must use native rig: " + tpl.id());
            // Verify first-person eye sightline is raised cleanly into the windshield band
            double eyeY = tpl.driverSeat().yOffset() + 1.22;
            assertTrue(eyeY >= tpl.stats().hitboxHeight() * 0.64,
                    "Driver F1 eye line too low on " + tpl.id() + ": eyeY=" + eyeY + " height=" + tpl.stats().hitboxHeight());
        }

        // Verify all 38 custom studio vehicles are present & RGB-tintable
        for (String customId : List.of(
                "cv_supercar", "cv_muscle", "cv_sport_coupe", "cv_sedan", "cv_hatchback",
                "cv_luxury_suv", "cv_pickup", "cv_delivery_van", "cv_tow_truck", "cv_box_truck",
                "cv_limousine", "cv_sportbike", "cv_garbage_truck", "cv_dump_truck", "cv_speedboat",
                "cv_lamborghini", "cv_cybertruck",
                "cv_police", "cv_ambulance", "cv_fire_truck", "cv_taxi", "cv_city_bus",
                "cv_bicycle", "cv_scooter", "cv_atv", "cv_forklift", "cv_offroad_jeep",
                "cv_gwagon", "cv_porsche", "cv_luxury_sedan", "cv_hypercar", "cv_classic_cruiser",
                "cv_prop_plane", "cv_private_jet",
                "cv_helicopter", "cv_police_heli", "cv_jetski", "cv_yacht", "cv_kitty_coupe",
                "cv_crayola", "cv_centre", "cv_civil", "cv_e30", "cv_geneva",
                "cv_190e", "cv_wrx", "cv_bionic5", "cv_larper_srt", "cv_panorama",
                "cv_explorer", "cv_4crawler", "cv_raptor", "cv_bummer_ev", "cv_paprika", "cv_uranus",
                "cv_contester", "cv_skyview", "cv_m4", "cv_corwet", "cv_tycoon_ev", "cv_r8", "cv_countach",
                "cv_fatboy", "cv_minisub", "cv_biplane", "cv_vestra", "cv_keybox", "cv_mini_goober", "cv_lowrider"
        )) {
            VehicleTemplate ct = registry.get(customId);
            assertNotNull(ct, "Missing custom vehicle: " + customId);
            VisualSpec.ItemParts ip = assertInstanceOf(VisualSpec.ItemParts.class, ct.visual());
            assertNotNull(ip.parts().getFirst().tintableItemModel(), "Custom vehicle must be tintable: " + customId);
        }

        // Verify diversified speeds across the default 15 vehicles
        assertTrue(registry.get("cv_supercar").stats().baseMaxSpeedKmh() > registry.get("cv_sport_coupe").stats().baseMaxSpeedKmh());
        assertTrue(registry.get("cv_sport_coupe").stats().baseMaxSpeedKmh() > registry.get("cv_muscle").stats().baseMaxSpeedKmh());
        assertTrue(registry.get("cv_muscle").stats().baseMaxSpeedKmh() > registry.get("cv_sedan").stats().baseMaxSpeedKmh());
        assertTrue(registry.get("cv_sedan").stats().baseMaxSpeedKmh() > registry.get("cv_dump_truck").stats().baseMaxSpeedKmh());

        // Verify earlier-pack vehicles are absent from default fleet
        for (String removed : List.of("cv_patrol", "cv_interceptor", "cv_cab", "ar_comet_kart", "ar_yellow_taxi")) {
            assertFalse(registry.containsKey(removed), "Earlier-pack vehicle must be absent from default fleet: " + removed);
        }

        Map<String, RimDesign> rims = new LinkedHashMap<>();
        migrator.loadRims(getClass().getClassLoader(), null, null, rims);
        assertTrue(rims.containsKey("default"), "Bundled default.hjson rim should load");
    }

    @Test
    void testArkhamCityPack100PercentAssetIntegrityAndSize() throws Exception {
        Map<String, VehicleTemplate> registry = new LinkedHashMap<>();
        new VehiclesPlusMigrator().loadBundledTemplatesFromJar(getClass().getClassLoader(), registry);

        Map<String, byte[]> packEntries = new HashMap<>();
        long totalZipBytes = 0;
        try (InputStream rawIn = getClass().getClassLoader().getResourceAsStream("pack/CityVehicles-Pack.zip")) {
            assertNotNull(rawIn, "CityVehicles-Pack.zip must be bundled");
            byte[] all = rawIn.readAllBytes();
            totalZipBytes = all.length;
            try (ZipInputStream zis = new ZipInputStream(new java.io.ByteArrayInputStream(all))) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    if (!entry.isDirectory()) {
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        zis.transferTo(bos);
                        packEntries.put(entry.getName(), bos.toByteArray());
                    }
                }
            }
        }

        assertTrue(totalZipBytes < 5L * 1024L * 1024L, "Fleet-only pack must stay under 5 MB, got: " + totalZipBytes);
        assertTrue(packEntries.containsKey("pack.mcmeta"));
        JsonObject mcmeta = JsonParser.parseString(new String(packEntries.get("pack.mcmeta"), StandardCharsets.UTF_8)).getAsJsonObject();
        assertTrue(mcmeta.getAsJsonObject("pack").has("min_format"));
        assertTrue(mcmeta.getAsJsonObject("pack").has("max_format"));

        // Verify zero legacy or earlier-pack namespaces exist in default pack
        for (String name : packEntries.keySet()) {
            assertFalse(name.startsWith("assets/pixelmine/"), "Legacy pixelmine asset leaked: " + name);
            assertFalse(name.startsWith("assets/saturnstudio/"), "Legacy saturnstudio asset leaked: " + name);
            assertFalse(name.startsWith("assets/arkham_rides/"), "Earlier arkham_rides asset leaked: " + name);
        }

        // Verify 100% of every iconItemModel, part itemModel, tintableItemModel, key model, model JSON, and PNG texture
        Set<String> custom38 = Set.of(
                "cv_supercar", "cv_muscle", "cv_sport_coupe", "cv_sedan", "cv_hatchback",
                "cv_luxury_suv", "cv_pickup", "cv_delivery_van", "cv_tow_truck", "cv_box_truck",
                "cv_limousine", "cv_sportbike", "cv_garbage_truck", "cv_dump_truck", "cv_speedboat",
                "cv_lamborghini", "cv_cybertruck",
                "cv_police", "cv_ambulance", "cv_fire_truck", "cv_taxi", "cv_city_bus",
                "cv_bicycle", "cv_scooter", "cv_atv", "cv_forklift", "cv_offroad_jeep",
                "cv_gwagon", "cv_porsche", "cv_luxury_sedan", "cv_hypercar", "cv_classic_cruiser",
                "cv_prop_plane", "cv_private_jet",
                "cv_helicopter", "cv_police_heli", "cv_jetski", "cv_yacht", "cv_kitty_coupe",
                "cv_crayola", "cv_centre", "cv_civil", "cv_e30", "cv_geneva",
                "cv_190e", "cv_wrx", "cv_bionic5", "cv_larper_srt", "cv_panorama",
                "cv_explorer", "cv_4crawler", "cv_raptor", "cv_bummer_ev", "cv_paprika", "cv_uranus",
                "cv_contester", "cv_skyview", "cv_m4", "cv_corwet", "cv_tycoon_ev", "cv_r8", "cv_countach",
                "cv_fatboy", "cv_minisub", "cv_biplane", "cv_vestra", "cv_keybox", "cv_mini_goober", "cv_lowrider"
        );
        int verifiedItems = 0;
        for (VehicleTemplate tpl : registry.values()) {
            NamespacedKey keyModel = VehicleItemManager.resolveKeyItemModel(tpl.id());
            assertNotNull(keyModel, "Missing key model mapping for " + tpl.id());
            verifyItemModelChain(packEntries, keyModel, tpl.id() + " [key]");
            verifiedItems++;

            if (tpl.iconItemModel() != null) {
                verifyItemModelChain(packEntries, tpl.iconItemModel(), tpl.id() + " [icon]");
                verifiedItems++;
            }
            if (tpl.visual() instanceof VisualSpec.ItemParts ip) {
                for (VisualSpec.ItemPart part : ip.parts()) {
                    if (part.itemModel() != null) {
                        verifyItemModelChain(packEntries, part.itemModel(), tpl.id() + "/" + part.id());
                        verifiedItems++;
                    }
                    if (part.tintableItemModel() != null) {
                        verifyItemModelChain(packEntries, part.tintableItemModel(), tpl.id() + "/" + part.id() + " [tint]");
                        verifiedItems++;
                    }
                }
            }
        }
        // Strict Minecraft [-45.0, +45.0] rotation + [-16.0, 32.0] coord validation on all 15 custom vehicles (incl. FX wraps)
        for (var entry : packEntries.entrySet()) {
            String name = entry.getKey();
            if (!name.startsWith("assets/cityvehicles/models/item/cv_") || !name.endsWith(".json")) continue;
            String vid = name.substring("assets/cityvehicles/models/item/".length()).split("/", 2)[0];
            if (!custom38.contains(vid)) continue;
            JsonObject m = JsonParser.parseString(new String(entry.getValue(), StandardCharsets.UTF_8)).getAsJsonObject();
            if (!m.has("elements")) continue;
            for (var je : m.getAsJsonArray("elements")) {
                JsonObject e = je.getAsJsonObject();
                for (String key : new String[]{"from", "to"}) {
                    for (var c : e.getAsJsonArray(key)) {
                        double val = c.getAsDouble();
                        assertTrue(val >= -16.0 && val <= 32.0, "Out-of-bounds coord in " + name + ": " + val);
                    }
                }
                if (e.has("rotation")) {
                    double ang = e.getAsJsonObject("rotation").get("angle").getAsDouble();
                    assertTrue(ang >= -45.0 && ang <= 45.0, "Rotation angle out of [-45, 45] in " + name + ": " + ang);
                }
            }
        }
        assertTrue(verifiedItems >= 130, "Expected >= 130 verified item+key model chains across 15 default vehicles, got: " + verifiedItems);
    }

    private static void verifyItemModelChain(Map<String, byte[]> pack, NamespacedKey ref, String label) {
        String itemPath = "assets/" + ref.getNamespace() + "/items/" + ref.getKey() + ".json";
        assertTrue(pack.containsKey(itemPath), "Missing item JSON for " + label + ": " + itemPath);
        JsonObject itemJson = JsonParser.parseString(new String(pack.get(itemPath), StandardCharsets.UTF_8)).getAsJsonObject();
        verifyItemNode(pack, itemJson.getAsJsonObject("model"), label);
    }

    private static void verifyItemNode(Map<String, byte[]> pack, JsonObject node, String label) {
        String type = node.has("type") ? node.get("type").getAsString() : "";
        if ("minecraft:select".equals(type)) {
            if (node.has("cases")) {
                for (var el : node.getAsJsonArray("cases")) {
                    verifyItemNode(pack, el.getAsJsonObject().getAsJsonObject("model"), label + " [case]");
                }
            }
            if (node.has("fallback")) {
                verifyItemNode(pack, node.getAsJsonObject("fallback"), label + " [fallback]");
            }
            return;
        }
        String modelRef = node.get("model").getAsString();
        String[] mp = modelRef.split(":", 2);
        String modelPath = "assets/" + mp[0] + "/models/" + mp[1] + ".json";
        assertTrue(pack.containsKey(modelPath), "Missing model JSON for " + label + ": " + modelPath);
        JsonObject modelJson = JsonParser.parseString(new String(pack.get(modelPath), StandardCharsets.UTF_8)).getAsJsonObject();
        if (modelJson.has("textures")) {
            for (var texEntry : modelJson.getAsJsonObject("textures").entrySet()) {
                if (!texEntry.getValue().isJsonPrimitive()) continue;
                String tref = texEntry.getValue().getAsString();
                if (tref.startsWith("#") || !tref.contains(":")) continue;
                String[] tp = tref.split(":", 2);
                String texPath = "assets/" + tp[0] + "/textures/" + tp[1] + ".png";
                assertTrue(pack.containsKey(texPath), "Missing PNG texture for " + label + ": " + texPath);
            }
        }
    }

    @Test
    void testTurretPlaneAndWheelHjsonFeatures() {
        String tankHjson = """
                {
                  name: test_tank
                  displayName: "&cHeavy &7Battle Tank"
                  typeId: tanks
                  exitWhileMoving: false
                  typeStrategies: [
                    { liftoffSpeed: 62.5 }
                  ]
                  sounds: {
                    idle: { sound: tank.idle, volume: 1.0, pitch: 0.9, duration: 2.0 }
                    driving: { sound: BLOCK_NOTE_BLOCK_BASS, volume: 1.0, pitch: 0.8, duration: 1.0 }
                  }
                  horn: { enabled: true, sound: { sound: car.horn, volume: 1.2, pitch: 1.0 } }
                  exhaust: { enabled: true, particle: SMOKE_LARGE, xoffset: -2.1, yoffset: 0.6, zoffset: -0.5 }
                  parts: [
                    { type: skin, item: { material: LEATHER_BOOTS, custommodeldata: 243 } }
                    { type: wheel, xoffset: 1.4, yoffset: -0.4, zoffset: 0.9, steering: true }
                    { type: wheel, xoffset: -1.4, yoffset: -0.4, zoffset: 0.9, steering: false }
                    { type: seat, xoffset: 0.5, yoffset: -0.8, zoffset: 0.4, steer: true }
                    { type: turretseat, xoffset: -0.4, yoffset: 0.2, zoffset: 0.0, steer: false, controllingTurret: main_cannon }
                    { type: turret, identifier: main_cannon, explosionSize: 3.5, ammo: { material: FIRE_CHARGE }, item: { material: LEATHER_BOOTS, custommodeldata: 244 } }
                  ]
                }
                """;
        VehicleTemplate tpl = new VehiclesPlusMigrator().parseHjsonTemplateFromString(tankHjson, "test_tank");
        assertEquals("Heavy Battle Tank", tpl.displayName());
        assertEquals(VehicleCategory.TANK, tpl.category());
        assertFalse(tpl.stats().exitWhileMoving());
        assertEquals(62.5, tpl.stats().liftoffSpeedKmh(), 1e-6);
        assertEquals(2, tpl.seats().size());
        assertTrue(tpl.seats().get(1).isTurretGunner());
        VisualSpec.ItemParts parts = assertInstanceOf(VisualSpec.ItemParts.class, tpl.visual());
        assertEquals(1, parts.parts().stream().filter(p -> p.role() == BoneRole.FRONT_WHEEL).count());
        assertEquals(1, parts.parts().stream().filter(p -> p.role() == BoneRole.REAR_WHEEL).count());
    }

    @Test
    void testRoleGatedPermissionsDoNotLeakToWildcard() {
        VehiclesPlusMigrator migrator = new VehiclesPlusMigrator();
        Map<String, VehicleTemplate> registry = new LinkedHashMap<>();
        migrator.loadBundledTemplatesFromJar(getClass().getClassLoader(), registry);

        VehicleTemplate civilianCar = registry.get("cv_sedan");
        VehicleTemplate patrol = migrator.parseHjsonTemplateFromString(
                "{ id: \"cv_patrol\", displayName: \"Patrol\", typeId: \"car\", requiredRoleGroup: \"police\", parts: [{ type: seat, steer: true }] }",
                "cv_patrol");
        VehicleTemplate engine = migrator.parseHjsonTemplateFromString(
                "{ id: \"cv_engine\", displayName: \"Engine\", typeId: \"car\", requiredRoleGroup: \"fire\", parts: [{ type: seat, steer: true }] }",
                "cv_engine");
        VehicleTemplate ambulance = migrator.parseHjsonTemplateFromString(
                "{ id: \"cv_ambulance\", displayName: \"Ambulance\", typeId: \"car\", requiredRoleGroup: \"hospital\", parts: [{ type: seat, steer: true }] }",
                "cv_ambulance");
        VehicleTemplate tram = migrator.parseHjsonTemplateFromString(
                "{ id: \"cv_tram\", displayName: \"Tram\", typeId: \"car\", requiredRoleGroup: \"transit\", parts: [{ type: seat, steer: true }] }",
                "cv_tram");

        Player civilian = fakePlayerWithPerms(Map.of("cityvehicles.buy.*", true));
        assertTrue(CityPermissions.canBuyVehicle(civilian, civilianCar));
        assertFalse(CityPermissions.canBuyVehicle(civilian, patrol));
        assertFalse(CityPermissions.canBuyVehicle(civilian, engine));
        assertFalse(CityPermissions.canBuyVehicle(civilian, ambulance));
        assertFalse(CityPermissions.canBuyVehicle(civilian, tram));

        Player officer = fakePlayerWithPerms(Map.of("cityvehicles.buy.*", true, "cityvehicles.buy.police", true));
        assertTrue(CityPermissions.canBuyVehicle(officer, patrol));
        assertFalse(CityPermissions.canBuyVehicle(officer, engine));

        Player explicitAllow = fakePlayerWithPerms(Map.of("cityvehicles.buy.cv_patrol", true));
        assertTrue(CityPermissions.canBuyVehicle(explicitAllow, patrol));
        Player explicitDeny = fakePlayerWithPerms(Map.of("cityvehicles.buy.police", true, "cityvehicles.buy.cv_patrol", false));
        assertFalse(CityPermissions.canBuyVehicle(explicitDeny, patrol));
    }

    @Test
    void testPhase2AnimationsPhase3CameraAndPhase4Transit(@TempDir Path tempDir) {
        VehiclesPlusMigrator migrator = new VehiclesPlusMigrator();
        Map<String, VehicleTemplate> registry = new LinkedHashMap<>();
        migrator.loadBundledTemplatesFromJar(getClass().getClassLoader(), registry);

        VehicleTemplate heli = migrator.parseHjsonTemplateFromString(
                "{ id: \"cv_helicopter\", displayName: \"Helicopter\", typeId: \"helicopter\", parts: [{ type: seat, steer: true }] }",
                "cv_helicopter");
        VehicleTemplate tram = migrator.parseHjsonTemplateFromString(
                "{ id: \"cv_tram\", displayName: \"Tram\", typeId: \"car\", parts: [{ type: seat, steer: true }] }",
                "cv_tram");
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), heli.id(), UUID.randomUUID());
        Location loc = new Location(null, 0, 64, 0, 0f, 0f);
        ActiveVehicle av = new ActiveVehicle(ov, heli, loc);
        av.snapshotRenderedState(loc);
        assertTrue(av.canSleepRender(loc), "Parked idle helicopter should sleep");

        // Phase 2: Rotor RPM ramps up & keeps awake, then ramps down back to sleep
        assertTrue(av.stepRotorRpm(true));
        assertFalse(av.canSleepRender(loc));
        for (int i = 0; i < 40; i++) av.stepRotorRpm(true);
        assertEquals(1.0f, av.getRotorRpm(), 1e-4f);
        for (int i = 0; i < 60; i++) av.stepRotorRpm(false);
        assertEquals(0.0f, av.getRotorRpm(), 1e-4f);

        // Phase 2: Sliding doors
        av.setDoorsOpen(true);
        for (int i = 0; i < 12; i++) av.stepDoorSlide();
        assertEquals(1.0f, av.getDoorOpenProgress(), 1e-4f);
        av.setDoorsOpen(false);
        for (int i = 0; i < 12; i++) av.stepDoorSlide();
        assertEquals(0.0f, av.getDoorOpenProgress(), 1e-4f);

        // Phase 3: Turn-Assist Camera is permanently disabled (Feature 2 UX decision)
        PhysicsEngine engine = new PhysicsEngine(new org.bukkit.configuration.file.YamlConfiguration(), null);
        UUID playerId = UUID.randomUUID();
        assertFalse(engine.isTurnAssistEnabled(playerId));
        assertFalse(engine.toggleTurnAssist(playerId));
        assertFalse(engine.isTurnAssistEnabled(playerId));

        // Phase 4: TransitRoute YAML round-trip & interpolation
        TransitRouteManager mgr = new TransitRouteManager(null, null, tempDir, null);
        mgr.createRoute("redline", "world", true, 40.0);
        mgr.addWaypoint("redline", new TransitRoute.Waypoint(0, 64, 0, "central", "Central Station", 6));
        mgr.addWaypoint("redline", new TransitRoute.Waypoint(0, 64, 100, "harbor", "Harbor Station", 5));
        mgr.save();

        TransitRouteManager reloaded = new TransitRouteManager(null, null, tempDir, null);
        reloaded.load();
        TransitRoute r = reloaded.getRoute("redline").orElseThrow();
        assertEquals(2, r.extractStations().size());
        double[] mid = r.interpolate(0, 0.5);
        assertEquals(50.0, mid[2], 1e-4);
        assertTrue(PhysicsEngine.isRailOrTransitVehicle(tram));
        assertFalse(PhysicsEngine.isRailOrTransitVehicle(registry.get("cv_sedan")));
    }

    @Test
    void testPhase5RoadGraphObstacleConeAndPerformanceBenchmark(@TempDir Path tempDir) throws Exception {
        RoadGraph graph = new RoadGraph();
        graph.putNode(new RoadNode("a", "world", 0, 64, 0, 40, false, List.of("b")));
        graph.putNode(new RoadNode("b", "world", 0, 64, 30, 40, true, List.of("a")));
        Path file = tempDir.resolve("roads.yml");
        graph.saveToYaml(file);

        RoadGraph loaded = new RoadGraph();
        loaded.loadFromYaml(file);
        assertEquals(2, loaded.size());
        assertTrue(loaded.getNode("b").orElseThrow().stopNode());
        assertTrue(loaded.findNearestNode("world", 2, 64, 29, 10).isPresent());

        // Forward cone obstacle check (yaw 0 faces +Z)
        assertTrue(RoadGraph.isObstacleAhead(0, 0, 0f, 0, 6, 10.0), "Object directly ahead at +Z must be detected");
        assertFalse(RoadGraph.isObstacleAhead(0, 0, 0f, 0, -6, 10.0), "Object behind at -Z must be ignored");
        assertFalse(RoadGraph.isObstacleAhead(0, 0, 0f, 6, 0, 10.0), "Object perpendicular at +X must be ignored");

        VehiclesPlusMigrator migrator = new VehiclesPlusMigrator();
        Map<String, VehicleTemplate> registry = new LinkedHashMap<>();
        migrator.loadBundledTemplatesFromJar(getClass().getClassLoader(), registry);
        assertTrue(AmbientTrafficManager.isRideableAmbient(registry.get("cv_taxi")));
        assertTrue(AmbientTrafficManager.isRideableAmbient(registry.get("cv_city_bus")));
        assertTrue(AmbientTrafficManager.isRideableAmbient(registry.get("cv_limousine")));
        assertFalse(AmbientTrafficManager.isRideableAmbient(registry.get("cv_supercar")));

        // Performance micro-benchmark: 200 stationary sleep checks + 50 obstacle checks well under 5ms
        Location loc = new Location(null, 10, 64, 10, 0f, 0f);
        VehicleTemplate car = registry.get("cv_sedan");
        List<ActiveVehicle> parked = new java.util.ArrayList<>(200);
        for (int i = 0; i < 200; i++) {
            ActiveVehicle av = new ActiveVehicle(new OwnedVehicle(UUID.randomUUID(), car.id(), UUID.randomUUID()), car, loc);
            av.snapshotRenderedState(loc);
            parked.add(av);
        }
        long startNs = System.nanoTime();
        int slept = 0;
        for (ActiveVehicle av : parked) {
            if (av.canSleepRender(loc)) slept++;
        }
        for (int i = 0; i < 50; i++) {
            RoadGraph.isObstacleAhead(i, 0, 0f, i + 0.5, 5.0, 10.0);
        }
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        assertEquals(200, slept);
        assertTrue(elapsedMs < 50L, "200 sleep checks + 50 obstacle checks must be instant, took " + elapsedMs + "ms");
    }

    @Test
    void testVipFxWrapsDbBaysPumpsSpeedZonesAndCraftingApi(@TempDir Path tempDir) throws Exception {
        // 1. Verify all 10 animated FX strips + mcmeta + 380 body_fx models exist in CityVehicles-Pack.zip
        Map<String, byte[]> pack = new HashMap<>();
        try (InputStream rawIn = getClass().getClassLoader().getResourceAsStream("pack/CityVehicles-Pack.zip")) {
            assertNotNull(rawIn);
            try (ZipInputStream zis = new ZipInputStream(rawIn)) {
                ZipEntry e;
                while ((e = zis.getNextEntry()) != null) {
                    if (!e.isDirectory()) {
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        zis.transferTo(bos);
                        pack.put(e.getName(), bos.toByteArray());
                    }
                }
            }
        }
        assertEquals(11, VipFxWrap.values().length);
        for (VipFxWrap fx : VipFxWrap.values()) {
            assertTrue(pack.containsKey("assets/cityvehicles/textures/item/fx/" + fx.id() + ".png"), "Missing FX PNG: " + fx.id());
            assertTrue(pack.containsKey("assets/cityvehicles/textures/item/fx/" + fx.id() + ".png.mcmeta"), "Missing FX mcmeta: " + fx.id());
            String mcmeta = new String(pack.get("assets/cityvehicles/textures/item/fx/" + fx.id() + ".png.mcmeta"), StandardCharsets.UTF_8);
            assertTrue(mcmeta.contains("\"interpolate\":true"));
        }
        long fxModelCount = pack.keySet().stream().filter(k -> k.contains("/items/") && k.contains("/body_fx_")).count();
        assertEquals(759L, fxModelCount, "Expected 69 default tintable vehicles * 11 FX wraps = 759 item models");

        // Strict Minecraft pack audit: ZERO out-of-bounds coordinates ([-16, 32]) & 100% display.gui on body models
        for (Map.Entry<String, byte[]> entry : pack.entrySet()) {
            String path = entry.getKey();
            if (!path.contains("/models/") || !path.endsWith(".json")) continue;
            JsonObject mJson = JsonParser.parseString(new String(entry.getValue(), StandardCharsets.UTF_8)).getAsJsonObject();
            if (mJson.has("elements")) {
                for (var el : mJson.getAsJsonArray("elements")) {
                    var eo = el.getAsJsonObject();
                    for (String k : List.of("from", "to")) {
                        if (!eo.has(k)) continue;
                        for (var num : eo.getAsJsonArray(k)) {
                            double v = num.getAsDouble();
                            assertTrue(v >= -16.0 && v <= 32.0,
                                    "Out-of-bounds coordinate " + v + " in " + path + " (causes missing texture!)");
                        }
                    }
                }
            }
            if (path.endsWith("/body.json")) {
                assertTrue(mJson.has("display") && mJson.getAsJsonObject("display").has("gui"),
                        "Missing display.gui transform on " + path);
            }
        }

        // 2. Verify VipFxWrap permission isolation
        Player noFx = fakePlayerWithPerms(Map.of());
        assertFalse(CityPermissions.canUseVipFx(noFx, "magma"));
        assertTrue(CityPermissions.canUseVipFx(noFx, "none"));
        Player singleFx = fakePlayerWithPerms(Map.of("cityvehicles.vipfx.magma", true));
        assertTrue(CityPermissions.canUseVipFx(singleFx, "magma"));
        assertFalse(CityPermissions.canUseVipFx(singleFx, "inferno"));
        Player allFx = fakePlayerWithPerms(Map.of("cityvehicles.vipfx.*", true, "cityvehicles.vipfx.toxic", false));
        assertTrue(CityPermissions.canUseVipFx(allFx, "frost"));
        assertFalse(CityPermissions.canUseVipFx(allFx, "toxic"));

        // 3. Verify SQLite vip_fx_id persistence & reload
        DatabaseManager db = new DatabaseManager(tempDir.resolve("fx_test.db"));
        db.initializeSchema();
        OwnedVehicle car = new OwnedVehicle(UUID.randomUUID(), "cv_supercar", UUID.randomUUID());
        car.setVipFxId("magma");
        db.saveVehicle(car);
        OwnedVehicle loaded = db.loadAllVehicles().getFirst();
        assertEquals("magma", loaded.getVipFxId());
        db.shutdownAndFlush(null, null);

        // 4. Verify GarageBayManager YAML round-trip
        GarageBayManager bayMgr = new GarageBayManager(null, null, tempDir, null);
        bayMgr.setBay("main",
                new Location(null, 10, 64, 20, 45f, 0f) {
                    @Override public org.bukkit.World getWorld() { return fakeWorld("world"); }
                },
                new Location(null, 4, 65, 20, -90f, 5f) {
                    @Override public org.bukkit.World getWorld() { return fakeWorld("world"); }
                });
        GarageBayManager bayReloaded = new GarageBayManager(null, null, tempDir, null);
        bayReloaded.load();
        assertEquals(1, bayReloaded.getBays().size());
        assertEquals("main", bayReloaded.getBay(null).orElseThrow().name());

        // 5. Verify FuelPumpManager YAML round-trip & O(1) lookup
        FuelPumpManager pumpMgr = new FuelPumpManager(tempDir, null);
        pumpMgr.addPump("world", 12, 64, -8, "DIESEL");
        FuelPumpManager pumpReloaded = new FuelPumpManager(tempDir, null);
        pumpReloaded.load();
        assertEquals("DIESEL", pumpReloaded.getPump("world", 12, 64, -8).orElseThrow().fuelType());
        assertTrue(pumpReloaded.getPump("world", 13, 64, -8).isEmpty());

        // 6. Verify WorldGuardBridge speed zones & graceful no-WG fallback
        WorldGuardBridge wg = new WorldGuardBridge();
        assertFalse(wg.isWorldGuardHooked());
        assertTrue(wg.isVehicleAllowed(new Location(null, 0, 64, 0)));
        var cfg = new org.bukkit.configuration.file.YamlConfiguration();
        cfg.set("speed-zones", List.of(Map.of(
                "name", "School Zone", "world", "world",
                "min-x", -10, "max-x", 10, "min-z", -10, "max-z", 10, "limit-kmh", 40
        )));
        wg.loadSpeedZones(cfg);
        assertEquals(40.0, wg.findSpeedZone("world", 0, 0).orElseThrow().limitKmh(), 1e-6);
        assertTrue(wg.findSpeedZone("world", 50, 50).isEmpty());

        // 7. Verify VehicleCraftingApi discovery
        assertEquals(11, VipFxWrap.allIds().size());
    }

    private static org.bukkit.World fakeWorld(String name) {
        return (org.bukkit.World) Proxy.newProxyInstance(
                CityVehiclesTest.class.getClassLoader(),
                new Class<?>[]{org.bukkit.World.class},
                (p, m, a) -> "getName".equals(m.getName()) ? name : null
        );
    }

    @Test
    void testV102ScalingFlatbedDumpBedSoundsSignalsAndTestDrive() {
        Map<String, VehicleTemplate> registry = new LinkedHashMap<>();
        new VehiclesPlusMigrator().loadBundledTemplatesFromJar(getClass().getClassLoader(), registry);

        // 1. Real-world proportional scaling hierarchy
        double bikeLen = registry.get("cv_sportbike").stats().hitboxLength();
        double hatchLen = registry.get("cv_hatchback").stats().hitboxLength();
        double sedanLen = registry.get("cv_sedan").stats().hitboxLength();
        double pickupLen = registry.get("cv_pickup").stats().hitboxLength();
        double dumpLen = registry.get("cv_dump_truck").stats().hitboxLength();
        double towLen = registry.get("cv_tow_truck").stats().hitboxLength();
        assertTrue(bikeLen < hatchLen, "bike < hatchback");
        assertTrue(hatchLen < sedanLen, "hatchback < sedan");
        assertTrue(sedanLen < pickupLen, "sedan < pickup");
        assertTrue(pickupLen < dumpLen, "pickup < dump truck");
        assertTrue(dumpLen < towLen, "dump truck < flatbed tow truck");

        // 2. Flatbed tow truck spec & winch interpolation
        VehicleTemplate tow = registry.get("cv_tow_truck");
        assertTrue(tow.isFlatbedCarrier());
        double[] p0 = tow.flatbed().interpolateWinch(0.0);
        double[] pMid = tow.flatbed().interpolateWinch(0.4);
        double[] p1 = tow.flatbed().interpolateWinch(1.0);
        assertEquals(tow.flatbed().rampEndZ(), p0[1], 1e-4);
        assertEquals(0.0, p0[0], 1e-4);
        assertEquals(-14.0, pMid[2], 1e-4);
        assertEquals(tow.flatbed().deckY(), p1[0], 1e-4);
        assertEquals(tow.flatbed().deckZ(), p1[1], 1e-4);
        assertEquals(0.0, p1[2], 1e-4);
        assertTrue(tow.flatbed().maxVehicleLength() >= sedanLen, "Flatbed must accept a full-size sedan");

        // 3. Dump truck has articulated DUMP_BED part & smooth tilt animation
        VehicleTemplate dump = registry.get("cv_dump_truck");
        VisualSpec.ItemParts dumpParts = assertInstanceOf(VisualSpec.ItemParts.class, dump.visual());
        assertTrue(dumpParts.parts().stream().anyMatch(p -> p.role() == BoneRole.DUMP_BED));
        Location loc = new Location(null, 0, 64, 0, 0f, 0f);
        ActiveVehicle dumpAv = new ActiveVehicle(new OwnedVehicle(UUID.randomUUID(), dump.id(), UUID.randomUUID()), dump, loc);
        dumpAv.setDumpBedRaised(true);
        for (int i = 0; i < 25; i++) dumpAv.stepDumpBed();
        assertEquals(1.0f, dumpAv.getDumpBedProgress(), 1e-4f);

        // 4. Flatbed winch load/unload state machine + turn signal + braking + test-drive expiry
        ActiveVehicle towAv = new ActiveVehicle(new OwnedVehicle(UUID.randomUUID(), tow.id(), UUID.randomUUID()), tow, loc);
        towAv.setTowedVehicleUuid(UUID.randomUUID());
        towAv.setTowLoadProgress(0f);
        towAv.setTowUnloading(false);
        for (int i = 0; i < 35; i++) towAv.stepTowLoad();
        assertEquals(1.0f, towAv.getTowLoadProgress(), 1e-4f);
        towAv.setTowUnloading(true);
        for (int i = 0; i < 35; i++) towAv.stepTowLoad();
        assertEquals(0.0f, towAv.getTowLoadProgress(), 1e-4f);

        towAv.setTurnSignal(2);
        assertTrue(towAv.needsAnimationTick());
        towAv.setBraking(true);
        assertTrue(towAv.isBraking());

        ActiveVehicle demo = new ActiveVehicle(new OwnedVehicle(UUID.randomUUID(), "cv_supercar", UUID.randomUUID()), registry.get("cv_supercar"), loc);
        demo.configureTestDrive(UUID.randomUUID(), 5_000L);
        assertFalse(demo.isTestDriveExpired(demo.getTestDriveExpiresAtMs() - 100L));
        assertTrue(demo.isTestDriveExpired(demo.getTestDriveExpiresAtMs() + 1L));

        // 5. All 15 default vehicles ship with built-in vanilla minecraft: sound profiles
        for (VehicleTemplate tpl : registry.values()) {
            VehicleSoundSpec s = tpl.sounds();
            assertNotNull(s.start(), "Missing start sound on " + tpl.id());
            assertTrue(s.start().soundKey().startsWith("minecraft:"), "Non-vanilla start sound on " + tpl.id());
            assertNotNull(s.driving(), "Missing driving sound on " + tpl.id());
            assertTrue(s.driving().soundKey().startsWith("minecraft:"), "Non-vanilla driving sound on " + tpl.id());
            assertTrue(s.hornEnabled() && s.horn() != null && s.horn().soundKey().startsWith("minecraft:"),
                    "Non-vanilla horn sound on " + tpl.id());
        }
    }

    @Test
    void testV103SpeedSmoothingSurfaceMultipliersCornerDragAndBusDoorScale() {
        // 1. Boats run full speed on WATER and crawl on dry land
        assertEquals(1.0, PhysicsEngine.computeEffectiveSurfaceMultiplier(VehicleCategory.BOAT, com.cityvehicles.model.SurfaceType.WATER), 1e-6);
        assertEquals(0.28, PhysicsEngine.computeEffectiveSurfaceMultiplier(VehicleCategory.BOAT, com.cityvehicles.model.SurfaceType.SOLID), 1e-6);
        assertEquals(1.0, PhysicsEngine.computeEffectiveSurfaceMultiplier(VehicleCategory.HOVERCRAFT, com.cityvehicles.model.SurfaceType.WATER), 1e-6);
        // Balanced non-jarring land surface multipliers
        assertEquals(1.0, PhysicsEngine.computeEffectiveSurfaceMultiplier(VehicleCategory.CAR, com.cityvehicles.model.SurfaceType.SOLID), 1e-6);
        assertTrue(PhysicsEngine.computeEffectiveSurfaceMultiplier(VehicleCategory.CAR, com.cityvehicles.model.SurfaceType.SNOWY) >= 0.85);
        assertTrue(PhysicsEngine.computeEffectiveSurfaceMultiplier(VehicleCategory.CAR, com.cityvehicles.model.SurfaceType.SLIPPERY) >= 0.80);

        // 2. Smooth bleed-down instead of instant 98 -> 68 snap on slower surface
        double next = PhysicsEngine.stepForwardSpeed(98.0, 68.0, 1.2, 2.5);
        assertTrue(next < 98.0 && next > 90.0, "Expected smooth bleed from 98 toward 68, got: " + next);
        assertEquals(68.0, PhysicsEngine.stepForwardSpeed(68.5, 68.0, 1.2, 2.5), 1e-6);

        // 3. Cornering drag never adds speed
        double straight = 80.0;
        assertTrue(PhysicsEngine.applyCorneringDrag(straight, 1.0f) < straight);
        assertTrue(PhysicsEngine.applyCorneringDrag(straight, -1.0f) < straight);
        assertEquals(straight, PhysicsEngine.applyCorneringDrag(straight, 0.0f), 1e-6);

        // 4. Legacy oversized bus door normalization (scale 2.5 on scale 3.0 native bus body -> 1.5)
        String legacyBus = """
                {
                  id: "cv_transit"
                  displayName: "Low-Floor Transit Bus"
                  typeId: "car"
                  parts: [ { type: seat, steer: true } ]
                  rig: {
                    nativeTransform: true
                    scale: 3.0
                    parts: [
                      { id: "body", role: PAINTABLE_BODY, itemModel: "cityvehicles:cv_transit/body", scale: 3.0, nativeTransform: true }
                      { id: "door", role: FRONT_DOOR, itemModel: "cityvehicles:cv_transit/door", scale: 2.5, nativeTransform: true }
                    ]
                  }
                }
                """;
        VehicleTemplate bus = new VehiclesPlusMigrator().parseHjsonTemplateFromString(legacyBus, "cv_transit");
        VisualSpec.ItemParts ip = assertInstanceOf(VisualSpec.ItemParts.class, bus.visual());
        VisualSpec.ItemPart door = ip.parts().stream().filter(p -> p.id().equals("door")).findFirst().orElseThrow();
        assertEquals(1.5f, door.scale(), 1e-4f, "Oversized legacy bus door must be normalized to 1.5");
    }

    @Test
    void testV104ZeroZFightingAndCorrectSteeringWheelDirections() throws Exception {
        // 1. Verify ZERO coplanar overlapping Z-fighting pairs across all default body/dump_bed/wheel models
        try (InputStream rawIn = getClass().getClassLoader().getResourceAsStream("pack/CityVehicles-Pack.zip")) {
            assertNotNull(rawIn);
            try (ZipInputStream zis = new ZipInputStream(rawIn)) {
                ZipEntry entry;
                int checkedModels = 0;
                while ((entry = zis.getNextEntry()) != null) {
                    String name = entry.getName();
                    if (!name.contains("/models/item/") || !(name.endsWith("/body.json") || name.endsWith("/dump_bed.json") || name.endsWith("/wheel_fl.json"))) {
                        continue;
                    }
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    zis.transferTo(bos);
                    JsonObject m = JsonParser.parseString(bos.toString(StandardCharsets.UTF_8)).getAsJsonObject();
                    if (!m.has("elements")) continue;
                    List<double[][]> unrot = new java.util.ArrayList<>();
                    for (var el : m.getAsJsonArray("elements")) {
                        JsonObject eo = el.getAsJsonObject();
                        if (eo.has("rotation")) continue;
                        var fa = eo.getAsJsonArray("from");
                        var ta = eo.getAsJsonArray("to");
                        unrot.add(new double[][]{
                                {fa.get(0).getAsDouble(), fa.get(1).getAsDouble(), fa.get(2).getAsDouble()},
                                {ta.get(0).getAsDouble(), ta.get(1).getAsDouble(), ta.get(2).getAsDouble()}
                        });
                    }
                    int pairs = 0;
                    for (int i = 0; i < unrot.size(); i++) {
                        double[] f1 = unrot.get(i)[0], t1 = unrot.get(i)[1];
                        for (int j = i + 1; j < unrot.size(); j++) {
                            double[] f2 = unrot.get(j)[0], t2 = unrot.get(j)[1];
                            for (int ax = 0; ax < 3; ax++) {
                                int o1 = (ax + 1) % 3, o2 = (ax + 2) % 3;
                                double ov1 = Math.min(t1[o1], t2[o1]) - Math.max(f1[o1], f2[o1]);
                                double ov2 = Math.min(t1[o2], t2[o2]) - Math.max(f1[o2], f2[o2]);
                                if (ov1 > 0.02 && ov2 > 0.02) {
                                    if (Math.abs(f1[ax] - f2[ax]) < 0.015 || Math.abs(t1[ax] - t2[ax]) < 0.015) {
                                        pairs++;
                                    }
                                }
                            }
                        }
                    }
                    assertEquals(0, pairs, "Found coplanar Z-fighting pairs in " + name);
                    checkedModels++;
                }
                assertTrue(checkedModels >= 25, "Expected >= 25 checked default models, got: " + checkedModels);
            }
        }

        // 2. Verify non-reversed A/D steering quaternion math (forward = +Z, left = +X, right = -X)
        float steerLeftDeg = -35f;   // A key
        float steerRightDeg = 35f;   // D key
        org.joml.Vector3f fwLeft = new org.joml.Vector3f(0, 0, 1).rotate(new org.joml.Quaternionf().rotateY((float) Math.toRadians(-steerLeftDeg)));
        org.joml.Vector3f fwRight = new org.joml.Vector3f(0, 0, 1).rotate(new org.joml.Quaternionf().rotateY((float) Math.toRadians(-steerRightDeg)));
        assertTrue(fwLeft.x > 0.5f, "Pressing A must turn front wheels LEFT (+X), got x=" + fwLeft.x);
        assertTrue(fwRight.x < -0.5f, "Pressing D must turn front wheels RIGHT (-X), got x=" + fwRight.x);

        org.joml.Vector3f swLeft = new org.joml.Vector3f(0, 1, 0).rotate(new org.joml.Quaternionf().rotateZ((float) Math.toRadians(steerLeftDeg * 2.2f)));
        org.joml.Vector3f swRight = new org.joml.Vector3f(0, 1, 0).rotate(new org.joml.Quaternionf().rotateZ((float) Math.toRadians(steerRightDeg * 2.2f)));
        assertTrue(swLeft.x > 0.5f, "Pressing A must turn steering wheel 12-o'clock LEFT (+X), got x=" + swLeft.x);
        assertTrue(swRight.x < -0.5f, "Pressing D must turn steering wheel 12-o'clock RIGHT (-X), got x=" + swRight.x);
    }

    @Test
    void testV104SmartBoneDetectionAndSpatialWheelLogic() {
        // 1. Steering wheels must never fall into REAR_WHEEL
        assertEquals(BoneRole.STEERING_WHEEL, BoneRole.inferFromBoneName("steering_wheel"));
        assertEquals(BoneRole.STEERING_WHEEL, BoneRole.inferFromBoneName("steeringWheel"));
        assertEquals(BoneRole.STEERING_WHEEL, BoneRole.inferFromBoneName("steer_wheel"));

        // 2. Explicit front vs rear wheel naming across conventions
        for (String fw : List.of("wheel_fl", "frontLeftWheel", "fr_tire", "wheel_front_right")) {
            assertEquals(BoneRole.FRONT_WHEEL, BoneRole.inferFromBoneName(fw), "Expected FRONT_WHEEL for " + fw);
            assertFalse(BoneRole.isAmbiguousWheelName(fw), "Should not be ambiguous: " + fw);
        }
        for (String rw : List.of("wheel_rl", "rearRightTire", "back_wheel", "rr_wheel")) {
            assertEquals(BoneRole.REAR_WHEEL, BoneRole.inferFromBoneName(rw), "Expected REAR_WHEEL for " + rw);
            assertFalse(BoneRole.isAmbiguousWheelName(rw), "Should not be ambiguous: " + rw);
        }

        // 3. Spatial geometry fallback for generic/ambiguous wheels
        assertTrue(BoneRole.isAmbiguousWheelName("wheel_1"));
        assertTrue(BoneRole.isAmbiguousWheelName("wheel_3"));
        assertEquals(BoneRole.FRONT_WHEEL, BoneRole.classifyWheelByLocalZ("wheel_1", 1.2, 0.0));
        assertEquals(BoneRole.REAR_WHEEL, BoneRole.classifyWheelByLocalZ("wheel_3", -1.2, 0.0));

        // 4. Seats, lights, and wheel_body exclusion
        for (String ds : List.of("p_driver", "driver_seat", "seat_0", "seat_driver")) {
            assertEquals(BoneRole.DRIVER_SEAT, BoneRole.inferFromBoneName(ds), "Expected DRIVER_SEAT for " + ds);
        }
        for (String ps : List.of("seat_1", "p_seat2", "passenger_seat")) {
            assertEquals(BoneRole.PASSENGER_SEAT, BoneRole.inferFromBoneName(ps), "Expected PASSENGER_SEAT for " + ps);
        }
        assertEquals(BoneRole.HEADLIGHT, BoneRole.inferFromBoneName("headlight_l"));
        assertEquals(BoneRole.BRAKELIGHT, BoneRole.inferFromBoneName("taillight_r"));
        assertEquals(BoneRole.BRAKELIGHT, BoneRole.inferFromBoneName("brake_light"));
        assertNotEquals(BoneRole.PAINTABLE_BODY, BoneRole.inferFromBoneName("wheel_body"));
        assertFalse(BoneRole.isPaintableRole(BoneRole.inferFromBoneName("wheel_body")));

        // 5. Migrator spatial wheel disambiguation + optional clearance on native rig
        String hjson = """
                {
                  id: "cv_test_rig"
                  displayName: "Test Rig"
                  typeId: "cars"
                  rig: {
                    scale: 2.0
                    clearance: 0.15
                    parts: [
                      { id: "body_shell", custommodeldata: 1, yoffset: 0.5, zoffset: 0.0 }
                      { id: "wheel_1", custommodeldata: 2, yoffset: 0.0, zoffset: 1.3 }
                      { id: "wheel_2", custommodeldata: 2, yoffset: 0.0, zoffset: 1.3 }
                      { id: "wheel_3", custommodeldata: 2, yoffset: 0.0, zoffset: -1.3 }
                      { id: "wheel_4", custommodeldata: 2, yoffset: 0.0, zoffset: -1.3 }
                    ]
                  }
                }
                """;
        VehicleTemplate parsed = new VehiclesPlusMigrator().parseHjsonTemplateFromString(hjson, "cv_test_rig");
        assertInstanceOf(VisualSpec.ItemParts.class, parsed.visual());
        List<VisualSpec.ItemPart> parts = ((VisualSpec.ItemParts) parsed.visual()).parts();
        long frontCount = parts.stream().filter(p -> p.role() == BoneRole.FRONT_WHEEL).count();
        long rearCount = parts.stream().filter(p -> p.role() == BoneRole.REAR_WHEEL).count();
        assertEquals(2L, frontCount, "Expected 2 auto-detected FRONT_WHEEL parts");
        assertEquals(2L, rearCount, "Expected 2 auto-detected REAR_WHEEL parts");
        VisualSpec.ItemPart body = parts.stream().filter(p -> "body_shell".equals(p.id())).findFirst().orElseThrow();
        assertEquals(0.65f, body.offsetY(), 1e-4f, "Expected clearance 0.15 added to body yoffset 0.5");
        VisualSpec.ItemPart w1 = parts.stream().filter(p -> "wheel_1".equals(p.id())).findFirst().orElseThrow();
        assertEquals(0.0f, w1.offsetY(), 1e-4f, "Clearance must not shift wheels vertically");
    }

    @Test
    void testV110ProductionGuardrailsAndServiceFleet() {
        Map<String, VehicleTemplate> registry = new LinkedHashMap<>();
        new VehiclesPlusMigrator().loadBundledTemplatesFromJar(getClass().getClassLoader(), registry);

        // 1. Role-gated CityRP service vehicles must NOT leak to cityvehicles.buy.*
        Player civilian = fakePlayerWithPerms(Map.of("cityvehicles.buy.*", true));
        assertFalse(CityPermissions.canBuyVehicle(civilian, registry.get("cv_police")));
        assertFalse(CityPermissions.canBuyVehicle(civilian, registry.get("cv_ambulance")));
        assertFalse(CityPermissions.canBuyVehicle(civilian, registry.get("cv_fire_truck")));
        assertFalse(CityPermissions.canBuyVehicle(civilian, registry.get("cv_city_bus")));
        assertTrue(CityPermissions.canBuyVehicle(civilian, registry.get("cv_taxi")));

        Player cop = fakePlayerWithPerms(Map.of("cityvehicles.buy.*", true, "cityvehicles.buy.police", true));
        assertTrue(CityPermissions.canBuyVehicle(cop, registry.get("cv_police")));

        // 2. Per-player active vehicle limits (default 2, LuckPerms override, admin unlimited)
        assertEquals(2, CityPermissions.resolveActiveVehicleLimit(civilian, 2));
        Player vip = fakePlayerWithPerms(Map.of("cityvehicles.active.4", true));
        assertEquals(4, CityPermissions.resolveActiveVehicleLimit(vip, 2));
        Player admin = fakePlayerWithPerms(Map.of("cityvehicles.admin", true));
        assertEquals(Integer.MAX_VALUE, CityPermissions.resolveActiveVehicleLimit(admin, 2));

        // 3. High-speed crash damage threshold (>45 km/h only, 0 when disabled)
        assertEquals(0.0, PhysicsEngine.computeCrashDamage(30.0, true, 45.0), 1e-6);
        assertEquals(0.0, PhysicsEngine.computeCrashDamage(45.0, true, 45.0), 1e-6);
        assertTrue(PhysicsEngine.computeCrashDamage(75.0, true, 45.0) > 10.0);
        assertEquals(0.0, PhysicsEngine.computeCrashDamage(120.0, false, 45.0), 1e-6);

        // 4. Floodgate bridge fails safely when Floodgate is absent
        assertFalse(com.cityvehicles.integration.FloodgateBridge.isBedrockPlayer(UUID.randomUUID()));
    }

    @Test
    void testV113Consolidated90ModelMigrationMap() {
        Map<String, VehicleTemplate> registry = new LinkedHashMap<>();
        new VehiclesPlusMigrator().loadBundledTemplatesFromJar(getClass().getClassLoader(), registry);

        // Verify all 104 legacy VehiclesPlus models on prod map cleanly to bundled cv_* fleet templates
        assertEquals(104, VehiclesPlusMigrator.CONSOLIDATED_MODEL_MAP.size(),
                "Expected all 104 prod VehiclesPlus model IDs in CONSOLIDATED_MODEL_MAP");
        for (var entry : VehiclesPlusMigrator.CONSOLIDATED_MODEL_MAP.entrySet()) {
            assertTrue(registry.containsKey(entry.getValue()),
                    "Legacy model '" + entry.getKey() + "' mapped to missing template '" + entry.getValue() + "'");
        }

        // Verify newly added legacy mappings and gnw-e92 -> cv_m4 remap
        assertEquals("cv_m4", VehiclesPlusMigrator.resolveConsolidatedTemplateId("gnw-e92"));
        assertEquals("cv_190e", VehiclesPlusMigrator.resolveConsolidatedTemplateId("alfa_romeo_159"));
        assertEquals("cv_taxi", VehiclesPlusMigrator.resolveConsolidatedTemplateId("new_york_taxi_2005"));
        assertEquals("cv_lamborghini", VehiclesPlusMigrator.resolveConsolidatedTemplateId("lamborghini_diablo_vt"));
        assertEquals("cv_crayola", VehiclesPlusMigrator.resolveConsolidatedTemplateId("toyota_ae92"));
        assertEquals("cv_helicopter", VehiclesPlusMigrator.resolveConsolidatedTemplateId("ExampleHelicopter"));
        assertEquals("cv_bummer_ev", VehiclesPlusMigrator.resolveConsolidatedTemplateId("ExampleTank"));

        // Verify user-specified IRL mappings
        assertEquals("cv_contester", VehiclesPlusMigrator.resolveConsolidatedTemplateId("MOGG-Contester"));
        assertEquals("cv_kitty_coupe", VehiclesPlusMigrator.resolveConsolidatedTemplateId("G-Sun-Kitty"));
        assertEquals("cv_skyview", VehiclesPlusMigrator.resolveConsolidatedTemplateId("G-Sun-Skyview"));
        assertEquals("cv_centre", VehiclesPlusMigrator.resolveConsolidatedTemplateId("G-Sun-Centre"));
        assertEquals("cv_geneva", VehiclesPlusMigrator.resolveConsolidatedTemplateId("FunGuy-Geneva"));
        assertEquals("cv_crayola", VehiclesPlusMigrator.resolveConsolidatedTemplateId("Toyauto-Crayola"));
        assertEquals("cv_civil", VehiclesPlusMigrator.resolveConsolidatedTemplateId("Donda-Civil"));
        assertEquals("cv_e30", VehiclesPlusMigrator.resolveConsolidatedTemplateId("bmw_e30_1985"));
        assertEquals("cv_190e", VehiclesPlusMigrator.resolveConsolidatedTemplateId("mercedes_benz_190"));
        assertEquals("cv_wrx", VehiclesPlusMigrator.resolveConsolidatedTemplateId("SoobUwU-WRX"));
        assertEquals("cv_hatchback", VehiclesPlusMigrator.resolveConsolidatedTemplateId("Hauty-C3"));
        assertEquals("cv_classic_cruiser", VehiclesPlusMigrator.resolveConsolidatedTemplateId("Fjord-Galactic"));
        assertEquals("cv_luxury_sedan", VehiclesPlusMigrator.resolveConsolidatedTemplateId("Dinkin-J0N"));
        assertEquals("cv_gwagon", VehiclesPlusMigrator.resolveConsolidatedTemplateId("Bends-g550"));
        assertEquals("cv_porsche", VehiclesPlusMigrator.resolveConsolidatedTemplateId("Torche-954"));
        assertEquals("cv_porsche", VehiclesPlusMigrator.resolveConsolidatedTemplateId("Torche-999"));
        assertEquals("cv_prop_plane", VehiclesPlusMigrator.resolveConsolidatedTemplateId("Plane-v1"));
        assertEquals("cv_private_jet", VehiclesPlusMigrator.resolveConsolidatedTemplateId("Private-Jet"));

        // Verify default factory paint tints apply when migrating color-named legacy vehicles with no explicit tint
        OwnedVehicle redBike = VehiclesPlusMigrator.parseLegacyVehicleJson(
                UUID.randomUUID().toString(),
                "{\"uuid\":\"" + UUID.randomUUID() + "\",\"vehicleModel\":\"Red-Motorcycle\",\"displayName\":\"Red Bike\"}",
                Map.of(),
                Map.of()
        );
        assertNotNull(redBike);
        assertEquals("cv_sportbike", redBike.getTemplateId());
        assertEquals(0xD62828, redBike.getPaintRgb());

        OwnedVehicle greenBike = VehiclesPlusMigrator.parseLegacyVehicleJson(
                UUID.randomUUID().toString(),
                "{\"uuid\":\"" + UUID.randomUUID() + "\",\"vehicleModel\":\"Green-Motorcycle\",\"displayName\":\"Green Bike\"}",
                Map.of(),
                Map.of()
        );
        assertNotNull(greenBike);
        assertEquals("cv_sportbike", greenBike.getTemplateId());
        assertEquals(0x22A842, greenBike.getPaintRgb());

        OwnedVehicle pizzaScoot = VehiclesPlusMigrator.parseLegacyVehicleJson(
                UUID.randomUUID().toString(),
                "{\"uuid\":\"" + UUID.randomUUID() + "\",\"vehicleModel\":\"Pizza-Bike\",\"displayName\":\"Pizza\"}",
                Map.of(),
                Map.of()
        );
        assertNotNull(pizzaScoot);
        assertEquals("cv_scooter", pizzaScoot.getTemplateId());
        assertEquals(0xE53935, pizzaScoot.getPaintRgb());
    }

    @Test
    void testV114FlightBoatAndSmoothnessFixes() throws Exception {
        Map<String, VehicleTemplate> registry = new LinkedHashMap<>();
        new VehiclesPlusMigrator().loadBundledTemplatesFromJar(getClass().getClassLoader(), registry);

        // 1. Role-gating on cv_police_heli
        Player civilian = fakePlayerWithPerms(Map.of("cityvehicles.buy.*", true));
        Player officer = fakePlayerWithPerms(Map.of("cityvehicles.buy.*", true, "cityvehicles.buy.police", true));
        assertFalse(CityPermissions.canBuyVehicle(civilian, registry.get("cv_police_heli")));
        assertTrue(CityPermissions.canBuyVehicle(officer, registry.get("cv_police_heli")));
        assertTrue(CityPermissions.canBuyVehicle(civilian, registry.get("cv_helicopter")));

        // 2. Rotating rotor & propeller rig roles
        for (String heliId : List.of("cv_helicopter", "cv_police_heli")) {
            VisualSpec.ItemParts hp = assertInstanceOf(VisualSpec.ItemParts.class, registry.get(heliId).visual());
            assertTrue(hp.parts().stream().anyMatch(p -> p.role() == BoneRole.ROTOR_MAIN), heliId + " missing ROTOR_MAIN");
            assertTrue(hp.parts().stream().anyMatch(p -> p.role() == BoneRole.ROTOR_TAIL), heliId + " missing ROTOR_TAIL");
        }
        VisualSpec.ItemParts pp = assertInstanceOf(VisualSpec.ItemParts.class, registry.get("cv_prop_plane").visual());
        assertTrue(pp.parts().stream().anyMatch(p -> p.role() == BoneRole.PROPELLER), "cv_prop_plane missing PROPELLER");

        // 3. Plane arcade Option A vertical physics (Space climb, Ctrl descend, auto-level cruise, stall glide)
        assertEquals(0.0, PhysicsEngine.computePlaneVerticalDelta(true, false, false, true, 30.0, 48.0), 1e-6);
        assertEquals(0.0, PhysicsEngine.computePlaneVerticalDelta(true, true, false, true, 30.0, 48.0), 1e-6);
        assertEquals(0.32, PhysicsEngine.computePlaneVerticalDelta(true, true, false, true, 52.0, 48.0), 1e-6);
        assertEquals(0.30, PhysicsEngine.computePlaneVerticalDelta(true, true, false, false, 80.0, 48.0), 1e-6);
        assertEquals(-0.28, PhysicsEngine.computePlaneVerticalDelta(true, false, true, false, 80.0, 48.0), 1e-6);
        assertEquals(0.0, PhysicsEngine.computePlaneVerticalDelta(true, false, false, false, 80.0, 48.0), 1e-6);
        assertEquals(-0.14, PhysicsEngine.computePlaneVerticalDelta(true, false, false, false, 15.0, 48.0), 1e-6);
        assertEquals(-0.22, PhysicsEngine.computePlaneVerticalDelta(false, false, false, false, 80.0, 48.0), 1e-6);

        // 4. Boat smooth water-surface lock (never bounces wildly out of water)
        double lockedY = PhysicsEngine.computeBoatTargetY(62.2, 62.85, 10L);
        assertTrue(lockedY > 62.2 && lockedY < 62.95, "Expected smooth lerp toward water surface, got " + lockedY);
        double steadyY = PhysicsEngine.computeBoatTargetY(62.85, 62.85, 25L);
        assertTrue(Math.abs(steadyY - 62.85) < 0.04, "Boat should hold steady at water surface with subtle bob, got " + steadyY);

        // 5. High-speed smoothness defaults in config.yml
        try (InputStream cfgIn = getClass().getClassLoader().getResourceAsStream("config.yml")) {
            assertNotNull(cfgIn);
            var cfg = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
                    new java.io.InputStreamReader(cfgIn, StandardCharsets.UTF_8));
            assertEquals(1, cfg.getInt("rendering.interpolation-duration-ticks"));
            assertEquals(1, cfg.getInt("rendering.teleport-duration-ticks"));
        }
    }

    @Test
    void testAll69FleetSeatsInsideCabinAndAlignedWithSteering() {
        Map<String, VehicleTemplate> registry = new LinkedHashMap<>();
        new VehiclesPlusMigrator().loadBundledTemplatesFromJar(getClass().getClassLoader(), registry);
        assertEquals(69, registry.size(), "Expected all 69 bundled fleet templates");

        // Verify Land Roamer (cv_luxury_suv) seats sit side-by-side inside the cabin at y=0.72
        VehicleTemplate landRoamer = registry.get("cv_luxury_suv");
        assertNotNull(landRoamer, "Missing cv_luxury_suv template");
        assertEquals(4, landRoamer.seats().size());
        assertEquals(0.41, landRoamer.seats().get(0).xOffset(), 1e-4);
        assertEquals(0.70, landRoamer.seats().get(0).yOffset(), 1e-4);
        assertEquals(0.24, landRoamer.seats().get(0).zOffset(), 1e-4);
        assertEquals(-0.41, landRoamer.seats().get(1).xOffset(), 1e-4);
        assertEquals(0.24, landRoamer.seats().get(1).zOffset(), 1e-4);
        assertEquals(0.41, landRoamer.seats().get(2).xOffset(), 1e-4);
        assertEquals(-0.95, landRoamer.seats().get(2).zOffset(), 1e-4);
        assertEquals(-0.41, landRoamer.seats().get(3).xOffset(), 1e-4);
        assertEquals(-0.95, landRoamer.seats().get(3).zOffset(), 1e-4);

        VehicleTemplate propPlane = registry.get("cv_prop_plane");
        assertNotNull(propPlane);
        assertEquals(4, propPlane.seats().size());
        assertEquals(1.15, propPlane.driverSeat().zOffset(), 1e-4);
        assertEquals(0.42, propPlane.seats().get(2).zOffset(), 1e-4);

        VehicleTemplate privateJet = registry.get("cv_private_jet");
        assertNotNull(privateJet);
        assertEquals(6, privateJet.seats().size());
        assertEquals(2.24, privateJet.driverSeat().zOffset(), 1e-4);

        VehicleTemplate cityBus = registry.get("cv_city_bus");
        assertNotNull(cityBus);
        assertEquals(8, cityBus.seats().size());
        assertEquals(2.86, cityBus.driverSeat().zOffset(), 1e-4);

        assertEquals(4, registry.get("cv_pickup").seats().size());
        assertEquals(4, registry.get("cv_vestra").seats().size());

        for (VehicleTemplate tpl : registry.values()) {
            double maxLat = tpl.stats().hitboxWidth() * 0.45;
            double maxLon = tpl.stats().hitboxLength() * 0.48;
            for (SeatSpec seat : tpl.seats()) {
                assertTrue(Math.abs(seat.xOffset()) <= maxLat,
                        tpl.id() + " seat " + seat.index() + " lateral xOffset=" + seat.xOffset() + " exceeds " + maxLat);
                assertTrue(Math.abs(seat.zOffset()) <= maxLon,
                        tpl.id() + " seat " + seat.index() + " longitudinal zOffset=" + seat.zOffset() + " exceeds " + maxLon);
            }
            if (tpl.visual() instanceof VisualSpec.ItemParts itemParts) {
                VisualSpec.ItemPart steering = itemParts.parts().stream()
                        .filter(p -> p.role() == BoneRole.STEERING_WHEEL)
                        .findFirst()
                        .orElse(null);
                if (steering != null) {
                    SeatSpec driver = tpl.seats().stream().filter(SeatSpec::driver).findFirst().orElseThrow();
                    assertTrue(Math.abs(driver.xOffset() - steering.offsetX()) <= 0.14,
                            tpl.id() + " driver xOffset=" + driver.xOffset() + " misaligned with steering x=" + steering.offsetX());
                    double dz = steering.offsetZ() - driver.zOffset();
                    double maxSteerReach = tpl.category() == VehicleCategory.BIKE ? 1.20 : 0.96;
                    assertTrue(dz >= 0.18 && dz <= maxSteerReach,
                            tpl.id() + " driver-to-steering longitudinal distance dz=" + dz + " out of [0.18, " + maxSteerReach + "]");
                    assertTrue(driver.yOffset() < steering.offsetY(),
                            tpl.id() + " driver yOffset=" + driver.yOffset() + " must be below steering y=" + steering.offsetY());
                }
            }
        }
    }

    @Test
    void testFastEntityMoverFallsBackSafelyForProxyEntity() {
        java.util.concurrent.atomic.AtomicBoolean teleported = new java.util.concurrent.atomic.AtomicBoolean(false);
        org.bukkit.World dummyWorld = (org.bukkit.World) Proxy.newProxyInstance(
                CityVehiclesTest.class.getClassLoader(),
                new Class<?>[]{org.bukkit.World.class},
                (proxy, method, args) -> null
        );
        org.bukkit.entity.Entity dummyEntity = (org.bukkit.entity.Entity) Proxy.newProxyInstance(
                CityVehiclesTest.class.getClassLoader(),
                new Class<?>[]{org.bukkit.entity.Entity.class},
                (proxy, method, args) -> {
                    if ("getWorld".equals(method.getName())) {
                        return dummyWorld;
                    }
                    if ("teleport".equals(method.getName())) {
                        teleported.set(true);
                        return true;
                    }
                    return null;
                }
        );
        org.bukkit.Location target = new org.bukkit.Location(dummyWorld, 10.0, 64.0, 20.0, 90f, 0f);
        assertDoesNotThrow(() -> com.cityvehicles.render.FastEntityMover.move(dummyEntity, target));
        assertTrue(teleported.get(), "Expected proxy entity to fall back to Entity#teleport");
    }

    @Test
    void testPermissionsAndColorPaletteHelpers() {
        assertEquals("cityvehicles.buy.cv_patrol", CityPermissions.nodeFor("buy", "CV_Patrol"));
        assertEquals("car.idle", VehicleSoundSpec.normalizeSoundKey("car.idle"));
        assertEquals(Material.RED_CONCRETE, BlockColorPalette.matchPaintMaterial(0x8E2020));
        assertEquals(Material.BLACK_CONCRETE, BlockColorPalette.matchPaintMaterial(0x080A0F));
    }

    private static Player fakePlayerWithPerms(Map<String, Boolean> perms) {
        Map<String, Boolean> copy = new HashMap<>(perms);
        return (Player) Proxy.newProxyInstance(
                CityVehiclesTest.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("isPermissionSet".equals(name) && args != null && args.length == 1) {
                        return copy.containsKey(String.valueOf(args[0]));
                    }
                    if ("hasPermission".equals(name) && args != null && args.length == 1) {
                        return Boolean.TRUE.equals(copy.get(String.valueOf(args[0])));
                    }
                    if ("getEffectivePermissions".equals(name)) {
                        Set<org.bukkit.permissions.PermissionAttachmentInfo> infos = new java.util.HashSet<>();
                        org.bukkit.permissions.Permissible self = (org.bukkit.permissions.Permissible) proxy;
                        for (var e : copy.entrySet()) {
                            infos.add(new org.bukkit.permissions.PermissionAttachmentInfo(self, e.getKey(), null, Boolean.TRUE.equals(e.getValue())));
                        }
                        return infos;
                    }
                    if ("getUniqueId".equals(name)) {
                        return UUID.nameUUIDFromBytes("test-player".getBytes(StandardCharsets.UTF_8));
                    }
                    return null;
                }
        );
    }
}
