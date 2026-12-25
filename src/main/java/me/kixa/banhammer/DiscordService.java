package me.kixa.banhammer;

import java.util.Locale;
import java.util.logging.Logger;

/**
 * Optional Discord log transport. Built fresh on every successful reload; the old
 * instance is shut down before the new one starts.
 */
public interface DiscordService {

    /** True when posts will actually reach Discord (channel resolved / webhook configured). */
    boolean active();

    /**
     * Posts one log line (Discord markdown). {@code threaded} asks bot mode to add
     * reactions and open a "Proof of Punishment" thread; webhook mode ignores it.
     * {@code verb} is the action word shown in the header (e.g. BAN, MUTE, WARN,
     * KICK, SMITE). Use "BANHAMMER" for generic command replies.
     */
    void post(String message, boolean threaded, String verb);

    /**
     * Replies to a specific Discord channel (used by *commands so the answer lands where
     * the command was typed). Webhook and disabled transports ignore it.
     */
    default void postTo(String channelId, String message) {}

    void shutdown();

    /** No-op transport used when Discord is disabled, misconfigured, or the chosen mode failed to start. */
    DiscordService DISABLED = new DiscordService() {
        @Override
        public boolean active() {
            return false;
        }

        @Override
        public void post(String message, boolean threaded, String verb) {
        }

        @Override
        public void shutdown() {
        }
    };

    /** Bot/webhook mode banner line, shared by both transports so logs look the same. */
    static String decorate(String verb, String message, boolean footer) {
        String v = verb == null || verb.isBlank() ? "BAN HAMMER" : verb.trim().toUpperCase(Locale.ROOT);
        String prefix = "## " + v + "\n\n";
        String suffix = footer ? "\n-# \u0299\u1d00\u0274\u029c\u1d00\u1d0d\u1d0d\u1d07\u0280 | `@maxgamer9473`" : "";
        String body = message == null ? "" : message;
        int room = 2000 - prefix.length() - suffix.length();
        if (room < 1) room = 1;
        if (body.length() > room) body = body.substring(0, Math.max(0, room - 3)) + "...";
        return prefix + body + suffix;
    }

    /** Builds the transport selected by config.yml (discord.enabled + discord.mode). */
    static DiscordService create(BanHammerPlugin plugin, Config cfg, Logger log) {
        if (!cfg.discordEnabled) return DISABLED;
        String mode = cfg.discordMode == null ? "bot" : cfg.discordMode.trim().toLowerCase(Locale.ROOT);
        switch (mode) {
            case "bot" -> {
                if (!cfg.botTokenValid() || !cfg.punishChannelValid()) {
                    log.warning("Discord bot disabled — fill in discord.bot-token and discord.punish-channel in config.yml");
                    return DISABLED;
                }
                return new DiscordBotService(plugin, cfg, log);
            }
            case "webhook" -> {
                if (!cfg.webhookUrlValid()) {
                    log.warning("Discord webhook disabled — fill in a valid discord.webhook-url in config.yml");
                    return DISABLED;
                }
                try {
                    return new DiscordWebhookService(cfg, log);
                } catch (IllegalArgumentException e) {
                    log.warning("Discord webhook disabled — invalid discord.webhook-url: " + e.getMessage());
                    return DISABLED;
                }
            }
            default -> {
                log.warning("Discord disabled — unknown discord.mode '" + cfg.discordMode + "' (use 'bot' or 'webhook')");
                return DISABLED;
            }
        }
    }
}
