package com.cityvehicles.render;

import com.cityvehicles.model.BoneRole;
import org.bukkit.Material;

import java.util.ArrayList;
import java.util.List;

/**
 * Perceptual CIELAB (Delta-E) color palette matcher that maps arbitrary RGB/RGBA colors
 * from Blockbench (.bbmodel) and Minecraft (.json) UV textures and player paintjobs to the closest
 * vanilla Minecraft BlockDisplay Material — enabling 1:1 resource-pack-free vehicle rendering.
 */
public final class BlockColorPalette {

    private record PaletteEntry(Material material, int rgb, double l, double a, double b, boolean translucent, boolean metallic) {}

    private static final List<PaletteEntry> NEUTRAL_PALETTE = new ArrayList<>();
    private static final List<PaletteEntry> SOLID_PALETTE = new ArrayList<>();
    private static final List<PaletteEntry> GLASS_PALETTE = new ArrayList<>();

    static {
        // Smooth neutral greys, metals, chrome, and blacks (used for low-saturation stainless steel, chrome, trim, tires)
        registerNeutral(Material.SMOOTH_QUARTZ, 0xEDE6E0, true);
        registerNeutral(Material.WHITE_CONCRETE, 0xCFD5D6, false);
        registerNeutral(Material.IRON_BLOCK, 0xC4C8CE, true);
        registerNeutral(Material.SMOOTH_STONE, 0x9E9E9E, true);
        registerNeutral(Material.POLISHED_ANDESITE, 0x848786, true);
        registerNeutral(Material.LIGHT_GRAY_CONCRETE, 0x7D7D73, false);
        registerNeutral(Material.CYAN_TERRACOTTA, 0x565B5B, false);
        registerNeutral(Material.POLISHED_DEEPSLATE, 0x484849, true);
        registerNeutral(Material.GRAY_CONCRETE, 0x36393D, false);
        registerNeutral(Material.POLISHED_BLACKSTONE, 0x29262C, true);
        registerNeutral(Material.BLACK_TERRACOTTA, 0x201612, false);
        registerNeutral(Material.COAL_BLOCK, 0x151517, false);
        registerNeutral(Material.BLACK_CONCRETE, 0x080A0F, false);

        SOLID_PALETTE.addAll(NEUTRAL_PALETTE);

        // Concretes (vibrant automotive finishes)
        registerSolid(Material.BROWN_CONCRETE, 0x603B1F, false);
        registerSolid(Material.RED_CONCRETE, 0x8E2020, false);
        registerSolid(Material.ORANGE_CONCRETE, 0xE06100, false);
        registerSolid(Material.YELLOW_CONCRETE, 0xF0AF15, false);
        registerSolid(Material.LIME_CONCRETE, 0x5EA818, false);
        registerSolid(Material.GREEN_CONCRETE, 0x495B24, false);
        registerSolid(Material.CYAN_CONCRETE, 0x157788, false);
        registerSolid(Material.LIGHT_BLUE_CONCRETE, 0x2389C6, false);
        registerSolid(Material.BLUE_CONCRETE, 0x2C2E8F, false);
        registerSolid(Material.PURPLE_CONCRETE, 0x641F9C, false);
        registerSolid(Material.MAGENTA_CONCRETE, 0xA9309F, false);
        registerSolid(Material.PINK_CONCRETE, 0xD5658E, false);

        // Terracottas (warm/muted tones, interiors, trims)
        registerSolid(Material.WHITE_TERRACOTTA, 0xD1B2A1, false);
        registerSolid(Material.LIGHT_GRAY_TERRACOTTA, 0x876A61, false);
        registerSolid(Material.GRAY_TERRACOTTA, 0x392A23, false);
        registerSolid(Material.BROWN_TERRACOTTA, 0x4D3323, false);
        registerSolid(Material.RED_TERRACOTTA, 0x8F3D2E, false);
        registerSolid(Material.ORANGE_TERRACOTTA, 0xA15325, false);
        registerSolid(Material.YELLOW_TERRACOTTA, 0xBA8523, false);
        registerSolid(Material.LIME_TERRACOTTA, 0x677534, false);
        registerSolid(Material.GREEN_TERRACOTTA, 0x4C532A, false);
        registerSolid(Material.LIGHT_BLUE_TERRACOTTA, 0x716C89, false);
        registerSolid(Material.BLUE_TERRACOTTA, 0x4A3B5B, false);
        registerSolid(Material.PURPLE_TERRACOTTA, 0x764656, false);
        registerSolid(Material.MAGENTA_TERRACOTTA, 0x95586C, false);
        registerSolid(Material.PINK_TERRACOTTA, 0xA14E4E, false);
        registerSolid(Material.TERRACOTTA, 0x985E43, false);

        // Metals & Accents
        registerSolid(Material.COPPER_BLOCK, 0xC06B4F, true);
        registerSolid(Material.GOLD_BLOCK, 0xF6D03D, true);
        registerSolid(Material.EMERALD_BLOCK, 0x2ACB57, true);
        registerSolid(Material.DIAMOND_BLOCK, 0x62EDE4, true);
        registerSolid(Material.LAPIS_BLOCK, 0x1E438C, false);
        registerSolid(Material.REDSTONE_BLOCK, 0xAF1805, true);
        registerSolid(Material.SEA_LANTERN, 0xACDBC2, true);
        registerSolid(Material.OCHRE_FROGLIGHT, 0xFBF4CE, true);

        // Translucent Stained Glass (for windshields, windows, lenses)
        registerGlass(Material.TINTED_GLASS, 0x2C262E);
        registerGlass(Material.BLACK_STAINED_GLASS, 0x191919);
        registerGlass(Material.GRAY_STAINED_GLASS, 0x4C4C4C);
        registerGlass(Material.LIGHT_GRAY_STAINED_GLASS, 0x999999);
        registerGlass(Material.WHITE_STAINED_GLASS, 0xFFFFFF);
        registerGlass(Material.LIGHT_BLUE_STAINED_GLASS, 0x6699D8);
        registerGlass(Material.CYAN_STAINED_GLASS, 0x4C7F99);
        registerGlass(Material.BLUE_STAINED_GLASS, 0x334CB2);
        registerGlass(Material.RED_STAINED_GLASS, 0x993333);
        registerGlass(Material.ORANGE_STAINED_GLASS, 0xD87F33);
        registerGlass(Material.YELLOW_STAINED_GLASS, 0xE5E533);
    }

