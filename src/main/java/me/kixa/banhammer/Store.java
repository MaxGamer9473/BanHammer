package me.kixa.banhammer;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/**
 * Persistent punishment data, saved as JSON next to the config:
 * players (uuid -> counters, ban, mute, warnings, history, last ip),
 * ips (ip -> uuids, ban, mute, history) and
 * staff (lowercase staff name -> display name, issued action lines).
 *
 * A record's ban/mute is active while {@code expiresAt <= 0 || expiresAt > now};
 * 0 means it never expires. Warnings follow the same rule. Expired bans/mutes are
 * removed lazily on read and by {@link #purgeExpired()}. All public methods are
 * synchronized; disk writes are guarded by a separate lock and happen off-thread.
 */
public final class Store {

    public static final class Punishment {
        /** Expiry epoch millis; 0 means never expires. */
        public long expiresAt;
        public String reason = "";
        public String punisher = "";

        public Punishment() {}

        public Punishment(long expiresAt, String reason, String punisher) {
            this.expiresAt = expiresAt;
            this.reason = reason == null ? "" : reason;
            this.punisher = punisher == null ? "" : punisher;
        }

        public boolean active(long now) {
            return expiresAt <= 0 || expiresAt > now;
        }
    }

    public static final class Warning {
        public String id = "";
        public String reason = "";
        public String punisher = "";
        public long issuedAt;
        /** Expiry epoch millis; 0 means never expires. */
        public long expiresAt;

        public boolean active(long now) {
            return expiresAt <= 0 || expiresAt > now;
        }
    }

    public static final class PlayerData {
        public String name = "";
        public String ip = "";
        public Map<String, Integer> counts = new LinkedHashMap<>();
        public Punishment ban;
        public Punishment mute;
        public List<Warning> warnings = new ArrayList<>();
        public List<String> history = new ArrayList<>();
    }

    public static final class IpData {
        public List<String> uuids = new ArrayList<>();
        public Punishment ban;
        public Punishment mute;
        public List<String> history = new ArrayList<>();
    }

    /** Actions issued by one credited staff name, keyed by lowercase name. */
    public static final class StaffData {
        public String name = "";
        public List<String> history = new ArrayList<>();
    }

    private final Map<String, PlayerData> players = new LinkedHashMap<>();
    private final Map<String, IpData> ips = new LinkedHashMap<>();
    private final Map<String, StaffData> staff = new LinkedHashMap<>();
    private final Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private final Path file;
    private final Logger log;
    private final Object writeLock = new Object();
    private final ScheduledExecutorService saver;
    private final AtomicBoolean saveQueued = new AtomicBoolean(false);
    private volatile int historyLimit = 200;
    private volatile boolean closed = false;

