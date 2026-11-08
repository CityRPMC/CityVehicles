package com.cityvehicles.render;

import com.cityvehicles.model.BoneNode;
import com.cityvehicles.model.BoneRole;
import com.cityvehicles.model.DisplayCubeSpec;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Material;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Compiles Minecraft / Blockbench 3D item models ({@code .json} + {@code .png} UV textures from Nexo / resource packs)
 * into 100% resource-pack-free {@link DisplayCubeSpec} 3D rigs, and loads pre-compiled models bundled in
 * {@code /vehiclesplus/compiled_models.json}.
 */
public final class MinecraftJsonModelCompiler {

    private static final Map<Integer, List<DisplayCubeSpec>> PRECOMPILED_BY_CMD = new ConcurrentHashMap<>();
    private static volatile boolean cacheLoaded = false;

    private MinecraftJsonModelCompiler() {}

    /**
     * Looks up a pre-compiled 3D DisplayCube rig by its VehiclesPlus / Nexo {@code customModelData} ID.
     */
    public static ProceduralModelGenerator.GeneratedRig getPrecompiledRig(int customModelData) {
        ensurePrecompiledLoaded();
        List<DisplayCubeSpec> cubes = PRECOMPILED_BY_CMD.get(customModelData);
        if (cubes == null || cubes.isEmpty()) {
            return null;
        }
        Map<String, BoneNode> bones = new LinkedHashMap<>();
        bones.put("chassis", new BoneNode(
                "chassis",
                null,
                BoneRole.CHASSIS,
                new float[]{0f, 0f, 0f},
                new float[]{0f, 0f, 0f},
                List.of(),
                cubes
        ));
        return new ProceduralModelGenerator.GeneratedRig(bones, cubes);
    }

    /**
     * Returns the raw precompiled cube list for a given {@code customModelData} (used when combining multi-part vehicles
     * such as helicopters with separate rotor CMDs or tanks with turret CMDs).
     */
    public static List<DisplayCubeSpec> getPrecompiledCubes(int customModelData, String targetBone, BoneRole targetRole, float offsetX, float offsetY, float offsetZ) {
        ensurePrecompiledLoaded();
        List<DisplayCubeSpec> base = PRECOMPILED_BY_CMD.get(customModelData);
        if (base == null || base.isEmpty()) {
            return List.of();
        }
        if ("chassis".equals(targetBone) && targetRole == BoneRole.CHASSIS
                && Math.abs(offsetX) < 1e-4f && Math.abs(offsetY) < 1e-4f && Math.abs(offsetZ) < 1e-4f) {
            return base;
        }
        List<DisplayCubeSpec> shifted = new ArrayList<>(base.size());
        for (DisplayCubeSpec c : base) {
            shifted.add(new DisplayCubeSpec(
                    targetBone + "_" + c.id(),
                    c.name(),
                    targetBone,
                    targetRole != BoneRole.CHASSIS ? targetRole : c.role(),
                    c.blockMaterial(),
                    c.itemMaterial(),
                    c.customModelData(),
                    c.rgbTint(),
                    new float[]{c.from()[0] + offsetX, c.from()[1] + offsetY, c.from()[2] + offsetZ},
                    new float[]{c.to()[0] + offsetX, c.to()[1] + offsetY, c.to()[2] + offsetZ},
                    new float[]{c.pivot()[0] + offsetX, c.pivot()[1] + offsetY, c.pivot()[2] + offsetZ},
                    c.rotationEulerDeg(),
                    c.dyeable(),
                    c.emissive(),
                    c.textContent(),
                    c.blockDataString()
            ));
        }
        return shifted;
    }

