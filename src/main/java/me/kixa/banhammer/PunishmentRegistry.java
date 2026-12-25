package me.kixa.banhammer;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Reads punishments.yml. Each key under {@code punishments:} is one ladder:
 *
 * <pre>
 * punishments:
 *   unfair-advantages:
 *     name: "Unfair Advantages"
 *     actions:
 *       - type: ban
 *         duration: "3d"
 * </pre>
 *
 * Escalation counter N (1-based) uses action N, and the last action repeats forever.
 * Ladder counters are keyed by the raw YAML key, so renaming {@code name} keeps counts.
 */
public final class PunishmentRegistry {

    public enum ActionType {
        BAN("banned"), WARN("warned"), MUTE("muted"), KICK("kicked"), SMITE("smitten");

        private final String broadcastVerb;

        ActionType(String broadcastVerb) {
            this.broadcastVerb = broadcastVerb;
        }

        public String broadcastVerb() {
            return broadcastVerb;
        }

        /** Accepts "ban", "warn", "mute", "kick" (trimmed, case-insensitive); null when unknown. */
        public static ActionType parse(String raw) {
            if (raw == null) return null;
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "ban" -> BAN;
                case "warn" -> WARN;
                case "mute" -> MUTE;
                case "kick" -> KICK;
                case "smite" -> SMITE;
                default -> null;
            };
        }
    }

    /**
     * One rung of a ladder. BAN and MUTE always carry a duration (possibly permanent).
     * WARN carries the lifetime of the warning (permanent when omitted). KICK ignores it.
     */
    public record Action(ActionType type, Duration duration) {}

    public static final class Entry {
        private final String key;
        private final String name;
        private final List<Action> actions;

        Entry(String key, String name, List<Action> actions) {
            this.key = key;
            this.name = name;
            this.actions = List.copyOf(actions);
        }

        /** Raw YAML key, e.g. "unfair-advantages". Escalation counters are keyed by this. */
        public String key() {
            return key;
        }

        /** Display name, e.g. "Unfair Advantages". */
        public String name() {
            return name;
        }

        public List<Action> actions() {
            return actions;
        }

        /** 1-based count; the last action repeats forever. */
        public Action actionFor(int count) {
            int idx = Math.min(Math.max(count, 1), actions.size()) - 1;
            return actions.get(idx);
        }
    }

    public record LoadResult(PunishmentRegistry registry, List<String> warnings) {
        public int count() {
            return registry.size();
        }
    }

    private final List<Entry> entries;
    private final Map<String, Entry> lookup;

    private PunishmentRegistry(List<Entry> entries, Map<String, Entry> lookup) {
        this.entries = List.copyOf(entries);
        this.lookup = lookup;
    }

    public static PunishmentRegistry empty() {
        return new PunishmentRegistry(List.of(), Map.of());
    }

    /**
     * Loads {@code punishments.yml} from {@code dir}, copying the bundled default when absent.
     * Throws IOException when the YAML is unreadable, has no {@code punishments} section,
     * or yields zero valid ladders — callers keep their previous registry in that case.
     */
    public static LoadResult load(Path dir) throws IOException {
        Files.createDirectories(dir);
        Path file = dir.resolve("punishments.yml");
        if (Files.notExists(file)) {
            try (InputStream in = PunishmentRegistry.class.getResourceAsStream("/punishments.yml")) {
                if (in == null) throw new IOException("bundled punishments.yml is missing from the jar");
                Files.copy(in, file);
            }
        }
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return parse(r);
        }
    }

    /** Parses the copy bundled in the jar; used as a fallback when the on-disk file is broken. */
    public static LoadResult bundledDefault() throws IOException {
        try (InputStream in = PunishmentRegistry.class.getResourceAsStream("/punishments.yml")) {
            if (in == null) throw new IOException("bundled punishments.yml is missing from the jar");
            try (Reader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                return parse(r);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static LoadResult parse(Reader reader) throws IOException {
        Object loaded;
        try {
            LoaderOptions opts = new LoaderOptions();
            opts.setAllowDuplicateKeys(false);
            loaded = new Yaml(new SafeConstructor(opts)).load(reader);
        } catch (YAMLException e) {
            throw new IOException("punishments.yml is not valid YAML: " + oneLine(e.getMessage()), e);
        }
        if (!(loaded instanceof Map<?, ?> top)) {
            throw new IOException("punishments.yml: top level must be a map containing 'punishments'");
        }
        Object section = ((Map<String, Object>) top).get("punishments");
        if (!(section instanceof Map<?, ?> ladders)) {
            throw new IOException("punishments.yml: missing 'punishments' section");
        }
        if (ladders.isEmpty()) {
            throw new IOException("punishments.yml: 'punishments' section is empty");
        }

        List<String> warnings = new ArrayList<>();
        List<Entry> entries = new ArrayList<>();
        Map<String, Entry> lookup = new LinkedHashMap<>();
        Map<String, String> owner = new LinkedHashMap<>(); // normalised token -> raw key that claimed it

        for (Map.Entry<?, ?> raw : ladders.entrySet()) {
            String key = raw.getKey() == null ? "" : String.valueOf(raw.getKey()).trim();
            if (key.isEmpty()) {
                warnings.add("an entry has an empty key — skipped");
                continue;
            }
            if (!(raw.getValue() instanceof Map<?, ?> body)) {
                warnings.add(key + ": expected a map with 'name' and 'actions' — skipped");
                continue;
            }
            Object nameRaw = body.get("name");
            String name = nameRaw == null ? "" : String.valueOf(nameRaw).trim();
            if (name.isEmpty()) name = Util.properCase(key.replace('-', ' ').replace('_', ' '));

            Object actionsRaw = body.get("actions");
            if (!(actionsRaw instanceof List<?> actionList) || actionList.isEmpty()) {
                warnings.add(key + ": 'actions' must be a non-empty list — skipped");
                continue;
            }

            List<Action> actions = new ArrayList<>();
            for (int i = 0; i < actionList.size(); i++) {
                int n = i + 1;
                Object item = actionList.get(i);
                if (!(item instanceof Map<?, ?> actionMap)) {
                    warnings.add(key + ": action #" + n + ": expected a map with 'type' and 'duration' — skipped");
                    continue;
                }
                Object typeRaw = actionMap.get("type");
                ActionType type = ActionType.parse(typeRaw == null ? null : String.valueOf(typeRaw));
                if (type == null) {
                    warnings.add(key + ": action #" + n + ": unknown type '" + typeRaw + "' (use ban, warn, mute or kick) — skipped");
                    continue;
                }
                String durationText = durationText(actionMap.get("duration"));
                switch (type) {
                    case BAN, MUTE -> {
                        if (durationText == null || durationText.isBlank()) {
                            warnings.add(key + ": action #" + n + " (" + type.name().toLowerCase(Locale.ROOT)
                                    + "): missing 'duration' (use e.g. \"3d\" or \"permanent\") — skipped");
                            continue;
                        }
                        Duration d = Duration.parse(durationText);
                        if (d == null) {
                            warnings.add(key + ": action #" + n + ": cannot read duration '" + durationText + "' — skipped");
                            continue;
                        }
                        if (!d.permanent() && d.seconds() <= 0) {
                            warnings.add(key + ": action #" + n + ": " + type.name().toLowerCase(Locale.ROOT)
                                    + " duration must be greater than zero (use \"permanent\" for no expiry) — skipped");
                            continue;
                        }
                        actions.add(new Action(type, d));
                    }
                    case WARN -> {
                        if (durationText == null || durationText.isBlank()) {
                            actions.add(new Action(type, Duration.PERMANENT));
                            continue;
                        }
                        Duration d = Duration.parse(durationText);
                        if (d == null) {
                            warnings.add(key + ": action #" + n + " (warn): cannot read duration '" + durationText
                                    + "' (omit it or use \"permanent\" for a warning that never expires) — skipped");
                            continue;
                        }
                        actions.add(new Action(type, d.neverExpires() ? Duration.PERMANENT : d));
                    }
                    case KICK -> actions.add(new Action(type, Duration.ZERO));
                    case SMITE -> actions.add(new Action(type, Duration.ZERO));
                }
            }
            if (actions.isEmpty()) {
                warnings.add(key + ": no valid actions — ladder skipped");
                continue;
            }

            String keyToken = norm(key);
            String nameToken = norm(name);
            String clash = owner.get(keyToken);
            if (clash == null) clash = owner.get(nameToken);
            if (clash != null) {
                warnings.add(key + ": key or name duplicates '" + clash + "' — ladder skipped");
                continue;
            }
            Entry entry = new Entry(key, name, actions);
            entries.add(entry);
            lookup.putIfAbsent(keyToken, entry);
            lookup.putIfAbsent(nameToken, entry);
            owner.putIfAbsent(keyToken, key);
            owner.putIfAbsent(nameToken, key);
        }

        if (entries.isEmpty()) {
            String first = warnings.isEmpty() ? "" : " (" + warnings.get(0) + ")";
            throw new IOException("punishments.yml: no valid punishment ladders found" + first);
        }
        return new LoadResult(new PunishmentRegistry(entries, lookup), List.copyOf(warnings));
    }

    private static String durationText(Object raw) {
        if (raw == null) return null;
        if (raw instanceof String s) return s.trim();
        if (raw instanceof Integer || raw instanceof Long || raw instanceof Short || raw instanceof Byte
                || raw instanceof java.math.BigInteger) {
            return raw.toString();
        }
        return String.valueOf(raw).trim();
    }

    /** Lookup normalisation: case-insensitive, spaces/underscores become dashes, repeated dashes collapse. */
    static String norm(String s) {
        if (s == null) return "";
        String t = s.trim().toLowerCase(Locale.ROOT);
        t = t.replaceAll("[\\s_]+", "-");
        t = t.replaceAll("-+", "-");
        return t;
    }

    private static String oneLine(String s) {
        if (s == null) return "";
        return s.replaceAll("\\s+", " ").trim();
    }

    /** Finds a ladder by raw key, display name, or any space/dash/case variant of either. */
    public Entry get(String input) {
        if (input == null) return null;
        String token = norm(input);
        if (token.isEmpty()) return null;
        return lookup.get(token);
    }

    public List<Entry> entries() {
        return entries;
    }

    public List<String> displayNames() {
        List<String> names = new ArrayList<>(entries.size());
        for (Entry e : entries) names.add(e.name());
        return names;
    }

    public int size() {
        return entries.size();
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    @Override
    public String toString() {
        List<String> keys = new ArrayList<>();
        for (Entry e : entries) keys.add(e.key());
        return "PunishmentRegistry" + Collections.unmodifiableList(keys);
    }
}
