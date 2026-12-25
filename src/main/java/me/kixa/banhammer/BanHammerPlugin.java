package me.kixa.banhammer;

import me.kixa.banhammer.command.Commands;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * BanHammer for Paper 26.3 — punishment ladders (punishments.yml), warns, mutes,
 * alts, history and optional Discord logging (config.yml), ported from the original
 * BanHammer Skript.
 */
public final class BanHammerPlugin extends JavaPlugin {

    public record ReloadOutcome(boolean ok, String error, int types) {}

    private final ExecutorService ioExecutor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "BanHammer-IO");
        t.setDaemon(true);
        return t;
    });

    private volatile Config config = Config.defaults();
    private volatile Lang lang = Lang.load(null, "en");
    private volatile Messages messages = new Messages(config, lang);
    private volatile PunishmentRegistry registry = PunishmentRegistry.empty();
    private volatile DiscordService discord = DiscordService.DISABLED;
    private Store store;
    private PunishService service;
    private PunishmentGui punishmentGui;
    private BukkitTask expiryTask;
    /** Lowercase names of players currently frozen (no commands, movement, or item use). */
    private final Set<String> frozenPlayers = ConcurrentHashMap.newKeySet();
    /** Lowercase names of players currently toggled into command spy mode. */
    private final Set<String> commandSpyPlayers = ConcurrentHashMap.newKeySet();
    /** Last 10 chat messages per player (lowercase name), for mute punishment context. */
    private final Map<String, List<String>> chatHistory = new ConcurrentHashMap<>();

    @Override
    public void onEnable() {
        Path dir = getDataFolder().toPath();
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            getLogger().severe("Could not create data folder " + dir + ": " + oneLine(e));
        }

        // config.yml (bundled default is copied by Config.load when missing)
        try {
            config = Config.load(dir);
        } catch (Exception e) {
            config = Config.defaults();
            getLogger().severe("config.yml could not be loaded (" + oneLine(e)
                    + ") — using defaults. Fix the file and run /banhammer reload.");
        }
        lang = Lang.load(dir, config.locale);
        messages = new Messages(config, lang);

        // punishments.yml (bundled default is copied by PunishmentRegistry.load when missing)
        try {
            PunishmentRegistry.LoadResult loaded = PunishmentRegistry.load(dir);
            registry = loaded.registry();
            for (String warning : loaded.warnings()) getLogger().warning("punishments.yml: " + warning);
        } catch (Exception e) {
            getLogger().severe("punishments.yml could not be loaded (" + oneLine(e)
                    + ") — using the bundled default ladders until the file is fixed and reloaded.");
            try {
                registry = PunishmentRegistry.bundledDefault().registry();
            } catch (Exception fallbackFailed) {
                registry = PunishmentRegistry.empty();
                getLogger().severe("Bundled default punishments.yml is unreadable: " + oneLine(fallbackFailed));
            }
        }

        store = new Store(dir.resolve("data.json"), getLogger());
        store.setHistoryLimit(config.historyLimit);
        service = new PunishService(this);

        Commands.registerAll(this);
        punishmentGui = new PunishmentGui(this);
        getServer().getPluginManager().registerEvents(new BanHammerListener(this), this);
        getServer().getPluginManager().registerEvents(punishmentGui, this);

        discord = DiscordService.create(this, config, getLogger());
        startExpirySweep();

        new Updater(this).check();

        getLogger().info("Ban Hammer initiated: " + registry.size() + " punishment type(s) loaded; Discord "
                + (config.discordEnabled ? "enabled (mode " + config.discordMode + ")" : "disabled") + ".");
    }

    @Override
    public void onDisable() {
        if (expiryTask != null) {
            expiryTask.cancel();
            expiryTask = null;
        }
        DiscordService currentDiscord = discord;
        discord = DiscordService.DISABLED;
        if (currentDiscord != null) {
            try {
                currentDiscord.shutdown();
            } catch (Exception ignored) {
            }
        }
        ioExecutor.shutdownNow();
        if (store != null) {
            try {
                store.shutdown();
            } catch (Exception e) {
                getLogger().warning("Final save failed: " + oneLine(e));
            }
        }
    }

    /**
     * Re-reads config.yml and punishments.yml. Nothing is swapped unless both parse and
     * yield at least one valid ladder; on success it rebuilds formatting + Discord,
     * restarts the expiry sweep and broadcasts the reload when enabled.
     */
    public ReloadOutcome reloadAll() {
        Path dir = getDataFolder().toPath();

        Config newConfig;
        try {
            newConfig = Config.load(dir);
        } catch (Exception e) {
            String why = oneLine(e);
            getLogger().warning("Reload failed: " + why);
            return new ReloadOutcome(false, why, registry.size());
        }

        PunishmentRegistry.LoadResult loaded;
        try {
            loaded = PunishmentRegistry.load(dir);
        } catch (Exception e) {
            String why = oneLine(e);
            getLogger().warning("Reload failed: " + why);
            return new ReloadOutcome(false, why, registry.size());
        }

        for (String warning : loaded.warnings()) getLogger().warning("punishments.yml: " + warning);

        config = newConfig;
        lang = Lang.load(dir, newConfig.locale);
        messages = new Messages(newConfig, lang);
        registry = loaded.registry();
        store.setHistoryLimit(newConfig.historyLimit);

        // Discord settings live in config.yml, so a reload rebuilds the transport.
        DiscordService oldDiscord = discord;
        discord = DiscordService.DISABLED;
        if (oldDiscord != null) {
            try {
                oldDiscord.shutdown();
            } catch (Exception ignored) {
            }
        }
        discord = DiscordService.create(this, newConfig, getLogger());

        startExpirySweep();
        Commands.clearReportCooldowns();
        getLogger().info("Reloaded config.yml and punishments.yml — " + registry.size() + " punishment type(s) loaded.");

        if (newConfig.broadcastReloads) reloadBroadcast();
        return new ReloadOutcome(true, null, registry.size());
    }

    private void startExpirySweep() {
        if (expiryTask != null) {
            expiryTask.cancel();
            expiryTask = null;
        }
        int seconds = config.expiryCheckSeconds;
        if (seconds <= 0) return; // lazy expiry on read still applies
        long ticks = seconds * 20L;
        expiryTask = getServer().getScheduler().runTaskTimer(this, () -> {
            try {
                int removed = store.purgeExpired();
                if (removed > 0) getLogger().info("Expiry sweep removed " + removed + " expired punishment/warning record(s).");
            } catch (Exception e) {
                getLogger().warning("Expiry sweep failed: " + oneLine(e));
            }
        }, ticks, ticks);
    }

    private void reloadBroadcast() {
        Messages m = messages;
        String mini = m.broadcastReload();
        var component = m.toComponent(mini);
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.sendMessage(component);
            m.sound(p, "select");
        }
    }

    private static String oneLine(Throwable e) {
        String m = e.getMessage();
        return m == null || m.isBlank() ? e.getClass().getSimpleName() : m.replaceAll("\\s+", " ").trim();
    }

    // ------------------------------------------------------------------ accessors
    public Config config() {
        return config;
    }

    public Messages messages() {
        return messages;
    }

    public PunishmentRegistry registry() {
        return registry;
    }

    public Store store() {
        return store;
    }

    public PunishService service() {
        return service;
    }

    public DiscordService discord() {
        return discord;
    }

    public PunishmentGui punishmentGui() {
        return punishmentGui;
    }

    public ExecutorService ioExecutor() {
        return ioExecutor;
    }

    // ------------------------------------------------------------------ freeze / commandspy state
    public Set<String> frozenPlayers() {
        return frozenPlayers;
    }

    public boolean isFrozen(String name) {
        return frozenPlayers.contains(name == null ? "" : name.toLowerCase(Locale.ROOT));
    }

    public void setFrozen(String name, boolean frozen) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (frozen) frozenPlayers.add(n);
        else frozenPlayers.remove(n);
    }

    public Set<String> commandSpyPlayers() {
        return commandSpyPlayers;
    }

    public boolean isCommandSpy(String name) {
        return commandSpyPlayers.contains(name == null ? "" : name.toLowerCase(Locale.ROOT));
    }

    public void setCommandSpy(String name, boolean spy) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (spy) commandSpyPlayers.add(n);
        else commandSpyPlayers.remove(n);
    }

    // ------------------------------------------------------------------ chat history (for mute punishment context)

    /** Records a chat message for the player, keeping only the last 10. */
    public void addChatMessage(String name, String message) {
        if (name == null || name.isBlank() || message == null) return;
        String key = name.toLowerCase(Locale.ROOT);
        List<String> history = chatHistory.computeIfAbsent(key, k -> new ArrayList<>());
        synchronized (history) {
            history.add(message);
            while (history.size() > 10) history.remove(0);
        }
    }

    /** Returns the last up-to-10 messages for a player (empty list if none). */
    public List<String> getLastMessages(String name) {
        if (name == null) return List.of();
        List<String> history = chatHistory.get(name.toLowerCase(Locale.ROOT));
        if (history == null) return List.of();
        synchronized (history) {
            return new ArrayList<>(history);
        }
    }

    /** Writes the last 10 messages to mutedata/<player>.txt. */
    public void saveMutedData(String playerName, List<String> messages) {
        if (playerName == null || playerName.isBlank()) return;
        try {
            Path dir = getDataFolder().toPath().resolve("mutedata");
            Files.createDirectories(dir);
            Path file = dir.resolve(sanitizeFileName(playerName) + ".txt");
            StringBuilder sb = new StringBuilder();
            if (messages != null) {
                for (String m : messages) sb.append(m).append('\n');
            }
            Files.writeString(file, sb.toString());
        } catch (IOException e) {
            getLogger().warning("Could not save mutedata for " + playerName + ": " + oneLine(e));
        }
    }

    /** Deletes the mutedata file for a player (called on leave). */
    public void clearMutedData(String playerName) {
        if (playerName == null || playerName.isBlank()) return;
        try {
            Path file = getDataFolder().toPath().resolve("mutedata")
                    .resolve(sanitizeFileName(playerName) + ".txt");
            Files.deleteIfExists(file);
        } catch (IOException e) {
            getLogger().warning("Could not delete mutedata for " + playerName + ": " + oneLine(e));
        }
        // Also clear in-memory history
        chatHistory.remove(playerName.toLowerCase(Locale.ROOT));
    }

    private static String sanitizeFileName(String name) {
        return name.replaceAll("[^a-zA-Z0-9_\\-]", "_");
    }
}