    public Store(Path file, Logger log) {
        this.file = file.toAbsolutePath();
        this.log = log;
        load();
        this.saver = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "BanHammer-Save");
            t.setDaemon(true);
            return t;
        });
        saver.scheduleWithFixedDelay(this::forceSave, 2, 2, TimeUnit.MINUTES);
    }

    // ------------------------------------------------------------------ load

    private void load() {
        if (!Files.exists(file)) return;
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            JsonElement parsed = JsonParser.parseString(text);
            if (!parsed.isJsonObject()) throw new IOException("top level is not a JSON object");
            JsonObject root = parsed.getAsJsonObject();
            JsonObject p = objectOrEmpty(root, "players");
            for (Map.Entry<String, JsonElement> e : p.entrySet()) {
                if (e.getValue() == null || !e.getValue().isJsonObject()) continue;
                PlayerData d = gson.fromJson(e.getValue(), PlayerData.class);
                if (d == null) continue;
                normalize(d);
                players.put(normKey(e.getKey()), d);
            }
            JsonObject i = objectOrEmpty(root, "ips");
            for (Map.Entry<String, JsonElement> e : i.entrySet()) {
                if (e.getValue() == null || !e.getValue().isJsonObject()) continue;
                IpData d = gson.fromJson(e.getValue(), IpData.class);
                if (d == null) continue;
                normalize(d);
                ips.put(normKey(e.getKey()), d);
            }
            JsonObject s = objectOrEmpty(root, "staff");
            for (Map.Entry<String, JsonElement> e : s.entrySet()) {
                if (e.getValue() == null || !e.getValue().isJsonObject()) continue;
                StaffData d = gson.fromJson(e.getValue(), StaffData.class);
                if (d == null) continue;
                normalize(d);
                staff.put(normKey(e.getKey()), d);
            }
        } catch (Exception e) {
            // Corrupted file: keep the bad copy for the admin and start clean.
            String detail = e.getMessage() == null ? e.toString() : e.getMessage();
            log.severe("Failed to read " + file.getFileName() + ": " + detail);
            players.clear();
            ips.clear();
            staff.clear();
            try {
                Path backup = file.resolveSibling(file.getFileName() + ".corrupt-" + System.currentTimeMillis());
                Files.move(file, backup, StandardCopyOption.REPLACE_EXISTING);
                log.warning("Corrupted data file moved to " + backup.getFileName() + " — starting with empty punishment data");
            } catch (IOException moveFailed) {
                log.severe("Could not move corrupted data file aside: " + moveFailed);
            }
        }
    }

    private static JsonObject objectOrEmpty(JsonObject root, String member) {
        JsonElement e = root.get(member);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : new JsonObject();
    }

    private static void normalize(PlayerData d) {
        if (d.name == null) d.name = "";
        if (d.ip == null) d.ip = "";
        if (d.counts == null) d.counts = new LinkedHashMap<>();
        d.counts.entrySet().removeIf(en -> en.getKey() == null || en.getValue() == null);
        if (d.warnings == null) d.warnings = new ArrayList<>();
        d.warnings.removeIf(w -> w == null);
        for (Warning w : d.warnings) {
            if (w.id == null || w.id.isBlank()) w.id = UUID.randomUUID().toString().substring(0, 8);
            if (w.reason == null) w.reason = "";
            if (w.punisher == null) w.punisher = "";
        }
        if (d.history == null) d.history = new ArrayList<>();
        d.history.removeIf(s -> s == null);
        fixPunishment(d.ban);
        fixPunishment(d.mute);
    }

    private static void normalize(IpData d) {
        if (d.uuids == null) d.uuids = new ArrayList<>();
        d.uuids.removeIf(s -> s == null);
        if (d.history == null) d.history = new ArrayList<>();
        d.history.removeIf(s -> s == null);
        fixPunishment(d.ban);
        fixPunishment(d.mute);
    }

    private static void normalize(StaffData d) {
        if (d.name == null) d.name = "";
        if (d.history == null) d.history = new ArrayList<>();
        d.history.removeIf(s -> s == null);
    }

    private static void fixPunishment(Punishment p) {
        if (p == null) return;
        if (p.reason == null) p.reason = "";
        if (p.punisher == null) p.punisher = "";
    }

    // ------------------------------------------------------------------ keys / internal accessors

    private static String normKey(String key) {
        return key == null ? "" : key.trim().toLowerCase(Locale.ROOT);
    }

    private PlayerData player(String key, String name) {
        PlayerData d = players.get(key);
        if (d == null) {
            d = new PlayerData();
            players.put(key, d);
        }
        if (name != null && !name.isBlank()) d.name = name;
        return d;
    }

    private IpData ip(String key) {
        IpData d = ips.get(key);
        if (d == null) {
            d = new IpData();
            ips.put(key, d);
        }
        return d;
    }

    private Punishment banRef(String key) {
        if (Util.looksLikeUuid(key)) {
            PlayerData d = players.get(key);
            return d == null ? null : d.ban;
        }
        IpData d = ips.get(key);
        return d == null ? null : d.ban;
    }

    private void setBanRef(String key, Punishment p) {
        if (Util.looksLikeUuid(key)) player(key, null).ban = p;
        else ip(key).ban = p;
    }

    private Punishment muteRef(String key) {
        if (Util.looksLikeUuid(key)) {
            PlayerData d = players.get(key);
            return d == null ? null : d.mute;
        }
        IpData d = ips.get(key);
        return d == null ? null : d.mute;
    }

    private void setMuteRef(String key, Punishment p) {
        if (Util.looksLikeUuid(key)) player(key, null).mute = p;
        else ip(key).mute = p;
    }

    // ------------------------------------------------------------------ joins & names

    public synchronized void recordJoin(String uuid, String name, String ip) {
        String u = normKey(uuid);
        PlayerData d = player(u, name);
        if (ip != null && !ip.isBlank()) {
            String iKey = normKey(ip);
            d.ip = iKey;
            IpData i = ip(iKey);
            if (!i.uuids.contains(u)) i.uuids.add(u);
        }
        scheduleSave();
    }

    /** Caches a name learned from Mojang lookup so repeat lookups need no network. */
    public synchronized void rememberName(String uuid, String name) {
        if (uuid == null || uuid.isBlank() || name == null || name.isBlank()) return;
        String u = normKey(uuid);
        PlayerData d = players.get(u);
        if (d == null) {
            d = player(u, name);
        } else if (name.equals(d.name)) {
            return;
        } else {
            d.name = name;
        }
        scheduleSave();
    }

    public synchronized String ipOf(String uuid) {
        PlayerData d = players.get(normKey(uuid));
        return d == null || d.ip == null || d.ip.isBlank() ? null : d.ip;
    }

    public synchronized String nameOf(String uuid) {
        PlayerData d = players.get(normKey(uuid));
        return d == null || d.name == null || d.name.isBlank() ? null : d.name;
    }

    /** Finds a stored uuid by player name (case-insensitive); exact case wins over case-insensitive. */
    public synchronized String findByName(String name) {
        if (name == null || name.isBlank()) return null;
        String wanted = name.trim();
        for (Map.Entry<String, PlayerData> e : players.entrySet()) {
            String n = e.getValue().name;
            if (n != null && n.equals(wanted)) return e.getKey();
        }
        for (Map.Entry<String, PlayerData> e : players.entrySet()) {
            String n = e.getValue().name;
            if (n != null && n.equalsIgnoreCase(wanted)) return e.getKey();
        }
        return null;
    }

    /** Uuids recorded for an ip, or null when the ip has never been seen. */
    public synchronized List<String> alts(String ip) {
        if (ip == null) return null;
        IpData d = ips.get(normKey(ip));
        return d == null ? null : new ArrayList<>(d.uuids);
    }

    // ------------------------------------------------------------------ bans & mutes

    /** Active ban for a uuid or ip; expired records are cleared lazily and read as null. */
    public synchronized Punishment ban(String key) {
        String k = normKey(key);
        Punishment p = banRef(k);
        if (p == null) return null;
        if (p.expiresAt > 0 && p.expiresAt <= System.currentTimeMillis()) {
            setBanRef(k, null);
            scheduleSave();
            return null;
        }
        return p;
    }

    /** Active mute for a uuid or ip; expired records are cleared lazily and read as null. */
    public synchronized Punishment mute(String key) {
        String k = normKey(key);
        Punishment p = muteRef(k);
        if (p == null) return null;
        if (p.expiresAt > 0 && p.expiresAt <= System.currentTimeMillis()) {
            setMuteRef(k, null);
            scheduleSave();
            return null;
        }
        return p;
    }

    public synchronized void setBan(String key, Punishment p) {
        setBanRef(normKey(key), p);
        scheduleSave();
    }

    public synchronized void setMute(String key, Punishment p) {
        setMuteRef(normKey(key), p);
        scheduleSave();
    }

    /** Clears ban and mute on a uuid or ip. */
    public synchronized void clearPunishments(String key) {
        String k = normKey(key);
        if (Util.looksLikeUuid(k)) {
            PlayerData d = players.get(k);
            if (d == null) return;
            d.ban = null;
            d.mute = null;
        } else {
            IpData d = ips.get(k);
            if (d == null) return;
            d.ban = null;
            d.mute = null;
        }
        scheduleSave();
    }

    /**
     * True when the player has an active ban/mute (uuid or ip), any ladder count left,
     * or at least one active warning.
     */
    public synchronized boolean hasOngoing(String uuid, String ip) {
        String u = normKey(uuid);
        if (ban(u) != null || mute(u) != null) return true;
        String i = ip == null ? null : normKey(ip);
        if (i != null && !i.isBlank() && !i.equals(u) && (ban(i) != null || mute(i) != null)) return true;
        PlayerData d = players.get(u);
        if (d != null) {
            for (Integer n : d.counts.values()) {
                if (n != null && n > 0) return true;
            }
        }
        return !activeWarnings(u).isEmpty();
    }

    // ------------------------------------------------------------------ ladder counters

    public synchronized int count(String uuid, String counterKey) {
        PlayerData d = players.get(normKey(uuid));
        if (d == null || counterKey == null) return 0;
        Integer n = d.counts.get(counterKey);
        return n == null ? 0 : n;
    }

    public synchronized void setCount(String uuid, String counterKey, int value) {
        PlayerData d = player(normKey(uuid), null);
        if (value < 1) d.counts.remove(counterKey);
        else d.counts.put(counterKey, value);
        scheduleSave();
    }

    /** Increments and returns the new count for a ladder key. */
    public synchronized int incrementCount(String uuid, String counterKey) {
        PlayerData d = player(normKey(uuid), null);
        int next = d.counts.getOrDefault(counterKey, 0) + 1;
        d.counts.put(counterKey, next);
        scheduleSave();
        return next;
    }

    /** Walks every counter of a player down by exactly one, dropping any that reach zero. */
    public synchronized void decrementAllCounts(String uuid) {
        PlayerData d = players.get(normKey(uuid));
        if (d == null || d.counts.isEmpty()) return;
        for (String k : new ArrayList<>(d.counts.keySet())) {
            Integer n = d.counts.get(k);
            int v = (n == null ? 0 : n) - 1;
            if (v < 1) d.counts.remove(k);
            else d.counts.put(k, v);
        }
        scheduleSave();
    }

    // ------------------------------------------------------------------ warnings

    public synchronized Warning addWarning(String uuid, String reason, String punisher, long expiresAt) {
        PlayerData d = player(normKey(uuid), null);
        Warning w = new Warning();
        w.id = newWarningId(d);
        w.reason = reason == null ? "" : reason;
        w.punisher = punisher == null ? "" : punisher;
        w.issuedAt = System.currentTimeMillis();
        w.expiresAt = expiresAt;
        d.warnings.add(w);
        scheduleSave();
        return w;
    }

    private static String newWarningId(PlayerData d) {
        for (int i = 0; i < 1000; i++) {
            String id = UUID.randomUUID().toString().substring(0, 8);
            boolean clash = false;
            for (Warning w : d.warnings) {
                if (id.equals(w.id)) {
                    clash = true;
                    break;
                }
            }
            if (!clash) return id;
        }
        return UUID.randomUUID().toString();
    }

    /** Active warnings in issue order; expired warnings are pruned lazily. */
    public synchronized List<Warning> activeWarnings(String uuid) {
        PlayerData d = players.get(normKey(uuid));
        if (d == null) return new ArrayList<>();
        long now = System.currentTimeMillis();
        boolean removed = d.warnings.removeIf(w -> w.expiresAt > 0 && w.expiresAt <= now);
        if (removed) scheduleSave();
        return new ArrayList<>(d.warnings);
    }

    public synchronized boolean removeWarning(String uuid, String warningId) {
        if (warningId == null) return false;
        PlayerData d = players.get(normKey(uuid));
        if (d == null) return false;
        boolean removed = d.warnings.removeIf(w -> w != null && warningId.equals(w.id));
        if (removed) scheduleSave();
        return removed;
    }

    /** Removes every warning on a player and returns how many were removed. */
    public synchronized int clearWarnings(String uuid) {
        PlayerData d = players.get(normKey(uuid));
        if (d == null || d.warnings.isEmpty()) return 0;
        int removed = d.warnings.size();
        d.warnings.clear();
        scheduleSave();
        return removed;
    }

    // ------------------------------------------------------------------ history

    public void setHistoryLimit(int limit) {
        this.historyLimit = Math.max(1, limit);
    }

    public synchronized void addHistory(String key, String line) {
        if (line == null) return;
        String k = normKey(key);
        List<String> h;
        if (Util.looksLikeUuid(k)) {
            h = player(k, null).history;
        } else {
            h = ip(k).history;
        }
        h.add(line);
        int limit = historyLimit;
        if (h.size() > limit) h.subList(0, h.size() - limit).clear();
        scheduleSave();
    }

    /** Copy of history lines for a uuid or ip (empty list when unknown). */
    public synchronized List<String> history(String key) {
        String k = normKey(key);
        if (Util.looksLikeUuid(k)) {
            PlayerData d = players.get(k);
            return d == null ? new ArrayList<>() : new ArrayList<>(d.history);
        }
        IpData d = ips.get(k);
        return d == null ? new ArrayList<>() : new ArrayList<>(d.history);
    }

    // ------------------------------------------------------------------ staff history

    /** Records one action line under the credited staff member, trimmed to history-limit. */
    public synchronized void addStaffHistory(String staffName, String line) {
        if (staffName == null || staffName.isBlank() || line == null) return;
        String key = normKey(staffName);
        StaffData d = staff.get(key);
        if (d == null) {
            d = new StaffData();
            d.name = staffName.trim();
            staff.put(key, d);
        }
        d.history.add(line);
        int limit = historyLimit;
        if (d.history.size() > limit) d.history.subList(0, d.history.size() - limit).clear();
        scheduleSave();
    }

    /** Copy of the action lines recorded for a staff name (case-insensitive); empty when unknown. */
    public synchronized List<String> staffHistory(String staffName) {
        StaffData d = staff.get(normKey(staffName));
        return d == null ? new ArrayList<>() : new ArrayList<>(d.history);
    }

    // ------------------------------------------------------------------ expiry sweep

    /** Drops expired bans, mutes and warnings from every record; returns how many were removed. */
    public synchronized int purgeExpired() {
        long now = System.currentTimeMillis();
        int removed = 0;
        for (PlayerData d : players.values()) {
            if (d.ban != null && d.ban.expiresAt > 0 && d.ban.expiresAt <= now) {
                d.ban = null;
                removed++;
            }
            if (d.mute != null && d.mute.expiresAt > 0 && d.mute.expiresAt <= now) {
                d.mute = null;
                removed++;
            }
            int before = d.warnings.size();
            d.warnings.removeIf(w -> w.expiresAt > 0 && w.expiresAt <= now);
            removed += before - d.warnings.size();
        }
        for (IpData d : ips.values()) {
            if (d.ban != null && d.ban.expiresAt > 0 && d.ban.expiresAt <= now) {
                d.ban = null;
                removed++;
            }
            if (d.mute != null && d.mute.expiresAt > 0 && d.mute.expiresAt <= now) {
                d.mute = null;
                removed++;
            }
        }
        if (removed > 0) scheduleSave();
        return removed;
    }

    // ------------------------------------------------------------------ persistence

    private void scheduleSave() {
        if (closed) return;
        if (!saveQueued.compareAndSet(false, true)) return;
        try {
            saver.execute(() -> {
                try {
                    // Coalesce bursts of mutations into one write.
                    TimeUnit.MILLISECONDS.sleep(200);
                    saveQueued.set(false);
                    forceSave();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    saveQueued.set(false);
                } catch (Exception e) {
                    log.severe("Save failed: " + e);
                }
            });
        } catch (RejectedExecutionException e) {
            saveQueued.set(false);
        }
    }

    /** Writes the current state atomically (tmp file + atomic move). */
    public void forceSave() {
        synchronized (writeLock) {
            String json;
            synchronized (this) {
                Map<String, Object> root = new LinkedHashMap<>();
                root.put("players", players);
                root.put("ips", ips);
                root.put("staff", staff);
                json = gson.toJson(root);
            }
            try {
                Path parent = file.getParent();
                if (parent != null) Files.createDirectories(parent);
                Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
                Files.writeString(tmp, json, StandardCharsets.UTF_8);
                try {
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException atomicUnsupported) {
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (Exception e) {
                log.severe("Failed to save " + file + ": " + e);
            }
        }
    }

    /** Stops the saver thread and flushes once more. Safe to call from onDisable. */
    public void shutdown() {
        synchronized (this) {
            closed = true;
        }
        saver.shutdown();
        try {
            if (!saver.awaitTermination(2, TimeUnit.SECONDS)) saver.shutdownNow();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            saver.shutdownNow();
        }
        forceSave();
    }
}
