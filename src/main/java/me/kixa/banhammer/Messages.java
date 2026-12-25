package me.kixa.banhammer;

import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;

import java.util.ArrayList;
import java.util.List;

/**
 * All in-game BanHammer formatting, ported from the Skript's MiniMessage strings.
 *
 * MiniMessage has no head tag, so {@code <icon>} (the TyprX banner head) and
 * {@code <head:Name>} (player heads) are registered here on top of the standard tags.
 */
public final class Messages {

    private static final String GRAD = "<gradient:#ff0000:#ff4848:#ff0000>";
    private static final String SILVER = "<gradient:#eaeaea:#cfcfcf:#eaeaea>";

    private static final TagResolver HEAD_TAGS = TagResolver.builder()
            .tag("icon", (args, ctx) -> Tag.selfClosingInserting(Heads.icon()))
            .tag("head", (args, ctx) -> Tag.selfClosingInserting(
                    Heads.head(args.hasNext() ? args.pop().value() : "Steve")))
            .build();

    private final Config cfg;
    private final Lang lang;
    private final MiniMessage mm = MiniMessage.builder()
            .editTags(tags -> tags.resolver(HEAD_TAGS))
            .build();

    public Messages(Config cfg, Lang lang) {
        this.cfg = cfg;
        this.lang = lang;
    }

    public Lang lang() {
        return lang;
    }

    // ------------------------------------------------------------------ helpers

    public String sh(String text) {
        return cfg.useShadow ? "<shadow:#000000:1>" + text + "</shadow>" : text;
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("<", "\u2039").replace(">", "\u203A");
    }

    /** The banner icon: a red gradient info symbol. */
    public static String icon() {
        return "<gradient:#ff0000:#ff4848:#ff0000>ℹ</gradient>";
    }

    /** Player-head tag for a name; sanitised so it cannot break out of the tag. */
    private static String head(String name) {
        String safe = Heads.sanitize(name);
        return "<head:" + (safe.isEmpty() ? "Steve" : safe) + ">";
    }

    /** Banner: icon, space, gradient + shadow + bold header (callers add the two-space gap). */
    public String banner() {
        return sh(GRAD + "<bold>" + esc(lang.get("header")) + "</bold></gradient>");
    }

    /** Red gradient text with the black shadow, followed by a white reset for the next segment. */
    public String blockName(String name) {
        return sh(GRAD + esc(name) + "</gradient>") + "<white>";
    }

    /** The red gradient bar used on warning / history screens. */
    private String redBar() {
        return sh(GRAD + "▊</gradient>");
    }

    public static String end() {
        return "\n<aqua>";
    }

    public Component toComponent(String mini) {
        return mm.deserialize(mini);
    }

    // ------------------------------------------------------------------ broadcasts

    /**
     * Broadcast like: [icon] BAN HAMMER  Player <head> Name has been banned for 'Reason'
     * by <head> Punisher for 3 days (no duration shown for warned/kicked).
     */
    public String broadcast(String action, String player, String reason, String punisher, String punisherHead,
                            String timeString) {
        StringBuilder sb = new StringBuilder();
        sb.append("<aqua>\n").append(icon()).append(' ').append(banner()).append("  <white>");
        sb.append(sh("Player ")).append(head(player)).append(' ').append(blockName(player));
        sb.append(sh(" has been ")).append(blockName(action));
        sb.append(sh(" for '")).append(blockName(reason));
        sb.append(sh("' by ")).append(head(punisherHead)).append(' ').append(blockName(punisher));
        if (timeString != null && !timeString.isBlank()
                && !action.equals("warned") && !action.equals("kicked")) {
            sb.append(" for ").append(blockName(timeString));
        }
        sb.append(end());
        return sb.toString();
    }

    /** Target-only revoked line, matching the Skript's /unpunish output. */
    public String cleared(String player) {
        return "<aqua>\n" + icon() + ' ' + banner() + "  <white>" + head(player) + ' ' + blockName(player)
                + "'s punishments have been revoked" + end();
    }

    public String broadcastReload() {
        return "<aqua>\n" + icon() + ' ' + banner() + "  <white>" + sh("All ") + blockName("punishments")
                + sh(" have been reloaded.") + end();
    }

    public String noOngoing(String player) {
        return "<aqua>\n" + icon() + ' ' + banner() + "  <white>" + head(player) + ' ' + blockName(player)
                + " has no ongoing punishments or warns" + end();
    }

