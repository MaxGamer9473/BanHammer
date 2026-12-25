package me.kixa.banhammer;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks GitHub releases for a newer BanHammer version on startup.
 * If {@code auto-update} is enabled, downloads the new .jar into the
 * {@code update/} staging folder so an admin can swap it in manually.
 * Never auto-reloads or auto-replaces the running jar — that's unsafe.
 */
public final class Updater {

    private static final String GITHUB_API = "https://api.github.com/repos/MaxGamer9473/BanHammer/releases/latest";
    private static final Pattern VERSION = Pattern.compile("(\\d+)\\.(\\d+)\\.(\\d+)");

    private final BanHammerPlugin plugin;
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_2)
            .build();
    private static final MiniMessage MM = MiniMessage.miniMessage();

    public Updater(BanHammerPlugin plugin) {
        this.plugin = plugin;
    }

    public void check() {
        if (!plugin.config().autoUpdate) return;
        try {
            String running = plugin.getDescription().getVersion();
            Release latest = fetchLatest();
            if (latest == null) {
                plugin.getLogger().warning("Auto-update check failed: could not reach GitHub releases API.");
                return;
            }
            int cmp = compareVersions(latest.version, running);
            if (cmp <= 0) {
                plugin.getLogger().info("BanHammer is up to date (v" + running + ").");
                return;
            }
            plugin.getLogger().info("BanHammer v" + latest.version + " is available (running v" + running + ").");
            if (latest.jarUrl != null && !latest.jarUrl.isBlank()) {
                downloadJar(latest.jarUrl);
            }
            notifyOps(latest.version, running, latest.jarUrl);
        } catch (Exception e) {
            plugin.getLogger().warning("Auto-update check failed: " + oneLine(e));
        }
    }

    private Release fetchLatest() throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(GITHUB_API))
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "BanHammer-Updater")
                .timeout(java.time.Duration.ofSeconds(10))
                .GET()
                .build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) return null;
        String body = res.body();
        String tag = jsonField(body, "tag_name");
        String version = tag == null ? null : tag.replaceFirst("^v", "");
        Matcher m = VERSION.matcher(version == null ? "" : version);
        if (!m.matches()) return null;
        String jarUrl = jsonField(body, "browser_download_url");
        if (jarUrl != null && !jarUrl.endsWith(".jar")) jarUrl = null;
        return new Release(version, tag, jarUrl, body);
    }

    private void downloadJar(String url) throws IOException, InterruptedException {
        Path updateDir = plugin.getDataFolder().toPath().resolve("update");
        Files.createDirectories(updateDir);
        Path target = updateDir.resolve("BanHammer-new.jar");
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("User-Agent", "BanHammer-Updater")
                .GET()
                .build();
        HttpResponse<InputStream> res = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
        if (res.statusCode() != 200) {
            plugin.getLogger().warning("Auto-update download failed: HTTP " + res.statusCode());
            return;
        }
        try (InputStream in = res.body()) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
        plugin.getLogger().info("Downloaded BanHammer update to " + target);
    }

    private void notifyOps(String latest, String running, String jarUrl) {
        Component msg = MM.deserialize(
                "<red>[BanHammer] </red><yellow>Update available: v" + latest + " (running v" + running + ")</yellow>"
                + (jarUrl != null && !jarUrl.isBlank()
                        ? " <gray>Download: </gray><aqua>" + jarUrl + "</aqua>" : ""));
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.isOp()) p.sendMessage(msg);
        }
        plugin.getLogger().info("Notified operators of BanHammer update v" + latest + ".");
    }

    private static String jsonField(String json, String field) {
        Pattern p = Pattern.compile("\"" + field + "\"\\s*:\\s*\"([^\"]*)\"");
        Matcher m = p.matcher(json);
        return m.find() ? m.group(1) : null;
    }

    private static int compareVersions(String a, String b) {
        Matcher ma = VERSION.matcher(a == null ? "0.0.0" : a);
        Matcher mb = VERSION.matcher(b == null ? "0.0.0" : b);
        if (!ma.matches() || !mb.matches()) return 0;
        int ac = Integer.parseInt(ma.group(1));
        int bc = Integer.parseInt(mb.group(1));
        if (ac != bc) return Integer.compare(ac, bc);
        int am = Integer.parseInt(ma.group(2));
        int bm = Integer.parseInt(mb.group(2));
        if (am != bm) return Integer.compare(am, bm);
        int ap = Integer.parseInt(ma.group(3));
        int bp = Integer.parseInt(mb.group(3));
        return Integer.compare(ap, bp);
    }

    private static String oneLine(Throwable e) {
        String m = e.getMessage();
        return m == null || m.isBlank() ? e.getClass().getSimpleName() : m.replaceAll("\\s+", " ").trim();
    }

    /** GitHub release metadata parsed enough to compare versions and find the jar asset. */
    private record Release(String version, String tag, String jarUrl, String raw) {}
}
