package com.cityvehicles.render;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.cityvehicles.model.BoneAnimation;
import com.cityvehicles.model.BoneNode;
import com.cityvehicles.model.BoneRole;
import com.cityvehicles.model.DisplayCubeSpec;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import org.bukkit.Material;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compiles Blockbench (.bbmodel) skeletal models (such as MWOF's carolla.bbmodel and explosion_vfx)
 * into 100% resource-pack-free DisplayEntity rigs.
 *
 * <p>Supports both Blockbench 4.x (inline outliner group metadata) and Blockbench 5.x
 * (where group name/origin/rotation are stored in the top-level {@code groups} array keyed by UUID).
 */
public final class BbModelZeroPackCompiler {

    private static final float BB_TO_BLOCK_SCALE = 1.0f / 16.0f;

    private record TextureData(BufferedImage image, float uvWidth, float uvHeight) {}

    private record GroupMeta(String uuid, String name, float[] origin, float[] rotation, boolean visibility) {}

    private record RawElement(
            String uuid,
            String name,
            float[] from,
            float[] to,
            float[] origin,
            float[] rotation,
            int sampledRgb,
            int sampledAlpha
    ) {}

    public VehicleTemplate compileFromPath(Path bbModelPath, String templateId, String displayName, VehicleCategory category) throws IOException {
        try (InputStream in = Files.newInputStream(bbModelPath)) {
            return compileFromStream(in, templateId, displayName, category);
        }
    }

    public VehicleTemplate compileFromStream(InputStream stream, String templateId, String displayName, VehicleCategory category) throws IOException {
        JsonObject root = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();

        float defaultUvWidth = 64f;
        float defaultUvHeight = 64f;
        if (root.has("resolution") && root.get("resolution").isJsonObject()) {
            JsonObject res = root.getAsJsonObject("resolution");
            if (res.has("width")) defaultUvWidth = res.get("width").getAsFloat();
            if (res.has("height")) defaultUvHeight = res.get("height").getAsFloat();
        }

        // 1. Decode embedded base64 PNG textures
        List<TextureData> textures = decodeTextures(root, defaultUvWidth, defaultUvHeight);

        // 2. Parse top-level "groups" metadata (Blockbench 5.0 stores bone names/origins/rotations here by UUID)
        Map<String, GroupMeta> groupsByUuid = parseGroups(root);

        // 3. Parse all cube elements by UUID and sample their UV face colors
        Map<String, RawElement> elementsByUuid = parseElements(root, textures, defaultUvWidth, defaultUvHeight);

        // 4. Parse outliner bone hierarchy and bind cubes to their parent bones
        Map<String, BoneNode> rawBones = new LinkedHashMap<>();
        List<DisplayCubeSpec> rawCubes = new ArrayList<>();
        List<SeatSpec> rawSeats = new ArrayList<>();

        if (root.has("outliner") && root.get("outliner").isJsonArray()) {
            JsonArray outliner = root.getAsJsonArray("outliner");
            for (JsonElement entry : outliner) {
                if (entry.isJsonObject()) {
                    parseOutlinerNode(entry.getAsJsonObject(), null, BoneRole.CHASSIS, groupsByUuid, elementsByUuid, rawBones, rawCubes, rawSeats);
                } else if (entry.isJsonPrimitive()) {
                    String elemUuid = entry.getAsString();
                    RawElement raw = elementsByUuid.get(elemUuid);
                    if (raw != null) {
                        DisplayCubeSpec cube = toDisplayCube(raw, "root", BoneRole.CHASSIS);
                        rawCubes.add(cube);
                    }
                }
            }
        }

        if (rawCubes.isEmpty() && !elementsByUuid.isEmpty()) {
            for (RawElement raw : elementsByUuid.values()) {
                rawCubes.add(toDisplayCube(raw, "root", BoneRole.CHASSIS));
            }
        }

        // 5. Compute raw model bounds and transform from Blockbench North (-Z) to CityVehicles Forward (+Z),
        // centered at (X=0, Z=0) and grounded at minY = 0.0
        float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE;
        float minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        float minZ = Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (DisplayCubeSpec c : rawCubes) {
            minX = Math.min(minX, c.minX());
            maxX = Math.max(maxX, c.minX() + c.widthX());
            minY = Math.min(minY, c.minY());
            maxY = Math.max(maxY, c.minY() + c.heightY());
            minZ = Math.min(minZ, c.minZ());
            maxZ = Math.max(maxZ, c.minZ() + c.depthZ());
        }
        float centerX = rawCubes.isEmpty() ? 0f : (minX + maxX) * 0.5f;
        float groundY = rawCubes.isEmpty() ? 0f : minY;
        float centerZ = rawCubes.isEmpty() ? 0f : (minZ + maxZ) * 0.5f;

        List<DisplayCubeSpec> allCubes = new ArrayList<>(rawCubes.size());
        Map<String, List<DisplayCubeSpec>> cubesByBone = new LinkedHashMap<>();

        for (DisplayCubeSpec c : rawCubes) {
            float fx = -(Math.max(c.from()[0], c.to()[0]) - centerX);
            float tx = -(Math.min(c.from()[0], c.to()[0]) - centerX);
            float fy = Math.min(c.from()[1], c.to()[1]) - groundY;
            float ty = Math.max(c.from()[1], c.to()[1]) - groundY;
            float fz = -(Math.max(c.from()[2], c.to()[2]) - centerZ);
            float tz = -(Math.min(c.from()[2], c.to()[2]) - centerZ);

            float px = -(c.pivot()[0] - centerX);
            float py = c.pivot()[1] - groundY;
            float pz = -(c.pivot()[2] - centerZ);
            float[] rot = new float[]{-c.rotationEulerDeg()[0], c.rotationEulerDeg()[1], -c.rotationEulerDeg()[2]};

            // Split shared left/right wheel bones so each wheel steers & spins around its own wheel center
            String targetBone = c.parentBone();
            if (c.role() == BoneRole.FRONT_WHEEL || c.role() == BoneRole.REAR_WHEEL) {
                float cubeMidX = (fx + tx) * 0.5f;
                targetBone = c.parentBone() + (cubeMidX < 0f ? "_left" : "_right");
            }

            DisplayCubeSpec flipped = new DisplayCubeSpec(
                    c.id(),
                    c.name(),
                    targetBone,
                    c.role(),
                    c.blockMaterial(),
                    c.itemMaterial(),
                    c.customModelData(),
                    c.rgbTint(),
                    new float[]{fx, fy, fz},
                    new float[]{tx, ty, tz},
                    new float[]{px, py, pz},
                    rot,
                    c.dyeable(),
                    c.emissive(),
                    c.textContent(),
                    c.blockDataString()
            );
            allCubes.add(flipped);
            cubesByBone.computeIfAbsent(targetBone, k -> new ArrayList<>()).add(flipped);
        }

        Map<String, BoneNode> bones = new LinkedHashMap<>();
        for (Map.Entry<String, BoneNode> entry : rawBones.entrySet()) {
            BoneNode b = entry.getValue();
            float[] bp = new float[]{
                    -(b.pivot()[0] - centerX),
                    b.pivot()[1] - groundY,
                    -(b.pivot()[2] - centerZ)
            };
            float[] br = new float[]{-b.rotationEulerDeg()[0], b.rotationEulerDeg()[1], -b.rotationEulerDeg()[2]};

            if (b.role() == BoneRole.FRONT_WHEEL || b.role() == BoneRole.REAR_WHEEL) {
                for (String suffix : List.of("_left", "_right")) {
                    String splitName = b.name() + suffix;
                    List<DisplayCubeSpec> wheelCubes = cubesByBone.getOrDefault(splitName, List.of());
                    if (!wheelCubes.isEmpty()) {
                        float[] wheelCenter = computeAverageCenter(wheelCubes, bp);
                        bones.put(splitName, new BoneNode(splitName, b.parentName(), b.role(), wheelCenter, br, List.of(), wheelCubes));
                    }
                }
            } else {
                bones.put(b.name(), new BoneNode(
                        b.name(), b.parentName(), b.role(), bp, br,
                        b.childBones(), cubesByBone.getOrDefault(b.name(), List.of())
                ));
            }
        }

        List<SeatSpec> seats = new ArrayList<>(rawSeats.size());
        for (SeatSpec s : rawSeats) {
            seats.add(new SeatSpec(
                    s.id(),
                    s.index(),
                    s.driver(),
                    -(s.xOffset() - centerX),
                    Math.max(0.2, s.yOffset() - groundY - 0.35),
                    -(s.zOffset() - centerZ),
                    s.yawOffset(),
                    s.parentBone()
            ));
        }
        if (seats.isEmpty()) {
            seats.add(new SeatSpec("p_driver", 0, true, 0.0, 0.35, 0.0, 0f, "bone"));
        }

        // 6. Parse all Blockbench animations
        Map<String, BoneAnimation> animations = parseAnimations(root);

        double width = rawCubes.isEmpty() ? 1.9 : Math.max(1.5, maxX - minX);
        double height = rawCubes.isEmpty() ? 1.6 : Math.max(1.4, maxY - minY);
        double length = rawCubes.isEmpty() ? 3.6 : Math.max(2.5, maxZ - minZ);

        VehicleStatSpec defaults = VehicleStatSpec.defaultForCategory(category);
        VehicleStatSpec stats = new VehicleStatSpec(
                defaults.baseMaxSpeedKmh(), defaults.maxSpeedUpgradeBonusKmh(), defaults.maxSpeedUpgradeStepKmh(), defaults.maxSpeedUpgradeCost(),
                defaults.baseFuelTankLiters(), defaults.maxFuelTankBonusLiters(), defaults.fuelTankUpgradeStepLiters(), defaults.fuelTankUpgradeCost(),
                defaults.fuelConsumptionRate(), defaults.fuelTypeId(),
                defaults.baseAcceleration(), defaults.maxAccelerationBonus(), defaults.accelerationUpgradeStep(), defaults.accelerationUpgradeCost(),
                defaults.baseTurningRadius(), defaults.maxTurningRadiusBonus(), defaults.turningUpgradeStep(), defaults.turningUpgradeCost(),
                defaults.brakeForce(), defaults.maxHealth(),
                defaults.handbrakeDriftEnabled(), defaults.realisticGearboxEnabled(), defaults.hornEnabled(), defaults.hornSound(),
                length, width, height, defaults.surfaceMultipliers()
        );

        return new VehicleTemplate(
                templateId,
                displayName,
                category,
                VehicleTemplate.SourceFormat.BBMODEL_ZERO_PACK,
                stats,
                bones,
                allCubes,
                seats,
                animations,
                List.of(0xD32F2F, 0x1976D2, 0x388E3C, 0xFBC02D, 0x8E24AA, 0xF57C00, 0x212121, 0xECEFF1),
                25000.0,
                "cityvehicles.buy." + templateId.toLowerCase(),
                "cityvehicles.drive." + templateId.toLowerCase(),
                3,
                null,
                null
        );
    }

    private static float[] computeAverageCenter(List<DisplayCubeSpec> cubes, float[] fallbackPivot) {
        if (cubes.isEmpty()) return fallbackPivot;
        float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE;
        float minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        float minZ = Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (DisplayCubeSpec c : cubes) {
            minX = Math.min(minX, c.minX());
            maxX = Math.max(maxX, c.minX() + c.widthX());
            minY = Math.min(minY, c.minY());
            maxY = Math.max(maxY, c.minY() + c.heightY());
            minZ = Math.min(minZ, c.minZ());
            maxZ = Math.max(maxZ, c.minZ() + c.depthZ());
        }
        return new float[]{
                (minX + maxX) * 0.5f,
                (minY + maxY) * 0.5f,
                (minZ + maxZ) * 0.5f
        };
    }

    private Map<String, GroupMeta> parseGroups(JsonObject root) {
        Map<String, GroupMeta> map = new LinkedHashMap<>();
        if (!root.has("groups") || !root.get("groups").isJsonArray()) {
            return map;
        }
        for (JsonElement el : root.getAsJsonArray("groups")) {
            if (!el.isJsonObject()) continue;
            JsonObject g = el.getAsJsonObject();
            String uuid = g.has("uuid") ? g.get("uuid").getAsString() : "";
            String name = g.has("name") ? g.get("name").getAsString() : uuid;
            float[] origin = scaleVec3(readFloatVec3(g.get("origin"), 0f, 0f, 0f), BB_TO_BLOCK_SCALE);
            float[] rotation = readFloatVec3(g.get("rotation"), 0f, 0f, 0f);
            boolean vis = !g.has("visibility") || g.get("visibility").getAsBoolean();
            if (!uuid.isEmpty()) {
                map.put(uuid, new GroupMeta(uuid, name, origin, rotation, vis));
            }
        }
        return map;
    }

    private List<TextureData> decodeTextures(JsonObject root, float defaultUvWidth, float defaultUvHeight) {
        List<TextureData> list = new ArrayList<>();
        if (!root.has("textures") || !root.get("textures").isJsonArray()) {
            return list;
        }
        for (JsonElement el : root.getAsJsonArray("textures")) {
            if (!el.isJsonObject()) continue;
            JsonObject texObj = el.getAsJsonObject();
            float uvW = texObj.has("uv_width") ? texObj.get("uv_width").getAsFloat() : defaultUvWidth;
            float uvH = texObj.has("uv_height") ? texObj.get("uv_height").getAsFloat() : defaultUvHeight;
            BufferedImage img = null;
            if (texObj.has("source") && texObj.get("source").isJsonPrimitive()) {
                String src = texObj.get("source").getAsString();
                int commaIdx = src.indexOf(',');
                String base64 = commaIdx >= 0 ? src.substring(commaIdx + 1) : src;
                try {
                    byte[] bytes = Base64.getDecoder().decode(base64.trim());
                    img = ImageIO.read(new ByteArrayInputStream(bytes));
                } catch (Exception ignored) {
                }
            }
            list.add(new TextureData(img, uvW, uvH));
        }
        return list;
    }

    private Map<String, RawElement> parseElements(JsonObject root, List<TextureData> textures, float defaultUvW, float defaultUvH) {
        Map<String, RawElement> map = new LinkedHashMap<>();
        if (!root.has("elements") || !root.get("elements").isJsonArray()) {
            return map;
        }
        for (JsonElement el : root.getAsJsonArray("elements")) {
            if (!el.isJsonObject()) continue;
            JsonObject obj = el.getAsJsonObject();
            if (obj.has("visibility") && !obj.get("visibility").getAsBoolean()) {
                continue;
            }
            String uuid = obj.has("uuid") ? obj.get("uuid").getAsString() : "elem_" + map.size();
            String name = obj.has("name") ? obj.get("name").getAsString() : "cube";
            float[] from = scaleVec3(readFloatVec3(obj.get("from"), 0f, 0f, 0f), BB_TO_BLOCK_SCALE);
            float[] to = scaleVec3(readFloatVec3(obj.get("to"), 1f, 1f, 1f), BB_TO_BLOCK_SCALE);
            float[] origin = scaleVec3(readFloatVec3(obj.get("origin"), 0f, 0f, 0f), BB_TO_BLOCK_SCALE);
            float[] rotation = readFloatVec3(obj.get("rotation"), 0f, 0f, 0f);

            int[] rgba = sampleElementFaces(obj, textures, defaultUvW, defaultUvH);
            map.put(uuid, new RawElement(uuid, name, from, to, origin, rotation, rgba[0], rgba[1]));
        }
        return map;
    }

    private int[] sampleElementFaces(JsonObject elementObj, List<TextureData> textures, float defaultUvW, float defaultUvH) {
        if (!elementObj.has("faces") || !elementObj.get("faces").isJsonObject() || textures.isEmpty()) {
            return new int[]{0xCCCCCC, 255};
        }
        JsonObject faces = elementObj.getAsJsonObject("faces");
        long totalR = 0, totalG = 0, totalB = 0, totalA = 0, sampleCount = 0;

        for (String faceName : faces.keySet()) {
            JsonElement faceEl = faces.get(faceName);
            if (!faceEl.isJsonObject()) continue;
            JsonObject face = faceEl.getAsJsonObject();
            int texIdx = 0;
            if (face.has("texture") && face.get("texture").isJsonPrimitive()) {
                try {
                    texIdx = face.get("texture").getAsInt();
                } catch (Exception ignored) {
                    continue;
                }
            }
            if (texIdx < 0 || texIdx >= textures.size()) {
                texIdx = 0;
            }
            TextureData tex = textures.get(texIdx);
            if (tex.image() == null || !face.has("uv") || !face.get("uv").isJsonArray()) {
                continue;
            }
            JsonArray uv = face.getAsJsonArray("uv");
            if (uv.size() < 4) continue;

            float u1 = uv.get(0).getAsFloat();
            float v1 = uv.get(1).getAsFloat();
            float u2 = uv.get(2).getAsFloat();
            float v2 = uv.get(3).getAsFloat();

            BufferedImage img = tex.image();
            float scaleX = img.getWidth() / Math.max(1f, tex.uvWidth());
            float scaleY = img.getHeight() / Math.max(1f, tex.uvHeight());

            float minU = Math.min(u1, u2) * scaleX;
            float maxU = Math.max(u1, u2) * scaleX;
            float minV = Math.min(v1, v2) * scaleY;
            float maxV = Math.max(v1, v2) * scaleY;

            int xMin = clampInt((int) Math.floor(minU + 0.05f), 0, img.getWidth() - 1);
            int xMax = clampInt((int) Math.floor(Math.max(minU + 0.05f, maxU - 0.05f)), 0, img.getWidth() - 1);
            int yMin = clampInt((int) Math.floor(minV + 0.05f), 0, img.getHeight() - 1);
            int yMax = clampInt((int) Math.floor(Math.max(minV + 0.05f, maxV - 0.05f)), 0, img.getHeight() - 1);

            for (int y = yMin; y <= yMax; y++) {
                for (int x = xMin; x <= xMax; x++) {
                    int argb = img.getRGB(x, y);
                    int a = (argb >>> 24) & 0xFF;
                    if (a < 10) continue;
                    totalA += a;
                    totalR += (argb >>> 16) & 0xFF;
                    totalG += (argb >>> 8) & 0xFF;
                    totalB += argb & 0xFF;
                    sampleCount++;
                }
            }
        }

        if (sampleCount == 0) {
            return new int[]{0xD0D5D8, 255};
        }
        int avgR = (int) (totalR / sampleCount);
        int avgG = (int) (totalG / sampleCount);
        int avgB = (int) (totalB / sampleCount);
        int avgA = (int) (totalA / sampleCount);
        int rgb = ((avgR & 0xFF) << 16) | ((avgG & 0xFF) << 8) | (avgB & 0xFF);
        return new int[]{rgb, avgA};
    }

    private void parseOutlinerNode(
            JsonObject nodeObj,
            String parentBoneName,
            BoneRole inheritedRole,
            Map<String, GroupMeta> groupsByUuid,
            Map<String, RawElement> elementsByUuid,
            Map<String, BoneNode> bonesOut,
            List<DisplayCubeSpec> cubesOut,
            List<SeatSpec> seatsOut
    ) {
        String uuid = nodeObj.has("uuid") ? nodeObj.get("uuid").getAsString() : "";
        GroupMeta groupMeta = groupsByUuid.get(uuid);

        String name = groupMeta != null
                ? groupMeta.name()
                : (nodeObj.has("name") ? nodeObj.get("name").getAsString() : "bone_" + bonesOut.size());
        float[] pivot = groupMeta != null
                ? groupMeta.origin()
                : scaleVec3(readFloatVec3(nodeObj.get("origin"), 0f, 0f, 0f), BB_TO_BLOCK_SCALE);
        float[] rotation = groupMeta != null
                ? groupMeta.rotation()
                : readFloatVec3(nodeObj.get("rotation"), 0f, 0f, 0f);

        String lowerName = name.toLowerCase();
        boolean isHelperHitbox = lowerName.startsWith("collision") || lowerName.startsWith("hitpoint");

        BoneRole ownRole = BoneRole.inferFromBoneName(name);
        BoneRole effectiveRole = (ownRole == BoneRole.CHASSIS && inheritedRole != BoneRole.CHASSIS) ? inheritedRole : ownRole;

        // Check if this bone defines a driver or passenger seat (e.g., p_driver, p_seat1, p_seat2, p_seat3)
        if (ownRole == BoneRole.DRIVER_SEAT || ownRole == BoneRole.PASSENGER_SEAT) {
            boolean isDriver = ownRole == BoneRole.DRIVER_SEAT;
            int idx = isDriver ? 0 : seatsOut.size();
            seatsOut.add(new SeatSpec(
                    name,
                    idx,
                    isDriver,
                    pivot[0],
                    pivot[1],
                    pivot[2],
                    0f,
                    name
            ));
        }

        List<String> childBoneNames = new ArrayList<>();
        List<DisplayCubeSpec> boneCubes = new ArrayList<>();

        if (nodeObj.has("children") && nodeObj.get("children").isJsonArray()) {
            for (JsonElement child : nodeObj.getAsJsonArray("children")) {
                if (child.isJsonPrimitive()) {
                    if (isHelperHitbox) continue;
                    String elemUuid = child.getAsString();
                    RawElement raw = elementsByUuid.get(elemUuid);
                    if (raw != null) {
                        DisplayCubeSpec cube = toDisplayCube(raw, name, effectiveRole);
                        boneCubes.add(cube);
                        cubesOut.add(cube);
                    }
                } else if (child.isJsonObject()) {
                    JsonObject childBoneObj = child.getAsJsonObject();
                    String childUuid = childBoneObj.has("uuid") ? childBoneObj.get("uuid").getAsString() : "";
                    GroupMeta childGroup = groupsByUuid.get(childUuid);
                    String childName = childGroup != null
                            ? childGroup.name()
                            : (childBoneObj.has("name") ? childBoneObj.get("name").getAsString() : "bone_" + bonesOut.size());
                    childBoneNames.add(childName);
                    parseOutlinerNode(childBoneObj, name, effectiveRole, groupsByUuid, elementsByUuid, bonesOut, cubesOut, seatsOut);
                }
            }
        }

        bonesOut.put(name, new BoneNode(name, parentBoneName, effectiveRole, pivot, rotation, childBoneNames, boneCubes));
    }

    private DisplayCubeSpec toDisplayCube(RawElement raw, String parentBone, BoneRole boneRole) {
        BoneRole cubeRole = boneRole;
        String rawLower = raw.name().toLowerCase();
        if (rawLower.contains("glass") || rawLower.contains("window") || rawLower.contains("windshield")) {
            cubeRole = BoneRole.GLASS_WINDOW;
        } else if (rawLower.contains("light") && cubeRole == BoneRole.PAINTABLE_BODY) {
            cubeRole = BoneRole.HEADLIGHT;
        }
        boolean dyeable = (cubeRole == BoneRole.PAINTABLE_BODY
                || cubeRole == BoneRole.FRONT_DOOR
                || cubeRole == BoneRole.REAR_DOOR
                || cubeRole == BoneRole.HOOD_ENGINE
                || cubeRole == BoneRole.TRUNK_BOOT);
        boolean emissive = (cubeRole == BoneRole.HEADLIGHT || cubeRole == BoneRole.BRAKELIGHT || cubeRole == BoneRole.SIREN_LIGHT);

        Material mat = BlockColorPalette.matchMaterial(raw.sampledRgb(), raw.sampledAlpha(), cubeRole);
        return new DisplayCubeSpec(
                raw.uuid(),
                raw.name(),
                parentBone,
                cubeRole,
                mat,
                null,
                null,
                raw.sampledRgb(),
                raw.from(),
                raw.to(),
                raw.origin(),
                raw.rotation(),
                dyeable,
                emissive,
                null
        );
    }

    private Map<String, BoneAnimation> parseAnimations(JsonObject root) {
        Map<String, BoneAnimation> animations = new LinkedHashMap<>();
        if (!root.has("animations") || !root.get("animations").isJsonArray()) {
            return animations;
        }
        for (JsonElement animEl : root.getAsJsonArray("animations")) {
            if (!animEl.isJsonObject()) continue;
            JsonObject animObj = animEl.getAsJsonObject();
            String name = animObj.has("name") ? animObj.get("name").getAsString() : "anim_" + animations.size();
            String loopStr = animObj.has("loop") ? animObj.get("loop").getAsString() : "once";
            boolean loop = "loop".equalsIgnoreCase(loopStr);
            double length = animObj.has("length") ? animObj.get("length").getAsDouble() : 1.0;

            Map<String, List<BoneAnimation.Keyframe>> rotMap = new LinkedHashMap<>();
            Map<String, List<BoneAnimation.Keyframe>> posMap = new LinkedHashMap<>();
            Map<String, List<BoneAnimation.Keyframe>> scaleMap = new LinkedHashMap<>();

            if (animObj.has("animators") && animObj.get("animators").isJsonObject()) {
                JsonObject animators = animObj.getAsJsonObject("animators");
                for (String key : animators.keySet()) {
                    JsonObject boneAnim = animators.getAsJsonObject(key);
                    String boneName = boneAnim.has("name") ? boneAnim.get("name").getAsString() : key;
                    if (!boneAnim.has("keyframes") || !boneAnim.get("keyframes").isJsonArray()) {
                        continue;
                    }
                    List<BoneAnimation.Keyframe> rots = new ArrayList<>();
                    List<BoneAnimation.Keyframe> pos = new ArrayList<>();
                    List<BoneAnimation.Keyframe> scales = new ArrayList<>();

                    for (JsonElement kfEl : boneAnim.getAsJsonArray("keyframes")) {
                        if (!kfEl.isJsonObject()) continue;
                        JsonObject kf = kfEl.getAsJsonObject();
                        String channel = kf.has("channel") ? kf.get("channel").getAsString() : "rotation";
                        double time = kf.has("time") ? kf.get("time").getAsDouble() : 0.0;
                        String interp = kf.has("interpolation") ? kf.get("interpolation").getAsString() : "linear";
                        float[] xyz = extractDataPoints(kf);

                        if ("position".equalsIgnoreCase(channel)) {
                            pos.add(new BoneAnimation.Keyframe(time, -xyz[0] * BB_TO_BLOCK_SCALE, xyz[1] * BB_TO_BLOCK_SCALE, -xyz[2] * BB_TO_BLOCK_SCALE, interp));
                        } else if ("scale".equalsIgnoreCase(channel)) {
                            scales.add(new BoneAnimation.Keyframe(time, xyz[0], xyz[1], xyz[2], interp));
                        } else {
                            rots.add(new BoneAnimation.Keyframe(time, -xyz[0], xyz[1], -xyz[2], interp));
                        }
                    }

                    if (!rots.isEmpty()) rotMap.put(boneName, BoneAnimation.sortKeyframes(rots));
                    if (!pos.isEmpty()) posMap.put(boneName, BoneAnimation.sortKeyframes(pos));
                    if (!scales.isEmpty()) scaleMap.put(boneName, BoneAnimation.sortKeyframes(scales));
                }
            }

            animations.put(name, new BoneAnimation(name, loop, length, rotMap, posMap, scaleMap));
        }
        return animations;
    }

    private static float[] extractDataPoints(JsonObject keyframeObj) {
        if (!keyframeObj.has("data_points") || !keyframeObj.get("data_points").isJsonArray()) {
            return new float[]{0f, 0f, 0f};
        }
        JsonArray arr = keyframeObj.getAsJsonArray("data_points");
        if (arr.isEmpty() || !arr.get(0).isJsonObject()) {
            return new float[]{0f, 0f, 0f};
        }
        JsonObject dp = arr.get(0).getAsJsonObject();
        return new float[]{
                parseFloatSafe(dp.get("x"), 0f),
                parseFloatSafe(dp.get("y"), 0f),
                parseFloatSafe(dp.get("z"), 0f)
        };
    }

    private static float parseFloatSafe(JsonElement el, float fallback) {
        if (el == null || el.isJsonNull()) return fallback;
        try {
            return Float.parseFloat(el.getAsString().trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private static float[] readFloatVec3(JsonElement el, float defX, float defY, float defZ) {
        if (el == null || !el.isJsonArray()) {
            return new float[]{defX, defY, defZ};
        }
        JsonArray arr = el.getAsJsonArray();
        if (arr.size() < 3) {
            return new float[]{defX, defY, defZ};
        }
        return new float[]{
                arr.get(0).getAsFloat(),
                arr.get(1).getAsFloat(),
                arr.get(2).getAsFloat()
        };
    }

    private static float[] scaleVec3(float[] vec, float scale) {
        return new float[]{vec[0] * scale, vec[1] * scale, vec[2] * scale};
    }

    private static int clampInt(int val, int min, int max) {
        return Math.max(min, Math.min(max, val));
    }
}
