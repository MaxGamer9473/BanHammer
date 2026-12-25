package me.kixa.banhammer;

import io.papermc.paper.event.player.AsyncChatEvent;
import org.bukkit.Bukkit;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.net.InetSocketAddress;
import java.util.Locale;
import java.util.Set;

/**
 * Join tracking, ban enforcement at pre-login, and mute enforcement on chat and
 * on the Skript's blocked commands (/msg, /me, /whisper, /w, /tell).
 */
public final class BanHammerListener implements Listener {

    /** Commands muted players may not use, exactly like the Skript's blocklist. */
    private static final Set<String> BLOCKED_WHEN_MUTED = Set.of("msg", "me", "whisper", "w", "tell");

    private final BanHammerPlugin plugin;

    BanHammerListener(BanHammerPlugin plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ join tracking

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        String uuid = player.getUniqueId().toString().toLowerCase(Locale.ROOT);
        String ip = ipOf(player);
        if (ip != null) plugin.store().recordJoin(uuid, player.getName(), ip);
        // An ip mute recorded before this account ever joined applies to them too.
        if (plugin.service().activeMute(uuid, plugin.store().ipOf(uuid)) != null) {
            plugin.service().sendMuteNotice(player);
        }
        // Alert the joining player (and staff) when a punished alt shares this IP.
        List<Messages.AltStatus> punished = plugin.service().punishedAltStatusesForJoin(uuid, ip);
        if (!punished.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (Messages.AltStatus a : punished) names.add(a.name());
            Component comp = plugin.messages().toComponent(plugin.messages().listAlts(player.getName(), punished, "None"));
            player.sendMessage(comp);
            for (Player staff : Bukkit.getOnlinePlayers()) {
                if (staff.equals(player)) continue;
                if (staff.hasPermission("banhammer.alts")) staff.sendMessage(comp);
            }
        }
    }

    private static String ipOf(Player player) {
        InetSocketAddress remote = player.getAddress();
        if (remote == null || remote.getAddress() == null) return null;
        return remote.getAddress().getHostAddress().toLowerCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------ muting

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChatRecord(AsyncChatEvent event) {
        Player player = event.getPlayer();
        String msg = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                .serialize(event.message());
        if (msg != null && !msg.isBlank()) {
            plugin.addChatMessage(player.getName(), player.getName() + ": " + msg);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        String uuid = player.getUniqueId().toString().toLowerCase(Locale.ROOT);
        String ip = plugin.store().ipOf(uuid);
        if (plugin.service().activeMute(uuid, ip) == null) return;
        event.setCancelled(true);
        notifyMuted(player);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        String message = event.getMessage();
        if (message == null) return;
        String trimmed = message.trim();
        if (trimmed.startsWith("/")) trimmed = trimmed.substring(1);
        if (trimmed.isEmpty()) return;

        Player player = event.getPlayer();
        String name = player.getName();

        // Command spy: send every command to players with banhammer.commandspy
        String senderName = name.toLowerCase(Locale.ROOT);
        if (!plugin.isCommandSpy(senderName)) {
            for (Player spy : Bukkit.getOnlinePlayers()) {
                if (spy.hasPermission("banhammer.commandspy") && plugin.isCommandSpy(spy.getName())) {
                    spy.sendMessage(plugin.messages().toComponent(
                            plugin.messages().spyCommand(name, message)));
                }
            }
        }

        int space = trimmed.indexOf(' ');
        String command = (space < 0 ? trimmed : trimmed.substring(0, space)).toLowerCase(Locale.ROOT);
        // accept "minecraft:msg"-style prefixed commands too
        String stripped = command.replaceFirst("^[a-z0-9_.-]+:", "");

        // Frozen players cannot run commands — except /freeze so staff can unfreeze themselves or others.
        if (plugin.isFrozen(name) && !command.equalsIgnoreCase("freeze")) {
            event.setCancelled(true);
            Messages m = plugin.messages();
            player.sendMessage(plugin.messages().toComponent(
                    "<aqua>\n" + Messages.icon() + ' ' + m.banner() + "  <white>You are frozen. Do not leave or you may be punished." + Messages.end()));
            return;
        }

        if (!BLOCKED_WHEN_MUTED.contains(stripped)) return;

        String uuid = player.getUniqueId().toString().toLowerCase(Locale.ROOT);
        String ip = plugin.store().ipOf(uuid);
        if (plugin.service().activeMute(uuid, ip) == null) return;
        event.setCancelled(true);
        notifyMuted(player);
    }

    // ------------------------------------------------------------------ freeze enforcement

    @EventHandler(priority = EventPriority.LOWEST)
    public void onMove(PlayerMoveEvent event) {
        Player player = event.getPlayer();
        if (plugin.isFrozen(player.getName())) {
            event.setCancelled(true);
            Messages m = plugin.messages();
            player.sendMessage(plugin.messages().toComponent(
                    "<aqua>\n" + Messages.icon() + ' ' + m.banner() + "  <white>You are frozen. Do not leave or you may be punished." + Messages.end()));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        if (plugin.isFrozen(player.getName())) {
            event.setCancelled(true);
            Messages m = plugin.messages();
            player.sendMessage(plugin.messages().toComponent(
                    "<aqua>\n" + Messages.icon() + ' ' + m.banner() + "  <white>You are frozen. Do not leave or you may be punished." + Messages.end()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        if (plugin.isFrozen(player.getName())) {
            plugin.setFrozen(player.getName(), false);
            String name = player.getName();
            Messages m = plugin.messages();
            for (Player staff : Bukkit.getOnlinePlayers()) {
                if (staff.hasPermission("banhammer.freeze")) {
                    staff.sendMessage(plugin.messages().toComponent(
                            "<aqua>\n" + Messages.icon() + ' ' + m.banner() + "  <white>"
                                    + name + " left while frozen — may be punished." + Messages.end()));
                }
            }
        }
        // Delete mutedata file on leave
        plugin.clearMutedData(player.getName());
    }

    /** Chat/command events can fire off the main thread; the notice and sound are sent on it. */
    private void notifyMuted(Player player) {
        if (!plugin.isEnabled()) return;
        try {
            Bukkit.getScheduler().runTask(plugin, () -> plugin.service().sendMuteNotice(player));
        } catch (RuntimeException ignored) {
            // plugin disabling
        }
    }

    // ------------------------------------------------------------------ banned-join denial

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        if (event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) return;

        String uuid = event.getUniqueId().toString().toLowerCase(Locale.ROOT);
        String ip = event.getAddress() == null ? null : event.getAddress().getHostAddress().toLowerCase(Locale.ROOT);
        Store.Punishment ban = plugin.service().activeBan(uuid, ip);
        if (ban == null) return;

        boolean expires = ban.expiresAt > 0;
        String left = expires ? Util.humanize(Math.max(0, (ban.expiresAt - System.currentTimeMillis()) / 1000)) : null;
        Messages msg = plugin.messages();
        String screen = msg.screen("banned", ban.reason, ban.punisher, left, expires);
        event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, msg.toComponent(screen));
        plugin.getLogger().info("Denied login: " + event.getName() + " is banned (" + ban.reason + ")");
    }
}
