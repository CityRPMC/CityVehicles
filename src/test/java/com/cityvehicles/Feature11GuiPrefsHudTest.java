package com.cityvehicles;

import com.cityvehicles.command.CityCommands;
import com.cityvehicles.gui.GuiManager;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleCategory;
import com.cityvehicles.model.VehicleSoundSpec;
import com.cityvehicles.model.VehicleStatSpec;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.model.VisualSpec;
import com.cityvehicles.physics.DriverHudFormatter;
import com.cityvehicles.prefs.PlayerPrefsManager;
import com.cityvehicles.prefs.PlayerPrefsManager.HudMode;
import com.cityvehicles.prefs.PlayerPrefsManager.PlayerPrefs;
import com.cityvehicles.prefs.PlayerPrefsManager.SpeedUnit;
import com.cityvehicles.render.VehicleRenderer;
import com.cityvehicles.storage.DatabaseManager;
import org.bukkit.command.Command;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for Feature 11 (F16): MPH-only prefs & SQLite migration, ActionBar HUD OFF/bar/max-2 badges,
 * slot→action table dispatch guarantees, Garage search & chat input parsing, and updated tab completions.
 */
class Feature11GuiPrefsHudTest {

    @Test
    void testMphOnlyPrefsMigrationAndNewToggles(@TempDir Path tempDir) throws Exception {
        Path dbFile = tempDir.resolve("f16_prefs.db");
        DatabaseManager db = new DatabaseManager(dbFile, Logger.getAnonymousLogger());
        // Simulate legacy 5-column table with a KMH row
        try (Connection conn = db.getConnection(); Statement st = conn.createStatement()) {
            st.execute("""
                CREATE TABLE cv_player_prefs (
                    player_uuid VARCHAR(36) PRIMARY KEY,
                    speed_unit VARCHAR(8) NOT NULL DEFAULT 'KMH',
                    hud_mode VARCHAR(12) NOT NULL DEFAULT 'FULL',
                    radio_muted INTEGER NOT NULL DEFAULT 0,
                    engine_muted INTEGER NOT NULL DEFAULT 0
                );
            """);
            st.execute("INSERT INTO cv_player_prefs VALUES ('00000000-0000-0000-0000-000000000001', 'KMH', 'OFF', 1, 0);");
        }
        db.initializeSchema();

        UUID legacyUid = UUID.fromString("00000000-0000-0000-0000-000000000001");
        PlayerPrefsManager mgr = new PlayerPrefsManager(db, Logger.getAnonymousLogger());
        mgr.load();
        PlayerPrefs legacy = mgr.get(legacyUid);
        assertEquals(SpeedUnit.MPH, legacy.speedUnit());
        assertEquals(HudMode.OFF, legacy.hudMode());
        assertTrue(legacy.radioMuted());
        assertTrue(legacy.showControlHints());
        assertTrue(legacy.lowFuelWarnings());

        // Cycle HUD mode FULL -> COMPACT -> MINIMAL -> OFF -> FULL
        UUID u = UUID.randomUUID();
        assertEquals(HudMode.COMPACT, mgr.cycleHudMode(u));
        assertEquals(HudMode.MINIMAL, mgr.cycleHudMode(u));
        assertEquals(HudMode.OFF, mgr.cycleHudMode(u));
        assertEquals(HudMode.FULL, mgr.cycleHudMode(u));

        // New toggles persist across SQLite restart
        mgr.setShowControlHints(u, false);
        mgr.setLowFuelWarnings(u, false);
        mgr.setHudMode(u, HudMode.OFF);
        assertEquals(SpeedUnit.MPH, SpeedUnit.fromString("KMH"));
        assertEquals("mph", PlayerPrefsManager.unitLabel(SpeedUnit.MPH));
        assertEquals("mi", PlayerPrefsManager.distanceUnitLabel(SpeedUnit.MPH));
        assertEquals("62 mph", PlayerPrefsManager.formatSpeed(100.0, SpeedUnit.MPH));
        db.shutdownAndFlush(List.of(), List.of());

        DatabaseManager db2 = new DatabaseManager(dbFile, Logger.getAnonymousLogger());
        PlayerPrefsManager reloaded = new PlayerPrefsManager(db2, Logger.getAnonymousLogger());
        reloaded.load();
        assertFalse(reloaded.isShowControlHints(u));
        assertFalse(reloaded.isLowFuelWarnings(u));
        assertEquals(HudMode.OFF, reloaded.get(u).hudMode());
        assertEquals(SpeedUnit.MPH, reloaded.get(u).speedUnit());
        db2.shutdownAndFlush(List.of(), List.of());
    }