    public String missingArg(String what) {
        String headName = "player".equalsIgnoreCase(what) ? "Steve" : "Notch";
        return "<aqua>\n" + icon() + ' ' + banner() + "  <white>Please specify a " + head(headName) + ' '
                + blockName(what) + end();
    }

    // ------------------------------------------------------------------ staff feedback

    public String permissionDenied() {
        return "<aqua>\n" + icon() + ' ' + banner() + "  <white>" + head("Notch") + ' '
                + sh("You do not have permission to use this command.") + end();
    }

    public String invalidReason(String input) {
        return "<aqua>\n" + icon() + ' ' + banner() + "  <white>" + sh("Punishment ") + head("Notch") + ' '
                + blockName(input) + sh(" does not exist — check punishments.yml.") + end();
    }

    public String reloaded(int types) {
        return "<aqua>\n" + icon() + ' ' + banner() + "  <white>"
                + sh("Reloaded config.yml and punishments.yml — ") + blockName(String.valueOf(types))
                + sh(" punishment type(s) loaded.") + end();
    }

    public String reloadFailed(String why) {
        return "<aqua>\n" + icon() + ' ' + banner() + "  <white>" + sh("Reload failed: ") + blockName(why) + end();
    }

    public String warningsRemoved(String player, int count) {
        return "<aqua>\n" + icon() + ' ' + banner() + "  <white>" + sh("Removed ")
                + blockName(String.valueOf(count)) + sh(" warning(s) from ") + head(player) + ' '
                + blockName(player) + end();
    }

    public String noWarnings(String player) {
        return "<aqua>\n" + icon() + ' ' + banner() + "  <white>" + head(player) + ' ' + blockName(player)
                + " has no active warnings" + end();
    }

    public String invalidWarningSelector(String selector, int available) {
        return "<aqua>\n" + icon() + ' ' + banner() + "  <white>" + sh("Warning ") + blockName(selector)
                + sh(" does not exist — use 'all' or a number from 1 to ")
                + blockName(String.valueOf(available)) + end();
    }

    public String invalidDuration(String input) {
        return "<aqua>\n" + icon() + ' ' + banner() + "  <white>" + sh("Invalid duration ") + blockName(input)
                + sh(" — use e.g. 3d, 12h, 30m or permanent.") + end();
    }

    public String invalidIp(String input) {
        return "<aqua>\n" + icon() + ' ' + banner() + "  <white>" + sh("IP ") + blockName(input)
                + sh(" is not a valid IPv4 or IPv6 address.") + end();
    }

    public String adminUsage() {
        return "<aqua>\n" + icon() + ' ' + banner() + "\n <white>" + sh("Usage: /banhammer reload") + end();
    }

    // ------------------------------------------------------------------ screens

    /** Ban / kick / warn / mute screens and mute notices share one shape (no heads, like the Skript). */
    public String screen(String verb, String reason, String by, String timeLeft, boolean expires) {
        StringBuilder sb = new StringBuilder();
        sb.append("<aqua>\n");
        sb.append(banner()).append('\n');
        sb.append("<gray>[ᴍᴏᴅᴇʀᴀᴛɪᴏɴ]\n\n");
        sb.append("<white>").append(sh("You have been ")).append(blockName(verb));
        sb.append(" for '").append(blockName(reason)).append("'\n\n");
        if (expires) {
            sb.append(' ').append(redBar()).append(" <white>Expires in ").append(blockName(timeLeft)).append('\n');
        }
        String label = switch (verb) {
            case "muted" -> "Muted by ";
            case "kicked" -> "Kicked by ";
            case "warned" -> "Warned by ";
            default -> "Banned by ";
        };
        sb.append(' ').append(redBar()).append(" <white>").append(label).append(blockName(by)).append('\n');
        sb.append("\n<gray>(").append(esc(cfg.discordLink)).append(")\n<aqua>");
        return sb.toString();
    }

    // ------------------------------------------------------------------ list screens (alts / history / warns)

    /** One known account on the shared IP and whether it is currently banned or muted. */
    public record AltStatus(String name, boolean banned, boolean muted) {}

