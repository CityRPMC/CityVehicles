package com.cityvehicles.importer;

import com.cityvehicles.model.BoneRole;
import com.cityvehicles.model.Garage;
import com.cityvehicles.model.GaragePermission;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.RimDesign;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.SurfaceType;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleSoundSpec;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.storage.DatabaseManager;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.util.io.BukkitObjectInputStream;

import java.io.ByteArrayInputStream;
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
import java.util.Base64;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * Full loader and migrator for VehiclesPlus {@code v3.2.1-26.3+} configs ({@code .hjson}),
 * swappable wheel rims ({@code rims/*.hjson}), ModelEngine ({@code MEG}) blocks, and {@code VehiclesPlus/data.db}.
 */
public final class VehiclesPlusMigrator {

    private static final int DEFAULT_LEATHER_RGB = 0xA06540;

    /**
     * Explicit consolidation mapping from all 104 legacy VehiclesPlus model IDs on prod
     * (case-insensitive lookup via lower-case keys) to the CityVehicles fleet templates.
     */
    public static final Map<String, String> CONSOLIDATED_MODEL_MAP = createConsolidatedModelMap();

    /**
     * Explicit mapping for legacy Nexo voucher item IDs (from prod {@code Nexo/items/vehicles.yml})
     * and legacy VehiclesPlus model aliases whose IDs differ from {@link #CONSOLIDATED_MODEL_MAP}.
     */
    public static final Map<String, String> LEGACY_NEXO_VOUCHER_MAP = createLegacyNexoVoucherMap();

    /**
     * Default factory paint tints applied when migrating color-named legacy models
     * that did not store an explicit RGB tint in the VehiclesPlus database.
     */
    public static final Map<String, Integer> DEFAULT_MIGRATED_TINT_RGB = Map.of(
            "red-motorcycle", 0xD62828,
            "green-motorcycle", 0x22A842,
            "pizza-bike", 0xE53935
    );

    private static Map<String, String> createConsolidatedModelMap() {
        Map<String, String> m = new LinkedHashMap<>();
        // Bicycles, scooters, motorcycles & ATV
        m.put("bike", "cv_bicycle");
        m.put("red-motorcycle", "cv_sportbike");
        m.put("green-motorcycle", "cv_sportbike");
        m.put("city_scooter", "cv_scooter");
        m.put("pizza-bike", "cv_scooter");
        m.put("wiatka_m150", "cv_scooter");
        m.put("atv", "cv_atv");
        // Off-road / SUV / G-Wagon
        m.put("beep-strangler", "cv_offroad_jeep");
        m.put("ford_bronco_1992", "cv_offroad_jeep");
        m.put("suzuki_jimny_1977", "cv_offroad_jeep");
        m.put("chubby-explorer", "cv_explorer");
        m.put("suzuki_grand_vitara_2004", "cv_luxury_suv");
        m.put("bends-g550", "cv_gwagon");
        // Exotics, Porsche, Hypercars & Supercars
        m.put("torche-954", "cv_porsche");
        m.put("torche-999", "cv_porsche");
        m.put("porsche_718_cayman_2017", "cv_porsche");
        m.put("boles-fanum", "cv_luxury_sedan");
        m.put("dinkin-j0n", "cv_luxury_sedan");
        m.put("bulgogi-centodieci", "cv_hypercar");
        m.put("bulgogi-supersport", "cv_hypercar");
        m.put("limbo-aventura", "cv_lamborghini");
        m.put("lamborghini_countach_1985", "cv_countach");
        m.put("lamborghini_diablo_vt", "cv_lamborghini");
        m.put("lamborghini_murcielago_2005", "cv_lamborghini");
        m.put("cyber-duck", "cv_cybertruck");
        m.put("ferrari_f50_1995", "cv_supercar");
        m.put("lotus_esprit_v8_1996", "cv_supercar");
        m.put("volkswagen_w12", "cv_supercar");
        m.put("volkswagen_w12_syncro", "cv_supercar");
        // Muscle cars
        m.put("mogg-contester", "cv_contester");
        m.put("chubby-corwet", "cv_corwet");
        m.put("chevrolet_monte_carlo_ss_1986", "cv_muscle");
        m.put("chevrolet_el_camino_1982", "cv_muscle");
        m.put("lowrider", "cv_lowrider");
        // Sport coupes (GT-R / Skyline / JDM / BMW)
        m.put("g-sun-kitty", "cv_kitty_coupe");
        m.put("g-sun-skyview", "cv_skyview");
        m.put("bmw_e30_1985", "cv_e30");
        m.put("gnw-e92", "cv_m4");
        m.put("gnw-m4", "cv_m4");
        m.put("nissan_skyline_r34_gt_r", "cv_skyview");
        m.put("toyota_ae86_trueno", "cv_sport_coupe");
        m.put("honda_nsx_type_r_1992", "cv_sport_coupe");
        m.put("toyota_supra_mk4_1997", "cv_sport_coupe");
        m.put("soobuwu-wrx", "cv_wrx");
        // Sedans & Hatchbacks
        m.put("donda-civil", "cv_civil");
        m.put("toyauto-crayola", "cv_crayola");
        m.put("toyota_ae92", "cv_crayola");
        m.put("toyota_corolla_ae82", "cv_crayola");
        m.put("g-sun-centre", "cv_centre");
        m.put("funguy-geneva", "cv_geneva");
        m.put("warszawa", "cv_sedan");
        m.put("alfa_romeo_159", "cv_190e");
        m.put("toyota_corona_sedan_1975", "cv_sedan");
        m.put("toyota_comfort", "cv_sedan");
        m.put("mercedes_benz_190", "cv_190e");
        m.put("mercedes_benz_w124", "cv_sedan");
        m.put("suzuki_baleno_esteem_1998", "cv_sedan");
        m.put("mini-goober", "cv_mini_goober");
        m.put("hauty-c3", "cv_hatchback");
        m.put("chevrolet_chevette_coupe_1976", "cv_hatchback");
        m.put("opel_astra_f", "cv_hatchback");
        m.put("volkswagen_gol_2000_gti_1999", "cv_hatchback");
        m.put("volkswagen_golf_1997", "cv_hatchback");
        // Classic Cruisers
        m.put("chubby-belair", "cv_classic_cruiser");
        m.put("vintage-vehicle", "cv_classic_cruiser");
        m.put("fjord-galactic", "cv_classic_cruiser");
        m.put("buick_lesabre_1975", "cv_classic_cruiser");
        m.put("chrysler_imperial_lebaron_1971", "cv_classic_cruiser");
        m.put("chrysler_saratoga_1960", "cv_classic_cruiser");
        m.put("dodge_monaco_1974", "cv_classic_cruiser");
        m.put("mercedes_benz_w113_1963", "cv_classic_cruiser");
        m.put("plymouth_fury_sedan_1972", "cv_classic_cruiser");
        m.put("ford_galaxie_sedan_1966", "cv_classic_cruiser");
        // Pickups, Vans & Utility
        m.put("fjord-f350", "cv_pickup");
        m.put("fjord-raptor", "cv_raptor");
        m.put("kei_truck", "cv_keybox");
        m.put("opel_campo_cab", "cv_pickup");
        m.put("toyota_pickup", "cv_pickup");
        m.put("van", "cv_delivery_van");
        m.put("postman-car", "cv_delivery_van");
        m.put("ford_courier_van_1999", "cv_delivery_van");
        m.put("ford_e_series_econoline_1986", "cv_delivery_van");
        m.put("volkswagen_transporter_t1", "cv_delivery_van");
        m.put("volkswagen_transporter_t4", "cv_delivery_van");
        m.put("mercedes_benz_mb100_1988", "cv_delivery_van");
        m.put("opel_astra_f_delvan", "cv_delivery_van");
        m.put("forklift", "cv_forklift");
        m.put("flatbed_truck_1938", "cv_tow_truck");
        m.put("truck", "cv_box_truck");
        m.put("rubbish_truck", "cv_garbage_truck");
        // Emergency, Limo, Marine, Aircraft & Legacy Examples
        m.put("police-car", "cv_police");
        m.put("ambulance", "cv_ambulance");
        m.put("fire-engine", "cv_fire_truck");
        m.put("gmc_fire_truck", "cv_fire_truck");
        m.put("new_york_taxi_2005", "cv_taxi");
        m.put("limousine", "cv_limousine");
        m.put("boat", "cv_speedboat");
        m.put("plane-v1", "cv_prop_plane");
        m.put("plane-v2", "cv_prop_plane");
        m.put("vestra", "cv_vestra");
        m.put("private-jet", "cv_private_jet");
        m.put("examplehelicopter", "cv_helicopter");
        m.put("examplehovercraft", "cv_speedboat");
        m.put("exampletank", "cv_bummer_ev");
        return Map.copyOf(m);
    }

    private static Map<String, String> createLegacyNexoVoucherMap() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("alpharomeo159", "cv_190e");
        m.put("bulgogicentodieci", "cv_hypercar");
        m.put("bulgogisupersport", "cv_hypercar");
        m.put("cargobob", "cv_helicopter");
        m.put("ch77_ranabot", "cv_helicopter");
        m.put("chevrolet_bel_air", "cv_classic_cruiser");
        m.put("chevrolet_corvette_c1", "cv_corwet");
        m.put("cirrus_vision_sf50", "cv_private_jet");
        m.put("city", "cv_scooter");
        m.put("city-bus", "cv_city_bus");
        m.put("city_bus", "cv_city_bus");
        m.put("civilian_vehicle_1", "cv_mini_goober");
        m.put("civilian_vehicle_2", "cv_crayola");
        m.put("civilian_vehicle_3", "cv_civil");
        m.put("civilian_vehicle_4", "cv_explorer");
        m.put("civilian_vehicle_5", "cv_offroad_jeep");
        m.put("civilian_vehicle_6", "cv_geneva");
        m.put("civilian_vehicle_7", "cv_pickup");
        m.put("civilian_vehicle_8", "cv_centre");
        m.put("civilian_vehicle_9", "cv_contester");
        m.put("eikplast_ii", "cv_speedboat");
        m.put("f35-jet", "cv_vestra");
        m.put("fishing-boat", "cv_speedboat");
        m.put("fishing_boat", "cv_speedboat");
        m.put("ford_galaxie", "cv_classic_cruiser");
        m.put("ford_raptor", "cv_raptor");
        m.put("garbage_truck", "cv_garbage_truck");
        m.put("gmwe92", "cv_m4");
        m.put("gnwm4", "cv_m4");
        m.put("greenmotorbike", "cv_sportbike");
        m.put("helicopter", "cv_helicopter");
        m.put("jet_f35", "cv_vestra");
        m.put("lamborghini_aventador_sv", "cv_lamborghini");
        m.put("lockheed-shartin", "cv_helicopter");
        m.put("lpr_ec_135", "cv_helicopter");
        m.put("luxury_vehicle_1", "cv_porsche");
        m.put("luxury_vehicle_2", "cv_hatchback");
        m.put("luxury_vehicle_3", "cv_luxury_sedan");
        m.put("luxury_vehicle_4", "cv_luxury_sedan");
        m.put("maverick", "cv_helicopter");
        m.put("mercedes_benz_g550_2018", "cv_gwagon");
        m.put("motorcycle_1", "cv_sportbike");
        m.put("nissan_skyline_hello_kitty", "cv_kitty_coupe");
        m.put("nissan_skyline_r34", "cv_skyview");
        m.put("pizza_boy", "cv_scooter");
        m.put("plane_1", "cv_prop_plane");
        m.put("plane_2", "cv_prop_plane");
        m.put("porsche_911_1982", "cv_porsche");
        m.put("quad", "cv_atv");
        m.put("regalis-heli", "cv_helicopter");
        m.put("rescue-heli", "cv_helicopter");
        m.put("sailboat", "cv_speedboat");
        m.put("scooter", "cv_scooter");
        m.put("speed-boat", "cv_speedboat");
        m.put("speed_boat", "cv_speedboat");
        m.put("subaru_wrx_sti_2020", "cv_wrx");
        m.put("tank", "cv_bummer_ev");
        m.put("tanker", "cv_box_truck");
        m.put("taxi", "cv_taxi");
        m.put("tesla_cybertruck", "cv_cybertruck");
        return Map.copyOf(m);
    }

    /**
     * Resolves a legacy Nexo voucher ID or VehiclesPlus model name to a CityVehicles template ID.
     * Returns {@code null} when the ID does not match any known legacy vehicle (so unrelated
     * Nexo sticks/items are never misidentified as vehicle vouchers).
     */
    public static String resolveLegacyVoucherTemplateId(String rawId) {
        if (rawId == null || rawId.isBlank()) {
            return null;
        }
        String key = rawId.trim().toLowerCase(Locale.ROOT);
        String hit = LEGACY_NEXO_VOUCHER_MAP.get(key);
        if (hit != null) return hit;
        hit = CONSOLIDATED_MODEL_MAP.get(key);
        if (hit != null) return hit;
        String withHyphens = key.replace('_', '-');
        hit = LEGACY_NEXO_VOUCHER_MAP.get(withHyphens);
        if (hit != null) return hit;
        hit = CONSOLIDATED_MODEL_MAP.get(withHyphens);
        if (hit != null) return hit;
        String withUnderscores = key.replace('-', '_');
        hit = LEGACY_NEXO_VOUCHER_MAP.get(withUnderscores);
        if (hit != null) return hit;
        return CONSOLIDATED_MODEL_MAP.get(withUnderscores);
    }

    /**
     * Resolves a legacy VehiclesPlus model ID to its consolidated CityVehicles template ID,
     * or returns the original ID if it has no consolidation mapping.
     */
    public static String resolveConsolidatedTemplateId(String legacyModelId) {
        if (legacyModelId == null || legacyModelId.isBlank()) {
            return legacyModelId;
        }
        String key = legacyModelId.trim().toLowerCase(Locale.ROOT);
        return CONSOLIDATED_MODEL_MAP.getOrDefault(key, legacyModelId);
    }

    public static Integer resolveDefaultMigratedTintRgb(String legacyModelId) {
        if (legacyModelId == null || legacyModelId.isBlank()) {
            return null;
        }
        return DEFAULT_MIGRATED_TINT_RGB.get(legacyModelId.trim().toLowerCase(Locale.ROOT));
    }

    public record MigrationReport(
            int templatesImported,
            int vehiclesMigrated,
            int garagesMigrated,
            int emptyGaragesSkipped,
            long durationMs
    ) {}

    public VehicleTemplate parseHjsonTemplate(Path hjsonFile) throws IOException {
        String content = Files.readString(hjsonFile, StandardCharsets.UTF_8);
        String fallbackId = hjsonFile.getFileName().toString().replace(".hjson", "");
        return parseHjsonTemplateFromString(content, fallbackId);
    }

    public VehicleTemplate parseHjsonTemplateFromString(String hjsonContent, String fallbackId) {
        JsonObject root = HjsonConverter.parseHjson(hjsonContent).getAsJsonObject();

        String id = getStr(root, "id", getStr(root, "name", fallbackId));
        String rawDisplayName = getStr(root, "displayName", id);
        String displayName = VehicleTemplate.cleanDisplayName(rawDisplayName, id);
        String typeStr = getStr(root, "typeId", getStr(root, "type", "cars"));
        VehicleCategory category = VehicleCategory.fromTypeString(typeStr);
        String requiredRoleGroup = getStr(root, "requiredRoleGroup", null);
        String rawIconItemModel = getStr(root, "iconItemModel", null);
        NamespacedKey iconItemModel = rawIconItemModel != null ? NamespacedKey.fromString(rawIconItemModel.toLowerCase(Locale.ROOT)) : null;

        // Parse typeStrategies (e.g. liftoffSpeed for planes/helicopters)
        double liftoffSpeed = category == VehicleCategory.PLANE ? 50.0 : 35.0;
        if (root.has("typeStrategies") && root.get("typeStrategies").isJsonArray()) {
            for (JsonElement stEl : root.getAsJsonArray("typeStrategies")) {
                if (stEl.isJsonObject()) {
                    JsonObject stObj = stEl.getAsJsonObject();
                    if (stObj.has("liftoffSpeed")) {
                        liftoffSpeed = getDouble(stObj, "liftoffSpeed", liftoffSpeed);
                    }
                }
            }
        }

        List<SeatSpec> seats = new ArrayList<>();
        List<Integer> showroomColors = new ArrayList<>();
        List<VisualSpec.ItemPart> itemParts = new ArrayList<>();
        Material iconMat = Material.LEATHER_BOOTS;
        Integer iconCmd = null;
        boolean hasDriverSeatAlready = false;

        // 1. Parse availableColors
        if (root.has("availableColors") && root.get("availableColors").isJsonArray()) {
            for (JsonElement cEl : root.getAsJsonArray("availableColors")) {
                if (!cEl.isJsonObject()) continue;
                JsonObject cObj = cEl.getAsJsonObject();
                int r = clampByte((int) getDouble(cObj, "red", 200));
                int g = clampByte((int) getDouble(cObj, "green", 40));
                int b = clampByte((int) getDouble(cObj, "blue", 40));
                int rgb = (r << 16) | (g << 8) | b;
                // Preserve pure black (0,0,0) as near-black 0x101010 so black showroom swatches work
                int normalized = rgb == 0 ? 0x101010 : rgb;
                if (normalized != DEFAULT_LEATHER_RGB && !showroomColors.contains(normalized)) {
                    showroomColors.add(normalized);
                }
            }
        }

        // 2. Parse parts array (skin, bikeskin, seat, bikeseat, turretseat, wheel, rotor, turret)
        boolean hasNativeRig = root.has("rig") && root.get("rig").isJsonObject()
                && getBool(root.getAsJsonObject("rig"), "nativeTransform", true);
        if (root.has("parts") && root.get("parts").isJsonArray()) {
            for (JsonElement pEl : root.getAsJsonArray("parts")) {
                if (!pEl.isJsonObject()) continue;
                JsonObject pObj = pEl.getAsJsonObject();
                String pType = getStr(pObj, "type", "").toLowerCase(Locale.ROOT);
                double ox = getDouble(pObj, "xoffset", getDouble(pObj, "xOffset", 0.0));
                double oy = getDouble(pObj, "yoffset", getDouble(pObj, "yOffset", 0.0));
                double oz = getDouble(pObj, "zoffset", getDouble(pObj, "zOffset", 0.0));
                float rotOffset = (float) getDouble(pObj, "rotationOffset", 0.0);

                if (pType.contains("seat")) {
                    int idx = seats.size();
                    boolean rawSteer = getBool(pObj, "steer", idx == 0);
                    boolean isDriver = rawSteer && !hasDriverSeatAlready && !"turretseat".equals(pType);
                    if (isDriver) {
                        hasDriverSeatAlready = true;
                    }
                    String controllingTurret = getStr(pObj, "controllingTurret", null);
                    String megBone = getStr(pObj, "megBone", getStr(pObj, "bone", null));
                    // Native rig templates define seats directly in rig axes (xoffset = lateral, zoffset = forward);
                    // legacy VehiclesPlus templates define seats with xoffset = forward, zoffset = lateral.
                    double seatX = hasNativeRig ? ox : oz;
                    double seatZ = hasNativeRig ? oz : ox;
                    seats.add(new SeatSpec(
                            isDriver ? "p_driver" : "p_seat" + idx,
                            idx,
                            isDriver,
                            seatX,
                            oy,
                            seatZ,
                            rotOffset,
                            controllingTurret,
                            megBone
                    ));
                } else if ("wheel".equals(pType)) {
                    boolean steerable = getBool(pObj, "steering", getBool(pObj, "steerable", ox > 0));
                    Material wMat = Material.LEATHER_CHESTPLATE;
                    Integer wCmd = 1;
                    NamespacedKey wItemModel = null;
                    if (pObj.has("item") && pObj.get("item").isJsonObject()) {
                        JsonObject itemObj = pObj.getAsJsonObject("item");
                        wMat = parseMaterialSafe(getStr(itemObj, "material", "LEATHER_CHESTPLATE"), Material.LEATHER_CHESTPLATE);
                        int parsedCmd = (int) getDouble(itemObj, "custommodeldata", 1);
                        wCmd = parsedCmd > 0 ? parsedCmd : null;
                        String rawModel = getStr(itemObj, "itemModel", getStr(itemObj, "item_model", null));
                        if (rawModel != null) {
                            wItemModel = NamespacedKey.fromString(rawModel.toLowerCase(Locale.ROOT));
                        }
                    }
                    itemParts.add(new VisualSpec.ItemPart(
                            "wheel_" + itemParts.size(),
                            steerable ? BoneRole.FRONT_WHEEL : BoneRole.REAR_WHEEL,
                            wMat,
                            wCmd,
                            wItemModel,
                            (float) oz,
                            (float) oy,
                            (float) ox,
                            rotOffset,
                            false,
                            null,
                            0f,
                            null
                    ));
                } else if (pObj.has("item") && pObj.get("item").isJsonObject()) {
                    JsonObject itemObj = pObj.getAsJsonObject("item");
                    String matName = getStr(itemObj, "material", "LEATHER_BOOTS");
                    Material partMat = parseMaterialSafe(matName, Material.LEATHER_BOOTS);
                    int partCmd = itemObj.has("custommodeldata") ? (int) getDouble(itemObj, "custommodeldata", 0) : 0;
                    String itemModel = getStr(itemObj, "itemModel", getStr(itemObj, "item_model", null));

                    if (pType.contains("skin") || iconCmd == null) {
                        iconMat = partMat;
                        if (partCmd > 0) iconCmd = partCmd;
                    }
                    BoneRole partRole = pType.contains("rotor") ? BoneRole.ROTOR_MAIN
                            : (pType.contains("turret") ? BoneRole.TURRET_YAW : BoneRole.CHASSIS);
                    boolean paintable = pType.contains("skin") || pType.contains("turret");
                    String turretId = pType.contains("turret") ? getStr(pObj, "identifier", "turret") : null;
                    float explosionPower = pType.contains("turret") ? (float) getDouble(pObj, "explosionSize", 2.0) : 0f;
                    Material ammoMat = null;
                    if (pObj.has("ammo") && pObj.get("ammo").isJsonObject()) {
                        ammoMat = parseMaterialSafe(getStr(pObj.getAsJsonObject("ammo"), "material", null), null);
                    }

                    if (partCmd > 0 || itemModel != null) {
                        itemParts.add(new VisualSpec.ItemPart(
                                pType + "_" + itemParts.size(),
                                partRole,
                                partMat,
                                partCmd > 0 ? partCmd : null,
                                itemModel != null ? NamespacedKey.fromString(itemModel.toLowerCase(Locale.ROOT)) : null,
                                (float) oz,
                                (float) oy,
                                (float) ox,
                                rotOffset,
                                paintable,
                                turretId,
                                explosionPower,
                                ammoMat
                        ));
                    }
                    if (itemObj.has("color") && itemObj.get("color").isJsonObject()) {
                        JsonObject col = itemObj.getAsJsonObject("color");
                        int r = clampByte((int) getDouble(col, "red", 200));
                        int g = clampByte((int) getDouble(col, "green", 40));
                        int b = clampByte((int) getDouble(col, "blue", 40));
                        int rgb = (r << 16) | (g << 8) | b;
                        int normalized = rgb == 0 ? 0x101010 : rgb;
                        if (normalized != DEFAULT_LEATHER_RGB && !showroomColors.contains(normalized)) {
                            showroomColors.addFirst(normalized);
                        }
                    }
                }
            }
        }

        // 2b. Parse native multi-part `rig` block (ItemDisplayTransform.NONE with exact meter offsets)
        if (root.has("rig") && root.get("rig").isJsonObject()) {
            JsonObject rigObj = root.getAsJsonObject("rig");
            float defaultScale = (float) getDouble(rigObj, "scale", 2.0);
            float rigClearance = (float) getDouble(rigObj, "clearance", getDouble(rigObj, "groundClearance", 0.0));
            boolean nativeTransform = getBool(rigObj, "nativeTransform", true);
            if (rigObj.has("parts") && rigObj.get("parts").isJsonArray()) {
                record PendingRigPart(
                        String partId,
                        String roleStr,
                        BoneRole initialRole,
                        Material mat,
                        Integer cmd,
                        NamespacedKey model,
                        NamespacedKey tintModel,
                        float px,
                        float py,
                        float pz,
                        float yaw,
                        boolean paintable,
                        float scale,
                        boolean nativePart
                ) {}
                List<PendingRigPart> pendingParts = new ArrayList<>();
                double wheelZSum = 0.0;
                int wheelCount = 0;

                int partIdx = 0;
                for (JsonElement rpEl : rigObj.getAsJsonArray("parts")) {
                    if (!rpEl.isJsonObject()) continue;
                    JsonObject rp = rpEl.getAsJsonObject();
                    String partId = getStr(rp, "id", "part_" + partIdx);
                    String roleStr = getStr(rp, "role", null);
                    BoneRole role;
                    if (roleStr != null && !roleStr.isBlank()) {
                        try {
                            role = BoneRole.valueOf(roleStr.trim().toUpperCase(Locale.ROOT));
                        } catch (IllegalArgumentException ex) {
                            role = BoneRole.inferFromBoneName(partId);
                        }
                    } else {
                        role = BoneRole.inferFromBoneName(partId);
                    }
                    Material pMat = parseMaterialSafe(getStr(rp, "material", "LEATHER_BOOTS"), Material.LEATHER_BOOTS);
                    int pCmdRaw = (int) getDouble(rp, "custommodeldata", 0);
                    Integer pCmd = pCmdRaw > 0 ? pCmdRaw : null;
                    String pModelRaw = getStr(rp, "itemModel", getStr(rp, "item_model", null));
                    NamespacedKey pModel = pModelRaw != null ? NamespacedKey.fromString(pModelRaw.toLowerCase(Locale.ROOT)) : null;
                    String pTintRaw = getStr(rp, "tintableItemModel", null);
                    NamespacedKey pTintModel = pTintRaw != null ? NamespacedKey.fromString(pTintRaw.toLowerCase(Locale.ROOT)) : null;
                    float px = (float) getDouble(rp, "xoffset", getDouble(rp, "xOffset", 0.0));
                    float py = (float) getDouble(rp, "yoffset", getDouble(rp, "yOffset", 0.0));
                    float pz = (float) getDouble(rp, "zoffset", getDouble(rp, "zOffset", 0.0));
                    float pYaw = (float) getDouble(rp, "rotationOffset", getDouble(rp, "yawOffset", 0.0));
                    boolean pPaintable = getBool(rp, "paintable", pTintModel != null);
                    float pScale = (float) getDouble(rp, "scale", defaultScale);
                    boolean pNative = getBool(rp, "nativeTransform", nativeTransform);
                    // Fix legacy oversized bus doors (e.g. cv_transit/cv_coach/cv_decker where 16.4-unit door used scale 2.5 on a 10.1-unit body)
                    if (pNative && defaultScale >= 2.9f
                            && (role == BoneRole.FRONT_DOOR || role == BoneRole.REAR_DOOR)
                            && Math.abs(pScale - 2.5f) < 0.01f) {
                        pScale = 1.5f;
                    }

                    if ((roleStr == null || roleStr.isBlank()) && BoneRole.isWheelBoneName(partId)) {
                        wheelZSum += pz;
                        wheelCount++;
                    }
                    if (pModel != null || pCmd != null) {
                        pendingParts.add(new PendingRigPart(
                                partId, roleStr, role, pMat, pCmd, pModel, pTintModel,
                                px, py, pz, pYaw, pPaintable, pScale, pNative
                        ));
                    }
                    partIdx++;
                }

                double avgWheelZ = wheelCount >= 2 ? (wheelZSum / wheelCount) : 0.0;
                for (PendingRigPart p : pendingParts) {
                    BoneRole resolvedRole = p.initialRole();
                    if ((p.roleStr() == null || p.roleStr().isBlank()) && BoneRole.isAmbiguousWheelName(p.partId())) {
                        resolvedRole = BoneRole.classifyWheelByLocalZ(p.partId(), p.pz(), avgWheelZ);
                    }
                    boolean isWheel = resolvedRole == BoneRole.FRONT_WHEEL || resolvedRole == BoneRole.REAR_WHEEL;
                    float resolvedY = (rigClearance != 0f && !isWheel) ? (p.py() + rigClearance) : p.py();
                    itemParts.add(new VisualSpec.ItemPart(
                            p.partId(), resolvedRole, p.mat(), p.cmd(), p.model(),
                            p.px(), resolvedY, p.pz(), p.yaw(), p.paintable(),
                            null, 0f, null, p.scale(), p.nativePart(), p.tintModel()
                    ));
                }
            }
            if (iconItemModel == null && !itemParts.isEmpty()) {
                iconItemModel = itemParts.getFirst().itemModel();
            }
        }

        // 3. Support legacy seats / baseSkin keys if present
        if (seats.isEmpty() && root.has("seats") && root.get("seats").isJsonArray()) {
            int idx = 0;
            for (JsonElement seatEl : root.getAsJsonArray("seats")) {
                if (!seatEl.isJsonObject()) continue;
                JsonObject sObj = seatEl.getAsJsonObject();
                double x = getDouble(sObj, "xOffset", 0.0);
                double y = getDouble(sObj, "yOffset", -1.0);
                double z = getDouble(sObj, "zOffset", 0.0);
                boolean steer = getBool(sObj, "steer", idx == 0) && !hasDriverSeatAlready;
                if (steer) hasDriverSeatAlready = true;
                seats.add(new SeatSpec(steer ? "p_driver" : "p_seat" + idx, idx, steer, x, y, z, 0f));
                idx++;
            }
        }
        if (seats.isEmpty()) {
            seats.add(new SeatSpec("p_driver", 0, true, 0.0, -1.0, 0.0, 0f));
        } else if (!hasDriverSeatAlready) {
            SeatSpec first = seats.getFirst();
            seats.set(0, new SeatSpec("p_driver", first.index(), true, first.xOffset(), first.yOffset(),
                    first.zOffset(), first.yawOffset(), first.controllingTurretId(), first.megBoneName()));
        }

        if (root.has("baseSkin") && root.get("baseSkin").isJsonObject()) {
            JsonObject skin = root.getAsJsonObject("baseSkin");
            iconMat = parseMaterialSafe(getStr(skin, "material", "LEATHER_BOOTS"), Material.LEATHER_BOOTS);
            if (skin.has("customModelData") && skin.get("customModelData").isJsonPrimitive()) {
                iconCmd = (int) getDouble(skin, "customModelData", 0);
                if (iconCmd > 0 && itemParts.isEmpty()) {
                    itemParts.add(new VisualSpec.ItemPart("skin_0", BoneRole.CHASSIS, iconMat, iconCmd, null, 0f, 0f, 0f, 0f));
                }
            }
        }

        if (showroomColors.isEmpty()) {
            showroomColors.addAll(List.of(0xD32F2F, 0x1976D2, 0x388E3C, 0xFBC02D, 0x212121, 0xECEFF1));
        }

        VisualSpec visual = parseModelEngineVisual(root);
        if (visual == null && !itemParts.isEmpty()) {
            visual = new VisualSpec.ItemParts(itemParts);
        }

        // 4. Extract stats, gearbox, drift, exitWhileMoving, permissions, sounds, horn, and exhaust
        double[] maxSpeed = readUpgradableStat(root.get("maxSpeed"), 100.0, 140.0, 5.0, 1500.0);
        double[] fuelTank = readUpgradableStat(root.get("fuelTank"), 50.0, 80.0, 5.0, 1000.0);
        double[] accel = readUpgradableStat(root.get("acceleration"), 55.0, 85.0, 5.0, 1250.0);
        double[] turning = readUpgradableStat(root.get("turningRadius"), 9.0, 15.0, 1.0, 1000.0);
        double brakeForce = getDouble(root, "brakeForce", 14.0);
        double maxHealth = getDouble(root, "health", 100.0);
        double price = getDouble(root, "price", 18000.0);
        int trunkSlots = (int) getDouble(root, "trunkSize", 27);

        boolean drift = getBool(root, "drift", true);
        boolean realisticSteering = getBool(root, "realisticSteering", true);
        boolean exitWhileMoving = getBool(root, "exitWhileMoving", true);
        boolean gearbox = true;
        if (root.has("gearbox") && root.get("gearbox").isJsonObject()) {
            gearbox = getBool(root.getAsJsonObject("gearbox"), "realistic", true);
        }

        double fuelUsage = 4.0;
        String fuelType = "GASOLINE";
        if (root.has("fuel") && root.get("fuel").isJsonObject()) {
            JsonObject fObj = root.getAsJsonObject("fuel");
            fuelUsage = getDouble(fObj, "usage", 4.0);
            fuelType = getStr(fObj, "typeId", getStr(fObj, "type", "GASOLINE")).toUpperCase(Locale.ROOT);
        }

        double hbLength = 3.4, hbWidth = 1.9, hbHeight = 1.5;
        if (root.has("hitbox") && root.get("hitbox").isJsonObject()) {
            JsonObject hb = root.getAsJsonObject("hitbox");
            hbLength = Math.max(1.2, getDouble(hb, "length", 3.4));
            hbWidth = Math.max(1.0, getDouble(hb, "width", 1.9));
            hbHeight = Math.max(1.0, getDouble(hb, "height", 1.5));
        }

        boolean sitWithoutRidePerm = true;
        if (root.has("permissions") && root.get("permissions").isJsonObject()) {
            sitWithoutRidePerm = getBool(root.getAsJsonObject("permissions"), "sitWithoutRidePermission", true);
        }

        VehicleSoundSpec soundSpec = parseSoundAndExhaustSpec(root, hbLength);

        Map<SurfaceType, Double> surfaces = new EnumMap<>(SurfaceType.class);
        for (SurfaceType st : SurfaceType.values()) {
            surfaces.put(st, st.getDefaultSpeedMultiplier());
        }

        VehicleStatSpec statSpec = new VehicleStatSpec(
                maxSpeed[0], Math.max(0.0, maxSpeed[1] - maxSpeed[0]), maxSpeed[2], maxSpeed[3],
                fuelTank[0], Math.max(0.0, fuelTank[1] - fuelTank[0]), fuelTank[2], fuelTank[3],
                fuelUsage, fuelType,
                accel[0], Math.max(0.0, accel[1] - accel[0]), accel[2], accel[3],
                turning[0], Math.max(0.0, turning[1] - turning[0]), turning[2], turning[3],
                brakeForce, maxHealth, liftoffSpeed, drift, gearbox, realisticSteering, exitWhileMoving,
                hbLength, hbWidth, hbHeight, surfaces
        );

        VehicleTemplate.FlatbedSpec flatbed = null;
        if (root.has("flatbed") && root.get("flatbed").isJsonObject()) {
            JsonObject fb = root.getAsJsonObject("flatbed");
            flatbed = new VehicleTemplate.FlatbedSpec(
                    getDouble(fb, "deckY", 1.32),
                    getDouble(fb, "deckZ", -1.85),
                    getDouble(fb, "rampEndZ", -5.4),
                    getDouble(fb, "maxVehicleLength", 5.8)
            );
        }

        return new VehicleTemplate(
                id,
                displayName,
                category,
                statSpec,
                seats,
                showroomColors,
                price,
                sitWithoutRidePerm,
                trunkSlots,
                iconMat,
                iconCmd,
                soundSpec,
                visual,
                iconItemModel,
                requiredRoleGroup,
                flatbed
        );
    }

    private static VehicleSoundSpec parseSoundAndExhaustSpec(JsonObject root, double hbLength) {
        VehicleSoundSpec.SoundClip start = null;
        VehicleSoundSpec.SoundClip idle = null;
        VehicleSoundSpec.SoundClip accel = null;
        VehicleSoundSpec.SoundClip driving = null;
        VehicleSoundSpec.SoundClip slowing = null;

        if (root.has("sounds") && root.get("sounds").isJsonObject()) {
            JsonObject sObj = root.getAsJsonObject("sounds");
            start = parseSoundClip(sObj.get("start"));
            idle = parseSoundClip(sObj.get("idle"));
            accel = parseSoundClip(sObj.get("accelerate"));
            driving = parseSoundClip(sObj.get("driving"));
            slowing = parseSoundClip(sObj.get("slowingDown"));
        }

        boolean hornEnabled = false;
        VehicleSoundSpec.SoundClip hornClip = new VehicleSoundSpec.SoundClip("minecraft:block.note_block.bass", 1.0f, 1.0f, 0.5);
        if (root.has("horn") && root.get("horn").isJsonObject()) {
            JsonObject hObj = root.getAsJsonObject("horn");
            hornEnabled = getBool(hObj, "enabled", false);
            VehicleSoundSpec.SoundClip parsedHorn = parseSoundClip(hObj.get("sound"));
            if (parsedHorn != null) {
                hornClip = parsedHorn;
            }
        }

        boolean exhaustEnabled = false;
        String exhaustParticle = "SMOKE";
        double exX = -0.45, exY = 0.25, exZ = -hbLength * 0.48;
        if (root.has("exhaust") && root.get("exhaust").isJsonObject()) {
            JsonObject eObj = root.getAsJsonObject("exhaust");
            exhaustEnabled = getBool(eObj, "enabled", false);
            exhaustParticle = getStr(eObj, "particle", "SMOKE").toUpperCase(Locale.ROOT);
            // VehiclesPlus exhaust: xoffset = forward/back, zoffset = sideways, yoffset = up/down
            exZ = getDouble(eObj, "xoffset", exZ);
            exY = getDouble(eObj, "yoffset", exY);
            exX = getDouble(eObj, "zoffset", exX);
        }

        return new VehicleSoundSpec(
                start, idle, accel, driving, slowing,
                hornEnabled, hornClip,
                exhaustEnabled, exhaustParticle, exX, exY, exZ
        );
    }

    private static VehicleSoundSpec.SoundClip parseSoundClip(JsonElement el) {
        if (el == null || !el.isJsonObject()) return null;
        JsonObject obj = el.getAsJsonObject();
        String soundName = getStr(obj, "sound", null);
        if (soundName == null || soundName.isBlank()) return null;
        float vol = (float) getDouble(obj, "volume", 1.0);
        float pitch = (float) getDouble(obj, "pitch", 1.0);
        double duration = getDouble(obj, "duration", 1.5);
        return new VehicleSoundSpec.SoundClip(soundName, vol, pitch, duration);
    }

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

        List<String> steering = readStringList(me, "steeringBones");
        List<String> paintBones = readStringList(me, "paintBones");
        List<String> headlightBones = readStringList(me, "headlightBones");
        return new VisualSpec.ModelEngine(
                model,
                getStr(me, "driveAnimation", null),
                getStr(me, "idleAnimation", null),
                getStr(me, "doorOpenAnimation", null),
                getStr(me, "doorCloseAnimation", null),
                steering,
                paintBones,
                headlightBones,
                getDouble(me, "driveSpeedPerKmh", 0.05)
        );
    }

    private static List<String> readStringList(JsonObject obj, String key) {
        List<String> list = new ArrayList<>();
        if (obj.has(key) && obj.get(key).isJsonArray()) {
            for (JsonElement el : obj.getAsJsonArray(key)) {
                if (el.isJsonPrimitive()) {
                    list.add(el.getAsString());
                }
            }
        }
        return list;
    }

    public RimDesign parseRimHjson(String hjsonContent, String fallbackId) {
        JsonObject root = HjsonConverter.parseHjson(hjsonContent).getAsJsonObject();
        String id = getStr(root, "id", getStr(root, "name", fallbackId));
        String displayName = VehicleTemplate.cleanDisplayName(getStr(root, "displayName", id), id);
        double price = getDouble(root, "price", 1000.0);

        Material mat = Material.LEATHER_CHESTPLATE;
        Integer cmd = 1;
        NamespacedKey itemModel = null;
        int defaultRgb = -1;
        if (root.has("skin") && root.get("skin").isJsonObject()) {
            JsonObject skin = root.getAsJsonObject("skin");
            mat = parseMaterialSafe(getStr(skin, "material", "LEATHER_CHESTPLATE"), Material.LEATHER_CHESTPLATE);
            int parsedCmd = (int) getDouble(skin, "custommodeldata", 1);
            cmd = parsedCmd > 0 ? parsedCmd : null;
            String rawModel = getStr(skin, "itemModel", getStr(skin, "item_model", null));
            if (rawModel != null) {
                itemModel = NamespacedKey.fromString(rawModel.toLowerCase(Locale.ROOT));
            }
            if (skin.has("color") && skin.get("color").isJsonObject()) {
                JsonObject c = skin.getAsJsonObject("color");
                int rgb = (clampByte((int) getDouble(c, "red", 160)) << 16)
                        | (clampByte((int) getDouble(c, "green", 101)) << 8)
                        | clampByte((int) getDouble(c, "blue", 64));
                if (rgb != DEFAULT_LEATHER_RGB) {
                    defaultRgb = rgb;
                }
            }
        }
        return new RimDesign(id, displayName, mat, cmd, itemModel, defaultRgb, price);
    }

    /**
     * Loads all bundled VehiclesPlus {@code .hjson} vehicle templates from {@code /vehiclesplus/manifest.json}
     * inside the plugin JAR.
     */
    public int loadBundledTemplatesFromJar(ClassLoader classLoader, Map<String, VehicleTemplate> templateRegistry, Logger logger) {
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
                    templateRegistry.put(tpl.id().toLowerCase(Locale.ROOT), tpl);
                    loaded++;
                } catch (Exception e) {
                    if (logger != null) {
                        logger.warning("Failed to parse bundled template " + relPath + ": " + e.getMessage());
                    }
                }
            }
        } catch (Exception e) {
            if (logger != null) {
                logger.warning("Could not read vehiclesplus/manifest.json: " + e.getMessage());
            }
        }
        return loaded;
    }

    public int loadBundledTemplatesFromJar(ClassLoader classLoader, Map<String, VehicleTemplate> templateRegistry) {
        return loadBundledTemplatesFromJar(classLoader, templateRegistry, null);
    }

    private static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger("CityVehicles");

    /** Read-only dry-run audit summary for inspecting a VehiclesPlus {@code data.db} before migrating. */
    public record DryRunReport(
            int totalVehicles,
            int activeGarages,
            int emptyGaragesSkipped,
            int vehiclesWithTrunkItems,
            int totalTrunkItemSlots,
            Map<String, Integer> countsByTargetModel,
            Map<String, Integer> unmappedLegacyModels,
            List<String> duplicatePlates,
            long durationMs
    ) {}

    public void loadRims(ClassLoader classLoader, Path pluginDataDir, Path vpDir, Map<String, RimDesign> rimRegistry) {
        List<String> bundledRims = new ArrayList<>();
        try (InputStream manifestIn = classLoader.getResourceAsStream("vehiclesplus/manifest.json")) {
            if (manifestIn != null) {
                JsonArray arr = JsonParser.parseString(new String(manifestIn.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonArray();
                for (JsonElement el : arr) {
                    if (!el.isJsonPrimitive()) continue;
                    String rel = el.getAsString();
                    if (rel.startsWith("rims/") && rel.endsWith(".hjson")) {
                        bundledRims.add(rel);
                    }
                }
            }
        } catch (Exception e) {
            LOG.warning("[VehiclesPlusMigrator] Failed to read vehiclesplus/manifest.json: " + e.getMessage());
        }
        if (bundledRims.isEmpty()) {
            bundledRims.add("rims/default.hjson");
        }
        for (String rel : bundledRims) {
            try (InputStream in = classLoader.getResourceAsStream("vehiclesplus/" + rel)) {
                if (in != null) {
                    String fallback = rel.substring(rel.lastIndexOf('/') + 1).replace(".hjson", "");
                    RimDesign rim = parseRimHjson(new String(in.readAllBytes(), StandardCharsets.UTF_8), fallback);
                    rimRegistry.put(rim.id().toLowerCase(Locale.ROOT), rim);
                }
            } catch (Exception e) {
                LOG.warning("[VehiclesPlusMigrator] Failed to parse bundled rim '" + rel + "': " + e.getMessage());
            }
        }
        for (Path dir : List.of(
                vpDir != null ? vpDir.resolve("rims") : Path.of(""),
                pluginDataDir != null ? pluginDataDir.resolve("rims") : Path.of("")
        )) {
            if (dir.toString().isEmpty() || !Files.isDirectory(dir)) continue;
            try (Stream<Path> files = Files.walk(dir, 2)) {
                for (Path f : files.filter(p -> p.toString().endsWith(".hjson")).toList()) {
                    try {
                        String raw = Files.readString(f, StandardCharsets.UTF_8);
                        String fallback = f.getFileName().toString().replace(".hjson", "");
                        RimDesign rim = parseRimHjson(raw, fallback);
                        rimRegistry.put(rim.id().toLowerCase(Locale.ROOT), rim);
                    } catch (Exception e) {
                        LOG.warning("[VehiclesPlusMigrator] Failed to parse rim file '" + f + "': " + e.getMessage());
                    }
                }
            } catch (IOException e) {
                LOG.warning("[VehiclesPlusMigrator] Failed to scan rims directory '" + dir + "': " + e.getMessage());
            }
        }
    }

    /**
     * Audits a legacy VehiclesPlus SQLite database completely read-only (zero writes to any target DB).
     * Reports target model distribution, unmapped models, trunk item slot totals, plate collisions,
     * and active vs skipped empty garages.
     */
    public DryRunReport dryRunMigration(Path vpSqliteDbPath, Set<String> registeredTemplateIds) throws SQLException {
        long start = System.currentTimeMillis();
        if (vpSqliteDbPath == null || !Files.isRegularFile(vpSqliteDbPath)) {
            return new DryRunReport(0, 0, 0, 0, 0, Map.of(), Map.of(), List.of(), 0L);
        }
        Set<String> known = new HashSet<>();
        if (registeredTemplateIds != null) {
            for (String id : registeredTemplateIds) {
                if (id != null) known.add(id.toLowerCase(Locale.ROOT));
            }
        }
        String srcJdbc = "jdbc:sqlite:file:" + vpSqliteDbPath.toAbsolutePath() + "?mode=ro";
        Map<UUID, String> vehicleToGarage = new LinkedHashMap<>();
        Map<String, Garage> parsedGarages = new LinkedHashMap<>();
        Map<String, Integer> countsByTarget = new LinkedHashMap<>();
        Map<String, Integer> unmapped = new LinkedHashMap<>();
        Map<String, Integer> plateCounts = new LinkedHashMap<>();
        int totalVehicles = 0;
        int vehiclesWithTrunk = 0;
        int totalTrunkSlots = 0;

        try (Connection srcConn = DriverManager.getConnection(srcJdbc)) {
            try (PreparedStatement ps = srcConn.prepareStatement("SELECT name, data FROM garages");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Garage g = parseLegacyGarageJson(rs.getString("name"), rs.getString("data"), vehicleToGarage);
                    if (g != null) {
                        parsedGarages.put(g.getName().toLowerCase(Locale.ROOT), g);
                    }
                }
            }
            try (PreparedStatement ps = srcConn.prepareStatement("SELECT vehicleUUID, data FROM vehicles");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String jsonStr = rs.getString("data");
                    if (jsonStr == null || jsonStr.isBlank()) continue;
                    totalVehicles++;
                    try {
                        JsonObject obj = JsonParser.parseString(jsonStr).getAsJsonObject();
                        String legacyModel = getStr(obj, "vehicleModel", "unknown");
                        String resolved = resolveConsolidatedTemplateId(legacyModel);
                        countsByTarget.merge(resolved, 1, Integer::sum);
                        if (!known.isEmpty() && !known.contains(resolved.toLowerCase(Locale.ROOT))) {
                            unmapped.merge(legacyModel, 1, Integer::sum);
                        }
                        String plate = getStr(obj, "licensePlate", null);
                        if (plate != null && !plate.isBlank()) {
                            plateCounts.merge(plate.trim().toUpperCase(Locale.ROOT), 1, Integer::sum);
                        }
                        if (obj.has("trunkSlots") && obj.get("trunkSlots").isJsonObject()) {
                            JsonObject slotsObj = obj.getAsJsonObject("trunkSlots");
                            int nonEmpty = 0;
                            for (Map.Entry<String, JsonElement> entry : slotsObj.entrySet()) {
                                JsonElement val = entry.getValue();
                                if (val != null && !val.isJsonNull() && (!val.isJsonPrimitive() || !val.getAsString().isBlank())) {
                                    nonEmpty++;
                                }
                            }
                            if (nonEmpty > 0) {
                                vehiclesWithTrunk++;
                                totalTrunkSlots += nonEmpty;
                            }
                        } else if (obj.has("trunk") && obj.get("trunk").isJsonObject()) {
                            JsonObject trunkObj = obj.getAsJsonObject("trunk");
                            if (trunkObj.has("slots") && trunkObj.get("slots").isJsonObject()) {
                                int nonEmpty = trunkObj.getAsJsonObject("slots").size();
                                if (nonEmpty > 0) {
                                    vehiclesWithTrunk++;
                                    totalTrunkSlots += nonEmpty;
                                }
                            }
                        }
                    } catch (Exception e) {
                        LOG.warning("[VehiclesPlusMigrator] Dry-run skipped corrupt vehicle row '"
                                + rs.getString("vehicleUUID") + "': " + e.getMessage());
                    }
                }
            }
        }

        int activeGarages = 0;
        int emptySkipped = 0;
        for (Garage g : parsedGarages.values()) {
            boolean hasVehicles = !g.getVehicleUuids().isEmpty();
            boolean hasSharedMembers = g.getMemberRoles().size() > 1 || !g.isPersonal();
            if (hasVehicles || hasSharedMembers) activeGarages++;
            else emptySkipped++;
        }

        List<String> dupPlates = plateCounts.entrySet().stream()
                .filter(e -> e.getValue() > 1)
                .map(e -> e.getKey() + " (x" + e.getValue() + ")")
                .toList();

        return new DryRunReport(
                totalVehicles, activeGarages, emptySkipped,
                vehiclesWithTrunk, totalTrunkSlots,
                countsByTarget, unmapped, dupPlates,
                System.currentTimeMillis() - start
        );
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
                        String tplKey = tpl.id().toLowerCase(Locale.ROOT);
                        if (CONSOLIDATED_MODEL_MAP.containsKey(tplKey)) {
                            continue; // Consolidated into a bundled v1.13 cv_* studio template
                        }
                        templateRegistry.put(tplKey, tpl);
                        importedTemplates++;
                    } catch (Exception e) {
                        LOG.warning("[VehiclesPlusMigrator] Failed to parse template file '" + file + "': " + e.getMessage());
                    }
                }
            }
        }

        int migratedVehicles = 0;
        int migratedGarages = 0;
        int skippedEmptyGarages = 0;

        if (vpSqliteDbPath != null && Files.isRegularFile(vpSqliteDbPath)) {
            String srcJdbc = "jdbc:sqlite:" + vpSqliteDbPath.toAbsolutePath();
            Map<UUID, String> vehicleToGarage = new LinkedHashMap<>();
            Map<String, Garage> parsedGaragesByName = new LinkedHashMap<>();

            try (Connection srcConn = DriverManager.getConnection(srcJdbc)) {
                try (PreparedStatement ps = srcConn.prepareStatement("SELECT name, data FROM garages");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String name = rs.getString("name");
                        String jsonStr = rs.getString("data");
                        Garage g = parseLegacyGarageJson(name, jsonStr, vehicleToGarage);
                        if (g != null) {
                            parsedGaragesByName.put(g.getName().toLowerCase(Locale.ROOT), g);
                        }
                    }
                }

                List<OwnedVehicle> vehiclesToSave = new ArrayList<>();
                try (PreparedStatement ps = srcConn.prepareStatement("SELECT vehicleUUID, data FROM vehicles");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String uuidStr = rs.getString("vehicleUUID");
                        String jsonStr = rs.getString("data");
                        OwnedVehicle ov = parseLegacyVehicleJson(uuidStr, jsonStr, vehicleToGarage, parsedGaragesByName);
                        if (ov != null) {
                            String tplKey = ov.getTemplateId().toLowerCase(Locale.ROOT);
                            VehicleTemplate existingTpl = templateRegistry.get(tplKey);
                            if (existingTpl != null && existingTpl.displayName() != null && !existingTpl.displayName().isBlank()) {
                                ov.setCustomName(existingTpl.displayName());
                            }
                            vehiclesToSave.add(ov);
                            migratedVehicles++;

                            if (existingTpl == null) {
                                VehicleCategory cat = VehicleCategory.fromTypeString(ov.getTemplateId());
                                templateRegistry.put(tplKey, new VehicleTemplate(
                                        ov.getTemplateId(),
                                        ov.getCustomName() != null ? ov.getCustomName() : ov.getTemplateId(),
                                        cat,
                                        VehicleStatSpec.defaultForCategory(cat),
                                        List.of(new SeatSpec("p_driver", 0, true, 0.0, -1.0, 0.0, 0f)),
                                        List.of(0xD32F2F),
                                        18000.0,
                                        true,
                                        27,
                                        Material.LEATHER_BOOTS,
                                        null,
                                        VehicleSoundSpec.defaults(),
                                        null
                                ));
                            }
                        }
                    }
                }

                // Only persist garages that actually hold vehicles or shared members (skip empty placeholder rows)
                List<Garage> garagesToSave = new ArrayList<>();
                for (Garage g : parsedGaragesByName.values()) {
                    boolean hasVehicles = !g.getVehicleUuids().isEmpty();
                    boolean hasSharedMembers = g.getMemberRoles().size() > 1 || !g.isPersonal();
                    if (hasVehicles || hasSharedMembers) {
                        garagesToSave.add(g);
                        migratedGarages++;
                    } else {
                        skippedEmptyGarages++;
                    }
                }

                try (Connection targetConn = targetDb.getConnection()) {
                    targetDb.saveGarageBatch(targetConn, garagesToSave);
                    targetDb.saveVehicleBatch(targetConn, vehiclesToSave);
                }
            }
        }

        long elapsed = System.currentTimeMillis() - start;
        return new MigrationReport(importedTemplates, migratedVehicles, migratedGarages, skippedEmptyGarages, elapsed);
    }

    public static Garage parseLegacyGarageJson(String fallbackName, String jsonStr, Map<UUID, String> vehicleToGarageOut) {
        if (jsonStr == null || jsonStr.isBlank()) return null;
        try {
            JsonObject obj = JsonParser.parseString(jsonStr).getAsJsonObject();
            String name = getStr(obj, "name", fallbackName);
            String displayName = VehicleTemplate.cleanDisplayName(getStr(obj, "displayName", name), name);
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

    public static OwnedVehicle parseLegacyVehicleJson(
            String fallbackUuid,
            String jsonStr,
            Map<UUID, String> vehicleToGarage,
            Map<String, Garage> garagesByName
    ) {
        if (jsonStr == null || jsonStr.isBlank()) return null;
        try {
            JsonObject obj = JsonParser.parseString(jsonStr).getAsJsonObject();
            UUID uuid = parseUuidSafe(getStr(obj, "uuid", fallbackUuid));
            if (uuid == null) return null;

            String legacyModelId = getStr(obj, "vehicleModel", "Carolla");
            String modelId = resolveConsolidatedTemplateId(legacyModelId);
            String displayName = VehicleTemplate.cleanDisplayName(getStr(obj, "displayName", legacyModelId), legacyModelId);
            String garageName = vehicleToGarage != null ? vehicleToGarage.getOrDefault(uuid, "server") : "server";

            // Resolve true owner UUID from the owning garage (since VP names personal garages after player usernames)
            UUID ownerUuid = parseUuidSafe(garageName);
            if (ownerUuid == null && garagesByName != null) {
                Garage owningGarage = garagesByName.get(garageName.toLowerCase(Locale.ROOT));
                if (owningGarage != null && owningGarage.getOwnerUuid() != null) {
                    ownerUuid = owningGarage.getOwnerUuid();
                }
            }

            OwnedVehicle ov = new OwnedVehicle(uuid, modelId, ownerUuid);
            ov.setGarageName(garageName);
            ov.setCustomName(displayName);
            ov.setDrifted(getBool(obj, "drifted", true));
            ov.setLocked(getBool(obj, "locked", true));
            ov.setPersistentSpawn(getBool(obj, "persistent", false));
            int paintRgb = extractLegacyPaintRgb(obj);
            if (paintRgb == -1) {
                Integer fallbackTint = resolveDefaultMigratedTintRgb(legacyModelId);
                if (fallbackTint != null) {
                    paintRgb = fallbackTint;
                }
            }
            ov.setPaintRgb(paintRgb);

            // Migrate trunk items if present and running on a live Bukkit server
            if (obj.has("trunkSlots") && obj.get("trunkSlots").isJsonObject()) {
                ItemStack[] trunk = decodeLegacyTrunkSlots(obj.getAsJsonObject("trunkSlots"));
                if (trunk != null) {
                    ov.setTrunkContents(trunk);
                }
            }

            if (obj.has("statics") && obj.get("statics").isJsonObject()) {
                JsonObject statics = obj.getAsJsonObject("statics");
                ov.setCurrentFuel(getDouble(statics, "currentFuel", 50.0));
                ov.setCurrentHealth(getDouble(statics, "currentHealth", 100.0));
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
                ov.setPersistentYaw((float) getDouble(loc, "yaw", 0.0));
            }

            return ov;
        } catch (Exception e) {
            return null;
        }
    }

    private static int extractLegacyPaintRgb(JsonObject vehicleObj) {
        if (!vehicleObj.has("parts") || !vehicleObj.get("parts").isJsonArray()) {
            return -1;
        }
        for (JsonElement pEl : vehicleObj.getAsJsonArray("parts")) {
            if (!pEl.isJsonObject()) continue;
            JsonObject pObj = pEl.getAsJsonObject();
            String type = getStr(pObj, "type", "").toLowerCase(Locale.ROOT);
            if (!type.contains("skin")) continue;
            if (pObj.has("item") && pObj.get("item").isJsonObject()) {
                JsonObject itemNode = pObj.getAsJsonObject("item");
                if (itemNode.has("color") && itemNode.get("color").isJsonObject()) {
                    JsonObject col = itemNode.getAsJsonObject("color");
                    int rgb = (clampByte((int) getDouble(col, "red", 160)) << 16)
                            | (clampByte((int) getDouble(col, "green", 101)) << 8)
                            | clampByte((int) getDouble(col, "blue", 64));
                    if (rgb != DEFAULT_LEATHER_RGB && rgb != 0) {
                        return rgb;
                    }
                }
                if (itemNode.has("item") && Bukkit.getServer() != null) {
                    ItemStack decoded = decodeLegacyBukkitItem(itemNode.get("item").getAsString());
                    if (decoded != null && decoded.getItemMeta() instanceof LeatherArmorMeta leather && leather.isDyed()) {
                        int rgb = leather.getColor().asRGB() & 0xFFFFFF;
                        if (rgb != DEFAULT_LEATHER_RGB) {
                            return rgb;
                        }
                    }
                }
            }
        }
        return -1;
    }

    private static ItemStack[] decodeLegacyTrunkSlots(JsonObject trunkSlotsObj) {
        if (trunkSlotsObj.isEmpty() || Bukkit.getServer() == null) {
            return null;
        }
        ItemStack[] items = new ItemStack[54];
        boolean any = false;
        for (Map.Entry<String, JsonElement> entry : trunkSlotsObj.entrySet()) {
            try {
                int slot = Integer.parseInt(entry.getKey());
                if (slot < 0 || slot >= 54 || !entry.getValue().isJsonObject()) continue;
                JsonObject wrapper = entry.getValue().getAsJsonObject();
                if (!wrapper.has("item")) continue;
                ItemStack decoded = decodeLegacyBukkitItem(wrapper.get("item").getAsString());
                if (decoded != null && !decoded.getType().isAir()) {
                    items[slot] = decoded;
                    any = true;
                }
            } catch (Exception e) {
                LOG.warning("[VehiclesPlusMigrator] Failed to decode legacy trunk slot '" + entry.getKey() + "': " + e.getMessage());
            }
        }
        return any ? items : null;
    }

    @SuppressWarnings("deprecation")
    private static ItemStack decodeLegacyBukkitItem(String base64) {
        if (base64 == null || base64.isBlank()) return null;
        try {
            byte[] raw = Base64.getMimeDecoder().decode(base64);
            try (BukkitObjectInputStream ois = new BukkitObjectInputStream(new ByteArrayInputStream(raw))) {
                Object read = ois.readObject();
                if (read instanceof ItemStack stack) {
                    return stack;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static double[] readUpgradableStat(JsonElement el, double defBase, double defMax, double defStep, double defCost) {
        if (el == null || !el.isJsonObject()) {
            return new double[]{defBase, defMax, defStep, defCost};
        }
        JsonObject obj = el.getAsJsonObject();
        boolean upgradable = getBool(obj, "upgradable", true);
        double base = getDouble(obj, "base", defBase);
        double max = upgradable ? getDouble(obj, "max", defMax) : base;
        return new double[]{
                base,
                max,
                getDouble(obj, "step", defStep),
                getDouble(obj, "stepCost", getDouble(obj, "upgradeCost", defCost))
        };
    }

    private static Material parseMaterialSafe(String name, Material fallback) {
        if (name == null || name.isBlank()) return fallback;
        try {
            return Material.valueOf(name.trim().toUpperCase(Locale.ROOT).replace("MINECRAFT:", ""));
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

    private static int clampByte(int v) {
        return Math.max(0, Math.min(255, v));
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