    private static synchronized void ensurePrecompiledLoaded() {
        if (cacheLoaded) return;
        cacheLoaded = true;
        try (InputStream in = MinecraftJsonModelCompiler.class.getClassLoader().getResourceAsStream("vehiclesplus/compiled_models.json")) {
            if (in == null) return;
            JsonObject root = JsonParser.parseReader(new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))).getAsJsonObject();
            for (String cmdKey : root.keySet()) {
                int cmd = Integer.parseInt(cmdKey);
                JsonArray arr = root.getAsJsonArray(cmdKey);
                List<DisplayCubeSpec> cubes = new ArrayList<>(arr.size());
                int idx = 0;
                for (JsonElement el : arr) {
                    JsonArray c = el.getAsJsonArray();
                    String matName = c.get(0).getAsString();
                    int rgb = c.get(1).getAsInt();
                    float fx = c.get(2).getAsFloat();
                    float fy = c.get(3).getAsFloat();
                    float fz = c.get(4).getAsFloat();
                    float tx = c.get(5).getAsFloat();
                    float ty = c.get(6).getAsFloat();
                    float tz = c.get(7).getAsFloat();
                    float px = c.get(8).getAsFloat();
                    float py = c.get(9).getAsFloat();
                    float pz = c.get(10).getAsFloat();
                    float rx = c.get(11).getAsFloat();
                    float ry = c.get(12).getAsFloat();
                    float rz = c.get(13).getAsFloat();
                    int flags = c.get(14).getAsInt();

                    boolean dyeable = (flags & 1) != 0;
                    boolean emissive = (flags & 2) != 0;
                    boolean glass = (flags & 4) != 0;

                    BoneRole role = glass ? BoneRole.GLASS_WINDOW
                            : (emissive ? BoneRole.HEADLIGHT : (dyeable ? BoneRole.PAINTABLE_BODY : BoneRole.CHASSIS));
                    Material mat;
                    try {
                        mat = Material.valueOf(matName);
                    } catch (IllegalArgumentException e) {
                        mat = Material.IRON_BLOCK;
                    }

                    cubes.add(new DisplayCubeSpec(
                            "c_" + idx,
                            "c_" + idx,
                            "chassis",
                            role,
                            mat,
                            null,
                            null,
                            rgb,
                            new float[]{fx, fy, fz},
                            new float[]{tx, ty, tz},
                            new float[]{px, py, pz},
                            new float[]{rx, ry, rz},
                            dyeable,
                            emissive,
                            null,
                            null
                    ));
                    idx++;
                }
                PRECOMPILED_BY_CMD.put(cmd, List.copyOf(cubes));
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Pre-compiles all 3D vehicle models in a Nexo/resource pack {@code .zip} into the compact
     * {@code compiled_models.json} resource file.
     */
    public static int compileNexoPackToResource(Path nexoPackZip, Path outputJsonPath) throws IOException {
        JsonObject outRoot = new JsonObject();
        int compiledCount = 0;

        try (ZipFile zf = new ZipFile(nexoPackZip.toFile())) {
            Map<String, String> entryNamesLower = new HashMap<>();
            var entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry ze = entries.nextElement();
                entryNamesLower.put(ze.getName(), ze.getName());
            }

            ZipEntry lbEntry = zf.getEntry("assets/minecraft/items/leather_boots.json");
            if (lbEntry == null) {
                throw new IOException("assets/minecraft/items/leather_boots.json not found in " + nexoPackZip);
            }

            JsonObject lbObj = JsonParser.parseReader(new InputStreamReader(zf.getInputStream(lbEntry), StandardCharsets.UTF_8)).getAsJsonObject();
            JsonArray modelEntries = lbObj.getAsJsonObject("model").getAsJsonArray("entries");

            Map<String, BufferedImage> imageCache = new HashMap<>();

            for (JsonElement entryEl : modelEntries) {
                JsonObject entryObj = entryEl.getAsJsonObject();
                int cmd = (int) Math.round(entryObj.get("threshold").getAsDouble());
                String modelRef = entryObj.getAsJsonObject("model").get("model").getAsString();
                String modelZipPath = resolveModelZipPath(zf, modelRef);
                if (modelZipPath == null) continue;

                ZipEntry modelZe = zf.getEntry(modelZipPath);
                if (modelZe == null) continue;

                JsonObject modelJson = JsonParser.parseReader(new InputStreamReader(zf.getInputStream(modelZe), StandardCharsets.UTF_8)).getAsJsonObject();
                if (!modelJson.has("elements") || !modelJson.get("elements").isJsonArray()) continue;
                JsonArray elements = modelJson.getAsJsonArray("elements");
                if (elements.isEmpty()) continue;

                // Load textures for this model
                Map<String, BufferedImage> texturesByKey = new HashMap<>();
                Map<String, String> texturePathsByKey = new HashMap<>();
                if (modelJson.has("textures") && modelJson.get("textures").isJsonObject()) {
                    JsonObject texObj = modelJson.getAsJsonObject("textures");
                    for (String k : texObj.keySet()) {
                        String ref = texObj.get(k).getAsString();
                        if (ref.startsWith("#")) continue;
                        texturePathsByKey.put(k, ref.toLowerCase());
                        String texZipPath = resolveTextureZipPath(zf, ref);
                        if (texZipPath != null) {
                            BufferedImage img = imageCache.computeIfAbsent(texZipPath, p -> {
                                try {
                                    ZipEntry tze = zf.getEntry(p);
                                    return tze != null ? ImageIO.read(zf.getInputStream(tze)) : null;
                                } catch (Exception e) {
                                    return null;
                                }
                            });
                            if (img != null) {
                                texturesByKey.put(k, img);
                            }
                        }
                    }
                }

                // Determine head display scale (default 3.5)
                float headScale = 3.5f;
                if (modelJson.has("display") && modelJson.get("display").isJsonObject()) {
                    JsonObject disp = modelJson.getAsJsonObject("display");
                    if (disp.has("head") && disp.get("head").isJsonObject()) {
                        JsonObject head = disp.getAsJsonObject("head");
                        if (head.has("scale") && head.get("scale").isJsonArray()) {
                            headScale = head.getAsJsonArray("scale").get(0).getAsFloat();
                        }
                    }
                }
                // ArmorStand HEAD slot in Minecraft renders 16 Blockbench units as 0.625 * headScale blocks
                float scale = (1.0f / 16.0f) * 0.625f * headScale;

                // Compute raw bounding box across all elements
                float rawMinX = Float.MAX_VALUE, rawMaxX = -Float.MAX_VALUE;
                float rawMinY = Float.MAX_VALUE, rawMaxY = -Float.MAX_VALUE;
                float rawMinZ = Float.MAX_VALUE, rawMaxZ = -Float.MAX_VALUE;

                for (JsonElement el : elements) {
                    JsonObject eObj = el.getAsJsonObject();
                    float[] from = readVec3(eObj.get("from"), 0f, 0f, 0f);
                    float[] to = readVec3(eObj.get("to"), 1f, 1f, 1f);
                    rawMinX = Math.min(rawMinX, Math.min(from[0], to[0]));
                    rawMaxX = Math.max(rawMaxX, Math.max(from[0], to[0]));
                    rawMinY = Math.min(rawMinY, Math.min(from[1], to[1]));
                    rawMaxY = Math.max(rawMaxY, Math.max(from[1], to[1]));
                    rawMinZ = Math.min(rawMinZ, Math.min(from[2], to[2]));
                    rawMaxZ = Math.max(rawMaxZ, Math.max(from[2], to[2]));
                }

                float centerX = (rawMinX + rawMaxX) * 0.5f;
                float groundY = rawMinY;
                float centerZ = (rawMinZ + rawMaxZ) * 0.5f;

                JsonArray compiledCubes = new JsonArray();

                for (JsonElement el : elements) {
                    JsonObject eObj = el.getAsJsonObject();
                    float[] from = readVec3(eObj.get("from"), 0f, 0f, 0f);
                    float[] to = readVec3(eObj.get("to"), 1f, 1f, 1f);

                    float[] origin = new float[]{
                            (from[0] + to[0]) * 0.5f,
                            (from[1] + to[1]) * 0.5f,
                            (from[2] + to[2]) * 0.5f
                    };
                    float[] rot = new float[]{0f, 0f, 0f};

                    if (eObj.has("rotation") && eObj.get("rotation").isJsonObject()) {
                        JsonObject rObj = eObj.getAsJsonObject("rotation");
                        if (rObj.has("origin")) {
                            origin = readVec3(rObj.get("origin"), origin[0], origin[1], origin[2]);
                        }
                        if (rObj.has("axis") && rObj.has("angle")) {
                            String axis = rObj.get("axis").getAsString();
                            float angle = rObj.get("angle").getAsFloat();
                            if ("x".equalsIgnoreCase(axis)) rot[0] = angle;
                            else if ("y".equalsIgnoreCase(axis)) rot[1] = angle;
                            else if ("z".equalsIgnoreCase(axis)) rot[2] = angle;
                        } else {
                            if (rObj.has("x")) rot[0] = rObj.get("x").getAsFloat();
                            if (rObj.has("y")) rot[1] = rObj.get("y").getAsFloat();
                            if (rObj.has("z")) rot[2] = rObj.get("z").getAsFloat();
                        }
                    }

                    // Transform from Blockbench North (-Z) to CityVehicles Forward (+Z)
                    float fx = round4(-(Math.max(from[0], to[0]) - centerX) * scale);
                    float tx = round4(-(Math.min(from[0], to[0]) - centerX) * scale);
                    float fy = round4((Math.min(from[1], to[1]) - groundY) * scale);
                    float ty = round4((Math.max(from[1], to[1]) - groundY) * scale);
                    float fz = round4(-(Math.max(from[2], to[2]) - centerZ) * scale);
                    float tz = round4(-(Math.min(from[2], to[2]) - centerZ) * scale);

                    float px = round4(-(origin[0] - centerX) * scale);
                    float py = round4((origin[1] - groundY) * scale);
                    float pz = round4(-(origin[2] - centerZ) * scale);

                    float rx = round4(-rot[0]);
                    float ry = round4(rot[1]);
                    float rz = round4(-rot[2]);

                    int[] rgbaAndFlags = sampleFaces(eObj, texturesByKey, texturePathsByKey);
                    int rgb = rgbaAndFlags[0];
                    int alpha = rgbaAndFlags[1];
                    boolean isNonBodyPart = rgbaAndFlags[2] == 1;
                    int opaquePermille = rgbaAndFlags[3];

                    float rawDx = Math.abs(to[0] - from[0]);
                    float rawDy = Math.abs(to[1] - from[1]);
                    float rawDz = Math.abs(to[2] - from[2]);
                    boolean isThinPlane = (rawDx < 0.05f || rawDy < 0.05f || rawDz < 0.05f);

                    if (isThinPlane && opaquePermille < 200) {
                        // Skip mostly-transparent 2D decal planes (e.g. 1px door seam lines) so they don't become solid walls
                        continue;
                    }

                    boolean glass = (alpha > 15 && alpha < 215);
                    int r = (rgb >> 16) & 0xFF;
                    int g = (rgb >> 8) & 0xFF;
                    int b = rgb & 0xFF;
                    int luma = (r * 299 + g * 587 + b * 114) / 1000;
                    boolean dyeable = !glass && !isNonBodyPart && luma >= 55 && fy >= 0.22f;
                    boolean emissive = false;

                    BoneRole role = glass ? BoneRole.GLASS_WINDOW : (dyeable ? BoneRole.PAINTABLE_BODY : BoneRole.CHASSIS);
                    Material mat = BlockColorPalette.matchMaterial(rgb, alpha, role);

                    int flags = (dyeable ? 1 : 0) | (emissive ? 2 : 0) | (glass ? 4 : 0);

                    if (isThinPlane && opaquePermille < 850 && rawDx < 0.05f && rawDz > 4.0f && rawDy > 2.0f
                            && Math.abs(rx) < 0.1f && Math.abs(ry) < 0.1f && Math.abs(rz) < 0.1f) {
                        if (sliceVerticalCutoutPlane(eObj, texturesByKey, from, to, centerX, groundY, centerZ, scale,
                                mat.name(), rgb, flags, compiledCubes)) {
                            continue;
                        }
                    }

                    JsonArray cArr = new JsonArray();
                    cArr.add(mat.name());
                    cArr.add(rgb);
                    cArr.add(fx);
                    cArr.add(fy);
                    cArr.add(fz);
                    cArr.add(tx);
                    cArr.add(ty);
                    cArr.add(tz);
                    cArr.add(px);
                    cArr.add(py);
                    cArr.add(pz);
                    cArr.add(rx);
                    cArr.add(ry);
                    cArr.add(rz);
                    cArr.add(flags);
                    compiledCubes.add(cArr);
                }

                outRoot.add(String.valueOf(cmd), compiledCubes);
                compiledCount++;
            }
        }

        Files.createDirectories(outputJsonPath.getParent());
        try (Writer writer = Files.newBufferedWriter(outputJsonPath, StandardCharsets.UTF_8)) {
            new Gson().toJson(outRoot, writer);
        }
        return compiledCount;
    }

