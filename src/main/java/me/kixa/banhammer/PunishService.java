package me.kixa.banhammer;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Punishing, unpunishing, warns, alts, history and staff history — the Skript's
 * punishPlayer() and commands, plus direct custom punishments, ported to Paper.
 * Methods that touch live players run on the main thread; {@link #resolveAsync}
 * always calls back on the main thread.
 */
public final class PunishService {

    /** Canonical player identity: dashed lowercase uuid + last known display name. */
    public record Resolved(String uuid, String name) {}

    public enum UnwarnStatus { REMOVED, NO_WARNINGS, INVALID_SELECTOR }

    public record UnwarnResult(UnwarnStatus status, int removed, int available) {}

    private static final int MAX_REASON = 200;
    private static final String DEFAULT_REASON = "No reason specified";

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private final BanHammerPlugin plugin;

    PunishService(BanHammerPlugin plugin) {
        this.plugin = plugin;
    }

    private Store store() {
        return plugin.store();
    }

    private Messages msg() {
        return plugin.messages();
    }

    private DiscordService discord() {
        return plugin.discord();
    }

    // ------------------------------------------------------------------ resolution

    /**
     * Resolves a player name without blocking the caller: online players, then names
     * already in data.json, then Bukkit's profile cache, then the Mojang API on the
     * plugin's daemon IO pool. The callback runs on the main thread with null if unknown.
     */
    public void resolveAsync(String rawName, Consumer<Resolved> callback) {
        String input = rawName == null ? "" : rawName.trim();
        if (input.isEmpty()) {
            main(() -> callback.accept(null));
            return;
        }
        Resolved local = resolveLocal(input);
        if (local != null) {
            main(() -> callback.accept(local));
            return;
        }
        if (!Util.isValidUsername(input)) {
            main(() -> callback.accept(null));
            return;
        }
        try {
            plugin.ioExecutor().execute(() -> {
                Resolved fetched = lookupMojang(input);
                main(() -> {
                    if (fetched != null) store().rememberName(fetched.uuid(), fetched.name());
                    callback.accept(fetched);
                });
            });
        } catch (RuntimeException rejected) {
            main(() -> callback.accept(null));
        }
    }

    /** Online player, stored data.json name, or Bukkit's cached profile — never does network I/O. */
    private Resolved resolveLocal(String input) {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getName().equalsIgnoreCase(input)) {
                return new Resolved(p.getUniqueId().toString().toLowerCase(Locale.ROOT), p.getName());
            }
        }
        String stored = store().findByName(input);
        if (stored != null) {
            String n = store().nameOf(stored);
            return new Resolved(stored, n != null ? n : input);
        }
        if (Util.isValidUsername(input)) {
            try {
                OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(input);
                if (cached != null) {
                    String n = cached.getName();
                    return new Resolved(cached.getUniqueId().toString().toLowerCase(Locale.ROOT),
                            n != null && !n.isBlank() ? n : input);
                }
            } catch (RuntimeException ignored) {
                // fall through to the network lookup
            }
        }
        return null;
    }

    /** Blocking Mojang lookup; call only from the IO pool. Returns null on any failure. */
    private static Resolved lookupMojang(String name) {
        try {
            String encoded = URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
            HttpRequest req = HttpRequest.newBuilder(
                            URI.create("https://api.mojang.com/users/profiles/minecraft/" + encoded))
                    .timeout(java.time.Duration.ofSeconds(6))
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) return null;
            JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
            String rawId = json.get("id").getAsString().replace("-", "");
            if (rawId.length() != 32) return null;
            String uuid = (rawId.substring(0, 8) + "-" + rawId.substring(8, 12) + "-" + rawId.substring(12, 16)
                    + "-" + rawId.substring(16, 20) + "-" + rawId.substring(20)).toLowerCase(Locale.ROOT);
            String resolvedName = json.has("name") ? json.get("name").getAsString() : name;
            return new Resolved(uuid, resolvedName);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Runs on the main thread now when already there, otherwise schedules onto it. */
    private void main(Runnable r) {
        if (Bukkit.getServer() == null) return;
        if (Bukkit.getServer().isPrimaryThread()) {
            r.run();
            return;
        }
        if (!plugin.isEnabled()) return;
        try {
            Bukkit.getScheduler().runTask(plugin, r);
        } catch (RuntimeException ignored) {
            // plugin is disabling; drop the callback
        }
    }

    /** The credited punisher: the online staff member, otherwise the configured fallback (like the Skript). */
    private String resolvePunisher(String punisherName) {
        if (punisherName != null && !punisherName.isBlank()) {
            boolean online;
            try {
                online = Bukkit.getPlayerExact(punisherName) != null;
            } catch (RuntimeException e) {
                online = false;
            }
            if (online) return punisherName;
        }
        String fallback = plugin.config().fallbackPunisher;
        return fallback == null || fallback.isBlank() ? "Watchdog" : fallback;
    }

    /** Head shown before the punisher's name: theirs when credited, otherwise the configured fallback head. */
    private String punisherHead(String punisherName, String resolvedPunisher) {
        if (punisherName != null && !punisherName.isBlank() && resolvedPunisher.equals(punisherName)) {
            return punisherName;
        }
        String head = plugin.config().fallbackPunisherHeadName;
        return head == null || head.isBlank() ? "MHF_Question" : head;
    }

    // ------------------------------------------------------------------ ladder punishing

    /** Applies the next action on {@code entry}'s ladder to {@code target}. Main thread. */
    public void punishTarget(Resolved target, PunishmentRegistry.Entry entry, String punisherName) {
        String uuid = target.uuid().toLowerCase(Locale.ROOT);
        String punisher = resolvePunisher(punisherName);
        String punisherHead = punisherHead(punisherName, punisher);
        int count = store().incrementCount(uuid, entry.key());
        PunishmentRegistry.Action action = entry.actionFor(count);
        String reason = entry.name();

        switch (action.type()) {
            case BAN -> banTarget(target, action.duration(), reason, punisher, punisherHead);
            case WARN -> warnTarget(target, action.duration(), reason, punisher, punisherHead);
            case MUTE -> muteTarget(target, action.duration(), reason, punisher, punisherHead);
            case KICK -> kickTarget(target, reason, punisher, punisherHead);
            case SMITE -> smiteTarget(target, reason, punisher, punisherHead, true);
        }
    }

    // ------------------------------------------------------------------ custom punishments

    /** Direct ban: permanent when the player is online/known, never touches ladder counters. */
    public void ban(Resolved target, Duration duration, String rawReason, String punisherName) {
        String punisher = resolvePunisher(punisherName);
        banTarget(target, duration, boundReason(rawReason), punisher, punisherHead(punisherName, punisher));
    }

    public void mute(Resolved target, Duration duration, String rawReason, String punisherName) {
        String punisher = resolvePunisher(punisherName);
        muteTarget(target, duration, boundReason(rawReason), punisher, punisherHead(punisherName, punisher));
    }

    public void kick(Resolved target, String rawReason, String punisherName) {
        String punisher = resolvePunisher(punisherName);
        kickTarget(target, boundReason(rawReason), punisher, punisherHead(punisherName, punisher));
    }

    public void smite(Resolved target, String rawReason, String punisherName) {
        String punisher = resolvePunisher(punisherName);
        boolean hasReason = rawReason != null && !rawReason.isBlank();
        smiteTarget(target, boundReason(rawReason), punisher, punisherHead(punisherName, punisher), hasReason);
    }

    /** IP-wide ban for every account on the address (and every online player joining from it). */
    public void banIp(String ip, Duration duration, String rawReason, String punisherName) {
        String address = Util.normalizeIp(ip);
        if (address == null) return;
        String punisher = resolvePunisher(punisherName);
        String punisherHead = punisherHead(punisherName, punisher);
        String reason = boundReason(rawReason);
        long now = System.currentTimeMillis();
        long expiresAt = duration.expiryFrom(now);
        boolean expires = expiresAt > 0;
        String timeString = duration.display();

        Store.Punishment rec = new Store.Punishment(expiresAt, reason, punisher);
        store().setBan(address, rec);
        String line = "[" + Util.dateStamp(now) + "] " + address + " was banned for '" + reason
                + "' for " + timeString + " by " + punisher;
        store().addHistory(address, line);
        List<String> linked = store().alts(address);
        if (linked != null) {
            for (String uuid : linked) store().addHistory(uuid, line);
        }
        addStaff(punisher, now, "Banned IP " + address + " for '" + reason + "' (" + timeString + ")");

        broadcast(msg().broadcast("banned", address, reason, punisher, punisherHead, timeString), "anvil");
        Component screen = msg().toComponent(msg().screen("banned", reason, punisher, timeString, expires));
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (matchesIp(online, address)) kick(online, screen);
        }
        String post = expires
                ? "`" + address + "` was banned until <t:" + expiresAt / 1000 + ":R> by `" + punisher
                        + "` for: `" + reason + "`"
                : "`" + address + "` was banned permanently @ <t:" + now / 1000 + ":R> by `" + punisher
                        + "` for: `" + reason + "`";
        discord().post(post, true, "BAN");
        log(address + " was banned for '" + reason + "' for " + timeString + " by " + punisher);
    }

    /** IP-wide mute for every account on the address. */
    public void muteIp(String ip, Duration duration, String rawReason, String punisherName) {
        String address = Util.normalizeIp(ip);
        if (address == null) return;
        String punisher = resolvePunisher(punisherName);
        String punisherHead = punisherHead(punisherName, punisher);
        String reason = boundReason(rawReason);
        long now = System.currentTimeMillis();
        long expiresAt = duration.expiryFrom(now);
        boolean expires = expiresAt > 0;
        String timeString = duration.display();

        Store.Punishment rec = new Store.Punishment(expiresAt, reason, punisher);
        store().setMute(address, rec);
        String line = "[" + Util.dateStamp(now) + "] " + address + " was muted for '" + reason
                + "' for " + timeString + " by " + punisher;
        store().addHistory(address, line);
        List<String> linked = store().alts(address);
        if (linked != null) {
            for (String uuid : linked) store().addHistory(uuid, line);
        }
        addStaff(punisher, now, "Muted IP " + address + " for '" + reason + "' (" + timeString + ")");

        broadcast(msg().broadcast("muted", address, reason, punisher, punisherHead, timeString), "anvil");
        String screen = msg().screen("muted", reason, punisher, timeString, expires);
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (!matchesIp(online, address)) continue;
            online.sendMessage(msg().toComponent(screen));
            msg().sound(online, "anvil");
            plugin.saveMutedData(online.getName(), plugin.getLastMessages(online.getName()));
        }
        String post = expires
                ? "`" + address + "` was muted until <t:" + expiresAt / 1000 + ":R> by `" + punisher
                        + "` for: `" + reason + "`"
                : "`" + address + "` was muted permanently @ <t:" + now / 1000 + ":R> by `" + punisher
                        + "` for: `" + reason + "`";
        discord().post(post, true, "MUTE");
        log(address + " was muted for '" + reason + "' for " + timeString + " by " + punisher);
    }

    // ------------------------------------------------------------------ shared action bodies

    private void banTarget(Resolved target, Duration duration, String reason, String punisher, String punisherHead) {
        String uuid = target.uuid().toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        long expiresAt = duration.expiryFrom(now);
        boolean expires = expiresAt > 0;
        String timeString = duration.display();
        Store.Punishment rec = new Store.Punishment(expiresAt, reason, punisher);
        String ip = store().ipOf(uuid);
        store().setBan(uuid, rec);
        if (ip != null) store().setBan(ip, rec);

        String line = "[" + Util.dateStamp(now) + "] " + target.name() + " was banned for '" + reason
                + "' for " + timeString + " by " + punisher;
        store().addHistory(uuid, line);
        if (ip != null) store().addHistory(ip, line);
        addStaff(punisher, now, "Banned " + target.name() + " for '" + reason + "' (" + timeString + ")");

        broadcast(msg().broadcast("banned", target.name(), reason, punisher, punisherHead, timeString), "anvil");
        kickIfOnline(target, msg().screen("banned", reason, punisher, timeString, expires));
        String post = expires
                ? "`" + target.name() + "` was banned until <t:" + expiresAt / 1000 + ":R> by `" + punisher
                        + "` for: `" + reason + "`"
                : "`" + target.name() + "` was banned permanently @ <t:" + now / 1000 + ":R> by `" + punisher
                        + "` for: `" + reason + "`";
        discord().post(post, true, "BAN");
        log(target.name() + " was banned for '" + reason + "' for " + timeString + " by " + punisher);
    }

    private void muteTarget(Resolved target, Duration duration, String reason, String punisher, String punisherHead) {
        String uuid = target.uuid().toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        long expiresAt = duration.expiryFrom(now);
        boolean expires = expiresAt > 0;
        String timeString = duration.display();
        Store.Punishment rec = new Store.Punishment(expiresAt, reason, punisher);
        String ip = store().ipOf(uuid);
        store().setMute(uuid, rec);
        if (ip != null) store().setMute(ip, rec);

        String line = "[" + Util.dateStamp(now) + "] " + target.name() + " was muted for '" + reason
                + "' for " + timeString + " by " + punisher;
        store().addHistory(uuid, line);
        if (ip != null) store().addHistory(ip, line);
        addStaff(punisher, now, "Muted " + target.name() + " for '" + reason + "' (" + timeString + ")");

        List<String> lastMsgs = plugin.getLastMessages(target.name());
        plugin.saveMutedData(target.name(), lastMsgs);

        broadcast(msg().broadcast("muted", target.name(), reason, punisher, punisherHead, timeString), "anvil");
        Player online = onlinePlayer(target);
        if (online != null) {
            online.sendMessage(msg().toComponent(msg().screen("muted", reason, punisher, timeString, expires)));
        }
        msg().sound(online, "anvil");

        String post = expires
                ? "`" + target.name() + "` was muted until <t:" + expiresAt / 1000 + ":R> by `" + punisher
                        + "` for: `" + reason + "`"
                : "`" + target.name() + "` was muted permanently @ <t:" + now / 1000 + ":R> by `" + punisher
                        + "` for: `" + reason + "`";
        if (!lastMsgs.isEmpty()) {
            StringBuilder msgSb = new StringBuilder(post);
            msgSb.append("\n**Last messages:**");
            for (String m : lastMsgs) msgSb.append("\n> ").append(m);
            post = msgSb.toString();
        }
        discord().post(post, true, "MUTE");
        log(target.name() + " was muted for '" + reason + "' for " + timeString + " by " + punisher);
    }

    private Store.Warning warnTarget(Resolved target, Duration duration, String reason, String punisher, String punisherHead) {
        String uuid = target.uuid().toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        long expiresAt = duration.neverExpires() ? 0L : duration.expiryFrom(now);
        boolean timed = expiresAt > 0;
        Store.Warning warning = store().addWarning(uuid, reason, punisher, expiresAt);

        String ip = store().ipOf(uuid);
        String line = "[" + Util.dateStamp(now) + "] " + target.name() + " was warned for '" + reason
                + "' by " + punisher;
        store().addHistory(uuid, line);
        if (ip != null) store().addHistory(ip, line);
        addStaff(punisher, now, "Warned " + target.name() + " for '" + reason + "'"
                + (timed ? " (" + duration.display() + ")" : ""));

        broadcast(msg().broadcast("warned", target.name(), reason, punisher, punisherHead, null), "anvil");
        Player online = onlinePlayer(target);
        if (online != null) {
            String left = timed ? Util.humanize(Math.max(0, (expiresAt - now) / 1000)) : null;
            online.sendMessage(msg().toComponent(msg().screen("warned", reason, punisher, left, timed)));
        }
        msg().sound(online, "anvil");
        discord().post("`" + target.name() + "` was warned @ <t:" + now / 1000 + ":R> by `" + punisher
                + "` for: `" + reason + "`", true, "WARN");
        log(target.name() + " was warned for '" + reason + "' by " + punisher);
        return warning;
    }

    private void kickTarget(Resolved target, String reason, String punisher, String punisherHead) {
        String uuid = target.uuid().toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        String ip = store().ipOf(uuid);
        String line = "[" + Util.dateStamp(now) + "] " + target.name() + " was kicked for '" + reason
                + "' by " + punisher;
        store().addHistory(uuid, line);
        if (ip != null) store().addHistory(ip, line);
        addStaff(punisher, now, "Kicked " + target.name() + " for '" + reason + "'");

        broadcast(msg().broadcast("kicked", target.name(), reason, punisher, punisherHead, null), "anvil");
        kickIfOnline(target, msg().screen("kicked", reason, punisher, null, false));
        discord().post("`" + target.name() + "` was kicked @ <t:" + now / 1000 + ":R> by `" + punisher
                + "` for: `" + reason + "`", true, "KICK");
        log(target.name() + " was kicked for '" + reason + "' by " + punisher);
    }

    private void smiteTarget(Resolved target, String reason, String punisher, String punisherHead,
                             boolean broadcastIt) {
        String uuid = target.uuid().toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        String ip = store().ipOf(uuid);
        String line = "[" + Util.dateStamp(now) + "] " + target.name() + " was smitten for '" + reason
                + "' by " + punisher;
        store().addHistory(uuid, line);
        if (ip != null) store().addHistory(ip, line);
        addStaff(punisher, now, "Smitten " + target.name() + " for '" + reason + "'");

        // Spawn lightning ~5 times around the player.
        Player online = org.bukkit.Bukkit.getPlayerExact(target.name());
        if (online != null) {
            org.bukkit.Location base = online.getLocation();
            for (int i = 0; i < 5; i++) {
                double angle = (Math.PI * 2 * i) / 5.0;
                double x = base.getX() + Math.cos(angle) * 1.5;
                double z = base.getZ() + Math.sin(angle) * 1.5;
                org.bukkit.Location strike = new org.bukkit.Location(base.getWorld(), x, base.getY(), z);
                try {
                    base.getWorld().strikeLightning(strike);
                } catch (Exception e) {
                    log("Could not strike lightning at " + target.name() + ": " + e.getMessage());
                }
            }
        }

        if (broadcastIt) {
            broadcast(msg().broadcast("smitten", target.name(), reason, punisher, punisherHead, null), "anvil");
            discord().post("`" + target.name() + "` was smitten @ <t:" + now / 1000 + ":R> by `" + punisher
                    + "` for: `" + reason + "`", true, "SMITE");
        }
        log(target.name() + " was smitten for '" + reason + "' by " + punisher);
    }

    /** Handles /warn: records a standalone, non-expiring warning. Main thread. */
    public Store.Warning warnManual(Resolved target, String rawReason, String punisherName) {
        String uuid = target.uuid().toLowerCase(Locale.ROOT);
        String punisher = resolvePunisher(punisherName);
        String punisherHead = punisherHead(punisherName, punisher);
        String reason = boundReason(rawReason);
        return warnTarget(target, Duration.PERMANENT, reason, punisher, punisherHead);
    }

    private static String boundReason(String raw) {
        String r = raw == null ? "" : raw.replaceAll("\\s+", " ").trim();
        if (r.isEmpty()) return DEFAULT_REASON;
        if (r.length() > MAX_REASON) r = r.substring(0, MAX_REASON).trim();
        return r;
    }

    private void addStaff(String punisher, long now, String action) {
        if (punisher == null || punisher.isBlank()) return;
        store().addStaffHistory(punisher, "[" + Util.dateStamp(now) + "] " + action);
    }

    // ------------------------------------------------------------------ unpunishing

    /**
     * Clears ban & mute (uuid + ip), clears warnings and walks every ladder counter
     * down by one. Returns false when there was nothing active to clear.
     */
    public boolean unpunish(Resolved target, String punisherName) {
        String uuid = target.uuid().toLowerCase(Locale.ROOT);
        String ip = store().ipOf(uuid);
        if (!store().hasOngoing(uuid, ip)) return false;

        String punisher = resolvePunisher(punisherName);
        store().clearPunishments(uuid);
        if (ip != null) store().clearPunishments(ip);
        store().clearWarnings(uuid);
        store().decrementAllCounts(uuid);

        long now = System.currentTimeMillis();
        addStaff(punisher, now, "Cleared punishments for " + target.name());
        discord().post("`" + target.name() + "` had their punishments cleared @ <t:" + now / 1000 + ":R> by `"
                + punisher + "`", false, "UNPUNISH");
        log(target.name() + "'s punishments have been revoked by " + punisher);
        return true;
    }

    /**
     * Handles /unwarn: selector "all" removes every active warning, otherwise 1-based
     * index into the active warning list. Main thread.
     */
    public UnwarnResult unwarn(Resolved target, String selector, String punisherName) {
        String uuid = target.uuid().toLowerCase(Locale.ROOT);
        String punisher = resolvePunisher(punisherName);
        List<Store.Warning> active = store().activeWarnings(uuid);
        if (active.isEmpty()) return new UnwarnResult(UnwarnStatus.NO_WARNINGS, 0, 0);

        String sel = selector == null ? "" : selector.trim();
        int removed;
        if (sel.equalsIgnoreCase("all")) {
            removed = store().clearWarnings(uuid);
        } else {
            int index;
            try {
                index = Integer.parseInt(sel);
            } catch (NumberFormatException e) {
                return new UnwarnResult(UnwarnStatus.INVALID_SELECTOR, 0, active.size());
            }
            if (index < 1 || index > active.size()) {
                return new UnwarnResult(UnwarnStatus.INVALID_SELECTOR, 0, active.size());
            }
            Store.Warning chosen = active.get(index - 1);
            removed = store().removeWarning(uuid, chosen.id) ? 1 : 0;
        }
        if (removed == 0) return new UnwarnResult(UnwarnStatus.NO_WARNINGS, 0, active.size());

        long now = System.currentTimeMillis();
        addStaff(punisher, now, "Removed " + removed + " warning(s) from " + target.name());
        discord().post("`" + target.name() + "` had " + removed + " warning(s) removed @ <t:" + now / 1000
                + ":R> by `" + punisher + "`", false, "UNWARN");
        log(target.name() + " had " + removed + " warning(s) removed by " + punisher);
        return new UnwarnResult(UnwarnStatus.REMOVED, removed, active.size());
    }

    // ------------------------------------------------------------------ enforcement helpers

    /** Active ban on the uuid, falling back to the player's last known ip. */
    public Store.Punishment activeBan(String uuid, String ip) {
        Store.Punishment p = store().ban(uuid);
        if (p != null) return p;
        return ip == null ? null : store().ban(ip);
    }

    /** Active mute on the uuid, falling back to the player's last known ip. */
    public Store.Punishment activeMute(String uuid, String ip) {
        Store.Punishment p = store().mute(uuid);
        if (p != null) return p;
        return ip == null ? null : store().mute(ip);
    }

    /** Sends the "you were muted" screen to a player (used by chat/command blockers). Main thread. */
    public void sendMuteNotice(Player player) {
        if (player == null || !player.isOnline()) return;
        String uuid = player.getUniqueId().toString().toLowerCase(Locale.ROOT);
        String ip = store().ipOf(uuid);
        Store.Punishment m = activeMute(uuid, ip);
        if (m == null) return;
        boolean expires = m.expiresAt > 0;
        String left = expires ? Util.humanize(Math.max(0, (m.expiresAt - System.currentTimeMillis()) / 1000)) : null;
        player.sendMessage(msg().toComponent(msg().screen("muted", m.reason, m.punisher, left, expires)));
        msg().sound(player, "select");
    }

    private boolean matchesIp(Player player, String ip) {
        if (player == null || ip == null) return false;
        if (player.getAddress() != null && player.getAddress().getAddress() != null) {
            String remote = player.getAddress().getAddress().getHostAddress().toLowerCase(Locale.ROOT);
            if (remote.equals(ip)) return true;
        }
        String uuid = player.getUniqueId().toString().toLowerCase(Locale.ROOT);
        return ip.equals(store().ipOf(uuid));
    }

    // ------------------------------------------------------------------ alts, history, warns, staff history

    /** Every account recorded on the target's ip with its current ban/mute state. */
    public List<Messages.AltStatus> altStatuses(Resolved target) {
        List<Messages.AltStatus> out = new ArrayList<>();
        String ip = store().ipOf(target.uuid());
        List<String> alts = ip == null ? null : store().alts(ip);
        if (alts == null) return out;
        for (String uuid : alts) {
            String n = store().nameOf(uuid);
            String name = n != null ? n : uuid;
            boolean banned = activeBan(uuid, ip) != null;
            boolean muted = !banned && activeMute(uuid, ip) != null;
            out.add(new Messages.AltStatus(name, banned, muted));
        }
        return out;
    }

    /** Punished accounts on the same IP, excluding the target itself. */
    public List<Messages.AltStatus> punishedAltStatusesForJoin(String uuid, String ip) {
        List<Messages.AltStatus> out = new ArrayList<>();
        if (ip == null || ip.isBlank()) return out;
        List<String> alts = store().alts(ip);
        if (alts == null) return out;
        String self = uuid == null ? "" : uuid.toLowerCase(Locale.ROOT);
        for (String u : alts) {
            if (u == null || u.equalsIgnoreCase(self)) continue;
            boolean banned = activeBan(u, ip) != null;
            boolean muted = !banned && activeMute(u, ip) != null;
            if (!banned && !muted) continue;
            String n = store().nameOf(u);
            out.add(new Messages.AltStatus(n != null ? n : u, banned, muted));
        }
        return out;
    }

    public List<Messages.AltStatus> punishedAltStatuses(Resolved target) {
        List<Messages.AltStatus> out = new ArrayList<>();
        String self = target.uuid().toLowerCase(Locale.ROOT);
        String ip = store().ipOf(self);
        List<String> alts = ip == null ? null : store().alts(ip);
        if (alts == null) return out;
        for (String uuid : alts) {
            if (uuid.equalsIgnoreCase(self)) continue;
            boolean banned = activeBan(uuid, ip) != null;
            boolean muted = !banned && activeMute(uuid, ip) != null;
            if (!banned && !muted) continue;
            String n = store().nameOf(uuid);
            out.add(new Messages.AltStatus(n != null ? n : uuid, banned, muted));
        }
        return out;
    }

    /** Names of every account recorded on the target's ip; empty when none. */
    public List<String> altNames(Resolved target) {
        List<String> names = new ArrayList<>();
        for (Messages.AltStatus a : altStatuses(target)) names.add(a.name());
        return names;
    }

    /** Punishment history lines for the target (uuid history, falling back to ip-only legacy data). */
    public List<String> historyLines(Resolved target) {
        List<String> lines = store().history(target.uuid());
        if (lines.isEmpty()) {
            String ip = store().ipOf(target.uuid());
            if (ip != null) lines = store().history(ip);
        }
        return lines;
    }

    public Component altsComponent(Resolved target) {
        return msg().toComponent(msg().listAlts(target.name(), altStatuses(target), "Never joined before"));
    }

    public Component historyComponent(Resolved target) {
        return msg().toComponent(msg().listHistory(target.name(), historyLines(target), "No punishment history"));
    }

    public Component staffHistoryComponent(String staffName) {
        return msg().toComponent(msg().listStaffHistory(staffName, store().staffHistory(staffName),
                "No staff history"));
    }

    public Component warnsComponent(Resolved target) {
        List<Store.Warning> active = store().activeWarnings(target.uuid());
        List<String> items = new ArrayList<>(active.size());
        long now = System.currentTimeMillis();
        for (int i = 0; i < active.size(); i++) {
            items.add("#" + (i + 1) + " " + warningSummary(active.get(i), now));
        }
        return msg().toComponent(msg().listWarns(target.name(), items, "No active warnings"));
    }

    private static String warningSummary(Store.Warning w, long now) {
        String expiry = w.expiresAt > 0
                ? "expires in " + Util.humanize(Math.max(0, (w.expiresAt - now) / 1000))
                : "permanent";
        return w.reason + " — by " + w.punisher + " (" + expiry + ")";
    }

    /** Markdown alts listing (banned/muted tagged); callers prepend the mention. */
    public String altsMarkdown(Resolved target) {
        List<Messages.AltStatus> alts = altStatuses(target);
        StringBuilder sb = new StringBuilder(", Here are all of **" + target.name() + "**'s alts:");
        if (alts.isEmpty()) {
            sb.append("\n> This player has never joined before.");
        } else {
            for (Messages.AltStatus alt : alts) {
                sb.append("\n> - ").append(alt.name());
                if (alt.banned()) sb.append(" **(banned)**");
                else if (alt.muted()) sb.append(" **(muted)**");
            }
        }
        return sb.toString();
    }

    public String historyMarkdown(Resolved target) {
        List<String> lines = historyLines(target);
        StringBuilder sb = new StringBuilder(", Here is **" + target.name() + "**'s punishment history:");
        if (lines.isEmpty()) {
            sb.append("\n> No history");
        } else {
            for (String line : lines) sb.append("\n> - ").append(line);
        }
        return sb.toString();
    }

    public String staffHistoryMarkdown(String staffName) {
        List<String> lines = store().staffHistory(staffName);
        StringBuilder sb = new StringBuilder(", Here is **" + staffName + "**'s staff history:");
        if (lines.isEmpty()) {
            sb.append("\n> No staff history");
        } else {
            for (String line : lines) sb.append("\n> - ").append(line);
        }
        return sb.toString();
    }

    public String warnsMarkdown(Resolved target) {
        List<Store.Warning> active = store().activeWarnings(target.uuid());
        StringBuilder sb = new StringBuilder(", Here are **" + target.name() + "**'s active warnings:");
        if (active.isEmpty()) {
            sb.append("\n> No active warnings");
        } else {
            long now = System.currentTimeMillis();
            for (int i = 0; i < active.size(); i++) {
                sb.append("\n> - #").append(i + 1).append(' ').append(warningSummary(active.get(i), now));
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ Discord bot entry points
    // Called from JDA threads; resolveAsync hops to the main thread before touching players.
    // channelId is where the command was typed; replies go there, logs stay in punish-channel.

    private void reply(String channelId, String message) {
        if (channelId != null && !channelId.isBlank()) discord().postTo(channelId, message);
        else discord().post(message, false, "BANHAMMER");
    }

    public void discordPunish(String playerName, PunishmentRegistry.Entry entry, String mention, String channelId) {
        resolveAsync(playerName, target -> {
            if (target == null) {
                reply(channelId, mention + ", **" + playerName + "** could not be found - is the name spelled right?");
                return;
            }
            punishTarget(target, entry, null);
        });
    }

    public void discordWarn(String playerName, String reason, String mention, String channelId) {
        resolveAsync(playerName, target -> {
            if (target == null) {
                reply(channelId, mention + ", **" + playerName + "** could not be found - is the name spelled right?");
                return;
            }
            warnManual(target, reason, null);
        });
    }

    public void discordUnpunish(String playerName, String mention, String channelId) {
        resolveAsync(playerName, target -> {
            if (target == null) {
                reply(channelId, mention + ", **" + playerName + "** could not be found.");
                return;
            }
            if (!unpunish(target, null)) {
                reply(channelId, mention + ", " + target.name() + " has no **ongoing** punishments or warns.");
            } else {
                reply(channelId, mention + ", **" + target.name() + "**'s punishments have been cleared.");
            }
        });
    }

    public void discordUnwarn(String playerName, String selector, String mention, String channelId) {
        resolveAsync(playerName, target -> {
            if (target == null) {
                reply(channelId, mention + ", **" + playerName + "** could not be found.");
                return;
            }
            UnwarnResult result = unwarn(target, selector, null);
            switch (result.status()) {
                case REMOVED -> reply(channelId, mention + ", Removed " + result.removed()
                        + " warning(s) from **" + target.name() + "**.");
                case NO_WARNINGS -> reply(channelId, mention + ", **" + target.name()
                        + "** has no active warnings.");
                case INVALID_SELECTOR -> reply(channelId, mention + ", Invalid warning selector `" + selector
                        + "` — use 'all' or 1 to " + result.available() + ".");
            }
        });
    }

    public void discordAlts(String playerName, String mention, String channelId) {
        resolveAsync(playerName, target -> {
            if (target == null) {
                reply(channelId, mention + ", **" + playerName + "** could not be found.");
                return;
            }
            reply(channelId, mention + altsMarkdown(target));
        });
    }

    public void discordHistory(String playerName, String mention, String channelId) {
        resolveAsync(playerName, target -> {
            if (target == null) {
                reply(channelId, mention + ", **" + playerName + "** could not be found.");
                return;
            }
            reply(channelId, mention + historyMarkdown(target));
        });
    }

    public void discordWarns(String playerName, String mention, String channelId) {
        resolveAsync(playerName, target -> {
            if (target == null) {
                reply(channelId, mention + ", **" + playerName + "** could not be found.");
                return;
            }
            reply(channelId, mention + warnsMarkdown(target));
        });
    }

    public void discordKick(String playerName, String reason, String mention, String channelId) {
        resolveAsync(playerName, target -> {
            if (target == null) {
                reply(channelId, mention + ", **" + playerName + "** could not be found.");
                return;
            }
            kick(target, boundReason(reason), null);
            reply(channelId, mention + ", **" + target.name() + "** was kicked for: `" + reason + "`.");
        });
    }

    public void discordSmite(String playerName, String reason, String mention, String channelId) {
        resolveAsync(playerName, target -> {
            if (target == null) {
                reply(channelId, mention + ", **" + playerName + "** could not be found.");
                return;
            }
            smite(target, boundReason(reason), null);
            reply(channelId, mention + ", **" + target.name() + "** was smitten for: `" + reason + "`.");
        });
    }

    public void discordTempban(String playerName, String durationRaw, String reason, String mention, String channelId) {
        resolveAsync(playerName, target -> {
            if (target == null) {
                reply(channelId, mention + ", **" + playerName + "** could not be found.");
                return;
            }
            Duration duration = Duration.parse(durationRaw);
            if (duration == null || (duration.seconds() <= 0 && !duration.permanent())) {
                reply(channelId, mention + ", Invalid duration: `" + durationRaw + "`.");
                return;
            }
            ban(target, duration, reason, null);
            reply(channelId, mention + ", **" + target.name() + "** was banned for " + duration.display()
                    + (reason.isBlank() ? "." : " for: `" + reason + "`."));
        });
    }

    public void discordTempmute(String playerName, String durationRaw, String reason, String mention, String channelId) {
        resolveAsync(playerName, target -> {
            if (target == null) {
                reply(channelId, mention + ", **" + playerName + "** could not be found.");
                return;
            }
            Duration duration = Duration.parse(durationRaw);
            if (duration == null || (duration.seconds() <= 0 && !duration.permanent())) {
                reply(channelId, mention + ", Invalid duration: `" + durationRaw + "`.");
                return;
            }
            mute(target, duration, reason, null);
            reply(channelId, mention + ", **" + target.name() + "** was muted for " + duration.display()
                    + (reason.isBlank() ? "." : " for: `" + reason + "`."));
        });
    }

    public void discordUnban(String playerName, String mention, String channelId) {
        resolveAsync(playerName, target -> {
            if (target == null) {
                reply(channelId, mention + ", **" + playerName + "** could not be found.");
                return;
            }
            if (!unpunish(target, null)) {
                reply(channelId, mention + ", " + target.name() + " has no **ongoing** punishments or warns.");
            } else {
                reply(channelId, mention + ", **" + target.name() + "**'s punishments have been cleared.");
            }
        });
    }

    public void discordUnmute(String playerName, String mention, String channelId) {
        resolveAsync(playerName, target -> {
            if (target == null) {
                reply(channelId, mention + ", **" + playerName + "** could not be found.");
                return;
            }
            if (!unpunish(target, null)) {
                reply(channelId, mention + ", " + target.name() + " has no **ongoing** punishments or warns.");
            } else {
                reply(channelId, mention + ", **" + target.name() + "**'s punishments have been cleared.");
            }
        });
    }

    public void discordReport(String playerName, String reason, String mention, String channelId) {
        resolveAsync(playerName, target -> {
            String targetName = target != null ? target.name() : playerName;
            String channel = plugin.config().reportChannel;
            if (channel != null && !channel.isBlank()) {
                plugin.discord().postTo(channel,
                        ":bust_in_silhouette: **Report** `" + targetName + "` reported by `" + mention
                                + "`" + (reason.isBlank() ? "" : " for: `" + reason + "`"));
            }
            reply(channelId, mention + ", Report for **" + targetName + "** has been logged to staff.");
        });
    }

    // ------------------------------------------------------------------ shared senders

    private void broadcast(String mini, String sound) {
        if (!plugin.config().broadcastPunishments) return;
        Component c = msg().toComponent(mini);
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.sendMessage(c);
            msg().sound(p, sound);
        }
        try {
            Bukkit.getConsoleSender().sendMessage(c);
        } catch (RuntimeException ignored) {
        }
    }

    private void kickIfOnline(Resolved target, String screenMini) {
        Player online = onlinePlayer(target);
        if (online == null || screenMini == null) return;
        kick(online, msg().toComponent(screenMini));
    }

    private void kick(Player online, Component screen) {
        try {
            online.kick(screen);
        } catch (RuntimeException e) {
            plugin.getLogger().warning("Could not kick " + online.getName() + ": " + e.getMessage());
        }
    }

    private Player onlinePlayer(Resolved target) {
        try {
            return Bukkit.getPlayer(UUID.fromString(target.uuid()));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private void log(String line) {
        plugin.getLogger().info(line);
    }
}
