package me.kixa.banhammer;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.logging.Logger;

/**
 * Discord webhook transport: log-only posts through a channel webhook URL.
 * No gateway connection, no *commands, no proof threads — use mode: bot for those.
 */
final class DiscordWebhookService implements DiscordService {

    private final Logger log;
    private final URI uri;
    private final HttpClient http;
    private final Gson gson = new Gson();
    private final String header;
    private final String username;
    private final String avatarUrl;
    private volatile boolean closed;

    DiscordWebhookService(Config cfg, Logger log) {
        this.log = log;
        this.uri = parseHttpUri(cfg.webhookUrl);
        this.header = cfg.header;
        this.username = cfg.webhookUsername == null || cfg.webhookUsername.isBlank() ? "Ban Hammer" : cfg.webhookUsername.trim();
        this.avatarUrl = cfg.webhookAvatarUrl == null ? "" : cfg.webhookAvatarUrl.trim();
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    private static URI parseHttpUri(String raw) {
        if (raw == null || raw.isBlank()) throw new IllegalArgumentException("empty URL");
        URI u;
        try {
            u = URI.create(raw.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("not a URL");
        }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        if (!(scheme.equals("https") || scheme.equals("http")) || u.getHost() == null) {
            throw new IllegalArgumentException("must be an http(s) URL");
        }
        return u;
    }

    @Override
    public boolean active() {
        return !closed;
    }

    @Override
    public void post(String message, boolean threaded, String verb) {
        if (closed || message == null || message.isEmpty()) return;

        JsonObject payload = new JsonObject();
        payload.addProperty("content", DiscordService.decorate(verb, message, true));
        payload.addProperty("username", username);
        if (!avatarUrl.isEmpty()) payload.addProperty("avatar_url", avatarUrl);
        JsonObject allowed = new JsonObject();
        allowed.add("parse", new JsonArray()); // never ping @everyone / roles from a log post
        payload.add("allowed_mentions", allowed);

        try {
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("User-Agent", "BanHammer/1.0 (Paper)")
                    .POST(HttpRequest.BodyPublishers.ofString(gson.toJson(payload), StandardCharsets.UTF_8))
                    .build();
            http.sendAsync(request, HttpResponse.BodyHandlers.discarding()).whenComplete((resp, err) -> {
                if (err != null) {
                    Throwable cause = err.getCause() != null ? err.getCause() : err;
                    log.warning("Discord webhook post failed: " + cause.getClass().getSimpleName()
                            + (cause.getMessage() == null ? "" : " (" + cause.getMessage() + ")"));
                } else if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                    log.warning("Discord webhook returned HTTP " + resp.statusCode() + " — check discord.webhook-url");
                }
            });
        } catch (Exception e) {
            log.warning("Discord webhook post failed: " + e.getMessage());
        }
    }

    @Override
    public void shutdown() {
        closed = true;
        try {
            http.close();
        } catch (Exception ignored) {
        }
    }
}