    private static boolean sliceVerticalCutoutPlane(
            JsonObject elementObj,
            Map<String, BufferedImage> texturesByKey,
            float[] from,
            float[] to,
            float centerX,
            float groundY,
            float centerZ,
            float scale,
            String matName,
            int rgb,
            int flags,
            JsonArray compiledCubes
    ) {
        if (!elementObj.has("faces") || !elementObj.get("faces").isJsonObject() || texturesByKey.isEmpty()) {
            return false;
        }
        JsonObject faces = elementObj.getAsJsonObject("faces");
        JsonObject face = faces.has("west") && faces.get("west").isJsonObject()
                ? faces.getAsJsonObject("west")
                : (faces.has("east") && faces.get("east").isJsonObject() ? faces.getAsJsonObject("east") : null);
        boolean isWest = faces.has("west") && faces.get("west").isJsonObject();
        if (face == null || !face.has("texture") || !face.has("uv")) return false;

        String texKey = face.get("texture").getAsString();
        if (texKey.startsWith("#")) texKey = texKey.substring(1);
        BufferedImage img = texturesByKey.get(texKey);
        if (img == null) return false;

        JsonArray uv = face.getAsJsonArray("uv");
        if (uv.size() < 4) return false;
        float u1 = uv.get(0).getAsFloat();
        float v1 = uv.get(1).getAsFloat();
        float u2 = uv.get(2).getAsFloat();
        float v2 = uv.get(3).getAsFloat();

        float scaleX = img.getWidth() / 16.0f;
        float scaleY = img.getHeight() / 16.0f;

        float minZ = Math.min(from[2], to[2]);
        float maxZ = Math.max(from[2], to[2]);
        float minY = Math.min(from[1], to[1]);
        float maxY = Math.max(from[1], to[1]);

        int slices = 8;
        boolean emittedAny = false;
        float fx = round4(-(Math.max(from[0], to[0]) - centerX) * scale);
        float tx = round4(-(Math.min(from[0], to[0]) - centerX) * scale);

        int yPixTop = clamp((int) Math.floor(Math.min(v1, v2) * scaleY + 0.05f), 0, img.getHeight() - 1);
        int yPixBot = clamp((int) Math.floor(Math.max(v1, v2) * scaleY - 0.05f), 0, img.getHeight() - 1);
        if (yPixBot <= yPixTop) return false;

        for (int s = 0; s < slices; s++) {
            float t0 = (float) s / slices;
            float t1 = (float) (s + 1) / slices;
            float z0 = minZ + (maxZ - minZ) * t0;
            float z1 = minZ + (maxZ - minZ) * t1;

            // On a west face, U progresses from minZ (u1) to maxZ (u2); on an east face, from maxZ (u1) to minZ (u2)
            float uAtZ0 = isWest ? (u1 + (u2 - u1) * t0) : (u1 + (u2 - u1) * (1.0f - t0));
            float uAtZ1 = isWest ? (u1 + (u2 - u1) * t1) : (u1 + (u2 - u1) * (1.0f - t1));

            int xMin = clamp((int) Math.floor(Math.min(uAtZ0, uAtZ1) * scaleX + 0.05f), 0, img.getWidth() - 1);
            int xMax = clamp((int) Math.floor(Math.max(uAtZ0, uAtZ1) * scaleX - 0.05f), 0, img.getWidth() - 1);

            int firstOpaqueY = -1;
            int lastOpaqueY = -1;
            for (int y = yPixTop; y <= yPixBot; y++) {
                boolean rowOpaque = false;
                for (int x = xMin; x <= xMax; x++) {
                    int a = (img.getRGB(x, y) >>> 24) & 0xFF;
                    if (a >= 40) {
                        rowOpaque = true;
                        break;
                    }
                }
                if (rowOpaque) {
                    if (firstOpaqueY == -1) firstOpaqueY = y;
                    lastOpaqueY = y;
                }
            }

            if (firstOpaqueY == -1) continue;

            // V goes from top (maxY at yPixTop) to bottom (minY at yPixBot)
            float fracTop = (float) (firstOpaqueY - yPixTop) / (float) (yPixBot - yPixTop);
            float fracBot = (float) (lastOpaqueY + 1 - yPixTop) / (float) (yPixBot - yPixTop);
            fracTop = Math.max(0f, Math.min(1f, fracTop));
            fracBot = Math.max(0f, Math.min(1f, fracBot));

            float sliceMaxY = maxY - (maxY - minY) * fracTop;
            float sliceMinY = maxY - (maxY - minY) * fracBot;
            if (sliceMaxY - sliceMinY < 0.15f) continue;

            float fy = round4((sliceMinY - groundY) * scale);
            float ty = round4((sliceMaxY - groundY) * scale);
            float fz = round4(-(z1 - centerZ) * scale);
            float tz = round4(-(z0 - centerZ) * scale);

            float px = round4((fx + tx) * 0.5f);
            float py = round4((fy + ty) * 0.5f);
            float pz = round4((fz + tz) * 0.5f);

            JsonArray cArr = new JsonArray();
            cArr.add(matName);
            cArr.add(rgb);
            cArr.add(fx);
            cArr.add(fy);
            cArr.add(fz);
            cArr.add(tx);
            cArr.add(ty);
            cArr.add(tz);
            cArr.add(px);
            cArr.add(py);
            cArr.add(pz);
            cArr.add(0f);
            cArr.add(0f);
            cArr.add(0f);
            cArr.add(flags);
            compiledCubes.add(cArr);
            emittedAny = true;
        }
        return emittedAny;
    }

