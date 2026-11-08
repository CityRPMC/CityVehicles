package com.cityvehicles.web;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.cityvehicles.api.VehiclesAPI;
import com.cityvehicles.model.BoneNode;
import com.cityvehicles.model.BoneRole;
import com.cityvehicles.model.DisplayCubeSpec;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.bukkit.Material;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/**
 * Embedded HTTP server for the 3D Web Vehicle Studio (`/vstudio`).
 * Serves the interactive Three.js 3D editor and provides authenticated REST endpoints
 * for loading and live-saving vehicle templates/blueprints.
 */
public class WebStudioServer {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final SecureRandom RANDOM = new SecureRandom();

    public record StudioSession(String token, UUID creatorUuid, String initialTemplateId, long expiresAtMillis) {}

    private final VehiclesAPI api;
    private final String bindHost;
    private final int port;
    private final String publicUrl;
    private final Map<String, StudioSession> sessions = new ConcurrentHashMap<>();
    private HttpServer server;

    public WebStudioServer(VehiclesAPI api, String bindHost, int port, String publicUrl) {
        this.api = api;
        this.bindHost = bindHost;
        this.port = port;
        this.publicUrl = publicUrl.endsWith("/") ? publicUrl.substring(0, publicUrl.length() - 1) : publicUrl;
    }

    public void start() throws IOException {
        if (server != null) return;
        server = HttpServer.create(new InetSocketAddress(bindHost, port), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());

        server.createContext("/", this::handleIndex);
        server.createContext("/api/templates", this::handleListTemplates);
        server.createContext("/api/template", this::handleGetOrSaveTemplate);
        server.start();
    }

    public void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    public String createSessionUrl(UUID playerUuid, String templateId, long ttlSeconds) {
        byte[] bytes = new byte[18];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        long expires = System.currentTimeMillis() + (ttlSeconds * 1000L);
        sessions.put(token, new StudioSession(token, playerUuid, templateId, expires));
        return publicUrl + "/?token=" + token + (templateId != null ? "&template=" + templateId : "");
    }

    private boolean isValidToken(String query) {
        if (query == null) return false;
        for (String param : query.split("&")) {
            String[] kv = param.split("=", 2);
            if (kv.length == 2 && "token".equals(kv[0])) {
                StudioSession s = sessions.get(kv[1]);
                return s != null && s.expiresAtMillis() > System.currentTimeMillis();
            }
        }
        return false;
    }

