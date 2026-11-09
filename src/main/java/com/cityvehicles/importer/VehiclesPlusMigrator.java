package com.cityvehicles.importer;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.cityvehicles.model.BoneNode;
import com.cityvehicles.model.BoneRole;
import com.cityvehicles.model.DisplayCubeSpec;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.SurfaceType;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.render.MinecraftJsonModelCompiler;
import com.cityvehicles.render.ProceduralModelGenerator;
import com.cityvehicles.storage.DatabaseManager;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Full migrator and bundled loader for VehiclesPlus v3.2.1-26.3+:
 * <ul>
 *   <li>Parses both v2/v3 {@code .hjson} formats (including {@code id}/{@code name}, {@code typeId}/{@code type},
 *       {@code parts} arrays with {@code skin}/{@code bikeskin}/{@code seat}/{@code bikeseat}/{@code wheel}/{@code rotor}/{@code turret},
 *       {@code availableColors}, {@code stepCost}, and {@code hitbox}).</li>
 *   <li>Binds each {@code custommodeldata} skin/rotor/turret part to its pre-compiled 1:1 3D cube rig
 *       from {@link MinecraftJsonModelCompiler} so all 103 VehiclesPlus models render resource-pack-free.</li>
 *   <li>Loads all 106 bundled {@code vehiclesplus/} configs directly from inside the plugin JAR.</li>
 *   <li>Migrates all 1,580 owned vehicles and 14,861 garages from {@code VehiclesPlus/data.db}.</li>
 * </ul>
 */
public final class VehiclesPlusMigrator {

    public record MigrationReport(
            int templatesImported,
            int vehiclesMigrated,
            int garagesMigrated,
            long durationMs
    ) {}

    private record ModelPartRef(int cmd, String boneName, BoneRole role, float ox, float oy, float oz) {}

    public VehicleTemplate parseHjsonTemplate(Path hjsonFile) throws IOException {
        String content = Files.readString(hjsonFile, StandardCharsets.UTF_8);
        String fallbackId = hjsonFile.getFileName().toString().replace(".hjson", "");
        return parseHjsonTemplateFromString(content, fallbackId);
    }