    private static int[] sampleFaces(JsonObject elementObj, Map<String, BufferedImage> texturesByKey, Map<String, String> texturePathsByKey) {
        if (!elementObj.has("faces") || !elementObj.get("faces").isJsonObject() || texturesByKey.isEmpty()) {
            return new int[]{0x9E9E9E, 255, 0, 1000};
        }
        JsonObject faces = elementObj.getAsJsonObject("faces");
        long totalR = 0, totalG = 0, totalB = 0, totalA = 0, count = 0, gridPixels = 0;
        boolean nonBodyTex = false;

        for (String faceName : faces.keySet()) {
            JsonElement fEl = faces.get(faceName);
            if (!fEl.isJsonObject()) continue;
            JsonObject face = fEl.getAsJsonObject();
            if (!face.has("texture")) continue;
            String texKey = face.get("texture").getAsString();
            if (texKey.startsWith("#")) texKey = texKey.substring(1);

            String texPath = texturePathsByKey.getOrDefault(texKey, "");
            if (texPath.contains("tire") || texPath.contains("wheel") || texPath.contains("seat")
                    || texPath.contains("dashboard") || texPath.contains("steering")) {
                nonBodyTex = true;
            }

            BufferedImage img = texturesByKey.get(texKey);
            if (img == null) {
                img = texturesByKey.values().iterator().next();
            }
            if (img == null || !face.has("uv") || !face.get("uv").isJsonArray()) continue;
            JsonArray uv = face.getAsJsonArray("uv");
            if (uv.size() < 4) continue;

            float u1 = uv.get(0).getAsFloat();
            float v1 = uv.get(1).getAsFloat();
            float u2 = uv.get(2).getAsFloat();
            float v2 = uv.get(3).getAsFloat();

            // Standard Minecraft .json UV coordinates are always in [0..16] space
            float scaleX = img.getWidth() / 16.0f;
            float scaleY = img.getHeight() / 16.0f;

            float minU = Math.min(u1, u2) * scaleX;
            float maxU = Math.max(u1, u2) * scaleX;
            float minV = Math.min(v1, v2) * scaleY;
            float maxV = Math.max(v1, v2) * scaleY;

            // Inset by 0.05 pixels so [10.0 .. 11.0] samples pixel 10 only and never bleeds into pixel 11
            int xMin = clamp((int) Math.floor(minU + 0.05f), 0, img.getWidth() - 1);
            int xMax = clamp((int) Math.floor(Math.max(minU + 0.05f, maxU - 0.05f)), 0, img.getWidth() - 1);
            int yMin = clamp((int) Math.floor(minV + 0.05f), 0, img.getHeight() - 1);
            int yMax = clamp((int) Math.floor(Math.max(minV + 0.05f, maxV - 0.05f)), 0, img.getHeight() - 1);

            for (int y = yMin; y <= yMax; y++) {
                for (int x = xMin; x <= xMax; x++) {
                    gridPixels++;
                    int argb = img.getRGB(x, y);
                    int a = (argb >>> 24) & 0xFF;
                    if (a < 25) continue;
                    totalA += a;
                    totalR += (argb >>> 16) & 0xFF;
                    totalG += (argb >>> 8) & 0xFF;
                    totalB += argb & 0xFF;
                    count++;
                }
            }
        }

        int opaquePermille = gridPixels > 0 ? (int) ((count * 1000L) / gridPixels) : 1000;
        if (count == 0) {
            return new int[]{0x9E9E9E, 255, nonBodyTex ? 1 : 0, 0};
        }
        int avgR = (int) (totalR / count);
        int avgG = (int) (totalG / count);
        int avgB = (int) (totalB / count);
        int avgA = (int) (totalA / count);
        int rgb = ((avgR & 0xFF) << 16) | ((avgG & 0xFF) << 8) | (avgB & 0xFF);
        return new int[]{rgb, avgA, nonBodyTex ? 1 : 0, opaquePermille};
    }