    private void handleIndex(HttpExchange ex) throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("web/index.html")) {
            byte[] body = in != null ? in.readAllBytes() : "<h1>CityVehicles 3D Studio</h1>".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        }
    }

    private void handleListTemplates(HttpExchange ex) throws IOException {
        JsonArray arr = new JsonArray();
        for (VehicleTemplate tpl : api.getAllTemplates()) {
            JsonObject obj = new JsonObject();
            obj.addProperty("id", tpl.id());
            obj.addProperty("displayName", tpl.displayName());
            obj.addProperty("category", tpl.category().name());
            obj.addProperty("cubeCount", tpl.cubes().size());
            obj.addProperty("boneCount", tpl.bones().size());
            obj.addProperty("price", tpl.buyPrice());
            arr.add(obj);
        }
        sendJson(ex, 200, GSON.toJson(arr));
    }

    private void handleGetOrSaveTemplate(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        String query = ex.getRequestURI().getQuery();

        if ("GET".equalsIgnoreCase(method)) {
            String id = extractQueryParam(query, "id");
            if (id == null || id.isBlank()) {
                id = api.getAllTemplates().stream().findFirst().map(VehicleTemplate::id).orElse("carolla");
            }
            var opt = api.getTemplate(id);
            if (opt.isEmpty()) {
                sendJson(ex, 404, "{\"error\":\"Template not found\"}");
                return;
            }
            sendJson(ex, 200, GSON.toJson(opt.get()));
            return;
        }

        if ("POST".equalsIgnoreCase(method)) {
            if (!isValidToken(query)) {
                sendJson(ex, 403, "{\"error\":\"Invalid or expired studio session token\"}");
                return;
            }
            String requestBody = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            try {
                JsonObject root = JsonParser.parseString(requestBody).getAsJsonObject();
                String id = root.get("id").getAsString();
                String displayName = root.has("displayName") ? root.get("displayName").getAsString() : id;
                VehicleCategory category = VehicleCategory.fromTypeString(
                        root.has("category") ? root.get("category").getAsString() : "CAR"
                );
                double price = root.has("buyPrice") ? root.get("buyPrice").getAsDouble() : 20000.0;

                List<DisplayCubeSpec> cubes = new ArrayList<>();
                Map<String, List<DisplayCubeSpec>> byBone = new LinkedHashMap<>();
                if (root.has("cubes") && root.get("cubes").isJsonArray()) {
                    int idx = 0;
                    for (JsonElement el : root.getAsJsonArray("cubes")) {
                        JsonObject cObj = el.getAsJsonObject();
                        String cId = cObj.has("id") ? cObj.get("id").getAsString() : "cube_" + idx;
                        String cName = cObj.has("name") ? cObj.get("name").getAsString() : cId;
                        String parentBone = cObj.has("parentBone") ? cObj.get("parentBone").getAsString() : "paintjob";
                        BoneRole role = BoneRole.inferFromBoneName(parentBone);
                        Material mat = Material.matchMaterial(cObj.has("blockMaterial") ? cObj.get("blockMaterial").getAsString() : "WHITE_CONCRETE");
                        if (mat == null) mat = Material.WHITE_CONCRETE;
                        int rgb = cObj.has("rgbTint") ? cObj.get("rgbTint").getAsInt() : 0xFFFFFF;
                        float[] from = toFloatArr(cObj.getAsJsonArray("from"), new float[]{-0.25f, 0f, -0.25f});
                        float[] to = toFloatArr(cObj.getAsJsonArray("to"), new float[]{0.25f, 0.5f, 0.25f});
                        float[] pivot = toFloatArr(cObj.getAsJsonArray("pivot"), new float[]{0f, 0.25f, 0f});
                        float[] rot = toFloatArr(cObj.getAsJsonArray("rotationEulerDeg"), new float[]{0f, 0f, 0f});
                        boolean dyeable = !cObj.has("dyeable") || cObj.get("dyeable").getAsBoolean();
                        boolean emissive = cObj.has("emissive") && cObj.get("emissive").getAsBoolean();

                        DisplayCubeSpec spec = new DisplayCubeSpec(
                                cId, cName, parentBone, role, mat, null, null, rgb,
                                from, to, pivot, rot, dyeable, emissive, null
                        );
                        cubes.add(spec);
                        byBone.computeIfAbsent(parentBone, k -> new ArrayList<>()).add(spec);
                        idx++;
                    }
                }

                Map<String, BoneNode> bones = new LinkedHashMap<>();
                for (Map.Entry<String, List<DisplayCubeSpec>> entry : byBone.entrySet()) {
                    bones.put(entry.getKey(), new BoneNode(
                            entry.getKey(), null, BoneRole.inferFromBoneName(entry.getKey()),
                            new float[]{0f, 0.35f, 0f}, new float[]{0f, 0f, 0f}, List.of(), entry.getValue()
                    ));
                }

                VehicleTemplate existing = api.getTemplate(id).orElse(null);
                VehicleTemplate updated = new VehicleTemplate(
                        id,
                        displayName,
                        category,
                        VehicleTemplate.SourceFormat.WORKSHOP_VOXEL_BLUEPRINT,
                        existing != null ? existing.stats() : VehicleStatSpec.defaultForCategory(category),
                        bones,
                        cubes,
                        existing != null ? existing.seats() : List.of(new SeatSpec("p_driver", 0, true, 0.0, 0.35, 0.0, 0f, "paintjob")),
                        existing != null ? existing.animations() : Map.of(),
                        List.of(0xD32F2F, 0x1976D2, 0x388E3C, 0xFBC02D, 0x212121, 0xECEFF1),
                        price,
                        "cityvehicles.buy." + id.toLowerCase(),
                        "cityvehicles.drive." + id.toLowerCase(),
                        3,
                        null,
                        null
                );
                api.registerTemplate(updated);
                sendJson(ex, 200, "{\"status\":\"ok\",\"templateId\":\"" + id + "\",\"cubes\":" + cubes.size() + "}");
            } catch (Exception e) {
                sendJson(ex, 400, "{\"error\":\"" + e.getMessage() + "\"}");
            }
        }
    }

    private static float[] toFloatArr(JsonArray arr, float[] fallback) {
        if (arr == null || arr.size() < 3) return fallback;
        return new float[]{arr.get(0).getAsFloat(), arr.get(1).getAsFloat(), arr.get(2).getAsFloat()};
    }

    private static String extractQueryParam(String query, String key) {
        if (query == null) return null;
        for (String p : query.split("&")) {
            String[] kv = p.split("=", 2);
            if (kv.length == 2 && key.equals(kv[0])) return kv[1];
        }
        return null;
    }

    private static void sendJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
