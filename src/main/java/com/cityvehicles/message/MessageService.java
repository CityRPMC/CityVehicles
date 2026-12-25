package com.cityvehicles.message;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Configurable MiniMessage + legacy fallback message helper (inspired by CityReferrals),
 * plus pure helpers for clickable Adventure chat action buttons.
 */
public class MessageService {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

    private final Plugin plugin;
    private final Path messagesFile;
    private final Logger logger;
    private volatile FileConfiguration config;

    public MessageService(Plugin plugin) {
        this.plugin = plugin;
        this.messagesFile = plugin.getDataFolder().toPath().resolve("messages.yml");
        this.logger = plugin.getLogger();
        reload();
    }

    /** In-memory constructor for unit tests. */
    public MessageService(FileConfiguration config, Logger logger) {
        this.plugin = null;
        this.messagesFile = null;
        this.logger = logger;
        this.config = config != null ? config : new YamlConfiguration();
    }

    public void reload() {
        if (plugin == null || messagesFile == null) {
            return;
        }
        try {
            if (!Files.exists(messagesFile)) {
                Files.createDirectories(messagesFile.getParent());
                if (plugin.getResource("messages.yml") != null) {
                    plugin.saveResource("messages.yml", false);
                } else {
                    Files.writeString(messagesFile, "prefix: \"\"\nenable-minimessage: true\n", StandardCharsets.UTF_8);
                }
            }
            YamlConfiguration loaded = YamlConfiguration.loadConfiguration(messagesFile.toFile());
            try (InputStream defStream = plugin.getResource("messages.yml")) {
                if (defStream != null) {
                    YamlConfiguration defaults = YamlConfiguration.loadConfiguration(
                            new InputStreamReader(defStream, StandardCharsets.UTF_8));
                    loaded.setDefaults(defaults);
                    loaded.options().copyDefaults(true);
                }
            }
            this.config = loaded;
        } catch (Exception e) {
            if (logger != null) {
                logger.warning("Failed to load messages.yml: " + e.getMessage());
            }
            if (this.config == null) {
                this.config = new YamlConfiguration();
            }
        }
    }

    public String getPrefix() {
        FileConfiguration cfg = this.config;
        return cfg != null ? cfg.getString("prefix", "") : "";
    }

    public void send(CommandSender sender, String key) {
        send(sender, key, Map.of());
    }

    public void send(CommandSender sender, String key, Map<String, ?> placeholders) {
        if (sender == null) return;
        sender.sendMessage(render(key, placeholders));
    }

    public Component render(String key, Map<String, ?> placeholders) {
        FileConfiguration cfg = this.config;
        String template = cfg != null ? cfg.getString("messages." + key, key) : key;
        if (template == null) {
            template = key;
        }
        if (placeholders != null && !placeholders.isEmpty()) {
            for (Map.Entry<String, ?> entry : placeholders.entrySet()) {
                template = template.replace("%" + entry.getKey() + "%", String.valueOf(entry.getValue()));
            }
        }
        return parseRaw(template);
    }

    public Component parseRaw(String raw) {
        String prefix = getPrefix();
        String full = (prefix == null || prefix.isEmpty() ? "" : prefix) + (raw == null ? "" : raw);
        return parseMiniOrLegacy(full);
    }

    /** Parses MiniMessage or legacy formatting without prepending the chat prefix (for multi-line help/headers). */
    public Component parseRawNoPrefix(String raw) {
        return parseMiniOrLegacy(raw == null ? "" : raw);
    }

    private Component parseMiniOrLegacy(String full) {
        FileConfiguration cfg = this.config;
        boolean useMini = cfg == null || cfg.getBoolean("enable-minimessage", true);
        if (useMini) {
            try {
                return MM.deserialize(full);
            } catch (RuntimeException malformed) {
                if (logger != null) {
                    logger.warning("Invalid MiniMessage text in messages.yml; falling back to legacy formatting.");
                }
            }
        }
        return LEGACY.deserialize(full);
    }

    public boolean hasKey(String key) {
        FileConfiguration cfg = this.config;
        return cfg != null && cfg.contains("messages." + key);
    }

    /** Renders a messages.yml key if present and wired, otherwise renders {@code fallbackMini} with placeholder substitution. */
    public static Component renderOrFallback(MessageService ms, String key, Map<String, ?> placeholders, String fallbackMini) {
        if (ms != null && ms.hasKey(key)) {
            return ms.render(key, placeholders);
        }
        String text = fallbackMini != null ? fallbackMini : key;
        if (placeholders != null && !placeholders.isEmpty()) {
            for (Map.Entry<String, ?> entry : placeholders.entrySet()) {
                text = text.replace("%" + entry.getKey() + "%", String.valueOf(entry.getValue()));
            }
        }
        return ms != null ? ms.parseRaw(text) : MM.deserialize(text);
    }

    /** Null-safe sender wrapper around {@link #renderOrFallback(MessageService, String, Map, String)}. */
    public static void sendOrFallback(MessageService ms, CommandSender sender, String key, Map<String, ?> placeholders, String fallbackMini) {
        if (sender == null) return;
        sender.sendMessage(renderOrFallback(ms, key, placeholders, fallbackMini));
    }

    /** Formats a clickable MiniMessage button that executes a command on click and shows a hover tooltip. */
    /** Escapes MiniMessage tags in untrusted player text so names/plates/reasons cannot inject formatting. */
    public static String escape(String raw) {
        return raw == null ? "" : MM.escapeTags(raw);
    }

    public static String clickableButton(String labelMini, String runCommand, String hoverMini) {
        String safeLabel = labelMini != null ? labelMini : "[Click]";
        String safeCmd = escapeMiniSingleQuoted(runCommand != null ? runCommand : "");
        String safeHover = escapeMiniSingleQuoted(hoverMini != null ? hoverMini : "");
        return "<click:run_command:'" + safeCmd + "'><hover:show_text:'" + safeHover + "'>" + safeLabel + "</hover></click>";
    }

    /** Formats paired clickable Accept and Decline MiniMessage buttons. */
    public static String acceptDeclineButtons(String acceptCmd, String declineCmd, String acceptHover, String declineHover) {
        return clickableButton("<green><bold>[✔ Accept]</bold></green>", acceptCmd, acceptHover)
                + " "
                + clickableButton("<red><bold>[✖ Decline]</bold></red>", declineCmd, declineHover);
    }

    private static String escapeMiniSingleQuoted(String raw) {
        return raw.replace("\\", "\\\\").replace("'", "\\'");
    }
}