    /**
     * Alts list: one head + name per known account sharing the IP.
     * Banned alts render red, muted alts blue, clean alts the default gradient.
     */
    public String listAlts(String player, List<AltStatus> alts, String fallback) {
        List<String> items = new ArrayList<>(alts.size());
        for (AltStatus alt : alts) {
            String name = alt.name();
            if (alt.banned()) {
                items.add("<white>" + head(name) + " <red>" + esc(name) + "</red>");
            } else if (alt.muted()) {
                items.add("<white>" + head(name) + " <blue>" + esc(name) + "</blue>");
            } else {
                items.add("<white>" + head(name) + ' ' + blockName(name));
            }
        }
        return listFrame(player, "alts", items, fallback);
    }

    /** Staff history list: red gradient bar, then each issued action line in silver. */
    public String listStaffHistory(String staff, List<String> lines, String fallback) {
        List<String> items = new ArrayList<>(lines.size());
        for (String line : lines) {
            items.add(' ' + redBar() + " " + sh(SILVER + esc(line) + "</gradient>"));
        }
        return listFrame(staff, "staff history", items, fallback);
    }

    /** History list: red gradient bar, then the history line in the Skript's silver gradient. */
    public String listHistory(String player, List<String> lines, String fallback) {
        List<String> items = new ArrayList<>(lines.size());
        for (String line : lines) {
            items.add(' ' + redBar() + " " + sh(SILVER + esc(line) + "</gradient>"));
        }
        return listFrame(player, "punishment history", items, fallback);
    }

    /** Warns list: red gradient bar, then "#n reason — by punisher (expiry)" in gray. */
    public String listWarns(String player, List<String> summaries, String fallback) {
        List<String> items = new ArrayList<>(summaries.size());
        for (String s : summaries) {
            items.add(' ' + redBar() + " " + sh("<gray>" + esc(s) + "</gray>"));
        }
        return listFrame(player, "warnings", items, fallback);
    }

    /** Shared list screen: icon + banner, target head + gradient title, then one entry per line. */
    private String listFrame(String player, String title, List<String> items, String fallback) {
        StringBuilder sb = new StringBuilder();
        sb.append("<aqua>\n").append(icon()).append(' ').append(banner()).append("  <white>");
        sb.append(head(player)).append(' ').append(blockName(player + "'s " + title + ":")).append('\n');
        if (items == null || items.isEmpty()) {
            sb.append(' ').append(redBar()).append(" <white>").append(esc(fallback));
        } else {
            sb.append(String.join("\n", items));
        }
        sb.append(end());
        return sb.toString();
    }

    /** Command spy line: "[head] &7&oPlayer used '/command'" */
    public String spyCommand(String playerName, String command) {
        return "<gray><italic>" + head(playerName) + " " + blockName(playerName) + sh(" used '")
                + esc(command) + sh("'") + "</italic>";
    }

    // ------------------------------------------------------------------ report messages

    public String reportBroadcast(String targetName, String reporterName, String reason) {
        StringBuilder sb = new StringBuilder();
        sb.append("<aqua>\n").append(icon()).append(' ').append(banner()).append("  <white>");
        sb.append(head(targetName)).append(' ').append(blockName(targetName));
        sb.append(sh(" was reported by ")).append(head(reporterName)).append(' ').append(blockName(reporterName));
        if (reason != null && !reason.isBlank()) {
            sb.append(sh(" for '")).append(blockName(reason)).append(sh("'"));
        }
        sb.append(end());
        return sb.toString();
    }

    public String reportCooldown(int secondsRemaining) {
        return "<aqua>\n" + icon() + ' ' + banner() + "  <white>" + sh("You can report again in ")
                + blockName(secondsRemaining + "s") + end();
    }

    public String reportNoStaff() {
        return "<aqua>\n" + icon() + ' ' + banner() + "  <white>" + sh("Report sent - no staff online to see it.")
                + end();
    }

    public String reportReason(String reason) {
        return reason == null ? "" : reason.trim();
    }

    // ------------------------------------------------------------------ sounds (same ones as the Skript)

    public void sound(Audience to, String which) {
        if (!cfg.playSounds || to == null) return;
        String name = switch (which) {
            case "anvil" -> "minecraft:block.anvil.land";
            case "select" -> "minecraft:ui.loom.select_pattern";
            case "amethyst" -> "minecraft:block.amethyst_block.place";
            case "donkey" -> "minecraft:entity.donkey.angry";
            default -> null;
        };
        if (name == null) return;
        try {
            to.playSound(Sound.sound(Key.key(name), Sound.Source.MASTER, 0.8f, 1f));
        } catch (Exception ignored) {
            // some senders (console) or clients can refuse sounds; punishment must not fail over it
        }
    }
}
