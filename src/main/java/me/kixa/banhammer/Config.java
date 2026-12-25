package me.kixa.banhammer;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

/** Immutable snapshot of config.yml. A reload builds a fresh instance. */
public final class Config {

    public final String header;
    public final String fallbackPunisher;
    public final String fallbackPunisherHeadName;
    public final String discordLink;
    public final boolean broadcastPunishments;
    public final boolean broadcastReloads;
    public final boolean playSounds;
    public final boolean useShadow;
    public final int expiryCheckSeconds;
    public final int historyLimit;

    public final boolean discordEnabled;
    public final String discordMode;
    public final String botToken;
    public final String punishChannel;
    public final boolean proofThreads;
    public final String botActivity;
    public final String webhookUrl;
    public final String webhookUsername;
    public final String webhookAvatarUrl;
    /** Discord role name or ID required for *commands; blank means anyone may use them. */
    public final String discordRoleRequired;
    /** Discord channel ID that /report logs are posted to; blank disables channel logging. */
    public final String reportChannel;
    /** Locale for language files (lang/<locale>.yml). Default "en". */
    public final String locale;
    /** Whether the plugin auto-checks GitHub releases for updates on startup. */
    public final boolean autoUpdate;

    private Config(Map<String, Object> yml) {
        Map<String, Object> discord = asMap(yml.get("discord"));

        this.header = str(yml.get("header"), "BAN HAMMER");
        this.fallbackPunisher = str(yml.get("fallback-punisher"), "Watchdog");
        this.fallbackPunisherHeadName = str(yml.get("fallback-punisher-head-name"), "MHF_Question");
        this.discordLink = str(yml.get("discord-link"), "discord.gg/discordlink");
        this.broadcastPunishments = bool(yml.get("broadcast-punishments"), true);
        this.broadcastReloads = bool(yml.get("broadcast-reloads"), true);
        this.playSounds = bool(yml.get("play-sounds"), true);
        this.useShadow = bool(yml.get("use-shadow"), true);

        int exp = integer(yml.get("expiry-check-seconds"), 30);
        this.expiryCheckSeconds = exp <= 0 ? 0 : Math.max(5, Math.min(exp, 3600));
        this.historyLimit = Math.max(10, Math.min(integer(yml.get("history-limit"), 200), 5000));

        this.discordEnabled = bool(discord.get("enabled"), false);
        this.discordMode = str(discord.get("mode"), "bot");
        this.botToken = str(discord.get("bot-token"), "YourDiscordBotToken!");
        this.punishChannel = str(discord.get("punish-channel"), "IDofthepunishmentchannel!");
        this.proofThreads = bool(discord.get("proof-threads"), true);
        this.botActivity = str(discord.get("bot-activity"), "BAN HAMMER");
        this.webhookUrl = str(discord.get("webhook-url"), "");
        this.webhookUsername = str(discord.get("webhook-username"), "Ban Hammer");
        this.webhookAvatarUrl = str(discord.get("webhook-avatar-url"), "");

        // Accept the requested "rolerequired" spelling as well as the hyphenated forms, at top level or under discord.
        String role = firstNonBlank(
                yml.get("rolerequired"), yml.get("role-required"),
                discord.get("rolerequired"), discord.get("role-required"));
        this.discordRoleRequired = role;

        this.reportChannel = str(yml.get("report-channel"), "");
        this.autoUpdate = bool(yml.get("auto-update"), true);
        this.locale = str(yml.get("locale"), "en");
    }

    private static String firstNonBlank(Object... values) {
        for (Object v : values) {
            if (v == null) continue;
            String s = String.valueOf(v).trim();
            if (!s.isEmpty() && !s.equalsIgnoreCase("none")) return s;
        }
        return "";
    }

    public static Config defaults() {
        return new Config(Map.of());
    }

    public static Config fromMap(Map<String, Object> yml) {
        return new Config(yml == null ? Map.of() : yml);
    }

    /** Loads config.yml from {@code dir}, copying the bundled default out of the jar if missing. */
    public static Config load(Path dir) throws IOException {
        Files.createDirectories(dir);
        Path file = dir.resolve("config.yml");
        if (Files.notExists(file)) {
            try (InputStream in = Config.class.getResourceAsStream("/config.yml")) {
                if (in != null) Files.copy(in, file);
            }
        }
        Object loaded;
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            LoaderOptions opts = new LoaderOptions();
            opts.setAllowDuplicateKeys(false);
            loaded = new Yaml(new SafeConstructor(opts)).load(r);
        } catch (YAMLException e) {
            throw new IOException("config.yml is not valid YAML: " + e.getMessage(), e);
        }
        if (loaded == null) return new Config(Map.of());
        if (!(loaded instanceof Map<?, ?> m)) throw new IOException("config.yml: top level must be a map");
        return new Config(cast(m));
    }

    public boolean botTokenValid() {
        return botToken != null && !botToken.isBlank()
                && !botToken.equalsIgnoreCase("YourDiscordBotToken!")
                && botToken.length() >= 20;
    }

    public boolean punishChannelValid() {
        return punishChannel != null && punishChannel.matches("\\d{5,25}");
    }

    public boolean webhookUrlValid() {
        String u = webhookUrl;
        return u != null && (u.startsWith("https://") || u.startsWith("http://"))
                && !u.contains("YOUR_WEBHOOK");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> m ? cast(m) : Map.of();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> m) {
        return (Map<String, Object>) m;
    }

    private static String str(Object o, String def) {
        return o == null ? def : String.valueOf(o);
    }

    private static boolean bool(Object o, boolean def) {
        return o == null ? def : o instanceof Boolean b ? b : Boolean.parseBoolean(String.valueOf(o));
    }

    private static int integer(Object o, int def) {
        if (o instanceof Number n) return n.intValue();
        if (o == null) return def;
        try {
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    @Override
    public String toString() {
        return "Config{mode=" + discordMode.toLowerCase(Locale.ROOT) + ", discordEnabled=" + discordEnabled + "}";
    }
}
