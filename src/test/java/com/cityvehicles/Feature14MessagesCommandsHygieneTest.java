package com.cityvehicles;

import com.cityvehicles.command.CityCommands;
import com.cityvehicles.command.CitySubcommandRegistry;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.render.VehicleRenderer;
import com.cityvehicles.storage.DatabaseManager;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.Command;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for Feature 14 (F17): CityRP-branded {@code messages.yml} & hex palette,
 * unified {@link CitySubcommandRegistry} + permission-filtered tab completion & paginated
 * {@code /v help}, and stale {@code config.yml} / {@code plugin.yml} cleanup.
 */
class Feature14MessagesCommandsHygieneTest {

    @Test
    void testMessagesYmlCityRpPalettePrefixAndValidMiniMessage() throws Exception {
        Path msgPath = Path.of("src/main/resources/messages.yml");
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(msgPath.toFile());
        String prefix = cfg.getString("prefix", "");
        assertTrue(prefix.contains("CityVehicles"), "Prefix must include CityVehicles");
        assertTrue(prefix.contains("#ffaa00"), "Prefix must use CityRP #ffaa00 brand hex");

        String raw = Files.readString(msgPath);
        assertTrue(raw.contains("#ccffcc"), "Must use CityRP success hex #ccffcc");
        assertTrue(raw.contains("#ffcccc"), "Must use CityRP error hex #ffcccc");
        assertTrue(raw.contains("#ccccff"), "Must use CityRP value hex #ccccff");

        ConfigurationSection msgs = cfg.getConfigurationSection("messages");
        assertNotNull(msgs);
        for (String required : List.of(
                "no-permission", "player-only", "vault-unavailable", "insufficient-funds",
                "vehicle-spawned", "vehicle-stored", "hint-car", "hint-bike",
                "paint-applied", "paint-reset", "help-header", "help-entry", "help-footer"
        )) {
            assertTrue(msgs.contains(required), "Missing required message key: " + required);
        }

        // Every single message entry must parse cleanly in MiniMessage
        MiniMessage mm = MiniMessage.miniMessage();
        for (String key : msgs.getKeys(false)) {
            String value = msgs.getString(key, "");
            assertDoesNotThrow(() -> mm.deserialize(value), "Invalid MiniMessage syntax in key: " + key + " -> " + value);
        }

        // parseRawNoPrefix must NOT prepend prefix
        MessageService ms = new MessageService(cfg, Logger.getAnonymousLogger());
        String plainNoPrefix = PlainTextComponentSerializer.plainText().serialize(ms.parseRawNoPrefix("<#ffaa00>Header"));
        assertEquals("Header", plainNoPrefix);
    }

    @Test
    void testUnifiedSubcommandRegistryHelpPaginationAndPermissionFiltering(@TempDir Path tmpDir) throws Exception {
        DatabaseManager db = new DatabaseManager(tmpDir.resolve("f17_cmds.db"), Logger.getAnonymousLogger());
        db.initializeSchema();
        var vm = new com.cityvehicles.manager.VehicleManager(db, new VehicleRenderer(1, 1, 64, Logger.getAnonymousLogger()));
        CityCommands cmds = new CityCommands(null, vm, db, null, null, null, null, tmpDir);
        Command vCmd = new Command("cv") {
            @Override
            public boolean execute(org.bukkit.command.CommandSender sender, String label, String[] args) {
                return true;
            }
        };

        // Regular citizen sees player commands, NOT admin/artist/tow/police/mechanic commands
        Player citizen = mockPlayer(Map.of(
                CityPermissions.USE, true,
                CityPermissions.TRANSFER, true,
                CityPermissions.SHOWROOM, true,
                CityPermissions.BAY, true
        ));
        List<String> citizenTabs = cmds.onTabComplete(citizen, vCmd, "v", new String[]{""});
        assertTrue(citizenTabs.containsAll(List.of("help", "garage", "shop", "transfer", "forsale", "bay")));
        assertFalse(citizenTabs.contains("fuel"));
        assertFalse(citizenTabs.contains("paint"));
        assertFalse(citizenTabs.contains("clamp"));
        assertFalse(citizenTabs.contains("impound"));
        assertFalse(citizenTabs.contains("hitch"));
        assertFalse(citizenTabs.contains("mechanic"));

        // Admin sees everything
        Player admin = mockPlayer(Map.of(CityPermissions.ADMIN, true));
        List<String> adminTabs = cmds.onTabComplete(admin, vCmd, "v", new String[]{""});
        assertTrue(adminTabs.containsAll(List.of("help", "fuel", "paint", "clamp", "impound", "hitch", "mechanic")));

        // Alias resolution is consistent
        assertEquals("fx", CitySubcommandRegistry.canonicalName("wrap"));
        assertEquals("prefs", CitySubcommandRegistry.canonicalName("settings"));
        assertEquals("temptransfer", CitySubcommandRegistry.canonicalName("lend"));

        // CityRP help pagination matches CityCorp/CityRealty style
        List<String> page1 = CitySubcommandRegistry.buildHelpLines(citizen, "v", 1);
        assertTrue(page1.getFirst().contains("CityVehicles Help"));
        assertTrue(page1.getFirst().contains("#ffaa00"));
        assertTrue(page1.getLast().contains("Page 1/"));
        assertTrue(page1.getLast().contains("/v help 2"));
        assertEquals(CitySubcommandRegistry.HELP_PAGE_SIZE + 2, page1.size());
        db.shutdownAndFlush(List.of(), List.of());
    }

    @Test
    void testConfigAndPluginYmlStaleCleanup() throws Exception {
        String configRaw = Files.readString(Path.of("src/main/resources/config.yml"));
        assertTrue(configRaw.contains("69 Blockbench studio fleet vehicles"));
        assertFalse(configRaw.contains("62 Arkham"));
        assertFalse(configRaw.contains("jerrycan-diesel-price"));
        assertFalse(configRaw.contains("jerrycan-jet-price"));

        YamlConfiguration pl = YamlConfiguration.loadConfiguration(Path.of("src/main/resources/plugin.yml").toFile());
        String usage = pl.getString("commands.cv.usage", "");
        assertTrue(usage.contains("help"));
        assertTrue(usage.contains("rims"));
        assertTrue(usage.contains("underglow"));
        assertFalse(usage.contains("|camera|"));
    }

    private static Player mockPlayer(Map<String, Boolean> perms) {
        UUID id = UUID.randomUUID();
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "isPermissionSet" -> perms.containsKey((String) args[0]);
                    case "hasPermission" -> Boolean.TRUE.equals(perms.get((String) args[0]));
                    default -> {
                        Class<?> rt = method.getReturnType();
                        if (rt == boolean.class) yield false;
                        if (rt == int.class) yield 0;
                        if (rt == long.class) yield 0L;
                        if (rt == double.class) yield 0.0;
                        yield null;
                    }
                });
    }
}
