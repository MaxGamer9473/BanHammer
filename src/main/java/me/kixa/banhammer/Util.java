package me.kixa.banhammer;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Small helpers: case formatting, duration display, date stamps, key detection. */
public final class Util {

    /** Durations above this render as "Eternity", matching the original Skript. */
    public static final long ETERNITY_SECONDS = 100L * 365L * 24L * 3600L;

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("dd/MM/yy");

    private Util() {}

    /** "in proper case" — capitalises the first letter of every space-separated word. */
    public static String properCase(String in) {
        if (in == null || in.isEmpty()) return in;
        StringBuilder sb = new StringBuilder(in.length());
        for (String word : in.split(" ")) {
            if (sb.length() > 0) sb.append(' ');
            if (word.isEmpty()) continue;
            sb.append(Character.toUpperCase(word.charAt(0)));
            if (word.length() > 1) sb.append(word.substring(1));
        }
        return sb.toString();
    }

    /** Humanises seconds the way the Skript printed durations: "3 days", "1 hour 30 minutes". */
    public static String humanize(long seconds) {
        if (seconds < 0 || seconds > ETERNITY_SECONDS) return "Eternity";
        if (seconds == 0) return "0 seconds";
        long[] unit = {31536000L, 2592000L, 604800L, 86400L, 3600L, 60L, 1L};
        String[] name = {"year", "month", "week", "day", "hour", "minute", "second"};
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < unit.length && seconds > 0; i++) {
            if (seconds >= unit[i]) {
                long n = seconds / unit[i];
                seconds -= n * unit[i];
                if (sb.length() > 0) sb.append(' ');
                sb.append(n).append(' ').append(name[i]).append(n > 1 ? "s" : "");
            }
        }
        if (sb.length() == 0) sb.append("0 seconds");
        return sb.toString();
    }

    /** Skript printed history timestamps as "dd/MM/yy". */
    public static String dateStamp(long millis) {
        return STAMP.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()));
    }

    public static String dateStamp() {
        return dateStamp(System.currentTimeMillis());
    }

    public static boolean looksLikeUuid(String key) {
        if (key == null || key.length() != 36) return false;
        for (int i = 0; i < 36; i++) {
            char c = key.charAt(i);
            if (i == 8 || i == 13 || i == 18 || i == 23) {
                if (c != '-') return false;
            } else if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) {
                return false;
            }
        }
        return true;
    }

    public static boolean isValidUsername(String name) {
        return name != null && name.matches("[A-Za-z0-9_]{1,16}");
    }

    /**
     * Normalises a literal IPv4 or IPv6 address to the lowercase form the listener
     * records (no zone index). Returns null when the text is not a literal address.
     */
    public static String normalizeIp(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        String zone = s.indexOf('%') >= 0 ? s.substring(0, s.indexOf('%')) : s;
        if (!zone.matches("[0-9a-fA-F:.]+") || (!zone.contains(".") && !zone.contains(":"))) return null;
        try {
            // The regex already excludes every hostname character, so getByName parses the literal only.
            java.net.InetAddress addr = java.net.InetAddress.getByName(zone);
            return addr.getHostAddress().toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return null;
        }
    }

    /** Lowercase reason lookup key: whitespace runs collapse to single dashes. */
    public static String normaliseReason(String input) {
        if (input == null) return "";
        return input.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", "-");
    }
}
