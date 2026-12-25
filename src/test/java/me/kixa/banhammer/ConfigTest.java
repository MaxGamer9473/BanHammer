package me.kixa.banhammer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigTest {

    @Test
    void missingConfigIsCopiedFromBundledDefault(@TempDir Path dir) throws IOException {
        Path cfgDir = dir.resolve("BanHammer");
        Config c = Config.load(cfgDir);
        assertTrue(Files.exists(cfgDir.resolve("config.yml")));
        assertEquals("BAN HAMMER", c.header);
        assertEquals("Watchdog", c.fallbackPunisher);
        assertEquals("MHF_Question", c.fallbackPunisherHeadName);
        assertEquals("discord.gg/discordlink", c.discordLink);
        assertTrue(c.broadcastPunishments);
        assertTrue(c.broadcastReloads);
        assertTrue(c.playSounds);
        assertTrue(c.useShadow);
        assertEquals(30, c.expiryCheckSeconds);
        assertEquals(200, c.historyLimit);
        assertFalse(c.discordEnabled);
        assertEquals("bot", c.discordMode);
        assertEquals("YourDiscordBotToken!", c.botToken);
        assertEquals("IDofthepunishmentchannel!", c.punishChannel);
        assertTrue(c.proofThreads);
        assertEquals("BAN HAMMER", c.botActivity);
        assertFalse(c.botTokenValid());
        assertFalse(c.punishChannelValid());
        assertFalse(c.webhookUrlValid());
    }

    @Test
    void defaultsFactoryMatchesBundledDefaults() {
        Config c = Config.defaults();
        assertEquals("BAN HAMMER", c.header);
        assertEquals(30, c.expiryCheckSeconds);
        assertEquals(200, c.historyLimit);
        assertFalse(c.discordEnabled);
    }

    @Test
    void readsCustomValues(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("config.yml"), """
                header: "STAFF"
                fallback-punisher: "Console"
                fallback-punisher-head-name: "Steve"
                discord-link: "discord.gg/example"
                broadcast-punishments: false
                broadcast-reloads: false
                play-sounds: false
                use-shadow: true
                expiry-check-seconds: 45
                history-limit: 500
                discord:
                  enabled: true
                  mode: "webhook"
                  bot-token: "abcdefghijklmnopqrstuvwxyz123456"
                  punish-channel: "123456789012345678"
                  proof-threads: false
                  bot-activity: "Watching"
                  webhook-url: "https://discord.com/api/webhooks/123/abc"
                  webhook-username: "BH"
                  webhook-avatar-url: "https://example.invalid/a.png"
                """, StandardCharsets.UTF_8);
        Config c = Config.load(dir);
        assertEquals("STAFF", c.header);
        assertEquals("Console", c.fallbackPunisher);
        assertEquals("Steve", c.fallbackPunisherHeadName);
        assertEquals("discord.gg/example", c.discordLink);
        assertFalse(c.broadcastPunishments);
        assertFalse(c.broadcastReloads);
        assertFalse(c.playSounds);
        assertTrue(c.useShadow);
        assertEquals(45, c.expiryCheckSeconds);
        assertEquals(500, c.historyLimit);
        assertTrue(c.discordEnabled);
        assertEquals("webhook", c.discordMode);
        assertTrue(c.botTokenValid());
        assertTrue(c.punishChannelValid());
        assertFalse(c.proofThreads);
        assertEquals("Watching", c.botActivity);
        assertEquals("https://discord.com/api/webhooks/123/abc", c.webhookUrl);
        assertEquals("BH", c.webhookUsername);
        assertEquals("https://example.invalid/a.png", c.webhookAvatarUrl);
        assertTrue(c.webhookUrlValid());
    }

    @Test
    void clampsNumericSettings() {
        Config low = Config.fromMap(Map.of(
                "expiry-check-seconds", 2,
                "history-limit", 3));
        assertEquals(5, low.expiryCheckSeconds);
        assertEquals(10, low.historyLimit);

        Config high = Config.fromMap(Map.of(
                "expiry-check-seconds", 99_999,
                "history-limit", 99_999));
        assertEquals(3600, high.expiryCheckSeconds);
        assertEquals(5000, high.historyLimit);

        Config off = Config.fromMap(Map.of("expiry-check-seconds", 0));
        assertEquals(0, off.expiryCheckSeconds);
        Config negative = Config.fromMap(Map.of("expiry-check-seconds", -7));
        assertEquals(0, negative.expiryCheckSeconds);
        Config garbage = Config.fromMap(Map.of("expiry-check-seconds", "soon"));
        assertEquals(30, garbage.expiryCheckSeconds);
    }

    @Test
    void validatesDiscordSettings() {
        Config c = Config.fromMap(Map.of("discord", Map.of(
                "bot-token", "short",
                "punish-channel", "abc",
                "webhook-url", "https://discord.com/api/webhooks/YOUR_WEBHOOK_ID/YOUR_WEBHOOK_TOKEN")));
        assertFalse(c.botTokenValid());
        assertFalse(c.punishChannelValid());
        assertFalse(c.webhookUrlValid());

        Config webhook = Config.fromMap(Map.of("discord", Map.of(
                "webhook-url", "http://127.0.0.1:8799/hook")));
        assertTrue(webhook.webhookUrlValid());

        Config badScheme = Config.fromMap(Map.of("discord", Map.of(
                "webhook-url", "ftp://example.invalid/hook")));
        assertFalse(badScheme.webhookUrlValid());

        Config blankToken = Config.fromMap(Map.of("discord", Map.of(
                "bot-token", "                        ")));
        assertFalse(blankToken.botTokenValid());
    }

    @Test
    void brokenConfigThrows(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("config.yml"), "header: [unclosed", StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> Config.load(dir));

        Files.writeString(dir.resolve("config.yml"), "- a\n- b\n", StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> Config.load(dir));
    }

    @Test
    void emptyConfigYieldsDefaults(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("config.yml"), "", StandardCharsets.UTF_8);
        Config c = Config.load(dir);
        assertEquals("BAN HAMMER", c.header);
        assertEquals(30, c.expiryCheckSeconds);
    }
}
