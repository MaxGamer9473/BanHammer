package me.kixa.banhammer;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A parsed punishment duration. Permanent durations never expire; zero is legal
 * here but ban/mute validation in {@link PunishmentRegistry} rejects it.
 */
public record Duration(long seconds, boolean permanent) {

    public static final Duration PERMANENT = new Duration(-1, true);
    public static final Duration ZERO = new Duration(0, false);

    private static final Pattern TOKEN = Pattern.compile("(\\d+)([a-z]+)");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final long MAX_SECONDS = Long.MAX_VALUE / 1000L;

    /**
     * Parses "3d", "2 weeks", "1d12h", "90m", "1000 years" or "permanent".
     * Returns null when the text is not a duration.
     */
    public static Duration parse(String raw) {
        if (raw == null) return null;
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) return null;
        switch (s) {
            case "permanent", "perm", "forever", "eternal", "eternity", "never", "-1" -> {
                return PERMANENT;
            }
            default -> { }
        }
        if (s.matches("\\d+")) {
            Long sec = parseLong(s);
            return sec == null || sec > MAX_SECONDS ? null : new Duration(sec, false);
        }

        String compact = WHITESPACE.matcher(s).replaceAll("");
        Matcher m = TOKEN.matcher(compact);
        int matched = 0;
        long total = 0;
        while (m.find()) {
            if (m.start() != matched) return null;
            matched = m.end();
            Long n = parseLong(m.group(1));
            if (n == null) return null;
            long sec;
            try {
                sec = switch (m.group(2)) {
                    case "ms", "millisecond", "milliseconds" -> n / 1000L + (n % 1000L == 0 ? 0L : 1L);
                    case "s", "sec", "secs", "second", "seconds" -> n;
                    case "m", "min", "mins", "minute", "minutes" -> Math.multiplyExact(n, 60L);
                    case "h", "hr", "hrs", "hour", "hours" -> Math.multiplyExact(n, 3600L);
                    case "d", "day", "days" -> Math.multiplyExact(n, 86400L);
                    case "w", "week", "weeks" -> Math.multiplyExact(n, 604800L);
                    case "mo", "month", "months" -> Math.multiplyExact(n, 2592000L);
                    case "y", "yr", "yrs", "year", "years" -> Math.multiplyExact(n, 31536000L);
                    default -> -1L;
                };
                if (sec < 0) return null;
                total = Math.addExact(total, sec);
            } catch (ArithmeticException overflow) {
                return null;
            }
            if (total > MAX_SECONDS) return null;
        }
        if (matched != compact.length()) return null;
        return new Duration(total, false);
    }

    private static Long parseLong(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** True when the duration never runs out (permanent, or zero used as "never" on warns). */
    public boolean neverExpires() {
        return permanent || seconds == 0;
    }

    /** Epoch millis at which this duration ends; 0 means it never ends. */
    public long expiryFrom(long nowMillis) {
        if (neverExpires()) return 0L;
        try {
            return Math.addExact(nowMillis, Math.multiplyExact(seconds, 1000L));
        } catch (ArithmeticException overflow) {
            return 0L;
        }
    }

    /** Human text used in broadcasts and screens: "3 days", "1 hour 30 minutes", "Eternity". */
    public String display() {
        if (neverExpires() || seconds > Util.ETERNITY_SECONDS) return "Eternity";
        return Util.humanize(seconds);
    }
}