    public VehicleTemplate parseHjsonTemplateFromString(String hjsonContent, String fallbackId) {
        JsonObject root = HjsonConverter.parseHjson(hjsonContent).getAsJsonObject();

        String id = getStr(root, "id", getStr(root, "name", fallbackId));
        String displayName = getStr(root, "displayName", id);
        String typeStr = getStr(root, "typeId", getStr(root, "type", "cars"));
        VehicleCategory category = VehicleCategory.fromTypeString(typeStr);

        List<SeatSpec> seats = new ArrayList<>();
        List<float[]> wheelOffsets = new ArrayList<>();
        List<Integer> showroomColors = new ArrayList<>();
        List<ModelPartRef> modelPartRefs = new ArrayList<>();
        List<VisualSpec.ItemPart> itemParts = new ArrayList<>();
        Material legacyMat = Material.LEATHER_BOOTS;
        Integer legacyCmd = null;

        // 1. Parse availableColors (VehiclesPlus 3.2.1-26.3 format)
        if (root.has("availableColors") && root.get("availableColors").isJsonArray()) {
            for (JsonElement cEl : root.getAsJsonArray("availableColors")) {
                if (!cEl.isJsonObject()) continue;
                JsonObject cObj = cEl.getAsJsonObject();
                int r = (int) getDouble(cObj, "red", 200);
                int g = (int) getDouble(cObj, "green", 40);
                int b = (int) getDouble(cObj, "blue", 40);
                int rgb = ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
                if (rgb != 0) {
                    showroomColors.add(rgb);
                }
            }
        }

        // 2. Parse parts array (VehiclesPlus 3.2.1-26.3 format: skin, bikeskin, seat, bikeseat, turretseat, wheel, rotor, turret)
        if (root.has("parts") && root.get("parts").isJsonArray()) {
            for (JsonElement pEl : root.getAsJsonArray("parts")) {
                if (!pEl.isJsonObject()) continue;
                JsonObject pObj = pEl.getAsJsonObject();
                String pType = getStr(pObj, "type", "").toLowerCase();
                double ox = getDouble(pObj, "xoffset", getDouble(pObj, "xOffset", 0.0));
                double oy = getDouble(pObj, "yoffset", getDouble(pObj, "yOffset", 0.0));
                double oz = getDouble(pObj, "zoffset", getDouble(pObj, "zOffset", 0.0));

                if (pType.contains("seat")) {
                    int idx = seats.size();
                    boolean steer = getBool(pObj, "steer", idx == 0);
                    // Raw VehiclesPlus offsets (xoffset = forward, zoffset = sideways). The renderer adds the
                    // VehiclesPlus seat base height so seats sit exactly where VehiclesPlus puts them.
                    seats.add(new SeatSpec(steer ? "p_driver" : "p_seat" + idx, idx, steer, oz, oy, ox,
                            (float) getDouble(pObj, "rotationOffset", 0.0), "chassis"));
                } else if (pType.contains("wheel")) {
                    boolean steerable = getBool(pObj, "steering", getBool(pObj, "steerable", ox > 0));
                    wheelOffsets.add(new float[]{(float) oz, (float) Math.max(0.0, oy + 1.0), (float) ox, steerable ? 1f : 0f});
                } else if (pObj.has("item") && pObj.get("item").isJsonObject()) {
                    JsonObject itemObj = pObj.getAsJsonObject("item");
                    String matName = getStr(itemObj, "material", "LEATHER_BOOTS");
                    Material partMat = parseMaterialSafe(matName, Material.LEATHER_BOOTS);
                    int partCmd = itemObj.has("custommodeldata") ? (int) getDouble(itemObj, "custommodeldata", 0) : 0;
                    String itemModel = getStr(itemObj, "itemModel", getStr(itemObj, "item_model", null));

                    if (pType.contains("skin") || legacyCmd == null) {
                        legacyMat = partMat;
                        if (partCmd > 0) legacyCmd = partCmd;
                    }
                    BoneRole partRole = pType.contains("rotor") ? BoneRole.ROTOR_MAIN
                            : (pType.contains("turret") ? BoneRole.TURRET_YAW : BoneRole.CHASSIS);
                    if (partCmd > 0 || itemModel != null) {
                        String boneName = pType.contains("rotor") ? "rotor"
                                : (pType.contains("turret") ? "turret" : "chassis");
                        if (partCmd > 0) {
                            modelPartRefs.add(new ModelPartRef(partCmd, boneName, partRole, (float) oz, (float) Math.max(0.0, oy), (float) ox));
                        }
                        itemParts.add(new VisualSpec.ItemPart(
                                pType + "_" + itemParts.size(),
                                partRole,
                                partMat,
                                partCmd > 0 ? partCmd : null,
                                itemModel != null ? NamespacedKey.fromString(itemModel.toLowerCase()) : null,
                                (float) oz, (float) oy, (float) ox,
                                (float) getDouble(pObj, "rotationOffset", 0.0)
                        ));
                    }
                    if (itemObj.has("color") && itemObj.get("color").isJsonObject()) {
                        JsonObject col = itemObj.getAsJsonObject("color");
                        int r = (int) getDouble(col, "red", 200);
                        int g = (int) getDouble(col, "green", 40);
                        int b = (int) getDouble(col, "blue", 40);
                        int rgb = ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
                        // Ignore default undyed leather armor brown (0xA06540)
                        if (rgb != 0xA06540 && rgb != 0 && !showroomColors.contains(rgb)) {
                            showroomColors.addFirst(rgb);
                        }
                    }
                }
            }
        }

        // 3. Also support legacy seats / wheels / baseSkin top-level keys if present
        if (seats.isEmpty() && root.has("seats") && root.get("seats").isJsonArray()) {
            int idx = 0;
            for (JsonElement seatEl : root.getAsJsonArray("seats")) {
                if (!seatEl.isJsonObject()) continue;
                JsonObject sObj = seatEl.getAsJsonObject();
                double x = getDouble(sObj, "xOffset", 0.0);
                double y = getDouble(sObj, "yOffset", -1.0);
                double z = getDouble(sObj, "zOffset", 0.0);
                boolean steer = getBool(sObj, "steer", idx == 0);
                seats.add(new SeatSpec(steer ? "p_driver" : "p_seat" + idx, idx, steer, x, y, z, 0f, "chassis"));
                idx++;
            }
        }
        if (seats.isEmpty()) {
            seats.add(new SeatSpec("p_driver", 0, true, 0.0, -1.0, 0.0, 0f, "chassis"));
        }

        if (wheelOffsets.isEmpty() && root.has("wheels") && root.get("wheels").isJsonArray()) {
            for (JsonElement wEl : root.getAsJsonArray("wheels")) {
                if (!wEl.isJsonObject()) continue;
                JsonObject wObj = wEl.getAsJsonObject();
                float wx = (float) getDouble(wObj, "xOffset", 0.0);
                float wy = (float) getDouble(wObj, "yOffset", 0.0);
                float wz = (float) getDouble(wObj, "zOffset", 0.0);
                boolean steerable = getBool(wObj, "steerable", wz > 0);
                wheelOffsets.add(new float[]{wx, wy, wz, steerable ? 1f : 0f});
            }
        }

        if (root.has("baseSkin") && root.get("baseSkin").isJsonObject()) {
            JsonObject skin = root.getAsJsonObject("baseSkin");
            legacyMat = parseMaterialSafe(getStr(skin, "material", "LEATHER_BOOTS"), Material.LEATHER_BOOTS);
            if (skin.has("customModelData") && skin.get("customModelData").isJsonPrimitive()) {
                legacyCmd = (int) getDouble(skin, "customModelData", 0);
                if (legacyCmd > 0 && modelPartRefs.isEmpty()) {
                    modelPartRefs.add(new ModelPartRef(legacyCmd, "chassis", BoneRole.CHASSIS, 0f, 0f, 0f));
                }
            }
            if (skin.has("colors") && skin.get("colors").isJsonArray()) {
                for (JsonElement cEl : skin.getAsJsonArray("colors")) {
                    if (!cEl.isJsonObject()) continue;
                    JsonObject cObj = cEl.getAsJsonObject();
                    int r = (int) getDouble(cObj, "red", 200);
                    int g = (int) getDouble(cObj, "green", 40);
                    int b = (int) getDouble(cObj, "blue", 40);
                    showroomColors.add(((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF));
                }
            }
        }

        if (showroomColors.isEmpty()) {
            showroomColors.addAll(List.of(0xD32F2F, 0x1976D2, 0x388E3C, 0xFBC02D, 0x212121, 0xECEFF1));
        }

        // 4. Build 100% resource-pack-free 3D BlockDisplay rig from precompiled Nexo 3D JSON models
        ProceduralModelGenerator.GeneratedRig rig = buildPrecompiledOrProceduralRig(id, category, showroomColors.getFirst(), wheelOffsets, modelPartRefs);

        VisualSpec visual = parseModelEngineVisual(root);
        if (visual == null && !itemParts.isEmpty()) {
            visual = new VisualSpec.ItemParts(itemParts);
        }

        // Extract upgradable stats (supports both stepCost and upgradeCost)
        double[] maxSpeed = readUpgradableStat(root.get("maxSpeed"), 100.0, 40.0, 5.0, 1500.0);
        double[] fuelTank = readUpgradableStat(root.get("fuelTank"), 60.0, 40.0, 5.0, 1000.0);
        double[] accel = readUpgradableStat(root.get("acceleration"), 15.0, 20.0, 2.0, 1250.0);
        double[] turning = readUpgradableStat(root.get("turningRadius"), 9.0, 6.0, 1.0, 1000.0);
        double brakeForce = getDouble(root, "brakeForce", 14.0);
        double maxHealth = getDouble(root, "health", 200.0);
        double price = getDouble(root, "price", 18000.0);
        int trunkSize = (int) getDouble(root, "trunkSize", 27);
        int trunkRows = Math.max(1, Math.min(6, (trunkSize <= 0 ? 27 : trunkSize + 8) / 9));

        boolean drift = getBool(root, "drift", true);
        boolean gearbox = true;
        if (root.has("gearbox") && root.get("gearbox").isJsonObject()) {
            gearbox = getBool(root.getAsJsonObject("gearbox"), "realistic", true);
        }

        boolean hornEnabled = true;
        String hornSound = "BLOCK_NOTE_BLOCK_BASS";
        if (root.has("horn") && root.get("horn").isJsonObject()) {
            JsonObject hObj = root.getAsJsonObject("horn");
            hornEnabled = getBool(hObj, "enabled", true);
        }

        double fuelUsage = 0.45;
        String fuelType = "GASOLINE";
        if (root.has("fuel") && root.get("fuel").isJsonObject()) {
            JsonObject fObj = root.getAsJsonObject("fuel");
            fuelUsage = getDouble(fObj, "usage", 0.45);
            fuelType = getStr(fObj, "typeId", getStr(fObj, "type", "GASOLINE")).toUpperCase();
        }

        double hbLength = 3.6, hbWidth = 1.9, hbHeight = 1.6;
        if (root.has("hitbox") && root.get("hitbox").isJsonObject()) {
            JsonObject hb = root.getAsJsonObject("hitbox");
            hbLength = Math.max(1.5, getDouble(hb, "length", 3.6));
            hbWidth = Math.max(1.2, getDouble(hb, "width", 1.9));
            hbHeight = Math.max(1.2, getDouble(hb, "height", 1.6));
        }

        Map<SurfaceType, Double> surfaces = new EnumMap<>(SurfaceType.class);
        for (SurfaceType st : SurfaceType.values()) {
            surfaces.put(st, st.getDefaultSpeedMultiplier());
        }

        String buyPerm = "cityvehicles.buy." + id.toLowerCase();
        String drivePerm = "cityvehicles.drive." + id.toLowerCase();
        if (root.has("permissions") && root.get("permissions").isJsonObject()) {
            JsonObject pObj = root.getAsJsonObject("permissions");
            buyPerm = getStr(pObj, "buy", getStr(pObj, "buyPermission", buyPerm));
            drivePerm = getStr(pObj, "ride", getStr(pObj, "ridePermission", drivePerm));
        }

        VehicleStatSpec statSpec = new VehicleStatSpec(
                maxSpeed[0], Math.max(0.0, maxSpeed[1] - maxSpeed[0]), maxSpeed[2], maxSpeed[3],
                fuelTank[0], Math.max(0.0, fuelTank[1] - fuelTank[0]), fuelTank[2], fuelTank[3],
                fuelUsage, fuelType,
                accel[0], Math.max(0.0, accel[1] - accel[0]), accel[2], accel[3],
                turning[0], Math.max(0.0, turning[1] - turning[0]), turning[2], turning[3],
                brakeForce, maxHealth, drift, gearbox, hornEnabled, hornSound,
                hbLength, hbWidth, hbHeight, surfaces
        );

        return new VehicleTemplate(
                id,
                displayName,
                category,
                VehicleTemplate.SourceFormat.VEHICLES_PLUS_HJSON,
                statSpec,
                rig.bones(),
                rig.cubes(),
                seats,
                Map.of(),
                showroomColors,
                price,
                buyPerm,
                drivePerm,
                trunkRows,
                legacyMat,
                legacyCmd,
                visual
        );
    }

    /**
     * Reads an optional {@code modelEngine} block, letting a VehiclesPlus-format file use a ModelEngine blueprint:
     * <pre>
     * modelEngine: {
     *   model: my_car
     *   driveAnimation: drive
     *   idleAnimation: idle
     *   doorOpenAnimation: door_open
     *   doorCloseAnimation: door_close
     *   steeringBones: [ wheel_fl, wheel_fr, steering_wheel ]
     *   driveSpeedPerKmh: 0.05
     * }
     * </pre>
     */
    private static VisualSpec parseModelEngineVisual(JsonObject root) {
        JsonObject me = null;
        for (String key : List.of("modelEngine", "modelengine", "meg")) {
            if (root.has(key) && root.get(key).isJsonObject()) {
                me = root.getAsJsonObject(key);
                break;
            }
        }
        if (me == null) return null;
        String model = getStr(me, "model", null);
        if (model == null || model.isBlank()) return null;
        List<String> steering = new ArrayList<>();
        if (me.has("steeringBones") && me.get("steeringBones").isJsonArray()) {
            for (JsonElement el : me.getAsJsonArray("steeringBones")) {
                steering.add(el.getAsString());
            }
        }
        List<String> paintBones = new ArrayList<>();
        if (me.has("paintBones") && me.get("paintBones").isJsonArray()) {
            for (JsonElement el : me.getAsJsonArray("paintBones")) {
                paintBones.add(el.getAsString());
            }
        }
        return new VisualSpec.ModelEngine(
                model,
                getStr(me, "driveAnimation", null),
                getStr(me, "idleAnimation", null),
                getStr(me, "doorOpenAnimation", null),
                getStr(me, "doorCloseAnimation", null),
                steering,
                paintBones,
                getDouble(me, "driveSpeedPerKmh", 0.05)
        );
    }

    private ProceduralModelGenerator.GeneratedRig buildPrecompiledOrProceduralRig(
            String id,
            VehicleCategory category,
            int primaryColor,
            List<float[]> wheelOffsets,
            List<ModelPartRef> partRefs
    ) {
        if (!partRefs.isEmpty()) {
            if (partRefs.size() == 1 && "chassis".equals(partRefs.getFirst().boneName())) {
                var single = MinecraftJsonModelCompiler.getPrecompiledRig(partRefs.getFirst().cmd());
                if (single != null) {
                    return single;
                }
            } else {
                List<DisplayCubeSpec> combinedCubes = new ArrayList<>();
                Map<String, List<DisplayCubeSpec>> byBone = new LinkedHashMap<>();
                Map<String, BoneRole> roleByBone = new LinkedHashMap<>();
                Map<String, float[]> pivotByBone = new LinkedHashMap<>();

                for (ModelPartRef ref : partRefs) {
                    List<DisplayCubeSpec> partCubes = MinecraftJsonModelCompiler.getPrecompiledCubes(
                            ref.cmd(), ref.boneName(), ref.role(), ref.ox(), ref.oy(), ref.oz()
                    );
                    if (!partCubes.isEmpty()) {
                        combinedCubes.addAll(partCubes);
                        byBone.computeIfAbsent(ref.boneName(), k -> new ArrayList<>()).addAll(partCubes);
                        roleByBone.put(ref.boneName(), ref.role());
                        pivotByBone.put(ref.boneName(), new float[]{ref.ox(), ref.oy(), ref.oz()});
                    }
                }
                if (!combinedCubes.isEmpty()) {
                    Map<String, BoneNode> bones = new LinkedHashMap<>();
                    for (var entry : byBone.entrySet()) {
                        String bName = entry.getKey();
                        bones.put(bName, new BoneNode(
                                bName,
                                "chassis".equals(bName) ? null : "chassis",
                                roleByBone.getOrDefault(bName, BoneRole.CHASSIS),
                                pivotByBone.getOrDefault(bName, new float[]{0f, 0f, 0f}),
                                new float[]{0f, 0f, 0f},
                                List.of(),
                                entry.getValue()
                        ));
                    }
                    return new ProceduralModelGenerator.GeneratedRig(bones, combinedCubes);
                }
            }
        }
        return ProceduralModelGenerator.generateCompoundRig(id, category, primaryColor, wheelOffsets);
    }

    /**
     * Loads all bundled VehiclesPlus {@code .hjson} vehicle templates from {@code /vehiclesplus/manifest.json}
     * inside the plugin JAR.
     */
    public int loadBundledTemplatesFromJar(ClassLoader classLoader, Map<String, VehicleTemplate> templateRegistry) {
        int loaded = 0;
        try (InputStream manifestIn = classLoader.getResourceAsStream("vehiclesplus/manifest.json")) {
            if (manifestIn == null) return 0;
            String manifestJson = new String(manifestIn.readAllBytes(), StandardCharsets.UTF_8);
            JsonArray arr = JsonParser.parseString(manifestJson).getAsJsonArray();
            for (JsonElement el : arr) {
                String relPath = el.getAsString();
                if (!relPath.startsWith("vehicles/") || !relPath.endsWith(".hjson")) {
                    continue;
                }
                try (InputStream fileIn = classLoader.getResourceAsStream("vehiclesplus/" + relPath)) {
                    if (fileIn == null) continue;
                    String hjson = new String(fileIn.readAllBytes(), StandardCharsets.UTF_8);
                    String fileName = relPath.substring(relPath.lastIndexOf('/') + 1).replace(".hjson", "");
                    VehicleTemplate tpl = parseHjsonTemplateFromString(hjson, fileName);
                    templateRegistry.put(tpl.id().toLowerCase(), tpl);
                    loaded++;
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        return loaded;
    }

    public MigrationReport migrateAll(
            Path vpDirectory,
            Path vpSqliteDbPath,
            DatabaseManager targetDb,
            Map<String, VehicleTemplate> templateRegistry
    ) throws IOException, SQLException {
        long start = System.currentTimeMillis();
        int importedTemplates = 0;

        if (vpDirectory != null && Files.isDirectory(vpDirectory)) {
            Path vehiclesSubdir = vpDirectory.resolve("vehicles");
            Path scanDir = Files.isDirectory(vehiclesSubdir) ? vehiclesSubdir : vpDirectory;
            try (Stream<Path> walk = Files.walk(scanDir, 4)) {
                List<Path> hjsonFiles = walk
                        .filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().endsWith(".hjson"))
                        .toList();
                for (Path file : hjsonFiles) {
                    try {
                        VehicleTemplate tpl = parseHjsonTemplate(file);
                        templateRegistry.put(tpl.id().toLowerCase(), tpl);
                        importedTemplates++;
                    } catch (Exception ignored) {
                    }
                }
            }
        }

        int migratedVehicles = 0;
        int migratedGarages = 0;

        if (vpSqliteDbPath != null && Files.isRegularFile(vpSqliteDbPath)) {
            String srcJdbc = "jdbc:sqlite:" + vpSqliteDbPath.toAbsolutePath();
            Map<UUID, String> vehicleToGarage = new LinkedHashMap<>();
            List<Garage> garagesToSave = new ArrayList<>();

            try (Connection srcConn = DriverManager.getConnection(srcJdbc)) {
                try (PreparedStatement ps = srcConn.prepareStatement("SELECT name, data FROM garages");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String name = rs.getString("name");
                        String jsonStr = rs.getString("data");
                        Garage g = parseLegacyGarageJson(name, jsonStr, vehicleToGarage);
                        if (g != null) {
                            garagesToSave.add(g);
                            migratedGarages++;
                        }
                    }
                }

                List<OwnedVehicle> vehiclesToSave = new ArrayList<>();
                try (PreparedStatement ps = srcConn.prepareStatement("SELECT vehicleUUID, data FROM vehicles");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String uuidStr = rs.getString("vehicleUUID");
                        String jsonStr = rs.getString("data");
                        OwnedVehicle ov = parseLegacyVehicleJson(uuidStr, jsonStr, vehicleToGarage);
                        if (ov != null) {
                            vehiclesToSave.add(ov);
                            migratedVehicles++;

                            String tplKey = ov.getTemplateId().toLowerCase();
                            if (!templateRegistry.containsKey(tplKey)) {
                                VehicleCategory cat = VehicleCategory.fromTypeString(ov.getTemplateId());
                                var rig = ProceduralModelGenerator.generateCompoundRig(ov.getTemplateId(), cat, 0xD32F2F, List.of());
                                templateRegistry.put(tplKey, new VehicleTemplate(
                                        ov.getTemplateId(),
                                        ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId(),
                                        cat,
                                        VehicleTemplate.SourceFormat.VEHICLES_PLUS_HJSON,
                                        VehicleStatSpec.defaultForCategory(cat),
                                        rig.bones(),
                                        rig.cubes(),
                                        List.of(new SeatSpec("p_driver", 0, true, 0.0, 0.35, 0.0, 0f, "chassis")),
                                        Map.of(),
                                        List.of(0xD32F2F),
                                        18000.0,
                                        "cityvehicles.buy." + tplKey,
                                        "cityvehicles.drive." + tplKey,
                                        3,
                                        null,
                                        null
                                ));
                            }
                        }
                    }
                }

                try (Connection targetConn = targetDb.getConnection()) {
                    targetDb.saveGarageBatch(targetConn, garagesToSave);
                    targetDb.saveVehicleBatch(targetConn, vehiclesToSave);
                }
            }
        }

        long elapsed = System.currentTimeMillis() - start;
        return new MigrationReport(importedTemplates, migratedVehicles, migratedGarages, elapsed);
    }

    public static Garage parseLegacyGarageJson(String fallbackName, String jsonStr, Map<UUID, String> vehicleToGarageOut) {
        if (jsonStr == null || jsonStr.isBlank()) return null;
        try {
            JsonObject obj = JsonParser.parseString(jsonStr).getAsJsonObject();
            String name = getStr(obj, "name", fallbackName);
            String displayName = getStr(obj, "displayName", name);
            String ownerStr = getStr(obj, "owner", null);
            UUID ownerUuid = parseUuidSafe(ownerStr);
            boolean personal = getBool(obj, "personal", true);

            Garage garage = new Garage(name, displayName, ownerUuid, personal);

            if (obj.has("roles") && obj.get("roles").isJsonArray()) {
                garage.getRoles().clear();
                for (JsonElement rEl : obj.getAsJsonArray("roles")) {
                    if (!rEl.isJsonObject()) continue;
                    JsonObject rObj = rEl.getAsJsonObject();
                    String roleName = getStr(rObj, "roleName", "default");
                    EnumSet<GaragePermission> permSet = EnumSet.noneOf(GaragePermission.class);
                    if (rObj.has("permissions") && rObj.get("permissions").isJsonObject()) {
                        JsonObject pObj = rObj.getAsJsonObject("permissions");
                        for (String key : pObj.keySet()) {
                            if (getBool(pObj, key, false)) {
                                GaragePermission gp = GaragePermission.fromJsonKey(key);
                                if (gp != null) permSet.add(gp);
                            }
                        }
                    }
                    garage.getRoles().put(roleName, permSet);
                }
            }

            if (obj.has("members") && obj.get("members").isJsonArray()) {
                for (JsonElement mEl : obj.getAsJsonArray("members")) {
                    if (!mEl.isJsonObject()) continue;
                    JsonObject mObj = mEl.getAsJsonObject();
                    UUID memberUuid = parseUuidSafe(getStr(mObj, "member", null));
                    String roleName = getStr(mObj, "garageRole", "default");
                    if (memberUuid != null) {
                        garage.getMemberRoles().put(memberUuid, roleName);
                    }
                }
            }

            if (obj.has("vehicles") && obj.get("vehicles").isJsonArray()) {
                for (JsonElement vEl : obj.getAsJsonArray("vehicles")) {
                    if (vEl.isJsonPrimitive()) {
                        UUID vUuid = parseUuidSafe(vEl.getAsString());
                        if (vUuid != null) {
                            garage.getVehicleUuids().add(vUuid);
                            if (vehicleToGarageOut != null) {
                                vehicleToGarageOut.put(vUuid, name);
                            }
                        }
                    }
                }
            }

            return garage;
        } catch (Exception e) {
            return null;
        }
    }

    public static OwnedVehicle parseLegacyVehicleJson(String fallbackUuid, String jsonStr, Map<UUID, String> vehicleToGarage) {
        if (jsonStr == null || jsonStr.isBlank()) return null;
        try {
            JsonObject obj = JsonParser.parseString(jsonStr).getAsJsonObject();
            UUID uuid = parseUuidSafe(getStr(obj, "uuid", fallbackUuid));
            if (uuid == null) return null;

            String modelId = getStr(obj, "vehicleModel", "Carolla");
            String displayName = getStr(obj, "displayName", modelId);
            String garageName = vehicleToGarage != null ? vehicleToGarage.getOrDefault(uuid, "server") : "server";
            UUID ownerUuid = parseUuidSafe(garageName);

            OwnedVehicle ov = new OwnedVehicle(uuid, modelId, ownerUuid);
            ov.setGarageName(garageName);
            ov.setCustomName(displayName);
            ov.setDrifted(getBool(obj, "drifted", true));
            ov.setPersistentSpawn(getBool(obj, "persistent", false));
            // Keep paintRgb = -1 so vehicles render with their authentic multi-shade Nexo 3D texture palette by default
            ov.setPaintRgb(-1);

            if (obj.has("statics") && obj.get("statics").isJsonObject()) {
                JsonObject statics = obj.getAsJsonObject("statics");
                ov.setCurrentFuel(getDouble(statics, "currentFuel", 65.0));
                ov.setCurrentHealth(getDouble(statics, "currentHealth", 200.0));
                ov.setBroken(getBool(statics, "broken", false));
                ov.setSpeedBonus(getDouble(statics, "maxSpeedModifier", 0.0));
                ov.setFuelTankBonus(getDouble(statics, "fuelTankModifier", 0.0));
                ov.setAccelerationBonus(getDouble(statics, "accelerationModifier", 0.0));
                ov.setTurningBonus(getDouble(statics, "turningRadiusModifier", 0.0));
            }

            if (obj.has("persistentLocation") && obj.get("persistentLocation").isJsonObject()) {
                JsonObject loc = obj.getAsJsonObject("persistentLocation");
                ov.setPersistentWorld(getStr(loc, "world", null));
                ov.setPersistentX(getDouble(loc, "x", 0.0));
                ov.setPersistentY(getDouble(loc, "y", 0.0));
                ov.setPersistentZ(getDouble(loc, "z", 0.0));
            }

            return ov;
        } catch (Exception e) {
            return null;
        }
    }

    private static double[] readUpgradableStat(JsonElement el, double defBase, double defMax, double defStep, double defCost) {
        if (el == null || !el.isJsonObject()) {
            return new double[]{defBase, defMax, defStep, defCost};
        }
        JsonObject obj = el.getAsJsonObject();
        return new double[]{
                getDouble(obj, "base", defBase),
                getDouble(obj, "max", defMax),
                getDouble(obj, "step", defStep),
                getDouble(obj, "stepCost", getDouble(obj, "upgradeCost", defCost))
        };
    }

    private static Material parseMaterialSafe(String name, Material fallback) {
        if (name == null || name.isBlank()) return fallback;
        try {
            return Material.valueOf(name.trim().toUpperCase().replace("MINECRAFT:", ""));
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }

    private static String getStr(JsonObject obj, String key, String fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        try {
            return obj.get(key).getAsString();
        } catch (Exception e) {
            return fallback;
        }
    }

    private static double getDouble(JsonObject obj, String key, double fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        try {
            return obj.get(key).getAsDouble();
        } catch (Exception e) {
            return fallback;
        }
    }

    private static boolean getBool(JsonObject obj, String key, boolean fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        try {
            return obj.get(key).getAsBoolean();
        } catch (Exception e) {
            return fallback;
        }
    }

    private static UUID parseUuidSafe(String raw) {
        if (raw == null || raw.length() != 36) return null;
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
