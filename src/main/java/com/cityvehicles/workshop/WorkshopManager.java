package com.cityvehicles.workshop;

import com.cityvehicles.model.BoneNode;
import com.cityvehicles.model.BoneRole;
import com.cityvehicles.model.DisplayCubeSpec;
import com.cityvehicles.model.SeatSpec;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-Game 3D Voxel Vehicle Workshop Builder & Gizmo Transform Editor.
 *
 * <p>Allows players and builders to construct a vehicle out of full-size blocks in a workshop bay,
 * tag functional bones (wheels, doors, hood, trunk, seats, lights) with the Workshop Wrench,
 * greedy-merge & shrink the structure into a high-detail miniature DisplayEntity rig,
 * fine-tune parts with 3D gizmo controls, and compile it into a driveable or sellable {@link VehicleTemplate}.
 */
public class WorkshopManager {

    private static final List<String> TAG_MODES = List.of(
            "SCAN_BOUNDS",
            "DRIVER_SEAT",
            "PASSENGER_SEAT",
            "FRONT_WHEEL",
            "REAR_WHEEL",
            "FRONT_DOOR",
            "HOOD_ENGINE",
            "TRUNK_BOOT",
            "HEADLIGHT"
    );

    public static class WorkshopSession {
        private Location pos1;
        private Location pos2;
        private float voxelScale = 0.25f;
        private VehicleCategory category = VehicleCategory.CAR;
        private final Map<String, BoneRole> taggedBlocks = new LinkedHashMap<>();
        private final List<DisplayCubeSpec> scannedCubes = new ArrayList<>();
        private final List<SeatSpec> scannedSeats = new ArrayList<>();
        private int selectedCubeIndex = 0;

        public Location getPos1() { return pos1; }
        public void setPos1(Location pos1) { this.pos1 = pos1; }
        public Location getPos2() { return pos2; }
        public void setPos2(Location pos2) { this.pos2 = pos2; }
        public float getVoxelScale() { return voxelScale; }
        public void setVoxelScale(float voxelScale) { this.voxelScale = Math.max(0.1f, Math.min(1.0f, voxelScale)); }
        public VehicleCategory getCategory() { return category; }
        public void setCategory(VehicleCategory category) { this.category = category; }
        public Map<String, BoneRole> getTaggedBlocks() { return taggedBlocks; }
        public List<DisplayCubeSpec> getScannedCubes() { return scannedCubes; }
        public List<SeatSpec> getScannedSeats() { return scannedSeats; }
        public int getSelectedCubeIndex() { return selectedCubeIndex; }
        public void setSelectedCubeIndex(int selectedCubeIndex) { this.selectedCubeIndex = selectedCubeIndex; }
    }

    private final Map<UUID, WorkshopSession> sessions = new ConcurrentHashMap<>();

    public WorkshopSession getOrCreateSession(UUID playerUuid) {
        return sessions.computeIfAbsent(playerUuid, k -> new WorkshopSession());
    }

    public String cycleNextTagMode(String currentMode) {
        int idx = TAG_MODES.indexOf(currentMode);
        if (idx < 0 || idx + 1 >= TAG_MODES.size()) {
            return TAG_MODES.getFirst();
        }
        return TAG_MODES.get(idx + 1);
    }

    public void tagBlock(UUID playerUuid, Location blockLoc, String tagMode) {
        WorkshopSession session = getOrCreateSession(playerUuid);
        try {
            BoneRole role = BoneRole.valueOf(tagMode);
            session.getTaggedBlocks().put(blockKey(blockLoc.getBlockX(), blockLoc.getBlockY(), blockLoc.getBlockZ()), role);
        } catch (IllegalArgumentException ignored) {
        }
    }