    private BlockColorPalette() {}

    private static void registerNeutral(Material material, int rgb, boolean metallic) {
        double[] lab = rgbToLab(rgb);
        NEUTRAL_PALETTE.add(new PaletteEntry(material, rgb, lab[0], lab[1], lab[2], false, metallic));
    }

    private static void registerSolid(Material material, int rgb, boolean metallic) {
        double[] lab = rgbToLab(rgb);
        SOLID_PALETTE.add(new PaletteEntry(material, rgb, lab[0], lab[1], lab[2], false, metallic));
    }

    private static void registerGlass(Material material, int rgb) {
        double[] lab = rgbToLab(rgb);
        GLASS_PALETTE.add(new PaletteEntry(material, rgb, lab[0], lab[1], lab[2], true, false));
    }

    /**
     * Match an RGBA color + bone role to the best vanilla Material for zero-resource-pack rendering.
     */
    public static Material matchMaterial(int rgb, int alpha, BoneRole role) {
        if (role == BoneRole.GLASS_WINDOW || (alpha > 15 && alpha < 215)) {
            return matchClosest(rgb, GLASS_PALETTE);
        }
        if (role == BoneRole.HEADLIGHT) {
            return Material.SEA_LANTERN;
        }
        if (role == BoneRole.BRAKELIGHT) {
            return Material.REDSTONE_BLOCK;
        }
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        if (role == BoneRole.FRONT_WHEEL || role == BoneRole.REAR_WHEEL) {
            int luma = (r * 299 + g * 587 + b * 114) / 1000;
            if (luma < 65) {
                return Material.BLACK_CONCRETE;
            } else if (luma < 120) {
                return Material.POLISHED_DEEPSLATE;
            } else {
                return Material.IRON_BLOCK;
            }
        }
        int maxC = Math.max(r, Math.max(g, b));
        int minC = Math.min(r, Math.min(g, b));
        if (maxC - minC <= 36) {
            return matchClosest(rgb, NEUTRAL_PALETTE);
        }
        return matchClosest(rgb, SOLID_PALETTE);
    }

    /**
     * Match a player's custom RGB paintjob to the closest vibrant body material.
     */
    public static Material matchPaintMaterial(int paintRgb) {
        int r = (paintRgb >> 16) & 0xFF;
        int g = (paintRgb >> 8) & 0xFF;
        int b = paintRgb & 0xFF;
        if (Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) <= 28) {
            return matchClosest(paintRgb, NEUTRAL_PALETTE);
        }
        return matchClosest(paintRgb, SOLID_PALETTE);
    }

    private static Material matchClosest(int rgb, List<PaletteEntry> palette) {
        double[] targetLab = rgbToLab(rgb);
        Material best = Material.WHITE_CONCRETE;
        double bestDistSq = Double.MAX_VALUE;
        for (PaletteEntry entry : palette) {
            double dl = targetLab[0] - entry.l();
            double da = targetLab[1] - entry.a();
            double db = targetLab[2] - entry.b();
            double distSq = dl * dl + da * da + db * db;
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                best = entry.material();
            }
        }
        return best;
    }

    /**
     * Converts 24-bit sRGB integer to perceptual CIELAB [L*, a*, b*].
     */
    public static double[] rgbToLab(int rgb) {
        double r = ((rgb >> 16) & 0xFF) / 255.0;
        double g = ((rgb >> 8) & 0xFF) / 255.0;
        double b = (rgb & 0xFF) / 255.0;

        r = (r > 0.04045) ? Math.pow((r + 0.055) / 1.055, 2.4) : (r / 12.92);
        g = (g > 0.04045) ? Math.pow((g + 0.055) / 1.055, 2.4) : (g / 12.92);
        b = (b > 0.04045) ? Math.pow((b + 0.055) / 1.055, 2.4) : (b / 12.92);

        double x = (r * 0.4124 + g * 0.3576 + b * 0.1805) / 0.95047;
        double y = (r * 0.2126 + g * 0.7152 + b * 0.0722) / 1.00000;
        double z = (r * 0.0193 + g * 0.1192 + b * 0.9505) / 1.08883;

        x = (x > 0.008856) ? Math.cbrt(x) : (7.787 * x + 16.0 / 116.0);
        y = (y > 0.008856) ? Math.cbrt(y) : (7.787 * y + 16.0 / 116.0);
        z = (z > 0.008856) ? Math.cbrt(z) : (7.787 * z + 16.0 / 116.0);

        return new double[]{
                (116.0 * y) - 16.0,
                500.0 * (x - y),
                200.0 * (y - z)
        };
    }
}
