package com.cityvehicles;

import com.cityvehicles.integration.CityTravelBridge;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.traffic.AmbientTrafficManager;
import com.cityvehicles.traffic.RoadGraph;
import com.cityvehicles.traffic.RoadNode;
import com.cityvehicles.transit.Pl3xMapTransitImporter;
import com.cityvehicles.transit.TransitRoute;
import com.cityvehicles.transit.TransitRouteManager;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class Feature10TransitTrafficCityTravelTest {

    private static VehicleTemplate makeTemplate(String id) {
        return new VehicleTemplate(
                id, id, VehicleCategory.CAR, VehicleStatSpec.defaultForCategory(VehicleCategory.CAR),
                List.of(new SeatSpec("driver", 0, true, 0, 0.5, 0, 0f)),
                List.of(), 10000.0, true, 0,
                org.bukkit.Material.MINECART, null, null, new VisualSpec.ItemParts(List.of())
        );
    }

    @Test
    void testTrafficPoolAndRideableAmbientIdsMatchCurrent39Fleet() throws Exception {
        Set<String> fleetIds = new HashSet<>();
        try (InputStream manIn = getClass().getClassLoader().getResourceAsStream("vehiclesplus/manifest.json");
             InputStream cfgIn = getClass().getClassLoader().getResourceAsStream("config.yml")) {
            assertNotNull(manIn);
            assertNotNull(cfgIn);
            JsonArray arr = JsonParser.parseReader(new InputStreamReader(manIn, StandardCharsets.UTF_8)).getAsJsonArray();
            for (var el : arr) {
                String path = el.getAsString();
                if (path.startsWith("vehicles/fleet/") && path.endsWith(".hjson")) {
                    fleetIds.add(path.substring("vehicles/fleet/".length(), path.length() - ".hjson".length()));
                }
            }
            assertEquals(69, fleetIds.size());

            YamlConfiguration cfg = YamlConfiguration.loadConfiguration(new InputStreamReader(cfgIn, StandardCharsets.UTF_8));
            List<String> pool = cfg.getStringList("traffic.pool");
            assertFalse(pool.isEmpty());
            for (String id : pool) {
                assertTrue(fleetIds.contains(id), "traffic.pool contains missing template ID: " + id);
            }
            assertTrue(pool.contains("cv_taxi"));
        }

        // Real fleet IDs are rideable; dead legacy IDs are NOT
        assertTrue(AmbientTrafficManager.isRideableAmbient(makeTemplate("cv_city_bus")));
        assertTrue(AmbientTrafficManager.isRideableAmbient(makeTemplate("cv_taxi")));
        assertTrue(AmbientTrafficManager.isRideableAmbient(makeTemplate("cv_limousine")));
        assertFalse(AmbientTrafficManager.isRideableAmbient(makeTemplate("ar_city_bus")));
        assertFalse(AmbientTrafficManager.isRideableAmbient(makeTemplate("cv_cab")));
        assertFalse(AmbientTrafficManager.isRideableAmbient(makeTemplate("cv_lamborghini")));
    }

    @Test
    void testRoadGraphAStarFindsShortestPathAndHandlesDisconnected() {
        RoadGraph g = new RoadGraph();
        g.putNode(new RoadNode("a", "world", 0, 64, 0, 40, false, new ArrayList<>(List.of("b", "d"))));
        g.putNode(new RoadNode("b", "world", 10, 64, 0, 40, false, new ArrayList<>(List.of("c"))));
        g.putNode(new RoadNode("c", "world", 20, 64, 0, 40, false, new ArrayList<>()));
        g.putNode(new RoadNode("d", "world", 0, 64, 50, 40, false, new ArrayList<>(List.of("c"))));
        g.putNode(new RoadNode("island", "world", 200, 64, 200, 40, false, new ArrayList<>()));

        List<RoadNode> path = g.findPathAStar("a", "c");
        assertEquals(List.of("a", "b", "c"), path.stream().map(RoadNode::id).toList());
        assertTrue(g.findPathAStar("a", "island").isEmpty());
        assertEquals("a", g.findNearestNode("world", 2, 1, 10.0).orElseThrow().id());
    }

    @Test
    void testPl3xMapImportFiltersBusStopsDeduplicatesAndExportsValidJson() {
        String sample = """
                {
                  "key": "transit",
                  "markers": [
                    {"type":"icon","data":{"key":"courthouse","point":{"x":-905,"z":563},"image":"busmenu"},"options":{"tooltip":{"content":"Courthouse"}}},
                    {"type":"icon","data":{"key":"courthouse","point":{"x":-905,"z":563},"image":"busmenu"},"options":{"tooltip":{"content":"Courthouse Dup"}}},
                    {"type":"icon","data":{"key":"airport-metro","point":{"x":-1026,"z":1061},"image":"trainmenu"},"options":{"tooltip":{"content":"Airport (Metro)"}}},
                    {"type":"icon","data":{"key":"police","point":{"x":-660,"z":558},"image":"busmenu"},"options":{"tooltip":{"content":"Police Station"}}}
                  ]
                }
                """;
        var busStops = Pl3xMapTransitImporter.parseTransitMarkerJson(sample, true);
        assertEquals(2, busStops.size());
        assertEquals("Courthouse", busStops.get(0).label());
        assertEquals("Police Station", busStops.get(1).label());

        var allStops = Pl3xMapTransitImporter.parseTransitMarkerJson(sample, false);
        assertEquals(3, allStops.size());

        RoadNode n1 = new RoadNode("n1", "worldpainted", -905, 64, 563, 38, true, List.of("n2"));
        RoadNode n2 = new RoadNode("n2", "worldpainted", -660, 64, 558, 38, false, List.of());
        TransitRoute r = new TransitRoute("pl3x_bus", "worldpainted", true, 36.0, List.of(
                new TransitRoute.Waypoint(-905, 64, 563, "courthouse", "Courthouse", 6),
                new TransitRoute.Waypoint(-660, 64, 558, "police", "Police Station", 6)
        ));
        String exported = Pl3xMapTransitImporter.exportRoadGraphToPl3xMapJson("worldpainted", List.of(n1, n2), List.of(r));
        JsonObject parsed = JsonParser.parseString(exported).getAsJsonObject();
        assertEquals("cityvehicles_roads", parsed.get("key").getAsString());
        assertTrue(parsed.getAsJsonArray("markers").size() >= 4);
    }

    @Test
    void testLowTpsHysteresisRoutePersistenceAndSmokeTicks(@TempDir Path tmpDir) {
        assertFalse(TransitRouteManager.evaluateLowTpsState(false, 19.5, 16.5, 18.5));
        assertTrue(TransitRouteManager.evaluateLowTpsState(false, 16.0, 16.5, 18.5));
        assertTrue(TransitRouteManager.evaluateLowTpsState(true, 17.5, 16.5, 18.5), "Hysteresis must hold instant mode until >= resume threshold");
        assertFalse(TransitRouteManager.evaluateLowTpsState(true, 18.6, 16.5, 18.5));

        TransitRouteManager trm = new TransitRouteManager(null, null, tmpDir, Logger.getAnonymousLogger());
        trm.createRoute("city_loop", "worldpainted", true, 38.0);
        trm.addWaypoint("city_loop", new TransitRoute.Waypoint(0, 64, 0, "stop_a", "Stop A", 6));
        trm.addWaypoint("city_loop", new TransitRoute.Waypoint(50, 64, 0, "stop_b", "Stop B", 6));
        trm.setAutoSpawn("city_loop", "cv_city_bus", 2);

        TransitRouteManager reloaded = new TransitRouteManager(null, null, tmpDir, Logger.getAnonymousLogger());
        reloaded.load();
        var meta = reloaded.getRouteConfig("city_loop").orElseThrow();
        assertEquals("cv_city_bus", meta.autoSpawnTemplate());
        assertEquals(2, meta.shuttleCount());

        // Smoke test: 0 active shuttles / 0 players must never throw
        assertDoesNotThrow(reloaded::tickAutonomousShuttles);

        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("traffic.enabled", true);
        cfg.set("traffic.allow-player-boarding", false);
        AmbientTrafficManager atm = new AmbientTrafficManager(null, null, cfg, tmpDir, Logger.getAnonymousLogger());
        assertFalse(atm.isPlayerBoardingAllowed());
        assertDoesNotThrow(atm::tick10Hz);
    }

    @Test
    void testCityTravelTrainClassifierAndConfigPluginDefaults() throws Exception {
        List<String> kws = List.of("train", "metro", "rail", "subway");
        assertTrue(CityTravelBridge.isTrainNetworkName("Metro Line 1", kws));
        assertTrue(CityTravelBridge.isTrainNetworkName("CityRail Express", kws));
        assertTrue(CityTravelBridge.isTrainNetworkName("Subway North", kws));
        assertFalse(CityTravelBridge.isTrainNetworkName("Downtown Bus", kws));
        assertFalse(CityTravelBridge.isTrainNetworkName("East Island Loop", kws));

        try (InputStream cfgIn = getClass().getClassLoader().getResourceAsStream("config.yml");
             InputStream plIn = getClass().getClassLoader().getResourceAsStream("plugin.yml")) {
            assertNotNull(cfgIn);
            assertNotNull(plIn);
            YamlConfiguration cfg = YamlConfiguration.loadConfiguration(new InputStreamReader(cfgIn, StandardCharsets.UTF_8));
            YamlConfiguration pl = YamlConfiguration.loadConfiguration(new InputStreamReader(plIn, StandardCharsets.UTF_8));

            assertFalse(cfg.getBoolean("transit.monorail-enabled", true), "Monorail should be temporarily disabled");
            assertEquals(16.5, cfg.getDouble("transit.low-tps-instant-threshold"), 0.01);
            assertTrue(cfg.getBoolean("traffic.enabled", false));
            assertFalse(cfg.getBoolean("traffic.allow-player-boarding", true));
            List<String> roadMats = cfg.getStringList("traffic.road-scan-materials");
            assertTrue(roadMats.containsAll(List.of("DEEPSLATE", "COBBLED_DEEPSLATE", "YELLOW_TERRACOTTA", "SMOOTH_QUARTZ", "BAMBOO_STAIRS")));
            assertFalse(roadMats.contains("SMOOTH_STONE"), "SMOOTH_STONE is sidewalk on map.cityrp.org and must be excluded");
            assertTrue(pl.getStringList("softdepend").contains("CityTravel"));
            assertTrue(pl.getStringList("softdepend").contains("Pl3xMap"));
        }
    }
}