    /**
     * Scans the player's `[pos1 .. pos2]` bounding box, greedy-merges identical blocks along X/Z,
     * scales them down by {@code voxelScale}, and populates the session's {@link DisplayCubeSpec} list.
     */
    public int scanBoundingBox(UUID playerUuid) {
        WorkshopSession session = getOrCreateSession(playerUuid);
        if (session.getPos1() == null || session.getPos2() == null) {
            return -1;
        }
        World world = session.getPos1().getWorld();
        if (world == null || !world.equals(session.getPos2().getWorld())) {
            return -1;
        }

        int minX = Math.min(session.getPos1().getBlockX(), session.getPos2().getBlockX());
        int maxX = Math.max(session.getPos1().getBlockX(), session.getPos2().getBlockX());
        int minY = Math.min(session.getPos1().getBlockY(), session.getPos2().getBlockY());
        int maxY = Math.max(session.getPos1().getBlockY(), session.getPos2().getBlockY());
        int minZ = Math.min(session.getPos1().getBlockZ(), session.getPos2().getBlockZ());
        int maxZ = Math.max(session.getPos1().getBlockZ(), session.getPos2().getBlockZ());

        if ((maxX - minX) > 28 || (maxY - minY) > 28 || (maxZ - minZ) > 28) {
            return -2; // Exceeds max workshop scan dimension
        }

        float scale = session.getVoxelScale();
        float centerX = (minX + maxX + 1) * 0.5f;
        float centerZ = (minZ + maxZ + 1) * 0.5f;

        session.getScannedCubes().clear();
        session.getScannedSeats().clear();

        int cubeIdx = 0;
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
                int x = minX;
                while (x <= maxX) {
                    Block b = world.getBlockAt(x, y, z);
                    Material mat = b.getType();
                    if (mat.isAir()) {
                        x++;
                        continue;
                    }
                    BoneRole role = resolveBlockRole(session, x, y, z, minY, minZ, maxZ, mat);
                    if (role == BoneRole.DRIVER_SEAT || role == BoneRole.PASSENGER_SEAT) {
                        boolean isDriver = role == BoneRole.DRIVER_SEAT || session.getScannedSeats().isEmpty();
                        double sx = (x + 0.5 - centerX) * scale;
                        double sy = (y - minY) * scale;
                        double sz = (z + 0.5 - centerZ) * scale;
                        int sIdx = isDriver ? 0 : session.getScannedSeats().size();
                        session.getScannedSeats().add(new SeatSpec(
                                isDriver ? "p_driver" : "p_seat" + sIdx,
                                sIdx,
                                isDriver,
                                sx, sy, sz, 0f, "paintjob"
                        ));
                    }

                    // Greedy merge contiguous identical blocks with the same role along X
                    int runEnd = x;
                    while (runEnd + 1 <= maxX) {
                        Block nextB = world.getBlockAt(runEnd + 1, y, z);
                        BoneRole nextRole = resolveBlockRole(session, runEnd + 1, y, z, minY, minZ, maxZ, nextB.getType());
                        if (nextB.getType() == mat && nextRole == role) {
                            runEnd++;
                        } else {
                            break;
                        }
                    }

                    float fx1 = (x - centerX) * scale;
                    float fx2 = (runEnd + 1 - centerX) * scale;
                    float fy1 = (y - minY) * scale;
                    float fy2 = (y + 1 - minY) * scale;
                    float fz1 = (z - centerZ) * scale;
                    float fz2 = (z + 1 - centerZ) * scale;

                    String parentBone = switch (role) {
                        case FRONT_WHEEL -> "frontwheels";
                        case REAR_WHEEL -> "rearwheels";
                        case FRONT_DOOR, REAR_DOOR -> "frontdoor";
                        case HOOD_ENGINE -> "engine";
                        case TRUNK_BOOT -> "boot";
                        case HEADLIGHT, BRAKELIGHT, SIREN_LIGHT -> "light";
                        default -> "paintjob";
                    };
                    boolean dyeable = (role == BoneRole.PAINTABLE_BODY);
                    boolean emissive = (role == BoneRole.HEADLIGHT || role == BoneRole.BRAKELIGHT || role == BoneRole.SIREN_LIGHT);

                    session.getScannedCubes().add(new DisplayCubeSpec(
                            "ws_cube_" + cubeIdx,
                            mat.name().toLowerCase() + "_" + cubeIdx,
                            parentBone,
                            role,
                            mat,
                            null,
                            null,
                            0xFFFFFF,
                            new float[]{fx1, fy1, fz1},
                            new float[]{fx2, fy2, fz2},
                            new float[]{(fx1 + fx2) * 0.5f, (fy1 + fy2) * 0.5f, (fz1 + fz2) * 0.5f},
                            new float[]{0f, 0f, 0f},
                            dyeable,
                            emissive,
                            null
                    ));
                    cubeIdx++;
                    x = runEnd + 1;
                }
            }
        }

        if (session.getScannedSeats().isEmpty()) {
            session.getScannedSeats().add(new SeatSpec("p_driver", 0, true, 0.0, 0.35, 0.0, 0f, "paintjob"));
        }

        return session.getScannedCubes().size();
    }

    /**
     * Adjusts the currently selected cube's translation or rotation using the 3D Gizmo controls.
     */
    public boolean nudgeSelectedCube(UUID playerUuid, float dx, float dy, float dz, float drx, float dry, float drz) {
        WorkshopSession session = getOrCreateSession(playerUuid);
        List<DisplayCubeSpec> cubes = session.getScannedCubes();
        if (cubes.isEmpty()) return false;

        int idx = Math.max(0, Math.min(cubes.size() - 1, session.getSelectedCubeIndex()));
        DisplayCubeSpec old = cubes.get(idx);
        float[] newFrom = new float[]{old.from()[0] + dx, old.from()[1] + dy, old.from()[2] + dz};
        float[] newTo = new float[]{old.to()[0] + dx, old.to()[1] + dy, old.to()[2] + dz};
        float[] newPivot = new float[]{old.pivot()[0] + dx, old.pivot()[1] + dy, old.pivot()[2] + dz};
        float[] newRot = new float[]{
                old.rotationEulerDeg()[0] + drx,
                old.rotationEulerDeg()[1] + dry,
                old.rotationEulerDeg()[2] + drz
        };
        cubes.set(idx, new DisplayCubeSpec(
                old.id(), old.name(), old.parentBone(), old.role(), old.blockMaterial(),
                old.itemMaterial(), old.customModelData(), old.rgbTint(),
                newFrom, newTo, newPivot, newRot, old.dyeable(), old.emissive(), old.textContent()
        ));
        return true;
    }

    /**
     * Compiles the player's workshop session into a ready-to-drive {@link VehicleTemplate}.
     */
    public VehicleTemplate compileTemplate(UUID playerUuid, String templateId, String displayName, double price) {
        WorkshopSession session = getOrCreateSession(playerUuid);
        Map<String, List<DisplayCubeSpec>> byBone = new LinkedHashMap<>();
        for (DisplayCubeSpec c : session.getScannedCubes()) {
            byBone.computeIfAbsent(c.parentBone(), k -> new ArrayList<>()).add(c);
        }

        Map<String, BoneNode> bones = new LinkedHashMap<>();
        for (Map.Entry<String, List<DisplayCubeSpec>> entry : byBone.entrySet()) {
            String boneName = entry.getKey();
            BoneRole role = BoneRole.inferFromBoneName(boneName);
            bones.put(boneName, new BoneNode(boneName, null, role, new float[]{0f, 0.35f, 0f}, new float[]{0f, 0f, 0f}, List.of(), entry.getValue()));
        }

        return new VehicleTemplate(
                templateId,
                displayName,
                session.getCategory(),
                VehicleTemplate.SourceFormat.WORKSHOP_VOXEL_BLUEPRINT,
                VehicleStatSpec.defaultForCategory(session.getCategory()),
                bones,
                List.copyOf(session.getScannedCubes()),
                List.copyOf(session.getScannedSeats()),
                Map.of(),
                List.of(0xD32F2F, 0x1976D2, 0x388E3C, 0xFBC02D, 0x212121, 0xECEFF1),
                price,
                "cityvehicles.buy." + templateId.toLowerCase(),
                "cityvehicles.drive." + templateId.toLowerCase(),
                3,
                null,
                null
        );
    }

    private BoneRole resolveBlockRole(WorkshopSession session, int x, int y, int z, int minY, int minZ, int maxZ, Material mat) {
        BoneRole explicit = session.getTaggedBlocks().get(blockKey(x, y, z));
        if (explicit != null) return explicit;

        String name = mat.name();
        if (name.endsWith("_STAIRS") && session.getScannedSeats().isEmpty()) {
            return BoneRole.DRIVER_SEAT;
        }
        if (mat == Material.COAL_BLOCK || (mat == Material.BLACK_CONCRETE && y <= minY + 1)) {
            float midZ = (minZ + maxZ) * 0.5f;
            return z >= midZ ? BoneRole.FRONT_WHEEL : BoneRole.REAR_WHEEL;
        }
        if (name.contains("GLASS")) {
            return BoneRole.GLASS_WINDOW;
        }
        if (mat == Material.SEA_LANTERN || mat == Material.GLOWSTONE || mat == Material.OCHRE_FROGLIGHT) {
            return BoneRole.HEADLIGHT;
        }
        if (mat == Material.REDSTONE_BLOCK) {
            return BoneRole.BRAKELIGHT;
        }
        if (name.endsWith("_CONCRETE") || name.endsWith("_TERRACOTTA") || name.endsWith("_WOOL")) {
            return BoneRole.PAINTABLE_BODY;
        }
        return BoneRole.CHASSIS;
    }

    private static String blockKey(int x, int y, int z) {
        return x + ":" + y + ":" + z;
    }
}
