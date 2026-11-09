package com.cityvehicles.render;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.NamespacedKey;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Generates a Nexo-compatible external resource pack ({@code CityVehicles-TintablePack.zip}) that makes all
 * VehiclesPlus / Nexo 3D vehicle models color-tintable via {@code minecraft:dye} tinting.
 *
 * <p>How it works for each vehicle model in {@code assets/minecraft/items/leather_boots.json}:
 * <ol>
 *   <li>Classifies each 3D element face into <b>paintable bodywork</b> vs <b>non-paintable detail</b>
 *       (tires, wheels, rims, glass/windows, headlights/taillights, interior/seats/dashboard/steering, undercarriage).</li>
 *   <li>Adds {@code "tintindex": 0} only to the paintable body faces.</li>
 *   <li>Normalizes the UV regions of paintable body faces into high-contrast neutral luminance textures
 *       ({@code assets/cityvehicles/textures/vehicles/*_tint.png}) so multiplying by any RGB dye color produces
 *       vibrant, accurate paint colors while preserving specular highlights, panel seams, and ambient occlusion.</li>
 *   <li>Emits {@code assets/cityvehicles/items/vehicles/<name>.json} and {@code assets/cityvehicles/models/vehicles/<name>.json}
 *       for painted vehicles ({@code paintRgb >= 0}), while leaving unpainted vehicles ({@code paintRgb == -1}) on
 *       their original multi-color Nexo model.</li>
 * </ol>
 */
public final class TintablePackGenerator {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private static final List<String> NON_PAINT_KEYWORDS = List.of(
            "wheel", "tire", "tyre", "rim", "seat", "chair", "interior", "dashboard",
            "steer", "window", "glass", "windshield", "light", "lamp", "headlight",
            "taillight", "brake", "plate", "license", "engine", "exhaust", "muffler",
            "grill", "grille", "mirror", "wiper", "rotor", "propeller", "track", "tread"
    );

    private static volatile Map<Integer, NamespacedKey> cachedCmdToTintModel;

    public record GenerationReport(
            int modelsProcessed,
            int tintableFacesMarked,
            int texturesGenerated,
            Path outputZipPath
    ) {}

    /**
     * Looks up the tintable item model key ({@code cityvehicles:vehicles/<model_name>}) for a Nexo
     * {@code LEATHER_BOOTS} CustomModelData id.
     */
    public static NamespacedKey getTintableItemModel(int customModelData) {
        Map<Integer, NamespacedKey> map = loadBundledMapping();
        return map.get(customModelData);
    }

    public static Map<Integer, NamespacedKey> loadBundledMapping() {
        Map<Integer, NamespacedKey> local = cachedCmdToTintModel;
        if (local != null) {
            return local;
        }
        Map<Integer, NamespacedKey> parsed = new HashMap<>();
        try (InputStream in = TintablePackGenerator.class.getClassLoader()
                .getResourceAsStream("vehiclesplus/tintable_models.json")) {
            if (in != null) {
                String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
                for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                    try {
                        int cmd = Integer.parseInt(entry.getKey());
                        NamespacedKey key = NamespacedKey.fromString(entry.getValue().getAsString());
                        if (key != null) {
                            parsed.put(cmd, key);
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        } catch ( Exception ignored) {
        }
        cachedCmdToTintModel = Map.copyOf(parsed);
        return cachedCmdToTintModel;
    }

    /**
     * Reads a Nexo resource pack zip and writes the tintable overlay pack zip plus optional CMD mapping JSON.
     */
    public GenerationReport generateFromNexoPack(Path nexoPackZip, Path outputPackZip, Path optionalMappingJsonOut) throws IOException {
        Map<String, byte[]> zipEntries = new LinkedHashMap<>();
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(nexoPackZip))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (!entry.isDirectory()) {
                    zipEntries.put(entry.getName(), zis.readAllBytes());
                }
            }
        }

        byte[] leatherBootsBytes = zipEntries.get("assets/minecraft/items/leather_boots.json");
        if (leatherBootsBytes == null) {
            throw new IOException("assets/minecraft/items/leather_boots.json not found in " + nexoPackZip);
        }

        JsonObject leatherBoots = JsonParser.parseString(new String(leatherBootsBytes, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonArray entries = leatherBoots.getAsJsonObject("model").getAsJsonArray("entries");

        Map<Integer, String> cmdToModelRef = new LinkedHashMap<>();
        Set<String> uniqueModelRefs = new HashSet<>();
        for (JsonElement el : entries) {
            JsonObject entryObj = el.getAsJsonObject();
            int threshold = entryObj.get("threshold").getAsInt();
            JsonObject modelObj = entryObj.getAsJsonObject("model");
            if (modelObj != null && modelObj.has("model")) {
                String modelRef = modelObj.get("model").getAsString();
                String[] parts = modelRef.split(":", 2);
                String ns = parts.length == 2 ? parts[0] : "minecraft";
                String rel = parts.length == 2 ? parts[1] : parts[0];
                if (zipEntries.containsKey("assets/" + ns + "/models/" + rel + ".json")) {
                    cmdToModelRef.put(threshold, modelRef);
                    uniqueModelRefs.add(modelRef);
                }
            }
        }

        // Cache decoded PNG images from the source pack
        Map<String, BufferedImage> sourceImages = new HashMap<>();
        // Track which UV rectangles [x0, y0, x1, y1] on each texture path belong to paintable body faces
        Map<String, boolean[][]> paintablePixelMasks = new HashMap<>();

        Map<String, JsonObject> processedTintModels = new LinkedHashMap<>();
        Map<String, JsonObject> processedBaseModels = new LinkedHashMap<>();
        int totalTintableFaces = 0;

        for (String modelRef : uniqueModelRefs) {
            String[] parts = modelRef.split(":", 2);
            if (parts.length != 2) continue;
            String namespace = parts[0];
            String relModelPath = parts[1]; // e.g. vehicles/carolla_1
            String zipModelPath = "assets/" + namespace + "/models/" + relModelPath + ".json";
            byte[] modelBytes = zipEntries.get(zipModelPath);
            if (modelBytes == null) continue;

            JsonObject modelJson = JsonParser.parseString(new String(modelBytes, StandardCharsets.UTF_8)).getAsJsonObject();
            JsonObject baseModelCopy = modelJson.deepCopy();
            JsonObject tintModelCopy = modelJson.deepCopy();

            JsonObject texturesObj = tintModelCopy.has("textures") && tintModelCopy.get("textures").isJsonObject()
                    ? tintModelCopy.getAsJsonObject("textures")
                    : null;
            JsonArray elementsArr = tintModelCopy.has("elements") && tintModelCopy.get("elements").isJsonArray()
                    ? tintModelCopy.getAsJsonArray("elements")
                    : null;
            JsonArray baseElementsArr = baseModelCopy.has("elements") && baseModelCopy.get("elements").isJsonArray()
                    ? baseModelCopy.getAsJsonArray("elements")
                    : null;

            if (texturesObj == null || elementsArr == null) continue;

            // Load all textures referenced by this model
            Map<String, String> texKeyToRef = new HashMap<>();
            Map<String, BufferedImage> texKeyToImg = new HashMap<>();
            for (Map.Entry<String, JsonElement> texEntry : texturesObj.entrySet()) {
                if (!texEntry.getValue().isJsonPrimitive()) continue;
                String texRef = texEntry.getValue().getAsString();
                texKeyToRef.put(texEntry.getKey(), texRef);
                BufferedImage img = loadTexture(texRef, zipEntries, sourceImages);
                if (img != null) {
                    texKeyToImg.put(texEntry.getKey(), img);
                }
            }

            Set<String> taintedTextureKeys = new HashSet<>();

            for (int i = 0; i < elementsArr.size(); i++) {
                JsonObject elem = elementsArr.get(i).getAsJsonObject();
                JsonObject baseElem = baseElementsArr.get(i).getAsJsonObject();
                String elemName = elem.has("name") ? elem.get("name").getAsString().toLowerCase(Locale.ROOT) : "";
                if (containsNonPaintKeyword(elemName)) {
                    continue;
                }

                float minY = 0f, maxY = 16f;
                if (elem.has("from") && elem.has("to")) {
                    JsonArray from = elem.getAsJsonArray("from");
                    JsonArray to = elem.getAsJsonArray("to");
                    minY = Math.min(from.get(1).getAsFloat(), to.get(1).getAsFloat());
                    maxY = Math.max(from.get(1).getAsFloat(), to.get(1).getAsFloat());
                }
                // Skip low undercarriage / bottom tire treads near ground level
                if (maxY < 2.2f && minY < 1.0f) {
                    continue;
                }

                if (!elem.has("faces") || !elem.get("faces").isJsonObject()) continue;
                JsonObject faces = elem.getAsJsonObject("faces");
                JsonObject baseFaces = baseElem.getAsJsonObject("faces");

                for (Map.Entry<String, JsonElement> faceEntry : faces.entrySet()) {
                    JsonObject faceObj = faceEntry.getValue().getAsJsonObject();
                    JsonObject baseFaceObj = baseFaces.getAsJsonObject(faceEntry.getKey());
                    if (!faceObj.has("texture")) continue;

                    String rawTexKey = faceObj.get("texture").getAsString();
                    String texKey = rawTexKey.startsWith("#") ? rawTexKey.substring(1) : rawTexKey;
                    String texRef = texKeyToRef.getOrDefault(texKey, "");
                    if (containsNonPaintKeyword(texKey.toLowerCase(Locale.ROOT))
                            || containsNonPaintKeyword(texRef.toLowerCase(Locale.ROOT))) {
                        continue;
                    }

                    BufferedImage img = texKeyToImg.get(texKey);
                    float[] uv = extractUv(faceObj);
                    if (img != null && !isPaintableUvRegion(img, uv)) {
                        continue;
                    }

                    // Mark face as tintable (tintindex: 0)
                    faceObj.addProperty("tintindex", 0);
                    baseFaceObj.addProperty("tintindex", 0);
                    taintedTextureKeys.add(texKey);
                    totalTintableFaces++;

                    if (img != null && !texRef.isEmpty()) {
                        boolean[][] mask = paintablePixelMasks.computeIfAbsent(
                                texRef,
                                k -> new boolean[img.getHeight()][img.getWidth()]
                        );
                        markUvRegionOnMask(mask, img.getWidth(), img.getHeight(), uv);
                    }
                }
            }

            // Point tainted textures in the cityvehicles tint model to their luminance-normalized *_tint counterparts
            for (String texKey : taintedTextureKeys) {
                String origRef = texKeyToRef.get(texKey);
                if (origRef == null) continue;
                String shortTexName = extractShortName(origRef);
                texturesObj.addProperty(texKey, "cityvehicles:vehicles/" + shortTexName + "_tint");
            }

            String shortModelName = extractShortName(relModelPath);
            processedTintModels.put(shortModelName, tintModelCopy);
            processedBaseModels.put(zipModelPath, baseModelCopy);
        }

        // Write output zip
        Files.createDirectories(outputPackZip.getParent());
        int generatedTextures = 0;
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(outputPackZip))) {
            // pack.mcmeta
            JsonObject mcmeta = new JsonObject();
            JsonObject packObj = new JsonObject();
            packObj.addProperty("pack_format", 46);
            packObj.addProperty("description", "CityVehicles Tintable 3D Vehicle Pack");
            mcmeta.add("pack", packObj);
            writeZipEntry(zos, "pack.mcmeta", GSON.toJson(mcmeta).getBytes(StandardCharsets.UTF_8));

            // 1. Write luminance-normalized body textures under assets/cityvehicles/textures/vehicles/<name>_tint.png
            for (Map.Entry<String, boolean[][]> maskEntry : paintablePixelMasks.entrySet()) {
                String texRef = maskEntry.getKey();
                BufferedImage srcImg = sourceImages.get(texRef);
                if (srcImg == null) continue;

                BufferedImage normalized = createNormalizedPaintTexture(srcImg, maskEntry.getValue());
                String shortTexName = extractShortName(texRef);

                ByteArrayOutputStream pngOut = new ByteArrayOutputStream();
                ImageIO.write(normalized, "png", pngOut);
                writeZipEntry(zos, "assets/cityvehicles/textures/vehicles/" + shortTexName + "_tint.png", pngOut.toByteArray());
                generatedTextures++;
            }

            // 2. Write tintable models & 1.21.4+/26.3 item definitions under assets/cityvehicles/
            for (Map.Entry<String, JsonObject> modelEntry : processedTintModels.entrySet()) {
                String modelName = modelEntry.getKey();
                byte[] modelBytes = GSON.toJson(modelEntry.getValue()).getBytes(StandardCharsets.UTF_8);
                writeZipEntry(zos, "assets/cityvehicles/models/vehicles/" + modelName + ".json", modelBytes);

                // Item definition: assets/cityvehicles/items/vehicles/<modelName>.json
                JsonObject itemDef = new JsonObject();
                JsonObject modelNode = new JsonObject();
                modelNode.addProperty("type", "minecraft:model");
                modelNode.addProperty("model", "cityvehicles:vehicles/" + modelName);
                JsonArray tints = new JsonArray();
                JsonObject dyeTint = new JsonObject();
                dyeTint.addProperty("type", "minecraft:dye");
                dyeTint.addProperty("default", -1);
                tints.add(dyeTint);
                modelNode.add("tints", tints);
                itemDef.add("model", modelNode);
                writeZipEntry(
                        zos,
                        "assets/cityvehicles/items/vehicles/" + modelName + ".json",
                        GSON.toJson(itemDef).getBytes(StandardCharsets.UTF_8)
                );
            }

            // 3. Also write the tintindex-enabled base models so direct LEATHER_BOOTS CMD dyeing works too
            for (Map.Entry<String, JsonObject> baseEntry : processedBaseModels.entrySet()) {
                writeZipEntry(
                        zos,
                        baseEntry.getKey(),
                        GSON.toJson(baseEntry.getValue()).getBytes(StandardCharsets.UTF_8)
                );
            }
        }

        // Write optional CMD -> cityvehicles:vehicles/<modelName> mapping JSON
        if (optionalMappingJsonOut != null) {
            JsonObject mapJson = new JsonObject();
            Map<Integer, NamespacedKey> runtimeMap = new HashMap<>();
            for (Map.Entry<Integer, String> entry : cmdToModelRef.entrySet()) {
                String ref = entry.getValue();
                String shortName = extractShortName(ref);
                String tintKey = "cityvehicles:vehicles/" + shortName;
                mapJson.addProperty(String.valueOf(entry.getKey()), tintKey);
                NamespacedKey nk = NamespacedKey.fromString(tintKey);
                if (nk != null) {
                    runtimeMap.put(entry.getKey(), nk);
                }
            }
            Files.createDirectories(optionalMappingJsonOut.getParent());
            Files.writeString(optionalMappingJsonOut, GSON.toJson(mapJson), StandardCharsets.UTF_8);
            cachedCmdToTintModel = Map.copyOf(runtimeMap);
        }

        return new GenerationReport(
                processedTintModels.size(),
                totalTintableFaces,
                generatedTextures,
                outputPackZip
        );
    }

    private static String extractShortName(String ref) {
        int slash = ref.lastIndexOf('/');
        int colon = ref.lastIndexOf(':');
        int idx = Math.max(slash, colon);
        return idx >= 0 ? ref.substring(idx + 1) : ref;
    }

    private static boolean containsNonPaintKeyword(String lower) {
        if (lower == null || lower.isEmpty()) return false;
        for (String kw : NON_PAINT_KEYWORDS) {
            if (lower.contains(kw)) return true;
        }
        return false;
    }

    private static float[] extractUv(JsonObject faceObj) {
        if (faceObj.has("uv") && faceObj.get("uv").isJsonArray()) {
            JsonArray uvArr = faceObj.getAsJsonArray("uv");
            if (uvArr.size() >= 4) {
                return new float[]{
                        uvArr.get(0).getAsFloat(),
                        uvArr.get(1).getAsFloat(),
                        uvArr.get(2).getAsFloat(),
                        uvArr.get(3).getAsFloat()
                };
            }
        }
        return new float[]{0f, 0f, 16f, 16f};
    }

    /**
     * Checks whether the pixels inside a face's UV rectangle represent paintable bodywork rather than
     * translucent window glass or pitch-black tire rubber / trim.
     */
    private static boolean isPaintableUvRegion(BufferedImage img, float[] uv) {
        int w = img.getWidth();
        int h = img.getHeight();
        int x0 = clamp((int) Math.floor(Math.min(uv[0], uv[2]) / 16.0 * w), 0, w - 1);
        int x1 = clamp((int) Math.ceil(Math.max(uv[0], uv[2]) / 16.0 * w), x0 + 1, w);
        int y0 = clamp((int) Math.floor(Math.min(uv[1], uv[3]) / 16.0 * h), 0, h - 1);
        int y1 = clamp((int) Math.ceil(Math.max(uv[1], uv[3]) / 16.0 * h), y0 + 1, h);

        long totalAlpha = 0;
        long totalLuma = 0;
        int visiblePixels = 0;
        int totalPixels = 0;

        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                int argb = img.getRGB(x, y);
                int a = (argb >>> 24) & 0xFF;
                totalAlpha += a;
                totalPixels++;
                if (a > 30) {
                    int r = (argb >>> 16) & 0xFF;
                    int g = (argb >>> 8) & 0xFF;
                    int b = argb & 0xFF;
                    int luma = (r * 77 + g * 150 + b * 29) >> 8;
                    totalLuma += luma;
                    visiblePixels++;
                }
            }
        }
        if (totalPixels == 0 || visiblePixels == 0) return false;
        double avgAlpha = (double) totalAlpha / totalPixels;
        double avgLuma = (double) totalLuma / visiblePixels;

        // Translucent window glass (avgAlpha < 225) or very dark rubber/undercarriage trim (avgLuma < 42)
        return avgAlpha >= 225.0 && avgLuma >= 42.0;
    }

    private static void markUvRegionOnMask(boolean[][] mask, int w, int h, float[] uv) {
        int x0 = clamp((int) Math.floor(Math.min(uv[0], uv[2]) / 16.0 * w), 0, w - 1);
        int x1 = clamp((int) Math.ceil(Math.max(uv[0], uv[2]) / 16.0 * w), x0 + 1, w);
        int y0 = clamp((int) Math.floor(Math.min(uv[1], uv[3]) / 16.0 * h), 0, h - 1);
        int y1 = clamp((int) Math.ceil(Math.max(uv[1], uv[3]) / 16.0 * h), y0 + 1, h);
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                mask[y][x] = true;
            }
        }
    }

    /**
     * Converts paintable UV pixels into high-contrast neutral luminance (bright silver/white shading)
     * so multiplying by {@code LeatherArmorMeta} dye RGB produces clean, vibrant colors while preserving
     * panel lines, ambient occlusion, and specular highlights.
     */
    private static BufferedImage createNormalizedPaintTexture(BufferedImage src, boolean[][] mask) {
        int w = src.getWidth();
        int h = src.getHeight();
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);

        // Compute average luminance of masked paintable pixels so dark-colored cars are brightened proportionally
        long sumLuma = 0;
        int count = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (!mask[y][x]) continue;
                int argb = src.getRGB(x, y);
                int a = (argb >>> 24) & 0xFF;
                if (a < 220) continue;
                int r = (argb >>> 16) & 0xFF;
                int g = (argb >>> 8) & 0xFF;
                int b = argb & 0xFF;
                int luma = (r * 77 + g * 150 + b * 29) >> 8;
                if (luma >= 38) {
                    sumLuma += luma;
                    count++;
                }
            }
        }
        double avgLuma = count > 0 ? (double) sumLuma / count : 160.0;
        // Target average luma around 215 so vertex color multiplication stays bright and vivid
        double gain = clampDouble(215.0 / Math.max(60.0, avgLuma), 1.0, 2.4);

        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int argb = src.getRGB(x, y);
                if (!mask[y][x]) {
                    out.setRGB(x, y, argb);
                    continue;
                }
                int a = (argb >>> 24) & 0xFF;
                if (a < 220) {
                    out.setRGB(x, y, argb);
                    continue;
                }
                int r = (argb >>> 16) & 0xFF;
                int g = (argb >>> 8) & 0xFF;
                int b = argb & 0xFF;
                int luma = (r * 77 + g * 150 + b * 29) >> 8;
                // Keep very dark panel gaps/tire edges dark for crisp contrast
                if (luma < 34) {
                    int darkGray = clamp((int) (luma * 1.15), 0, 255);
                    out.setRGB(x, y, (a << 24) | (darkGray << 16) | (darkGray << 8) | darkGray);
                    continue;
                }
                int normalizedGray = clamp((int) Math.round(luma * gain + 18.0), 85, 255);
                out.setRGB(x, y, (a << 24) | (normalizedGray << 16) | (normalizedGray << 8) | normalizedGray);
            }
        }
        return out;
    }

    private static BufferedImage loadTexture(String texRef, Map<String, byte[]> zipEntries, Map<String, BufferedImage> cache) {
        if (cache.containsKey(texRef)) {
            return cache.get(texRef);
        }
        String[] parts = texRef.split(":", 2);
        String ns = parts.length == 2 ? parts[0] : "minecraft";
        String rel = parts.length == 2 ? parts[1] : parts[0];
        String zipPath = "assets/" + ns + "/textures/" + rel + ".png";
        byte[] bytes = zipEntries.get(zipPath);
        if (bytes == null) {
            cache.put(texRef, null);
            return null;
        }
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
            cache.put(texRef, img);
            return img;
        } catch (IOException e) {
            cache.put(texRef, null);
            return null;
        }
    }

    private static void writeZipEntry(ZipOutputStream zos, String name, byte[] data) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        zos.putNextEntry(entry);
        zos.write(data);
        zos.closeEntry();
    }

    private static int clamp(int val, int min, int max) {
        return Math.max(min, Math.min(max, val));
    }

    private static double clampDouble(double val, double min, double max) {
        return Math.max(min, Math.min(max, val));
    }
}