    @Test
    void testHudOffVisualBarAndMaxTwoPrioritizedBadges() {
        assertEquals("", DriverHudFormatter.formatDriverHud(
                90, "D3", 80, 100, "<red>[CLAMPED]</red>", true, 60, 50.0,
                new PlayerPrefs(SpeedUnit.MPH, HudMode.OFF, false)));

        // Visual 5-segment gauge in FULL mode
        String bar80 = DriverHudFormatter.formatEnergySegment(80, false, false, true);
        assertTrue(bar80.contains("▮▮▮▮"));
        assertTrue(bar80.contains("▯"));
        assertTrue(bar80.contains("80%"));
        String evBar40 = DriverHudFormatter.formatEnergySegment(40, true, false, true);
        assertTrue(evBar40.contains("🔋"));
        assertTrue(evBar40.contains("▮▮"));
        assertEquals("<green>🚲 PEDAL</green>", DriverHudFormatter.formatEnergySegment(0, false, true, true));

        // Status badge cap strictly enforces max 2 in priority order
        String capped = DriverHudFormatter.capStatusBadges(
                List.of("<red>[CLAMPED]</red>", "<dark_red>[ENGINE DEAD]</dark_red>", "<gold>[DRIFT]</gold>", "<red>[BRAKE]</red>"),
                2);
        assertEquals("<red>[CLAMPED]</red> <dark_red>[ENGINE DEAD]</dark_red>", capped);

        // COMPACT and MINIMAL never emit more than 2 bracketed overlay badges (excluding gear [D3])
        String compact = DriverHudFormatter.formatDriverHud(
                100.0, "D3", 20, 100,
                "<red>[CLAMPED]</red> <gold>[DRIFT]</gold> <aqua>[RENTAL]</aqua>",
                true, 80.0, 50.0,
                new PlayerPrefs(SpeedUnit.MPH, HudMode.COMPACT, false));
        assertTrue(compact.contains("62 mph"));
        assertTrue(compact.contains("[CAMERA 31]"));
        assertTrue(compact.contains("[CLAMPED]"));
        assertFalse(compact.contains("[DRIFT]"));
        assertFalse(compact.contains("[RENTAL]"));
        assertFalse(compact.contains("[CRUISE"));

        String minimal = DriverHudFormatter.formatDriverHud(
                100.0, "D3", 20, 100,
                "<red>[CLAMPED]</red> <gold>[DRIFT]</gold> <aqua>[RENTAL]</aqua>",
                true, 80.0, null,
                new PlayerPrefs(SpeedUnit.MPH, HudMode.MINIMAL, false));
        assertTrue(minimal.contains("62 mph"));
        assertTrue(minimal.contains("[CLAMPED]"));
        assertTrue(minimal.contains("[DRIFT]"));
        assertFalse(minimal.contains("[RENTAL]"));
        assertFalse(minimal.contains("[CRUISE"));
    }

    @Test
    void testGarageSearchAndChatSearchInputParser() {
        UUID owner = UUID.randomUUID();
        OwnedVehicle v1 = new OwnedVehicle(UUID.randomUUID(), "cv_kitty_coupe", owner);
        v1.setCustomName("Pink Rocket");
        v1.setLicensePlate("KT-2026");

        OwnedVehicle v2 = new OwnedVehicle(UUID.randomUUID(), "cv_cybertruck", owner);
        v2.setCustomName("Work Hauler");
        v2.setLicensePlate("CYB-9001");

        VehicleTemplate t1 = template("cv_kitty_coupe", "Hello Kitty Coupe");
        VehicleTemplate t2 = template("cv_cybertruck", "Tesla Cybertruck");
        Map<String, VehicleTemplate> map = Map.of(t1.id(), t1, t2.id(), t2);

        List<OwnedVehicle> all = List.of(v1, v2);
        assertEquals(List.of(v1), GuiManager.filterAndSortGarageVehicles(all, "ALL", "NAME", Set.of(), map::get, "pink"));
        assertEquals(List.of(v2), GuiManager.filterAndSortGarageVehicles(all, "ALL", "NAME", Set.of(), map::get, "cyb-90"));
        assertEquals(List.of(v1), GuiManager.filterAndSortGarageVehicles(all, "ALL", "NAME", Set.of(), map::get, "hello kitty"));
        assertEquals(2, GuiManager.filterAndSortGarageVehicles(all, "ALL", "NAME", Set.of(), map::get, "").size());

        // Chat search input parsing
        assertEquals(new GuiManager.SearchInputResult(true, "old"), GuiManager.applySearchInput("cancel", "old"));
        assertEquals(new GuiManager.SearchInputResult(true, "old"), GuiManager.applySearchInput("  ABORT ", "old"));
        assertEquals(new GuiManager.SearchInputResult(false, ""), GuiManager.applySearchInput("clear", "old"));
        assertEquals(new GuiManager.SearchInputResult(false, ""), GuiManager.applySearchInput("   ", "old"));
        assertEquals(new GuiManager.SearchInputResult(false, "cyber"), GuiManager.applySearchInput("  cyber  ", "old"));
    }