    private static String resolveModelZipPath(ZipFile zf, String modelRef) {
        String[] parts = modelRef.split(":", 2);
        String ns = parts.length > 1 ? parts[0] : "minecraft";
        String path = parts.length > 1 ? parts[1] : parts[0];
        String p1 = "assets/" + ns + "/models/" + path + ".json";
        if (zf.getEntry(p1) != null) return p1;
        String p2 = "assets/" + ns + "/models/vehicles/" + path + ".json";
        if (zf.getEntry(p2) != null) return p2;
        return null;
    }

    private static String resolveTextureZipPath(ZipFile zf, String texRef) {
        String[] parts = texRef.split(":", 2);
        String ns = parts.length > 1 ? parts[0] : "minecraft";
        String path = parts.length > 1 ? parts[1] : parts[0];
        String p1 = "assets/" + ns + "/textures/" + path + ".png";
        if (zf.getEntry(p1) != null) return p1;
        String p2 = "assets/" + ns + "/textures/vehicles/" + path + ".png";
        if (zf.getEntry(p2) != null) return p2;
        return null;
    }

    private static float[] readVec3(JsonElement el, float dx, float dy, float dz) {
        if (el == null || !el.isJsonArray()) return new float[]{dx, dy, dz};
        JsonArray arr = el.getAsJsonArray();
        if (arr.size() < 3) return new float[]{dx, dy, dz};
        return new float[]{arr.get(0).getAsFloat(), arr.get(1).getAsFloat(), arr.get(2).getAsFloat()};
    }

    private static float round4(float val) {
        return Math.round(val * 10000.0f) / 10000.0f;
    }

    private static int clamp(int val, int min, int max) {
        return Math.max(min, Math.min(max, val));
    }
}