    @Test
    void testMenuHolderSlotActionsTableBlocksUnboundFillerSlots() {
        AtomicInteger hits = new AtomicInteger();
        Map<Integer, BiConsumer<Player, ClickType>> actions = new HashMap<>();
        actions.put(11, (p, click) -> hits.incrementAndGet());

        GuiManager.CityMenuHolder holder = new GuiManager.CityMenuHolder(
                GuiManager.MenuType.PREFS, null, null, null, 0, List.of(), List.of(), actions);
        assertNotNull(holder.slotActions().get(11));
        assertNull(holder.slotActions().get(10), "Filler slot 10 must never have a bound action");
        assertNull(holder.slotActions().get(16), "Filler slot 16 must never have a bound action");

        holder.slotActions().get(11).accept(null, ClickType.LEFT);
        assertEquals(1, hits.get());
        assertThrows(UnsupportedOperationException.class, () -> holder.slotActions().put(10, (p, c) -> {}));
    }

    @Test
    void testPrefsAndCruiseTabCompletionsMph(@TempDir Path tempDir) throws Exception {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("f16_tab.db"), Logger.getAnonymousLogger());
        db.initializeSchema();
        var vm = new com.cityvehicles.manager.VehicleManager(db, new VehicleRenderer(1, 1, 64, Logger.getAnonymousLogger()));
        CityCommands cmds = new CityCommands(null, vm, db, null, null, null, null, tempDir);
        Player player = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> {
                    if ("hasPermission".equals(method.getName())) return true;
                    if ("getUniqueId".equals(method.getName())) return UUID.randomUUID();
                    return defaultValue(method.getReturnType());
                });
        Command vCmd = new Command("cv") {
            @Override
            public boolean execute(org.bukkit.command.CommandSender sender, String commandLabel, String[] args) {
                return true;
            }
        };

        assertEquals(List.of("off", "20", "30", "45", "60", "75"),
                cmds.onTabComplete(player, vCmd, "v", new String[]{"cruise", ""}));
        assertEquals(List.of("hud", "radio", "engine", "hints", "lowfuel", "lowfps"),
                cmds.onTabComplete(player, vCmd, "v", new String[]{"prefs", ""}));
        assertEquals(List.of("full", "compact", "minimal", "off"),
                cmds.onTabComplete(player, vCmd, "v", new String[]{"prefs", "hud", ""}));
        assertEquals(List.of("on", "off"),
                cmds.onTabComplete(player, vCmd, "v", new String[]{"prefs", "hints", ""}));
        assertEquals(List.of("on", "off"),
                cmds.onTabComplete(player, vCmd, "v", new String[]{"prefs", "lowfuel", ""}));
        assertEquals(List.of("on", "off"),
                cmds.onTabComplete(player, vCmd, "v", new String[]{"prefs", "lowfps", ""}));
        db.shutdownAndFlush(List.of(), List.of());
    }

    private static VehicleTemplate template(String id, String displayName) {
        return new VehicleTemplate(
                id, displayName, VehicleCategory.CAR,
                VehicleStatSpec.defaultForCategory(VehicleCategory.CAR),
                List.of(), List.of(), 25_000.0, true, 0, org.bukkit.Material.MINECART,
                null, null, new VisualSpec.ItemParts(List.of())
        );
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == double.class) return 0.0;
        return null;
    }
}
